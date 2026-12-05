"""Section 12 acceptance scenarios that are pure controller logic
(plan task 3.7).

Synthetic repos with interleaved commits, merges, reverts and
multi-milestone units; mocked MR/readiness providers; a bare remote to
prove that status, plan and preparation never mutate anything remote.
"""

import json
import subprocess

import pytest

from release.planner import ReleasePlanner
from release.prepare import prepare
from release.tests.conftest import commit_file, run_git, nobump_mr_provider


class Scenario:
    """Builds an interleaved master history with a bare origin remote.

    First-parent order on master: A1(42), B1(45), A2(42), C1(99), then a
    squash-style fix F(42). Milestone ids: A=42, B=45, C=99, D=5.
    """

    def __init__(self, tmp_path):
        origin = tmp_path / "origin.git"
        subprocess.run(
            ["git", "init", "-q", "--bare", "-b", "master", str(origin)], check=True
        )
        self.repo = tmp_path / "work"
        self.repo.mkdir()
        run_git(self.repo, "init", "-q", "-b", "master")
        run_git(self.repo, "config", "user.email", "scenario@example.com")
        run_git(self.repo, "config", "user.name", "Scenario")
        run_git(self.repo, "remote", "add", "origin", str(origin))
        self.baseline = commit_file(self.repo, "base.txt", "base", "baseline")
        self.a1 = commit_file(self.repo, "a1.txt", "a1", "A one\n\nMilestone-ID: 42")
        self.b1 = commit_file(self.repo, "b1.txt", "b1", "B one\n\nMilestone-ID: 45")
        self.a2 = commit_file(self.repo, "a2.txt", "a2", "A two\n\nMilestone-ID: 42")
        self.c1 = commit_file(self.repo, "c1.txt", "c1", "C one\n\nMilestone-ID: 99")
        self.f1 = commit_file(self.repo, "f1.txt", "f1", "fix F\n\nMilestone-ID: 42")
        self.head = self.f1
        run_git(self.repo, "push", "-q", "origin", "master")

    def planner(self, ready=frozenset({42, 45, 99}), descriptions=None, ledger_dir=None, preloaded_ledger=None):
        return ReleasePlanner(
            self.repo,
            mr_provider=nobump_mr_provider(),
            milestone_descriptions=descriptions or {},
            readiness=lambda milestone_id: (
                (True, "ready") if milestone_id in ready else (False, "not ready")
            ),
            ledger_dir=ledger_dir,
            preloaded_ledger=preloaded_ledger,
        )


@pytest.fixture
def scenario(tmp_path):
    return Scenario(tmp_path)


def test_interleaved_independent_selection(scenario):
    plan = scenario.planner().plan([42], scenario.baseline, scenario.head)
    selected = [unit.sha for unit in plan.units]
    assert selected == [scenario.a1, scenario.a2, scenario.f1]
    assert scenario.b1 in plan.excluded
    assert scenario.c1 in plan.excluded


def test_merge_unit_is_one_unit_not_its_constituents(scenario, tmp_path):
    repo = scenario.repo
    run_git(repo, "checkout", "-q", "-b", "feature", scenario.baseline)
    commit_file(repo, "m1.txt", "m1", "merge part one\n\nMilestone-ID: 42")
    commit_file(repo, "m2.txt", "m2", "merge part two\n\nMilestone-ID: 42")
    run_git(repo, "checkout", "-q", "master")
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
    plan = scenario.planner().plan([42], scenario.baseline, head)
    selected = [unit.sha for unit in plan.units]
    assert selected.count(head) == 1
    all_selected = selected + [u for u in plan.excluded]
    for constituent in _commits_between(repo, scenario.baseline, head):
        if constituent in (scenario.a1, scenario.a2, scenario.f1):
            continue
        # constituent commits of the merge are not separately selected
        constituent_subject = run_git(repo, "show", "-s", "--format=%s", constituent)
        if constituent_subject.startswith("merge part"):
            assert constituent not in selected


def _commits_between(repo, baseline, head):
    output = run_git(repo, "rev-list", f"{baseline}..{head}")
    return [line for line in output.splitlines() if line]


def test_mixed_milestone_unit_blocks_until_both_ready(scenario, tmp_path):
    repo = scenario.repo
    run_git(repo, "checkout", "-q", "-b", "shared", scenario.head)
    shared = commit_file(
        repo, "shared.txt", "s", "shared work\n\nMilestone-ID: 42\nMilestone-ID: 45"
    )
    head = run_git(repo, "rev-parse", "HEAD")
    # B (45) not ready -> the shared unit blocks the whole plan
    plan = scenario.planner(ready=frozenset({42})).plan([42], scenario.baseline, head)
    assert plan.blocked
    assert any("milestone 45 not ready" in reason for reason in plan.reasons)
    # both ready -> shared unit selects A and B units together
    plan = scenario.planner(ready=frozenset({42, 45})).plan([42], scenario.baseline, head)
    selected = [unit.sha for unit in plan.units]
    assert shared in selected
    assert scenario.b1 in selected
    assert not plan.blocked


def test_transitive_coupling_pulls_all_three_milestones(scenario):
    repo = scenario.repo
    run_git(repo, "checkout", "-q", "-b", "bridge", scenario.head)
    bridge = commit_file(
        repo, "bridge.txt", "b", "bridge\n\nMilestone-ID: 42\nMilestone-ID: 45"
    )
    bridge2 = commit_file(
        repo, "bridge2.txt", "b2", "bridge two\n\nMilestone-ID: 45\nMilestone-ID: 99"
    )
    head = run_git(repo, "rev-parse", "HEAD")
    plan = scenario.planner().plan([42], scenario.baseline, head)
    assert sorted(plan.include_milestones) == [42, 45, 99]
    selected = [unit.sha for unit in plan.units]
    assert bridge in selected and bridge2 in selected
    assert scenario.c1 in selected  # C's own unit rides along
    assert scenario.b1 in selected  # B's unit rides along via coupling


def test_mixed_master_only_unit_blocks_instead_of_silent_exclusion(scenario):
    repo = scenario.repo
    run_git(repo, "checkout", "-q", "-b", "mixed", scenario.head)
    mixed = commit_file(
        repo,
        "mixed.txt",
        "m",
        "mixed unit\n\nMilestone-ID: 42\nRelease-Class: master-only\nReason: rolling infra",
    )
    head = run_git(repo, "rev-parse", "HEAD")
    plan = scenario.planner().plan([42], scenario.baseline, head)
    assert plan.blocked
    assert any("master-only-unit-with-milestones" in reason for reason in plan.reasons)
    # out of scope (milestone 5) a non-mixed unit is simply excluded
    unrelated = commit_file(repo, "d.txt", "d", "D work\n\nMilestone-ID: 5")
    head = run_git(repo, "rev-parse", "HEAD")
    plan = scenario.planner().plan([42], scenario.baseline, head)
    selected = [u.sha for u in plan.units]
    assert unrelated not in selected
    assert unrelated in plan.excluded


def test_unreleased_prerequisite_blocks_until_ready_or_published(scenario, tmp_path):
    descriptions = {
        42: "A milestone\n\n```yaml\nrelease_schema: 1\ndepends_on_milestones:\n  - 45\n```",
        45: "B milestone",
        99: "C milestone",
    }
    # B not ready and not published -> blocked
    plan = scenario.planner(ready=frozenset({42}), descriptions=descriptions).plan(
        [42], scenario.baseline, scenario.head
    )
    assert plan.blocked
    assert any("milestone 45 not ready" in reason for reason in plan.reasons)
    # B ready -> pulled into the release with its units
    plan = scenario.planner(ready=frozenset({42, 45}), descriptions=descriptions).plan(
        [42], scenario.baseline, scenario.head
    )
    assert sorted(plan.include_milestones) == [42, 45]
    selected = [unit.sha for unit in plan.units]
    assert scenario.b1 in selected
    # B already published -> satisfied without inclusion
    planner = scenario.planner(ready=frozenset({42}), descriptions=descriptions)
    planner.published_milestones = {45}
    plan = planner.plan([42], scenario.baseline, scenario.head)
    assert not plan.blocked
    assert plan.include_milestones == [42]
    assert scenario.b1 not in [u.sha for u in plan.units]


def test_ledger_promoted_units_are_never_reselected(scenario, tmp_path):
    ledger_dir = tmp_path / "promotions"
    ledger_dir.mkdir()
    first = scenario.planner(ledger_dir=ledger_dir).plan([42], scenario.baseline, scenario.a2)
    assert not first.blocked
    prepare(first, scenario.repo, tmp_path / "wt1")
    # ledger was generated inside the worktree; simulate it landing on stable
    ledger_file = list((tmp_path / "wt1" / ".releases" / "promotions").glob("*.json"))[0]
    (ledger_dir / ledger_file.name).write_text(ledger_file.read_text())
    # a later plan of the same milestone selects only the new units
    plan = scenario.planner(ledger_dir=ledger_dir).plan([42], scenario.baseline, scenario.head)
    selected = [unit.sha for unit in plan.units]
    assert scenario.a1 not in selected
    assert scenario.a2 not in selected
    assert scenario.f1 in selected


def test_unrelated_master_progress_keeps_selected_scope(scenario):
    before = scenario.planner().plan([42], scenario.baseline, scenario.head)
    repo = scenario.repo
    run_git(repo, "checkout", "-q", "-b", "unrelated", scenario.head)
    commit_file(repo, "d.txt", "d", "D work\n\nMilestone-ID: 5")
    run_git(repo, "checkout", "-q", "master")
    run_git(repo, "merge", "-q", "--ff-only", "unrelated")
    head = run_git(repo, "rev-parse", "HEAD")
    after = scenario.planner().plan([42], scenario.baseline, head)
    assert [u.sha for u in before.units] == [u.sha for u in after.units]
    assert head in after.excluded


def test_new_change_in_selected_milestone_changes_the_plan(scenario):
    before = scenario.planner().plan([42], scenario.baseline, scenario.head)
    repo = scenario.repo
    new_unit = commit_file(repo, "a3.txt", "a3", "A three\n\nMilestone-ID: 42")
    after = scenario.planner().plan([42], scenario.baseline, new_unit)
    assert new_unit in [u.sha for u in after.units]
    assert before.digest() != after.digest()


def test_blocked_only_unit_of_selected_milestone_blocks_the_plan(repo_factory):
    """C1 regression: when a selected milestone's only unit is blocked, the
    plan must be blocked - never a silent READY with no units."""
    repo = repo_factory()
    baseline = commit_file(repo, "base.txt", "base", "baseline")
    # the ONLY unit of milestone 42 is blocked (mixed master-only)
    head = commit_file(
        repo,
        "mixed.txt",
        "m",
        "mixed unit\n\nMilestone-ID: 42\nRelease-Class: master-only\nReason: rolling infra",
    )
    planner = ReleasePlanner(
        repo,
        mr_provider=lambda sha: [],
        milestone_descriptions={},
        readiness=lambda milestone_id: (True, "test"),
    )
    plan = planner.plan([42], baseline, head)
    assert plan.blocked, "a selected milestone whose only unit is blocked must block the plan"
    assert any("master-only-unit-with-milestones" in reason for reason in plan.reasons)


def test_cross_milestone_explicit_revert_blocks_for_review(scenario):
    """M1: a revert that explicitly declares a different milestone than its
    original couples the two and requires review before promotion."""
    repo = scenario.repo
    run_git(repo, "checkout", "-q", "-b", "reverter", scenario.head)
    original = scenario.a2
    revert = commit_file(
        repo,
        "a2.txt",
        "",
        "Revert \"A two\"\n\nThis reverts commit "
        + original
        + ".\n\nMilestone-ID: 45",
    )
    head = run_git(repo, "rev-parse", "HEAD")
    plan = scenario.planner().plan([42], scenario.baseline, head)
    assert plan.blocked
    assert any("cross-milestone revert" in reason for reason in plan.reasons)


def test_candidate_milestone_missing_from_descriptions_fails_closed(scenario):
    """M5: a closed/deleted milestone must not silently lose its dependency
    declarations; a candidate unit's milestone absent from a non-empty
    milestone description source is a hard error."""
    plan_maker = scenario.planner(descriptions={45: "only B is described"})
    with pytest.raises(Exception, match="milestone 42"):
        plan_maker.plan([42], scenario.baseline, scenario.head)


def test_status_plan_prepare_never_mutate_the_remote(scenario, tmp_path):
    def remote_refs():
        return subprocess.run(
            ["git", "-C", str(scenario.repo), "ls-remote", "origin"],
            capture_output=True,
            text=True,
            check=True,
        ).stdout

    before = remote_refs()
    planner = scenario.planner()
    planner.status(scenario.baseline, scenario.head)
    plan = planner.plan([42], scenario.baseline, scenario.head)
    prepare(plan, scenario.repo, tmp_path / "wt")
    assert remote_refs() == before


def test_plan_reads_the_promotion_ledger_from_the_stable_ref(scenario, tmp_path):
    """Rehearsal finding 2026-12-06: the promotion ledger lives on stable;
    `release plan --stable-base <ref>` excludes the units that ledger
    already promotes, so the SECOND promotion replays only new work."""
    import json as _json

    from release.ledger import IntegrationLedger
    from release.tests.conftest import run_git

    # round 1 promoted A1 through a plan whose ledger landed on stable
    plan1 = scenario.planner().plan([42], scenario.baseline, scenario.a1)
    assert [u.sha for u in plan1.units] == [scenario.a1]
    run_git(scenario.repo, "push", "-q", "origin", f"{scenario.a1}:refs/heads/stable")
    # stable carries the ledger (as a promotion merge would): commit it on
    # the stable branch, not on master
    run_git(scenario.repo, "checkout", "-q", "stable")
    scenario.repo.joinpath(".releases", "promotions").mkdir(parents=True, exist_ok=True)
    ledger = {
        "schema_version": 1,
        "plan_id": "plan-1",
        "baseline_sha": scenario.baseline,
        "master_sha": scenario.a1,
        "stable_base_sha": scenario.baseline,
        "milestone_ids": [42],
        "changes": [
            {
                "source_sha": scenario.a1,
                "kind": "direct",
                "mainline": 0,
                "mr_iid": None,
                "milestone_ids": [42],
                "promotion_commit_sha": "f" * 40,
            }
        ],
    }
    (
        scenario.repo.joinpath(".releases", "promotions", "plan-1.json")
    ).write_text(_json.dumps(ledger))
    run_git(scenario.repo, "add", "-A")
    run_git(
        scenario.repo, "commit", "-q", "--allow-empty", "-m", "promotion: ledger"
    )
    run_git(scenario.repo, "checkout", "-q", "master")
    # master moved on with a second unit
    head = commit_file(scenario.repo, "a3.txt", "a3", "A three\n\nMilestone-ID: 42")
    # the planner reads the ledger from the stable REF, not the tree
    preloaded = IntegrationLedger.load_from_git(scenario.repo, "stable")
    plan2 = scenario.planner(preloaded_ledger=preloaded).plan(
        [42], scenario.baseline, head, stable_base="stable"
    )
    # only the NEW milestone-42 units (A2, F1, A3) replay; A1 is excluded
    # by the ledger that stable carries
    assert [u.sha for u in plan2.units] == [scenario.a2, scenario.f1, head]
    assert scenario.a1 not in [u.sha for u in plan2.units]
    assert "already promoted (ledger)" in plan2.excluded[scenario.a1]
