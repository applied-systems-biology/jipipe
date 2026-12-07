#!/usr/bin/env bash
# Curated sweep: re-run the image-bearing releases so their curated
# highlights items collect the embedded screenshots (drafting is
# cache-hit - no LLM cost), which also retries 4.0.0's one stuck group.
set -uo pipefail

WS=/fastdata/src/jipipe-cms-website/.superpowers/sdd/2026-12-06-changelog-housekeeping-port-recovery
export JIPIPE_CHANGELOG_MIRROR="$WS/jipipe.git"
export JIPIPE_CHANGELOG_WORKDIR="$WS/work"
cd /fastdata/src/jipipe-3

RUNNER=release/changelog-podman.sh
LOGDIR="$WS/work/logs"
mkdir -p "$LOGDIR"

"$RUNNER" plan-source --repo /mirror > "$WS/work/plan-source.json" || exit 2

python3 - "$WS/work/plan-source.json" > "$WS/work/curated-baselines.txt" <<'PYEOF'
import json
import sys

# image-bearing releases (scanned from the live blobs 2026-12-06)
IMAGE_VERSIONS = {
    "5.2.0", "5.1.4", "5.1.3", "5.1.2", "5.1.1", "5.1.0", "5.0.0",
    "4.1.0", "4.0.0", "3.0.0", "2.0.0", "1.81.0", "1.80.0", "1.79.0",
    "1.78.0", "1.74.0",
}
rows = {r["version"]: r for r in json.load(open(sys.argv[1])) if r["version"]}
for version in sorted(IMAGE_VERSIONS):
    row = rows.get(version)
    if row and row["range_base"]:
        print(version, row["range_base"])
PYEOF

failures=0
while read -r VERSION BASE; do
    echo "=== curated sweep $VERSION $(date -Is)"
    "$RUNNER" import-range --repo /mirror --version "$VERSION" \
        --baseline "$BASE" --curated highlights --apply \
        > "$LOGDIR/curated-$VERSION.log" 2>&1
    rc=$?
    echo "=== $VERSION exit=$rc"
    if [ "$rc" -ne 0 ]; then
        failures=$((failures + 1))
        grep -E "\[skip\]" "$LOGDIR/curated-$VERSION.log" | head -3
    fi
done < "$WS/work/curated-baselines.txt"

echo "=== verification report $(date -Is)"
"$RUNNER" report --out /work/report > "$LOGDIR/final-report.log" 2>&1
echo "=== report exit=$?"
echo "=== CURATED SWEEP DONE failures=$failures $(date -Is)"
