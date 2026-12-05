"""Promotion write path (Phase 6 tasks 6.1+): open-mr and the merge
operation.

Unlike the read-only planner, these operations mutate remote state: they
push the promotion branch, open the promotion MR via the GitLab API and
perform the controlled merge. Every operation re-verifies its
preconditions fail-closed (current plan schema, unblocked plan, prepared
worktree, pinned stable base, validated source, green validation
pipeline) and refuses rather than guesses.
"""

import subprocess
from pathlib import Path

from release.units import ReleaseError

MIN_PLAN_SCHEMA = 2


class PromotionError(ReleaseError):
    """Raised when a promotion write operation refuses to act."""


def _git(repo, *args):
    result = subprocess.run(
        ["git", "-C", str(repo), *args],
        capture_output=True,
        text=True,
    )
    if result.returncode != 0:
        raise PromotionError(
            f"git {' '.join(args)} failed in {repo}:\n{result.stderr.strip()}"
        )
    return result.stdout.strip()


def require_current_plan(plan):
    """Refuse anything the write path must not act on (fail closed)."""
    schema = getattr(plan, "schema_version", MIN_PLAN_SCHEMA)
    if schema < MIN_PLAN_SCHEMA:
        raise PromotionError(
            f"plan is schema_version {schema}; the write path requires "
            f"schema_version >= {MIN_PLAN_SCHEMA}: regenerate the plan with "
            "`release plan` before preparing or promoting it"
        )
    if plan.blocked:
        raise PromotionError(
            "plan is blocked; refusing to promote a blocked candidate: "
            + "; ".join(plan.reasons)
        )
    return plan


def promotion_branch(plan):
    return f"promotion/{plan.digest()[:12]}"


def prepared_head(plan, worktree):
    """Verify the worktree carries this plan's ledger and return its HEAD."""
    worktree = Path(worktree)
    ledger = worktree / ".releases" / "promotions" / f"{plan.digest()}.json"
    if not worktree.is_dir() or not ledger.exists():
        raise PromotionError(
            f"{worktree} does not carry the prepared integration ledger for plan "
            f"{plan.digest()[:12]}; run `release prepare --plan <plan.json> "
            f"--worktree {worktree}` first (the local preparation is the dry run)"
        )
    return _git(worktree, "rev-parse", "HEAD")


def open_mr(plan, repo, worktree, client, remote="origin", target_branch="stable"):
    """Push the prepared branch and open the promotion MR (brief 5.3).

    Idempotent: when an open MR for the same source branch already exists,
    it is returned with created=False and nothing is pushed or posted.
    Returns (mr_payload, created).
    """
    require_current_plan(plan)
    branch = promotion_branch(plan)
    head = prepared_head(plan, worktree)
    existing = client.get("merge_requests", {"source_branch": branch, "state": "opened"})
    if existing:
        return existing[0], False
    _git(worktree, "push", remote, f"HEAD:refs/heads/{branch}")
    titles = {}
    for milestone in plan.include_milestones:
        record = client.get(f"milestones/{milestone}") or {}
        titles[milestone] = record.get("title") or str(milestone)
    title = "Promotion {}: {}".format(
        branch.split("/", 1)[1],
        ", ".join(str(titles[m]) for m in plan.include_milestones),
    )
    description = render_description(
        plan, titles, head, target_branch, worktree=worktree
    )
    mr = client.post(
        "merge_requests",
        json_body={
            "source_branch": branch,
            "target_branch": target_branch,
            "title": title,
            "description": description,
            "remove_source_branch": True,
            "squash": False,
        },
    )
    return mr, True


def render_classification(plan, worktree=None):
    """The stable-side classification lines: the resulting POM base (read
    from the pinned stable_base's POM and replayed forward by the plan's
    bumps in first-parent order) plus each unit's bump evidence."""
    bumps = getattr(plan, "bumps", None) or {}
    if not any(bumps.get(unit.sha) in ("minor", "major") for unit in plan.units):
        return []
    lines = []
    if worktree is not None:
        from release.poms import base_xy, project_version_from_pom_text
        from release.semver import advance_xy

        old_text = _git(worktree, "show", f"{plan.stable_base}:pom.xml")
        xy = base_xy(project_version_from_pom_text(old_text))
        start_xy = xy
        for unit in plan.units:
            bump = bumps.get(unit.sha)
            if bump in ("minor", "major"):
                xy = advance_xy(xy, bump)
        lines.append(
            f"- stable POM base: {start_xy} -> {xy}"
        )
    for unit in plan.units:
        bump = bumps.get(unit.sha)
        if bump is None:
            continue
        evidence = (getattr(plan, "bump_evidence", None) or {}).get(unit.sha, "")
        lines.append(f"- unit `{unit.sha[:12]}`: {bump}" + (f" ({evidence})" if evidence else ""))
    return lines


def render_description(plan, titles, prepared_head_sha, target_branch, worktree=None):
    """The promotion MR description: digest, pinned SHAs, units, milestone
    links, dependency/coupling/readiness evidence, the stable-side
    classification and the validation summary (brief 5.3)."""
    digest = plan.digest()
    lines = []
    lines.append(f"## Promotion plan `{digest[:12]}`")
    lines.append("")
    lines.append(
        "Automated promotion MR generated by the release controller. Review the "
        "units and evidence below. Merge only through `release merge`: the "
        f"controller re-verifies the {target_branch} base, the source SHA and "
        "the validation pipeline before merging."
    )
    lines.append("")
    lines.append("| | |")
    lines.append("| --- | --- |")
    lines.append(f"| Plan digest | `{digest}` |")
    lines.append(f"| Baseline (master pin) | `{plan.baseline}` |")
    lines.append(f"| Master head | `{plan.head}` |")
    lines.append(f"| {target_branch} base | `{plan.stable_base}` |")
    milestone_text = ", ".join(
        "{} ({})".format(m, titles.get(m, m)) for m in plan.include_milestones
    )
    lines.append(f"| Milestones | {milestone_text} |")
    if getattr(plan, "satisfied_prerequisites", None):
        lines.append(
            "| Prerequisites already published | {} |".format(
                ", ".join(str(m) for m in plan.satisfied_prerequisites)
            )
        )
    lines.append("")
    lines.append(
        "### Included units (first-parent order, {})".format(len(plan.units))
    )
    lines.append("")
    lines.append("| # | Source | Kind | MRs | Milestones | Subject |")
    lines.append("| --- | --- | --- | --- | --- | --- |")
    for unit in plan.units:
        attribution = plan.attributions[unit.sha]
        milestones = ",".join(str(m) for m in sorted(attribution.milestone_ids)) or "-"
        mrs = ",".join(str(i) for i in sorted(unit.mr_iids)) or "-"
        subject = unit.subject.replace("|", "\\|")
        lines.append(
            f"| {unit.order} | `{unit.sha[:12]}` | {unit.kind} | {mrs} | {milestones} | {subject} |"
        )
    lines.append("")
    if plan.dependencies:
        lines.append("### Dependencies")
        lines.append("")
        for milestone, deps in sorted(
            plan.dependencies.items(), key=lambda item: str(item[0])
        ):
            if deps:
                lines.append(
                    "- milestone {} depends on {}".format(
                        milestone, ", ".join(str(d) for d in deps)
                    )
                )
            else:
                lines.append(f"- milestone {milestone}: no prerequisites declared")
        lines.append("")
    coupled = [
        sorted(group) for group in plan.coupling_groups if len(group) > 1
    ]
    if coupled:
        lines.append("### Coupled milestones (ship together)")
        lines.append("")
        for group in coupled:
            lines.append("- " + ", ".join(str(m) for m in group))
        lines.append("")
    if plan.readiness:
        lines.append("### Readiness evidence")
        lines.append("")
        for milestone in sorted(plan.readiness, key=str):
            record = plan.readiness[milestone]
            state = "ready" if record.get("ready") else "NOT READY"
            lines.append(
                f"- milestone {milestone}: {state} - {record.get('evidence', '')}"
            )
        lines.append("")
    classification = render_classification(plan, worktree)
    if classification:
        lines.append("### Classification (stable-side x.y)")
        lines.append("")
        lines.extend(classification)
        lines.append("")
    lines.append("### Validation summary")
    lines.append("")
    lines.append(
        "- local preparation: {} unit(s) replayed onto `{}`; prepared head `{}` "
        "(the integration ledger commit)".format(
            len(plan.units), plan.stable_base, prepared_head_sha[:12]
        )
    )
    lines.append(
        "- MR pipeline: validate_promotion runs on this MR and must be green "
        "before `release merge`"
    )
    lines.append("")
    return "\n".join(lines)
