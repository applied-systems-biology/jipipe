"""Tests for local preparation (plan task 3.6, brief 5.2).

Preparation replays the plan's units into a disposable detached
worktree rooted at the pinned stable base: real cherry-pick -x [-m 1],
abort on conflict or unexpected empty pick with unit-level diagnostics,
integration ledger committed as the final promotion commit, and no
remote interaction of any kind.
"""

import json

import pytest

from release.prepare import PrepareError, prepare
from release.planner import ReleasePlanner
from release.tests.conftest import commit_file, run_git


def make_plan(repo, baseline, head, readiness=None, ledger_dir=None, stable_base=None):
    planner = ReleasePlanner(
        repo,
        mr_provider=lambda sha: [],
        milestone_descriptions={42: "test milestone"},
        readiness=readiness or (lambda milestone_id: (True, "test: ready")),
        ledger_dir=ledger_dir,
    )
    return planner.plan([42], baseline, head, stable_base=stable_base)


def test_prepare_replays_units_in_order(repo_factory, tmp_path):
    repo = repo_factory()
    baseline = commit_file(repo, "base.txt", "base", "baseline")
    commit_file(repo, "one.txt", "1", "first\n\nMilestone-ID: 42")
    head = commit_file(repo, "two.txt", "2", "second\n\nMilestone-ID: 42")
    plan = make_plan(repo, baseline, head, stable_base=baseline)
    result = prepare(plan, repo, tmp_path / "worktree")
    worktree = tmp_path / "worktree"
    assert (worktree / "one.txt").read_text() == "1"
    assert (worktree / "two.txt").read_text() == "2"
    picks = [mapping.promotion_commit_sha for mapping in result.mappings]
    assert len(picks) == 2
    tip = run_git(worktree, "rev-parse", "HEAD")
    assert tip == result.ledger_commit_sha
    assert run_git(worktree, "rev-parse", "HEAD~") == picks[-1]
    # -x provenance is recorded in the pick commit message
    message = run_git(worktree, "log", "-1", "--format=%B", picks[0])
    assert f"(cherry picked from commit {result.mappings[0].source_sha})" in message


def test_prepare_merge_unit_uses_mainline_parent_1(repo_factory, tmp_path):
    repo = repo_factory()
    baseline = commit_file(repo, "base.txt", "base", "baseline")
    run_git(repo, "checkout", "-q", "-b", "feature")
    commit_file(repo, "f1.txt", "f1", "feature one\n\nMilestone-ID: 42")
    commit_file(repo, "f2.txt", "f2", "feature two\n\nMilestone-ID: 42")
    run_git(repo, "checkout", "-q", "master")
    commit_file(repo, "d.txt", "d", "direct\n\nMilestone-ID: 42")
    run_git(
        repo,
        "merge",
        "--no-ff",
        "-q",
        "-m",
        "Merge branch 'feature'\n\nMilestone-ID: 42",
        "feature",
    )
    head = run_git(repo, "rev-parse", "HEAD")
    plan = make_plan(repo, baseline, head, stable_base=baseline)
    result = prepare(plan, repo, tmp_path / "worktree")
    worktree = tmp_path / "worktree"
    # the merge's net delta (both feature files) landed; the master-side
    # direct commit was picked separately; no constituent replay
    assert (worktree / "f1.txt").exists()
    assert (worktree / "f2.txt").exists()
    assert (worktree / "d.txt").exists()
    assert len(result.mappings) == 2


def test_prepare_conflict_aborts_and_cleans_up(repo_factory, tmp_path):
    repo = repo_factory()
    baseline = commit_file(repo, "shared.txt", "base", "baseline")
    # a divergent stable line that will conflict with the master change
    stable_tip = commit_file(repo, "shared.txt", "stable-side", "stable change\n\nMilestone-ID: 42")
    run_git(repo, "branch", "stable")
    run_git(repo, "checkout", "-q", "-b", "conflicter", baseline)
    conflicted = commit_file(repo, "shared.txt", "master-side", "master change\n\nMilestone-ID: 42")
    head = run_git(repo, "rev-parse", "HEAD")
    plan = make_plan(repo, baseline, head, stable_base=stable_tip)
    with pytest.raises(PrepareError) as excinfo:
        prepare(plan, repo, tmp_path / "worktree")
    assert conflicted[:12] in str(excinfo.value)
    # worktree discarded, stable untouched
    assert not (tmp_path / "worktree").exists()
    assert run_git(repo, "rev-parse", "stable") == stable_tip


def test_prepare_unexpected_empty_pick_stops(repo_factory, tmp_path):
    repo = repo_factory()
    baseline = commit_file(repo, "base.txt", "base", "baseline")
    # stable already contains the change the unit would make
    stable = commit_file(repo, "one.txt", "1", "already applied\n\nMilestone-ID: 42")
    head = commit_file(repo, "marker.txt", "x", "unrelated marker\n\nMilestone-ID: 42")
    # build a unit that becomes empty when applied to stable: revert the
    # marker into the same content stable has
    run_git(repo, "checkout", "-q", "-b", "empty-maker", baseline)
    commit_file(repo, "one.txt", "1", "already applied\n\nMilestone-ID: 42")
    head = run_git(repo, "rev-parse", "HEAD")
    plan = make_plan(repo, baseline, head, stable_base=stable)
    with pytest.raises(PrepareError, match="empty"):
        prepare(plan, repo, tmp_path / "worktree")
    assert not (tmp_path / "worktree").exists()


def test_prepare_refuses_noop_plan(repo_factory, tmp_path):
    repo = repo_factory()
    baseline = commit_file(repo, "base.txt", "base", "baseline")
    plan = make_plan(repo, baseline, baseline, stable_base=baseline)
    with pytest.raises(PrepareError, match="no-op"):
        prepare(plan, repo, tmp_path / "worktree")


def test_prepare_refuses_blocked_plans(repo_factory, tmp_path):
    """I4: a plan the controller marked blocked must never reach preparation."""
    repo = repo_factory()
    baseline = commit_file(repo, "base.txt", "base", "baseline")
    head = commit_file(repo, "one.txt", "1", "first\n\nMilestone-ID: 42")
    planner = ReleasePlanner(
        repo,
        mr_provider=lambda sha: [],
        milestone_descriptions={42: "test milestone"},
        readiness=lambda milestone_id: (False, "not ready"),
    )
    plan = planner.plan([42], baseline, head, stable_base=baseline)
    assert plan.blocked
    with pytest.raises(PrepareError, match="blocked"):
        prepare(plan, repo, tmp_path / "worktree")


def test_prepare_requires_stable_base_descending_from_baseline(repo_factory, tmp_path):
    """I4: a self-declared stable base that does not descend from the
    baseline must be rejected, not silently used."""
    repo = repo_factory()
    baseline = commit_file(repo, "base.txt", "base", "baseline")
    head = commit_file(repo, "one.txt", "1", "first\n\nMilestone-ID: 42")
    other = repo_factory(name="other")
    alien_base = commit_file(other, "x.txt", "x", "alien base")
    plan = make_plan(repo, baseline, head, stable_base=alien_base)
    with pytest.raises(PrepareError, match="descend"):
        prepare(plan, repo, tmp_path / "worktree")


def test_prepare_records_full_provenance_in_the_ledger(repo_factory, tmp_path):
    """M4: multi-MR units keep every MR; direct units record mainline 0."""
    repo = repo_factory()
    baseline = commit_file(repo, "base.txt", "base", "baseline")

    def provider(sha):
        return [
            {"iid": 240, "target_ref": "master", "source_ref": "a", "state": "merged"},
            {"iid": 241, "target_ref": "master", "source_ref": "b", "state": "merged"},
        ]

    planner = ReleasePlanner(
        repo,
        mr_provider=provider,
        milestone_descriptions={42: "test milestone"},
        readiness=lambda milestone_id: (True, "test"),
    )
    head = commit_file(repo, "one.txt", "1", "first\n\nMilestone-ID: 42")
    plan = planner.plan([42], baseline, head, stable_base=baseline)
    result = prepare(plan, repo, tmp_path / "worktree")
    worktree = tmp_path / "worktree"
    payload = json.loads(
        (worktree / ".releases" / "promotions" / f"{plan.digest()}.json").read_text()
    )
    change = payload["changes"][0]
    assert change["mr_iids"] == [240, 241]
    assert change["mainline"] == 0


def test_prepare_commits_integration_ledger_last(repo_factory, tmp_path):
    repo = repo_factory()
    baseline = commit_file(repo, "base.txt", "base", "baseline")
    head = commit_file(repo, "one.txt", "1", "first\n\nMilestone-ID: 42")
    plan = make_plan(repo, baseline, head, stable_base=baseline)
    result = prepare(plan, repo, tmp_path / "worktree")
    worktree = tmp_path / "worktree"
    ledger_files = list((worktree / ".releases" / "promotions").glob("*.json"))
    assert len(ledger_files) == 1
    payload = json.loads(ledger_files[0].read_text())
    assert payload["schema_version"] == 1
    assert payload["plan_id"] == plan.digest()
    assert payload["changes"][0]["source_sha"] == head
    assert payload["changes"][0]["promotion_commit_sha"] == result.mappings[0].promotion_commit_sha
    # the ledger commit is the tip and holds the ledger file
    tip_message = run_git(worktree, "log", "-1", "--format=%s")
    assert "promotion" in tip_message.lower()
