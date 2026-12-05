"""Stable publication CI gate and manifest builder (Phase 6 task 6.3,
brief 8; work item #1373).

Deliberately stdlib-only: the CI base image has python3 but not PyYAML,
so this module must not import the planner stack. The stable publication
pipeline runs `verify` on its own checkout (the gate before any version
is assigned or artifact published) and `manifest` to emit the durable
publication manifest; the uploads and the GitLab Release stay in the
job's shell steps.

    python3 -m release.cipublish verify [--baseline-sha SHA --baseline-version V]
    python3 -m release.cipublish manifest --version V --out FILE --artifacts-dir DIR
"""

import argparse
import hashlib
import json
import os
import subprocess
import sys
import time
from pathlib import Path

from release.gitlab import GitLabClient, GitLabError
from release.ledger import IntegrationLedger
from release.poms import base_xy, read_project_version
from release.publishing import (
    PublicationError,
    publication_manifests,
    validate_manifest,
)
from release.units import ReleaseError


def _git(repo, *args):
    result = subprocess.run(
        ["git", "-C", str(repo), *args], capture_output=True, text=True
    )
    if result.returncode != 0:
        raise PublicationError(
            f"git {' '.join(args)} failed in {repo}:\n{result.stderr.strip()}"
        )
    return result.stdout.strip()


def _iid(env=None):
    env = env if env is not None else os.environ
    value = env.get("CI_PIPELINE_IID")
    if not value or not str(value).isdigit():
        raise PublicationError(
            "CI_PIPELINE_IID is not set; the publication version derives from it"
        )
    return int(value)


def _client(env=None):
    env = env if env is not None else os.environ
    token = env.get("JIPIPE_RELEASE_GITLAB_TOKEN") or env.get("GITLAB_API_TOKEN")
    if not token:
        raise PublicationError(
            "no API token: set GITLAB_API_TOKEN (or JIPIPE_RELEASE_GITLAB_TOKEN)"
        )
    url = env.get("JIPIPE_RELEASE_GITLAB_URL") or env.get("CI_API_V4_URL")
    if not url:
        raise PublicationError("no GitLab URL: set JIPIPE_RELEASE_GITLAB_URL or CI_API_V4_URL")
    project_id = env.get("JIPIPE_RELEASE_PROJECT_ID") or env.get("CI_PROJECT_ID")
    if not project_id:
        raise PublicationError("no project id: set JIPIPE_RELEASE_PROJECT_ID or CI_PROJECT_ID")
    return GitLabClient(base_url=url, project_id=project_id, token=token)


def _mr_for_source(client, source_sha):
    """The promotion MR that carried the source commit into stable."""
    merge_requests = client.get(f"repository/commits/{source_sha}/merge_requests") or []
    candidates = [mr for mr in merge_requests if mr.get("target_branch") == "stable"]
    if not candidates:
        raise PublicationError(
            f"no merge request targeting stable found for source {source_sha[:12]}; "
            "the stable tip must be the controller-mediated integration result"
        )
    return candidates[0]


def verify(repo, client, baseline_sha=None, baseline_version=None, iid=None):
    """The stable pipeline's gate: verify the authorized integration before
    any version is assigned or artifact published (brief 8)."""
    repo = str(repo)
    head = _git(repo, "rev-parse", "HEAD")
    tree_sha = _git(repo, "rev-parse", f"{head}^{{tree}}")
    parents = _git(repo, "log", "-1", "--format=%P", head).split()
    bootstrap = bool(baseline_sha) and head == baseline_sha

    if bootstrap:
        # One-time bootstrap (design 3.1): stable starts at the recorded
        # baseline and publishes exactly the baseline version.
        if not baseline_version:
            raise PublicationError(
                "the baseline SHA is set but no baseline version is; the "
                "bootstrap publishes exactly the baseline version"
            )
        version = baseline_version
        source_sha = head
    else:
        iid = iid if iid is not None else _iid()
        if len(parents) != 2:
            raise PublicationError(
                f"stable's tip {head[:12]} is not a merge commit (parents: "
                f"{len(parents)}); direct pushes to stable must never publish - "
                "every change reaches stable through a promotion MR"
            )
        source_sha = parents[1]
        candidate_tree = _git(repo, "rev-parse", f"{source_sha}^{{tree}}")
        if candidate_tree != tree_sha:
            raise PublicationError(
                f"the merged tree {tree_sha[:12]} differs from the source tree "
                f"{candidate_tree[:12]}; refuse publication, alert the maintainer"
            )
        state = IntegrationLedger.load_from_git(repo, "HEAD")
        if not state.plan_ids:
            raise PublicationError(
                "stable carries no integration ledger; a promotion must record "
                "the integrated units in .releases/promotions/"
            )
        plan_ids = state.plan_ids
        pom_xy = base_xy(read_project_version(repo))
        version = f"{pom_xy}.{iid}"

    # MR and validation-pipeline evidence for the integrated source: the
    # controller checked this before the merge; the publication verifies it
    # independently (trusted verification, not an assumed receipt). The
    # bootstrap baseline predates the promotion flow and carries none.
    mr_iid = None
    pipeline_id = None
    if not bootstrap:
        mr = _mr_for_source(client, source_sha)
        mr_iid = mr["iid"]
        record = client.get(f"merge_requests/{mr_iid}")
        pipeline_ref = record.get("head_pipeline") or {}
        pipeline_id = pipeline_ref.get("id")
        if not pipeline_id:
            raise PublicationError(f"MR !{mr_iid} has no head pipeline")
        pipeline = client.get(f"pipelines/{pipeline_id}")
        if pipeline.get("status") != "success":
            raise PublicationError(
                f"the promotion MR's pipeline {pipeline_id} is "
                f"{pipeline.get('status')!r}; a failed or skipped validation "
                "never publishes"
            )
        if pipeline.get("sha") != source_sha:
            raise PublicationError(
                f"pipeline {pipeline_id} was for {str(pipeline.get('sha'))[:12]}, not "
                f"the integrated source {source_sha[:12]}; refusing stale evidence"
            )
        jobs = client.paged(f"pipelines/{pipeline_id}/jobs") or []
        validation = [job for job in jobs if job.get("name") == "validate_promotion"]
        if not validation or validation[0].get("status") != "success":
            raise PublicationError(
                f"pipeline {pipeline_id} has no successful validate_promotion job"
            )

    # Ordering guard and retry semantics: never overwrite a newer stable
    # publication; republishing the same version requires identical content.
    # The guard compares STABLE manifests only (the rolling track publishes
    # under the same package name with the same x.y.IID shape and must never
    # gate stable - brief 7: the two tracks are not one upgrade stream).
    if iid is None:
        iid = _iid()
    retry_of = None
    newest_published = None
    for manifest in publication_manifests(client).values():
        existing_iid = int(str(manifest["version"]).rsplit(".", 1)[1])
        if newest_published is None or existing_iid > newest_published:
            newest_published = existing_iid
        if manifest["version"] == version:
            if manifest["tree_sha"] == tree_sha:
                retry_of = version
            else:
                raise PublicationError(
                    f"version {version} was already published with different "
                    "content; a version must never be reallocated"
                )
    if newest_published is not None and newest_published > iid:
        raise PublicationError(
            f"a newer stable publication (IID {newest_published}) exists; this "
            f"older pipeline (IID {iid}) must not publish"
        )

    return {
        "bootstrap": bootstrap,
        "version": version,
        "source_sha": source_sha,
        "tree_sha": tree_sha,
        "pipeline_iid": iid,
        "mr_iid": mr_iid,
        "validation_pipeline_id": pipeline_id,
        "plan_ids": plan_ids if not bootstrap else [],
        "retry_of": retry_of,
        "newest_published_stable_iid": newest_published,
    }


def build_manifest(
    repo,
    version,
    pipeline_iid,
    pipeline_id,
    mr_iid,
    previous=None,
    artifacts_dir=None,
    evidence=None,
):
    """Build the durable publication manifest from git facts and the
    verification evidence."""
    repo = str(repo)
    head = _git(repo, "rev-parse", "HEAD")
    tree_sha = _git(repo, "rev-parse", f"{head}^{{tree}}")
    ledger_state = IntegrationLedger.load_from_git(repo, "HEAD")
    plan_ids = (evidence or {}).get("plan_ids", ledger_state.plan_ids)
    milestone_ids = []
    for change in ledger_state.entries:
        for milestone in change.get("milestone_ids", []):
            if milestone not in milestone_ids:
                milestone_ids.append(milestone)
    artifacts = []
    if artifacts_dir is not None:
        for path in sorted(Path(artifacts_dir).glob("JIPipe-*")):
            if not path.is_file():
                continue
            content = path.read_bytes()
            artifacts.append(
                {
                    "name": path.name,
                    "sha256": hashlib.sha256(content).hexdigest(),
                    "size": len(content),
                }
            )
    payload = {
        "schema_version": 1,
        "track": "stable",
        "version": version,
        "pipeline_iid": pipeline_iid,
        "pipeline_id": pipeline_id,
        "source_sha": head,
        "tree_sha": tree_sha,
        "plan_ids": plan_ids,
        "mr_iid": mr_iid,
        "milestone_ids": sorted(milestone_ids),
        "previous_published_version": (previous or {}).get("version"),
        "previous_published_source": (previous or {}).get("source_sha"),
        "artifacts": artifacts,
        "published_at": time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime()),
    }
    validate_manifest(payload)
    return json.dumps(payload, indent=2, sort_keys=True) + "\n"


def _build_parser():
    parser = argparse.ArgumentParser(prog="release.cipublish")
    parser.add_argument("--repo", default=".")
    subparsers = parser.add_subparsers(dest="command", required=True)

    verify_parser = subparsers.add_parser("verify", help="the stable publication gate")
    verify_parser.add_argument("--baseline-sha", default=None)
    verify_parser.add_argument("--baseline-version", default=None)

    manifest_parser = subparsers.add_parser("manifest", help="build the manifest")
    manifest_parser.add_argument("--version", required=True)
    manifest_parser.add_argument("--out", required=True)
    manifest_parser.add_argument("--artifacts-dir", default=None)
    manifest_parser.add_argument(
        "--evidence-file",
        default=None,
        help="the verify output (JSON) this manifest publishes",
    )
    return parser


def main(argv=None):
    args = _build_parser().parse_args(argv)
    try:
        client = _client()
        if args.command == "verify":
            evidence = verify(
                args.repo,
                client,
                baseline_sha=args.baseline_sha,
                baseline_version=args.baseline_version,
            )
            print(json.dumps(evidence, indent=2, sort_keys=True))
            return 0
        evidence = None
        previous = None
        manifests = publication_manifests(client)
        if manifests:
            newest = max(
                manifests.values(),
                key=lambda manifest: [
                    int(part) for part in str(manifest["version"]).split(".")
                ],
            )
            previous = {
                "version": newest["version"],
                "source_sha": newest["source_sha"],
            }
        if args.command == "manifest":
            if not args.evidence_file:
                raise PublicationError(
                    "manifest needs --evidence-file (the verify step's output)"
                )
            evidence = json.loads(Path(args.evidence_file).read_text())
            document = build_manifest(
                args.repo,
                version=args.version,
                pipeline_iid=evidence["pipeline_iid"],
                pipeline_id=evidence["validation_pipeline_id"],
                mr_iid=evidence["mr_iid"],
                previous=previous,
                artifacts_dir=args.artifacts_dir,
                evidence=evidence,
            )
            Path(args.out).write_text(document)
            print(f"manifest written: {args.out}")
            return 0
    except (PublicationError, ReleaseError, GitLabError) as error:
        print(f"cipublish: REFUSED: {error}", file=sys.stderr)
        return 1


if __name__ == "__main__":
    sys.exit(main())
