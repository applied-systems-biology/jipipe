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
            payload = _validated_plan_payload(_read_must_parse(path), path.name)
            _absorb_plan(state, payload, path.name, seen_sources)
        return state

    @staticmethod
    def load_from_git(repo, ref, directory=".releases/promotions"):
        """Load the ledger a remote ref carries (merge gate, Phase 6).

        Reads .releases/promotions/*.json from the ref's tree with the
        same validation as on-disk ledgers; an absent directory means
        nothing has been promoted yet.
        """
        import subprocess

        def git(*args):
            result = subprocess.run(
                ["git", "-C", str(repo), *args], capture_output=True, text=True
            )
            if result.returncode != 0:
                raise LedgerError(
                    f"git {' '.join(args)} failed: {result.stderr.strip()}"
                )
            return result.stdout

        # an absent directory at the ref means nothing has been promoted yet
        probe = subprocess.run(
            ["git", "-C", str(repo), "cat-file", "-e", f"{ref}:{directory}"],
            capture_output=True,
            text=True,
        )
        if probe.returncode != 0:
            return LedgerState()
        listing = git("ls-tree", "--name-only", f"{ref}:{directory}")
        state = LedgerState()
        seen_sources = {}
        for name in sorted(line for line in listing.splitlines() if line):
            if not name.endswith(".json"):
                continue
            body = git("show", f"{ref}:{directory}/{name}")
            try:
                payload = json.loads(body)
            except ValueError as error:
                raise LedgerError(
                    f"malformed ledger file {name} at {ref}: {error}"
                ) from error
            payload = _validated_plan_payload(payload, name)
            _absorb_plan(state, payload, name, seen_sources)
        return state


def _read_must_parse(path):
    try:
        return json.loads(path.read_text())
    except ValueError as error:
        raise LedgerError(f"malformed ledger file {path.name}: {error}") from error


def _validated_plan_payload(payload, name):
    """Strict per-file validation shared by on-disk and in-git ledgers."""
    if not isinstance(payload, dict):
        raise LedgerError(f"ledger file {name} must contain an object")
    if payload.get("schema_version") != 1:
        raise LedgerError(
            f"ledger file {name} has unsupported schema_version "
            f"{payload.get('schema_version')!r} (expected 1)"
        )
    for field_name in _REQUIRED_PLAN_FIELDS:
        if field_name not in payload:
            raise LedgerError(f"ledger file {name} missing field {field_name}")
    if payload["plan_id"] != Path(name).stem:
        raise LedgerError(
            f"ledger file {name} declares plan_id {payload['plan_id']!r}; "
            "file name and plan_id must match"
        )
    changes = payload["changes"]
    if not isinstance(changes, list):
        raise LedgerError(f"ledger file {name}: changes must be a list")
    return payload


def _absorb_plan(state, payload, name, seen_sources):
    plan_id = payload["plan_id"]
    if plan_id in state.plan_ids:
        raise LedgerError(f"plan {plan_id} accounted twice in the ledger")
    state.plan_ids.append(plan_id)
    for change in payload["changes"]:
        if not isinstance(change, dict):
            raise LedgerError(f"ledger file {name}: change entries must be objects")
        for field_name in _REQUIRED_CHANGE_FIELDS:
            if field_name not in change:
                raise LedgerError(
                    f"ledger file {name}: change missing field {field_name}"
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
