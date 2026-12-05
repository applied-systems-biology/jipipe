"""Shared git fixture helpers for the release controller tests.

All tests run real git against temporary repositories; only the GitLab
API layer is mocked.
"""

import subprocess

import pytest


def run_git(repo, *args):
    """Run a git command in repo, asserting success, returning stdout."""
    result = subprocess.run(
        ["git", "-C", str(repo), *args],
        capture_output=True,
        text=True,
    )
    if result.returncode != 0:
        raise AssertionError(f"git {' '.join(args)} failed: {result.stderr}")
    return result.stdout.strip()


def commit_file(repo, name, content, message):
    (repo / name).write_text(content)
    run_git(repo, "add", "-A")
    run_git(repo, "commit", "-q", "-m", message)
    return run_git(repo, "rev-parse", "HEAD")


def build_linear_history(repo):
    """baseline -> one direct commit; returns (baseline, head) SHAs."""
    baseline = commit_file(repo, "base.txt", "base", "baseline")
    head = commit_file(repo, "d1.txt", "d1", "direct work")
    return baseline, head


def build_standard_history(repo):
    """baseline, feature branch (2 commits), direct commit, no-ff merge, direct commit.

    Returns a dict of the interesting SHAs.
    """
    baseline = commit_file(repo, "base.txt", "base", "baseline")
    run_git(repo, "checkout", "-q", "-b", "feature")
    feature_one = commit_file(repo, "f1.txt", "f1", "feature one")
    feature_two = commit_file(repo, "f2.txt", "f2", "feature two")
    run_git(repo, "checkout", "-q", "master")
    direct = commit_file(repo, "d1.txt", "d1", "direct work")
    run_git(repo, "merge", "--no-ff", "-q", "-m", "Merge branch 'feature'", "feature")
    merge = run_git(repo, "rev-parse", "HEAD")
    head = commit_file(repo, "d2.txt", "d2", "squashed feature")
    return {
        "baseline": baseline,
        "feature_one": feature_one,
        "feature_two": feature_two,
        "direct": direct,
        "merge": merge,
        "head": head,
    }


class FakeMrProvider:
    """Maps commit SHA -> list of MR dicts, standing in for the GitLab API."""

    def __init__(self, mapping=None):
        self.mapping = mapping or {}

    def __call__(self, sha):
        return self.mapping.get(sha, [])


def nobump_mr_provider(iid=240):
    """An MR provenance provider whose MRs all carry the semver::nobump
    marker: fixtures that exercise preparation/promotion mechanics, not
    classification, get a classified plan without per-test noise."""

    def provider(sha):
        return [
            {
                "iid": iid,
                "target_ref": "master",
                "state": "merged",
                "labels": ["semver::nobump"],
            }
        ]

    return provider


def git_clone(origin, path):
    """Clone with a local commit identity: CI runners run as root without a
    global git config, and the merge simulations commit in the clone
    (review-rehearsal finding 2026-12-06: 'unable to auto-detect email
    address' failed four tests on the runner but not locally)."""
    import subprocess

    subprocess.run(["git", "clone", "-q", str(origin), str(path)], check=True)
    run_git(path, "config", "user.email", "release-test@example.com")
    run_git(path, "config", "user.name", "Release Test")
    return path


@pytest.fixture
def repo_factory(tmp_path):
    def factory(name="repo"):
        repo = tmp_path / name
        repo.mkdir()
        run_git(repo, "init", "-q", "-b", "master")
        run_git(repo, "config", "user.email", "release-test@example.com")
        run_git(repo, "config", "user.name", "Release Test")
        return repo

    return factory
