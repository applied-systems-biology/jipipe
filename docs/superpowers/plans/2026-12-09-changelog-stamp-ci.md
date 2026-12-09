# Changelog stamp + release-entry CI Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Land #1442's automation: stamp + publish pending changelog items on stable publication, create the Squidex `release` item, draft pending items nightly, fix the PNG upload bug and the last #1372 title literal.

**Architecture:** Two new `release/changelog.py` subcommands (`stamp`, `release-entry`) built on the existing `SquidexCmsClient` and the promotion ledger, a schedule-only CI job (`changelog_pending`) reusing `import-range --pending`, and a stamp step appended to `publish_stable`.

**Tech Stack:** Python 3 stdlib (release/), pytest (release/tests/), GitLab CI YAML, one-line Java edit.

**Spec:** `docs/superpowers/specs/2026-12-09-changelog-stamp-ci-design.md` (this repo); payload/semantics authority: jipipe-cms-website `docs/superpowers/specs/2026-12-06-changelog-and-version-archive-design.md` section 2.

## Global Constraints

- `release/` code stays stdlib-only; tests may use pytest and `yaml` (guard with `pytest.importorskip`).
- Every mutating subcommand dry-runs unless `--apply`.
- Slugs are never rewritten: stamped items keep their `pending-` slugs; pending payloads keep `version` omitted (never `""`).
- Changelog failures never block artifact publishing: the nightly job is `allow_failure: true`; the stamp step is the last step of `publish_stable` and is idempotent under retry.
- Registration/stable string-literal and no-em-dash rules of the repo apply; no Swing tests (the title fix is verified by eye).
- Branch `1442-changelog-stamp-ci` cut from master; MR carries exactly one label `semver::nobump`, milestone "Release strategy redesign", description linking #1442.
- Test command everywhere: `python3 -m pytest release/tests -q` (full suite) or the single file variant.

## Review Focus

- Two pending items claim the same source sha with different sha sets: the whole stamp is refused, nothing is half-stamped. Pinned by `test_stamp_refuses_sha_conflicts` (Task 4).
- A partially promoted item (some shas outside the ledger) and an item with no `source-shas` stay pending. Pinned by `test_stamp_partitions_by_containment` (Task 4).
- A re-run after a successful stamp is a no-op (no duplicate updates, no re-publish). Pinned by `test_stamp_idempotent_rerun` (Task 4).
- Hand-edited content on an already-published release entry is never stomped by a re-run (only CI-owned fields refresh). Pinned by `test_release_entry_published_rerun_only_touches_ci_fields` (Task 6).
- A non-SVG asset (PNG screenshot) uploads with the correct Content-Type. Pinned by `test_content_type_for_extension` (Task 2).

---

### Task 1: Branch and committed docs

**Files:**
- Create: `docs/superpowers/specs/2026-12-09-changelog-stamp-ci-design.md` (already written, uncommitted)
- Create: `docs/superpowers/plans/2026-12-09-changelog-stamp-ci.md` (this file)

- [ ] **Step 1: Cut the branch from master**

```bash
git -C /fastdata/src/jipipe-2 checkout master && git -C /fastdata/src/jipipe-2 pull --ff-only origin master
git -C /fastdata/src/jipipe-2 checkout -b 1442-changelog-stamp-ci
```

- [ ] **Step 2: Commit the design doc and this plan**

```bash
git -C /fastdata/src/jipipe-2 add docs/superpowers/specs/2026-12-09-changelog-stamp-ci-design.md docs/superpowers/plans/2026-12-09-changelog-stamp-ci.md
git -C /fastdata/src/jipipe-2 commit -m "docs(#1442): design and plan for the changelog stamp CI"
```

### Task 2: Content-Type by extension (`changelog_cms.py`)

**Files:**
- Modify: `release/changelog_cms.py` (module level, near `odata_string`; and `upload_asset` line ~290)
- Test: `release/tests/test_changelog_cms.py`

**Interfaces:**
- Produces: `content_type_for(file_name: str) -> str` - extension map `.png`->`image/png`, `.jpg`/`.jpeg`->`image/jpeg`, `.svg`->`image/svg+xml`, `.gif`->`image/gif`, `.webp`->`image/webp`, default `application/octet-stream`.

- [ ] **Step 1: Write the failing test** in `release/tests/test_changelog_cms.py`

```python
from release.changelog_cms import content_type_for

def test_content_type_for_extension():
    assert content_type_for("cover.png") == "image/png"
    assert content_type_for("shot.PNG") == "image/png"
    assert content_type_for("photo.jpeg") == "image/jpeg"
    assert content_type_for("icon.svg") == "image/svg+xml"
    assert content_type_for("anim.gif") == "image/gif"
    assert content_type_for("page.webp") == "image/webp"
    assert content_type_for("data.bin") == "application/octet-stream"
    assert content_type_for("noext") == "application/octet-stream"
```

- [ ] **Step 2: Run it to verify it fails:** `python3 -m pytest release/tests/test_changelog_cms.py::test_content_type_for_extension -q` - expected: ImportError.
- [ ] **Step 3: Implement `content_type_for`** (case-insensitive `os.path.splitext` suffix lookup) and change the multipart part in `upload_asset` from the hardcoded `b"Content-Type: image/svg+xml\r\n\r\n"` to `f"Content-Type: {content_type_for(file_name)}\r\n\r\n".encode("utf-8")`.
- [ ] **Step 4: Run the file's tests:** `python3 -m pytest release/tests/test_changelog_cms.py -q` - expected: PASS (existing upload_asset tests keep passing).
- [ ] **Step 5: Commit:** `git add -A && git commit -m "fix(#1442): derive the Squidex asset Content-Type from the file extension"`

### Task 3: Extract `source_sha_conflicts` (`changelog.py`)

**Files:**
- Modify: `release/changelog.py` (`publish_version`, lines ~590-640)
- Test: `release/tests/test_changelog_stamp.py` (new file, imports `FakeCms` from `test_changelog_housekeeping`)

**Interfaces:**
- Produces: `source_sha_conflicts(items: list[dict]) -> list[dict]` - each conflict `{"sha": str, "slugs": [slug_a, slug_b]}`; a sha claimed by items with *different* full `source-shas` values is a conflict (identical sets sharing one item group are legitimate).
- Consumes: nothing new; `publish_version` is refactored to call it (behavior-preserving).

- [ ] **Step 1: Write the failing test** in `release/tests/test_changelog_stamp.py`

```python
from release.changelog import source_sha_conflicts

def _item(slug, shas, status="Draft", version=None):
    data = {"source-shas": " ".join(shas)} if shas else {}
    if version:
        data["version"] = version
    return {"id": f"id-{slug}", "slug": slug, "status": status, "data": data}

def test_source_sha_conflicts_detects_cross_item_claims():
    items = [_item("pending-a-1", ["a", "b"]), _item("pending-b-1", ["b", "c"])]
    conflicts = source_sha_conflicts(items)
    assert [c["sha"] for c in conflicts] == ["b"]
    assert set(conflicts[0]["slugs"]) == {"pending-a-1", "pending-b-1"}

def test_source_sha_conflicts_allows_shared_group_sets():
    items = [_item("pending-a-1", ["a", "b"]), _item("pending-a-2", ["a", "b"])]
    assert source_sha_conflicts(items) == []
```

- [ ] **Step 2: Run to verify it fails:** `python3 -m pytest release/tests/test_changelog_stamp.py -q` - expected: ImportError.
- [ ] **Step 3: Implement** by moving the scan loop out of `publish_version` verbatim into `source_sha_conflicts(items)`; `publish_version` calls it and keeps its existing error printing and return shape.
- [ ] **Step 4: Run both files:** `python3 -m pytest release/tests/test_changelog_stamp.py release/tests/test_changelog_housekeeping.py -q` - expected: PASS.
- [ ] **Step 5: Commit:** `git commit -am "refactor(#1442): extract the source-sha conflict scan"`

### Task 4: `stamp_pending` (`changelog.py`)

**Files:**
- Modify: `release/changelog.py` (new function after `publish_version`)
- Test: `release/tests/test_changelog_stamp.py`

**Interfaces:**
- Consumes: `IntegrationLedger.load_from_git(repo, ref)` (`release/ledger.py`) -> `.promoted_source_shas: set`; `cms.list_by_slug_prefix("changelog-item", "pending-")`; `cms.update(schema, id, data)`; `cms.publish(schema, id)`; `ALLOWED_CLASSES` from `release.changelog_llm` (rank order highlights, features, improvements, minors, bugfixes); `source_sha_conflicts`.
- Produces: `stamp_pending(cms, *, version: str, repo=".", ledger_ref="HEAD", apply=False) -> dict` with keys `stamped` (slugs), `stayed_pending` (slugs), `conflicts`. Dispatch maps non-empty `conflicts` to exit 1.

Algorithm: candidates = prefix `pending-` matches with `status == "Draft"` and no `data.version`; an item is stampable iff it has a non-empty `source-shas` whose full sha set is a subset of the promoted set (empty `source-shas` never stamps); refuse everything on any conflict; otherwise sort stampable by `(ALLOWED_CLASSES.index(class), existing order or 0, slug)`, then per item with `--apply`: `data = dict(item["data"])`, set `data["version"] = version`, `data["order"] = index`, `cms.update("changelog-item", item["id"], data)`, `cms.publish(...)` (slug untouched). Dry-run prints the partition and touches nothing.

- [ ] **Step 1: Write the failing tests**

```python
import json
from pathlib import Path

import pytest

from release.tests.conftest import commit_file, run_git
from release.tests.test_changelog_housekeeping import FakeCms
from release.changelog import stamp_pending


def _ledger_json(plan_id, shas):
    return {
        "schema_version": 1, "plan_id": plan_id, "baseline_sha": "0" * 40,
        "master_sha": "0" * 40, "stable_base_sha": "0" * 40,
        "milestone_ids": ["9"],
        "changes": [
            {"source_sha": sha, "kind": "merge", "mainline": True,
             "mr_iid": 1, "milestone_ids": ["9"], "promotion_commit_sha": "0" * 40}
            for sha in shas
        ],
    }


def _repo_with_ledger(repo_factory, shas):
    repo = repo_factory()
    commit_file(repo, "base.txt", "base", "baseline")
    commit_file(repo, ".releases/promotions/plan-1.json",
                json.dumps(_ledger_json("plan-1", shas)), "promotion")
    return repo


def _cms_with_pending():
    return FakeCms(items={
        "pending-1-full": {"id": "i1", "status": "Draft", "data": {
            "title": "Full", "slug": "pending-1-full", "class": "features",
            "order": 7, "source-shas": "a"}},
        "pending-2-partial": {"id": "i2", "status": "Draft", "data": {
            "title": "Partial", "slug": "pending-2-partial", "class": "bugfixes",
            "order": 3, "source-shas": "a b"}},
        "pending-3-noshas": {"id": "i3", "status": "Draft", "data": {
            "title": "NoShas", "slug": "pending-3-noshas", "class": "minors",
            "order": 1}},
        "pending-4-done": {"id": "i4", "status": "Published", "data": {
            "title": "Done", "slug": "pending-4-done", "class": "minors",
            "order": 0, "version": "6.0.0", "source-shas": "a"}},
    })


def test_stamp_partitions_by_containment(repo_factory):
    repo = _repo_with_ledger(repo_factory, ["a"])
    cms = _cms_with_pending()
    result = stamp_pending(cms, version="6.1.0", repo=repo, apply=True)
    assert result["stamped"] == ["pending-1-full"]
    assert set(result["stayed_pending"]) == {"pending-2-partial", "pending-3-noshas"}
    updated = cms.items["pending-1-full"]
    assert updated["data"]["version"] == "6.1.0"
    assert updated["data"]["order"] == 0
    assert updated["data"]["slug"] == "pending-1-full"  # slug never rewritten
    assert updated["status"] == "Published"             # stamp publishes


def test_stamp_assigns_deterministic_order(repo_factory):
    repo = _repo_with_ledger(repo_factory, ["a", "b"])
    cms = FakeCms(items={
        "pending-9-bugfix": {"id": "i9", "status": "Draft", "data": {
            "title": "B", "slug": "pending-9-bugfix", "class": "bugfixes",
            "order": 0, "source-shas": "b"}},
        "pending-8-highlight": {"id": "i8", "status": "Draft", "data": {
            "title": "H", "slug": "pending-8-highlight", "class": "highlights",
            "order": 5, "source-shas": "a"}},
    })
    result = stamp_pending(cms, version="6.1.0", repo=repo, apply=True)
    assert result["stamped"] == ["pending-8-highlight", "pending-9-bugfix"]
    assert cms.items["pending-8-highlight"]["data"]["order"] == 0
    assert cms.items["pending-9-bugfix"]["data"]["order"] == 1


def test_stamp_dry_run_by_default(repo_factory):
    repo = _repo_with_ledger(repo_factory, ["a"])
    cms = _cms_with_pending()
    result = stamp_pending(cms, version="6.1.0", repo=repo)
    assert result["stamped"] == ["pending-1-full"]
    assert cms.updated == [] and cms.published == []


def test_stamp_idempotent_rerun(repo_factory):
    repo = _repo_with_ledger(repo_factory, ["a"])
    cms = _cms_with_pending()
    stamp_pending(cms, version="6.1.0", repo=repo, apply=True)
    before = (cms.updated, cms.published)
    result = stamp_pending(cms, version="6.1.0", repo=repo, apply=True)
    assert result["stamped"] == []
    assert (cms.updated, cms.published) == before


def test_stamp_refuses_sha_conflicts(repo_factory):
    repo = _repo_with_ledger(repo_factory, ["a", "b", "c"])
    cms = FakeCms(items={
        "pending-1-x": {"id": "i1", "status": "Draft", "data": {
            "title": "X", "slug": "pending-1-x", "class": "features",
            "source-shas": "a b"}},
        "pending-2-y": {"id": "i2", "status": "Draft", "data": {
            "title": "Y", "slug": "pending-2-y", "class": "features",
            "source-shas": "b c"}},
    })
    result = stamp_pending(cms, version="6.1.0", repo=repo, apply=True)
    assert [c["sha"] for c in result["conflicts"]] == ["b"]
    assert cms.updated == [] and cms.published == []
```

- [ ] **Step 2: Run to verify it fails:** `python3 -m pytest release/tests/test_changelog_stamp.py -q` - expected: ImportError (`stamp_pending`).
- [ ] **Step 3: Implement `stamp_pending`** per the algorithm above.
- [ ] **Step 4: Run to verify it passes:** `python3 -m pytest release/tests/test_changelog_stamp.py -q`.
- [ ] **Step 5: Commit:** `git commit -am "feat(#1442): stamp_pending - ledger-contained pending items, stamped and published"`

### Task 5: Release-entry pure helpers (`changelog.py`)

**Files:**
- Modify: `release/changelog.py`
- Test: `release/tests/test_changelog_stamp.py`

**Interfaces:**
- Produces:
  - `first_paragraph_text(doc: dict | None) -> str` - `_node_text` of `doc["content"][0]`; `""` for None/empty.
  - `download_entry(url: str) -> dict | None` - `{"os": ..., "name": <basename>, "url": url}`; os by name substring: `Win64`->`windows`, `macOS`->`macos`, `Linux64`->`linux`, else `misc`; `None` for launcher-named assets (name starts with `jipipe-launcher` or `Launcher`, case-insensitive).

- [ ] **Step 1: Write the failing tests**

```python
from release.changelog import first_paragraph_text, download_entry

def test_first_paragraph_text():
    doc = {"type": "doc", "content": [
        {"type": "paragraph", "content": [
            {"type": "text", "text": "Hello "},
            {"type": "text", "text": "world"}]},
        {"type": "paragraph", "content": [{"type": "text", "text": "Second"}]}]}
    assert first_paragraph_text(doc) == "Hello world"
    assert first_paragraph_text({"type": "doc", "content": []}) == ""
    assert first_paragraph_text(None) == ""

def test_download_entry_maps_os():
    base = "https://github.com/applied-systems-biology/jipipe/releases/download/6.1.0/"
    assert download_entry(base + "JIPipe-6.1.0-Installer-Win64.exe") == {
        "os": "windows", "name": "JIPipe-6.1.0-Installer-Win64.exe", "url": base + "JIPipe-6.1.0-Installer-Win64.exe"}
    assert download_entry(base + "JIPipe-6.1.0-Prepackaged-macOS.zip")["os"] == "macos"
    assert download_entry(base + "JIPipe-6.1.0-Prepackaged-Linux64.tar.gz")["os"] == "linux"
    assert download_entry(base + "JIPipe-6.1.0.zip")["os"] == "misc"
    assert download_entry(base + "jipipe-launcher-1.2.3.exe") is None
```

- [ ] **Step 2: Run to verify it fails:** `python3 -m pytest release/tests/test_changelog_stamp.py -q`.
- [ ] **Step 3: Implement both helpers** (`first_paragraph_text` reuses the existing `_node_text`).
- [ ] **Step 4: Run to verify it passes:** `python3 -m pytest release/tests/test_changelog_stamp.py -q`.
- [ ] **Step 5: Commit:** `git commit -am "feat(#1442): release-entry payload helpers"`

### Task 6: `release_entry` (`changelog.py`) + `find_release_item_any_status`

**Files:**
- Modify: `release/changelog_cms.py` (new client method near `get_release_item`)
- Modify: `release/changelog.py`
- Modify: `release/tests/test_changelog_housekeeping.py` (extend `FakeCms`)
- Test: `release/tests/test_changelog_stamp.py`

**Interfaces:**
- Consumes: `first_paragraph_text`, `download_entry`, `wrap_tiptap([])` as the empty TipTap doc, snapshot via `cms.get_snapshot_item()`.
- Produces:
  - `SquidexCmsClient.find_release_item_any_status(version: str) -> dict | None` - `_list("release", odata_filter=f"data/version/iv eq {odata_string(version)}", top=1, unpublished=True)`.
  - `release_entry(cms, *, version: str, release_date: str, download_urls: list[str], apply=False) -> dict` with keys `slug`, `action` in `{"created", "updated", "updated-ci-fields", "unchanged"}`.

Ownership rule (spec): create -> full payload (content = snapshot `content` verbatim, or `wrap_tiptap([])` when the snapshot is missing/empty; summary = `first_paragraph_text(content)`; `release-date` = `f"{release_date}T00:00:00Z"`; `downloads` = `[e for e in map(download_entry, urls) if e]`; `launcherVersion` = None) then `cms.publish("release", id)`. Existing Draft (a failed run's own draft) -> same full replace + publish. Existing Published -> PUT only `version`, `release-date`, `downloads` (never content/summary); `action` `updated-ci-fields`, or `unchanged` when date and downloads already match; never re-publish (already live). Slug on create: `kebab(version)` (e.g. `6-1-0`). Dry-run prints and touches nothing.

- [ ] **Step 1: Extend `FakeCms`** in `test_changelog_housekeeping.py`:

```python
    def find_release_item_any_status(self, version):
        for release in self.releases:
            if release["data"].get("version") == version:
                return release
        return None
```

- [ ] **Step 2: Write the failing tests**

```python
from release.changelog import release_entry
from release.changelog_cms import wrap_tiptap  # adjust import site if wrap_tiptap lives in changelog

SNAPSHOT = {"id": "snap", "data": {"enabled": True, "version": "6.1",
                                   "content": {"type": "doc", "content": [
                                       {"type": "paragraph", "content": [
                                           {"type": "text", "text": "Cellpose 5 intro"}]}]}}
URL = "https://github.com/applied-systems-biology/jipipe/releases/download/6.1.0/"

def test_release_entry_creates_from_snapshot():
    cms = FakeCms(snapshot=SNAPSHOT)
    result = release_entry(cms, version="6.1.0", release_date="2026-12-09",
                           download_urls=[URL + "JIPipe-6.1.0-Installer-Win64.exe"], apply=True)
    assert result["action"] == "created" and result["slug"] == "6-1-0"
    item = cms.releases[0]
    assert item["status"] == "Published"
    assert item["data"]["content"] == SNAPSHOT["data"]["content"]
    assert item["data"]["summary"] == "Cellpose 5 intro"
    assert item["data"]["release-date"] == "2026-12-09T00:00:00Z"
    assert item["data"]["downloads"] == [{"os": "windows", "name": "JIPipe-6.1.0-Installer-Win64.exe", "url": URL + "JIPipe-6.1.0-Installer-Win64.exe"}]
    assert item["data"]["launcherVersion"] is None

def test_release_entry_published_rerun_only_touches_ci_fields():
    hand = {"type": "doc", "content": [{"type": "paragraph", "content": [{"type": "text", "text": "Hand written"}]}]}
    cms = FakeCms(releases=[{"id": "r1", "status": "Published", "data": {
        "version": "6.1.0", "release-date": "2026-12-09T00:00:00Z",
        "summary": "Hand written", "content": hand,
        "downloads": [{"os": "windows", "name": "JIPipe-6.1.0-Installer-Win64.exe", "url": URL + "JIPipe-6.1.0-Installer-Win64.exe"}]}}],
        snapshot=SNAPSHOT)
    result = release_entry(cms, version="6.1.0", release_date="2026-12-09",
                           download_urls=[URL + "JIPipe-6.1.0-Installer-Win64.exe"], apply=True)
    assert result["action"] == "unchanged"
    assert cms.releases[0]["data"]["content"] == hand  # hand edit survives

def test_release_entry_published_rerun_new_asset_updates_downloads():
    cms = FakeCms(releases=[{"id": "r1", "status": "Published", "data": {
        "version": "6.1.0", "release-date": "2026-12-09T00:00:00Z", "summary": "s",
        "content": {"type": "doc", "content": []}, "downloads": []}]}, snapshot=SNAPSHOT)
    result = release_entry(cms, version="6.1.0", release_date="2026-12-09",
                           download_urls=[URL + "JIPipe-6.1.0-Installer-Win64.exe"], apply=True)
    assert result["action"] == "updated-ci-fields"
    assert len(cms.releases[0]["data"]["downloads"]) == 1

def test_release_entry_missing_snapshot_gets_empty_doc():
    cms = FakeCms(snapshot=None)
    result = release_entry(cms, version="6.1.0", release_date="2026-12-09", download_urls=[], apply=True)
    assert result["action"] == "created"
    assert cms.releases[0]["data"]["content"] == {"type": "doc", "content": []}
    assert cms.releases[0]["data"]["summary"] == ""

def test_release_entry_draft_rerun_replaces():
    cms = FakeCms(releases=[{"id": "r1", "status": "Draft", "data": {
        "version": "6.1.0", "content": {"type": "doc", "content": []}}}], snapshot=SNAPSHOT)
    result = release_entry(cms, version="6.1.0", release_date="2026-12-09",
                           download_urls=[URL + "JIPipe-6.1.0-Installer-Win64.exe"], apply=True)
    assert result["action"] == "updated"
    assert cms.releases[0]["status"] == "Published"
```

(`release_entry` uses `wrap_tiptap([])` from `release/changelog.py` as the empty doc; the tests pin its exact shape `{"type": "doc", "content": []}`.)

- [ ] **Step 3: Run to verify it fails:** `python3 -m pytest release/tests/test_changelog_stamp.py -q`.
- [ ] **Step 4: Implement** the client method and `release_entry`.
- [ ] **Step 5: Run to verify it passes:** `python3 -m pytest release/tests/test_changelog_stamp.py release/tests/test_changelog_housekeeping.py -q`.
- [ ] **Step 6: Commit:** `git commit -am "feat(#1442): release-entry subcommand engine + any-status release lookup"`

### Task 7: CLI wiring (`changelog.py`)

**Files:**
- Modify: `release/changelog.py` (`main`, plus a new `build_parser`)
- Test: `release/tests/test_changelog_stamp.py`

**Interfaces:**
- Produces:
  - `build_parser() -> argparse.ArgumentParser` - extracted verbatim from `main`'s parser construction; `main(argv=None)` calls it.
  - Subcommands: `stamp` (`--repo`, `--version` required, `--ledger-ref` default `HEAD`, `--apply`), `release-entry` (`--version` required, `--date` default today UTC `date.today().isoformat()` via `datetime.now(timezone.utc).date()`, `--download-url` action `append` default `[]`, `--apply`), `pending-baseline` (`--repo`, `--ref` default `origin/stable`, `--head` default `HEAD`).
  - `pending_baseline(repo, ref="origin/stable", head="HEAD") -> str | None` - `None` unless `_ref_exists(repo, ref)`; then `release_range_base(repo, ref, head)`. CLI prints the sha or nothing; a missing ref exits 2 with a stderr message (a broken fetch must fail visibly).
  - `main` builds `SquidexCmsClient` lazily per command (only commands that need the CMS); `stamp` exits `1` when `result["conflicts"]` is non-empty; `release-entry` exits 0.

- [ ] **Step 1: Write the failing tests**

```python
from release.changelog import build_parser, pending_baseline

def test_parser_accepts_new_subcommands():
    args = build_parser().parse_args(["release-entry", "--version", "6.1.0", "--download-url", "u1", "--download-url", "u2"])
    assert args.download_urls == ["u1", "u2"]
    assert build_parser().parse_args(["stamp", "--version", "6.1.0", "--apply"]).version == "6.1.0"
    args = build_parser().parse_args(["pending-baseline", "--repo", "."])
    assert args.ref == "origin/stable" and args.head == "HEAD"

def test_pending_baseline(repo_factory):
    repo = repo_factory()
    baseline = commit_file(repo, "base.txt", "base", "baseline")
    run_git(repo, "branch", "stable")
    head = commit_file(repo, "w.txt", "w", "new work")
    assert pending_baseline(str(repo)) == baseline
    assert pending_baseline(str(repo), head=head) == baseline
```

- [ ] **Step 2: Run to verify it fails:** `python3 -m pytest release/tests/test_changelog_stamp.py -q`.
- [ ] **Step 3: Implement** `build_parser`, the lazy client construction, the three dispatch branches (calling `stamp_pending`, `release_entry`, `pending_baseline`), and `pending_baseline`.
- [ ] **Step 4: Run the full changelog tests:** `python3 -m pytest release/tests/test_changelog_stamp.py release/tests/test_changelog_housekeeping.py release/tests/test_changelog_cms.py -q` - expected: PASS.
- [ ] **Step 5: Commit:** `git commit -am "feat(#1442): changelog CLI - stamp, release-entry, pending-baseline"`

### Task 8: CI wiring (`.gitlab-ci.yml`)

**Files:**
- Modify: `.gitlab-ci.yml`
- Test: `release/tests/test_ci_pipeline.py` (new)

**Interfaces:**
- Consumes: `python3 -m release.changelog stamp|release-entry|pending-baseline` (Task 7).
- Produces: one line added to the global `variables` block: `GIT_CLEAN_FLAGS` gains `-e .releases/` so the LLM decision cache and skip log survive between nightly runs (without it every night re-drafts the whole pending range; cache loss is safe but expensive).
- Produces: job `changelog_pending` (stage `build`, `extends: .jipipe_ci`, `allow_failure: true`, `timeout: 1h`, rules schedule-only `'$CI_PIPELINE_SOURCE == "schedule"'`); job variables `SQUIDEX_CLIENT_ID: "jipipe-website:ci-changelog"` and `JIPIPE_CHANGELOG_DECISIONS: "$CI_PROJECT_DIR/.releases/changelog-decisions"`; script: credential guard on `SQUIDEX_CLIENT_SECRET`, `LLM_BASE_URL`, `LLM_API_KEY`, `LLM_MODEL` (all three LLM variables are required, no code defaults), `git fetch --unshallow --filter=blob:none origin` (GIT_DEPTH 1 otherwise breaks the first-parent walk), `BASELINE="$(python3 -m release.changelog pending-baseline --repo "$CI_PROJECT_DIR")"` (empty -> exit 0 "nothing pending"), newest rolling version via `gh release list --repo applied-systems-biology/jipipe --limit 30 --json tagName --jq '[.[].tagName | select(test("^[0-9]+\\.[0-9]+\\.[0-9]+$"))][0]'` (empty -> omit the flag; the CLI's existing snapshot-version fallback then applies, an equivalent source of the rolling version), then `import-range --repo "$CI_PROJECT_DIR" --pending --baseline "$BASELINE" --apply` and `attach-covers --pending --apply`.
- Produces: `publish_stable` gains one final script block before the closing `echo "Done..."`: credential guard on `SQUIDEX_CLIENT_ID`/`SQUIDEX_CLIENT_SECRET`, `DOWNLOAD_ARGS` built from `$FILES` as `--download-url https://github.com/applied-systems-biology/jipipe/releases/download/${VERSION}/$(basename "$f")`, then `python3 -m release.changelog stamp --version "$VERSION" --apply` and `python3 -m release.changelog release-entry --version "$VERSION" --date "$(date -u +%F)" $DOWNLOAD_ARGS --apply`.

- [ ] **Step 1: Write the failing test** `release/tests/test_ci_pipeline.py`

```python
import pytest

yaml = pytest.importorskip("yaml")

from pathlib import Path

def _config():
    return yaml.safe_load((Path(__file__).parents[2] / ".gitlab-ci.yml").read_text())

def test_changelog_pending_job_is_schedule_only_and_non_blocking():
    job = _config()["changelog_pending"]
    assert job["rules"] == [{"if": '$CI_PIPELINE_SOURCE == "schedule"'}]
    assert job["allow_failure"] is True
    assert job["stage"] == "build"
    script = "\n".join(job["script"])
    assert "pending-baseline" in script and "import-range" in script and "attach-covers" in script

def test_publish_stable_stamps_and_creates_the_release_entry():
    script = "\n".join(_config()["publish_stable"]["script"])
    assert "release.changelog stamp --version" in script
    assert "release.changelog release-entry --version" in script
    assert script.index("release.changelog stamp") > script.index("GitLab Release")
```

- [ ] **Step 2: Run to verify it fails:** `python3 -m pytest release/tests/test_ci_pipeline.py -q` - expected: KeyError `changelog_pending`.
- [ ] **Step 3: Add the job and the publish_stable step** exactly per the interfaces above.
- [ ] **Step 4: Run to verify it passes:** `python3 -m pytest release/tests/test_ci_pipeline.py -q`.
- [ ] **Step 5: Commit:** `git commit -am "feat(#1442): changelog stamp CI - nightly pending drafts, stable stamp + release entry"`

### Task 9: Title one-liner (#1372)

**Files:**
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/plugins/artifactsmanager/JIPipeDesktopArtifactManagerUI.java:83`

- [ ] **Step 1: Change** `new JFrame("JIPipe - Artifacts")` to `new JFrame(UIUtils.getWindowTitle("Artifacts"))` (`UIUtils` is already imported).
- [ ] **Step 2: Compile:** `mvn compile -pl jipipe-core` (fall back to `mvn compile` if module deps are missing from the local repo). Expected: BUILD SUCCESS.
- [ ] **Step 3: Verify by eye later in the running app** (repo policy: no Swing tests).
- [ ] **Step 4: Commit:** `git commit -am "fix(#1372): artifacts window title via UIUtils.getWindowTitle"`

### Task 10: Full verification, push, MR

- [ ] **Step 1: Full release test suite:** `python3 -m pytest release/tests -q` - expected: all PASS.
- [ ] **Step 2: Whole-diff self-review:** `git diff origin/master...HEAD` - check every global constraint (stdlib-only, dry-run defaults, no slugs rewritten, no em/en dashes, no stray files).
- [ ] **Step 3: Push:** `git push -u origin 1442-changelog-stamp-ci`.
- [ ] **Step 4: Open the MR** targeting `master` via the GitLab tooling: title `feat(#1442): changelog stamp + release entry CI`, milestone `Release strategy redesign`, label `semver::nobump`, description linking #1442 (`Closes #1442`), noting the rollout steps (Squidex client `jipipe-website:ci-changelog`, CI variables `SQUIDEX_CLIENT_SECRET`/`LLM_API_KEY`/`LLM_BASE_URL`/`LLM_MODEL`, the nightly schedule) that only Ruman can do after merge. Confirm the `mr_gate` and `version_reconcile` jobs pass; the `semver::nobump` marker must be present exactly once.
