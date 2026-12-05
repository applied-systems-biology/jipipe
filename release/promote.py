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
        mr = existing[0]
        remote_head = (mr.get("diff_refs") or {}).get("head_sha")
        if remote_head and remote_head != head:
            raise PromotionError(
                f"an open promotion MR !{mr.get('iid')} already exists but its "
                f"source ({str(remote_head)[:12]}) is not the freshly prepared "
                f"head {head[:12]}; close it and re-run open-mr (a re-prepared "
                "plan gets a new ledger commit)"
            )
        return mr, False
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
    body = {
        "source_branch": branch,
        "target_branch": target_branch,
        "title": title,
        "description": description,
        "remove_source_branch": True,
        "squash": False,
    }
    # GitLab indexes a just-pushed branch asynchronously: the immediate
    # POST can 400 with 'source_branch does not exist' (rehearsal finding
    # 2026-12-06). Retry briefly, then fail with the API's error.
    import time

    from release.gitlab import GitLabError

    mr = None
    for attempt in range(5):
        try:
            mr = client.post("merge_requests", json_body=body)
            break
        except GitLabError as error:
            if "source_branch" not in str(error) or attempt == 4:
                raise
            time.sleep(0.5 * (attempt + 1))
    return mr, True


def _ls_remote_tip(repo, remote, ref):
    output = _git(repo, "ls-remote", remote, ref)
    for line in output.splitlines():
        sha, _, name = line.partition("\t")
        if name.strip() == ref:
            return sha.strip()
    return None


def merge_mr(plan, repo, worktree, client, mr_iid, remote="origin", target_branch="stable"):
    """The controlled merge (brief 6.2): recheck every precondition, merge
    with the source SHA pinned, then verify the resulting merge commit and
    tree. Returns the merge receipt (the publication gate's evidence)."""
    require_current_plan(plan)
    branch = promotion_branch(plan)
    head = prepared_head(plan, worktree)

    # 1. the MR: open, correct target and source branch
    mr = client.get(f"merge_requests/{mr_iid}")
    if mr.get("state") != "opened":
        raise PromotionError(
            f"MR !{mr_iid} is {mr.get('state')!r}, not opened; refusing to merge"
        )
    if mr.get("target_branch") != target_branch:
        raise PromotionError(
            f"MR !{mr_iid} targets {mr.get('target_branch')!r}, not {target_branch!r}"
        )
    if mr.get("source_branch") != branch:
        raise PromotionError(
            f"MR !{mr_iid}'s source branch is {mr.get('source_branch')!r}, not "
            f"{branch!r} (the plan's promotion branch)"
        )

    # 2. the validation pipeline: green, on the exact source SHA, and it ran
    # validate_promotion (a branch pipeline, stale pipeline or skipped
    # validation must never substitute)
    pipeline_ref = mr.get("head_pipeline") or {}
    pipeline_id = pipeline_ref.get("id")
    if not pipeline_id:
        raise PromotionError(
            f"MR !{mr_iid} has no head pipeline; the promotion must be validated"
        )
    pipeline = client.get(f"pipelines/{pipeline_id}")
    if pipeline.get("status") != "success":
        raise PromotionError(
            f"MR !{mr_iid}'s head pipeline {pipeline_id} is "
            f"{pipeline.get('status')!r}, not success; refusing to merge"
        )
    if pipeline.get("sha") != head:
        raise PromotionError(
            f"pipeline {pipeline_id} was for source SHA {str(pipeline.get('sha'))[:12]}, "
            f"not the validated source {head[:12]}; a stale pipeline must never "
            "substitute - regenerate the MR"
        )
    jobs = client.paged(f"pipelines/{pipeline_id}/jobs") or []
    validation_jobs = [job for job in jobs if job.get("name") == "validate_promotion"]
    if not validation_jobs or validation_jobs[0].get("status") != "success":
        state = validation_jobs[0].get("status") if validation_jobs else "absent"
        raise PromotionError(
            f"pipeline {pipeline_id} has no successful validate_promotion job "
            f"(found: {state}); refusing to merge an unvalidated promotion"
        )

    # 3. serialization: fetch the remote refs and refuse an unfinished
    # earlier publication (brief 5.1.1: recover that release first). Master
    # is fetched alongside stable so the ordering invariant reads current
    # refs (review 2026-12-06, Minor 7).
    from release.publishing import unfinished_publications

    _git(repo, "fetch", "-q", remote, target_branch, "master")
    stable_before = _git(repo, "rev-parse", f"{remote}/{target_branch}")
    pending = unfinished_publications(client, repo, f"{remote}/{target_branch}")
    if pending:
        raise PromotionError(
            f"stable carries unfinished publication(s) {', '.join(pending)}; "
            "recover that release first (release resume), then merge"
        )

    # 4. the pinned base: stable must still sit exactly where the plan
    # pinned it; if it moved, regenerate from the new base (brief 6.2)
    if stable_before != plan.stable_base:
        raise PromotionError(
            f"stable moved: {stable_before[:12]} is not the pinned base "
            f"{plan.stable_base[:12]}; regenerate the promotion from the new base"
        )

    # 5. ordering invariant (design 3.2.6): master's x.y >= stable's x.y;
    # compared only when both sides carry a root POM
    _require_master_not_below_stable(repo, remote, worktree)

    # 6. the remote source branch still carries the validated tree
    remote_tip = _ls_remote_tip(repo, remote, f"refs/heads/{branch}")
    if remote_tip != head:
        raise PromotionError(
            f"source branch {branch} on {remote} is {str(remote_tip)[:12]}, not the "
            f"validated source {head[:12]}; the branch moved - regenerate"
        )

    # 7. the merge itself: source SHA pinned, no squash, source removal
    client.put(
        f"merge_requests/{mr_iid}/merge",
        json_body={
            "sha": head,
            "squash": False,
            "should_remove_source_branch": True,
        },
    )

    # 8. post-merge verification: the actual stable commit, its first
    # parent and its tree against the validated candidate
    _git(repo, "fetch", "-q", remote, target_branch)
    merged = _git(repo, "rev-parse", f"{remote}/{target_branch}")
    updated_mr = client.get(f"merge_requests/{mr_iid}")
    if updated_mr.get("state") != "merged":
        raise PromotionError(
            f"MR !{mr_iid} reports state {updated_mr.get('state')!r} after the "
            "merge; refusing to trust this publication path"
        )
    parents = _git(repo, "log", "-1", "--format=%P", merged).split()
    if len(parents) != 2 or parents[0] != stable_before:
        raise PromotionError(
            f"stable's new commit {merged[:12]} is not the expected merge of "
            f"{branch} into {stable_before[:12]} (parents: {parents}); a race or "
            "unauthorized merge occurred - do not publish, alert the maintainer"
        )
    merged_tree = _git(repo, "rev-parse", f"{merged}^{{tree}}")
    candidate_tree = _git(worktree, "rev-parse", "HEAD^{tree}")
    if merged_tree != candidate_tree:
        raise PromotionError(
            f"the merged tree {merged_tree[:12]} differs from the validated "
            f"candidate tree {candidate_tree[:12]}; refuse publication, alert "
            "the maintainer, recover through a reviewed corrective MR"
        )
    return {
        "plan_id": plan.digest(),
        "mr_iid": mr_iid,
        "source_sha": head,
        "stable_before": stable_before,
        "merge_commit_sha": merged,
        "tree_sha": merged_tree,
        "pipeline_id": pipeline_id,
        "milestone_ids": sorted(plan.include_milestones),
    }


def _require_master_not_below_stable(repo, remote, worktree):
    """Design 3.2.6's ordering invariant, checked when both sides carry a
    root POM (before bootstrap, refs without POMs skip the check)."""
    from pathlib import Path

    from release.poms import base_xy, project_version_from_pom_text
    from release.units import ReleaseError

    def pom_text(ref):
        result = subprocess.run(
            ["git", "-C", str(repo), "show", f"{ref}:pom.xml"],
            capture_output=True,
            text=True,
        )
        return result.stdout if result.returncode == 0 else None

    master_text = pom_text(f"{remote}/master")
    stable_text = pom_text(f"{remote}/stable")
    if not master_text or not stable_text:
        return
    try:
        master_xy = base_xy(project_version_from_pom_text(master_text))
        stable_xy = base_xy(project_version_from_pom_text(stable_text))
    except ReleaseError:
        return
    master_tuple = tuple(int(part) for part in master_xy.split("."))
    stable_tuple = tuple(int(part) for part in stable_xy.split("."))
    if master_tuple < stable_tuple:
        raise PromotionError(
            f"master's x.y ({master_xy}) is below stable's ({stable_xy}); the "
            "ordering invariant is violated - refusing the promotion"
        )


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
