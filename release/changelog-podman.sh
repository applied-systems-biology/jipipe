#!/usr/bin/env bash
# Changelog housekeeping podman runner (#1440, plan task 6).
#
# Runs the CLI inside an isolated container. Credentials travel ONLY via
# a 0600 env file that is removed when the run ends; they are never
# echoed, never passed as CLI arguments, and never written to the
# mounts. The git mirror and the release package are mounted read-only;
# only the work directory is writable (the .releases/ state lives there).
#
# Environment:
#   JIPIPE_CHANGELOG_MIRROR   path of the bare git mirror (required)
#   JIPIPE_CHANGELOG_WORKDIR  writable work dir, also the CLI cwd (required)
#   OPENCODE_CONFIG           defaults to ~/.config/opencode/opencode.jsonc
#   SQUIDEX_SECRET_FILE       defaults to /home/ruman/tmp/squidex-secret.txt
#   GITLAB_TOKEN_FILE         defaults to /home/ruman/tmp/gitlab-api-token.txt
#   LLM_TIMEOUT_SECONDS       optional passthrough (default 180 in the client)
#
# Usage: release/changelog-podman.sh <changelog subcommand and args...>
# Example:
#   release/changelog-podman.sh plan-source --repo /mirror
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
IMAGE_TAG="jipipe-changelog-housekeeping"

MIRROR="${JIPIPE_CHANGELOG_MIRROR:?set JIPIPE_CHANGELOG_MIRROR to the bare mirror path}"
WORKDIR="${JIPIPE_CHANGELOG_WORKDIR:?set JIPIPE_CHANGELOG_WORKDIR to a writable work dir}"
OPENCODE_CONFIG="${OPENCODE_CONFIG:-$HOME/.config/opencode/opencode.jsonc}"
SQUIDEX_SECRET_FILE="${SQUIDEX_SECRET_FILE:-/home/ruman/tmp/squidex-secret.txt}"
GITLAB_TOKEN_FILE="${GITLAB_TOKEN_FILE:-/home/ruman/tmp/gitlab-api-token.txt}"

for required in "$OPENCODE_CONFIG" "$SQUIDEX_SECRET_FILE" "$GITLAB_TOKEN_FILE"; do
    if [ ! -f "$required" ]; then
        echo "missing required credential file: $required" >&2
        exit 2
    fi
done
if [ ! -d "$MIRROR" ]; then
    echo "mirror directory not found: $MIRROR" >&2
    exit 2
fi

podman build -q -t "$IMAGE_TAG" -f "$SCRIPT_DIR/Containerfile" \
    "$SCRIPT_DIR" >/dev/null

ENV_FILE="$(mktemp /tmp/opencode/changelog-env.XXXXXX)"
chmod 600 "$ENV_FILE"
cleanup() { rm -f "$ENV_FILE"; }
trap cleanup EXIT INT TERM

# LLM credentials from the opencode provider config (asb-hki); the
# gateway serves the OpenAI-compatible API under /v1 (probed 2026-12-06)
python3 - "$OPENCODE_CONFIG" >> "$ENV_FILE" <<'PYEOF'
import json
import re
import sys

text = open(sys.argv[1]).read()
text = re.sub(r"/\*.*?\*/", "", text, flags=re.S)
text = re.sub(r"^\s*//.*$", "", text, flags=re.M)
settings = json.loads(text)["providers"]["asb-hki"]["settings"]
base = settings["baseURL"].rstrip("/")
if not base.endswith("/v1"):
    base += "/v1"
print(f"LLM_BASE_URL={base}")
print(f"LLM_API_KEY={settings['apiKey']}")
print("LLM_MODEL=aquifer")
PYEOF
echo "SQUIDEX_CLIENT_ID=jipipe-website:opencode" >> "$ENV_FILE"
echo "SQUIDEX_CLIENT_SECRET=$(cat "$SQUIDEX_SECRET_FILE")" >> "$ENV_FILE"
echo "JIPIPE_RELEASE_GITLAB_TOKEN=$(cat "$GITLAB_TOKEN_FILE")" >> "$ENV_FILE"
# operator passthrough for engine knobs (unset vars contribute nothing)
env | grep -E '^(LLM_TIMEOUT_SECONDS|JIPIPE_CHANGELOG_DECISIONS|JIPIPE_CHANGELOG_SKIP_LOG)=' \
    >> "$ENV_FILE" || true

mkdir -p "$WORKDIR"
rc=0
podman run --rm \
    --env-file "$ENV_FILE" \
    -v "$MIRROR":/mirror:ro \
    -v "$SCRIPT_DIR":/app/release:ro \
    -v "$WORKDIR":/work:rw \
    -w /work \
    "$IMAGE_TAG" python3 -m release.changelog "$@" || rc=$?
exit "$rc"
