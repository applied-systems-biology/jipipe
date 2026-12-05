"""Tests for the stable publication state and CI gate (Phase 6 task 6.3,
brief 5.4/8).

Publication manifests are durable records in the generic package
registry; the controller reconciles them against stable's ledger. The
stable publication pipeline re-verifies the authorized integration on
its own checkout (stdlib-only cipublish module: the CI image has python3
but not PyYAML) before assigning the version and publishing. The
controller's publish/resume commands verify the completed publication
and close the milestones idempotently.
"""

import hashlib
import json
import subprocess

import pytest

from release.cipublish import build_manifest, verify
from release.publishing import (
    PublicationError,
    publication_manifests,
    published_stable_versions,
    unfinished_publications,
    validate_manifest,
)
from release.tests.conftest import commit_file, run_git


def manifest_payload(**overrides):
    payload = {
        "schema_version": 1,
        "track": "stable",
        "version": "6.1.2404",
        "pipeline_iid": 2404,
        "pipeline_id": 900,
        "source_sha": "a" * 40,
        "tree_sha": "b" * 40,
        "plan_ids": ["plan-1"],
        "mr_iid": 77,
        "milestone_ids": [42],
        "previous_published_version": None,
        "previous_published_source": None,
        "artifacts": [],
        "published_at": "2026-12-05T12:00:00Z",
    }
    payload.update(overrides)
    return payload


def registry_routes(manifests):
    """Fake client routes exposing the manifest registry. The generic-file
    routes come first: routes match by substring and 'packages' is a
    prefix of 'packages/generic/...'."""
    routes = []
    for version, payload in manifests.items():
        routes.append(
            (
                "GET",
                f"packages/generic/jipipe-stable-publications/{version}/manifest.json",
                200,
                payload,
            )
        )
    versions = list(manifests)
    routes.append(("GET", "packages", 200, [
        {"id": i + 1, "version": version} for i, version in enumerate(versions)
    ]))
    return routes


class TestManifestValidation:
    def test_valid_manifest_passes(self):
        assert validate_manifest(manifest_payload())["version"] == "6.1.2404"

    def test_missing_field_fails_closed(self):
        payload = manifest_payload()
        del payload["tree_sha"]
        with pytest.raises(PublicationError, match="tree_sha"):
            validate_manifest(payload)

    def test_wrong_track_fails_closed(self):
        with pytest.raises(PublicationError, match="track"):
            validate_manifest(manifest_payload(track="rolling"))

    def test_wrong_schema_fails_closed(self):
        with pytest.raises(PublicationError, match="schema_version"):
            validate_manifest(manifest_payload(schema_version=2))


class TestManifestRegistry:
    def test_lists_manifests_from_the_registry(self):
        from release.tests.test_promote import RoutingTransport, make_client

        client = make_client(RoutingTransport(registry_routes({"6.1.2404": manifest_payload()})))
        manifests = publication_manifests(client)
        assert manifests["6.1.2404"]["plan_ids"] == ["plan-1"]

    def test_missing_manifest_file_fails_closed(self):
        from release.tests.test_promote import RoutingTransport, make_client

        routes = [
            (
                "GET",
                "packages/generic/jipipe-stable-publications/6.1.2404/manifest.json",
                404,
                {"message": "not found"},
            ),
            ("GET", "packages", 200, [{"id": 1, "version": "6.1.2404"}]),
        ]
        client = make_client(RoutingTransport(routes))
        with pytest.raises(PublicationError, match="missing its manifest"):
            publication_manifests(client)

    def test_published_stable_versions_are_ordered_numerically(self):
        from release.tests.test_promote import RoutingTransport, make_client

        manifests = {
            "6.1.2404": manifest_payload(version="6.1.2404"),
            "6.0.2900": manifest_payload(version="6.0.2900"),
        }
        client = make_client(RoutingTransport(registry_routes(manifests)))
        versions = [m["version"] for m in published_stable_versions(client)]
        assert versions == ["6.0.2900", "6.1.2404"]


class TestUnfinishedPublications:
    def test_ledger_plan_without_manifest_is_unfinished(self, repo_factory):
        repo = repo_factory()
        baseline = commit_file(repo, "base.txt", "base", "baseline")
        ledger_dir = repo / ".releases" / "promotions"
        ledger_dir.mkdir(parents=True)
        (ledger_dir / "plan-1.json").write_text(
            json.dumps(
                {
                    "schema_version": 1,
                    "plan_id": "plan-1",
                    "baseline_sha": "b",
                    "master_sha": "m",
                    "stable_base_sha": "s",
                    "milestone_ids": [42],
                    "changes": [
                        {
                            "source_sha": "aaa",
                            "kind": "direct",
                            "mainline": 0,
                            "mr_iid": None,
                            "milestone_ids": [42],
                            "promotion_commit_sha": "bbb",
                        }
                    ],
                }
            )
        )
        run_git(repo, "add", "-A")
        run_git(repo, "commit", "-q", "-m", "promotion: plan-1")
        from release.tests.test_promote import RoutingTransport, make_client

        client = make_client(RoutingTransport(registry_routes({})))
        assert unfinished_publications(client, repo, "master") == ["plan-1"]

    def test_covered_ledger_plan_is_finished(self, repo_factory):
        repo = repo_factory()
        commit_file(repo, "base.txt", "base", "baseline")
        ledger_dir = repo / ".releases" / "promotions"
        ledger_dir.mkdir(parents=True)
        (ledger_dir / "plan-1.json").write_text(
            json.dumps(
                {
                    "schema_version": 1,
                    "plan_id": "plan-1",
                    "baseline_sha": "b",
                    "master_sha": "m",
                    "stable_base_sha": "s",
                    "milestone_ids": [42],
                    "changes": [
                        {
                            "source_sha": "aaa",
                            "kind": "direct",
                            "mainline": 0,
                            "mr_iid": None,
                            "milestone_ids": [42],
                            "promotion_commit_sha": "bbb",
                        }
                    ],
                }
            )
        )
        run_git(repo, "add", "-A")
        run_git(repo, "commit", "-q", "-m", "promotion: plan-1")
        from release.tests.test_promote import RoutingTransport, make_client

        client = make_client(
            RoutingTransport(registry_routes({"6.1.2404": manifest_payload()}))
        )
        assert unfinished_publications(client, repo, "master") == []


@pytest.fixture
def merged_stable(repo_factory, tmp_path):
    """A stable checkout whose tip is the authorized integration result.

    Topology mirrors a real promotion: the candidate branch (based on the
    pinned stable base) carries the work commit and the final promotion
    commit with the integration ledger; stable is exactly the pinned base
    and the tip is the merge of the candidate into it (unchanged base, so
    the merged tree equals the candidate tree).
    """
    repo = repo_factory()
    commit_file(repo, "pom.xml", POM_STUB, "baseline")
    baseline = run_git(repo, "rev-parse", "HEAD")
    run_git(repo, "switch", "-q", "-c", "candidate", baseline)
    candidate_work = commit_file(repo, "one.txt", "1", "candidate work")
    ledger_dir = repo / ".releases" / "promotions"
    ledger_dir.mkdir(parents=True)
    (ledger_dir / "plan-1.json").write_text(
        json.dumps(
            {
                "schema_version": 1,
                "plan_id": "plan-1",
                "baseline_sha": baseline,
                "master_sha": "m" * 40,
                "stable_base_sha": baseline,
                "milestone_ids": [42],
                "changes": [
                    {
                        "source_sha": "c" * 40,
                        "kind": "direct",
                        "mainline": 0,
                        "mr_iid": 77,
                        "milestone_ids": [42],
                        "promotion_commit_sha": candidate_work,
                    }
                ],
            }
        )
    )
    run_git(repo, "add", "-A")
    run_git(repo, "commit", "-q", "-m", "promotion: record integration ledger")
    candidate_tip = run_git(repo, "rev-parse", "HEAD")
    candidate_tree = run_git(repo, "rev-parse", f"{candidate_tip}^{{tree}}")
    run_git(repo, "switch", "-q", "master")
    run_git(repo, "switch", "-q", "-c", "stable", baseline)
    run_git(repo, "merge", "--no-ff", "-q", "-m", "Merge promotion", "candidate")
    merge_commit = run_git(repo, "rev-parse", "HEAD")
    return {
        "repo": repo,
        "baseline": baseline,
        "candidate_tip": candidate_tip,
        "candidate_tree": candidate_tree,
        "merge_commit": merge_commit,
        "source_sha": candidate_tip,
    }


POM_STUB = (
    '<?xml version="1.0"?>\n<project xmlns="http://maven.apache.org/POM/4.0.0">'
    "<version>6.0.0-SNAPSHOT</version></project>\n"
)


class TestCIPublishVerify:

    def client_for(self, staged, head_sha, extra_routes=()):
        from release.tests.test_promote import RoutingTransport, make_client

        # extra routes come before the catch-all "packages" route: routes
        # match by substring and "packages" is a prefix of the generic URLs
        routes = [
            ("GET", "repository/commits", 200, [{"iid": 77, "target_branch": "stable", "state": "merged"}]),
            (
                "GET",
                "merge_requests/77",
                200,
                {
                    "iid": 77,
                    "state": "merged",
                    "target_branch": "stable",
                    "head_pipeline": {"id": 9, "sha": head_sha, "status": "success"},
                },
            ),
            ("GET", "pipelines/9/jobs", 200, [{"name": "validate_promotion", "status": "success"}]),
            ("GET", "pipelines/9", 200, {"id": 9, "sha": head_sha, "status": "success"}),
            *extra_routes,
            ("GET", "packages", 200, []),
        ]
        return make_client(RoutingTransport(routes))

    def test_verify_accepts_an_authorized_merge(self, merged_stable, monkeypatch):
        staged = merged_stable
        monkeypatch.setenv("CI_PIPELINE_IID", "2404")
        client = self.client_for(staged, staged["source_sha"])
        evidence = verify(staged["repo"], client)
        assert evidence["bootstrap"] is False
        assert evidence["source_sha"] == staged["source_sha"]
        assert evidence["tree_sha"] == staged["candidate_tree"]
        assert evidence["version"] == "6.0.2404"  # POM base 6.0.0-SNAPSHOT
        assert evidence["plan_ids"] == ["plan-1"]
        assert evidence["mr_iid"] == 77
        assert evidence["newest_published_stable_iid"] is None  # no manifests yet

    def test_verify_refuses_non_merge_head(self, merged_stable, monkeypatch):
        staged = merged_stable
        monkeypatch.setenv("CI_PIPELINE_IID", "2404")
        run_git(staged["repo"], "commit", "-q", "--allow-empty", "-m", "direct push")
        client = self.client_for(staged, staged["source_sha"])
        with pytest.raises(PublicationError, match="not a merge commit"):
            verify(staged["repo"], client)

    def test_verify_refuses_tampered_merge_tree(self, merged_stable, monkeypatch):
        staged = merged_stable
        monkeypatch.setenv("CI_PIPELINE_IID", "2404")
        # rebuild the tip as a merge that smuggles an extra file
        run_git(staged["repo"], "reset", "-q", "--hard", "HEAD~1")
        run_git(staged["repo"], "merge", "--no-ff", "--no-commit", "-q", "candidate")
        (staged["repo"] / "sneaky.txt").write_text("x")
        run_git(staged["repo"], "add", "-A")
        subprocess.run(
            ["git", "-C", str(staged["repo"]), "commit", "-q", "-m", "tampered merge"],
            check=True,
        )
        client = self.client_for(staged, staged["source_sha"])
        with pytest.raises(PublicationError, match="tree"):
            verify(staged["repo"], client)

    def test_verify_refuses_missing_ledger(self, merged_stable, monkeypatch):
        staged = merged_stable
        monkeypatch.setenv("CI_PIPELINE_IID", "2404")
        # a candidate without the integration ledger must not publish
        run_git(staged["repo"], "switch", "-q", "candidate")
        run_git(staged["repo"], "rm", "-q", "-r", ".releases")
        run_git(staged["repo"], "commit", "-q", "-m", "promotion without ledger")
        bare_candidate = run_git(staged["repo"], "rev-parse", "HEAD")
        run_git(staged["repo"], "switch", "-q", "stable")
        run_git(staged["repo"], "reset", "-q", "--hard", staged["baseline"])
        run_git(
            staged["repo"], "merge", "--no-ff", "-q", "-m", "Merge promotion", bare_candidate
        )
        client = self.client_for(staged, bare_candidate)
        with pytest.raises(PublicationError, match="ledger"):
            verify(staged["repo"], client)

    def test_verify_baseline_bypass_for_the_bootstrap(self, repo_factory, monkeypatch):
        """The one-time bootstrap publishes exactly the baseline version from
        the recorded baseline commit (not an IID composition), and carries no
        promotion-MR evidence: the baseline predates the promotion flow
        (review 2026-12-06, Important 3)."""
        repo = repo_factory()
        baseline = commit_file(repo, "pom.xml", POM_STUB, "baseline")
        monkeypatch.setenv("CI_PIPELINE_IID", "2907")
        from release.tests.test_promote import RoutingTransport, make_client

        # deliberately NO merge-request or pipeline routes exist: the
        # bootstrap must not demand them
        client = make_client(RoutingTransport([("GET", "packages", 200, [])]))
        evidence = verify(
            repo,
            client,
            baseline_sha=baseline,
            baseline_version="6.0.0",
        )
        assert evidence["bootstrap"] is True
        assert evidence["version"] == "6.0.0"
        assert evidence["mr_iid"] is None
        assert evidence["plan_ids"] == []

    def test_verify_baseline_without_version_fails_closed(self, repo_factory, monkeypatch):
        repo = repo_factory()
        baseline = commit_file(repo, "base.txt", "base", "baseline")
        client = self.client_for({"source_sha": baseline}, baseline)
        with pytest.raises(PublicationError, match="baseline version"):
            verify(repo, client, baseline_sha=baseline, baseline_version=None)

    def test_verify_refuses_an_older_pipeline_overwriting_a_newer_publication(
        self, merged_stable, monkeypatch
    ):
        staged = merged_stable
        monkeypatch.setenv("CI_PIPELINE_IID", "2404")
        newer = manifest_payload(version="6.0.2500", pipeline_iid=2500)
        client = self.client_for(
            staged, staged["source_sha"], extra_routes=registry_routes({"6.0.2500": newer})
        )
        with pytest.raises(PublicationError, match="newer"):
            verify(staged["repo"], client)

    def test_verify_allows_identical_retry_but_refuses_reallocated_content(
        self, merged_stable, monkeypatch
    ):
        staged = merged_stable
        monkeypatch.setenv("CI_PIPELINE_IID", "2404")
        tree = staged["candidate_tree"]
        same = manifest_payload(
            version="6.0.2404", pipeline_iid=2404, tree_sha=tree
        )
        client = self.client_for(
            staged, staged["source_sha"], extra_routes=registry_routes({"6.0.2404": same})
        )
        evidence = verify(staged["repo"], client)
        assert evidence["retry_of"] == "6.0.2404"
        # different content under the same version must stop
        other = manifest_payload(version="6.0.2404", pipeline_iid=2404, tree_sha="d" * 40)
        client = self.client_for(
            staged, staged["source_sha"], extra_routes=registry_routes({"6.0.2404": other})
        )
        with pytest.raises(PublicationError, match="different content"):
            verify(staged["repo"], client)


class TestManifestBuilder:
    def test_build_manifest_records_git_facts_and_artifacts(self, merged_stable, tmp_path):
        staged = merged_stable
        artifacts = tmp_path / "out"
        artifacts.mkdir()
        payload_file = artifacts / "JIPipe-6.0.2404.zip"
        payload_file.write_bytes(b"artifact-bytes")
        document = build_manifest(
            staged["repo"],
            version="6.0.2404",
            pipeline_iid=2404,
            pipeline_id=900,
            mr_iid=77,
            previous=None,
            artifacts_dir=artifacts,
        )
        payload = json.loads(document)
        assert payload["source_sha"] == staged["merge_commit"]
        assert payload["tree_sha"] == staged["candidate_tree"]
        assert payload["plan_ids"] == ["plan-1"]
        assert payload["milestone_ids"] == [42]
        assert payload["artifacts"][0]["name"] == "JIPipe-6.0.2404.zip"
        assert payload["artifacts"][0]["sha256"] == hashlib.sha256(
            b"artifact-bytes"
        ).hexdigest()
        validate_manifest(payload)


class TestControllerPublish:
    def test_publish_closes_the_manifest_milestones_after_verifying(self):
        """release publish: verify release + manifest, then close milestones
        idempotently (already-closed milestones are left alone)."""
        from release.publishing import publish
        from release.tests.test_promote import RoutingTransport

        manifest = manifest_payload(milestone_ids=[42, 43])
        routes = [
            (
                "GET",
                "packages/generic/jipipe-stable-publications/6.1.2404/manifest.json",
                200,
                manifest,
            ),
            ("GET", "packages", 200, [{"id": 1, "version": "6.1.2404"}]),
            ("GET", "releases/6.1.2404", 200, {"tag_name": "6.1.2404", "assets": {"links": []}}),
            ("GET", "milestones/42", 200, {"id": 42, "state": "closed"}),
            ("GET", "milestones/43", 200, {"id": 43, "state": "active"}),
            ("PUT", "milestones/43", 200, {"id": 43, "state": "closed"}),
        ]
        transport = RoutingTransport(routes)
        state = publish(make_client_local(transport), "6.1.2404")
        assert state["milestones_closed"] == [43]
        assert state["milestones_already_closed"] == [42]
        puts = transport.calls_to("PUT", "milestones")
        assert len(puts) == 1
        assert puts[0]["body"] == {"state_event": "close"}

    def test_publish_refuses_a_missing_gitlab_release(self):
        from release.publishing import publish
        from release.tests.test_promote import RoutingTransport

        manifest = manifest_payload()
        routes = [
            (
                "GET",
                "packages/generic/jipipe-stable-publications/6.1.2404/manifest.json",
                200,
                manifest,
            ),
            ("GET", "packages", 200, [{"id": 1, "version": "6.1.2404"}]),
            ("GET", "releases/6.1.2404", 404, {"message": "Not found"}),
        ]
        transport = RoutingTransport(routes)
        with pytest.raises(PublicationError, match="GitLab Release"):
            publish(make_client_local(transport), "6.1.2404")


def make_client_local(transport):
    from release.tests.test_promote import make_client

    return make_client(transport)


class TestControllerResume:
    def test_resume_reports_a_failed_pipeline_and_retries_on_demand(self):
        from release.publishing import resume
        from release.tests.test_promote import RoutingTransport

        routes = [
            ("GET", "packages", 200, []),
            ("GET", "releases/6.1.2404", 404, {"message": "Not found"}),
            ("GET", "pipelines", 200, [{"id": 950, "status": "failed", "ref": "stable"}]),
            ("POST", "pipelines/950/retry", 201, {"id": 951, "status": "pending"}),
        ]
        transport = RoutingTransport(routes)
        state = resume(make_client_local(transport), "6.1.2404", retry=True)
        assert state["pipeline"]["status"] == "failed"
        assert state["retried"] is True
        assert transport.calls_to("POST", "pipelines/950/retry")

    def test_resume_without_retry_flag_does_not_touch_the_pipeline(self):
        from release.publishing import resume
        from release.tests.test_promote import RoutingTransport

        routes = [
            ("GET", "packages", 200, []),
            ("GET", "releases/6.1.2404", 404, {"message": "Not found"}),
            ("GET", "pipelines", 200, [{"id": 950, "status": "failed", "ref": "stable"}]),
        ]
        transport = RoutingTransport(routes)
        state = resume(make_client_local(transport), "6.1.2404", retry=False)
        assert state["retried"] is False
        assert transport.calls_to("POST", "pipelines") == []
