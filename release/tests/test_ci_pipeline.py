"""Structure tests for the changelog CI wiring (#1442).

The pipeline YAML is contract here: the nightly pending job must stay
schedule-only and non-blocking, and the stable publication must stamp
and create the release entry after the artifact steps."""

from pathlib import Path

import pytest

yaml = pytest.importorskip("yaml")


def _config():
    return yaml.safe_load(
        (Path(__file__).parents[2] / ".gitlab-ci.yml").read_text())


def test_changelog_pending_job_is_schedule_only_and_non_blocking():
    job = _config()["changelog_pending"]
    assert job["rules"] == [{"if": '$CI_PIPELINE_SOURCE == "schedule" && $CI_COMMIT_BRANCH == "master"'}]
    assert job["allow_failure"] is True
    assert job["stage"] == "build"
    script = "\n".join(job["script"])
    assert "pending-baseline" in script
    assert "import-range" in script
    assert "attach-covers" in script
    # an empty jq match yields the string "null", not empty output (M1)
    assert "// empty" in script
    # the version pattern must survive shell quote processing: a "\\." in
    # the YAML halves to "\." at jq and is an invalid JSON escape there,
    # which failed the filter silently (first scheduled run, 2026-12-10)
    assert 'test("^[0-9]+[.][0-9]+[.][0-9]+$")' in script


def test_git_clean_flags_keep_the_changelog_decision_cache():
    # job-local override (M3): the global clean stays strict
    job = _config()["changelog_pending"]
    assert "-e .releases/" in job["variables"]["GIT_CLEAN_FLAGS"]
    assert "-e .releases/" not in _config()["variables"]["GIT_CLEAN_FLAGS"]


# Jobs whose rules match a plain master/branch pipeline. A scheduled
# pipeline must not run any of them (a nightly full publication would be
# the result); each carries a first rule that refuses schedule sources.
SCHEDULE_EXEMPT_JOBS = [
    "jipipe_ci_base_image",
    "jipipe_base_image",
    "release_controller_test",
    "distribution_package",
    "upload_to_package_registry",
    "sync_github_repo",
    "upload_to_github_prerelease",
    "docker_build_push",
]


def test_schedule_pipelines_only_run_the_changelog_job():
    cfg = _config()
    for name in SCHEDULE_EXEMPT_JOBS:
        first = (cfg[name].get("rules") or [{}])[0]
        assert (first.get("if") == '$CI_PIPELINE_SOURCE == "schedule"'
                and first.get("when") == "never"), name
    # feature branches are not master: the exclusion is theirs to carry too
    rule = _config()["feature_branch_package"]["rules"][0]
    assert rule["if"] == '$CI_COMMIT_BRANCH != "master" && $CI_COMMIT_BRANCH != "stable"'


def test_stable_publication_split_jobs():
    """The stable publication is five independent jobs (user directive
    2026-12-11): the build, the primary GitHub release, the GitLab mirror
    (allow_failure - a GitLab/proxy outage must not fail the release),
    docker, and the changelog. The monolith also had no rules, so branch
    and MR pipelines published stray releases."""
    cfg = _config()
    assert "publish_stable" not in cfg

    def effective_rules(name):
        """Resolve the extends chain the way GitLab merges it."""
        job = cfg[name]
        seen = set()
        while job.get("rules") is None and job.get("extends") and job["extends"] not in seen:
            seen.add(job["extends"])
            job = cfg[job["extends"]]
        return job.get("rules")

    for name in ("publish_stable_build", "publish_github_release",
                 "publish_gitlab_mirror", "publish_docker_image",
                 "publish_stable_changelog"):
        assert effective_rules(name) == [{"if": '$CI_COMMIT_BRANCH == "stable"'}], name
    mirror = cfg["publish_gitlab_mirror"]
    assert mirror["allow_failure"] is True
    needs = [n["job"] if isinstance(n, dict) else n for n in mirror["needs"]]
    assert needs == ["publish_stable_build", "publish_github_release"]
    # the publication jobs serialize against each other across pipelines
    # (the monolith carried one resource_group; the split must not lose
    # it - concurrent publications would race on docker :latest and the
    # CMS release entries)
    for name in ("publish_github_release", "publish_gitlab_mirror",
                 "publish_docker_image", "publish_stable_changelog"):
        assert cfg[name].get("resource_group") == "jipipe-stable-publication", name
    assert cfg[".stable_publish_base"].get("retry") == 1
    github = cfg["publish_github_release"]
    github_script = "\n".join(github["script"])
    assert "gh release create" in github_script
    # the docker build receives the payload and base image as build args
    # (live finding, pipeline 3119: the TAR_GZ variable was computed but
    # never passed, so COPY put the build-context directory into
    # /tmp/jipipe.tar.gz)
    docker_script = "\n".join(cfg["publish_docker_image"]["script"])
    assert "TAR_GZ=" in docker_script
    assert '--build-arg PACKAGE_PATH="$TAR_GZ"' in docker_script
    assert '--build-arg BASE_IMAGE="$BASE_IMAGE"' in docker_script
    # the changelog entry is created after the GitHub release exists
    script = "\n".join(cfg["publish_stable_changelog"]["script"])
    assert "release.changelog stamp --version" in script
    assert "release.changelog release-entry --version" in script
