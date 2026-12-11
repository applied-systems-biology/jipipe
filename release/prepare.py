"""Local preparation of a promotion plan (plan task 3.6, brief 5.2).

Replays the plan's units, in first-parent order, into a disposable
detached worktree rooted at the pinned stable base. This is the dry
run: real `git cherry-pick -x [-m 1]` against one unchanged target, no
Commits API dry run, no remote writes. Conflicts and unexpected empty
picks abort the whole preparation and discard the worktree with
unit-level diagnostics. The integration ledger is generated into a
final promotion commit on the prepared branch.
"""

import json
import subprocess
from dataclasses import dataclass, field
from pathlib import Path

from release.units import ReleaseError


class PrepareError(ReleaseError):
    """Raised when local preparation fails; the worktree is discarded."""


@dataclass
class PickMapping:
    source_sha: str
    promotion_commit_sha: str


@dataclass
class PrepareResult:
    worktree: Path
    branch: str
    stable_base: str
    mappings: list = field(default_factory=list)
    ledger_commit_sha: str = None


def _run(repo, *args):
    return subprocess.run(
        ["git", "-C", str(repo), *args],
        capture_output=True,
        text=True,
    )


def _git(repo, *args, check=True):
    result = _run(repo, *args)
    if check and result.returncode != 0:
        raise PrepareError(
            f"git {' '.join(args)} failed in {repo}:\n{result.stderr.strip()}"
        )
    return result.stdout.strip()


def prepare(plan, repo, worktree_path):
    repo = Path(repo)
    worktree_path = Path(worktree_path)
    # the write path demands a current plan (prepare is the dry run of the
    # promotion; a stale v1 plan must be regenerated, review 2026-12-06)
    from release.promote import require_current_plan

    require_current_plan(plan)
    if not plan.units:
        raise PrepareError(
            "plan has no units; refusing a no-op release (brief 5.2)"
        )
    stable_base = plan.stable_base or plan.baseline
    if plan.blocked:
        raise PrepareError(
            "plan is blocked; refusing to prepare a blocked candidate: "
            + "; ".join(plan.reasons)
        )
    if not plan.units:
        raise PrepareError(
            "plan has no units; refusing a no-op release (brief 5.2)"
        )
    ancestry = _run(repo, "merge-base", "--is-ancestor", plan.baseline, stable_base)
    if ancestry.returncode != 0:
        raise PrepareError(
            f"stable base {stable_base[:12]} does not descend from the pinned "
            f"baseline {plan.baseline[:12]}; refusing to prepare against the "
            "wrong tree"
        )
    if worktree_path.exists():
        raise PrepareError(f"worktree path {worktree_path} already exists")

    _git(repo, "worktree", "add", "--detach", str(worktree_path), stable_base)
    branch = f"promotion/{plan.digest()[:12]}"
    try:
        # the stable base's POM version, BEFORE any pick: the marker replay
        # must start here, because a picked merge unit can itself carry the
        # version reconciler's bot bump inside its diff (the version-only
        # commit exclusion cannot see it there); starting from the post-pick
        # state double-counts that bump (2026-12-11, milestone 32 promotion
        # normalized stable to 9.0 instead of 7.0). Repos without a root
        # POM (fixtures, POM-less promotions) have no base version; the
        # replay then falls back to the post-pick state.
        from release.poms import read_project_version as _rpv

        base_pom = Path(worktree_path) / "pom.xml"
        stable_base_version = _rpv(worktree_path) if base_pom.is_file() else None
        mappings = []
        for unit in plan.units:
            args = ["cherry-pick", "-x", "--empty=stop", "--no-edit"]
            if unit.kind in ("merge-delta", "octopus"):
                args += ["-m", "1"]
            args.append(unit.sha)
            outcome = _run(worktree_path, *args)
            if outcome.returncode != 0:
                detail = outcome.stderr.strip() or outcome.stdout.strip()
                _git(worktree_path, "cherry-pick", "--abort", check=False)
                raise PrepareError(
                    f"cherry-pick of unit {unit.sha[:12]} failed: {detail}\n"
                    f"unit subject: {unit.subject}\n"
                    "worktree discarded; stable unchanged"
                )
            if "The previous cherry-pick is now empty" in outcome.stdout or (
                "nothing to commit" in (outcome.stdout + outcome.stderr)
            ):
                _git(worktree_path, "cherry-pick", "--abort", check=False)
                raise PrepareError(
                    f"unit {unit.sha[:12]} is unexpectedly empty against the "
                    f"stable base: {unit.subject}\n"
                    "worktree discarded; stable unchanged"
                )
            promotion_sha = _git(worktree_path, "rev-parse", "HEAD")
            mappings.append(
                PickMapping(source_sha=unit.sha, promotion_commit_sha=promotion_sha)
            )
        ledger_commit = _commit_promotion_metadata(
            plan, worktree_path, mappings, stable_base, stable_base_version
        )
    except Exception:
        _discard(repo, worktree_path)
        raise
    return PrepareResult(
        worktree=worktree_path,
        branch=branch,
        stable_base=stable_base,
        mappings=mappings,
        ledger_commit_sha=ledger_commit,
    )


def _commit_promotion_metadata(plan, worktree_path, mappings, stable_base, stable_base_version):
    """The final promotion commit: the integration ledger plus the
    stable-side POM base normalization (design 3.2.6)."""
    by_source = {mapping.source_sha: mapping.promotion_commit_sha for mapping in mappings}

    # Replay the plan's bumps in first-parent order onto the stable base's
    # POM version (PRE-pick: see stable_base_version above); a none/no-bump
    # plan leaves every POM untouched.
    changed_poms = []
    bumps = getattr(plan, "bumps", None) or {}
    if any(bump in ("minor", "major") for bump in bumps.values()):
        from release.poms import base_xy, normalize_pom_versions, normalized_version, read_project_version
        from release.semver import advance_xy

        old_version = read_project_version(worktree_path)
        xy = base_xy(stable_base_version or old_version)
        for unit in plan.units:
            bump = bumps.get(unit.sha)
            if bump in ("minor", "major"):
                xy = advance_xy(xy, bump)
        new_version = normalized_version(old_version, xy)
        if new_version != old_version:
            changed_poms = normalize_pom_versions(worktree_path, old_version, new_version)

    changes = []
    for unit in plan.units:
        changes.append(
            {
                "source_sha": unit.sha,
                "kind": unit.kind,
                "mainline": 1 if unit.kind in ("merge-delta", "octopus") else 0,
                "mr_iid": (unit.mr_iids[0] if unit.mr_iids else None),
                "mr_iids": sorted(unit.mr_iids),
                "milestone_ids": sorted(plan.attributions[unit.sha].milestone_ids),
                "promotion_commit_sha": by_source[unit.sha],
            }
        )
    payload = {
        "schema_version": 1,
        "plan_id": plan.digest(),
        "baseline_sha": plan.baseline,
        "master_sha": plan.head,
        "stable_base_sha": stable_base,
        "milestone_ids": sorted(plan.include_milestones),
        "changes": changes,
    }
    ledger_dir = worktree_path / ".releases" / "promotions"
    ledger_dir.mkdir(parents=True, exist_ok=True)
    ledger_file = ledger_dir / f"{plan.digest()}.json"
    ledger_file.write_text(json.dumps(payload, indent=2, sort_keys=True) + "\n")
    # The repo's .gitignore ignores dot-directories ('.*'); the ledger
    # becomes a tracked file, so the add must force past the ignore rule.
    _git(worktree_path, "add", "-f", ".releases/promotions")
    if changed_poms:
        _git(worktree_path, "add", *changed_poms)
    message = f"promotion: record integration ledger for plan {plan.digest()[:12]}"
    if changed_poms:
        from release.poms import base_xy, read_project_version

        new_version = read_project_version(worktree_path)
        message += (
            f" and normalize the POM base version to {base_xy(new_version)}"
        )
    _git(worktree_path, "commit", "--no-edit", "-m", message)
    return _git(worktree_path, "rev-parse", "HEAD")


def _discard(repo, worktree_path):
    _git(repo, "worktree", "remove", "--force", str(worktree_path), check=False)
