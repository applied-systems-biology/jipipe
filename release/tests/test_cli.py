"""Tests for the release CLI (plan task 3.5): `release status` / `release plan`.

Runs the real planner against real git fixture repos; only the GitLab
providers are faked. Verifies argument handling, output, exit codes and
the read-only guarantee.
"""

import hashlib
import json
from pathlib import Path
import subprocess
import sys

import pytest

from release.cli import main
from release.planner import ReleasePlanner
from release.tests.conftest import commit_file, nobump_mr_provider


def make_planner(repo, readiness=None, ledger_dir=None):
    return ReleasePlanner(
        repo,
        mr_provider=nobump_mr_provider(),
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
        "--stable-base",
        baseline,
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


def test_validate_mr_accepts_a_valid_ledger(tmp_path, capsys):
    import json

    ledger_dir = tmp_path / "promotions"
    ledger_dir.mkdir()
    payload = {
        "schema_version": 1,
        "plan_id": "plan-a",
        "baseline_sha": "a" * 40,
        "master_sha": "b" * 40,
        "stable_base_sha": "c" * 40,
        "milestone_ids": [42],
        "changes": [
            {
                "source_sha": "1" * 40,
                "kind": "merge-delta",
                "mainline": 1,
                "mr_iid": 240,
                "milestone_ids": [42],
                "promotion_commit_sha": "d" * 40,
            }
        ],
    }
    (ledger_dir / "plan-a.json").write_text(json.dumps(payload, indent=2))
    code = main(["validate-mr", "--ledger-dir", str(ledger_dir)])
    assert code == 0
    out = capsys.readouterr().out
    assert "plan-a" in out
    assert "1 integrated unit" in out


def test_validate_mr_fails_without_a_ledger(tmp_path, capsys):
    missing = tmp_path / "promotions"
    code = main(["validate-mr", "--ledger-dir", str(missing)])
    assert code == 1
    assert "no promotion ledger" in capsys.readouterr().err


def test_validate_mr_fails_on_a_broken_ledger(tmp_path, capsys):
    ledger_dir = tmp_path / "promotions"
    ledger_dir.mkdir()
    (ledger_dir / "broken.json").write_text("{not json")
    code = main(["validate-mr", "--ledger-dir", str(ledger_dir)])
    assert code == 1
    assert "broken.json" in capsys.readouterr().err


def test_validate_mr_runs_without_pyyaml(tmp_path):
    """Regression (review 2026-12-06): validate_promotion runs on
    python:3.12-slim, which has no PyYAML; the validate-mr path must not
    import the planner stack (release/coupling imports yaml)."""
    import json
    import subprocess
    import sys

    ledger_dir = tmp_path / ".releases" / "promotions"
    ledger_dir.mkdir(parents=True)
    (ledger_dir / "plan-1.json").write_text(
        json.dumps(
            {
                "schema_version": 1,
                "plan_id": "plan-1",
                "baseline_sha": "b",
                "master_sha": "m",
                "stable_base_sha": "s",
                "milestone_ids": [42],
                "changes": [
                    {
                        "source_sha": "aaa",
                        "kind": "direct",
                        "mainline": 0,
                        "mr_iid": None,
                        "milestone_ids": [42],
                        "promotion_commit_sha": "bbb",
                    }
                ],
            }
        )
    )
    script = (
        "import sys; sys.modules['yaml'] = None; "
        "from release.cli import main; "
        f"sys.exit(main(['validate-mr', '--ledger-dir', {str(ledger_dir)!r}]))"
    )
    repo_root = Path(__file__).resolve().parents[2]
    result = subprocess.run(
        [sys.executable, "-c", script],
        capture_output=True,
        text=True,
        cwd=str(repo_root),
    )
    assert result.returncode == 0, result.stderr
    assert "PASS" in result.stdout


def test_classify_rejects_short_source_shas(repo_factory, tmp_path):
    """Rehearsal finding 2026-12-06: a record keyed by a short SHA can never
    match the planner's full-SHA lookup; classify refuses instead of
    writing a dead record."""
    from release.cli import main

    exit_code = main(
        [
            "classify",
            "--repo",
            str(repo_factory()),
            "--source-sha",
            "9d7d94016db7",
            "--override-bump",
            "none",
            "--override-reason",
            "x",
            "--recorded-by",
            "t",
            "--decision-dir",
            str(tmp_path),
        ]
    )
    assert exit_code == 2
    assert list(tmp_path.glob("*.json")) == []
    assert list(tmp_path.glob("*.override.json")) == []
