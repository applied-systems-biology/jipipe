#!/usr/bin/env bash
# Recovery pass for the six failed steps of the first port batch:
# re-run 1.74.0 (kebab fix), 1.78.0/1.80.0/5.2.0 (chain-boundary baselines),
# 1.79.0 (one malformed group re-drafts), 4.0.0 (cache resumes past the
# timeout), then covers and the verification report.
set -uo pipefail

WS=/fastdata/src/jipipe-cms-website/.superpowers/sdd/2026-12-06-changelog-housekeeping-port-recovery
export JIPIPE_CHANGELOG_MIRROR="$WS/jipipe.git"
export JIPIPE_CHANGELOG_WORKDIR="$WS/work"
cd /fastdata/src/jipipe-3

RUNNER=release/changelog-podman.sh
LOGDIR="$WS/work/logs"
mkdir -p "$LOGDIR"

echo "=== plan-source refresh (chain-boundary range bases) $(date -Is)"
"$RUNNER" plan-source --repo /mirror > "$WS/work/plan-source.json" || exit 2

python3 - "$WS/work/plan-source.json" > "$WS/work/recovery-baselines.txt" <<'PYEOF'
import json
import sys

rows = {r["version"]: r for r in json.load(open(sys.argv[1])) if r["version"]}
for version in ("1.74.0", "1.78.0", "1.79.0", "1.80.0", "4.0.0", "5.2.0"):
    row = rows[version]
    if not row["range_base"]:
        print(f"MISSING {version}", file=sys.stderr)
        continue
    print(version, row["range_base"])
PYEOF

failures=0
while read -r VERSION BASE; do
    echo "=== recovery $VERSION (baseline ${BASE:0:10}) $(date -Is)"
    "$RUNNER" import-range --repo /mirror --version "$VERSION" \
        --baseline "$BASE" --curated highlights --apply \
        > "$LOGDIR/recovery-$VERSION.log" 2>&1
    rc=$?
    echo "=== $VERSION exit=$rc"
    if [ "$rc" -ne 0 ]; then
        failures=$((failures + 1))
        tail -3 "$LOGDIR/recovery-$VERSION.log"
    fi
done < "$WS/work/recovery-baselines.txt"

echo "=== attach covers $(date -Is)"
"$RUNNER" attach-covers --apply > "$LOGDIR/recovery-attach-covers.log" 2>&1
echo "=== covers exit=$?"

echo "=== verification report $(date -Is)"
"$RUNNER" report --out "$WS/work/report" > "$LOGDIR/recovery-report.log" 2>&1
echo "=== report exit=$?"

echo "=== RECOVERY DONE failures=$failures $(date -Is)"
