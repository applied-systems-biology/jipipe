"""Classification integration (Phase 6 task 6.4, design 3.2.6).

A unit's required bump comes from its MR's `semver::*` marker; when the
marker is missing, a recorded Pi decision (or a recorded human override)
from the classifications directory decides; with neither, the plan blocks
instead of guessing. The bumps ride the plan in first-parent order; the
promotion replays them onto stable's POM base.
"""

import pytest

from release.planner import ReleasePlanner
from release.pi import save_decision_record, save_override_record, validate_decision
from release.tests.conftest import commit_file


def make_planner(repo, decision_dir=None):
    return ReleasePlanner(
        repo,
        mr_provider=lambda sha: [],
        milestone_descriptions={42: "test milestone"},
        readiness=lambda milestone_id: (True, "test: ready"),
        decision_dir=decision_dir,
    )


def base_history(repo):
    baseline = commit_file(repo, "base.txt", "base", "baseline")
    head = commit_file(repo, "one.txt", "1", "work\n\nMilestone-ID: 42")
    return baseline, head


def labeled_provider(labels):
    def provider(sha):
        return [{"iid": 240, "target_ref": "master", "state": "merged", "labels": labels}]

    return provider


def test_semver_marker_label_sets_the_unit_bump(repo_factory):
    repo = repo_factory()
    baseline, head = base_history(repo)
    planner = ReleasePlanner(
        repo,
        mr_provider=labeled_provider(["semver::minor"]),
        milestone_descriptions={42: "test milestone"},
        readiness=lambda milestone_id: (True, "test: ready"),
    )
    plan = planner.plan([42], baseline, head)
    assert plan.bumps[head] == "minor"
    assert "semver::minor" in plan.bump_evidence[head]


def test_nobump_marker_maps_to_none(repo_factory):
    repo = repo_factory()
    baseline, head = base_history(repo)
    planner = ReleasePlanner(
        repo,
        mr_provider=labeled_provider(["semver::nobump"]),
        milestone_descriptions={42: "test milestone"},
        readiness=lambda milestone_id: (True, "test: ready"),
    )
    plan = planner.plan([42], baseline, head)
    assert plan.bumps[head] == "none"


def test_conflicting_markers_block_the_plan(repo_factory):
    """One MR says major, another says minor: fail closed, never guess."""
    repo = repo_factory()
    baseline = commit_file(repo, "base.txt", "base", "baseline")
    head = commit_file(repo, "one.txt", "1", "work\n\nMilestone-ID: 42")
    planner = ReleasePlanner(
        repo,
        mr_provider=lambda sha: [
            {"iid": 240, "target_ref": "master", "state": "merged", "labels": ["semver::major"]},
            {"iid": 241, "target_ref": "master", "state": "merged", "labels": ["semver::minor"]},
        ],
        milestone_descriptions={42: "test milestone"},
        readiness=lambda milestone_id: (True, "test: ready"),
    )
    plan = planner.plan([42], baseline, head)
    assert plan.blocked
    assert any("conflicting" in reason for reason in plan.reasons)


def test_recorded_pi_decision_classifies_unlabeled_units(repo_factory, tmp_path):
    repo = repo_factory()
    baseline, head = base_history(repo)
    save_decision_record(
        tmp_path,
        head,
        validate_decision({"bump": "major", "reason": "removes a public API"}),
        input_payload={"files": ["one.txt"]},
        command=["pi"],
    )
    plan = make_planner(repo, decision_dir=tmp_path).plan([42], baseline, head)
    assert plan.bumps[head] == "major"
    assert "decision" in plan.bump_evidence[head]


def test_recorded_override_classifies_unlabeled_units(repo_factory, tmp_path):
    repo = repo_factory()
    baseline, head = base_history(repo)
    save_override_record(
        tmp_path, head, bump="none", reason="reviewed: docs only", recorded_by="maintainer"
    )
    plan = make_planner(repo, decision_dir=tmp_path).plan([42], baseline, head)
    assert plan.bumps[head] == "none"
    assert "override" in plan.bump_evidence[head]


def test_unclassified_unit_blocks_the_plan(repo_factory, tmp_path):
    repo = repo_factory()
    baseline, head = base_history(repo)
    plan = make_planner(repo, decision_dir=tmp_path).plan([42], baseline, head)
    assert plan.blocked
    assert any("classification required" in reason for reason in plan.reasons)
    assert plan.bumps[head] is None
