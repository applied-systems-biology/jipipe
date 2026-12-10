#!/usr/bin/env bash
# Task 9: recovery import - 5.3.0..HEAD as PENDING items (drafts only,
# nothing publishes). Baseline from the refreshed plan-source pending row
# (chain-boundary range base). Pending curated highlights come from the
# snapshot singleton (volvox blob). Finishes with pending covers and a
# refreshed verification report so one review covers both item sets.
set -uo pipefail

WS=/fastdata/src/jipipe-cms-website/.superpowers/sdd/2026-12-06-changelog-housekeeping-port-recovery
export JIPIPE_CHANGELOG_MIRROR="$WS/jipipe.git"
export JIPIPE_CHANGELOG_WORKDIR="$WS/work"
cd /fastdata/src/jipipe-3

RUNNER=release/changelog-podman.sh
LOGDIR="$WS/work/logs"
mkdir -p "$LOGDIR"

"$RUNNER" plan-source --repo /mirror > "$WS/work/plan-source.json" || exit 2
BASE=$(python3 -c "
import json, sys
rows = json.load(open('$WS/work/plan-source.json'))
pending = [r for r in rows if r['version'] is None][0]
assert pending['baseline_ok'], f'pending baseline not ok: {pending}'
print(pending['range_base'])
") || exit 2
echo "=== recovery import pending (baseline ${BASE:0:10}) $(date -Is)"
"$RUNNER" import-range --repo /mirror --pending --baseline "$BASE" --apply \
    > "$LOGDIR/recovery-pending.log" 2>&1
rc=$?
echo "=== pending exit=$rc"
tail -12 "$LOGDIR/recovery-pending.log"
# resilience (Ruman's ruling on weser): skipped groups must not abort
# the pipeline - covers and the report still run, the report shows the
# skips at the approval gate
PENDING_RC=$rc

echo "=== versioned covers re-attach (sweep wiped them; preservation fix lands with this build) $(date -Is)"
"$RUNNER" attach-covers --apply > "$LOGDIR/recovery-covers.log" 2>&1
echo "=== covers exit=$?"

echo "=== pending covers $(date -Is)"
"$RUNNER" attach-covers --pending --apply \
    > "$LOGDIR/recovery-pending-covers.log" 2>&1
echo "=== covers exit=$?"

echo "=== verification report $(date -Is)"
"$RUNNER" report --out /work/report > "$LOGDIR/final-report.log" 2>&1
echo "=== report exit=$?"
echo "=== RECOVERY IMPORT DONE pending_rc=$PENDING_RC failures tracked above $(date -Is)"
