"""Tests for revert detection and pairing (plan task 3.5, brief 5.1).

A unit that reverts another unit must not be promoted separately from
its target when the target is unpromoted; a revert of an already
promoted (ledger-accounted) change is a new approved change and stands
alone.
"""

import pytest

from release.planner import ReleasePlanner
from release.tests.conftest import commit_file, run_git


def make_planner(repo, ledger_dir, **kwargs):
    return ReleasePlanner(
        repo,
        mr_provider=kwargs.pop("mr_provider", lambda sha: []),
        milestone_descriptions=kwargs.pop("milestone_descriptions", {}),
        readiness=kwargs.pop("readiness", lambda milestone_id: (True, "test: ready")),
        ledger_dir=ledger_dir,
        **kwargs,
    )


def test_revert_unit_records_its_target(repo_factory, tmp_path):
    repo = repo_factory()
    baseline = commit_file(repo, "base.txt", "base", "baseline")
    original = commit_file(repo, "feature.txt", "x", "add feature")
    run_git(repo, "revert", "--no-edit", original)
    head = run_git(repo, "rev-parse", "HEAD")
    planner = make_planner(repo, tmp_path)
    report = planner.status(baseline, head)
    revert_unit = report.units[-1]
    assert revert_unit.revert_of == original


def test_unresolvable_revert_reference_flags_instead_of_aborting(repo_factory, tmp_path):
    """M3: a commit merely mentioning an unresolvable revert reference must
    flag that unit, not kill the whole walk."""
    repo = repo_factory()
    baseline = commit_file(repo, "base.txt", "base", "baseline")
    head = commit_file(
        repo,
        "a.txt",
        "a",
        "mentions a revert\n\nThis reverts commit deadbeefdeadbeefdeadbeefdeadbeefdeadbeef."
        "\n\nMilestone-ID: 42",
    )
    planner = ReleasePlanner(
        repo,
        mr_provider=lambda sha: [],
        milestone_descriptions={},
        readiness=lambda milestone_id: (True, "test"),
    )
    report = planner.status(baseline, head)
    unit = report.units[-1]
    assert "unresolvable-revert-reference" in unit.flags
    plan = planner.plan([42], baseline, head)
    assert plan.blocked


def test_plan_couples_an_unpromoted_original_with_its_revert(repo_factory, tmp_path):
    repo = repo_factory()
    baseline = commit_file(repo, "base.txt", "base", "baseline")
    original = commit_file(
        repo, "feature.txt", "x", "add feature\n\nMilestone-ID: 42"
    )
    run_git(repo, "revert", "--no-edit", original)
    head = run_git(repo, "rev-parse", "HEAD")
    planner = make_planner(repo, tmp_path)
    plan = planner.plan([42], baseline, head)
    selected = [u.sha for u in plan.units]
    assert original in selected
    assert head in selected  # the revert commit


def test_revert_of_ledger_promoted_change_is_standalone(repo_factory, tmp_path):
    repo = repo_factory()
    baseline = commit_file(repo, "base.txt", "base", "baseline")
    original = commit_file(
        repo, "feature.txt", "x", "add feature\n\nMilestone-ID: 42"
    )
    run_git(repo, "revert", "--no-edit", original)
    head = run_git(repo, "rev-parse", "HEAD")
    # the original is already accounted for in stable's ledger
    import json

    ledger_payload = {
        "schema_version": 1,
        "plan_id": "earlier",
        "baseline_sha": baseline,
        "master_sha": original,
        "stable_base_sha": baseline,
        "milestone_ids": [42],
        "changes": [
            {
                "source_sha": original,
                "kind": "direct",
                "mainline": 1,
                "mr_iid": 1,
                "milestone_ids": [42],
                "promotion_commit_sha": "0" * 40,
            }
        ],
    }
    (tmp_path / "earlier.json").write_text(json.dumps(ledger_payload))
    planner = make_planner(repo, tmp_path)
    plan = planner.plan([42], baseline, head)
    selected = [u.sha for u in plan.units]
    assert selected == [head]
