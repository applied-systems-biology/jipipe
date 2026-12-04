#!/usr/bin/env bash
#
# Downloads and verifies the build inputs of the JIPipe distribution from the
# GitLab generic package registry (work item #1374).
#
# The inputs replace the former clone of the jipipe-distribution-files
# repository. Each component is published as its own versioned package:
#
#   templates-linux-x64       contents of scripts/dist-templates/linux-x64
#   templates-win-x64         contents of scripts/dist-templates/win-x64
#   templates-macos-arm64     contents of scripts/dist-templates/macos-arm64
#   templates-nsis            contents of scripts/dist-templates/nsis
#   templates-jaunch          contents of scripts/dist-templates/jaunch
#   maven-dependencies        contents of scripts/maven-dependencies
#   jdk21                     contents of scripts/jdk-21.0.8+9
#   plugin-dependencies       contents of scripts/plugin-dependencies
#   embedding-model-bundle    contents of scripts/embedding-model-bundle
#
# Layout after a successful run (one directory per component and version):
#
#   <inputs-dir>/templates-linux-x64/<version>/...
#   <inputs-dir>/maven-dependencies/<version>/...
#
# A <component>/<version> directory is only extracted once; the marker file
# .ready makes repeated calls free. This is what keeps CI downloads at zero
# after the first run of a bundle version.
#
# Usage:
#   fetch-inputs.sh --inputs-dir DIR [--project 131]
#                   [--components a,b,c]          default: all components
#                   [--pin component=version ...]  pin one component
#                   [--from-local DIR]             develop against a local
#                                                  jipipe-distribution-files
#                                                  checkout instead of the
#                                                  registry (maps the old
#                                                  layout, no downloads)
#
# Authentication: uses $DIST_INPUTS_TOKEN (PRIVATE-TOKEN header) when set,
# otherwise $CI_JOB_TOKEN (Bearer) when set, otherwise anonymous. The project
# is public, so anonymous downloads work from developer machines.

set -euo pipefail

GITLAB_URL="${DIST_GITLAB_URL:-https://asb-git.hki-jena.de}"
DEFAULT_PROJECT="131"

PROJECT="$DEFAULT_PROJECT"
INPUTS_DIR=""
COMPONENTS=""
PINS=()
FROM_LOCAL=""

usage() { grep '^#' "$0" | sed 's/^# \{0,1\}//' | sed -n '/^Usage:/,/^$/p'; exit 1; }

while [ $# -gt 0 ]; do
    case "$1" in
        --inputs-dir) INPUTS_DIR="$2"; shift 2 ;;
        --project) PROJECT="$2"; shift 2 ;;
        --components) COMPONENTS="$2"; shift 2 ;;
        --pin) PINS+=("$2"); shift 2 ;;
        --from-local) FROM_LOCAL="$2"; shift 2 ;;
        -h|--help) usage ;;
        *) echo "Unknown argument: $1" >&2; usage ;;
    esac
done

if [ -z "$INPUTS_DIR" ]; then
    echo "--inputs-dir is required" >&2
    usage
fi

ALL_COMPONENTS="templates-linux-x64 templates-win-x64 templates-macos-arm64 templates-nsis templates-jaunch maven-dependencies jdk21 plugin-dependencies embedding-model-bundle"

if [ -n "$COMPONENTS" ]; then
    REQUESTED="$(echo "$COMPONENTS" | tr ',' ' ')"
else
    REQUESTED="$ALL_COMPONENTS"
fi

for component in $REQUESTED; do
    case " $ALL_COMPONENTS " in
        *" $component "*) ;;
        *) echo "ERROR: unknown component '$component' (known: $ALL_COMPONENTS)" >&2; exit 1 ;;
    esac
done

# Versions pinned in dist/build-inputs.lock are the default; an explicit
# --pin on the command line still wins.
LOCK_FILE="${DIST_INPUTS_LOCK:-$(dirname "$0")/build-inputs.lock}"
lock_version() {
    local component="$1"
    [ -f "$LOCK_FILE" ] || return 0
    sed -n "s/^[[:space:]]*${component}[[:space:]]*=[[:space:]]*\\([^[:space:]#]*\\).*/\\1/p" "$LOCK_FILE" | head -n 1
}

# Old-repo layout mapping for --from-local (development and equivalence runs).
local_component_dir() {
    local root="$1" component="$2"
    case "$component" in
        templates-linux-x64) echo "$root/scripts/dist-templates/linux-x64" ;;
        templates-win-x64) echo "$root/scripts/dist-templates/win-x64" ;;
        templates-macos-arm64) echo "$root/scripts/dist-templates/macos-arm64" ;;
        templates-nsis) echo "$root/scripts/dist-templates/nsis" ;;
        templates-jaunch) echo "$root/scripts/dist-templates/jaunch" ;;
        maven-dependencies) echo "$root/scripts/maven-dependencies" ;;
        jdk21) echo "$root/scripts/jdk-21.0.8+9" ;;
        plugin-dependencies) echo "$root/scripts/plugin-dependencies" ;;
        embedding-model-bundle) echo "$root/scripts/embedding-model-bundle" ;;
        *) return 1 ;;
    esac
}

auth_args() {
    if [ -n "${DIST_INPUTS_TOKEN:-}" ]; then
        echo "--header PRIVATE-TOKEN:$DIST_INPUTS_TOKEN"
    elif [ -n "${CI_JOB_TOKEN:-}" ]; then
        echo "--header Authorization:Bearer:$CI_JOB_TOKEN"
    fi
}

http_code_of() {
    # http_code_of URL [auth args...]
    local url="$1"; shift
    curl --silent --show-error --output /dev/null --write-out "%{http_code}" "$@" "$url"
}

latest_version_of() {
    # latest_version_of COMPONENT -> version or empty
    local component="$1"
    local url="$GITLAB_URL/api/v4/projects/$PROJECT/packages?package_name=jipipe-dist-$component&order_by=created_at&sort=desc&per_page=1"
    local response
    response="$(curl --silent --show-error --fail $(auth_args) "$url")" || return 1
    python3 -c 'import json,sys; d=json.load(sys.stdin); print(d[0]["version"] if d else "")' <<< "$response"
}

download_component() {
    local component="$1" version="$2" target="$3"
    local base="$GITLAB_URL/api/v4/projects/$PROJECT/packages/generic/jipipe-dist-$component/$version"
    local file="jipipe-dist-$component-$version.tar.gz"
    echo "-> Downloading $component $version ..."
    curl --silent --show-error --fail --location $(auth_args) \
        --output "$target/$file" "$base/$file"
    curl --silent --show-error --fail --location $(auth_args) \
        --output "$target/$file.sha256" "$base/$file.sha256"
    ( cd "$target" && sha256sum --check --status "$file.sha256" ) || {
        echo "ERROR: sha256 mismatch for $file" >&2
        exit 1
    }
    mkdir -p "$target/$component/$version"
    tar -xzf "$target/$file" -C "$target/$component/$version"
    rm -f "$target/$file" "$target/$file.sha256"
    touch "$target/$component/$version/.ready"
}

for component in $REQUESTED; do
    if [ -n "$FROM_LOCAL" ]; then
        src="$(local_component_dir "$FROM_LOCAL" "$component")" || {
            echo "ERROR: no local source mapping for component '$component'" >&2
            exit 1
        }
        if [ ! -d "$src" ]; then
            echo "ERROR: local component directory not found: $src" >&2
            exit 1
        fi
        version="local"
        target="$INPUTS_DIR"
        if [ -f "$target/$component/$version/.ready" ]; then
            echo "== $component: present (local)"
            continue
        fi
        mkdir -p "$target/$component/$version"
        echo "-> Linking $component from $src (local development mode)"
        # Copy (not link): the build mutates the jaunch output directory and
        # the templates get sed-edited; a mutation of the developer checkout
        # would be surprising.
        cp -a "$src/." "$target/$component/$version/"
        touch "$target/$component/$version/.ready"
        continue
    fi

    pinned=""
    for pin in "${PINS[@]:-}"; do
        [ -n "$pin" ] || continue
        if [ "${pin%%=*}" = "$component" ]; then
            pinned="${pin#*=}"
        fi
    done

    version="$pinned"
    if [ -z "$version" ]; then
        version="$(lock_version "$component")"
    fi
    if [ -z "$version" ]; then
        version="$(latest_version_of "$component")" || {
            echo "ERROR: could not resolve the latest version of $component" >&2
            exit 1
        }
    fi
    if [ -z "$version" ]; then
        echo "ERROR: no published version found for $component" >&2
        exit 1
    fi

    if [ -f "$INPUTS_DIR/$component/$version/.ready" ]; then
        echo "== $component: present ($version)"
        continue
    fi

    mkdir -p "$INPUTS_DIR"
    download_component "$component" "$version" "$INPUTS_DIR"
    echo "== $component: ready ($version)"
done

echo "All requested inputs are ready."
