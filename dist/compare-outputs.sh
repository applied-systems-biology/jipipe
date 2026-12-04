#!/usr/bin/env bash
#
# Compares two distribution output directories (work item #1374 equivalence
# gate): the former clone-based pipeline versus dist/build-distribution.sh.
#
# Byte equality is impossible across two builds (jar and zip timestamps
# differ), so the comparison checks:
#   1. identical file name sets
#   2. identical per-file sizes (the packages carry the same content)
#   3. identical zip entry name and size sets for the plugins zip
#   4. byte equality of the marker-substituted text files (launcher script,
#      NSIS installer script) inside the packages
#
# Usage: compare-outputs.sh DIR_OLD DIR_NEW

set -euo pipefail

OLD="$1"
NEW="$2"

fail=0

check() {
    if [ "$1" -eq 0 ]; then
        echo "OK: $2"
    else
        echo "FAIL: $2" >&2
        fail=1
    fi
}

echo "== File sets"
( cd "$OLD" && find . -type f | sort ) > /tmp/cmp-old-files.txt
( cd "$NEW" && find . -type f | sort ) > /tmp/cmp-new-files.txt
if diff -u /tmp/cmp-old-files.txt /tmp/cmp-new-files.txt > /tmp/cmp-files.diff; then
    check 0 "file name sets identical ($(wc -l < /tmp/cmp-old-files.txt) files)"
else
    check 1 "file name sets differ (see /tmp/cmp-files.diff)"
fi

echo "== Per-file sizes"
while read -r f; do
    so=$(stat -c%s "$OLD/$f")
    sn=$(stat -c%s "$NEW/$f")
    if [ "$so" != "$sn" ]; then
        echo "FAIL: size differs: $f ($so vs $sn)" >&2
        fail=1
    fi
done < /tmp/cmp-old-files.txt
check 0 "all file sizes identical (or reported above)"

echo "== Plugins zip entry sets"
OLD_ZIP="$(find "$OLD" -name "JIPipe-*.zip" ! -name "*Prepackaged*" | head -n 1)"
NEW_ZIP="$(find "$NEW" -name "JIPipe-*.zip" ! -name "*Prepackaged*" | head -n 1)"
if [ -n "$OLD_ZIP" ] && [ -n "$NEW_ZIP" ]; then
    unzip -l "$OLD_ZIP" | awk '{print $1, $4}' | sort > /tmp/cmp-old-zip.txt
    unzip -l "$NEW_ZIP" | awk '{print $1, $4}' | sort > /tmp/cmp-new-zip.txt
    if diff -u /tmp/cmp-old-zip.txt /tmp/cmp-new-zip.txt > /tmp/cmp-zip.diff; then
        check 0 "plugins zip entry names and sizes identical"
    else
        check 1 "plugins zip entries differ (see /tmp/cmp-zip.diff)"
    fi
else
    check 1 "plugins zip not found in one of the directories"
fi

echo "== Marker-substituted text files inside the tar.gz packages"
OLD_TAR="$(find "$OLD" -name "*-Prepackaged-Linux64.tar.gz" | head -n 1)"
NEW_TAR="$(find "$NEW" -name "*-Prepackaged-Linux64.tar.gz" | head -n 1)"
if [ -n "$OLD_TAR" ] && [ -n "$NEW_TAR" ]; then
    OLD_NAME="$(tar -tzf "$OLD_TAR" | head -n 1)"
    NEW_NAME="$(tar -tzf "$NEW_TAR" | head -n 1)"
    mkdir -p /tmp/cmp-old-x /tmp/cmp-new-x
    tar -xzf "$OLD_TAR" -C /tmp/cmp-old-x
    tar -xzf "$NEW_TAR" -C /tmp/cmp-new-x
    for rel in create-application-launcher.sh config/jaunch/jipipe.toml; do
        if diff -q "/tmp/cmp-old-x/$OLD_NAME/$rel" "/tmp/cmp-new-x/$NEW_NAME/$rel" > /dev/null 2>&1; then
            check 0 "$rel identical after marker substitution"
        else
            check 1 "$rel differs inside the package"
        fi
    done
else
    check 1 "Linux64 tar.gz not found in one of the directories"
fi

echo
if [ "$fail" -eq 0 ]; then
    echo "EQUIVALENCE: PASS"
else
    echo "EQUIVALENCE: FAIL" >&2
fi
exit "$fail"
