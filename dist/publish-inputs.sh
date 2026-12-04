#!/usr/bin/env bash
#
# Publishes the distribution build inputs to the GitLab generic package
# registry (work item #1374). Run this whenever a template, the Maven
# dependency repository, the JDK or the embedding model bundle changes.
#
# Source of truth is a jipipe-distribution-files checkout (the repository is
# kept read-only after this migration; new content is still edited there or
# locally, then published from here). The published bundles are immutable:
# re-publishing an existing version is refused unless --force is given, which
# requires a deliberate decision because builds pin versions.
#
# Usage:
#   publish-inputs.sh --from DIR --version V [--components a,b,c]
#                     [--project 131] [--force] [--dry-run]
#
#   --from       jipipe-distribution-files checkout (old layout)
#   --version    bundle version, e.g. 2026.12.04 or 2026.12.04.1
#
# Components and their old-layout sources:
#   templates-linux-x64     scripts/dist-templates/linux-x64
#   templates-win-x64       scripts/dist-templates/win-x64
#   templates-macos-arm64   scripts/dist-templates/macos-arm64
#   templates-nsis          scripts/dist-templates/nsis
#   templates-jaunch        scripts/dist-templates/jaunch
#   maven-dependencies      scripts/maven-dependencies
#   jdk21                   scripts/jdk-21.0.8+9
#   plugin-dependencies     scripts/plugin-dependencies
#   embedding-model-bundle  scripts/embedding-model-bundle
#
# Authentication: $DIST_INPUTS_TOKEN (PRIVATE-TOKEN) or $CI_JOB_TOKEN
# (Bearer). Publishing requires the Developer role or higher.
#
# Each component is uploaded as a single tar.gz plus a .sha256 sidecar to
#   jipipe-dist-<component>/<version>/<component>-<version>.tar.gz

set -euo pipefail

GITLAB_URL="${DIST_GITLAB_URL:-https://asb-git.hki-jena.de}"
PROJECT="131"
FROM=""
VERSION=""
COMPONENTS=""
FORCE=0
DRY_RUN=0

ALL_COMPONENTS="templates-linux-x64 templates-win-x64 templates-macos-arm64 templates-nsis templates-jaunch maven-dependencies jdk21 plugin-dependencies embedding-model-bundle"

while [ $# -gt 0 ]; do
    case "$1" in
        --from) FROM="$(cd "$2" && pwd)"; shift 2 ;;
        --version) VERSION="$2"; shift 2 ;;
        --components) COMPONENTS="$2"; shift 2 ;;
        --project) PROJECT="$2"; shift 2 ;;
        --force) FORCE=1; shift ;;
        --dry-run) DRY_RUN=1; shift ;;
        -h|--help) grep '^#' "$0" | sed 's/^# \{0,1\}//'; exit 0 ;;
        *) echo "Unknown argument: $1" >&2; exit 1 ;;
    esac
done

[ -n "$FROM" ] || { echo "--from is required" >&2; exit 1; }
[ -n "$VERSION" ] || { echo "--version is required" >&2; exit 1; }

if [ -z "$COMPONENTS" ]; then
    COMPONENTS="$ALL_COMPONENTS"
else
    COMPONENTS="$(echo "$COMPONENTS" | tr ',' ' ')"
fi

for component in $COMPONENTS; do
    case " $ALL_COMPONENTS " in
        *" $component "*) ;;
        *) echo "ERROR: unknown component '$component' (known: $ALL_COMPONENTS)" >&2; exit 1 ;;
    esac
done

auth_args() {
    if [ -n "${DIST_INPUTS_TOKEN:-}" ]; then
        echo "--header PRIVATE-TOKEN:$DIST_INPUTS_TOKEN"
    elif [ -n "${CI_JOB_TOKEN:-}" ]; then
        echo "--header Authorization:Bearer:$CI_JOB_TOKEN"
    else
        echo "ERROR: no token (set DIST_INPUTS_TOKEN or CI_JOB_TOKEN)" >&2
        exit 1
    fi
}

source_dir_of() {
    local component="$1"
    case "$component" in
        templates-linux-x64) echo "$FROM/scripts/dist-templates/linux-x64" ;;
        templates-win-x64) echo "$FROM/scripts/dist-templates/win-x64" ;;
        templates-macos-arm64) echo "$FROM/scripts/dist-templates/macos-arm64" ;;
        templates-nsis) echo "$FROM/scripts/dist-templates/nsis" ;;
        templates-jaunch) echo "$FROM/scripts/dist-templates/jaunch" ;;
        maven-dependencies) echo "$FROM/scripts/maven-dependencies" ;;
        jdk21) echo "$FROM/scripts/jdk-21.0.8+9" ;;
        plugin-dependencies) echo "$FROM/scripts/plugin-dependencies" ;;
        embedding-model-bundle) echo "$FROM/scripts/embedding-model-bundle" ;;
        *) return 1 ;;
    esac
}

version_exists() {
    local component="$1"
    local url="$GITLAB_URL/api/v4/projects/$PROJECT/packages?package_name=jipipe-dist-$component&package_version=$VERSION&per_page=1"
    local code
    code="$(curl --silent --show-error --output /tmp/dist-inputs-lookup.json --write-out "%{http_code}" $(auth_args) "$url" || true)"
    [ "$code" = "200" ] || { echo "ERROR: lookup of $component failed (HTTP $code)" >&2; exit 1; }
    python3 -c 'import json,sys; print("yes" if json.load(open("/tmp/dist-inputs-lookup.json")) else "no")'
}

for component in $COMPONENTS; do
    src="$(source_dir_of "$component")"
    if [ ! -d "$src" ]; then
        echo "ERROR: source directory not found: $src" >&2
        exit 1
    fi

    echo "== $component"
    if [ "$DRY_RUN" -eq 0 ]; then
        if [ "$(version_exists "$component")" = "yes" ] && [ "$FORCE" -eq 0 ]; then
            echo "   ERROR: version $VERSION already exists for $component." >&2
            echo "          Published bundles are immutable; pass --force only after a deliberate decision." >&2
            exit 1
        fi
    else
        echo "   (dry run) would publish $src as jipipe-dist-$component/$VERSION"
        continue
    fi

    staging="$(mktemp -d "${TMPDIR:-/tmp}/dist-inputs-XXXXXX")"
    cleanup() { rm -rf "$staging"; }
    trap cleanup EXIT

    bundle="jipipe-dist-$component-$VERSION.tar.gz"

    echo "   packing $src"
    tar -C "$src" --sort=name --owner=0 --group=0 --numeric-owner \
        --mtime='2020-01-01 00:00:00 UTC' -czf "$staging/$bundle" .
    ( cd "$staging" && sha256sum "$bundle" > "$bundle.sha256" )

    base="$GITLAB_URL/api/v4/projects/$PROJECT/packages/generic/jipipe-dist-$component/$VERSION"
    echo "   uploading $(du -h "$staging/$bundle" | cut -f1)"
    curl --silent --show-error --fail --location --retry 3 --retry-delay 5 --retry-all-errors \
        $(auth_args) --upload-file "$staging/$bundle" "$base/$bundle"
    curl --silent --show-error --fail --location --retry 3 --retry-delay 5 --retry-all-errors \
        $(auth_args) --upload-file "$staging/$bundle.sha256" "$base/$bundle.sha256"

    # Verify the upload: a redirect or a silently dropped body would
    # otherwise leave a package without its bundle (observed once: a
    # sign-in redirect swallowed the tar.gz while curl --fail reported
    # success for the 3xx response).
    echo "   verifying upload"
    verify_out="$(mktemp "${TMPDIR:-/tmp}/dist-inputs-verify-XXXXXX")"
    code="$(curl --silent --show-error --location --output "$verify_out" --write-out "%{http_code}" \
        $(auth_args) "$base/$bundle")"
    if [ "$code" != "200" ]; then
        echo "ERROR: verification download of $bundle failed (HTTP $code)" >&2
        rm -f "$verify_out"
        exit 1
    fi
    local_sum="$(sha256sum "$staging/$bundle" | cut -d' ' -f1)"
    remote_sum="$(sha256sum "$verify_out" | cut -d' ' -f1)"
    rm -f "$verify_out"
    if [ "$local_sum" != "$remote_sum" ]; then
        echo "ERROR: verification mismatch for $bundle (local $local_sum, remote $remote_sum)" >&2
        exit 1
    fi
    echo "   published"
    cleanup
    trap - EXIT
done

echo "Done."