"""The per-MR version reconciler (design 3.2, task 5.3).

Real git against temporary repositories; the contracts pinned here are
the ones the maintainer decided on 2026-12-06: label-only bumps (no Pi),
fail closed on missing or conflicting markers, bot commits that touch
version lines only, and the fixpoint that lets the rerun pass.
"""
import subprocess

import pytest

from release.reconcile import (
    ReconcileError,
    apply,
    main,
    marker_bump,
    plan,
    push,
    reconcile,
)
from release.tests.conftest import run_git


@pytest.fixture
def world(tmp_path, repo_factory):
    """A repo with a bare origin: master at 6.0.0-SNAPSHOT, a feature
    branch one commit ahead (still 6.0.0-SNAPSHOT)."""
    repo = repo_factory()
    (repo / "pom.xml").write_text(
        '<project xmlns="http://maven.apache.org/POM/4.0.0">\n'
        "<modelVersion>4.0.0</modelVersion>\n"
        "<groupId>org.hkijena</groupId><artifactId>jipipe</artifactId>\n"
        "<version>6.0.0-SNAPSHOT</version></project>\n"
    )
    run_git(repo, "add", "-A")
    run_git(repo, "commit", "-q", "-m", "baseline")
    origin = tmp_path / "origin.git"
    subprocess.run(
        ["git", "clone", "--bare", "-q", str(repo), str(origin)], check=True
    )
    run_git(repo, "remote", "add", "origin", str(origin))
    run_git(repo, "push", "-q", "origin", "master")
    run_git(repo, "checkout", "-q", "-b", "feature")
    (repo / "feature.txt").write_text("feature\n")
    run_git(repo, "add", "-A")
    run_git(repo, "commit", "-q", "-m", "feature work")
    run_git(repo, "push", "-q", "origin", "feature")
    run_git(repo, "fetch", "-q", "origin")
    return {"repo": repo, "origin": origin}


def test_marker_bump_maps_and_conflicts_fail():
    assert marker_bump(["semver::minor"]) == ("minor", "semver::minor")
    assert marker_bump(["semver::nobump"]) == ("none", "semver::nobump")
    assert marker_bump(["semver::none"]) == ("none", "semver::none")
    assert marker_bump(["bug", "semver::major"]) == ("major", "semver::major")
    assert marker_bump(["bug"]) is None
    assert marker_bump([]) is None
    with pytest.raises(ReconcileError, match="conflicting"):
        marker_bump(["semver::minor", "semver::major"])
    with pytest.raises(ReconcileError, match="conflicting"):
        marker_bump(["semver::nobump", "semver::none", "semver::minor"])


def test_plan_requires_a_marker(world):
    with pytest.raises(ReconcileError, match="no semver::\\* marker"):
        plan(world["repo"], "origin/master", ["bug"])


def test_plan_minor_against_master(world):
    requirement = plan(world["repo"], "origin/master", ["semver::minor"])
    assert requirement["master_xy"] == "6.0"
    assert requirement["current_xy"] == "6.0"
    assert requirement["required_xy"] == "6.1"
    assert requirement["action"] == "commit"


def test_plan_is_a_fixpoint_when_the_branch_already_carries_the_base(world):
    # the branch already carries the version a minor bump requires
    from release.poms import normalize_pom_versions, read_project_version

    normalize_pom_versions(
        world["repo"], read_project_version(world["repo"]), "6.1.0-SNAPSHOT"
    )
    run_git(world["repo"], "add", "-A")
    run_git(world["repo"], "commit", "-q", "-m", "pre-bumped")
    requirement = plan(world["repo"], "origin/master", ["semver::minor"])
    assert requirement["action"] == "pass"


def test_apply_commits_version_lines_only(world):
    requirement = plan(world["repo"], "origin/master", ["semver::minor"])
    new_sha = apply(world["repo"], requirement)
    # the bot commit's diff touches only <version> lines in pom.xml
    diff = run_git(world["repo"], "show", "--unified=0", "--name-only", new_sha)
    assert diff.splitlines()[-1] == "pom.xml"
    body = run_git(world["repo"], "show", "--unified=0", new_sha, "--", "pom.xml")
    for line in body.splitlines():
        if line.startswith(("+", "-")) and not line.startswith(("+++", "---")):
            assert "<version>" in line and "</version>" in line
    from release.poms import read_project_version

    assert read_project_version(world["repo"]) == "6.1.0-SNAPSHOT"


def test_reconcile_end_to_end_pushes_and_rerun_passes(world):
    # first run: reconciles, pushes, reports the rerun
    outcome, message = reconcile(
        world["repo"],
        "feature",
        "master",
        ["semver::minor"],
        master_ref="origin/master",
        push_url=str(world["origin"]),
    )
    assert outcome == "reconciled"
    assert "rerunning" in message
    # the pushed feature branch carries the version commit
    run_git(world["repo"], "fetch", "-q", "origin")
    pushed = run_git(world["repo"], "rev-parse", "origin/feature")
    assert pushed == run_git(world["repo"], "rev-parse", "HEAD")
    # second run (the rerun): fixpoint
    outcome, message = reconcile(
        world["repo"],
        "feature",
        "master",
        ["semver::minor"],
        master_ref="origin/master",
        push_url=str(world["origin"]),
    )
    assert outcome == "pass"


def test_reconcile_skips_non_master_targets_and_promotion_sources(world):
    outcome, _ = reconcile(
        world["repo"], "feature", "stable", ["semver::minor"]
    )
    assert outcome == "skipped"
    outcome, _ = reconcile(
        world["repo"], "promotion/1234567890ab", "master", ["semver::minor"]
    )
    assert outcome == "skipped"


def test_reconcile_nobump_demands_masters_current_base(world):
    # master moved to 6.1 after a minor merge; a later nobump MR branched
    # from the old base must be reconciled UP to master's base
    run_git(world["repo"], "checkout", "-q", "master")
    from release.poms import normalize_pom_versions, read_project_version

    normalize_pom_versions(
        world["repo"], read_project_version(world["repo"]), "6.1.0-SNAPSHOT"
    )
    run_git(world["repo"], "add", "-A")
    run_git(world["repo"], "commit", "-q", "-m", "master advanced")
    run_git(world["repo"], "push", "-q", "origin", "master")
    run_git(world["repo"], "fetch", "-q", "origin")
    run_git(world["repo"], "checkout", "-q", "feature")
    outcome, _ = reconcile(
        world["repo"],
        "feature",
        "master",
        ["semver::nobump"],
        master_ref="origin/master",
        push_url=str(world["origin"]),
    )
    assert outcome == "reconciled"
    from release.poms import read_project_version as rp

    assert rp(world["repo"]) == "6.1.0-SNAPSHOT"


def test_main_fails_closed_without_labels_or_fetch_sources(tmp_path, repo_factory):
    repo = repo_factory()
    (repo / "pom.xml").write_text(
        '<project xmlns="http://maven.apache.org/POM/4.0.0">'
        "<version>6.0.0-SNAPSHOT</version></project>"
    )
    run_git(repo, "add", "-A")
    run_git(repo, "commit", "-q", "-m", "x")
    exit_code = main(
        [
            "--repo",
            str(repo),
            "--source-branch",
            "feature",
            "--target-branch",
            "master",
        ]
    )
    assert exit_code == 1


def test_main_skips_with_exit_zero(world):
    exit_code = main(
        [
            "--repo",
            str(world["repo"]),
            "--source-branch",
            "feature",
            "--target-branch",
            "stable",
            "--labels",
            "semver::minor",
        ]
    )
    assert exit_code == 0


def test_main_reconciles_and_exits_nonzero_for_the_rerun(world):
    exit_code = main(
        [
            "--repo",
            str(world["repo"]),
            "--source-branch",
            "feature",
            "--target-branch",
            "master",
            "--labels",
            "semver::minor",
            "--master-ref",
            "origin/master",
        ]
    )
    # no push token: the reconciliation is computed but the push fails
    # closed with the variable instruction
    assert exit_code == 1
    from release.poms import read_project_version

    assert read_project_version(world["repo"]) == "6.1.0-SNAPSHOT"


def test_module_entrypoint_actually_invokes_main():
    # Regression (2026-12-11, caught on !300): the module defined main()
    # but never called it, so `python3 -m release.reconcile` exited 0 as a
    # silent no-op and no MR's semver marker was ever reconciled. With the
    # guard in place, a run without the required arguments fails inside
    # main() (argparse, exit code 2, usage text); without the guard the
    # module exits 0 with no output.
    import sys
    from pathlib import Path

    repo_root = Path(__file__).resolve().parents[2]
    process = subprocess.run(
        [sys.executable, "-m", "release.reconcile"],
        capture_output=True,
        text=True,
        cwd=str(repo_root),
    )
    assert process.returncode != 0
    assert "--source-branch" in process.stderr + process.stdout


def test_build_push_url_strips_embedded_job_credentials():
    # Regression (2026-12-11, first live reconciler run on !301): the push
    # URL was built by injecting the reconciler credentials into
    # CI_REPOSITORY_URL without removing its own job-token userinfo,
    # producing a double-auth URL that curl rejects.
    from release.reconcile import build_push_url

    ci_url = "https://gitlab-ci-token:JOBSECRET@gitlab.example.com/group/project.git"
    assert build_push_url(ci_url, "BOTSECRET") == (
        "https://reconciler:BOTSECRET@gitlab.example.com/group/project.git"
    )


def test_build_push_url_handles_plain_and_missing_inputs():
    from release.reconcile import build_push_url

    assert build_push_url(
        "https://gitlab.example.com/group/project.git", "BOTSECRET"
    ) == "https://reconciler:BOTSECRET@gitlab.example.com/group/project.git"
    assert build_push_url("https://host/project.git", "") is None
    assert build_push_url("git@host:group/project.git", "BOTSECRET") is None
    assert build_push_url("", "BOTSECRET") is None
