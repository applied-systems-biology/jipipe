"""Tests for the LLM drafting client (work item #1440, plan task 3).

The transport is injected and the decision store points into a tmp
directory, so these tests exercise validation, fail-closed behavior,
retries and cache hits against canned responses, never the network.
"""

import json

import pytest

from release.changelog_llm import ChangelogLlmClient, LlmError


class FakeTransport:
    """Canned (status, payload) responses in order; last one repeats."""

    def __init__(self, responses):
        self.responses = responses
        self.calls = []

    def __call__(self, method, url, headers, params, timeout, json_body=None):
        self.calls.append(
            {"method": method, "url": url, "json_body": json_body,
             "headers": dict(headers), "timeout": timeout}
        )
        index = min(self.calls.__len__() - 1, len(self.responses) - 1)
        item = self.responses[index]
        if isinstance(item, Exception):
            raise item
        return item[0], {}, item[1]


def chat_response(content):
    return (200, {"choices": [{"message": {"content": content}}]})


VALID_ITEM = {
    "item_class": "features",
    "title": "Export ROI tables as CSV",
    "summary": "ROI tables can now be exported as CSV files from the table view.",
    "content_paragraphs": ["The table view gained an export action."],
    "content_bullets": [],
}
VALID_JSON = json.dumps([VALID_ITEM])


def make_client(responses, tmp_path):
    return ChangelogLlmClient(
        base_url="https://llm.example/v1",
        api_key="key-value",
        model="test-model",
        transport=FakeTransport(responses),
        decision_store=tmp_path / "decisions",
    )


def test_valid_response_yields_validated_items(tmp_path):
    client = make_client([chat_response(VALID_JSON)], tmp_path)
    items = client.draft_group(version="5.3.0", group={"key": "pending-7", "units": []})
    assert items == [VALID_ITEM]
    call = client._transport.calls[0]
    assert call["url"].endswith("/chat/completions")
    assert call["headers"]["Authorization"] == "Bearer key-value"
    assert call["json_body"]["model"] == "test-model"


def test_code_fences_are_stripped(tmp_path):
    client = make_client(
        [chat_response("```json\n" + VALID_JSON + "\n```")], tmp_path)
    items = client.draft_group(version="5.3.0", group={"key": "k", "units": []})
    assert items == [VALID_ITEM]


def test_malformed_json_fails_closed(tmp_path):
    client = make_client([chat_response("not json at all")], tmp_path)
    with pytest.raises(LlmError):
        client.draft_group(version="5.3.0", group={"key": "k", "units": []})


def test_unknown_class_fails_closed_for_whole_call(tmp_path):
    bad = dict(VALID_ITEM, item_class="weird")
    client = make_client([chat_response(json.dumps([bad, VALID_ITEM]))], tmp_path)
    with pytest.raises(LlmError):
        client.draft_group(version="5.3.0", group={"key": "k", "units": []})


def test_missing_summary_fails_closed(tmp_path):
    bad = {k: v for k, v in VALID_ITEM.items() if k != "summary"}
    client = make_client([chat_response(json.dumps([bad]))], tmp_path)
    with pytest.raises(LlmError):
        client.draft_group(version="5.3.0", group={"key": "k", "units": []})


def test_empty_array_means_nothing_to_report(tmp_path):
    """A group of purely internal units legitimately drafts zero items."""
    client = make_client([chat_response("[]")], tmp_path)
    items = client.draft_group(version="1.79.0", group={"key": "k", "units": []})
    assert items == []


def test_decision_cache_hit_skips_http(tmp_path):
    client = make_client([chat_response(VALID_JSON)], tmp_path)
    group = {"key": "pending-7", "units": [{"sha": "a", "subject": "s"}]}
    first = client.draft_group(version="5.3.0", group=group)
    assert len(client._transport.calls) == 1
    second_client = make_client([], tmp_path)
    second = second_client.draft_group(version="5.3.0", group=group)
    assert second == first
    assert len(second_client._transport.calls) == 0


def test_transient_error_is_retried_once(tmp_path):
    client = make_client([
        (500, {"error": "boom"}),
        chat_response(VALID_JSON),
    ], tmp_path)
    items = client.draft_group(version="5.3.0", group={"key": "k", "units": []})
    assert items == [VALID_ITEM]
    assert len(client._transport.calls) == 2


def test_persistent_error_fails_closed(tmp_path):
    client = make_client([
        (503, {"error": "down"}),
        (503, {"error": "still down"}),
    ], tmp_path)
    with pytest.raises(LlmError):
        client.draft_group(version="5.3.0", group={"key": "k", "units": []})


def test_missing_env_fail_closed(tmp_path, monkeypatch):
    # hermetic: project CI defines LLM_* variables (for the release jobs),
    # so the ambient environment must be cleared - otherwise the client
    # builds fine and this test fails only in CI (branch pipeline 5923).
    for var in ("LLM_BASE_URL", "LLM_API_KEY", "LLM_MODEL"):
        monkeypatch.delenv(var, raising=False)
    with pytest.raises(LlmError):
        ChangelogLlmClient(base_url="https://llm.example", api_key=None,
                           model="m", transport=FakeTransport([]),
                           decision_store=tmp_path)


def test_draft_blob_parses_blob_items(tmp_path):
    blob = {"type": "doc", "content": [
        {"type": "heading", "attrs": {"level": 3},
         "content": [{"type": "text", "text": "New nodes"}]},
        {"type": "bulletList", "content": [
            {"type": "listItem", "content": [
                {"type": "paragraph", "content": [
                    {"type": "text", "text": "Added the threshold node."}]}]}]},
    ]}
    client = make_client([chat_response(VALID_JSON)], tmp_path)
    items = client.draft_blob(version="1.72.0", blob_doc=blob)
    assert items == [VALID_ITEM]
    sent = client._transport.calls[0]["json_body"]["messages"]
    assert "1.72.0" in sent[-1]["content"]


def test_timeout_is_configurable_and_retried(tmp_path, monkeypatch):
    """4.0.0's morphology group timed out three times at the hardcoded
    180s; the timeout is now env-tunable so a stubborn group can get a
    longer window."""
    monkeypatch.setenv("LLM_TIMEOUT_SECONDS", "600")
    client = make_client([
        (504, {"error": "gateway timeout"}),
        chat_response(VALID_JSON),
    ], tmp_path)
    items = client.draft_group(version="4.0.0", group={"key": "k", "units": []})
    assert items == [VALID_ITEM]
    # both attempts carried the configured timeout
    assert [c["timeout"] for c in client._transport.calls] == [600.0, 600.0]


def test_null_gateway_content_is_a_shape_error_not_a_crash(tmp_path):
    """Final review minor 7: choices[0].message.content may legitimately
    be None (structurally valid) - that is a shape error (fail-closed,
    per-group skip), not an AttributeError that kills the run."""
    client = make_client([chat_response(None)], tmp_path)
    with pytest.raises(LlmError) as excinfo:
        client.draft_group(version="5.3.0", group={"key": "k", "units": []})
    assert "shape" in str(excinfo.value)


def test_429_retry_sleeps_before_retrying(tmp_path, monkeypatch):
    """Final review minor 6: an immediate 429 retry usually fails again -
    sleep before the transient retry."""
    sleeps = []
    monkeypatch.setattr("release.changelog_llm.time.sleep", sleeps.append)
    client = make_client([
        (429, {"error": "slow down"}),
        chat_response(VALID_JSON),
    ], tmp_path)
    items = client.draft_group(version="5.3.0", group={"key": "k", "units": []})
    assert items == [VALID_ITEM]
    assert sleeps, "the 429 retry must back off"


def test_singular_item_class_is_normalized_not_rejected(tmp_path):
    """Three pending groups lost their items to the singular 'bugfix'
    (2026-12-07): fold the singular form onto the plural enum value
    before validating; anything else still fails closed."""
    singular = dict(VALID_ITEM, item_class="bugfix")
    client = make_client([chat_response(json.dumps([singular]))], tmp_path)
    items = client.draft_group(version=None, group={"key": "pending-1241",
                                                    "units": []})
    assert items[0]["item_class"] == "bugfixes"

    bogus = dict(VALID_ITEM, item_class="refactor")
    client = make_client([chat_response(json.dumps([bogus]))], tmp_path)
    with pytest.raises(LlmError):
        client.draft_group(version=None, group={"key": "k", "units": []})
