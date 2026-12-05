"""Tests for the promotion write path (Phase 6 tasks 6.1: prepare CLI,
open-mr).

`release prepare` loads a plan file and replays it locally (no remote
writes). `release open-mr` pushes the prepared branch and opens the
promotion MR via the API; it is idempotent on an existing open MR for
the same source branch and refuses anything that is not a current
(schema 2), unblocked, prepared plan. Only the GitLab API layer is
faked; git push runs against a real local bare remote.
"""

import json
import subprocess

import pytest

from release.cli import main
from release.planfile import load_plan
from release.planner import ReleasePlanner
from release.prepare import prepare
from release.promote import PromotionError, open_mr
from release.tests.conftest import commit_file, nobump_mr_provider


def make_planner(repo):
    return ReleasePlanner(
        repo,
        mr_provider=nobump_mr_provider(),
        milestone_descriptions={42: "test milestone"},
        readiness=lambda milestone_id: (True, "test: ready"),
    )


@pytest.fixture
def prepared(repo_factory, tmp_path):
    """A repo with a bare 'origin', one milestone-42 unit, a written plan
    and the prepared worktree."""
    repo = repo_factory()
    baseline = commit_file(repo, "base.txt", "base", "baseline")
    head = commit_file(repo, "one.txt", "1", "work\n\nMilestone-ID: 42")
    plan = make_planner(repo).plan([42], baseline, head, stable_base=baseline)
    plan_path = tmp_path / "plan.json"
    plan_path.write_text(plan.to_json())
    # bare remote as origin
    origin = tmp_path / "origin.git"
    subprocess.run(
        ["git", "clone", "--bare", "-q", str(repo), str(origin)], check=True
    )
    subprocess.run(
        ["git", "-C", str(repo), "remote", "add", "origin", str(origin)], check=True
    )
    subprocess.run(["git", "-C", str(repo), "fetch", "-q", "origin"], check=True)
    worktree = tmp_path / "worktree"
    result = prepare(plan, repo, worktree)
    return {
        "repo": repo,
        "origin": origin,
        "baseline": baseline,
        "head": head,
        "plan": plan,
        "plan_path": plan_path,
        "worktree": worktree,
        "prepare_result": result,
    }


class RoutingTransport:
    """Route-based fake for the GitLab API layer.

    routes: list of (method, path-substring, status, payload) or
    (method, path-substring, status, payload, action). The first matching
    route wins; calls are recorded with method, url and body; an action
    runs (side effects, e.g. simulating the server-side merge) before the
    payload returns.
    """

    def __init__(self, routes):
        self.routes = routes
        self.calls = []

    def __call__(self, method, url, headers, params, timeout, json_body=None):
        self.calls.append(
            {"method": method, "url": url, "params": dict(params or {}), "body": json_body}
        )
        for route in self.routes:
            route_method, path, status, payload = route[:4]
            action = route[4] if len(route) > 4 else None
            if route_method == method and path in url:
                if action is not None:
                    action(self.calls[-1])
                return status, {}, payload
        raise AssertionError(f"no route for {method} {url}")

    def calls_to(self, method, path):
        return [c for c in self.calls if c["method"] == method and path in c["url"]]


def make_client(transport):
    from release.gitlab import GitLabClient

    return GitLabClient(
        base_url="https://gitlab.example", project_id="131", token="t", transport=transport
    )


def test_prepare_cli_loads_plan_and_replays(prepared, capsys):
    argv = [
        "prepare",
        "--repo",
        str(prepared["repo"]),
        "--plan",
        str(prepared["plan_path"]),
        "--worktree",
        str(prepared["worktree"].with_name("worktree-cli")),
    ]
    exit_code = main(argv)
    assert exit_code == 0
    out = capsys.readouterr().out
    assert "promotion/" in out
    assert prepared["head"][:12] in out


def test_open_mr_pushes_branch_and_creates_mr(prepared):
    transport = RoutingTransport(
        [
            ("GET", "merge_requests", 200, []),  # idempotency probe: none open
            ("GET", "milestones/42", 200, {"id": 42, "title": "Wave A"}),
            ("POST", "merge_requests", 201, {"iid": 77, "web_url": "https://gitlab.example/mr/77"}),
        ]
    )
    client = make_client(transport)
    mr, created = open_mr(
        prepared["plan"], prepared["repo"], prepared["worktree"], client
    )
    assert created is True
    assert mr["iid"] == 77
    branch = f"promotion/{prepared['plan'].digest()[:12]}"
    # the branch was pushed to origin
    pushed = subprocess.run(
        ["git", "-C", str(prepared["origin"]), "rev-parse", branch],
        capture_output=True,
        text=True,
    )
    assert pushed.returncode == 0
    assert pushed.stdout.strip() == prepared["prepare_result"].ledger_commit_sha
    # the MR targets stable with the right source branch and merge settings
    (post,) = transport.calls_to("POST", "merge_requests")
    body = post["body"]
    assert body["source_branch"] == branch
    assert body["target_branch"] == "stable"
    assert body["remove_source_branch"] is True
    assert body["squash"] is False
    # the description carries the evidence the brief demands (5.3)
    description = body["description"]
    assert prepared["plan"].digest() in description
    assert prepared["baseline"] in description
    assert prepared["head"] in description
    assert "validate_promotion" in description
    assert "Wave A" in body["title"]


def test_open_mr_is_idempotent_on_existing_open_mr(prepared):
    branch = f"promotion/{prepared['plan'].digest()[:12]}"
    transport = RoutingTransport(
        [
            (
                "GET",
                "merge_requests",
                200,
                [{"iid": 77, "web_url": "https://gitlab.example/mr/77", "source_branch": branch}],
            ),
        ]
    )
    client = make_client(transport)
    mr, created = open_mr(
        prepared["plan"], prepared["repo"], prepared["worktree"], client
    )
    assert created is False
    assert mr["iid"] == 77
    assert transport.calls_to("POST", "merge_requests") == []
    assert transport.calls_to("GET", "milestones") == []


def test_open_mr_refuses_v1_plans(prepared, tmp_path):
    payload = prepared["plan"].canonical()
    payload["schema_version"] = 1
    for key in ("dependencies", "coupling_groups", "readiness", "satisfied_prerequisites"):
        payload.pop(key)
    for unit in payload["units"]:
        for key in ("flags", "attribution_reason", "attribution_flags"):
            unit.pop(key)
    import hashlib

    payload["digest"] = hashlib.sha256(
        json.dumps(payload, sort_keys=True, separators=(",", ":"), ensure_ascii=False).encode()
    ).hexdigest()
    path = tmp_path / "plan-v1.json"
    path.write_text(json.dumps(payload, indent=2, sort_keys=True) + "\n")
    plan = load_plan(path)
    with pytest.raises(PromotionError, match="regenerate"):
        open_mr(plan, prepared["repo"], prepared["worktree"], make_client(RoutingTransport([])))


def test_open_mr_refuses_blocked_plans(repo_factory, tmp_path):
    repo = repo_factory()
    baseline = commit_file(repo, "base.txt", "base", "baseline")
    head = commit_file(repo, "one.txt", "1", "work\n\nMilestone-ID: 42")
    planner = ReleasePlanner(
        repo,
        mr_provider=lambda sha: [],
        milestone_descriptions={42: "test milestone"},
        readiness=lambda milestone_id: (False, "acceptance not given"),
    )
    plan = planner.plan([42], baseline, head, stable_base=baseline)
    assert plan.blocked
    with pytest.raises(PromotionError, match="blocked"):
        open_mr(plan, repo, tmp_path / "noworktree", make_client(RoutingTransport([])))


def test_open_mr_refuses_unprepared_worktree(prepared):
    transport = RoutingTransport([("GET", "merge_requests", 200, [])])
    client = make_client(transport)
    with pytest.raises(PromotionError, match="prepare"):
        open_mr(
            prepared["plan"], prepared["repo"], prepared["worktree"].with_name("missing"), client
        )
    assert transport.calls_to("POST", "merge_requests") == []


POM_TEMPLATE = """<?xml version="1.0" encoding="UTF-8"?>
<project xmlns="http://maven.apache.org/POM/4.0.0">
    <modelVersion>4.0.0</modelVersion>
    <groupId>org.hkijena</groupId>
    <artifactId>pom-jipipe</artifactId>
    <version>6.0.0-SNAPSHOT</version>
</project>
"""


def test_description_carries_the_classification_section(repo_factory):
    """Design 3.2.6: the promotion MR states the stable-side classification
    (old base -> new base, replayed in first-parent order) with evidence."""
    from release.promote import render_description

    repo = repo_factory()
    baseline = commit_file(repo, "pom.xml", POM_TEMPLATE, "baseline")
    head = commit_file(repo, "one.txt", "1", "work\n\nMilestone-ID: 42")
    plan = make_planner(repo).plan([42], baseline, head, stable_base=baseline)
    plan.bumps = {head: "minor"}
    plan.bump_evidence = {head: "marker semver::minor"}
    description = render_description(plan, {42: "Wave A"}, "head123", "stable", worktree=repo)
    assert "Classification (stable-side x.y)" in description
    assert "stable POM base: 6.0 -> 6.1" in description
    assert f"unit `{head[:12]}`: minor (marker semver::minor)" in description


def test_description_without_bumps_has_no_classification_section(prepared):
    from release.promote import render_description

    plan = prepared["plan"]
    description = render_description(plan, {42: "Wave A"}, "head123", "stable", worktree=prepared["repo"])
    assert "Classification" not in description


def test_open_mr_retries_when_gitlab_has_not_indexed_the_branch(prepared):
    """Rehearsal finding 2026-12-06: the push returns before GitLab has
    indexed the new branch; the immediate POST fails 400 with
    'source_branch does not exist'. open-mr retries briefly instead of
    failing the promotion."""
    calls = {"n": 0}

    class FlakyTransport:
        def __init__(self):
            self.posts = []

        def __call__(self, method, url, headers, params, timeout, json_body=None):
            if method == "GET" and "merge_requests" in url:
                return 200, {}, []
            if method == "GET" and "milestones" in url:
                return 200, {}, {"id": 42, "title": "Wave A"}
            if method == "POST":
                calls["n"] += 1
                self.posts.append(json_body)
                if calls["n"] == 1:
                    return 400, {}, {"source_branch": ["does not exist"]}
                return 201, {}, {"iid": 78, "web_url": "https://gitlab.example/mr/78"}
            raise AssertionError(f"unexpected {method} {url}")

    from release.gitlab import GitLabClient

    client = GitLabClient(
        base_url="https://gitlab.example", project_id="131", token="t",
        transport=FlakyTransport(), backoff_seconds=0.01,
    )
    mr, created = open_mr(
        prepared["plan"], prepared["repo"], prepared["worktree"], client
    )
    assert created is True
    assert mr["iid"] == 78
    assert len(client.transport.posts) == 2
