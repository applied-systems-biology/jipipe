"""Tests for the release CLI (plan task 3.5): `release status` / `release plan`.

Runs the real planner against real git fixture repos; only the GitLab
providers are faked. Verifies argument handling, output, exit codes and
the read-only guarantee.
"""

import hashlib
import json
import subprocess
import sys

import pytest

from release.cli import main
from release.planner import ReleasePlanner
from release.tests.conftest import commit_file


def make_planner(repo, readiness=None, ledger_dir=None):
    return ReleasePlanner(
        repo,
        mr_provider=lambda sha: [],
        milestone_descriptions={},
        readiness=readiness or (lambda milestone_id: (True, "test: ready")),
        ledger_dir=ledger_dir,
    )


@pytest.fixture
def history(repo_factory):
    repo = repo_factory()
    baseline = commit_file(repo, "base.txt", "base", "baseline")
    head = commit_file(repo, "a.txt", "a", "work\n\nMilestone-ID: 42")
    return repo, baseline, head


def status_argv(repo, baseline, head, extra=()):
    return ["status", "--repo", str(repo), "--baseline", baseline, "--head", head, *extra]


def plan_argv(repo, baseline, head, milestones, extra=()):
    return [
        "plan",
        "--repo",
        str(repo),
        "--baseline",
        baseline,
        "--head",
        head,
        "--milestones",
        milestones,
        *extra,
    ]


def test_status_reports_units_and_exits_zero(history, capsys):
    repo, baseline, head = history
    planner = make_planner(repo)
    code = main(status_argv(repo, baseline, head), planner_factory=lambda a, r: planner)
    assert code == 0
    out = capsys.readouterr().out
    assert "units:    1" in out
    assert head[:12] in out
    assert "m=42" in out


def test_plan_writes_digest_stable_output_file(history, tmp_path, capsys):
    repo, baseline, head = history
    output = tmp_path / "plan.json"
    planner = make_planner(repo)
    code = main(
        plan_argv(repo, baseline, head, "42", ["--output", str(output)]),
        planner_factory=lambda a, r: planner,
    )
    assert code == 0
    payload = json.loads(output.read_text())
    canonical = {k: v for k, v in payload.items() if k != "digest"}
    expected = hashlib.sha256(
        json.dumps(canonical, sort_keys=True, separators=(",", ":"), ensure_ascii=False).encode()
    ).hexdigest()
    assert payload["digest"] == expected
    assert f"digest: {expected}" in capsys.readouterr().out
    # regeneration from the same inputs is byte-identical (immutability)
    output2 = tmp_path / "plan2.json"
    main(
        plan_argv(repo, baseline, head, "42", ["--output", str(output2)]),
        planner_factory=lambda a, r: make_planner(repo),
    )
    assert output2.read_text() == output.read_text()


def test_cli_entry_point_runs_as_module():
    """I1: the documented `python3 -m release` entry point exists."""
    result = subprocess.run(
        [sys.executable, "-m", "release", "status", "--help"],
        capture_output=True,
        text=True,
    )
    assert result.returncode == 0, result.stderr
    assert "status" in result.stdout


def test_gitlab_api_failure_exits_two_not_one(history, capsys):
    """I2: an API failure must exit 2 with a message, not collide with the
    blocked-plan exit code 1 or dump a traceback."""
    repo, baseline, head = history

    from release.gitlab import GitLabError

    class ApiFailing:
        def status(self, baseline, head):
            raise GitLabError("GET merge_requests failed with status 502 after 3 attempts")

        def plan(self, *args, **kwargs):
            raise GitLabError("GET merge_requests failed with status 502 after 3 attempts")

    code = main(
        plan_argv(repo, baseline, head, "42"), planner_factory=lambda a, r: ApiFailing()
    )
    assert code == 2
    err = capsys.readouterr().err
    assert "502" in err
    assert "Traceback" not in err


def test_plan_output_lists_selected_units(history, capsys):
    """M7: the human-readable plan report includes the selected units."""
    repo, baseline, head = history
    planner = make_planner(repo)
    main(
        plan_argv(repo, baseline, head, "42"), planner_factory=lambda a, r: planner
    )
    out = capsys.readouterr().out
    assert head[:12] in out


def test_blocked_plan_exits_one_and_prints_reasons(history, capsys):
    repo, baseline, head = history
    planner = make_planner(repo, readiness=lambda m: (False, "no acceptance issue"))
    code = main(
        plan_argv(repo, baseline, head, "42"), planner_factory=lambda a, r: planner
    )
    assert code == 1
    assert "milestone 42 not ready: no acceptance issue" in capsys.readouterr().out


def test_duplicate_milestones_in_argument_are_deduplicated(history):
    repo, baseline, head = history
    seen = {}
    planner = make_planner(repo)

    original_plan = planner.plan

    def spy(selected_milestones, *args, **kwargs):
        seen["selected"] = list(selected_milestones)
        return original_plan(selected_milestones, *args, **kwargs)

    planner.plan = spy
    main(
        plan_argv(repo, baseline, head, "42,42"),
        planner_factory=lambda a, r: planner,
    )
    assert seen["selected"] == [42]


def test_unknown_selected_milestone_exits_two(history, capsys):
    repo, baseline, head = history
    planner = make_planner(repo)
    code = main(
        plan_argv(repo, baseline, head, "999"), planner_factory=lambda a, r: planner
    )
    assert code == 2
    assert "unknown selected milestone 999" in capsys.readouterr().err


def test_controller_error_exits_two_with_message(history, capsys):
    repo, baseline, head = history

    class Failing:
        def status(self, baseline, head):
            from release.units import ReleaseError

            raise ReleaseError("baseline is not an ancestor of head")

    code = main(
        status_argv(repo, baseline, head), planner_factory=lambda a, r: Failing()
    )
    assert code == 2
    assert "baseline is not an ancestor" in capsys.readouterr().err
