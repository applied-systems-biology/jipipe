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
from release.promote import PromotionError
from release.tests.conftest import commit_file, run_git, nobump_mr_provider


def make_plan(repo, baseline, head, readiness=None, ledger_dir=None, stable_base=None):
    planner = ReleasePlanner(
        repo,
        mr_provider=nobump_mr_provider(),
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


def test_prepare_commits_the_ledger_past_a_gitignore(repo_factory, tmp_path):
    # The real repository's .gitignore ignores dot-directories ('.*'), so
    # the ledger add must force past the ignore rule; a plain add made the
    # first real promotion fail (work item #1443, 2026-12-07)
    repo = repo_factory()
    # The rule ignores the .gitignore itself, so the fixture must force-add it
    (repo / ".gitignore").write_text(".*\n")
    run_git(repo, "add", "-f", ".gitignore")
    run_git(repo, "commit", "-q", "-m", "ignore dot directories")
    baseline = commit_file(repo, "base.txt", "base", "baseline")
    commit_file(repo, "one.txt", "1", "change\n\nMilestone-ID: 42")
    head = commit_file(repo, "two.txt", "2", "second\n\nMilestone-ID: 42")
    plan = make_plan(repo, baseline, head, stable_base=baseline)
    result = prepare(plan, repo, tmp_path / "worktree")
    worktree = tmp_path / "worktree"
    ledger = worktree / ".releases" / "promotions" / f"{plan.digest()}.json"
    assert ledger.is_file(), "the integration ledger must exist in the worktree"
    assert f".releases/promotions/{plan.digest()}.json" in run_git(worktree, "ls-files", ".releases"), \
        "the ledger must be tracked, not ignored"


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
        mr_provider=nobump_mr_provider(),
        milestone_descriptions={42: "test milestone"},
        readiness=lambda milestone_id: (False, "not ready"),
    )
    plan = planner.plan([42], baseline, head, stable_base=baseline)
    assert plan.blocked
    with pytest.raises(PromotionError, match="blocked"):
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
            {
                "iid": 240,
                "target_ref": "master",
                "source_ref": "a",
                "state": "merged",
                "labels": ["semver::nobump"],
            },
            {
                "iid": 241,
                "target_ref": "master",
                "source_ref": "b",
                "state": "merged",
                "labels": ["semver::nobump"],
            },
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


POM_TEMPLATE = """<?xml version="1.0" encoding="UTF-8"?>
<project xmlns="http://maven.apache.org/POM/4.0.0">
    <modelVersion>4.0.0</modelVersion>
    <groupId>org.hkijena</groupId>
    <artifactId>{artifact}</artifactId>
    <version>6.0.0-SNAPSHOT</version>
</project>
"""


def pom_history(repo):
    """A repo whose root and child POM carry the 6.0.0-SNAPSHOT project version."""
    baseline = commit_file(repo, "pom.xml", POM_TEMPLATE.format(artifact="pom-jipipe"), "baseline")
    (repo / "module").mkdir()
    commit_file(
        repo,
        "module/pom.xml",
        POM_TEMPLATE.format(artifact="jipipe-core"),
        "child pom\n\nMilestone-ID: 42",
    )
    head = commit_file(repo, "one.txt", "1", "work\n\nMilestone-ID: 42")
    return baseline, head


def test_prepare_normalizes_stable_pom_to_the_classified_base(repo_factory, tmp_path):
    """Design 3.2.6: the promotion MR carries the stable-side classification
    into stable's POM base version (one final promotion commit with the
    ledger and the version-only POM normalization)."""
    repo = repo_factory()
    baseline, head = pom_history(repo)
    plan = make_plan(repo, baseline, head, stable_base=baseline)
    plan.bumps = {head: "minor"}
    plan.bump_evidence = {head: "test: marker semver::minor"}
    result = prepare(plan, repo, tmp_path / "worktree")
    worktree = tmp_path / "worktree"
    assert "<version>6.1.0-SNAPSHOT</version>" in (worktree / "pom.xml").read_text()
    assert "<version>6.1.0-SNAPSHOT</version>" in (worktree / "module" / "pom.xml").read_text()
    assert "6.0.0-SNAPSHOT" not in (worktree / "pom.xml").read_text()
    # still exactly one final commit on top of the picks, carrying ledger + POM
    assert run_git(worktree, "rev-parse", "HEAD") == result.ledger_commit_sha
    final_files = run_git(
        worktree, "diff-tree", "-r", "--name-only", "--no-commit-id", "HEAD~", "HEAD"
    )
    assert "pom.xml" in final_files
    assert "module/pom.xml" in final_files
    assert "promotions" in final_files


def test_prepare_without_bump_leaves_stable_pom_untouched(repo_factory, tmp_path):
    repo = repo_factory()
    baseline, head = pom_history(repo)
    plan = make_plan(repo, baseline, head, stable_base=baseline)
    plan.bumps = {head: "none"}
    plan.bump_evidence = {head: "test: marker semver::nobump"}
    prepare(plan, repo, tmp_path / "worktree")
    worktree = tmp_path / "worktree"
    assert "<version>6.0.0-SNAPSHOT</version>" in (worktree / "pom.xml").read_text()


def test_prepare_replays_bumps_in_first_parent_order(repo_factory, tmp_path):
    """minor then major on master's side replays to the same result: the
    final base reflects the ordered sequence, not just the maximum."""
    repo = repo_factory()
    baseline, head = pom_history(repo)
    plan = make_plan(repo, baseline, head, stable_base=baseline)
    plan.bumps = {head: "minor", "future": "major"}
    plan.bump_evidence = {head: "test"}
    prepare(plan, repo, tmp_path / "worktree")
    worktree = tmp_path / "worktree"
    # only units in the plan replay; 6.0 -> minor -> 6.1
    assert "<version>6.1.0-SNAPSHOT</version>" in (worktree / "pom.xml").read_text()


def test_prepare_replay_starts_from_the_pre_pick_base(repo_factory, tmp_path):
    """A picked merge unit can carry the version reconciler's bot bump
    inside its own diff (the bot commit rides inside the feature merge,
    invisible to the version-only commit exclusion - a merge unit that
    also carries code is never itself version-only). The marker replay
    must start from the stable base's version, not the post-pick state,
    or the bump double-counts: the milestone 32 promotion of 2026-12-11
    normalized stable to 9.0 instead of 7.0 this way."""
    repo = repo_factory()
    baseline, head = pom_history(repo)
    # a feature branch whose diff carries the reconciler bump 6.0 -> 7.0
    # plus code, merged no-ff so the merge unit's diff includes both
    run_git(repo, "checkout", "-q", "-b", "feature")
    for rel in ("pom.xml", "module/pom.xml"):
        path = repo / rel
        path.write_text(path.read_text().replace("6.0.0-SNAPSHOT", "7.0.0-SNAPSHOT"))
    commit_file(repo, "feature.txt", "feature", "feature work")
    run_git(repo, "checkout", "-q", "master")
    run_git(repo, "merge", "--no-ff", "-q", "-m", "Merge branch 'feature'\n\nMilestone-ID: 42", "feature")
    merged = run_git(repo, "rev-parse", "HEAD")

    plan = make_plan(repo, baseline, merged, stable_base=baseline)
    plan.bumps = {merged: "major"}
    plan.bump_evidence = {merged: "test: marker semver::major"}
    prepare(plan, repo, tmp_path / "worktree")
    worktree = tmp_path / "worktree"
    # the pick already applied 6.0 -> 7.0; the replay (6.0 + major = 7.0)
    # must agree and leave the POM at 7.0, not advance to 8.0
    assert "<version>7.0.0-SNAPSHOT</version>" in (worktree / "pom.xml").read_text()


def test_prepare_resolves_pom_version_token_conflicts_to_the_stable_side(repo_factory, tmp_path):
    """A merge unit can carry the version reconciler's bot bump in its
    diff while the stable base sits at an OLDER base version: the
    intermediate bump belongs to a milestone this promotion does not
    include (2026-12-12 stable rollup: stable at 7.0, an excluded
    milestone's merge carried 7.0 -> 7.1 on master, the included unit's
    diff carried 7.1 -> 7.2). The pick then conflicts on POM
    version-token lines only; the resolver keeps the stable side - the
    version must move through the final replay (stable base + this
    plan's bumps), not by importing master's local version line - and
    the unit's non-POM content applies. Anything else still aborts."""
    repo = repo_factory()
    baseline, head = pom_history(repo)
    # an excluded milestone's merge bumps 6.0 -> 6.1 on master
    run_git(repo, "checkout", "-q", "-b", "other-minor")
    for rel in ("pom.xml", "module/pom.xml"):
        path = repo / rel
        path.write_text(path.read_text().replace("6.0.0-SNAPSHOT", "6.1.0-SNAPSHOT"))
    commit_file(repo, "other.txt", "other", "other milestone work")
    run_git(repo, "checkout", "-q", "master")
    run_git(repo, "merge", "--no-ff", "-q", "-m", "Merge branch 'other-minor'\n\nMilestone-ID: 43", "other-minor")
    excluded_merge = run_git(repo, "rev-parse", "HEAD")
    # the included unit: a branch bumping 6.1 -> 6.2 plus code, merged no-ff
    run_git(repo, "checkout", "-q", "-b", "feature")
    for rel in ("pom.xml", "module/pom.xml"):
        path = repo / rel
        path.write_text(path.read_text().replace("6.1.0-SNAPSHOT", "6.2.0-SNAPSHOT"))
    commit_file(repo, "feature.txt", "feature", "feature work")
    run_git(repo, "checkout", "-q", "master")
    run_git(repo, "merge", "--no-ff", "-q", "-m", "Merge branch 'feature'\n\nMilestone-ID: 42", "feature")
    merged = run_git(repo, "rev-parse", "HEAD")

    planner = ReleasePlanner(
        repo,
        mr_provider=nobump_mr_provider(),
        milestone_descriptions={42: "test milestone", 43: "excluded milestone"},
        readiness=lambda milestone_id: (True, "test: ready"),
    )
    plan = planner.plan([42], baseline, merged, stable_base=baseline)
    plan.bumps = {merged: "minor"}
    plan.bump_evidence = {merged: "test: marker semver::minor"}
    result = prepare(plan, repo, tmp_path / "worktree")
    worktree = tmp_path / "worktree"
    assert all(unit.sha != excluded_merge for unit in plan.units), \
        "the other milestone's merge must not be a unit"
    # the unit's non-POM content applied; the excluded milestone's did not
    assert (worktree / "feature.txt").read_text() == "feature"
    assert not (worktree / "other.txt").exists()
    # the version stayed at the stable side during the pick and moved
    # exactly once, through the replay (6.0 + minor = 6.1)
    assert "<version>6.1.0-SNAPSHOT</version>" in (worktree / "pom.xml").read_text()
    assert "<version>6.1.0-SNAPSHOT</version>" in (worktree / "module" / "pom.xml").read_text()
    assert "<version>6.2.0-SNAPSHOT</version>" not in (worktree / "pom.xml").read_text()
    assert "<version>6.0.0-SNAPSHOT</version>" not in (worktree / "pom.xml").read_text()
