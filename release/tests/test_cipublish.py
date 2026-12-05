"""The publish_stable wiring must match the cipublish CLI it drives.

Job 12791 (the 6.0.0 bootstrap, 2026-12-06): `publish_stable` passed
`--repo .` to the `manifest` subcommand, but `--repo` is a top-level
argument of `release.cipublish` - the pipeline burned a full 6.0.0
build (all five binaries, verified in the trace) before dying at the
argument parse with nothing uploaded. The pin extracts the CI's
invocations, resolves the bootstrap conditionals, and parses them
through the real argument spec.
"""
import re
import shlex
from pathlib import Path

from release.cipublish import _build_parser

REPO_ROOT = Path(__file__).resolve().parents[2]


def _extract_invocations(ci_text):
    """The argv vectors of every `python3 -m release.cipublish` call in
    the CI, with the shell conditionals resolved for the bootstrap path
    (the baseline variables are set) and the variables replaced."""
    invocations = []
    lines = ci_text.splitlines()
    for i, line in enumerate(lines):
        marker = line.find("python3 -m release.cipublish")
        if marker == -1:
            continue
        chunk = line[marker:].strip().rstrip("\\").strip()
        j = i + 1
        while j < len(lines) and lines[j].rstrip().endswith("\\"):
            chunk += " " + lines[j].strip()[:-1]
            j += 1
        # a trailing pipeline (| tee) is not part of the argv
        chunk = chunk.split("|")[0]
        # resolve ${VAR:+words} for the bootstrap path, drop variables
        chunk = re.sub(r"\$\{[A-Za-z_]+:\+([^}]*)\}", lambda m: m.group(1).strip(), chunk)
        chunk = re.sub(r"\$\{[A-Za-z_]+\}|\$[A-Za-z_]+", "x", chunk)
        argv = shlex.split(chunk)
        assert argv[:3] == ["python3", "-m", "release.cipublish"]
        invocations.append(argv[3:])
    return invocations


def test_publish_stable_commands_parse_against_the_cipublish_cli():
    ci_text = (REPO_ROOT / ".gitlab-ci.yml").read_text()
    invocations = _extract_invocations(ci_text)
    # exactly the two invocations the stable pipeline makes
    assert [inv[0] for inv in invocations] == ["verify", "manifest"]
    parser = _build_parser()
    for argv in invocations:
        # a SystemExit(2) here is the job-12791 failure mode
        parsed = parser.parse_args(argv)
        assert parsed.command in ("verify", "manifest")
