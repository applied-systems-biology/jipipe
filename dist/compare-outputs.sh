#!/usr/bin/env bash
#
# Compares two distribution output directories (work item #1374 equivalence
# gate): the former clone-based pipeline versus dist/build-distribution.sh.
#
# Byte equality is impossible between two builds: jars, zips and tar.gz
# archives carry build metadata (entry mtimes, compression order) that
# changes their compressed size. The comparison therefore works at content
# level:
#   1. identical file name sets; ./build-manifest.json exists only in the
#      new output (introduced by #1374) and is ignored
#   2. every non-archive file is compared byte-for-byte (this includes the
#      marker-substituted launcher script and jaunch config)
#   3. every jar/zip file is compared by its sorted entry name + CRC-32 set,
#      which captures the uncompressed content exactly and ignores metadata
#   4. the Prepackaged tar.gz packages are extracted and walked with rules
#      2 and 3; symlink targets are compared as well
#
# Usage: compare-outputs.sh DIR_OLD DIR_NEW
# Exit code 0 = content-equivalent, 1 = differences found.

set -euo pipefail

if [ $# -ne 2 ]; then
    echo "Usage: compare-outputs.sh DIR_OLD DIR_NEW" >&2
    exit 2
fi
OLD="$(cd "$1" && pwd)"
NEW="$(cd "$2" && pwd)"

work="$(mktemp -d "${TMPDIR:-/tmp}/compare-outputs-XXXXXX")"
cleanup() { rm -rf "$work"; }
trap cleanup EXIT

fail=0
n_byte=0
n_archive=0
n_link=0

fail_msg() {
    echo "FAIL: $1" >&2
    fail=1
}

ok_msg() {
    echo "OK: $1"
}

# Sorted "crc name" listing of a zip/jar; directories are listed as -.
zip_content_list() {
    python3 - "$1" <<'PYEOF'
import sys, zipfile
with zipfile.ZipFile(sys.argv[1]) as z:
    for info in sorted(z.infolist(), key=lambda i: i.filename):
        crc = "%08x" % info.CRC if info.CRC is not None else "--------"
        kind = "/" if info.is_dir() else ""
        print(f"{crc} {info.filename}{kind}")
PYEOF
}

# Compare one archive pair by content; on difference, show where. Jars whose
# only difference is the git build metadata in META-INF/MANIFEST.MF
# (Implementation-Build/Implementation-Date; the old flow resolves it
# against the enclosing jipipe-distribution-files clone, the new one against
# the jipipe repository) count as content-identical with a note.
compare_archive() {
    local rel="$1" a="$2" b="$3"
    zip_content_list "$a" > "$work/a.crc" 2>"$work/a.err" || {
        fail_msg "$rel: unreadable as archive in OLD ($work/a.err)"; return; }
    zip_content_list "$b" > "$work/b.crc" 2>"$work/b.err" || {
        fail_msg "$rel: unreadable as archive in NEW ($work/b.err)"; return; }
    if diff -u "$work/a.crc" "$work/b.crc" > "$work/crc.diff"; then
        n_archive=$((n_archive + 1))
    elif tolerant_zip "$a" "$b" 2>/dev/null; then
        n_archive=$((n_archive + 1))
        ok_msg "$rel: content-identical (differing entries are jars whose only difference is Implementation-Build/Date)"
    elif [[ "$rel" == *.jar ]] && build_metadata_only "$a" "$b"; then
        n_archive=$((n_archive + 1))
        ok_msg "$rel: content-identical (only Implementation-Build/Date differ)"
    else
        fail_msg "$rel: archive content differs (first differences, crc name):"
        head -10 "$work/crc.diff" | sed 's/^/      /' >&2
    fi
}

# Succeeds when two jars differ only in the Implementation-Build and
# Implementation-Date manifest attributes. Silent on success.
build_metadata_only() {
    python3 - "$1" "$2" <<'PYEOF'
import sys, zipfile

IGNORED = (b"Implementation-Build", b"Implementation-Date")

def load(path):
    with zipfile.ZipFile(path) as z:
        names = [i.filename for i in z.infolist() if not i.is_dir()]
        crcs = {i.filename: i.CRC for i in z.infolist() if not i.is_dir()}
        manifest = z.read("META-INF/MANIFEST.MF") if "META-INF/MANIFEST.MF" in crcs else b""
    kept = [ln for ln in manifest.splitlines()
            if not ln.startswith(IGNORED)]
    return sorted(names), crcs, kept

na, ca, ma = load(sys.argv[1])
nb, cb, mb = load(sys.argv[2])
if na != nb:
    sys.exit(1)
if ma != mb:
    sys.exit(1)
# The manifest itself is expected to carry a different CRC (its content was
# compared above after stripping the build metadata); every other entry must
# match exactly.
if any(n != "META-INF/MANIFEST.MF" and ca[n] != cb[n] for n in na):
    sys.exit(1)
PYEOF
}

# Succeeds when every differing entry of a zip pair is a jar that differs
# only by build metadata (checked recursively via build_metadata_only).
tolerant_zip() {
    local a="$1" b="$2" name
    grep -E '^[+-][0-9a-f-]{8} ' "$work/crc.diff" | cut -c2- | sed 's/^[0-9a-f-]\{8\} //' | sort -u > "$work/dn.txt"
    [ -s "$work/dn.txt" ] || return 1
    while IFS= read -r name; do
        case "$name" in
            *.jar|*.zip) ;;
            *) return 1 ;;
        esac
        unzip -p "$a" "$name" > "$work/e-a.bin" 2>/dev/null || return 1
        unzip -p "$b" "$name" > "$work/e-b.bin" 2>/dev/null || return 1
        build_metadata_only "$work/e-a.bin" "$work/e-b.bin" || return 1
    done < "$work/dn.txt"
    return 0
}

# Walk a file/symlink tree pair: byte compare plain files, CRC compare
# archives, compare symlink targets.
compare_tree() {
    local rel_a="$1" rel_b="$2"
    ( cd "$rel_a" && find . -type f | sort ) > "$work/fa.txt"
    ( cd "$rel_b" && find . -type f | sort ) > "$work/fb.txt"
    if ! diff -u "$work/fa.txt" "$work/fb.txt" > "$work/f.diff"; then
        fail_msg "[$rel_a vs $rel_b] file name sets differ:"
        head -10 "$work/f.diff" | sed 's/^/      /' >&2
    fi
    ( cd "$rel_a" && find . -type l -printf '%p -> %l\n' | sort ) > "$work/la.txt"
    ( cd "$rel_b" && find . -type l -printf '%p -> %l\n' | sort ) > "$work/lb.txt"
    if ! diff -u "$work/la.txt" "$work/lb.txt" > "$work/l.diff"; then
        fail_msg "[$rel_a vs $rel_b] symlink sets differ:"
        head -10 "$work/l.diff" | sed 's/^/      /' >&2
    else
        n_link=$((n_link + $(wc -l < "$work/la.txt")))
    fi
    while read -r f; do
        case "$f" in
            *.jar|*.zip)
                compare_archive "$f" "$rel_a/$f" "$rel_b/$f" ;;
            *)
                if cmp -s "$rel_a/$f" "$rel_b/$f"; then
                    n_byte=$((n_byte + 1))
                else
                    fail_msg "$f: bytes differ"
                fi ;;
        esac
    done < "$work/fa.txt"
}

echo "== Output directory file sets"
( cd "$OLD" && find . -type f | sort ) > "$work/old-files.txt"
( cd "$NEW" && find . -type f | sort | grep -v '^./build-manifest.json$' ) > "$work/new-files.txt"
if diff -u "$work/old-files.txt" "$work/new-files.txt" > "$work/files.diff"; then
    ok_msg "file name sets identical ($(wc -l < "$work/old-files.txt") files; build-manifest.json ignored)"
else
    fail_msg "file name sets differ (build-manifest.json ignored):"
    head -20 "$work/files.diff" | sed 's/^/      /' >&2
fi

echo "== JIPipe-Package tree"
compare_tree "$OLD/JIPipe-Package" "$NEW/JIPipe-Package"

echo "== Prepackaged tar.gz packages"
OLD_TAR="$(find "$OLD" -maxdepth 1 -name "*-Prepackaged-*.tar.gz" | head -n 1)"
NEW_TAR="$(find "$NEW" -maxdepth 1 -name "*-Prepackaged-*.tar.gz" | head -n 1)"
if [ -n "$OLD_TAR" ] && [ -n "$NEW_TAR" ]; then
    mkdir -p "$work/x-old" "$work/x-new"
    tar -xzf "$OLD_TAR" -C "$work/x-old"
    tar -xzf "$NEW_TAR" -C "$work/x-new"
    OLD_TOP="$(cd "$work/x-old" && ls | head -n 1)"
    NEW_TOP="$(cd "$work/x-new" && ls | head -n 1)"
    if [ "$OLD_TOP" = "$NEW_TOP" ]; then
        compare_tree "$work/x-old/$OLD_TOP" "$work/x-new/$NEW_TOP"
        ok_msg "package top-level directory name: $OLD_TOP"
    else
        fail_msg "package top-level directory names differ: $OLD_TOP vs $NEW_TOP"
    fi
else
    fail_msg "Prepackaged tar.gz not found (old: '${OLD_TAR:-none}', new: '${NEW_TAR:-none}')"
fi

echo "== Plugins zip"
OLD_ZIP="$(find "$OLD" -maxdepth 1 -name "JIPipe-*.zip" ! -name "*Prepackaged*" | head -n 1)"
NEW_ZIP="$(find "$NEW" -maxdepth 1 -name "JIPipe-*.zip" ! -name "*Prepackaged*" | head -n 1)"
if [ -n "$OLD_ZIP" ] && [ -n "$NEW_ZIP" ]; then
    compare_archive "$(basename "$OLD_ZIP")" "$OLD_ZIP" "$NEW_ZIP"
else
    fail_msg "plugins zip not found (old: '${OLD_ZIP:-none}', new: '${NEW_ZIP:-none}')"
fi

echo
echo "Compared: $n_byte files byte-identical, $n_archive archives content-identical, $n_link symlinks"
if [ "$fail" -eq 0 ]; then
    echo "EQUIVALENCE: PASS (content level; byte differences limited to archive metadata)"
else
    echo "EQUIVALENCE: FAIL" >&2
fi
exit "$fail"
