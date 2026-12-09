"""Tests for the Squidex content client (work item #1440, plan task 2).

The transport is injected, so these tests exercise draft-first creation,
upsert-by-slug, OData escaping and fail-closed errors against canned
responses, never against a live Squidex instance.
"""

import pytest

from urllib.parse import unquote_plus, urlencode

from release.changelog_cms import (
    SquidexCmsClient,
    SquidexCmsError,
    content_type_for,
    create_or_update,
)


class FakeTransport:
    """Callable standing in for the HTTP layer.

    responses is a list of (status, payload) tuples consumed in order;
    when the list is exhausted, the last entry repeats. Each entry may
    instead be an exception instance, which is raised as-is. Query params
    are appended to the URL the same way the real transport does, so URL
    assertions stay meaningful.
    """

    def __init__(self, responses):
        self.responses = responses
        self.calls = []

    def __call__(self, method, url, headers, params, timeout,
                 json_body=None, form_body=None):
        if params:
            url = url + "?" + urlencode(params)
        self.calls.append(
            {
                "method": method,
                "url": url,
                "headers": dict(headers),
                "params": dict(params or {}),
                "json_body": json_body,
                "form_body": form_body,
            }
        )
        index = min(self.calls.__len__() - 1, len(self.responses) - 1)
        item = self.responses[index]
        if isinstance(item, Exception):
            raise item
        status, payload = item
        return status, {}, payload


def make_client(responses):
    return SquidexCmsClient(
        base_url="https://cms.example",
        app="jipipe-website",
        client_id="cid",
        client_secret="secret-value",
        transport=FakeTransport(responses),
    )


TOKEN_RESPONSE = (200, {"access_token": "token-value", "expires_in": 3600})


def api_calls(client):
    """All recorded calls except the identity-server token requests."""
    return [
        call for call in client._transport.calls
        if "connect/token" not in call["url"]
    ]


def token_calls(client):
    return [
        call for call in client._transport.calls
        if "connect/token" in call["url"]
    ]


def test_create_draft_posts_partitioned_body_without_publish():
    client = make_client([TOKEN_RESPONSE, (201, {"id": "id-1", "data": {}})])
    client.create_draft("changelog-item", {"title": "T", "slug": "s"})
    call = api_calls(client)[0]
    assert call["method"] == "POST"
    assert call["url"].endswith("/api/content/jipipe-website/changelog-item")
    assert "publish" not in call["url"], "draft-first: creation must not publish"
    assert call["json_body"] == {"title": {"iv": "T"}, "slug": {"iv": "s"}}
    assert call["headers"]["Authorization"] == "Bearer token-value"


def test_create_or_update_creates_then_updates_by_slug():
    client = make_client([
        TOKEN_RESPONSE,
        (200, {"total": 0, "items": []}),                # slug lookup 1: absent
        (201, {"id": "id-1", "data": {}}),               # create
        (200, {"total": 1, "items": [{"id": "id-1"}]}),  # slug lookup 2: present
        (200, {"id": "id-1", "data": {}}),               # update
    ])
    data = {"title": "T", "slug": "same-slug"}
    item, action = create_or_update(client, "changelog-item", data)
    assert action == "created"
    item, action = create_or_update(client, "changelog-item", data)
    assert action == "updated"
    assert item["id"] == "id-1"
    methods = [call["method"] for call in api_calls(client)]
    assert methods == ["GET", "POST", "GET", "PUT"]


def test_find_by_slug_escapes_single_quotes_and_encodes_query():
    client = make_client([
        TOKEN_RESPONSE,
        (200, {"total": 0, "items": []}),
    ])
    client.find_by_slug("changelog-item", "a'b")
    call = api_calls(client)[0]
    decoded = unquote_plus(call["url"])
    assert "$filter=data/slug/iv eq 'a''b'" in decoded, decoded
    assert "$top=1" in decoded
    # drafts are invisible to the content API without this header
    # (verified live, work item #1440); upserts must see them
    assert call["headers"].get("X-Unpublished") == "1"


def test_release_getters_stay_published_only():
    client = make_client([
        TOKEN_RESPONSE,
        (200, {"total": 0, "items": []}),
        (200, {"total": 0, "items": []}),
    ])
    client.get_release_items()
    client.get_snapshot_item()
    for call in api_calls(client):
        assert "X-Unpublished" not in call["headers"], (
            "release/snapshot reads must mirror the website's "
            "published-only view"
        )


def test_list_by_slug_prefix_uses_startswith_and_sees_drafts():
    client = make_client([
        TOKEN_RESPONSE,
        (200, {"total": 1, "items": [
            {"id": "i1", "status": "Draft", "data": {"slug": "1-72-0-a"}},
        ]}),
    ])
    items = client.list_by_slug_prefix("changelog-item", "1-72-0-")
    assert [i["slug"] for i in items] == ["1-72-0-a"]
    call = api_calls(client)[0]
    decoded = unquote_plus(call["url"])
    assert "startswith(data/slug/iv, '1-72-0-')" in decoded
    assert call["headers"].get("X-Unpublished") == "1"


def test_http_error_fails_closed_with_excerpt():
    client = make_client([
        TOKEN_RESPONSE,
        (400, {"message": "Validation error", "details": ["bad"]}),
    ])
    with pytest.raises(SquidexCmsError) as excinfo:
        client.create_draft("changelog-item", {"title": "T", "slug": "s"})
    assert "400" in str(excinfo.value)
    assert "Validation error" in str(excinfo.value)


def test_publish_changes_status_via_the_status_endpoint():
    # Squidex 7.x dropped the dedicated /publish route (live finding,
    # #1440 smoke publish: PUT .../publish 405s on 7.23.0); the generic
    # status endpoint with {"status": "Published"} is the replacement.
    client = make_client([TOKEN_RESPONSE, (204, None)])
    client.publish("changelog-item", "id-9")
    call = api_calls(client)[0]
    assert call["method"] == "PUT"
    assert call["url"].endswith("/api/content/jipipe-website/changelog-item/id-9/status")
    assert call["json_body"] == {"status": "Published"}


def test_token_requested_once_and_reused():
    client = make_client([
        TOKEN_RESPONSE,
        (200, {"total": 0, "items": []}),
        (200, {"total": 0, "items": []}),
    ])
    client.find_by_slug("changelog-item", "x")
    client.find_by_slug("changelog-item", "y")
    assert len(token_calls(client)) == 1
    token_call = token_calls(client)[0]
    assert token_call["form_body"]["grant_type"] == "client_credentials"
    assert token_call["form_body"]["client_id"] == "cid"
    assert token_call["form_body"]["client_secret"] == "secret-value"


def test_missing_credentials_fail_closed():
    with pytest.raises(SquidexCmsError):
        SquidexCmsClient(base_url="https://cms.example", app="jipipe-website",
                         client_id=None, client_secret=None,
                         transport=FakeTransport([]))


def test_get_release_item_filters_partitioned_version_path():
    client = make_client([
        TOKEN_RESPONSE,
        (200, {"total": 1, "items": [{"id": "r1", "data": {"version": "5.3.0"}}]}),
    ])
    item = client.get_release_item("5.3.0")
    assert item["id"] == "r1"
    call = api_calls(client)[0]
    assert "/api/content/jipipe-website/release" in call["url"]
    assert "data/version/iv eq '5.3.0'" in unquote_plus(call["url"])


def test_content_type_for_extension():
    assert content_type_for("cover.png") == "image/png"
    assert content_type_for("shot.PNG") == "image/png"
    assert content_type_for("photo.jpeg") == "image/jpeg"
    assert content_type_for("icon.svg") == "image/svg+xml"
    assert content_type_for("anim.gif") == "image/gif"
    assert content_type_for("page.webp") == "image/webp"
    assert content_type_for("data.bin") == "application/octet-stream"
    assert content_type_for("noext") == "application/octet-stream"


def test_find_release_item_any_status_refuses_duplicates():
    client = make_client([
        TOKEN_RESPONSE,
        (200, {"total": 2, "items": [
            {"id": "r1", "data": {"version": "5.3.0"}},
            {"id": "r2", "data": {"version": "5.3.0"}},
        ]}),
    ])
    with pytest.raises(SquidexCmsError):
        client.find_release_item_any_status("5.3.0")
