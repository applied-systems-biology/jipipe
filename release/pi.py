"""Pi agent adapter (#1375, Phase 6 task 6.4, brief 7).

Pi is read-only and advisory: it proposes a semver bump classification
for a change. The controller owns the schema, the arithmetic and the
policy: malformed, ambiguous, non-reproducible or unavailable output
fails closed pending a recorded human override. Decisions are persisted
once per classified source (input digest, decision, command) so a retry
never reclassifies; overrides are recorded separately and win.

The fake command helper stands in for the real agent in tests and in the
disposable-project rehearsal.
"""

import hashlib
import json
import subprocess
import sys
import time
from pathlib import Path

from release.semver import BUMP_ORDER
from release.units import ReleaseError

ALLOWED_BUMPS = BUMP_ORDER
_DECISION_FIELDS = (
    "bump",
    "reason",
    "breaking_changes",
    "compatibility_concerns",
    "requires_review",
)

# The compatibility policy the controller hands to Pi with every request
# (brief 7: Java/extension API, runtimes, node IDs, serialized workflows,
# profiles, data types, documented scientific algorithm behavior).
COMPATIBILITY_POLICY = (
    "Consider the Java and extension API surface, supported runtime and "
    "platform versions, node type IDs, serialized workflow compatibility, "
    "profile compatibility, data type compatibility, and documented "
    "scientific algorithm behavior. Bugfixes may alter numerical results; "
    "note the scientific impact where relevant. New compatible functionality "
    "is minor; ordinary fixes are none; incompatible changes are major."
)


class PiError(ReleaseError):
    """Raised when a Pi classification is unavailable, malformed,
    ambiguous or non-reproducible."""


def validate_decision(payload):
    """Validate Pi's decision strictly; returns the normalized decision."""
    if not isinstance(payload, dict):
        raise PiError(f"decision must be a JSON object, got {type(payload).__name__}")
    unknown = set(payload) - set(_DECISION_FIELDS)
    if unknown:
        raise PiError(
            f"decision carries unknown fields {sorted(unknown)}; refusing it "
            f"(allowed: {', '.join(_DECISION_FIELDS)})"
        )
    bump = payload.get("bump")
    if bump not in ALLOWED_BUMPS:
        raise PiError(
            f"decision bump {bump!r} is not allowed (allowed: {', '.join(ALLOWED_BUMPS)})"
        )
    reason = payload.get("reason")
    if not isinstance(reason, str) or not reason.strip():
        raise PiError("decision reason is missing or empty")
    for field in ("breaking_changes", "compatibility_concerns"):
        value = payload.get(field, [])
        if not isinstance(value, list) or not all(
            isinstance(entry, str) for entry in value
        ):
            raise PiError(f"decision field {field} must be a list of strings")
    requires_review = payload.get("requires_review", False)
    if not isinstance(requires_review, bool):
        raise PiError("decision field requires_review must be a boolean")
    breaking = payload.get("breaking_changes", [])
    if breaking and bump != "major":
        raise PiError(
            f"a decision declaring breaking changes requires bump 'major' "
            f"(got {bump!r}); record a reviewed override to deviate"
        )
    return {
        "bump": bump,
        "reason": reason,
        "breaking_changes": list(breaking),
        "compatibility_concerns": list(payload.get("compatibility_concerns", [])),
        "requires_review": requires_review,
    }


def invoke_pi(command, input_payload, timeout=600):
    """Run the Pi command twice over the same input; the two decisions must
    agree exactly (the dry-run reproducibility gate, #1375)."""
    decisions = []
    for run in (1, 2):
        try:
            result = subprocess.run(
                list(command),
                input=json.dumps(input_payload),
                capture_output=True,
                text=True,
                timeout=timeout,
            )
        except subprocess.TimeoutExpired:
            raise PiError(f"Pi command did not answer within {timeout}s (run {run})")
        except OSError as error:
            raise PiError(f"Pi command cannot be executed: {error}")
        if result.returncode != 0:
            raise PiError(
                f"Pi command failed with exit code {result.returncode} (run {run}): "
                f"{result.stderr.strip()[:400]}"
            )
        try:
            payload = json.loads(result.stdout)
        except ValueError:
            raise PiError(
                f"Pi output is not JSON (run {run}): {result.stdout.strip()[:200]!r}"
            )
        decisions.append(validate_decision(payload))
    if decisions[0] != decisions[1]:
        raise PiError(
            "Pi is not reproducible: two runs over the same input disagree "
            f"({decisions[0]['bump']} vs {decisions[1]['bump']}); refusing the "
            "decision rather than guessing"
        )
    return decisions[0]


def fake_pi_command(decision):
    """A stand-in Pi command for tests and the rehearsal: reads the input
    from stdin and always prints the given decision."""
    payload = json.dumps(decision)
    script = (
        "import json,sys;sys.stdin.read();"
        "print(json.dumps(json.loads(" + json.dumps(payload) + ")))"
    )
    return [sys.executable, "-c", script]


def _record_path(decision_dir, source_sha):
    return Path(decision_dir) / f"{source_sha}.json"


def _override_path(decision_dir, source_sha):
    return Path(decision_dir) / f"{source_sha}.override.json"


def _now():
    return time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime())


def save_decision_record(decision_dir, source_sha, decision, input_payload, command):
    """Persist a validated Pi decision keyed by the classified source SHA."""
    decision = validate_decision(decision)
    digest = hashlib.sha256(
        json.dumps(input_payload, sort_keys=True, separators=(",", ":")).encode("utf-8")
    ).hexdigest()
    path = _record_path(decision_dir, source_sha)
    path.parent.mkdir(parents=True, exist_ok=True)
    record = {
        "schema_version": 1,
        "source_sha": source_sha,
        "decision": decision,
        "input_digest": digest,
        "command": list(command),
        "recorded_at": _now(),
    }
    path.write_text(json.dumps(record, indent=2, sort_keys=True) + "\n")
    return path


def load_decision_record(decision_dir, source_sha):
    """Load the decision record for a source SHA; None when absent; fail
    closed on malformed or mismatched records."""
    return _load_record(_record_path(decision_dir, source_sha), source_sha, "decision")


def load_override_record(decision_dir, source_sha):
    """Load the override record for a source SHA; None when absent."""
    return _load_record(_override_path(decision_dir, source_sha), source_sha, "override")


def _load_record(path, source_sha, kind):
    if not path.is_file():
        return None
    try:
        record = json.loads(path.read_text())
    except ValueError as error:
        raise PiError(f"malformed {kind} record {path.name}: {error}") from error
    if record.get("schema_version") != 1:
        raise PiError(
            f"{kind} record {path.name} has unsupported schema_version "
            f"{record.get('schema_version')!r}"
        )
    if record.get("source_sha") != source_sha:
        raise PiError(
            f"{kind} record {path.name} is for source {record.get('source_sha')!r}, "
            f"not {source_sha!r}"
        )
    if record.get("decision"):
        validate_decision(record["decision"])
    return record


def save_override_record(decision_dir, source_sha, bump, reason, recorded_by):
    """Persist a human override in its own file; it wins over any recorded
    decision, and the model decision record stays intact (brief 7: persist
    model decision AND override)."""
    if bump not in ALLOWED_BUMPS:
        raise PiError(
            f"override bump {bump!r} is not allowed (allowed: {', '.join(ALLOWED_BUMPS)})"
        )
    if not reason or not str(reason).strip():
        raise PiError("an override requires a reason")
    if not recorded_by or not str(recorded_by).strip():
        raise PiError("an override requires who recorded it")
    path = _override_path(decision_dir, source_sha)
    path.parent.mkdir(parents=True, exist_ok=True)
    record = {
        "schema_version": 1,
        "source_sha": source_sha,
        "override": {
            "bump": bump,
            "reason": reason,
            "recorded_by": recorded_by,
        },
        "recorded_at": _now(),
    }
    path.write_text(json.dumps(record, indent=2, sort_keys=True) + "\n")
    return path


def resolve_classified_bump(decision_dir, source_sha):
    """(bump, evidence) from a recorded override or Pi decision for a
    source SHA; (None, None) when nothing is recorded. Malformed records
    fail closed."""
    override_record = load_override_record(decision_dir, source_sha)
    if override_record is not None:
        override = override_record["override"]
        return (
            override["bump"],
            "recorded override by {recorded_by}: {reason}".format(**override),
        )
    record = load_decision_record(decision_dir, source_sha)
    if record is None:
        return None, None
    decision = record.get("decision")
    if decision:
        return (
            decision["bump"],
            "recorded Pi decision (input digest {}{})".format(
                record["input_digest"][:12],
                ", requires_review" if decision.get("requires_review") else "",
            ),
        )
    return None, None


def render_release_notes(decisions, version, track):
    """Deterministic release notes from recorded decisions. Pi proposes the
    classifications; the rendering is the controller's, and the notes are
    reviewed before publishing (brief 7)."""
    lines = [f"# JIPipe {version} ({track})", ""]
    breaking = [
        (source, subject, decision)
        for source, subject, decision in decisions
        if decision.get("breaking_changes")
    ]
    if breaking:
        lines.append("## Breaking changes")
        lines.append("")
        for source, subject, decision in breaking:
            lines.append(f"- {subject}")
            for item in decision["breaking_changes"]:
                lines.append(f"  - {item}")
        lines.append("")
    lines.append("## Changes")
    lines.append("")
    for source, subject, decision in decisions:
        suffix = f": {decision['reason']}" if decision.get("reason") else ""
        lines.append(f"- {subject} ({decision['bump']}){suffix}")
    lines.append("")
    concerns = [
        (source, subject, decision)
        for source, subject, decision in decisions
        if decision.get("compatibility_concerns")
    ]
    if concerns:
        lines.append("## Compatibility notes")
        lines.append("")
        for source, subject, decision in concerns:
            for item in decision["compatibility_concerns"]:
                lines.append(f"- {item}")
        lines.append("")
    return "\n".join(lines)
