"""LLM drafting client for the changelog housekeeping (#1440).

stdlib-only (the CI base image has no PyYAML; cipublish.py precedent).
Asks the institute's OpenAI-compatible endpoint to draft changelog items
and fails closed: malformed, incomplete or class-violating output raises
LlmError and the caller skips the group (never blocks the run, never
caches garbage). Validated decisions are persisted once per input digest
(pi.py record convention), so a retry never re-drafts and a prompt or
model change naturally invalidates old decisions.
"""

import hashlib
import json
import os
import sys
import time
from pathlib import Path

from release.gitlab import urllib_transport
from release.units import ReleaseError


class LlmError(ReleaseError):
    """Raised when drafting fails or produces unusable output."""


ALLOWED_CLASSES = ("highlights", "features", "improvements", "minors", "bugfixes")
TRANSIENT_STATUSES = (429, 500, 502, 503, 504)
PROMPT_VERSION = 1

_SYSTEM_PROMPT = (
    "You draft user-facing changelog entries for JIPipe, an image analysis "
    "workflow application for biologists and image analysts. You answer with "
    "STRICT JSON only: an array of item objects, each with exactly the keys "
    "item_class (one of: highlights, features, improvements, minors, "
    "bugfixes), title (3-120 chars, imperative, no version numbers), "
    "summary (1-2 sentences, max 280 chars), content_paragraphs (array of "
    "1-6 plain-text paragraphs, no markdown syntax), content_bullets "
    "(optional array of plain-text strings). Class meanings: highlights are "
    "the flagship changes worth showing on a card; features add new "
    "functionality; improvements enhance existing functionality; minors are "
    "small internal or cosmetic changes; bugfixes fix defects. Write for "
    "users, not developers: explain what a user can now do, avoid commit "
    "jargon, PR numbers and file paths."
)


def _now():
    return time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime())


def _strip_fences(text):
    text = text.strip()
    if text.startswith("```"):
        lines = text.splitlines()
        lines = lines[1:]
        while lines and not lines[-1].strip():
            lines.pop()
        if lines and lines[-1].strip().startswith("```"):
            lines.pop()
        text = "\n".join(lines).strip()
    return text


def _normalize_class(item_class):
    """The model sometimes answers the SINGULAR form of a class
    (3 pending groups lost their items to 'bugfix' on 2026-12-07):
    fold it onto the plural enum value before validating. Anything else
    passes through and fails closed as before."""
    if isinstance(item_class, str):
        return {"bugfix": "bugfixes", "feature": "features",
                "improvement": "improvements", "minor": "minors",
                "highlight": "highlights"}.get(item_class, item_class)
    return item_class


def _validate_items(raw):
    """Validate the parsed JSON array; returns normalized items.

    Fails closed: any violation raises LlmError for the WHOLE call (no
    partial results - a half-drafted group is worse than a skipped one).
    """
    if not isinstance(raw, list):
        raise LlmError("draft output must be a JSON array")
    if not raw:
        # an empty array is a valid verdict: the group's units are purely
        # internal and nothing is worth a user-facing entry
        return []
    items = []
    for index, entry in enumerate(raw):
        if not isinstance(entry, dict):
            raise LlmError(f"item {index} is not an object")
        entry = dict(entry)
        entry["item_class"] = _normalize_class(entry.get("item_class"))
        item_class = entry.get("item_class")
        if item_class not in ALLOWED_CLASSES:
            raise LlmError(f"item {index}: unknown item_class {item_class!r}")
        title = entry.get("title")
        if not isinstance(title, str) or not 3 <= len(title.strip()) <= 120:
            raise LlmError(f"item {index}: title out of range: {title!r}")
        summary = entry.get("summary")
        if not isinstance(summary, str) or not 1 <= len(summary.strip()) <= 280:
            raise LlmError(f"item {index}: summary out of range: {summary!r}")
        paragraphs = entry.get("content_paragraphs")
        if (
            not isinstance(paragraphs, list)
            or not 1 <= len(paragraphs) <= 6
            or not all(isinstance(p, str) and p.strip() and len(p) <= 4000
                       for p in paragraphs)
        ):
            raise LlmError(f"item {index}: content_paragraphs invalid")
        bullets = entry.get("content_bullets", [])
        if bullets is None:
            bullets = []
        if not isinstance(bullets, list) or len(bullets) > 20 or not all(
            isinstance(b, str) and b.strip() for b in bullets
        ):
            raise LlmError(f"item {index}: content_bullets invalid")
        items.append({
            "item_class": item_class,
            "title": title.strip(),
            "summary": summary.strip(),
            "content_paragraphs": [p.strip() for p in paragraphs],
            "content_bullets": [b.strip() for b in bullets],
        })
    return items


class ChangelogLlmClient:
    """OpenAI-compatible chat client with a digest-keyed decision store."""

    def __init__(self, base_url=None, api_key=None, model=None,
                 transport=None, decision_store=None):
        self.base_url = (base_url or os.environ.get("LLM_BASE_URL") or "").rstrip("/")
        self.api_key = api_key or os.environ.get("LLM_API_KEY")
        self.model = model or os.environ.get("LLM_MODEL")
        if not self.base_url or not self.api_key or not self.model:
            raise LlmError(
                "LLM_BASE_URL / LLM_API_KEY / LLM_MODEL missing: refusing to "
                "build a client that cannot authenticate"
            )
        self._transport = transport or urllib_transport
        self._decision_store = Path(decision_store) if decision_store else None

    def _digest(self, kind, payload):
        canonical = json.dumps(
            {
                "schema_version": 1,
                "prompt_version": PROMPT_VERSION,
                "model": self.model,
                "kind": kind,
                "payload": payload,
            },
            sort_keys=True, separators=(",", ":"),
        )
        return hashlib.sha256(canonical.encode("utf-8")).hexdigest()

    def _cached(self, digest):
        if self._decision_store is None:
            return None
        path = self._decision_store / f"{digest}.json"
        if not path.is_file():
            return None
        try:
            record = json.loads(path.read_text())
        except ValueError as error:
            # a torn record is a cache miss, not a run blocker: re-draft
            # and overwrite it atomically
            print(f"[warn] ignoring malformed decision record {path.name}: "
                  f"{error}", file=sys.stderr)
            return None
        if record.get("schema_version") != 1:
            print(f"[warn] ignoring decision record {path.name}: unsupported "
                  "schema", file=sys.stderr)
            return None
        if record.get("input_digest") != digest:
            print(f"[warn] ignoring decision record {path.name}: digest "
                  "mismatch", file=sys.stderr)
            return None
        return record["decision"]

    def _store(self, digest, decision, url):
        if self._decision_store is None:
            return
        self._decision_store.mkdir(parents=True, exist_ok=True)
        record = {
            "schema_version": 1,
            "decision": decision,
            "input_digest": digest,
            "command": {"url": url, "model": self.model},
            "recorded_at": _now(),
        }
        path = self._decision_store / f"{digest}.json"
        # atomic write: an interrupted background run must never leave a
        # torn record behind (which _cached would then refuse forever)
        tmp = path.with_suffix(".json.tmp")
        tmp.write_text(json.dumps(record, indent=2, sort_keys=True) + "\n")
        os.replace(tmp, path)

    def _chat(self, user_content):
        url = self.base_url + "/chat/completions"
        body = {
            "model": self.model,
            "temperature": 0,
            "messages": [
                {"role": "system", "content": _SYSTEM_PROMPT},
                {"role": "user", "content": user_content},
            ],
        }
        attempts = 0
        timeout = float(os.environ.get("LLM_TIMEOUT_SECONDS", "180"))
        while True:
            attempts += 1
            try:
                status, _, payload = self._transport(
                    "POST", url,
                    {"Authorization": "Bearer " + self.api_key}, None, timeout,
                    json_body=body,
                )
            except (ConnectionError, TimeoutError) as error:
                # transient transport failure (a gateway read can time out
                # on long drafts, batch finding 4.0.0): one retry after a
                # short backoff, then fail closed
                if attempts < 2:
                    time.sleep(2)
                    continue
                raise LlmError(f"chat completion transport failure: {error}") from error
            if status in TRANSIENT_STATUSES and attempts < 2:
                # an immediate 429 retry usually fails again - back off
                time.sleep(2)
                continue
            if status != 200:
                detail = json.dumps(payload)[:300] if payload is not None else "no body"
                raise LlmError(f"chat completion failed with HTTP {status}: {detail}")
            try:
                content = payload["choices"][0]["message"]["content"]
            except (KeyError, IndexError, TypeError) as error:
                raise LlmError(f"unexpected chat response shape: {payload!r}") from error
            if not isinstance(content, str):
                # content may legitimately be null (structurally valid):
                # a shape error skips the group, an AttributeError would
                # kill the run (final review minor 7)
                raise LlmError(f"unexpected chat response shape: {payload!r}")
            try:
                raw = json.loads(_strip_fences(content))
            except ValueError as error:
                raise LlmError(f"draft output is not JSON: {content[:200]!r}") from error
            return _validate_items(raw)

    def _draft(self, kind, payload, user_content):
        digest = self._digest(kind, payload)
        cached = self._cached(digest)
        if cached is not None:
            return cached
        items = self._chat(user_content)
        self._store(digest, items, self.base_url + "/chat/completions")
        return items

    def draft_group(self, *, version, group):
        """Draft items for one work-item group; validated items only."""
        payload = {
            "version": version,
            "group_key": group.get("key"),
            "issue_iids": group.get("issue_iids") or [],
            "mr_iids": group.get("mr_iids") or [],
            "units": [
                {
                    "sha": unit.get("sha"),
                    "kind": unit.get("kind"),
                    "subject": unit.get("subject"),
                    "body": (unit.get("body") or "")[:4000],
                }
                for unit in group.get("units") or []
            ],
        }
        user_content = (
            f"Target stable version: {version or '(pending, not yet released)'}\n"
            f"Work item group {group.get('key')} "
            f"(issues {payload['issue_iids']}, MRs {payload['mr_iids']}).\n"
            "The units below were merged for this work item. Draft the "
            "changelog items describing this work item's user-visible "
            "changes as a JSON array of item objects. If a unit is purely "
            "internal and not worth a user-facing entry, omit it.\n\n"
            "Merged units:\n" + json.dumps(payload["units"], indent=1)
        )
        return self._draft("group", payload, user_content)

    def draft_blob(self, *, version, blob_doc):
        """Draft items by restructuring an existing rich-text changelog."""
        payload = {"version": version, "blob": blob_doc}
        user_content = (
            f"Stable version: {version}\n"
            "Below is the existing hand-written rich-text changelog for this "
            "version (TipTap document JSON). Restructure it into the JSON "
            "array of item objects: map section headings to item classes "
            "(e.g. 'New nodes' to features or highlights, bug sections to "
            "bugfixes), turn list entries into items, and carry over ALL "
            "factual content. Keep the original wording where possible.\n\n"
            "Blob document:\n" + json.dumps(blob_doc)[:60000]
        )
        return self._draft("blob", payload, user_content)
