"""Tests for the attribution resolver (plan task 3.3).

Evidence sources: the unit's commit trailers (real git
interpret-trailers --parse), the MR's milestone and description
(mocked provider), and explicit release-class declarations.
Contradictory evidence fails closed.
"""

import pytest

from release.attribution import AttributionResolver, commit_trailers
from release.tests.conftest import commit_file, run_git


def commit_with_message(repo, name, content, message):
    (repo / name).write_text(content)
    run_git(repo, "add", "-A")
    run_git(repo, "commit", "-q", "-m", message)
    return run_git(repo, "rev-parse", "HEAD")


def commit_with_trailers(repo, name, content, subject, trailer_block):
    (repo / name).write_text(content)
    run_git(repo, "add", "-A")
    run_git(repo, "commit", "-q", "-m", subject, "-m", trailer_block)
    return run_git(repo, "rev-parse", "HEAD")


def build_single_unit(repo, message_builder):
    baseline = commit_file(repo, "base.txt", "base", "baseline")
    head = message_builder(repo)
    return baseline, head


def make_provider(**overrides):
    def provider(sha):
        base = {
            "iid": 240,
            "target_ref": "master",
            "source_ref": "feature",
            "state": "merged",
            "description": "",
            "milestone": None,
        }
        base.update(overrides)
        return [base]

    return provider


def test_trailer_parsing_reads_the_trailer_block(repo_factory):
    repo = repo_factory()
    sha = commit_with_trailers(
        repo, "a.txt", "a", "add feature", "Milestone-ID: 42\nIssue: #427"
    )
    trailers = commit_trailers(repo, sha)
    assert trailers["Milestone-ID"] == ["42"]
    assert trailers["Issue"] == ["#427"]


def test_mr_milestone_only(repo_factory):
    repo = repo_factory()
    baseline, head = build_single_unit(
        repo, lambda r: commit_file(r, "a.txt", "a", "work")
    )
    resolver = AttributionResolver(repo, mr_provider=make_provider(milestone={"id": 42}))
    attribution = resolver.resolve_all(baseline, head)[head]
    assert attribution.milestone_ids == [42]
    assert attribution.release_class is None
    assert attribution.flags == []


def test_trailers_declare_multiple_milestones(repo_factory):
    repo = repo_factory()

    def build(r):
        return commit_with_trailers(
            r, "a.txt", "a", "shared work", "Milestone-ID: 42\nMilestone-ID: 45"
        )

    baseline, head = build_single_unit(repo, build)
    resolver = AttributionResolver(repo, mr_provider=make_provider())
    attribution = resolver.resolve_all(baseline, head)[head]
    assert attribution.milestone_ids == [42, 45]


def test_mr_milestone_narrower_than_trailers_unions(repo_factory):
    repo = repo_factory()

    def build(r):
        return commit_with_trailers(r, "a.txt", "a", "shared", "Milestone-ID: 42\nMilestone-ID: 45")

    baseline, head = build_single_unit(repo, build)
    resolver = AttributionResolver(repo, mr_provider=make_provider(milestone={"id": 42}))
    attribution = resolver.resolve_all(baseline, head)[head]
    assert attribution.milestone_ids == [42, 45]


def test_conflicting_mr_and_trailer_milestones_fail_closed(repo_factory):
    repo = repo_factory()

    def build(r):
        return commit_with_trailers(r, "a.txt", "a", "work", "Milestone-ID: 45")

    baseline, head = build_single_unit(repo, build)
    resolver = AttributionResolver(repo, mr_provider=make_provider(milestone={"id": 42}))
    with pytest.raises(Exception, match="milestone"):
        resolver.resolve_all(baseline, head)


def test_issue_references_from_trailers_and_description(repo_factory):
    repo = repo_factory()

    def build(r):
        return commit_with_trailers(r, "a.txt", "a", "fix", "Issue: #427")

    baseline, head = build_single_unit(repo, build)
    resolver = AttributionResolver(
        repo, mr_provider=make_provider(description="Closes #429, relates to !240")
    )
    attribution = resolver.resolve_all(baseline, head)[head]
    assert attribution.issue_iids == [427, 429]


def test_master_only_class_requires_reason(repo_factory):
    repo = repo_factory()

    def build(r):
        return commit_with_trailers(
            r,
            "ci.yml",
            "ci",
            "rolling infra",
            "Release-Class: master-only\nReason: Rolling-specific publication infrastructure",
        )

    baseline, head = build_single_unit(repo, build)
    resolver = AttributionResolver(repo, mr_provider=make_provider())
    attribution = resolver.resolve_all(baseline, head)[head]
    assert attribution.release_class == "master-only"
    assert attribution.reason == "Rolling-specific publication infrastructure"
    assert attribution.flags == []


def test_master_only_without_reason_is_flagged(repo_factory):
    repo = repo_factory()

    def build(r):
        return commit_with_trailers(r, "ci.yml", "ci", "rolling infra", "Release-Class: master-only")

    baseline, head = build_single_unit(repo, build)
    resolver = AttributionResolver(repo, mr_provider=make_provider())
    attribution = resolver.resolve_all(baseline, head)[head]
    assert attribution.release_class == "master-only"
    assert "master-only-requires-reason" in attribution.flags


def test_unknown_release_class_fails_closed(repo_factory):
    repo = repo_factory()

    def build(r):
        return commit_with_trailers(r, "a.txt", "a", "work", "Release-Class: banana")

    baseline, head = build_single_unit(repo, build)
    resolver = AttributionResolver(repo, mr_provider=make_provider())
    with pytest.raises(Exception, match="banana"):
        resolver.resolve_all(baseline, head)


def test_independent_fix_without_issue_is_flagged(repo_factory):
    repo = repo_factory()

    def build(r):
        return commit_with_trailers(r, "a.txt", "a", "fix", "Release-Class: independent-fix")

    baseline, head = build_single_unit(repo, build)
    resolver = AttributionResolver(repo, mr_provider=make_provider())
    attribution = resolver.resolve_all(baseline, head)[head]
    assert attribution.release_class == "independent-fix"
    assert "independent-fix-requires-issue" in attribution.flags


def test_non_integer_milestone_trailer_fails_closed(repo_factory):
    repo = repo_factory()

    def build(r):
        return commit_with_trailers(r, "a.txt", "a", "work", "Milestone-ID: stable")

    baseline, head = build_single_unit(repo, build)
    resolver = AttributionResolver(repo, mr_provider=make_provider())
    with pytest.raises(Exception, match="Milestone-ID"):
        resolver.resolve_all(baseline, head)


def test_unattributed_unit_is_flagged_not_dropped(repo_factory):
    repo = repo_factory()
    baseline, head = build_single_unit(
        repo, lambda r: commit_file(r, "a.txt", "a", "unattributed work")
    )
    resolver = AttributionResolver(repo, mr_provider=make_provider())
    attribution = resolver.resolve_all(baseline, head)[head]
    assert attribution.milestone_ids == []
    assert attribution.release_class is None
    assert "unattributed" in attribution.flags
