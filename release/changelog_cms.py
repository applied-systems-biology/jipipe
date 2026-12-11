"""Squidex content client for the changelog housekeeping (#1440).

stdlib-only (the CI base image has no PyYAML; cipublish.py precedent).
Reads and writes content of the jipipe-website Squidex app. Writes are
draft-first: create_draft never publishes; publishing is a separate,
guarded step in release/changelog.py. The HTTP transport is injectable
(same shape as release.gitlab.urllib_transport, plus form_body for the
identity-server token endpoint) so tests never touch the network. All
failures fail closed with the response excerpt.
"""

import json
import os
import sys
import time
from urllib.parse import urlencode
from urllib.request import Request, urlopen

from release.units import ReleaseError


class SquidexCmsError(ReleaseError):
    """Raised when a Squidex API call fails or returns unusable data."""


def squidex_transport(method, url, headers, params, timeout,
                      json_body=None, form_body=None):
    """Default transport built on urllib. Returns (status, headers, payload)."""
    if params:
        url = url + "?" + urlencode(params)
    request_headers = dict(headers)
    data = None
    if json_body is not None:
        data = json.dumps(json_body).encode("utf-8")
        request_headers["Content-Type"] = "application/json"
    elif form_body is not None:
        data = urlencode(form_body).encode("utf-8")
        request_headers["Content-Type"] = "application/x-www-form-urlencoded"
    request = Request(url, method=method, headers=request_headers, data=data)
    try:
        response = urlopen(request, timeout=timeout)
    except ConnectionError:
        raise
    except Exception as error:  # noqa: BLE001 - surfaced verbatim below
        status = getattr(error, "code", None)
        if status is None:
            raise SquidexCmsError(f"{method} {url} transport failure: {error}") from error
        body = error.read() if hasattr(error, "read") else b""
    else:
        status = response.status
        body = response.read()
    payload = None
    if body:
        try:
            payload = json.loads(body)
        except ValueError:
            payload = body.decode("utf-8", errors="replace")
    return status, {}, payload


def partition(data):
    """{"field": value} -> {"field": {"iv": value}}.

    Squidex create/update payloads are partitioned; X-Flatten is GET-only.
    """
    return {key: {"iv": value} for key, value in data.items()}


def flatten(data):
    """{"field": {"iv": value}} -> {"field": value}."""
    return {key: value["iv"] for key, value in data.items()}


def odata_string(value):
    """Escape a value for an OData string literal (single quotes doubled)."""
    return "'" + str(value).replace("'", "''") + "'"


# Asset upload Content-Types by file extension (#1442: Squidex rejects a
# PNG multipart part declared as image/svg+xml as a "malicious SVG").
_CONTENT_TYPES = {
    ".png": "image/png",
    ".jpg": "image/jpeg",
    ".jpeg": "image/jpeg",
    ".svg": "image/svg+xml",
    ".gif": "image/gif",
    ".webp": "image/webp",
}


def content_type_for(file_name):
    """The multipart Content-Type for an asset upload, by extension."""
    suffix = os.path.splitext(str(file_name))[1].lower()
    return _CONTENT_TYPES.get(suffix, "application/octet-stream")


def _excerpt(payload):
    if isinstance(payload, dict):
        return json.dumps(payload)[:300]
    return str(payload)[:300]


class SquidexCmsClient:
    """Content API access for one Squidex app. Draft-first by design."""

    FLATTEN_HEADERS = {"X-Flatten": "true", "X-Languages": "en"}

    def __init__(self, base_url=None, app=None, client_id=None,
                 client_secret=None, transport=None):
        self.base_url = (
            base_url or os.environ.get("SQUIDEX_BASE_URL")
            or "https://asb-cms.hki-jena.de"
        ).rstrip("/")
        self.app = app or os.environ.get("SQUIDEX_APP") or "jipipe-website"
        self.client_id = client_id or os.environ.get("SQUIDEX_CLIENT_ID")
        self.client_secret = client_secret or os.environ.get("SQUIDEX_CLIENT_SECRET")
        if not self.client_id or not self.client_secret:
            raise SquidexCmsError(
                "SQUIDEX_CLIENT_ID / SQUIDEX_CLIENT_SECRET missing: refusing "
                "to build a client that cannot authenticate"
            )
        self._transport = transport or squidex_transport
        self._token = None
        self._token_expires_at = 0.0

    def _bearer(self):
        if self._token is None or time.monotonic() >= self._token_expires_at:
            status, _, payload = self._transport(
                "POST",
                self.base_url + "/identity-server/connect/token",
                {}, None, 30,
                form_body={
                    "grant_type": "client_credentials",
                    "client_id": self.client_id,
                    "client_secret": self.client_secret,
                    "scope": "squidex-api",
                },
            )
            if status != 200 or not isinstance(payload, dict) or "access_token" not in payload:
                raise SquidexCmsError(
                    f"token request failed with HTTP {status}: {_excerpt(payload)}"
                )
            self._token = payload["access_token"]
            expires_in = payload.get("expires_in", 3600)
            try:
                expires_in = float(expires_in)
            except (TypeError, ValueError):
                expires_in = 3600
            self._token_expires_at = time.monotonic() + max(expires_in - 60, 60)
        return self._token

    def _request(self, method, path, json_body=None, query=None,
                 headers=None, ok_statuses=(200, 201, 204), unpublished=False):
        request_headers = {"Authorization": "Bearer " + self._bearer()}
        if unpublished:
            # the content API serves Published items only by default;
            # X-Unpublished also returns Drafts (never-published items are
            # invisible to queries otherwise, which would break upserts)
            request_headers["X-Unpublished"] = "1"
        if headers:
            request_headers.update(headers)
        status, _, payload = self._transport(
            method, self.base_url + path, request_headers, query, 60,
            json_body=json_body,
        )
        if status not in ok_statuses:
            raise SquidexCmsError(
                f"{method} {path} failed with HTTP {status}: {_excerpt(payload)}"
            )
        return payload

    def _query(self, schema, odata_filter=None, order_by=None, top=None,
               skip=None):
        query = {}
        if order_by:
            query["$orderby"] = order_by
        if odata_filter:
            query["$filter"] = odata_filter
        if top:
            query["$top"] = str(top)
        if skip:
            query["$skip"] = str(skip)
        return query

    def _list(self, schema, odata_filter=None, order_by=None, top=None,
              skip=None, unpublished=False):
        payload = self._request(
            "GET", f"/api/content/{self.app}/{schema}",
            query=self._query(schema, odata_filter, order_by, top, skip),
            headers=self.FLATTEN_HEADERS,
            unpublished=unpublished,
        )
        if not isinstance(payload, dict) or "items" not in payload:
            raise SquidexCmsError(
                f"unexpected listing shape for {schema}: {_excerpt(payload)}"
            )
        return payload["items"]

    def find_by_slug(self, schema, slug):
        """The item with this slug in ANY status (drafts included), or None.

        Sends X-Unpublished: without it the content API serves Published
        items only, so a re-run would miss its own drafts and collide with
        the unique slug index (verified live, work item #1440). No status
        filter: both draft and published items are valid upsert targets.
        """
        items = self._list(
            schema, odata_filter=f"data/slug/iv eq {odata_string(slug)}",
            top=1, unpublished=True,
        )
        return items[0] if items else None

    def create_draft(self, schema, data):
        """Create an item in Draft status; never publishes."""
        return self._request(
            "POST", f"/api/content/{self.app}/{schema}",
            json_body=partition(data),
        )

    def update(self, schema, item_id, data):
        return self._request(
            "PUT", f"/api/content/{self.app}/{schema}/{item_id}",
            json_body=partition(data),
        )

    def publish(self, schema, item_id):
        # Squidex 7.x removed the dedicated /publish route (live finding,
        # #1440 smoke publish: PUT .../publish 405s on 7.23.0 even though
        # the mocked tests passed - the gated publish path had never run
        # against a live instance before). The generic status endpoint is
        # the replacement per the instance's own OpenAPI spec.
        self._request(
            "PUT", f"/api/content/{self.app}/{schema}/{item_id}/status",
            json_body={"status": "Published"},
            ok_statuses=(200, 204),
        )

    def get_release_items(self):
        """All release singletons, paginated like list_by_slug_prefix: a
        silent 200 cap would hide future releases from plan-source and
        the report (final review minor 8)."""
        items = []
        skip = 0
        for _ in range(10):
            batch = self._list("release", order_by="id desc", top=200,
                               skip=skip or None)
            items.extend(batch)
            if len(batch) < 200:
                return items
            skip += 200
        raise SquidexCmsError(
            f"listing release exceeded 10 pages ({len(items)} items): "
            "refusing to return a truncated listing")

    def get_release_item(self, version):
        items = self._list(
            "release",
            odata_filter=f"data/version/iv eq {odata_string(version)}",
            top=1,
        )
        return items[0] if items else None

    def find_release_item_any_status(self, version):
        """The release item for this version in ANY status (drafts
        included): the release-entry upsert target (#1442). Published-only
        lookups would miss the tool's own failed-run drafts and collide
        with the version field's uniqueness. Two items sharing a version
        resolve arbitrarily downstream - refuse instead (review M10)."""
        items = self._list(
            "release",
            odata_filter=f"data/version/iv eq {odata_string(version)}",
            top=2, unpublished=True,
        )
        if len(items) > 1:
            raise SquidexCmsError(
                f"release version {version!r} matches {len(items)} items "
                f"({', '.join(item['id'] for item in items)}); resolve the "
                "duplicate before running release-entry")
        return items[0] if items else None

    def get_snapshot_item(self):
        items = self._list("snapshot", top=1)
        return items[0] if items else None

    def list_by_slug_prefix(self, schema, prefix, page_size=200,
                            max_pages=50):
        """All items (any status, drafts included) whose slug starts with
        the prefix - the engine's view of its own output. Paginated with a
        deterministic order and a page cap: a silent 200-item cap would
        hide exactly the large recovery runs, and unordered skip
        pagination could repeat or drop items across pages. The slug is
        surfaced at the top level so callers need not dig into data."""
        items = []
        skip = 0
        for _ in range(max_pages):
            batch = self._list(
                schema,
                odata_filter=f"startswith(data/slug/iv, {odata_string(prefix)})",
                order_by="id desc",
                top=page_size, skip=skip or None, unpublished=True,
            )
            for item in batch:
                item.setdefault("slug",
                                (item.get("data") or {}).get("slug"))
            items.extend(batch)
            if len(batch) < page_size:
                return items
            skip += page_size
        raise SquidexCmsError(
            f"listing {schema} by prefix {prefix!r} exceeded {max_pages} "
            f"pages ({len(items)} items): refusing to return a truncated "
            "listing"
        )

    def upload_asset(self, file_path, file_name):
        """Upload an asset (multipart); returns the asset id."""
        boundary = "jipipe-changelog-housekeeping-boundary"
        with open(file_path, "rb") as handle:
            file_bytes = handle.read()
        body = b"".join([
            f"--{boundary}\r\n".encode("utf-8"),
            (
                f'Content-Disposition: form-data; name="file"; '
                f'filename="{file_name}"\r\n'
            ).encode("utf-8"),
            f"Content-Type: {content_type_for(file_name)}\r\n\r\n".encode("utf-8"),
            file_bytes,
            f"\r\n--{boundary}--\r\n".encode("utf-8"),
        ])
        request_headers = {
            "Authorization": "Bearer " + self._bearer(),
            "Content-Type": f"multipart/form-data; boundary={boundary}",
        }
        # the transport signature has no raw-body channel, so the multipart
        # POST is the one direct-urllib call (still consolidated here, with
        # the same fail-closed error contract as every other call)
        # the upload endpoint is under /api/apps; /api/assets/<app> is the
        # asset DOWNLOAD route and rejects POST with 405 (batch finding)
        request = Request(
            f"{self.base_url}/api/apps/{self.app}/assets",
            data=body, method="POST", headers=request_headers,
        )
        try:
            response = urlopen(request, timeout=120)
            status = response.status
            payload = json.loads(response.read() or b"null")
        except Exception as error:  # noqa: BLE001 - fail closed with excerpt
            code = getattr(error, "code", None)
            raw = error.read() if hasattr(error, "read") else b""
            try:
                payload = json.loads(raw) if raw else str(error)
            except ValueError:
                payload = str(error)
            raise SquidexCmsError(
                f"asset upload failed with HTTP {code}: {_excerpt(payload)}"
            ) from error
        if status not in (200, 201):
            raise SquidexCmsError(
                f"asset upload failed with HTTP {status}: {_excerpt(payload)}"
            )
        if not isinstance(payload, dict) or "id" not in payload:
            raise SquidexCmsError(
                f"asset upload returned no id: {_excerpt(payload)}"
            )
        return payload["id"]


def create_or_update(client, schema, data, slug_field="slug", existing=None):
    """Upsert-by-slug: the slug is the idempotency key (unique index).

    existing (optional) is a pre-resolved lookup result, letting callers
    implement stable-key aliases. Warns loudly when the upsert targets a
    PUBLISHED item: that rewrite stays invisible until republished.
    Returns (item, action) with action "created" or "updated".
    """
    slug = data[slug_field]
    if existing is None:
        existing = client.find_by_slug(schema, slug)
    if existing is None:
        item = client.create_draft(schema, data)
        return item, "created"
    if existing.get("status") == "Published":
        print(
            f"[warn] upsert rewrites the PUBLISHED item with slug "
            f"{slug!r}; the change stays invisible until it is republished",
            file=sys.stderr,
        )
    client.update(schema, existing["id"], data)
    return existing, "updated"
