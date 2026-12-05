"""Tests for the Pi agent adapter (#1375, Phase 6 task 6.4, brief 7).

Pi is read-only and advisory: it proposes a semver bump classification.
The controller owns the schema, the arithmetic and the policy: malformed,
ambiguous, non-reproducible or unavailable output fails closed pending a
recorded human override. The fake command helper doubles as the adapter
for the disposable-project rehearsal (no real agent needed there).
"""

import json
import sys

import pytest

from release.pi import (
    PiError,
    fake_pi_command,
    invoke_pi,
    load_decision_record,
    render_release_notes,
    resolve_classified_bump,
    save_decision_record,
    save_override_record,
    validate_decision,
)


def valid_decision(**overrides):
    decision = {
        "bump": "minor",
        "reason": "Adds a backward-compatible node type",
        "breaking_changes": [],
        "compatibility_concerns": [],
        "requires_review": False,
    }
    decision.update(overrides)
    return decision


def test_validate_decision_accepts_and_normalizes():
    decision = validate_decision(valid_decision())
    assert decision["bump"] == "minor"
    assert decision["breaking_changes"] == []
    assert decision["requires_review"] is False


def test_validate_decision_rejects_unknown_fields():
    with pytest.raises(PiError, match="unknown fields"):
        validate_decision(valid_decision(suggested_version="6.1.0"))


def test_validate_decision_rejects_invalid_bump():
    with pytest.raises(PiError, match="bump"):
        validate_decision(valid_decision(bump="patch"))


def test_validate_decision_rejects_missing_reason():
    with pytest.raises(PiError, match="reason"):
        validate_decision(valid_decision(reason="   "))


def test_breaking_changes_require_major_bump():
    with pytest.raises(PiError, match="breaking"):
        validate_decision(valid_decision(bump="none", breaking_changes=["Node ID removed"]))


def test_invoke_pi_passes_input_and_returns_decision():
    script = (
        "import json,sys;"
        "payload=json.load(sys.stdin);"
        "assert payload['source_sha'] == 'abc';"
        "print(json.dumps({'bump':'minor','reason':'Adds a node',"
        "'breaking_changes':[],'compatibility_concerns':[],'requires_review':False}))"
    )
    decision = invoke_pi(
        [sys.executable, "-c", script], {"source_sha": "abc", "files": ["a.java"]}
    )
    assert decision["bump"] == "minor"


def test_invoke_pi_fails_closed_on_malformed_output():
    command = [sys.executable, "-c", "print('not json')"]
    with pytest.raises(PiError, match="not JSON"):
        invoke_pi(command, {})


def test_invoke_pi_fails_closed_on_failing_command():
    command = [sys.executable, "-c", "import sys; sys.exit(3)"]
    with pytest.raises(PiError, match="failed"):
        invoke_pi(command, {})


def test_invoke_pi_reproducibility_gate_refuses_divergent_runs(tmp_path):
    """The dry-run reproducibility gate: two invocations of the same input
    must agree exactly, else the decision is refused."""
    probe = tmp_path / "probe"
    script = (
        "import json,sys,os;"
        "payload=json.load(sys.stdin);"
        "p=payload['probe_path'];"
        "n=int(open(p).read()) if os.path.exists(p) else 0;"
        "open(p,'w').write(str(n+1));"
        "bump='minor' if n == 0 else 'major';"
        "print(json.dumps({'bump':bump,'reason':'x','breaking_changes':[],"
        "'compatibility_concerns':[],'requires_review':False}))"
    )
    with pytest.raises(PiError, match="reproducib"):
        invoke_pi([sys.executable, "-c", script], {"probe_path": str(probe)})


def test_decision_record_round_trip(tmp_path):
    decision = validate_decision(valid_decision())
    save_decision_record(
        tmp_path, "abc123", decision, input_payload={"files": ["a.java"]}, command=["pi"]
    )
    record = load_decision_record(tmp_path, "abc123")
    assert record["decision"]["bump"] == "minor"
    assert record["source_sha"] == "abc123"
    assert record["input_digest"]
    # a record for a different sha is not returned
    assert load_decision_record(tmp_path, "other") is None


def test_override_record_wins_over_decision(tmp_path):
    save_decision_record(
        tmp_path,
        "abc",
        validate_decision(valid_decision(bump="minor")),
        input_payload={},
        command=["pi"],
    )
    save_override_record(
        tmp_path,
        "abc",
        bump="none",
        reason="reviewed: maintenance-only",
        recorded_by="maintainer",
    )
    bump, evidence = resolve_classified_bump(tmp_path, "abc")
    assert bump == "none"
    assert "override" in evidence
    save_decision_record(
        tmp_path,
        "def",
        validate_decision(valid_decision(bump="major")),
        input_payload={},
        command=["pi"],
    )
    bump, evidence = resolve_classified_bump(tmp_path, "def")
    assert bump == "major"
    assert "decision" in evidence


def test_fake_pi_command_drives_invoke_pi():
    command = fake_pi_command(valid_decision(bump="major", reason="API removed"))
    decision = invoke_pi(command, {"source_sha": "x"})
    assert decision["bump"] == "major"
    assert decision["reason"] == "API removed"


def test_render_release_notes_groups_decisions():
    decisions = [
        (
            "aaa",
            "Add node X",
            validate_decision(
                valid_decision(bump="minor", reason="Adds a backward-compatible node type")
            ),
        ),
        (
            "bbb",
            "Remove node Y",
            validate_decision(
                valid_decision(
                    bump="major",
                    reason="Removes the deprecated node Y",
                    breaking_changes=["Serialized workflows referencing node Y must be updated"],
                    compatibility_concerns=["Profiles pinning node Y fail to load"],
                )
            ),
        ),
    ]
    notes = render_release_notes(decisions, version="7.0.2405", track="stable")
    assert "7.0.2405" in notes
    assert "Breaking changes" in notes
    assert "Serialized workflows" in notes
    assert "Profiles pinning" in notes
    assert "Remove node Y" in notes
    assert "Add node X" in notes
