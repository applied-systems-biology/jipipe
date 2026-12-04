"""Tests for the integration ledger replay (plan task 3.5, brief 5.4).

The ledger lives in stable at .releases/promotions/<plan-id>.json and
records the exact source units integrated into stable. Replay must
fail closed on schema violations and duplicate accounting; before the
bootstrap there is no stable branch, so an empty directory yields an
empty state.
"""

import json

import pytest

from release.ledger import IntegrationLedger, LedgerError


def write_plan(directory, plan_id, changes):
    payload = {
        "schema_version": 1,
        "plan_id": plan_id,
        "baseline_sha": "a" * 40,
        "master_sha": "b" * 40,
        "stable_base_sha": "c" * 40,
        "milestone_ids": [42],
        "changes": changes,
    }
    (directory / f"{plan_id}.json").write_text(json.dumps(payload, indent=2))


def change(source_sha, **overrides):
    entry = {
        "source_sha": source_sha,
        "kind": "merge-delta",
        "mainline": 1,
        "mr_iid": 240,
        "milestone_ids": [42],
        "promotion_commit_sha": "d" * 40,
    }
    entry.update(overrides)
    return entry


def test_empty_directory_yields_empty_state(tmp_path):
    state = IntegrationLedger.load(tmp_path)
    assert state.promoted_source_shas == set()
    assert state.plan_ids == []


def test_valid_ledger_is_replayed(tmp_path):
    write_plan(tmp_path, "plan-a", [change("1" * 40), change("2" * 40, kind="direct")])
    state = IntegrationLedger.load(tmp_path)
    assert state.plan_ids == ["plan-a"]
    assert state.promoted_source_shas == {"1" * 40, "2" * 40}


def test_multiple_plans_accumulate(tmp_path):
    write_plan(tmp_path, "plan-a", [change("1" * 40)])
    write_plan(tmp_path, "plan-b", [change("3" * 40)])
    state = IntegrationLedger.load(tmp_path)
    assert state.plan_ids == ["plan-a", "plan-b"]
    assert len(state.promoted_source_shas) == 2


def test_source_sha_accounted_twice_fails_closed(tmp_path):
    write_plan(tmp_path, "plan-a", [change("1" * 40)])
    write_plan(tmp_path, "plan-b", [change("1" * 40)])
    with pytest.raises(LedgerError, match="already accounted"):
        IntegrationLedger.load(tmp_path)


def test_wrong_schema_version_fails_closed(tmp_path):
    payload = {
        "schema_version": 99,
        "plan_id": "plan-a",
        "changes": [],
    }
    (tmp_path / "plan-a.json").write_text(json.dumps(payload))
    with pytest.raises(LedgerError, match="schema_version"):
        IntegrationLedger.load(tmp_path)


def test_missing_required_field_fails_closed(tmp_path):
    payload = {
        "schema_version": 1,
        "plan_id": "plan-a",
        "changes": [{"source_sha": "1" * 40}],
    }
    (tmp_path / "plan-a.json").write_text(json.dumps(payload))
    with pytest.raises(LedgerError, match="missing"):
        IntegrationLedger.load(tmp_path)


def test_malformed_json_fails_closed(tmp_path):
    (tmp_path / "broken.json").write_text("{not json")
    with pytest.raises(LedgerError, match="broken.json"):
        IntegrationLedger.load(tmp_path)


def test_non_json_file_is_ignored(tmp_path):
    (tmp_path / "README.md").write_text("prose")
    state = IntegrationLedger.load(tmp_path)
    assert state.plan_ids == []
