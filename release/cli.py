"""Command line interface for the release controller (plan task 3.5).

    python3 -m release status --baseline SHA [--head REF]
    python3 -m release plan --baseline SHA --milestones 42,45 [--fix-issues 429]
                            [--output plan.json]

Read-only by construction: neither command writes anything remote; the
only file the controller creates is the plan JSON passed via --output.
Exit codes: 0 success, 1 blocked plan, 2 controller error.

GitLab wiring (production): the client, MR provenance, milestone
descriptions and the readiness lookup are built from the environment -
JIPIPE_RELEASE_GITLAB_URL (default https://asb-git.hki-jena.de),
JIPIPE_RELEASE_GITLAB_TOKEN, JIPIPE_RELEASE_PROJECT_ID (default 131).
"""

import argparse
import json
import os
import sys
from pathlib import Path

from release.units import ReleaseError

# The planner and GitLab imports stay function-local: `validate-mr` (and the
# CI image it runs on) has no PyYAML, and the planner stack needs it
# (regression found in review 2026-12-06: the promotion MR's validation
# pipeline crashed on import before ever validating).

DEFAULT_GITLAB_URL = "https://asb-git.hki-jena.de"
DEFAULT_PROJECT_ID = "131"
DEFAULT_MAINLINE = "master"


def build_parser():
    parser = argparse.ArgumentParser(prog="release", description="JIPipe release controller")
    common = argparse.ArgumentParser(add_help=False)
    common.add_argument("--repo", default=".", help="path to the JIPipe repository checkout")
    subparsers = parser.add_subparsers(dest="command", required=True)

    status = subparsers.add_parser("status", help="report integration units and their state", parents=[common])
    status.add_argument("--baseline", required=True)
    status.add_argument("--head", default=DEFAULT_MAINLINE)

    plan = subparsers.add_parser("plan", help="construct an immutable promotion plan", parents=[common])
    plan.add_argument("--baseline", required=True)
    plan.add_argument("--head", default=DEFAULT_MAINLINE)
    plan.add_argument("--milestones", required=True, help="comma separated milestone ids")
    plan.add_argument("--fix-issues", default="", help="comma separated issue iids of selected independent fixes")
    plan.add_argument(
        "--stable-base",
        required=True,
        help="the pinned stable commit this promotion builds on (review "
        "2026-12-06: a plan without it can never be prepared or merged safely)",
    )
    plan.add_argument("--ledger-dir", default=None)
    plan.add_argument(
        "--decision-dir",
        default=None,
        help="directory with recorded Pi decisions and overrides "
        "(default: <repo>/.releases/classifications)",
    )
    plan.add_argument("--output", default=None, help="write the plan JSON to this path")

    classify = subparsers.add_parser(
        "classify",
        help="classify a unit's semver bump with Pi, or record an override (#1375)",
        parents=[common],
    )
    classify.add_argument("--source-sha", required=True)
    classify.add_argument("--base", default=None, help="diff base (default: first parent)")
    classify.add_argument(
        "--pi-command", default=None, help="Pi command (JSON on stdin, decision JSON on stdout)"
    )
    classify.add_argument("--decision-dir", default=None)
    classify.add_argument(
        "--override-bump", default=None, choices=("none", "minor", "major")
    )
    classify.add_argument("--override-reason", default=None)
    classify.add_argument("--recorded-by", default=None)

    validate = subparsers.add_parser(
        "validate-mr",
        help="validate the integration ledger a promotion MR carries (plan task 5.4)",
    )
    validate.add_argument("--ledger-dir", default=".releases/promotions")

    prepare = subparsers.add_parser(
        "prepare",
        help="replay a plan file locally into a worktree (the dry run, brief 5.2)",
        parents=[common],
    )
    prepare.add_argument("--plan", required=True, help="path to the plan JSON")
    prepare.add_argument("--worktree", required=True, help="worktree path to create")

    openmr = subparsers.add_parser(
        "open-mr",
        help="push the prepared branch and open the promotion MR (brief 5.3)",
        parents=[common],
    )
    openmr.add_argument("--plan", required=True, help="path to the plan JSON")
    openmr.add_argument("--worktree", required=True, help="the prepared worktree")
    openmr.add_argument("--remote", default="origin", help="git remote to push to")
    openmr.add_argument("--target", default="stable", help="target branch of the MR")

    merge = subparsers.add_parser(
        "merge",
        help="perform the controlled merge of a promotion MR (brief 6.2)",
        parents=[common],
    )
    merge.add_argument("--mr", required=True, type=int, help="the promotion MR iid")
    merge.add_argument("--plan", required=True, help="path to the plan JSON")
    merge.add_argument("--worktree", required=True, help="the prepared worktree")
    merge.add_argument("--remote", default="origin")
    merge.add_argument("--target", default="stable")

    publish = subparsers.add_parser(
        "publish",
        help="verify a completed stable publication and close its milestones",
        parents=[common],
    )
    publish.add_argument("--version", required=True, help="the published stable version")

    resume = subparsers.add_parser(
        "resume",
        help="report (and optionally retry) an incomplete stable publication",
        parents=[common],
    )
    resume.add_argument("--version", required=True)
    resume.add_argument(
        "--retry",
        action="store_true",
        help="retry a failed stable publication pipeline via the API",
    )

    return parser


def _print_status(report):
    print(f"baseline: {report.baseline}")
    print(f"head:     {report.head}")
    print(f"units:    {len(report.units)}")
    for unit in report.units:
        attribution = report.attributions[unit.sha]
        markers = []
        if unit.sha in report.excluded:
            markers.append(f"excluded ({report.excluded[unit.sha]})")
        if unit.sha in report.blocked:
            markers.append(f"blocked ({', '.join(report.blocked[unit.sha])})")
        milestone_text = (
            ",".join(str(m) for m in attribution.milestone_ids) or "-"
        )
        suffix = f"  [{'; '.join(markers)}]" if markers else ""
        print(
            f"  #{unit.order} {unit.sha[:12]} {unit.kind:<12} "
            f"mr={unit.mr_iids or '-'} m={milestone_text}{suffix} | {unit.subject}"
        )


def _print_plan(plan):
    state = "BLOCKED" if plan.blocked else "READY"
    print(f"plan: {state}")
    print(f"include milestones: {plan.include_milestones}")
    print(f"units: {len(plan.units)}")
    for unit in plan.units:
        print(f"  unit {unit.sha[:12]} {unit.kind:<12} | {unit.subject}")
    for reason in plan.reasons:
        print(f"  reason: {reason}")
    for sha, why in sorted(plan.excluded.items()):
        print(f"  excluded {sha[:12]}: {why}")
    print(f"digest: {plan.digest()}")


def _default_decision_dir(repo):
    return Path(repo) / ".releases" / "classifications"


def _default_planner_factory(args, repo):
    from release.gitlab import (
        GitLabClient,
        gitlab_milestone_descriptions,
        gitlab_mr_provider,
        gitlab_readiness,
    )
    from release.planner import ReleasePlanner

    token = os.environ.get("JIPIPE_RELEASE_GITLAB_TOKEN")
    url = os.environ.get("JIPIPE_RELEASE_GITLAB_URL", DEFAULT_GITLAB_URL)
    project_id = os.environ.get("JIPIPE_RELEASE_PROJECT_ID", DEFAULT_PROJECT_ID)
    ledger_dir = Path(args.ledger_dir) if getattr(args, "ledger_dir", None) else Path(repo) / ".releases" / "promotions"
    decision_dir = (
        Path(args.decision_dir)
        if getattr(args, "decision_dir", None)
        else _default_decision_dir(repo)
    )
    if not token:
        if args.command == "plan":
            raise ReleaseError(
                "JIPIPE_RELEASE_GITLAB_TOKEN is not set; plan requires MR provenance, "
                "milestone descriptions and readiness evidence"
            )
        print(
            "warning: JIPIPE_RELEASE_GITLAB_TOKEN not set; MR provenance is unavailable",
            file=sys.stderr,
        )
        return ReleasePlanner(repo, ledger_dir=ledger_dir, decision_dir=decision_dir)
    client = GitLabClient(base_url=url, project_id=project_id, token=token)
    return ReleasePlanner(
        repo,
        mr_provider=gitlab_mr_provider(client),
        milestone_descriptions=gitlab_milestone_descriptions(client),
        readiness=gitlab_readiness(client),
        ledger_dir=ledger_dir,
        decision_dir=decision_dir,
    )


def _validate_mr(ledger_dir):
    """Validate the integration ledger a promotion MR carries (task 5.4).

    Fail-closed: a missing, malformed or double-accounted ledger refuses
    the promotion. Returns the process exit code.
    """
    from release.ledger import IntegrationLedger, LedgerError

    path = Path(ledger_dir)
    try:
        state = IntegrationLedger.load(path)
    except LedgerError as error:
        print(f"validate-mr: REFUSED: {error}", file=sys.stderr)
        return 1
    if not state.plan_ids:
        print(
            "validate-mr: REFUSED: no promotion ledger found; a promotion MR "
            "must carry the integration ledger in .releases/promotions/",
            file=sys.stderr,
        )
        return 1
    units = sum(1 for entry in state.entries if entry["promotion_commit_sha"])
    for plan_id in state.plan_ids:
        print(f"validate-mr: plan {plan_id}")
    print(f"validate-mr: {len(state.plan_ids)} plan(s), {units} integrated unit(s)")
    print("validate-mr: PASS")
    return 0


def _load_plan_or_none(args):
    from release.planfile import load_plan

    return load_plan(args.plan)


def _prepare(args, repo):
    """Local preparation from a plan file (Phase 6, brief 5.2)."""
    from release.prepare import prepare as run_prepare

    plan = _load_plan_or_none(args)
    result = run_prepare(plan, repo, Path(args.worktree))
    print(f"plan:        {plan.digest()}")
    print(f"branch:      {result.branch}")
    print(f"stable base: {result.stable_base}")
    for mapping in result.mappings:
        print(f"  {mapping.source_sha[:12]} -> {mapping.promotion_commit_sha[:12]}")
    print(f"ledger commit: {result.ledger_commit_sha}")
    print(f"next: release open-mr --plan {args.plan} --worktree {args.worktree}")
    return 0


def _open_mr(args, repo):
    """Push the prepared branch and open the promotion MR (Phase 6, brief 5.3)."""
    from release.gitlab import GitLabClient
    from release.promote import open_mr

    token = os.environ.get("JIPIPE_RELEASE_GITLAB_TOKEN")
    if not token:
        raise ReleaseError(
            "JIPIPE_RELEASE_GITLAB_TOKEN is not set; open-mr requires write "
            "authorization (a project access token with api scope)"
        )
    url = os.environ.get("JIPIPE_RELEASE_GITLAB_URL", DEFAULT_GITLAB_URL)
    project_id = os.environ.get("JIPIPE_RELEASE_PROJECT_ID", DEFAULT_PROJECT_ID)
    client = GitLabClient(base_url=url, project_id=project_id, token=token)
    plan = _load_plan_or_none(args)
    mr, created = open_mr(
        plan, repo, args.worktree, client, remote=args.remote, target_branch=args.target
    )
    state = "opened" if created else "already open"
    print(f"promotion MR !{mr['iid']} {state}: {mr.get('web_url', '')}")
    return 0


def _classify(args, repo):
    """Classify a unit's semver bump with Pi or record an override (6.4)."""
    import shlex
    import subprocess

    from release.pi import (
        COMPATIBILITY_POLICY,
        invoke_pi,
        save_decision_record,
        save_override_record,
    )

    decision_dir = (
        Path(args.decision_dir) if args.decision_dir else _default_decision_dir(repo)
    )
    if len(args.source_sha) != 40 or any(
        c not in "0123456789abcdef" for c in args.source_sha.lower()
    ):
        raise ReleaseError(
            f"--source-sha must be a full 40-character commit SHA, got "
            f"{args.source_sha!r}; records are keyed by the exact SHA and a "
            "short sha would never match the planner's lookup"
        )
    if args.override_bump:
        path = save_override_record(
            decision_dir,
            args.source_sha,
            bump=args.override_bump,
            reason=args.override_reason,
            recorded_by=args.recorded_by,
        )
        print(f"override recorded: {path}")
        return 0
    if not args.pi_command:
        raise ReleaseError("classify needs --pi-command or --override-bump")
    base = args.base
    if not base:
        result = subprocess.run(
            ["git", "-C", str(repo), "rev-parse", f"{args.source_sha}^"],
            capture_output=True,
            text=True,
        )
        if result.returncode != 0:
            raise ReleaseError(
                f"cannot determine the diff base of {args.source_sha}: {result.stderr.strip()}"
            )
        base = result.stdout.strip()
    subject = subprocess.run(
        ["git", "-C", str(repo), "show", "-s", "--format=%s", args.source_sha],
        capture_output=True,
        text=True,
        check=True,
    ).stdout.strip()
    files = (
        subprocess.run(
            [
                "git",
                "-C",
                str(repo),
                "diff-tree",
                "-r",
                "--name-only",
                "--no-commit-id",
                base,
                args.source_sha,
            ],
            capture_output=True,
            text=True,
            check=True,
        )
        .stdout.strip()
        .splitlines()
    )
    shortstat = subprocess.run(
        [
            "git",
            "-C",
            str(repo),
            "diff-tree",
            "-r",
            "--shortstat",
            "--no-commit-id",
            base,
            args.source_sha,
        ],
        capture_output=True,
        text=True,
        check=True,
    ).stdout.strip()
    trailers = subprocess.run(
        ["git", "-C", str(repo), "show", "-s", "--format=%B", args.source_sha],
        capture_output=True,
        text=True,
        check=True,
    )
    parsed = subprocess.run(
        ["git", "interpret-trailers", "--parse"],
        input=trailers.stdout,
        capture_output=True,
        text=True,
        check=True,
    ).stdout
    trailer_lines = [line.strip() for line in parsed.splitlines() if line.strip()]
    input_payload = {
        "source_sha": args.source_sha,
        "base_sha": base,
        "subject": subject,
        "files": files,
        "diff_stat": shortstat,
        "release_trailers": trailer_lines,
        "compatibility_policy": COMPATIBILITY_POLICY,
    }
    command = shlex.split(args.pi_command)
    decision = invoke_pi(command, input_payload)
    path = save_decision_record(
        decision_dir, args.source_sha, decision, input_payload, command
    )
    print(json.dumps(decision, indent=2, sort_keys=True))
    print(f"decision recorded: {path}")
    return 0


def _merge(args, repo):
    """Controlled merge of a promotion MR (Phase 6, brief 6.2)."""
    import json as _json

    from release.gitlab import GitLabClient
    from release.promote import merge_mr

    token = os.environ.get("JIPIPE_RELEASE_GITLAB_TOKEN")
    if not token:
        raise ReleaseError(
            "JIPIPE_RELEASE_GITLAB_TOKEN is not set; merge requires write "
            "authorization"
        )
    url = os.environ.get("JIPIPE_RELEASE_GITLAB_URL", DEFAULT_GITLAB_URL)
    project_id = os.environ.get("JIPIPE_RELEASE_PROJECT_ID", DEFAULT_PROJECT_ID)
    client = GitLabClient(base_url=url, project_id=project_id, token=token)
    plan = _load_plan_or_none(args)
    receipt = merge_mr(
        plan,
        repo,
        args.worktree,
        client,
        mr_iid=args.mr,
        remote=args.remote,
        target_branch=args.target,
    )
    print("merge receipt (evidence for the stable publication gate):")
    print(_json.dumps(receipt, indent=2, sort_keys=True))
    print("next: the stable publication pipeline verifies this receipt and publishes")
    return 0


def _write_client():
    from release.gitlab import GitLabClient

    token = os.environ.get("JIPIPE_RELEASE_GITLAB_TOKEN")
    if not token:
        raise ReleaseError(
            "JIPIPE_RELEASE_GITLAB_TOKEN is not set; this command requires write "
            "authorization"
        )
    url = os.environ.get("JIPIPE_RELEASE_GITLAB_URL", DEFAULT_GITLAB_URL)
    project_id = os.environ.get("JIPIPE_RELEASE_PROJECT_ID", DEFAULT_PROJECT_ID)
    return GitLabClient(base_url=url, project_id=project_id, token=token)


def _publish(args, repo):
    """Verify a completed stable publication, close its milestones (6.3)."""
    import json as _json

    from release.publishing import publish

    client = _write_client()
    state = publish(client, args.version)
    print(f"publication {state['version']}: manifest + release verified")
    print(f"  milestones closed: {state['milestones_closed'] or 'none'}")
    print(f"  already closed: {state['milestones_already_closed'] or 'none'}")
    print(_json.dumps(state["manifest"], indent=2, sort_keys=True))
    return 0


def _resume(args, repo):
    """Recovery state for an incomplete stable publication (6.3)."""
    import json as _json

    from release.publishing import resume

    client = _write_client()
    state = resume(client, args.version, retry=args.retry)
    print(f"publication {args.version}:")
    print(f"  manifest exists:    {state['manifest_exists']}")
    print(f"  registry packages:  {len(state['registry_packages'])}")
    print(f"  GitLab release:     {state['release_exists']}")
    pipeline = state.get("pipeline") or {}
    print(f"  stable pipeline:    {pipeline.get('status', 'none')} (id {pipeline.get('id', '-')})")
    if state["retried"]:
        retried = state.get("retried_pipeline") or {}
        print(f"  retry issued: pipeline {retried.get('id')} ({retried.get('status')})")
    elif pipeline.get("status") == "failed":
        print("  use --retry to retrigger the failed pipeline (uploads are idempotent)")
    print(_json.dumps({k: v for k, v in state.items() if k != "manifest"}, indent=2, sort_keys=True, default=str))
    return 0


def main(argv=None, planner_factory=None):
    args = build_parser().parse_args(argv)
    if args.command == "validate-mr":
        return _validate_mr(args.ledger_dir)
    repo = Path(args.repo).resolve()
    try:
        if args.command == "prepare":
            return _prepare(args, repo)
        if args.command == "open-mr":
            return _open_mr(args, repo)
        if args.command == "merge":
            return _merge(args, repo)
        if args.command == "classify":
            return _classify(args, repo)
        if args.command == "publish":
            return _publish(args, repo)
        if args.command == "resume":
            return _resume(args, repo)
        planner = (planner_factory or _default_planner_factory)(args, repo)
        if args.command == "status":
            report = planner.status(args.baseline, args.head)
            _print_status(report)
            return 0
        milestones = sorted({int(value) for value in args.milestones.split(",") if value.strip()})
        fix_issues = [int(value) for value in args.fix_issues.split(",") if value.strip()]
        ledger_dir = Path(args.ledger_dir) if args.ledger_dir else None
        if ledger_dir is not None:
            planner.ledger_dir = ledger_dir
        if args.command == "plan" and getattr(planner, "preloaded_ledger", None) is None:
            # the promotion ledger lives on stable: load it from the pinned
            # stable ref so promoted units are excluded (rehearsal finding
            # 2026-12-06)
            from release.ledger import IntegrationLedger, LedgerError

            try:
                planner.preloaded_ledger = IntegrationLedger.load_from_git(
                    repo, args.stable_base
                )
            except (LedgerError, ReleaseError) as error:
                raise ReleaseError(
                    f"cannot read the promotion ledger from the stable base "
                    f"{args.stable_base}: {error}"
                )
        plan = planner.plan(
            milestones,
            args.baseline,
            args.head,
            stable_base=args.stable_base,
            fix_issues=fix_issues,
        )
        _print_plan(plan)
        if args.output:
            Path(args.output).write_text(plan.to_json())
        return 1 if plan.blocked else 0
    except ReleaseError as error:
        print(f"error: {error}", file=sys.stderr)
        return 2


if __name__ == "__main__":
    sys.exit(main())
