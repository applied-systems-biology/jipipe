#!/usr/bin/env bash
# Batch driver for the changelog housekeeping port (#1440, ops phase).
# Drafts items for every versioned release (merge-base ranges from
# plan-source) plus the 1.72.0 blob fallback, sequentially. Draft-only:
# nothing publishes here. Resumable: the decision cache makes re-runs
# cheap and idempotent.
set -uo pipefail

WS=/fastdata/src/jipipe-cms-website/.superpowers/sdd/2026-12-06-changelog-housekeeping-port-recovery
export JIPIPE_CHANGELOG_MIRROR="$WS/jipipe.git"
export JIPIPE_CHANGELOG_WORKDIR="$WS/work"
cd /fastdata/src/jipipe-3

RUNNER=release/changelog-podman.sh
LOGDIR="$WS/work/logs"
mkdir -p "$LOGDIR"

echo "=== plan-source refresh $(date -Is)"
"$RUNNER" plan-source --repo /mirror > "$WS/work/plan-source.json" || exit 2

python3 - "$WS/work/plan-source.json" > "$WS/work/batch.txt" <<'PYEOF'
import json
import sys

rows = json.load(open(sys.argv[1]))
for row in rows:
    # 1.72.0 has no sane baseline: blob fallback at the end
    if row["version"] and row["version"] != "1.72.0" and row["range_base"]:
        print(row["version"], row["range_base"])
PYEOF

failures=0
while read -r VERSION BASE; do
    echo "=== import $VERSION (baseline ${BASE:0:10}) $(date -Is)"
    "$RUNNER" import-range --repo /mirror --version "$VERSION" \
        --baseline "$BASE" --curated highlights --apply \
        > "$LOGDIR/import-$VERSION.log" 2>&1
    rc=$?
    echo "=== $VERSION exit=$rc"
    if [ "$rc" -ne 0 ]; then
        failures=$((failures + 1))
        tail -3 "$LOGDIR/import-$VERSION.log"
    fi
done < "$WS/work/batch.txt"

echo "=== 1.72.0 via blob fallback $(date -Is)"
"$RUNNER" import-blob --version 1.72.0 --apply \
    > "$LOGDIR/import-1.72.0.log" 2>&1
rc=$?
echo "=== 1.72.0 exit=$rc"
[ "$rc" -ne 0 ] && failures=$((failures + 1))

echo "=== attach covers $(date -Is)"
"$RUNNER" attach-covers --apply > "$LOGDIR/attach-covers.log" 2>&1
echo "=== covers exit=$?"

echo "=== verification report $(date -Is)"
"$RUNNER" report --out "$WS/work/report" > "$LOGDIR/report.log" 2>&1
echo "=== report exit=$?"

echo "=== BATCH DONE failures=$failures $(date -Is)"
