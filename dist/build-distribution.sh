#!/usr/bin/env bash
#
# Builds the JIPipe distribution packages from a checkout of this repository
# (work item #1374). Replaces the former step1/step2/step3 scripts of the
# jipipe-distribution-files repository; the packaging logic is ported
# one-to-one, only the state handover via marker files is replaced by
# arguments.
#
# Usage:
#   build-distribution.sh [--version X.Y.Z]      display version; default:
#                                                evaluated from the source
#                                                tree's Maven project
#                         [--iid N]              build number (snapshot/beta
#                                                suffix; the rolling patch
#                                                component); required unless
#                                                --flavor release
#                         [--flavor snapshot|beta|release|rolling]
#                                                default snapshot; rolling is
#                                                the master channel (x.y.IID,
#                                                volvox stamp, no marker)
#                         [--platform linux|windows|macos|all]  default all
#                         [--source DIR]         JIPipe checkout; default: the
#                                                repository containing this
#                                                script
#                         [--output DIR]         default: <repo>/dist/output
#                         [--inputs-dir DIR]     default: <repo>/dist/.build-inputs
#                         [--inputs-from-local DIR]  map a local checkout of
#                                                jipipe-distribution-files into
#                                                the inputs layout instead of
#                                                using the registry
#                         [--pin component=version]  pin one input component
#                         [--in-place]           build inside the source tree
#                                                instead of a clean git archive
#                                                export (developer convenience;
#                                                CI never uses this)
#                         [--skip-mvn]           reuse the work tree's existing
#                                                target/ jars
#                         [--no-embedding-db]    skip the embedding DB
#                                                regeneration (the old
#                                                step3-build-packages-linux64
#                                                behavior used by feature
#                                                branch pipelines)
#                         [--keep-workdir]       keep the temporary build tree
#
# Outputs (flavor snapshot, iid N):
#   <output>/<version>-snapshot<N>/JIPipe-<version>-snapshot<N>.zip
#   <output>/<version>-snapshot<N>/JIPipe-Package/
#   <output>/<version>-snapshot<N>/JIPipe-<version>-snapshot<N>-Prepackaged-Linux64.tar.gz
#   <output>/<version>-snapshot<N>/JIPipe-<version>-snapshot<N>-Prepackaged-Win64.zip
#   <output>/<version>-snapshot<N>/JIPipe-<version>-snapshot<N>-Installer-Win64.exe
#   <output>/<version>-snapshot<N>/JIPipe-<version>-snapshot<N>-Prepackaged-macOS.zip
#   <output>/<version>-snapshot<N>/build-manifest.json
#
# The packaging steps themselves (sed substitutions, NSIS, jaunch, embedding
# DB regeneration, Jackson classpath guard) are byte-for-byte ports of the
# scripts they replace; see the git history of jipipe-distribution-files.

set -euo pipefail

DIST_DIR="$(cd "$(dirname "$0")" && pwd)"
REPO_ROOT="$(dirname "$DIST_DIR")"

VERSION=""
VERSION_EXPLICIT=0
IID=""
FLAVOR="snapshot"
PLATFORM="all"
SOURCE_DIR="$REPO_ROOT"
OUTPUT_DIR="$DIST_DIR/output"
INPUTS_DIR="$DIST_DIR/.build-inputs"
INPUTS_LOCAL=""
PINS=()
IN_PLACE=0
SKIP_MVN=0
NO_EMBEDDING=0
KEEP_WORKDIR=0

while [ $# -gt 0 ]; do
    case "$1" in
        --version) VERSION="$2"; VERSION_EXPLICIT=1; shift 2 ;;
        --iid) IID="$2"; shift 2 ;;
        --flavor) FLAVOR="$2"; shift 2 ;;
        --platform) PLATFORM="$2"; shift 2 ;;
        --source) SOURCE_DIR="$(cd "$2" && pwd)"; shift 2 ;;
        --output) OUTPUT_DIR="$(cd "$2" 2>/dev/null || { mkdir -p "$2" && cd "$2" && pwd; })"; shift 2 ;;
        --inputs-dir) INPUTS_DIR="$(cd "$2" 2>/dev/null || { mkdir -p "$2" && cd "$2" && pwd; })"; shift 2 ;;
        --inputs-from-local) INPUTS_LOCAL="$(cd "$2" && pwd)"; shift 2 ;;
        --pin) PINS+=("$2"); shift 2 ;;
        --in-place) IN_PLACE=1; shift ;;
        --skip-mvn) SKIP_MVN=1; shift ;;
        --no-embedding-db) NO_EMBEDDING=1; shift ;;
        --keep-workdir) KEEP_WORKDIR=1; shift ;;
        -h|--help) grep '^#' "$0" | sed 's/^# \{0,1\}//'; exit 0 ;;
        *) echo "Unknown argument: $1" >&2; exit 1 ;;
    esac
done

case "$FLAVOR" in
    snapshot|beta|release|rolling) ;;
    *) echo "ERROR: unknown flavor '$FLAVOR'" >&2; exit 1 ;;
esac
case "$PLATFORM" in
    linux|windows|macos|all) ;;
    *) echo "ERROR: unknown platform '$PLATFORM'" >&2; exit 1 ;;
esac

if [ "$FLAVOR" != "release" ] && [ -z "$IID" ]; then
    echo "ERROR: --iid is required for flavor $FLAVOR" >&2
    exit 1
fi

if [ "$SKIP_MVN" -eq 1 ] && [ "$IN_PLACE" -ne 1 ]; then
    echo "ERROR: --skip-mvn requires --in-place (the work tree is exported fresh otherwise)" >&2
    exit 1
fi

##################################
# Resolve the build inputs
##################################

FETCH_ARGS=(--inputs-dir "$INPUTS_DIR")
if [ -n "$INPUTS_LOCAL" ]; then
    FETCH_ARGS+=(--from-local "$INPUTS_LOCAL")
fi
for pin in "${PINS[@]:-}"; do
    FETCH_ARGS+=(--pin "$pin")
done

# Only fetch the components the requested platform actually consumes. The
# Maven repository, the JDK, the plugin dependencies and the jaunch template
# are always needed; platform templates only for their legs.
NEEDED="maven-dependencies,jdk21,plugin-dependencies,templates-jaunch"
if [ "$PLATFORM" = "linux" ] || [ "$PLATFORM" = "all" ]; then
    NEEDED="$NEEDED,templates-linux-x64"
fi
if [ "$PLATFORM" = "windows" ] || [ "$PLATFORM" = "all" ]; then
    NEEDED="$NEEDED,templates-win-x64,templates-nsis"
fi
if [ "$PLATFORM" = "macos" ] || [ "$PLATFORM" = "all" ]; then
    NEEDED="$NEEDED,templates-macos-arm64"
fi
if [ "$NO_EMBEDDING" -eq 0 ]; then
    NEEDED="$NEEDED,embedding-model-bundle"
fi
FETCH_ARGS+=(--components "$NEEDED")

"$DIST_DIR/fetch-inputs.sh" "${FETCH_ARGS[@]}"

# Every component lands in exactly one version directory; resolve them.
resolve_input() {
    local component="$1"
    local dir
    dir="$(ls -d "$INPUTS_DIR/$component"/*/ 2>/dev/null | sort | tail -n 1)"
    if [ -z "$dir" ] || [ ! -f "$dir/.ready" ]; then
        echo "ERROR: input component '$component' is missing or incomplete in $INPUTS_DIR" >&2
        exit 1
    fi
    echo "${dir%/}"
}

TEMPLATES_LINUX=""
TEMPLATES_WIN=""
TEMPLATES_MACOS=""
TEMPLATES_NSIS=""
JAUNCH_DIR=""
MAVEN_REPO=""
JDK_DIR=""
PLUGIN_DEPS=""

need_templates() {
    [ "$PLATFORM" = "all" ] || [ "$1" = "$PLATFORM" ]
}

##################################
# Prepare the build tree
##################################

# Components needed before the Maven phase (version resolution runs Maven).
MAVEN_REPO="$(resolve_input maven-dependencies)"
JDK_DIR="$(resolve_input jdk21)"
PLUGIN_DEPS="$(resolve_input plugin-dependencies)"
JAUNCH_DIR="$(resolve_input templates-jaunch)"
if need_templates linux; then TEMPLATES_LINUX="$(resolve_input templates-linux-x64)"; fi
if need_templates windows; then TEMPLATES_WIN="$(resolve_input templates-win-x64)"; TEMPLATES_NSIS="$(resolve_input templates-nsis)"; fi
if need_templates macos; then TEMPLATES_MACOS="$(resolve_input templates-macos-arm64)"; fi

WORK_DIR="$DIST_DIR/.work"
if [ -d "$WORK_DIR" ]; then
    echo "-> Removing the previous work directory"
    rm -rf "$WORK_DIR"
fi
mkdir -p "$WORK_DIR"

if [ "$IN_PLACE" -eq 1 ]; then
    BUILD_TREE="$SOURCE_DIR"
    echo "-> Building in place: $BUILD_TREE (developer mode; untracked files are visible to the build)"
else
    BUILD_TREE="$WORK_DIR/jipipe"
    echo "-> Exporting tracked files from $SOURCE_DIR (git archive of HEAD)"
    mkdir -p "$BUILD_TREE"
    ( cd "$SOURCE_DIR" && git -c core.autocrlf=false archive --format=tar HEAD ) | tar -x -C "$BUILD_TREE"
fi

##################################
# Resolve versions (display + Maven artifact)
##################################

export JAVA_HOME="$JDK_DIR"
export PATH="$JAVA_HOME/bin:$PATH"
export MAVEN_OPTS="-Dmaven.repo.local=$MAVEN_REPO"
echo "-> JAVA_HOME=$JAVA_HOME"
echo "-> Maven local repository: $MAVEN_REPO"
MVN_VERSION_LINE="$(mvn --version | sed -n '1p')"
echo "-> $MVN_VERSION_LINE"

maven_evaluate() {
    ( cd "$BUILD_TREE" && mvn help:evaluate -Dexpression=project.version -q -DforceStdout )
}

MAVEN_VERSION="$(maven_evaluate)"
if [ -z "$VERSION" ]; then
    # The project version carries a classifier/qualifier (6.0.0-SNAPSHOT);
    # the display version is its numeric core.
    VERSION="$(printf '%s' "$MAVEN_VERSION" | grep -Po '^[0-9]+\.[0-9]+\.[0-9]+' || true)"
fi
if [ -z "$VERSION" ]; then
    echo "ERROR: could not determine the JIPipe version" >&2
    exit 1
fi
if [ "$FLAVOR" = "rolling" ] || { [ "$FLAVOR" = "release" ] && [ -n "$IID" ] && [ "$VERSION_EXPLICIT" -eq 0 ]; }; then
    # Publication version = MAJOR.MINOR.CI_PIPELINE_IID (work item #1348):
    # x.y from the POM base version, z is this publication pipeline's IID.
    # Both publication tracks compose the IID (design 3.1); an explicitly
    # given --version (the 6.0.0 bootstrap exception, work item #1373's
    # stable job) is never rewritten.
    XY="$(printf '%s' "$VERSION" | grep -Po '^[0-9]+\.[0-9]+' || true)"
    if [ -z "$XY" ]; then
        echo "ERROR: could not derive the x.y base from version '$VERSION'" >&2
        exit 1
    fi
    VERSION="${XY}.${IID}"
fi
echo "-> Maven artifact version: $MAVEN_VERSION"
echo "-> Display version: $VERSION"

##################################
# Flavor markers (byte-for-byte identical to the old step1 scripts)
##################################

case "$FLAVOR" in
    snapshot)
        M_BRANCH="snapshot b$IID"; M_BBRANCH=" (Snapshot b$IID)"; M_FBRANCH="snapshot b$IID"
        M_DBRANCH="-snapshot$IID"; M_CBRANCH=" Snapshot b$IID"
        ;;
    beta)
        M_BRANCH="beta $IID"; M_BBRANCH=" (Beta $IID)"; M_FBRANCH="beta $IID"
        M_DBRANCH="-beta$IID"; M_CBRANCH=" Beta $IID"
        ;;
    release)
        M_BRANCH=""; M_BBRANCH=""; M_FBRANCH="release"; M_DBRANCH=""; M_CBRANCH=""
        ;;
    rolling)
        # The rolling channel (work item #1348): plain x.y.IID naming, no
        # marker; the channel is stamped into the build.
        M_BRANCH=""; M_BBRANCH=""; M_FBRANCH="rolling"; M_DBRANCH=""; M_CBRANCH=""
        ;;
esac

OUT_NAME="$VERSION$M_DBRANCH"
OUT_DIR="$OUTPUT_DIR/$OUT_NAME"
OUT_DIR_PKG="$OUT_DIR/JIPipe-Package"
mkdir -p "$OUT_DIR"
echo "-> Output directory: $OUT_DIR"

SOURCE_SHA="$(git -C "$SOURCE_DIR" rev-parse HEAD)"

##################################
# Build JIPipe (the test gate)
##################################

if [ "$SKIP_MVN" -eq 1 ]; then
    echo "-> Skipping the Maven build (--skip-mvn); reusing existing target/ jars"
else
    # The build stamp (work item #1372): rolling builds carry their x.y.IID
    # version and the volvox channel, stable releases the stable channel;
    # internal feature-branch builds (snapshot/beta) stay unstamped (dev).
    MVN_STAMP_ARGS=()
    if [ "$FLAVOR" = "rolling" ]; then
        MVN_STAMP_ARGS+=("-Djipipe.build.version=${VERSION}" "-Djipipe.build.channel=volvox")
    elif [ "$FLAVOR" = "release" ]; then
        MVN_STAMP_ARGS+=("-Djipipe.build.version=${VERSION}" "-Djipipe.build.channel=stable")
    fi
    echo "-> Building JIPipe (mvn clean package; this also runs the test suite)"
    ( cd "$BUILD_TREE" && mvn -B -ntp clean package ${MVN_STAMP_ARGS[@]+"${MVN_STAMP_ARGS[@]}"} )
fi

##################################
# Plugins zip and package tree (old step2)
##################################

echo "-> Generating the plugins zip and the package tree"
ZIP_DIR="$BUILD_TREE/dist/zip"
rm -rf "$ZIP_DIR/dependencies"
cp -a "$PLUGIN_DEPS" "$ZIP_DIR/dependencies"
( cd "$ZIP_DIR" && ./build.sh "$VERSION" "$MAVEN_VERSION" )
cp "$ZIP_DIR/JIPipe-$VERSION.zip" "$OUT_DIR/JIPipe-$OUT_NAME.zip"
rm -rf "$OUT_DIR_PKG"
cp -a "$ZIP_DIR/package" "$OUT_DIR_PKG"

##################################
# Embedding model bundle staging (old step3, runs before all package legs)
##################################

EMBEDDING_STAGED=0
EMBEDDING_MODEL_ID=""
if [ "$NO_EMBEDDING" -eq 1 ]; then
    echo "[embedding-db] INFO: Disabled with --no-embedding-db"
else
    EMBEDDING_SRC="$(resolve_input embedding-model-bundle)"
    EMBEDDING_DIR="$OUT_DIR_PKG/embedding-model-bundle"
    rm -rf "$EMBEDDING_DIR" 2>/dev/null || true
    if ! cp -r "$EMBEDDING_SRC" "$EMBEDDING_DIR" || [ ! -d "$EMBEDDING_DIR" ]; then
        echo "[embedding-db] WARN: Could not stage the embedding model bundle into '$EMBEDDING_DIR'; packages ship without a regenerated embedding DB"
    elif [ ! -f "$EMBEDDING_DIR/onnx/model.onnx" ] || [ ! -f "$EMBEDDING_DIR/onnx/model.onnx_data" ] || [ ! -f "$EMBEDDING_DIR/tokenizer.json" ]; then
        echo "[embedding-db] WARN: Staged embedding model bundle is missing onnx/model.onnx, onnx/model.onnx_data or tokenizer.json; packages ship without a regenerated embedding DB"
    elif head -c 60 "$EMBEDDING_DIR/onnx/model.onnx" 2>/dev/null | grep -q "git-lfs" || head -c 60 "$EMBEDDING_DIR/onnx/model.onnx_data" 2>/dev/null | grep -q "git-lfs" || head -c 60 "$EMBEDDING_DIR/tokenizer.json" 2>/dev/null | grep -q "git-lfs"; then
        echo "[embedding-db] WARN: Staged embedding model bundle contains git-lfs pointer files; packages ship without a regenerated embedding DB"
    elif ! EMBEDDING_MODEL_ID=$(python3 -c 'import json,sys; m=json.load(open(sys.argv[1])); mid=m.get("modelId",""); files=m.get("files",{}); req=["onnx/model.onnx","onnx/model.onnx_data","tokenizer.json"]; missing=[k for k in req if k not in files]; assert mid, "manifest.json has no modelId"; assert not missing, "manifest.json files map is missing: "+",".join(missing); print(mid)' "$EMBEDDING_DIR/manifest.json" 2>/dev/null); then
        EMBEDDING_MODEL_ID=""
        echo "[embedding-db] WARN: Staged embedding model bundle manifest.json is missing or invalid; packages ship without a regenerated embedding DB"
    else
        EMBEDDING_STAGED=1
        echo "[embedding-db] INFO: Staged embedding model bundle (model id '$EMBEDDING_MODEL_ID')"
    fi
fi

##################################
# Jackson classpath guard (old step3, jipipe issue #1415)
##################################

jackson_classpath_guard() {
    local jars_dir="$1"
    local cls jar providers fail=0
    for cls in \
        com/fasterxml/jackson/annotation/JsonProperty.class \
        com/fasterxml/jackson/databind/ObjectMapper.class \
        com/fasterxml/jackson/core/JsonParser.class \
        tools/jackson/databind/ObjectMapper.class ; do
        providers=""
        for jar in "$jars_dir"/*.jar; do
            # Only classpath-root entries count. The listing line reads
            # "  <size>  <date> <time>  <path>"; private embedded copies
            # (ehcache's rest-management-private-classpath/) have a prefix
            # between the time column and the path and must not trip this.
            if unzip -l "$jar" 2>/dev/null | grep -qE "[0-9]{2}:[0-9]{2}[[:space:]]{2,}${cls}\$"; then
                providers="$providers$(basename "$jar")\n"
            fi
        done
        if [ -n "$providers" ] && [ "$(printf "$providers" | grep -c .)" -gt 1 ]; then
            echo "[jackson-guard] FAIL: multiple providers of $cls in $jars_dir:"
            printf "$providers" | sed 's/^/    /'
            fail=1
        fi
    done
    if [ "$fail" -ne 0 ]; then
        echo "[jackson-guard] Refusing to package: duplicate Jackson class providers make the loaded version depend on classpath order (jipipe issue #1415). Remove the stale duplicate from the template or the JIPipe dependency set."
        exit 1
    fi
    echo "[jackson-guard] OK: single classpath-root provider for the shared Jackson classes in $jars_dir"
}

jaunch_bundled_java_guard() {
    # jaunch_bundled_java_guard PACKAGE_TREE
    #
    # The macOS template bundles the Azul JDK as a .jdk bundle one directory
    # level deeper than the stock jaunch search patterns expect
    # (java/macos-arm64/<azul-dir>/zulu-21.jdk/Contents/Home versus the
    # configured java/macos-arm64/*/Contents/Home), and the wrapper
    # directory's convenience symlinks were flattened to plain files when the
    # template was committed, so jaunch never discovers the bundled runtime
    # and falls back to a system-wide JDK 21, which most users do not have
    # ("no suitable Java edition could be found", jipipe work item #1480).
    # Add the nested-layout pattern to the packaged jvm.toml; the vendored
    # jaunch config stays the source of truth.
    local dir="$1"
    local toml="$dir/config/jaunch/jvm.toml"
    if [ ! -f "$toml" ]; then
        echo "[jaunch-java-guard] WARN: $toml not found; skipping"
        return 0
    fi
    if grep -q 'java/macos-arm64/\*/\*/Contents/Home' "$toml"; then
        echo "[jaunch-java-guard] OK: nested-layout pattern already present in $toml"
        return 0
    fi
    awk '
        { print }
        /java\/macos-arm64\/\*\/Contents\/Home/ {
            line = $0
            sub(/\/\*\/Contents\/Home/, "/*/*/Contents/Home", line)
            sub(/# bundled \(macOS arm64\).*$/, "# bundled (macOS arm64, nested .jdk bundle)", line)
            print line
        }
    ' "$toml" > "$toml.tmp"
    mv "$toml.tmp" "$toml"
    echo "[jaunch-java-guard] Patched $toml with the nested .jdk-bundle search pattern (jipipe work item #1480)"
}

apply_marker_substitutions() {
    # apply_marker_substitutions FILE...
    local file
    for file in "$@"; do
        sed -i "s/%%JIPIPE_VERSION%%/${VERSION}/g" "$file"
        sed -i "s/%%JIPIPE_BRANCH%%/${M_BRANCH}/g" "$file"
        sed -i "s/%%JIPIPE_DBRANCH%%/${M_DBRANCH}/g" "$file"
        sed -i "s/%%JIPIPE_CBRANCH%%/${M_CBRANCH}/g" "$file"
        sed -i "s/%%JIPIPE_FBRANCH%%/${M_FBRANCH}/g" "$file"
        sed -i "s/%%JIPIPE_BBRANCH%%/${M_BBRANCH}/g" "$file"
    done
}

copy_jars_into() {
    # copy_jars_into PACKAGE_TREE  (plugins/JIPipe + jars, from OUT_DIR_PKG)
    local tree="$1"
    if [ -d "$tree/plugins/JIPipe" ]; then
        rm -rv "$tree/plugins/JIPipe/"* || true
    fi
    mkdir -p "$tree/plugins/JIPipe/"
    cp -rv "$OUT_DIR_PKG/plugins/JIPipe/"*.jar "$tree/plugins/JIPipe/"
    cp -rv "$OUT_DIR_PKG/jars/"*.jar "$tree/jars/"
}

copy_jaunch_into() {
    # copy_jaunch_into DIR  (launcher executables and resources for one leg)
    local dir="$1"
    cp -v "$JAUNCH_DIR/output/jipipe.svg" "$dir/"
    cp -v "$JAUNCH_DIR/output/jipipe.ico" "$dir/"
    cp -v "$JAUNCH_DIR/output/jipipe.sh" "$dir/"
    cp -v "$JAUNCH_DIR/jipipe-splash.png" "$dir/images/"
}

stage_embedding_bundle_into() {
    # stage_embedding_bundle_into DIR  (no-op when staging failed or is disabled)
    local dir="$1"
    if [ "$EMBEDDING_STAGED" -eq 1 ]; then
        if ! cp -r "$EMBEDDING_DIR" "$dir/embedding-model-bundle"; then
            echo "[embedding-db] WARN: Could not copy the staged embedding model bundle into $dir"
        fi
    fi
}

##################################
# Jaunch launchers (needed by every leg)
##################################

echo "-> Building the jaunch launchers"
( cd "$JAUNCH_DIR" && ./build-jaunch-launchers.sh )

TMP_DIR="$WORK_DIR/tmp"
rm -rf "$TMP_DIR"

##################################
# Linux package
##################################

if [ "$PLATFORM" = "linux" ] || [ "$PLATFORM" = "all" ]; then
    echo "-> Linux portable package"
    PACKAGE_DIR="$TMP_DIR/JIPipe-$OUT_NAME"
    mkdir -p "$PACKAGE_DIR"
    cd "$PACKAGE_DIR"

    cp -rv "$TEMPLATES_LINUX/"* .

    apply_marker_substitutions "$PACKAGE_DIR/create-application-launcher.sh"

    copy_jars_into "$PACKAGE_DIR"
    jackson_classpath_guard "$PACKAGE_DIR/jars"

    cp -v "$JAUNCH_DIR/output/jipipe-linux-x64" .
    cp -v "$JAUNCH_DIR/output/jaunch/jipipe.toml" ./config/jaunch/
    copy_jaunch_into "$PACKAGE_DIR"
    jaunch_bundled_java_guard "$PACKAGE_DIR"

    # Regenerate the embedding DB on the Linux leg; the staged DB serves all legs
    if [ "$EMBEDDING_STAGED" -eq 1 ]; then
        cd "$PACKAGE_DIR"
        rm -f "$EMBEDDING_DIR/embeddings.db" 2>/dev/null || true
        if [ ! -e "./jipipe-linux-x64" ]; then
            echo "[embedding-db] WARN: Package launcher './jipipe-linux-x64' not found; skipping the embedding DB regeneration"
        else
            echo "[embedding-db] INFO: Regenerating the embedding DB through the packaged launcher (runs the full node registry; this takes a few minutes)"
            EMBEDDING_DB_RC=0
            timeout 1800 ./jipipe-linux-x64 --headless build-embedding-db --model "$EMBEDDING_DIR/onnx/model.onnx" --tokenizer "$EMBEDDING_DIR/tokenizer.json" --model-id "$EMBEDDING_MODEL_ID" --output "$EMBEDDING_DIR/embeddings.db" --kdb-index-output "$EMBEDDING_DIR/kdb-index.json" || EMBEDDING_DB_RC=1
            if [ "$EMBEDDING_DB_RC" -ne 0 ] && [ ! -f "$EMBEDDING_DIR/embeddings.db" ]; then
                if command -v xvfb-run >/dev/null 2>&1; then
                    echo "[embedding-db] INFO: Headless launch failed; retrying under xvfb-run"
                    timeout 1800 xvfb-run -a ./jipipe-linux-x64 --headless build-embedding-db --model "$EMBEDDING_DIR/onnx/model.onnx" --tokenizer "$EMBEDDING_DIR/tokenizer.json" --model-id "$EMBEDDING_MODEL_ID" --output "$EMBEDDING_DIR/embeddings.db" --kdb-index-output "$EMBEDDING_DIR/kdb-index.json" || EMBEDDING_DB_RC=1
                else
                    echo "[embedding-db] INFO: xvfb-run is not available; skipping the embedding DB regeneration retry"
                fi
            fi
            if [ "$EMBEDDING_DB_RC" -eq 0 ] && [ -f "$EMBEDDING_DIR/embeddings.db" ] && [ "$(head -c 4 "$EMBEDDING_DIR/embeddings.db" 2>/dev/null)" = "JEMB" ]; then
                echo "[embedding-db] INFO: Regenerated embedding DB written to '$EMBEDDING_DIR/embeddings.db' ($(stat -c%s "$EMBEDDING_DIR/embeddings.db") bytes)"
            else
                # Fail-closed: a run that declared itself failed must not ship. Remove
                # the DB and the KDB artifact (and any .tmp residue from a killed run)
                # before the per-leg copies can pick up a half-verified file.
                rm -f "$EMBEDDING_DIR/embeddings.db" "$EMBEDDING_DIR/embeddings.db.tmp" "$EMBEDDING_DIR/kdb-index.json" "$EMBEDDING_DIR/kdb-index.json.tmp" 2>/dev/null || true
                echo "[embedding-db] WARN: Embedding DB regeneration failed (exit code $EMBEDDING_DB_RC); packages ship without a regenerated embedding DB or KDB retrieval artifact (the runtime falls back to live computation)"
            fi
        fi
        if ! cp -r "$EMBEDDING_DIR" "$PACKAGE_DIR/embedding-model-bundle"; then
            echo "[embedding-db] WARN: Could not copy the staged embedding model bundle into the Linux package"
        fi
    fi

    cd "$TMP_DIR"
    tar --dereference --hard-dereference -cvzf "$OUT_DIR/JIPipe-$OUT_NAME-Prepackaged-Linux64.tar.gz" "JIPipe-$OUT_NAME"
    rm -rf "$TMP_DIR"
    echo "-> Linux package written"
fi

##################################
# macOS package (arm64)
##################################

if [ "$PLATFORM" = "macos" ] || [ "$PLATFORM" = "all" ]; then
    echo "-> macOS ARM64 app package"
    mkdir -p "$TMP_DIR"
    cd "$TMP_DIR"
    cp -rv "$TEMPLATES_MACOS/JIPipe.app" "JIPipe $OUT_NAME.app"
    cd "JIPipe $OUT_NAME.app/Contents/Resources/"

    copy_jars_into "./Fiji"
    jackson_classpath_guard "./Fiji/jars"

    cp -v "$JAUNCH_DIR/output/jipipe-macos-arm64" ./Fiji/
    cp -v "$JAUNCH_DIR/output/jipipe-macos" ./Fiji/
    cp -rv "$JAUNCH_DIR/output/JIPipe.app" ./Fiji/JIPipe.app
    cp -v "$JAUNCH_DIR/output/jaunch/jipipe.toml" ./Fiji/config/jaunch/
    copy_jaunch_into "./Fiji"
    jaunch_bundled_java_guard "./Fiji"
    stage_embedding_bundle_into "./Fiji"

    cd "$TMP_DIR"
    zip -r "$OUT_DIR/JIPipe-$OUT_NAME-Prepackaged-macOS.zip" "JIPipe $OUT_NAME.app"
    rm -rf "$TMP_DIR"
    echo "-> macOS package written"
fi

##################################
# Windows packages (portable zip + NSIS installer)
##################################

if [ "$PLATFORM" = "windows" ] || [ "$PLATFORM" = "all" ]; then
    echo "-> Windows x64 portable package and NSIS installer"
    mkdir -p "$TMP_DIR"
    cd "$TMP_DIR"

    cp -rv "$TEMPLATES_WIN" ./win64
    cp -rv "$TEMPLATES_NSIS" ./nsis

    cd "$TMP_DIR/win64"
    copy_jars_into "."
    jackson_classpath_guard "./jars"

    cp -v "$JAUNCH_DIR/output/jipipe-windows-x64-gui.exe" .
    cp -v "$JAUNCH_DIR/output/jipipe-windows-x64-gui.exe" ./jipipe-windows-x64.exe
    cp -v "$JAUNCH_DIR/output/jipipe-windows-x64-console.exe" .
    cp -v "$JAUNCH_DIR/output/jaunch/jipipe.toml" ./config/jaunch/
    copy_jaunch_into "."
    jaunch_bundled_java_guard "."
    stage_embedding_bundle_into "."

    # Copy the prepared tree to NSIS
    cd "$TMP_DIR"
    rm -rf "$TMP_DIR/nsis/Fiji"
    mkdir -p "$TMP_DIR/nsis/Fiji"
    cp -rv "$TMP_DIR/win64/"* "$TMP_DIR/nsis/Fiji"

    mv "$TMP_DIR/win64" "JIPipe-$OUT_NAME"
    zip -r "$OUT_DIR/JIPipe-$OUT_NAME-Prepackaged-Win64.zip" "JIPipe-$OUT_NAME"

    echo "-> Windows x64 NSIS installer"
    cd "$TMP_DIR/nsis"
    apply_marker_substitutions "jipipe-installer-win64.nsi"
    makensis "jipipe-installer-win64.nsi"
    cp -v "JIPipe-$VERSION-Installer-Win64.exe" "$OUT_DIR/JIPipe-$OUT_NAME-Installer-Win64.exe"

    cd "$TMP_DIR"
    rm -rf "$TMP_DIR"
    echo "-> Windows packages written"
fi

##################################
# Build manifest (provenance of this build)
##################################

python3 - "$OUT_DIR" "$VERSION" "$MAVEN_VERSION" "$IID" "$FLAVOR" "$SOURCE_SHA" "$INPUTS_DIR" <<'EOF'
import json, os, sys
out_dir, version, maven_version, iid, flavor, source_sha, inputs_dir = sys.argv[1:8]
inputs = {}
for component in sorted(os.listdir(inputs_dir)):
    versions = sorted(v for v in os.listdir(os.path.join(inputs_dir, component)) if os.path.isdir(os.path.join(inputs_dir, component, v)))
    if versions:
        inputs[component] = versions[-1]
manifest = {
    "schema_version": 1,
    "version": version,
    "maven_artifact_version": maven_version,
    "build_number": iid,
    "flavor": flavor,
    "source_sha": source_sha,
    "inputs": inputs,
}
with open(os.path.join(out_dir, "build-manifest.json"), "w") as f:
    json.dump(manifest, f, indent=2, sort_keys=True)
    f.write("\n")
EOF

# Flat version file for the publish jobs: the CI jobs read the final version
# from here instead of parsing package file names (work item #1348).
printf '%s\n' "$VERSION" > "$OUT_DIR/build-version.txt"

##################################
# Done
##################################

if [ "$KEEP_WORKDIR" -eq 0 ]; then
    rm -rf "$WORK_DIR"
else
    echo "-> Work directory kept at $WORK_DIR (--keep-workdir)"
fi

echo "-> Done. Packages are in $OUT_DIR"
ls -lah "$OUT_DIR"
