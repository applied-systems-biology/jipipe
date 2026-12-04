"""Tests for the first-parent integration unit enumerator (plan task 3.2).

Real git fixtures, mocked MR provenance - per the brief's test policy
(section 12: mock the API, never git).
"""

import pytest

from release.tests.conftest import (
    FakeMrProvider,
    build_linear_history,
    build_standard_history,
    commit_file,
    run_git,
)
from release.units import UnitEnumerator


def test_walk_lists_first_parent_commits_in_ancestry_order(repo_factory):
    repo = repo_factory()
    baseline, head = build_linear_history(repo)
    units = UnitEnumerator(repo).enumerate(baseline, head)
    assert [u.sha for u in units] == [head]


def test_merge_commit_is_one_atomic_merge_delta_unit(repo_factory):
    repo = repo_factory()
    shas = build_standard_history(repo)
    units = UnitEnumerator(repo).enumerate(shas["baseline"], shas["head"])
    assert [u.sha for u in units] == [shas["direct"], shas["merge"], shas["head"]]
    assert [u.kind for u in units] == ["direct", "merge-delta", "direct"]
    merge_unit = units[1]
    assert merge_unit.parents == [shas["direct"], shas["feature_two"]]
    assert merge_unit.mainline_parent == shas["direct"]


def test_mr_provenance_attached_from_provider(repo_factory):
    repo = repo_factory()
    shas = build_standard_history(repo)
    provider = FakeMrProvider(
        {
            shas["merge"]: [
                {"iid": 240, "target_ref": "master", "source_ref": "feature", "state": "merged"}
            ]
        }
    )
    units = UnitEnumerator(repo, mr_provider=provider).enumerate(
        shas["baseline"], shas["head"]
    )
    assert units[1].mr_iids == [240]
    assert units[1].mr_target_master is True
    assert units[0].mr_iids == []
    assert units[0].mr_target_master is False


def test_mr_targeting_other_branch_is_flagged_not_attached(repo_factory):
    repo = repo_factory()
    shas = build_standard_history(repo)
    provider = FakeMrProvider(
        {
            shas["merge"]: [
                {"iid": 241, "target_ref": "release/5.3", "source_ref": "feature", "state": "merged"}
            ]
        }
    )
    units = UnitEnumerator(repo, mr_provider=provider).enumerate(
        shas["baseline"], shas["head"]
    )
    assert units[1].mr_iids == [241]
    assert units[1].mr_target_master is False
    assert "mr-targets-other-branch" in units[1].flags


def test_baseline_not_on_first_parent_path_fails_closed(repo_factory):
    repo = repo_factory()
    shas = build_standard_history(repo)
    # feature_two is reachable (merge second parent) but not on the
    # first-parent chain of head, so it must be rejected as a baseline.
    with pytest.raises(Exception, match="first-parent"):
        UnitEnumerator(repo).enumerate(shas["feature_two"], shas["head"])


def test_baseline_not_ancestor_fails_closed(repo_factory):
    repo = repo_factory()
    other = repo_factory(name="other")
    baseline, _ = build_linear_history(repo)
    # different content so the SHAs cannot collide across the two repos
    commit_file(other, "base.txt", "different content", "baseline")
    head = commit_file(other, "d1.txt", "d1", "direct work")
    with pytest.raises(Exception, match="ancestor"):
        UnitEnumerator(repo).enumerate(baseline, head)


def test_octopus_merge_is_flagged(repo_factory):
    repo = repo_factory()
    baseline = commit_file(repo, "base.txt", "base", "baseline")
    run_git(repo, "checkout", "-q", "-b", "b1")
    commit_file(repo, "b1.txt", "b1", "branch one")
    run_git(repo, "checkout", "-q", "master")
    run_git(repo, "checkout", "-q", "-b", "b2")
    commit_file(repo, "b2.txt", "b2", "branch two")
    run_git(repo, "checkout", "-q", "master")
    # master needs its own commit so the merge cannot fast-forward; only
    # then does git create a true 3-parent octopus merge
    commit_file(repo, "m.txt", "m", "master work")
    run_git(repo, "merge", "-q", "-m", "octopus merge", "b1", "b2")
    head = run_git(repo, "rev-parse", "HEAD")
    units = UnitEnumerator(repo).enumerate(baseline, head)
    assert len(units) == 2
    assert units[0].kind == "direct"
    assert units[1].kind == "octopus"
    assert len(units[1].parents) == 3
    assert "octopus" in units[1].flags


def test_ff_introduced_commits_keep_their_own_provenance(repo_factory):
    repo = repo_factory()
    baseline = commit_file(repo, "base.txt", "base", "baseline")
    run_git(repo, "checkout", "-q", "-b", "feature")
    first = commit_file(repo, "f1.txt", "f1", "feature one")
    second = commit_file(repo, "f2.txt", "f2", "feature two")
    run_git(repo, "checkout", "-q", "master")
    run_git(repo, "merge", "-q", "--ff-only", "feature")
    head = run_git(repo, "rev-parse", "HEAD")
    provider = FakeMrProvider(
        {
            first: [{"iid": 250, "target_ref": "master", "source_ref": "feature"}],
            second: [{"iid": 250, "target_ref": "master", "source_ref": "feature"}],
        }
    )
    units = UnitEnumerator(repo, mr_provider=provider).enumerate(baseline, head)
    assert len(units) == 2
    assert all(u.kind == "direct" for u in units)
    assert all(u.mr_iids == [250] for u in units)


def test_changed_files_of_merge_delta_cover_both_feature_commits(repo_factory):
    repo = repo_factory()
    shas = build_standard_history(repo)
    units = UnitEnumerator(repo).enumerate(shas["baseline"], shas["head"])
    merge_unit = units[1]
    assert merge_unit.changed_files(repo) == ["f1.txt", "f2.txt"]
    assert units[2].changed_files(repo) == ["d2.txt"]


def test_subject_and_order_are_recorded(repo_factory):
    repo = repo_factory()
    shas = build_standard_history(repo)
    units = UnitEnumerator(repo).enumerate(shas["baseline"], shas["head"])
    assert units[0].order == 0
    assert units[1].order == 1
    assert units[1].subject == "Merge branch 'feature'"
