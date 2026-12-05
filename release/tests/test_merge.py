"""Tests for the controlled merge (Phase 6 task 6.2, brief 6.2).

The controller serializes stable merge/publication operations and
rechecks every precondition immediately before the merge: the MR is open
and targets stable with the prepared source branch, the MR's head
pipeline is green on the exact source SHA and ran validate_promotion,
stable still sits at the pinned base, master's x.y is not below stable's,
no earlier stable publication is unfinished, and the source branch on
the remote still carries the validated tree. The merge pins the source
SHA and refuses squash; afterwards the actual merge commit, its first
parent and its tree are verified against the validated candidate.
"""

import subprocess

import pytest

from release.planfile import load_plan
from release.prepare import prepare
from release.promote import PromotionError, merge_mr
from release.tests.conftest import commit_file, nobump_mr_provider
from release.tests.conftest import run_git
from release.tests.test_promote import RoutingTransport, make_client, make_planner


@pytest.fixture
def staged(repo_factory, tmp_path):
    """A prepared plan whose origin carries a stable branch at the pinned
    base and the pushed promotion branch."""
    repo = repo_factory()
    baseline = commit_file(repo, "base.txt", "base", "baseline")
    head = commit_file(repo, "one.txt", "1", "work\n\nMilestone-ID: 42")
    plan = make_planner(repo).plan([42], baseline, head, stable_base=baseline)
    plan_path = tmp_path / "plan.json"
    plan_path.write_text(plan.to_json())
    origin = tmp_path / "origin.git"
    subprocess.run(["git", "clone", "--bare", "-q", str(repo), str(origin)], check=True)
    subprocess.run(["git", "-C", str(repo), "remote", "add", "origin", str(origin)], check=True)
    subprocess.run(["git", "-C", str(repo), "fetch", "-q", "origin"], check=True)
    # stable starts exactly at the pinned base
    run_git(origin, "branch", "stable", baseline)
    worktree = tmp_path / "worktree"
    result = prepare(plan, repo, worktree)
    branch = f"promotion/{plan.digest()[:12]}"
    run_git(worktree, "push", "-q", "origin", f"HEAD:refs/heads/{branch}")
    return {
        "repo": repo,
        "origin": origin,
        "baseline": baseline,
        "head": head,
        "plan": plan,
        "plan_path": plan_path,
        "worktree": worktree,
        "prepare_result": result,
        "branch": branch,
    }


def mr_payload(staged, state="opened", head_sha=None, pipeline=None):
    head_sha = head_sha or staged["prepare_result"].ledger_commit_sha
    return {
        "iid": 77,
        "state": state,
        "target_branch": "stable",
        "source_branch": staged["branch"],
        "diff_refs": {"head_sha": head_sha, "base_sha": staged["baseline"]},
        "head_pipeline": pipeline or green_pipeline(head_sha),
        "merge_commit_sha": None,
    }


def green_pipeline(head_sha):
    return {"id": 9, "sha": head_sha, "status": "success"}


def merge_routes(staged, mr, pipeline=None, jobs=None, packages=None, on_merge=None):
    """Routes simulating GitLab for one open promotion MR."""
    head_sha = staged["prepare_result"].ledger_commit_sha
    pipeline = pipeline or green_pipeline(head_sha)
    jobs = jobs if jobs is not None else [
        {"name": "validate_promotion", "status": "success"},
        {"name": "mr_gate", "status": "success"},
    ]
    return [
        ("GET", "merge_requests/77", 200, mr),
        # the jobs route must be listed first: routes match by substring and
        # "pipelines/9" is a prefix of "pipelines/9/jobs"
        ("GET", "pipelines/9/jobs", 200, jobs),
        ("GET", "pipelines/9", 200, pipeline),
        ("GET", "packages", 200, packages or []),
        ("PUT", "merge_requests/77/merge", 200, {"state": "merged"}, on_merge),
    ]


def simulate_gitlab_merge(staged):
    """What GitLab does on the merge endpoint: merge the source branch into
    stable (merge commit, unchanged base) and move the branch."""

    def action(call):
        clone = staged["origin"].with_name("gitlab-sim")
        if not clone.exists():
            subprocess.run(
                ["git", "clone", "-q", str(staged["origin"]), str(clone)], check=True
            )
        run_git(clone, "switch", "stable")
        run_git(
            clone,
            "merge",
            "--no-ff",
            "-q",
            "-m",
            "Merge promotion",
            f"origin/{staged['branch']}",
        )
        run_git(clone, "push", "-q", "origin", "stable")

    return action


def test_merge_mr_performs_the_controlled_merge(staged):
    mr = mr_payload(staged)

    def action(call):
        simulate_gitlab_merge(staged)(call)
        mr["state"] = "merged"
        mr["merge_commit_sha"] = run_git(staged["origin"], "rev-parse", "stable")

    routes = merge_routes(staged, mr, on_merge=action)
    client = make_client(RoutingTransport(routes))
    receipt = merge_mr(staged["plan"], staged["repo"], staged["worktree"], client, mr_iid=77)
    # post-merge: stable's tip is a merge commit whose first parent is the
    # pinned base and whose tree equals the validated candidate tree
    stable_now = run_git(staged["origin"], "rev-parse", "stable")
    assert receipt["merge_commit_sha"] == stable_now
    assert receipt["stable_before"] == staged["baseline"]
    assert receipt["source_sha"] == staged["prepare_result"].ledger_commit_sha
    assert receipt["tree_sha"] == run_git(
        staged["worktree"], "rev-parse", "HEAD^{tree}"
    )
    parents = run_git(staged["origin"], "log", "-1", "--format=%P", stable_now).split()
    assert parents[0] == staged["baseline"]
    assert len(parents) == 2
    (put,) = [c for c in client.transport.calls if c["method"] == "PUT"]
    assert put["body"]["sha"] == staged["prepare_result"].ledger_commit_sha
    assert put["body"]["squash"] is False
    assert put["body"]["should_remove_source_branch"] is True


def test_merge_mr_refuses_stale_stable_base(staged):
    """Stable moved since the plan was pinned: regenerate, never merge."""
    # advance stable on the remote
    clone = staged["origin"].with_name("mover")
    subprocess.run(["git", "clone", "-q", str(staged["origin"]), str(clone)], check=True)
    run_git(clone, "switch", "stable")
    commit_file(clone, "other.txt", "x", "unrelated stable work")
    run_git(clone, "push", "-q", "origin", "stable")
    stable_tip = run_git(staged["origin"], "rev-parse", "stable")
    client = make_client(RoutingTransport(merge_routes(staged, mr_payload(staged))))
    with pytest.raises(PromotionError, match="stable moved"):
        merge_mr(staged["plan"], staged["repo"], staged["worktree"], client, mr_iid=77)
    # stable was not merged into: its tip is still the mover's commit
    assert run_git(staged["origin"], "rev-parse", "stable") == stable_tip


def test_merge_mr_refuses_pipeline_not_green(staged):
    pipeline = green_pipeline(staged["prepare_result"].ledger_commit_sha)
    pipeline["status"] = "failed"
    client = make_client(RoutingTransport(merge_routes(staged, mr_payload(staged), pipeline=pipeline)))
    with pytest.raises(PromotionError, match="pipeline"):
        merge_mr(staged["plan"], staged["repo"], staged["worktree"], client, mr_iid=77)


def test_merge_mr_refuses_stale_pipeline_sha(staged):
    """A successful pipeline for a DIFFERENT source SHA must never
    substitute (brief 6.2)."""
    pipeline = green_pipeline("0" * 40)
    client = make_client(RoutingTransport(merge_routes(staged, mr_payload(staged), pipeline=pipeline)))
    with pytest.raises(PromotionError, match="source SHA"):
        merge_mr(staged["plan"], staged["repo"], staged["worktree"], client, mr_iid=77)


def test_merge_mr_refuses_missing_validate_promotion_job(staged):
    jobs = [{"name": "mr_gate", "status": "success"}]
    client = make_client(RoutingTransport(merge_routes(staged, mr_payload(staged), jobs=jobs)))
    with pytest.raises(PromotionError, match="validate_promotion"):
        merge_mr(staged["plan"], staged["repo"], staged["worktree"], client, mr_iid=77)


def test_merge_mr_refuses_skipped_validate_promotion_job(staged):
    jobs = [{"name": "validate_promotion", "status": "skipped"}]
    client = make_client(RoutingTransport(merge_routes(staged, mr_payload(staged), jobs=jobs)))
    with pytest.raises(PromotionError, match="validate_promotion"):
        merge_mr(staged["plan"], staged["repo"], staged["worktree"], client, mr_iid=77)


def test_merge_mr_refuses_when_source_branch_moved(staged):
    """The remote source branch no longer carries the validated tree."""
    run_git(
        staged["worktree"],
        "push",
        "-q",
        "-f",
        "origin",
        f"HEAD~1:refs/heads/{staged['branch']}",
    )
    client = make_client(RoutingTransport(merge_routes(staged, mr_payload(staged))))
    with pytest.raises(PromotionError, match="source branch"):
        merge_mr(staged["plan"], staged["repo"], staged["worktree"], client, mr_iid=77)


def test_merge_mr_refuses_unfinished_publication(staged):
    """Brief 5.1.1: stable's ledger holds a plan that no publication
    manifest covers - recover that release first."""
    # a ledger file on stable (a previous promotion was merged)
    clone = staged["origin"].with_name("publisher")
    subprocess.run(["git", "clone", "-q", str(staged["origin"]), str(clone)], check=True)
    run_git(clone, "switch", "stable")
    ledger_dir = clone / ".releases" / "promotions"
    ledger_dir.mkdir(parents=True)
    (ledger_dir / "old-plan.json").write_text(
        '{"schema_version": 1, "plan_id": "old-plan", "baseline_sha": "b", '
        '"master_sha": "m", "stable_base_sha": "s", "milestone_ids": [42], '
        '"changes": [{"source_sha": "aaa", "kind": "direct", "mainline": 0, '
        '"mr_iid": null, "milestone_ids": [42], "promotion_commit_sha": "bbb"}]}'
    )
    run_git(clone, "add", "-A")
    run_git(clone, "commit", "-q", "-m", "promotion: previous plan")
    run_git(clone, "push", "-q", "origin", "stable")
    # ... but stable_base in the plan must still match for the check to be
    # reached: rebuild the plan against the moved stable? No - the
    # unfinished-publication check runs on the PINNED ledger only.
    client = make_client(RoutingTransport(merge_routes(staged, mr_payload(staged))))
    with pytest.raises(PromotionError, match="publication"):
        merge_mr(staged["plan"], staged["repo"], staged["worktree"], client, mr_iid=77)


def test_merge_mr_refuses_master_below_stable(repo_factory, tmp_path):
    """Design 3.2.6: master's x.y must be greater than or equal to
    stable's at promotion time."""
    pom_template = (
        '<?xml version="1.0"?>\n<project xmlns="http://maven.apache.org/POM/4.0.0">'
        "<version>{version}</version></project>\n"
    )
    repo = repo_factory()
    commit_file(repo, "pom.xml", pom_template.format(version="6.0.0-SNAPSHOT"), "master pom")
    baseline = commit_file(repo, "base.txt", "base", "baseline")
    # stable carries a 6.1 POM (a promotion already advanced it)
    run_git(repo, "switch", "-q", "-c", "stable", baseline)
    stable_base = commit_file(
        repo, "pom.xml", pom_template.format(version="6.1.0-SNAPSHOT"), "stable pom"
    )
    run_git(repo, "switch", "-q", "master")
    head = commit_file(repo, "one.txt", "1", "work\n\nMilestone-ID: 42")
    plan = make_planner(repo).plan([42], baseline, head, stable_base=stable_base)
    origin = tmp_path / "origin.git"
    subprocess.run(["git", "clone", "--bare", "-q", str(repo), str(origin)], check=True)
    subprocess.run(["git", "-C", str(repo), "remote", "add", "origin", str(origin)], check=True)
    subprocess.run(["git", "-C", str(repo), "push", "-q", "origin", "master", "stable"], check=True)
    subprocess.run(["git", "-C", str(repo), "fetch", "-q", "origin"], check=True)
    worktree = tmp_path / "worktree"
    result = prepare(plan, repo, worktree)
    branch = f"promotion/{plan.digest()[:12]}"
    run_git(worktree, "push", "-q", "origin", f"HEAD:refs/heads/{branch}")
    staged = {
        "repo": repo,
        "origin": origin,
        "baseline": baseline,
        "plan": plan,
        "worktree": worktree,
        "prepare_result": result,
        "branch": branch,
    }
    client = make_client(RoutingTransport(merge_routes(staged, mr_payload(staged))))
    with pytest.raises(PromotionError, match="below stable"):
        merge_mr(plan, repo, worktree, client, mr_iid=77)


def test_merge_mr_reports_post_merge_tree_mismatch(staged):
    """A race or unauthorized merge produced a different tree: refuse
    publication and alert (the merge itself cannot be undone here)."""
    mr = mr_payload(staged)

    def bad_merge(call):
        clone = staged["origin"].with_name("gitlab-sim-bad")
        subprocess.run(["git", "clone", "-q", str(staged["origin"]), str(clone)], check=True)
        run_git(clone, "switch", "stable")
        # the unauthorized change rides INSIDE the merge commit: two parents,
        # correct shape, wrong tree - exactly what the tree check exists for
        run_git(
            clone,
            "merge",
            "--no-ff",
            "--no-commit",
            f"origin/{staged['branch']}",
        )
        (clone / "sneaky.txt").write_text("x")
        run_git(clone, "add", "-A")
        subprocess.run(
            ["git", "-C", str(clone), "commit", "-q", "-m", "Merge promotion (tampered)"],
            check=True,
        )
        run_git(clone, "push", "-q", "origin", "stable")
        mr["state"] = "merged"

    routes = merge_routes(staged, mr, on_merge=bad_merge)
    client = make_client(RoutingTransport(routes))
    with pytest.raises(PromotionError, match="tree"):
        merge_mr(staged["plan"], staged["repo"], staged["worktree"], client, mr_iid=77)
