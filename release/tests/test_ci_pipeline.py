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


def test_git_clean_flags_keep_the_changelog_decision_cache():
    # job-local override (M3): the global clean stays strict
    job = _config()["changelog_pending"]
    assert "-e .releases/" in job["variables"]["GIT_CLEAN_FLAGS"]
    assert "-e .releases/" not in _config()["variables"]["GIT_CLEAN_FLAGS"]


def test_publish_stable_stamps_and_creates_the_release_entry():
    script = "\n".join(_config()["publish_stable"]["script"])
    assert "release.changelog stamp --version" in script
    assert "release.changelog release-entry --version" in script
    assert script.index("release.changelog stamp") > script.index("GitLab Release")
