"""Tests for the minimal GitLab REST client (plan task 3.1).

The transport is injected, so these tests exercise pagination, retry and
fail-closed behavior against canned responses, never against a live
GitLab instance.
"""

import pytest

from release.gitlab import GitLabClient, GitLabError


class FakeTransport:
    """Callable standing in for the HTTP layer.

    responses is a list of (status, headers, payload) tuples consumed in
    order; when the list is exhausted, the last entry repeats. Each entry
    may instead be an exception instance, which is raised as-is.
    """

    def __init__(self, responses):
        self.responses = responses
        self.calls = []

    def __call__(self, method, url, headers, params, timeout, json_body=None):
        self.calls.append(
            {
                "method": method,
                "url": url,
                "params": dict(params or {}),
                "json_body": json_body,
            }
        )
        index = min(self.calls.__len__() - 1, len(self.responses) - 1)
        item = self.responses[index]
        if isinstance(item, Exception):
            raise item
        status, headers, payload = item
        return status, headers, payload


def make_client(transport):
    return GitLabClient(
        base_url="https://gitlab.example",
        project_id="131",
        token="test-token",
        transport=transport,
    )


def test_base_url_with_api_v4_suffix_is_normalized():
    # Regression pin (2026-12-05): passing CI_API_V4_URL (which already
    # ends in /api/v4) as base_url produced /api/v4/api/v4/... and 404s.
    # The client expects the server root and appends /api/v4 itself.
    transport = FakeTransport([(200, {}, {"id": 1})])
    client = GitLabClient(
        base_url="https://gitlab.example/api/v4",
        project_id="131",
        token="test-token",
        transport=transport,
    )
    client.get("merge_requests/1")
    assert transport.calls[0]["url"] == (
        "https://gitlab.example/api/v4/projects/131/merge_requests/1"
    )


def test_pagination_follows_all_pages():
    pages = [
        (200, {"x-next-page": ["2"]}, [{"id": 1}]),
        (200, {"x-next-page": ["3"]}, [{"id": 2}]),
        (200, {}, [{"id": 3}]),
    ]
    transport = FakeTransport(pages)
    client = make_client(transport)
    items = client.paged("merge_requests", {"state": "opened"})
    assert [item["id"] for item in items] == [1, 2, 3]
    assert len(transport.calls) == 3
    assert transport.calls[0]["params"]["per_page"] == 100
    assert transport.calls[1]["params"]["page"] == 2


def test_pagination_stops_on_empty_page():
    pages = [
        (200, {"x-next-page": ["2"]}, [{"id": 1}]),
        (200, {}, []),
    ]
    client = make_client(FakeTransport(pages))
    assert list(client.paged("labels")) == [{"id": 1}]


def test_retry_on_server_error_then_success():
    pages = [
        (502, {}, None),
        (503, {}, None),
        (200, {}, [{"id": 1}]),
    ]
    client = make_client(FakeTransport(pages))
    assert list(client.paged("milestones")) == [{"id": 1}]


def test_fail_closed_after_bounded_retries():
    responses = [(500, {}, None)] * 10
    client = make_client(FakeTransport(responses))
    with pytest.raises(GitLabError, match="500"):
        list(client.paged("milestones"))


def test_missing_token_fails_closed():
    responses = [(401, {}, {"message": "401 Unauthorized"})]
    client = GitLabClient(
        base_url="https://gitlab.example",
        project_id="131",
        token=None,
        transport=FakeTransport(responses),
    )
    with pytest.raises(GitLabError, match="authentication"):
        list(client.paged("merge_requests"))


def test_error_payload_includes_path_and_status():
    responses = [(404, {}, {"message": "404 Not Found"})]
    client = make_client(FakeTransport(responses))
    with pytest.raises(GitLabError) as excinfo:
        client.get("issues/999")
    assert "issues/999" in str(excinfo.value)
    assert "404" in str(excinfo.value)


def test_retry_exhaustion_reports_attempt_count():
    responses = [(500, {}, None)] * 10
    transport = FakeTransport(responses)
    client = make_client(transport)
    with pytest.raises(GitLabError, match="attempts"):
        list(client.paged("milestones"))
    assert len(transport.calls) == client.max_attempts


def test_unparseable_next_page_header_fails_closed():
    """M2: a header-corrupting proxy must not silently truncate listings."""
    pages = [
        (200, {"x-next-page": ["banana"]}, [{"id": 1}]),
    ]
    client = make_client(FakeTransport(pages))
    with pytest.raises(GitLabError, match="x-next-page"):
        list(client.paged("milestones"))


def test_total_pages_mismatch_fails_closed():
    """M2: a final page whose x-total-pages disagrees is an incomplete listing."""
    pages = [
        (200, {"x-next-page": ["2"], "x-total-pages": ["3"]}, [{"id": 1}]),
        (200, {"x-total-pages": ["3"]}, [{"id": 2}]),
    ]
    client = make_client(FakeTransport(pages))
    with pytest.raises(GitLabError, match="x-total-pages"):
        list(client.paged("milestones"))


def test_client_error_message_reports_actual_attempts():
    """M11: a 4xx breaks the retry loop on the first attempt; the message
    must not claim three attempts."""
    client = make_client(FakeTransport([(404, {}, {"message": "404 Not Found"})]))
    with pytest.raises(GitLabError, match="after 1 attempt"):
        client.get("issues/999")
