"""Stable publication state (Phase 6 tasks 6.2/6.3, brief 5.4/8).

A promotion is integrated when its MR is merged and published only when
the stable artifact publication is verified. Publication manifests are
durable records in the GitLab generic package registry (package
jipipe-stable-publications, one manifest.json per published version) and
ride the GitLab Release as an asset link. The controller reconciles
stable's integration ledger against the manifests: a ledger plan without
a manifest is an unfinished publication that blocks the next merge until
it is recovered.
"""

from release.gitlab import GitLabError
from release.ledger import IntegrationLedger
from release.units import ReleaseError

MANIFEST_PACKAGE = "jipipe-stable-publications"
MANIFEST_FILE = "manifest.json"

_REQUIRED_MANIFEST_FIELDS = (
    "schema_version",
    "track",
    "version",
    "source_sha",
    "tree_sha",
    "plan_ids",
    "mr_iid",
)


class PublicationError(ReleaseError):
    """Raised when publication state is inconsistent or incomplete."""


def validate_manifest(payload):
    """Strict manifest validation; returns the payload unchanged."""
    if not isinstance(payload, dict):
        raise PublicationError("publication manifest must be a JSON object")
    if payload.get("schema_version") != 1:
        raise PublicationError(
            f"publication manifest has unsupported schema_version "
            f"{payload.get('schema_version')!r} (expected 1)"
        )
    for field_name in _REQUIRED_MANIFEST_FIELDS:
        if field_name not in payload:
            raise PublicationError(f"publication manifest missing field {field_name}")
    if payload["track"] != "stable":
        raise PublicationError(
            f"publication manifest track must be 'stable', got {payload['track']!r}"
        )
    return payload


def publication_manifests(client):
    """All stable publication manifests as {version: manifest}.

    A package version without a readable manifest is an inconsistent
    publication record and fails closed.
    """
    manifests = {}
    for package in client.paged("packages", {"package_name": MANIFEST_PACKAGE}):
        version = package.get("version")
        if not version:
            raise PublicationError(
                "package listing returned a versionless entry; refusing to "
                "reconcile against incomplete records"
            )
        try:
            payload = client.get(
                f"packages/generic/{MANIFEST_PACKAGE}/{version}/{MANIFEST_FILE}"
            )
        except GitLabError as error:
            raise PublicationError(
                f"publication record for version {version} is missing its "
                f"manifest ({MANIFEST_FILE}): {error}"
            ) from error
        manifests[version] = validate_manifest(payload)
    return manifests


def unfinished_publications(client, repo, stable_ref):
    """Ledger plan ids on stable that no publication manifest covers."""
    state = IntegrationLedger.load_from_git(repo, stable_ref)
    if not state.plan_ids:
        return []
    published = set()
    for manifest in publication_manifests(client).values():
        published.update(manifest["plan_ids"])
    return [plan_id for plan_id in state.plan_ids if plan_id not in published]


def published_stable_versions(client):
    """The published stable versions (the ordering guard's reference)."""
    return sorted(
        publication_manifests(client).values(),
        key=lambda manifest: [
            int(part) for part in str(manifest["version"]).split(".")
        ],
    )


def publish(client, version):
    """Post-publication verification and milestone closure (Phase 6, brief 8).

    Verifies the durable manifest and the GitLab Release for a published
    stable version, then closes the manifest's milestones idempotently
    (already-closed milestones are left alone). Returns the verification
    state.
    """
    manifests = publication_manifests(client)
    if version not in manifests:
        raise PublicationError(
            f"no publication manifest for {version}; the stable publication "
            "pipeline writes it - verify the pipeline before publishing metadata"
        )
    manifest = manifests[version]
    release = _get_release(client, version)
    if release is None:
        raise PublicationError(
            f"no GitLab Release for {version}; the stable publication pipeline "
            "creates it - verify the pipeline before publishing metadata"
        )
    state = {
        "version": version,
        "manifest": manifest,
        "release": {"tag_name": release.get("tag_name")},
        "milestones_closed": [],
        "milestones_already_closed": [],
    }
    for milestone in manifest.get("milestone_ids", []):
        record = client.get(f"milestones/{milestone}")
        if record.get("state") == "closed":
            state["milestones_already_closed"].append(milestone)
            continue
        client.put(f"milestones/{milestone}", json_body={"state_event": "close"})
        state["milestones_closed"].append(milestone)
    return state


def _get_release(client, tag):
    """GET a project release; None when it does not exist."""
    from release.gitlab import GitLabError

    try:
        return client.get(f"releases/{tag}")
    except GitLabError as error:
        if "404" in str(error):
            return None
        raise


def resume(client, version, retry=False):
    """Recovery state for a stable publication (Phase 6, brief 10).

    Reports what exists (manifest, registry files, GitLab release,
    stable pipeline state); with retry=True the newest FAILED stable
    pipeline is retried via the API (review 2026-12-06: retrying the
    newest pipeline of any state would skip the failed one when a newer
    run exists). The uploads themselves are idempotent by version, so a
    retried pipeline completes the missing pieces.
    """
    state = {"version": version, "retried": False}
    manifests = publication_manifests(client)
    state["manifest_exists"] = version in manifests
    registry = client.get(
        "packages", {"package_name": "jipipe", "package_version": version}
    )
    state["registry_packages"] = registry or []
    release = _get_release(client, version)
    state["release_exists"] = release is not None
    pipelines = client.get("pipelines", {"ref": "stable", "per_page": 5}) or []
    state["pipeline"] = pipelines[0] if pipelines else None
    failed = [p for p in pipelines if p.get("status") == "failed"]
    if retry and failed:
        state["retried_pipeline"] = client.post(f"pipelines/{failed[0]['id']}/retry")
        state["retried"] = True
    return state
