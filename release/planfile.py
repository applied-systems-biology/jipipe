"""Plan file loading (Phase 6 task 6.1, review finding M8).

A plan file is the immutable canonical form plus its digest. The loader
verifies the digest against the stored content (tamper evidence),
rebuilds the domain objects the downstream toolchain consumes
(prepare/open-mr/merge) and records the schema version. schema_version 2
is the current form (Phase 6): it carries unit and attribution flags,
attribution reasons, dependency/coupling evidence, readiness evidence and
satisfied prerequisites. schema_version 1 files stay readable for
inspection, but the write path refuses them: regenerate before use.
"""

import hashlib
import json
from pathlib import Path

from release.attribution import Attribution
from release.planner import Plan
from release.units import IntegrationUnit, ReleaseError

CURRENT_SCHEMA = 2
READABLE_SCHEMAS = (1, CURRENT_SCHEMA)

_REQUIRED_FIELDS = (
    "schema_version",
    "baseline_sha",
    "head_sha",
    "stable_base_sha",
    "selected_milestones",
    "milestone_ids",
    "units",
    "excluded",
    "reasons",
    "blocked",
    "digest",
)
_REQUIRED_UNIT_FIELDS = ("source_sha", "kind", "mainline", "subject")


class PlanError(ReleaseError):
    """Raised when a plan file is malformed, tampered with or unsupported."""


def _digest_of(body):
    canonical = json.dumps(
        body, sort_keys=True, separators=(",", ":"), ensure_ascii=False
    )
    return hashlib.sha256(canonical.encode("utf-8")).hexdigest()


def load_plan(path):
    """Load and verify a plan file; returns a Plan with schema_version set."""
    path = Path(path)
    try:
        payload = json.loads(path.read_text())
    except ValueError as error:
        raise PlanError(f"malformed plan file {path.name}: {error}") from error
    if not isinstance(payload, dict):
        raise PlanError(f"plan file {path.name} must contain an object")
    schema = payload.get("schema_version")
    if schema not in READABLE_SCHEMAS:
        raise PlanError(
            f"plan file {path.name} has unsupported schema_version {schema!r} "
            f"(readable: {READABLE_SCHEMAS})"
        )
    for name in _REQUIRED_FIELDS:
        if name not in payload:
            raise PlanError(f"plan file {path.name} missing field {name}")
    stored_digest = payload["digest"]
    body = {key: value for key, value in payload.items() if key != "digest"}
    computed = _digest_of(body)
    if computed != stored_digest:
        raise PlanError(
            f"plan file {path.name} failed its integrity check: stored digest "
            f"{stored_digest[:12]} does not match the content ({computed[:12]}); "
            "the plan was tampered with or written by an incompatible version - "
            "regenerate it"
        )
    units = []
    attributions = {}
    bumps = {}
    bump_evidence = {}
    for position, entry in enumerate(payload["units"]):
        if not isinstance(entry, dict):
            raise PlanError(f"plan file {path.name}: unit entries must be objects")
        for name in _REQUIRED_UNIT_FIELDS:
            if name not in entry:
                raise PlanError(
                    f"plan file {path.name}: unit entry missing field {name}"
                )
        unit = IntegrationUnit(
            sha=entry["source_sha"],
            # a loaded plan keeps only the mainline fact, which is all the
            # write path needs; diff-based helpers are only meaningful on
            # freshly enumerated units
            parents=[entry["source_sha"]] if entry["mainline"] else [],
            kind=entry["kind"],
            subject=entry["subject"],
            order=entry.get("order", position),
            revert_of=entry.get("revert_of"),
            mr_iids=list(entry.get("mr_iids", [])),
            flags=list(entry.get("flags", [])),
        )
        units.append(unit)
        bumps[unit.sha] = entry.get("bump")
        bump_evidence[unit.sha] = entry.get("bump_evidence")
        attributions[unit.sha] = Attribution(
            sha=unit.sha,
            milestone_ids=list(entry.get("milestone_ids", [])),
            issue_iids=list(entry.get("issue_iids", [])),
            release_class=entry.get("release_class"),
            reason=entry.get("attribution_reason"),
            mr_iids=list(entry.get("mr_iids", [])),
            flags=list(entry.get("attribution_flags", [])),
        )
    return Plan(
        baseline=payload["baseline_sha"],
        head=payload["head_sha"],
        stable_base=payload["stable_base_sha"],
        selected_milestones=list(payload["selected_milestones"]),
        include_milestones=list(payload["milestone_ids"]),
        units=units,
        attributions=attributions,
        excluded=dict(payload["excluded"]),
        blocked=bool(payload["blocked"]),
        reasons=list(payload["reasons"]),
        schema_version=schema,
        digest_stored=stored_digest,
        dependencies={
            str(milestone): list(deps)
            for milestone, deps in (payload.get("dependencies") or {}).items()
        },
        coupling_groups=[list(group) for group in (payload.get("coupling_groups") or [])],
        readiness={
            str(milestone): dict(record)
            for milestone, record in (payload.get("readiness") or {}).items()
        },
        satisfied_prerequisites=list(payload.get("satisfied_prerequisites") or []),
        bumps=bumps,
        bump_evidence=bump_evidence,
    )
