"""Minimal GitLab REST client for the release controller (plan task 3.1).

Read-only by design: it exposes GET-style helpers only. The HTTP
transport is injectable so the test suite can mock the API layer;
failures fail closed (bounded retries for server errors, immediate and
clear errors for authentication problems, no silent truncation of
paginated listings).
"""

import json
import time
from urllib.error import HTTPError, URLError
from urllib.parse import urlencode
from urllib.request import Request, urlopen

from release.units import ReleaseError


class GitLabError(ReleaseError):
    """Raised when a GitLab API call fails or a listing is incomplete."""


def urllib_transport(method, url, headers, params, timeout, json_body=None):
    """Default transport built on urllib. Returns (status, headers, payload)."""
    if params:
        url = url + "?" + urlencode(params)
    request_headers = dict(headers)
    data = None
    if json_body is not None:
        data = json.dumps(json_body).encode("utf-8")
        request_headers["Content-Type"] = "application/json"
    request = Request(url, method=method, headers=request_headers, data=data)
    try:
        response = urlopen(request, timeout=timeout)
    except HTTPError as error:
        status = error.code
        raw_headers = error.headers
        body = error.read()
    except URLError as error:
        raise ConnectionError(str(error)) from error
    else:
        status = response.status
        raw_headers = response.headers
        body = response.read()
    headers = {}
    if raw_headers is not None:
        for key in raw_headers.keys():
            headers[key.lower()] = raw_headers.get_all(key)
    payload = None
    if body:
        try:
            payload = json.loads(body)
        except ValueError:
            payload = body.decode("utf-8", errors="replace")
    return status, headers, payload


def _next_page_from(headers):
    values = headers.get("x-next-page")
    if not values:
        return None
    value = str(values[0]).strip()
    if not value:
        return None
    try:
        return int(value)
    except ValueError:
        raise GitLabError(
            f"unparseable x-next-page header {value!r}; refusing to return a "
            "silently truncated listing"
        )


def _total_pages_from(headers):
    values = headers.get("x-total-pages")
    if not values:
        return None
    try:
        return int(str(values[0]).strip())
    except (TypeError, ValueError):
        raise GitLabError(
            f"unparseable x-total-page header {values!r}; refusing to return a "
            "silently truncated listing"
        )


class GitLabClient:
    """Project-scoped read-only GitLab API client with pagination and retry."""

    def __init__(
        self,
        base_url,
        project_id,
        token=None,
        transport=None,
        max_attempts=6,
        timeout=30,
        backoff_seconds=0.5,
        auth_header="PRIVATE-TOKEN",
    ):
        self.base_url = base_url.rstrip("/")
        # Callers naturally pass CI_API_V4_URL, which already ends in
        # /api/v4; the client appends /api/v4 itself (regression fixed
        # 2026-12-05: the doubled prefix 404s on a live instance).
        if self.base_url.endswith("/api/v4"):
            self.base_url = self.base_url[: -len("/api/v4")]
        self.project_id = str(project_id)
        self.token = token
        self.transport = transport or urllib_transport
        self.max_attempts = max_attempts
        self.timeout = timeout
        self.backoff_seconds = backoff_seconds
        self.auth_header = auth_header
        self._last_next_page = None
        self._last_total_pages = None

    def _url(self, path):
        return f"{self.base_url}/api/v4/projects/{self.project_id}/{path.lstrip('/')}"

    def _headers(self):
        headers = {"Accept": "application/json"}
        if self.token:
            headers[self.auth_header] = self.token
        return headers

    def request(self, method, path, params=None, json_body=None):
        """Perform one API call with bounded retries on server errors."""
        url = self._url(path)
        last_status = None
        last_payload = None
        attempts_used = 0
        for attempt in range(1, self.max_attempts + 1):
            attempts_used = attempt
            try:
                status, headers, payload = self.transport(
                    method, url, self._headers(), params, self.timeout, json_body=json_body
                )
            except ConnectionError:
                if attempt == self.max_attempts:
                    raise GitLabError(
                        f"{method} {path} failed after {self.max_attempts} attempts "
                        "(connection error)"
                    )
                time.sleep(self.backoff_seconds * attempt)
                continue
            self._last_next_page = _next_page_from(headers)
            self._last_total_pages = _total_pages_from(headers)
            if 200 <= status < 300:
                return payload
            last_status = status
            last_payload = payload
            if status == 401:
                raise GitLabError(
                    f"{method} {path} failed with 401: authentication required "
                    "(no token set or token rejected)"
                )
            if status < 500:
                break
            if attempt == self.max_attempts:
                break
            # server errors (502/503/504 through the front proxy) can last
            # minutes: exponential backoff, bounded by max_attempts
            # (resilience hardening 2026-12-11: three 0.5s-spaced attempts
            # did not survive a proxy 502 episode during a publication)
            time.sleep(min(2 ** attempt, 60))
        detail = ""
        if isinstance(last_payload, dict) and last_payload.get("message"):
            detail = f": {last_payload['message']}"
        elif last_payload is not None:
            # validation errors carry field maps, not a message; include the
            # payload so callers can recognize the failure mode
            detail = f": {json.dumps(last_payload, default=str)[:400]}"
        raise GitLabError(
            f"{method} {path} failed with status {last_status}{detail} "
            f"after {attempts_used} attempt{'s' if attempts_used != 1 else ''}"
        )

    def get(self, path, params=None):
        """Single GET returning the decoded payload."""
        return self.request("GET", path, params)

    def post(self, path, json_body=None, params=None):
        """Single POST with a JSON body (write path, Phase 6)."""
        return self.request("POST", path, params, json_body=json_body)

    def put(self, path, json_body=None, params=None):
        """Single PUT with a JSON body (write path, Phase 6)."""
        return self.request("PUT", path, params, json_body=json_body)

    def paged(self, path, params=None):
        """GET all pages of a listing; fails closed on incomplete retrieval."""
        query = dict(params or {})
        query["per_page"] = 100
        page = 1
        while True:
            query["page"] = page
            payload = self.request("GET", path, query)
            if not isinstance(payload, list):
                raise GitLabError(
                    f"{path} listing incomplete: expected a list on page {page}, "
                    f"got {type(payload).__name__}"
                )
            for item in payload:
                yield item
            next_page = self._last_next_page
            if next_page is None or next_page <= page:
                total = self._last_total_pages
                if total is not None and total != page:
                    raise GitLabError(
                        f"{path} listing incomplete: stopped at page {page} but "
                        f"x-total-pages declares {total}"
                    )
                return
            page = next_page


def gitlab_mr_provider(client):
    """MR provenance for a commit SHA via commits/:sha/merge_requests.

    Adapts GitLab's target_branch field to the target_ref name the
    enumerator and resolver expect, and passes milestone/description
    through unchanged.
    """
    def provider(sha):
        merge_requests = client.get(f"repository/commits/{sha}/merge_requests") or []
        adapted = []
        for mr in merge_requests:
            entry = dict(mr)
            entry["target_ref"] = mr.get("target_branch")
            adapted.append(entry)
        return adapted

    return provider


def gitlab_milestone_descriptions(client):
    """All active project milestones as {id: description}."""
    descriptions = {}
    for milestone in client.paged("milestones", {"state": "active"}):
        descriptions[int(milestone["id"])] = milestone.get("description") or ""
    return descriptions


def gitlab_readiness(client):
    """Readiness = an open issue labeled release::ready in that milestone."""
    def readiness(milestone_id):
        milestone = client.get(f"milestones/{milestone_id}")
        title = milestone["title"]
        issues = list(
            client.paged(
                "issues",
                {"milestone": title, "labels": "release::ready", "state": "opened"},
            )
        )
        if issues:
            return True, f"acceptance issue #{issues[0]['iid']} is labeled release::ready"
        return False, f"no open issue labeled release::ready in milestone '{title}'"

    return readiness
