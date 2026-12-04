"""Integration ledger replay (plan task 3.5, brief 5.4).

Stable records the source units it contains in
.releases/promotions/<plan-id>.json. Replay validates each file
strictly (schema pin, required fields, no double accounting) and fails
closed on any violation; an empty or absent directory means nothing has
been promoted yet (the pre-bootstrap state).
"""

import json
from dataclasses import dataclass, field
from pathlib import Path

from release.units import ReleaseError


class LedgerError(ReleaseError):
    """Raised when the integration ledger is missing, malformed or contradictory."""


_REQUIRED_PLAN_FIELDS = (
    "plan_id",
    "baseline_sha",
    "master_sha",
    "stable_base_sha",
    "milestone_ids",
    "changes",
)
_REQUIRED_CHANGE_FIELDS = (
    "source_sha",
    "kind",
    "mainline",
    "mr_iid",
    "milestone_ids",
    "promotion_commit_sha",
)


@dataclass
class LedgerState:
    plan_ids: list = field(default_factory=list)
    promoted_source_shas: set = field(default_factory=set)
    entries: list = field(default_factory=list)


class IntegrationLedger:
    @staticmethod
    def load(directory):
        directory = Path(directory)
        state = LedgerState()
        if not directory.is_dir():
            return state
        seen_sources = {}
        for path in sorted(directory.glob("*.json")):
            try:
                payload = json.loads(path.read_text())
            except ValueError as error:
                raise LedgerError(f"malformed ledger file {path.name}: {error}") from error
            if not isinstance(payload, dict):
                raise LedgerError(f"ledger file {path.name} must contain an object")
            if payload.get("schema_version") != 1:
                raise LedgerError(
                    f"ledger file {path.name} has unsupported schema_version "
                    f"{payload.get('schema_version')!r} (expected 1)"
                )
            for field_name in _REQUIRED_PLAN_FIELDS:
                if field_name not in payload:
                    raise LedgerError(f"ledger file {path.name} missing field {field_name}")
            plan_id = payload["plan_id"]
            if plan_id != path.stem:
                raise LedgerError(
                    f"ledger file {path.name} declares plan_id {plan_id!r}; "
                    "file name and plan_id must match"
                )
            if plan_id in state.plan_ids:
                raise LedgerError(f"plan {plan_id} accounted twice in the ledger")
            state.plan_ids.append(plan_id)
            changes = payload["changes"]
            if not isinstance(changes, list):
                raise LedgerError(f"ledger file {path.name}: changes must be a list")
            for change in changes:
                if not isinstance(change, dict):
                    raise LedgerError(f"ledger file {path.name}: change entries must be objects")
                for field_name in _REQUIRED_CHANGE_FIELDS:
                    if field_name not in change:
                        raise LedgerError(
                            f"ledger file {path.name}: change missing field {field_name}"
                        )
                source_sha = change["source_sha"]
                if source_sha in seen_sources:
                    raise LedgerError(
                        f"source sha {source_sha[:12]} already accounted in "
                        f"{seen_sources[source_sha]}; promoted units must never be "
                        "accounted twice"
                    )
                seen_sources[source_sha] = plan_id
                state.promoted_source_shas.add(source_sha)
                state.entries.append(change)
        return state
