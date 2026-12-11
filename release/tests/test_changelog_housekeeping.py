"""Tests for the changelog housekeeping engine (work item #1440, task 4).

Real git fixtures (repo_factory idiom), fake CMS and fake LLM - the API
layers are mocked, git is real, per the test policy.
"""

import json

import pytest

from release.changelog import (
    SLUG_PATTERN,
    import_range,
    kebab,
    plan_source,
    publish_version,
    slug_for,
    wrap_tiptap,
)
from release.changelog_llm import LlmError
from release.tests.conftest import FakeMrProvider, commit_file, run_git
from release.units import ReleaseError

WORK_ITEM_BASE = "https://asb-git.hki-jena.de/RGerst/jipipe/-/work_items"
COMMIT_BASE = "https://asb-git.hki-jena.de/RGerst/jipipe/-/commit"


# ----------------------------------------------------------------- fakes


class FakeCms:
    """In-memory stand-in with the client surface the engine uses."""

    def __init__(self, releases=None, items=None, snapshot=None):
        self.releases = releases or []
        self.items = dict(items or {})  # slug -> {"id", "status", "data"}
        self.snapshot = snapshot
        self.next_id = 1
        self.created = []
        self.updated = []
        self.published = []
        self.uploads = []

    def _store(self, slug):
        return self.items.setdefault(
            slug, {"id": f"id-{self.next_id}", "status": "Draft", "data": {}}
        )

    def find_by_slug(self, schema, slug):
        item = self.items.get(slug)
        if not item:
            return None
        # full item shape, like the real client (the upsert reads the
        # stored featured-image from data)
        return {"id": item["id"], "status": item["status"],
                "data": dict(item["data"])}

    def create_draft(self, schema, data):
        # changelog-item payloads always carry a slug (the idempotency
        # key); release items key on the version field and have none
        slug = data.get("slug") or f"{schema}-{self.next_id}"
        assert slug not in self.items, "client would have caught duplicates"
        item = self._store(slug)
        self.next_id += 1
        item["data"] = dict(data)
        if schema == "release":
            # release-schema content lives in the releases store, like
            # every release lookup on this fake
            self.releases.append(item)
        self.created.append(dict(data))
        return {"id": item["id"], "status": "Draft"}

    def update(self, schema, item_id, data):
        for item in list(self.items.values()) + list(self.releases):
            if item["id"] == item_id:
                item["data"] = dict(data)
                self.updated.append(dict(data))
                return {"id": item_id}
        raise AssertionError(f"update of unknown id {item_id}")

    def publish(self, schema, item_id):
        for item in list(self.items.values()) + list(self.releases):
            if item["id"] == item_id:
                item["status"] = "Published"
                self.published.append(item_id)
                return
        raise AssertionError(f"publish of unknown id {item_id}")

    def list_by_slug_prefix(self, schema, prefix):
        return [
            {"id": item["id"], "status": item["status"], "data": item["data"],
             "slug": slug}
            for slug, item in self.items.items() if slug.startswith(prefix)
        ]

    def get_release_items(self):
        return self.releases

    def get_release_item(self, version):
        for release in self.releases:
            if release["data"].get("version") == version:
                return release
        return None

    def get_snapshot_item(self):
        return self.snapshot

    def upload_asset(self, file_path, file_name):
        self.uploads.append(str(file_path))
        return f"asset-{len(self.uploads)}"

    def find_release_item_any_status(self, version):
        for release in self.releases:
            if release["data"].get("version") == version:
                return release
        return None


class FakeLlm:
    def __init__(self, items=None, garbage_keys=()):
        self.items = items or []
        self.garbage_keys = set(garbage_keys)
        self.group_calls = []
        self.blob_calls = []

    def draft_group(self, *, version, group):
        self.group_calls.append(group["key"])
        if group["key"] in self.garbage_keys:
            raise LlmError("simulated garbage")
        return [dict(item) for item in self.items]

    def draft_blob(self, *, version, blob_doc):
        self.blob_calls.append(version)
        return [dict(item) for item in self.items]


VALID_DRAFT = {
    "item_class": "features",
    "title": "Add the threshold node",
    "summary": "A new threshold node is available.",
    "content_paragraphs": ["Users can now threshold images."],
    "content_bullets": [],
}


# ------------------------------------------------------------- unit bits


def test_kebab_is_slug_pattern_safe():
    assert kebab("Add ROI table export (CSV)!") == "add-roi-table-export-csv"
    assert kebab("  Mehrere   Worte  ") == "mehrere-worte"
    assert kebab("!!!") == "item"
    # truncation must not leave a trailing dash (review of the smoke run:
    # two 1.74.0 items were skipped for exactly this)
    long_title = ("Add dedicated spot detector with expression based "
                  "filtering options")
    slug = kebab(long_title)
    assert len(slug) <= 60 and not slug.endswith("-")
    assert SLUG_PATTERN.match(slug)


def test_wrap_tiptap_round_trips_and_shapes():
    doc = wrap_tiptap(["First paragraph."], ["bullet one", "bullet two"])
    assert json.loads(json.dumps(doc)) == doc
    assert doc["type"] == "doc"
    assert doc["content"][0]["type"] == "paragraph"
    assert doc["content"][0]["content"][0]["text"] == "First paragraph."
    bullet_list = doc["content"][1]
    assert bullet_list["type"] == "bulletList"
    assert [i["content"][0]["content"][0]["text"]
            for i in bullet_list["content"]] == ["bullet one", "bullet two"]


def test_slug_for_pending_and_versioned():
    assert slug_for(None, "pending-101", "Add the threshold node") == (
        "pending-101-add-the-threshold-node")
    assert slug_for("5.3.0", "pending-101", "Add the threshold node") == (
        "5-3-0-add-the-threshold-node")


# --------------------------------------------------------------- fixtures


def build_issue_history(repo):
    """baseline; two units for issue 101; one MR-only unit. Returns SHAs."""
    baseline = commit_file(repo, "base.txt", "base", "baseline")
    first = commit_file(repo, "a1.txt", "a1", "work one\n\nIssue: #101")
    second = commit_file(repo, "a2.txt", "a2", "work two\n\nIssue: #101")
    run_git(repo, "checkout", "-q", "-b", "side")
    side = commit_file(repo, "s1.txt", "s1", "side work")
    run_git(repo, "checkout", "-q", "master")
    run_git(repo, "merge", "--no-ff", "-q", "-m", "Merge branch 'side'", "side")
    merge = run_git(repo, "rev-parse", "HEAD")
    return baseline, [first, second, merge]


# ------------------------------------------------------------ import_range


def make_attributed_engine(repo, shas):
    provider = FakeMrProvider({shas[2]: [
        {"iid": 55, "target_branch": "master", "state": "merged",
         "description": "see #102"}],
    })
    return provider


def test_import_range_creates_items_with_provenance(repo_factory):
    repo = repo_factory()
    baseline, shas = build_issue_history(repo)
    cms = FakeCms()
    llm = FakeLlm(items=[VALID_DRAFT])

    result = import_range(
        repo, cms, llm, version="1.72.0", baseline=baseline,
        head=shas[-1], mr_provider=make_attributed_engine(repo, shas),
        apply=True,
    )

    # three groups: issue 101 (two units), MR 55 (issue 102 via description),
    # and none left over - the merge carries the issue from its description
    assert sorted(llm.group_calls) == ["pending-101", "pending-mr55"]
    assert len(cms.created) == 2
    by_slug = {item["slug"]: item for item in cms.created}
    issue_item = by_slug["1-72-0-add-the-threshold-node"]
    assert issue_item["version"] == "1.72.0"
    assert issue_item["class"] == "features"
    assert issue_item["source-shas"] == f"{shas[0]} {shas[1]}"
    assert issue_item["work-item-url"] == f"{WORK_ITEM_BASE}/101"
    assert issue_item["commit-url"] == f"{COMMIT_BASE}/{shas[0]}"
    assert issue_item["content"]["type"] == "doc"
    assert "order" in issue_item


def test_import_range_rerun_updates_not_duplicates(repo_factory):
    repo = repo_factory()
    baseline, shas = build_issue_history(repo)
    cms = FakeCms()
    llm = FakeLlm(items=[VALID_DRAFT])
    kwargs = dict(
        version="1.72.0", baseline=baseline, head=shas[-1],
        mr_provider=make_attributed_engine(repo, shas),
    )
    import_range(repo, cms, llm, apply=True, **kwargs)
    assert len(cms.created) == 2
    import_range(repo, cms, llm, apply=True, **kwargs)
    assert len(cms.created) == 2, "re-run must never duplicate"
    assert len(cms.updated) == 2


def test_import_range_pending_omits_version_field(repo_factory):
    repo = repo_factory()
    baseline, shas = build_issue_history(repo)
    cms = FakeCms()
    llm = FakeLlm(items=[VALID_DRAFT])
    import_range(
        repo, cms, llm, version=None, baseline=baseline, head=shas[-1],
        mr_provider=make_attributed_engine(repo, shas), apply=True,
    )
    for item in cms.created:
        assert "version" not in item, "pending items must omit version, never ''"
        assert item["slug"].startswith("pending-")


def test_import_range_llm_failure_skips_group_continues(repo_factory):
    repo = repo_factory()
    baseline, shas = build_issue_history(repo)
    cms = FakeCms()
    llm = FakeLlm(items=[VALID_DRAFT], garbage_keys={"pending-101"})
    result = import_range(
        repo, cms, llm, version="1.72.0", baseline=baseline, head=shas[-1],
        mr_provider=make_attributed_engine(repo, shas), apply=True,
    )
    assert [item["slug"] for item in cms.created] == [
        "1-72-0-add-the-threshold-node"]
    assert result["skipped"] and "pending-101" in result["skipped"][0][0]


def test_import_range_refuses_non_ancestor_baseline(repo_factory):
    repo = repo_factory()
    baseline, shas = build_issue_history(repo)
    # a genuinely unrelated commit: its own orphan branch
    run_git(repo, "checkout", "-q", "--orphan", "unrelated")
    run_git(repo, "rm", "-rq", "--force", ".")
    unrelated = commit_file(repo, "u.txt", "u", "unrelated root")
    run_git(repo, "checkout", "-q", "master")
    cms = FakeCms()
    with pytest.raises(ReleaseError):
        import_range(
            repo, cms, FakeLlm(), version="1.72.0",
            baseline=unrelated, head=shas[-1],
            mr_provider=make_attributed_engine(repo, shas), apply=True,
        )


def test_slug_collision_within_run_disambiguates(repo_factory):
    repo = repo_factory()
    baseline, shas = build_issue_history(repo)
    cms = FakeCms()
    # both groups draft the same title -> same kebab; slugs must not collide
    llm = FakeLlm(items=[VALID_DRAFT])
    result = import_range(
        repo, cms, llm, version="1.72.0", baseline=baseline, head=shas[-1],
        mr_provider=make_attributed_engine(repo, shas), apply=True,
    )
    slugs = [item["slug"] for item in cms.created]
    assert len(slugs) == len(set(slugs)), "duplicate slugs within a run"


# ------------------------------------------------------------- curated


def test_import_range_curated_preserves_image_nodes(repo_factory):
    repo = repo_factory()
    baseline, shas = build_issue_history(repo)
    image_node = {
        "type": "image", "attrs": {
            "src": "https://asb.hki-jena.de/cms/api/assets/jipipe-website/x/screenshot.png",
            "alt": "", "title": None,
        },
    }
    blob_doc = {"type": "doc", "content": [
        {"type": "paragraph", "content": [
            {"type": "text", "text": "JIPipe 1.72.0 is out!"}]},
        image_node,
        {"type": "heading", "attrs": {"level": 3}, "content": [
            {"type": "text", "text": "New nodes"}]},
    ]}
    cms = FakeCms(releases=[
        {"id": "r1", "data": {"version": "1.72.0", "content": blob_doc}},
    ])
    llm = FakeLlm(items=[VALID_DRAFT])
    import_range(
        repo, cms, llm, version="1.72.0", baseline=baseline, head=shas[-1],
        mr_provider=make_attributed_engine(repo, shas), curated="highlights",
        apply=True,
    )
    curated = [item for item in cms.created if item["slug"] == "1-72-0-highlights"]
    assert len(curated) == 1
    content = curated[0]["content"]
    images = [node for node in content["content"] if node["type"] == "image"]
    assert len(images) == 1 and images[0] == image_node, "verbatim copy"
    assert curated[0]["class"] == "highlights"
    assert curated[0]["version"] == "1.72.0"


def test_curated_collects_screenshots_from_all_sections(repo_factory):
    """First-batch finding: the screenshots live inside the release
    sections, not the intro - the curated item must collect them from the
    whole blob and use the first one as the card cover."""
    from release.changelog import _import_curated

    def image(src):
        return {"type": "image", "attrs": {"src": src, "alt": "", "title": None}}

    blob_doc = {"type": "doc", "content": [
        {"type": "paragraph", "content": [
            {"type": "text", "text": "JIPipe 4.0.0 is out!"}]},
        {"type": "heading", "attrs": {"level": 3}, "content": [
            {"type": "text", "text": "New interface"}]},
        image("https://asb.hki-jena.de/cms/api/assets/jipipe-website/"
              "11111111-2222-3333-4444-555555555555/dock.png"),
        image("https://asb.hki-jena.de/cms/api/assets/jipipe-website/"
              "66666666-7777-8888-9999-aaaaaaaaaaaa/table.png"),
        image("https://asb.hki-jena.de/cms/api/assets/jipipe-website/"
              "11111111-2222-3333-4444-555555555555/dock.png"),  # duplicate
    ]}
    cms = FakeCms(releases=[
        {"id": "r1", "data": {"version": "4.0.0", "content": blob_doc}},
    ])
    created, updated = _import_curated(
        cms=cms, version="4.0.0", used_slugs=set(), order_counter=[0],
        apply=True)
    assert created == 1
    item = cms.created[0]
    content_images = [n for n in item["content"]["content"]
                      if n["type"] == "image"]
    assert len(content_images) == 2, "deduplicated by src, verbatim"
    assert item["featured-image"] == ["11111111-2222-3333-4444-555555555555"]
    assert item["summary"].startswith("JIPipe 4.0.0 is out!")


# --------------------------------------------------------------- publish


def test_publish_version_guard_only_touches_own_drafts():
    cms = FakeCms()
    for slug in ("1-72-0-one", "1-72-0-two", "unrelated-slug", "1-73-0-x"):
        cms._store(slug)
    cms.items["1-72-0-two"]["status"] = "Published"
    result = publish_version(cms, version="1.72.0", apply=True)
    assert cms.published == [cms.items["1-72-0-one"]["id"]]
    assert result["published"] == 1


def test_publish_pending_uses_pending_prefix():
    cms = FakeCms()
    for slug in ("pending-101-x", "5-3-0-y"):
        cms._store(slug)
    publish_version(cms, version=None, apply=True)
    assert len(cms.published) == 1


# ------------------------------------------------------------ plan_source


def test_plan_source_maps_tags_and_flags_missing(repo_factory):
    repo = repo_factory()
    baseline = commit_file(repo, "base.txt", "base", "baseline")
    w1 = commit_file(repo, "w1.txt", "w1", "shared work one")
    w2 = commit_file(repo, "w2.txt", "w2", "shared work two")
    # the real topology (verified against the GitHub tags): each release is
    # tagged one maven-release-plugin bump commit off the mainline, so the
    # previous tag is NOT an ancestor of the next - the range must anchor
    # at the merge-base, which excludes exactly the bump commit
    bump = commit_file(repo, "pom.xml", "1.72.0",
                       "[maven-release-plugin] prepare release pom-jipipe-1.72.0")
    run_git(repo, "tag", "pom-jipipe-1.72.0", bump)
    run_git(repo, "checkout", "-q", "-b", "release-1.73", w2)
    w3 = commit_file(repo, "w3.txt", "w3", "release work three")
    w4 = commit_file(repo, "w4.txt", "w4", "release work four")
    run_git(repo, "tag", "pom-jipipe-1.73.0", w4)
    cms = FakeCms(releases=[
        {"id": "r2", "data": {"version": "1.73.0"}},
        {"id": "r1", "data": {"version": "1.72.0"}},
        {"id": "r9", "data": {"version": "9.9.9"}},
    ])
    rows = plan_source(repo, cms, head=w4)
    by_version = {row["version"]: row for row in rows if row["version"]}
    assert by_version["1.72.0"]["tag"] == "pom-jipipe-1.72.0"
    assert by_version["1.72.0"]["baseline"] is None
    assert by_version["1.73.0"]["baseline"] == "pom-jipipe-1.72.0"
    # the merge-base anchors the range at the shared state before the bump
    assert by_version["1.73.0"]["baseline_ok"] is True
    assert by_version["1.73.0"]["range_base"] == w2
    assert by_version["1.73.0"]["unit_count"] == 2
    assert by_version["9.9.9"]["tag_found"] is False
    recovery = [row for row in rows if row["version"] is None]
    assert recovery and recovery[0]["baseline"] == "pom-jipipe-1.73.0"
    assert recovery[0]["range_base"] == w4
    assert recovery[0]["unit_count"] == 0


# ----------------------------------------------- review-finding contracts


class RecordingLlm(FakeLlm):
    """Captures the unit payloads the engine hands to the LLM."""

    def __init__(self, items=None):
        super().__init__(items=items)
        self.groups = []

    def draft_group(self, *, version, group):
        self.groups.append(group)
        return super().draft_group(version=version, group=group)


def test_engine_hands_dict_units_with_commit_body_to_llm(repo_factory):
    repo = repo_factory()
    baseline = commit_file(repo, "b.txt", "b", "baseline")
    head = commit_file(repo, "a.txt", "a",
                       "Add threshold\n\nLonger rationale line.\nIssue: #101")
    cms = FakeCms()
    llm = RecordingLlm(items=[VALID_DRAFT])
    import_range(repo, cms, llm, version=None, baseline=baseline, head=head,
                 mr_provider=lambda sha: [], apply=True)
    units = llm.groups[0]["units"]
    assert isinstance(units[0], dict), "LLM client needs plain dicts"
    assert units[0]["sha"] == head
    assert units[0]["subject"] == "Add threshold"
    assert "Longer rationale line." in units[0]["body"]
    assert units[0]["kind"]


def test_import_blob_creates_items_without_provenance(repo_factory):
    from release.changelog import import_blob

    blob = {"type": "doc", "content": [
        {"type": "heading", "attrs": {"level": 3},
         "content": [{"type": "text", "text": "New nodes"}]}]}
    cms = FakeCms(releases=[{"id": "r1", "data": {
        "version": "1.72.0", "content": blob}}])
    llm = FakeLlm(items=[VALID_DRAFT])
    result = import_blob(cms, llm, version="1.72.0", apply=True)
    assert result["created"] == 1
    item = cms.created[0]
    assert item["slug"] == "1-72-0-add-the-threshold-node"
    assert "commit-url" not in item and "source-shas" not in item
    import_blob(cms, llm, version="1.72.0", apply=True)
    assert len(cms.created) == 1, "blob import must be idempotent"


def test_invalid_payload_is_skipped_not_sent():
    from release.changelog import _upsert_group_items

    cms = FakeCms()
    unit = {"sha": "a" * 40, "kind": "direct", "subject": "s", "body": ""}
    group = {"key": "pending-1", "issue_iids": [], "mr_iids": [],
             "units": [unit]}
    good = dict(VALID_DRAFT, title="Valid title here")
    bad = dict(VALID_DRAFT, item_class="not-a-class")
    created, updated, skipped = _upsert_group_items(
        cms=cms, items=[bad, good], version="5.3.0", group=group,
        used_slugs=set(), order_counter=[0], apply=True,
    )
    assert skipped == 1 and created == 1
    assert [item["slug"] for item in cms.created] == ["5-3-0-valid-title-here"]


def test_validator_rejects_dotted_slugs():
    from release.changelog import _validate_payload

    problems = _validate_payload({"title": "t", "slug": "5.3.0-x",
                                  "class": "features"})
    assert problems and "slug" in problems[0]


def test_pending_alias_updates_existing_item_when_title_drifts():
    from release.changelog import _upsert

    cms = FakeCms()
    cms._store("pending-101-old-title")  # from an earlier run
    unit = {"sha": "a" * 40, "kind": "direct", "subject": "s", "body": ""}
    data = {"title": "New title", "slug": "pending-101-new-title",
            "class": "features", "source-shas": unit["sha"]}
    item, action = _upsert(cms, data, alias_prefix="pending-101-")
    assert action == "updated"
    assert item["id"] == cms.items["pending-101-old-title"]["id"]
    assert "pending-101-new-title" not in cms.items
    assert cms.items["pending-101-old-title"]["data"]["title"] == "New title"


def test_cli_versioned_import_defaults_head_to_the_release_tag(repo_factory, monkeypatch, capsys):
    """Review finding I4: `import-range --version X` without --head must
    never walk merge-base..HEAD; it anchors at the release tag."""
    from release import changelog as module

    repo = repo_factory()
    baseline = commit_file(repo, "b.txt", "b", "baseline")
    tagged = commit_file(repo, "t.txt", "t", "release work\n\nIssue: #7")
    run_git(repo, "tag", "pom-jipipe-1.72.0", tagged)
    later = commit_file(repo, "l.txt", "l", "much later work")

    seen = {}

    class CapturingLlm(FakeLlm):
        def draft_group(self, *, version, group):
            seen.setdefault("groups", []).append(group)
            return []

    monkeypatch.setenv("SQUIDEX_CLIENT_ID", "x")
    monkeypatch.setenv("SQUIDEX_CLIENT_SECRET", "y")
    import release.changelog_cms as cms_module
    monkeypatch.setattr(cms_module, "SquidexCmsClient", lambda: FakeCms())
    monkeypatch.setattr(module, "_llm_client", lambda: CapturingLlm())
    monkeypatch.setattr(module, "_mr_provider", lambda: (lambda sha: []))

    exit_code = module.main([
        "import-range", "--repo", str(repo), "--version", "1.72.0",
        "--baseline", baseline, "--curated", "none",
    ])
    assert exit_code == 0
    unit_shas = {unit["sha"] for group in seen["groups"]
                 for unit in group["units"]}
    assert tagged in unit_shas, "the tagged release commit is in range"
    assert later not in unit_shas, "later master work must not be drafted"

    # missing tag: refuses instead of walking the wrong range
    exit_code = module.main([
        "import-range", "--repo", str(repo), "--version", "9.9.9",
        "--baseline", baseline,
    ])
    assert exit_code == 2
    assert "not found" in capsys.readouterr().err


def test_report_sample_survives_empty_paragraph_nodes(repo_factory, tmp_path):
    """Review N1: the Squidex UI produces "content": [] paragraph nodes on
    human edits; the approval-gate report must not crash on them."""
    from release.changelog import write_report

    cms = FakeCms(releases=[{"id": "r1", "data": {"version": "1.72.0"}}])
    item = cms._store("1-72-0-x")
    item["data"] = {
        "title": "Edited in the CMS", "slug": "1-72-0-x",
        "class": "features", "status": "Draft",
        "content": {"type": "doc", "content": [
            {"type": "paragraph", "content": []},
            {"type": "paragraph", "content": [
                {"type": "text", "text": "Real text after an empty one."}]},
        ]},
    }
    out = write_report(cms, tmp_path / "report")
    text = (tmp_path / "report" / "1-72-0.md").read_text()
    assert "Real text after an empty one." in text
    assert "items: 1" in text


def test_skip_log_latest_record_wins_in_report(tmp_path, monkeypatch):
    """A dry-run skip that a later apply resolved must not show at the
    approval gate (review minor 3)."""
    import json as jsonlib
    from release.changelog import write_report

    log = tmp_path / "skips.jsonl"
    monkeypatch.setenv("JIPIPE_CHANGELOG_SKIP_LOG", str(log))
    records = [
        {"at": "t1", "mode": "dry-run", "version": "1.72.0",
         "group": "g1", "reason": "transient garbage"},
        {"at": "t2", "mode": "apply", "version": "1.72.0",
         "group": "g1", "reason": None},
    ]
    log.write_text("".join(jsonlib.dumps(r) + "\n" for r in records))

    cms = FakeCms(releases=[{"id": "r1", "data": {"version": "1.72.0"}}])
    out = write_report(cms, tmp_path / "report")
    text = (tmp_path / "report" / "1-72-0.md").read_text()
    assert "skipped groups" not in text, "resolved skip must not surface"


def test_mr_provider_tolerates_gitlab_unknown_commits():
    """GitLab does not know every historical commit the GitHub mirror has
    (the maven-release-plugin bump commits were never pushed): a 404 must
    mean 'unattributed', while server errors stay fail-closed."""
    from release.changelog import tolerant_mr_provider
    from release.gitlab import GitLabError

    def not_found(sha):
        raise GitLabError(
            f"GET repository/commits/{sha}/merge_requests failed with "
            "status 404: 404 Commit Not Found after 1 attempt")

    def broken(sha):
        raise GitLabError("GET ... failed with status 500: down")

    assert tolerant_mr_provider(not_found)("abc") == []
    with pytest.raises(GitLabError):
        tolerant_mr_provider(broken)("abc")


def test_release_range_base_handles_off_chain_merge_base(repo_factory):
    """The merge-base of two release tags can sit on a merged side line,
    off the head chain (1.78.0/1.80.0/5.2.0 batch failures): the range
    base must be the chain boundary, and importing from it must pass
    units.py's first-parent invariant."""
    from release.changelog import release_range_base

    repo = repo_factory()
    baseline = commit_file(repo, "b.txt", "b", "baseline")
    w1 = commit_file(repo, "w1.txt", "w1", "shared work one")
    run_git(repo, "checkout", "-q", "-b", "side", w1)
    f1 = commit_file(repo, "f1.txt", "f1", "side work")
    run_git(repo, "tag", "pom-jipipe-1.72.0", f1)  # tagged on the side line
    run_git(repo, "checkout", "-q", "master")
    w2 = commit_file(repo, "w2.txt", "w2", "mainline work two")
    run_git(repo, "merge", "--no-ff", "-q", "-m", "Merge branch 'side'", "side")
    merge = run_git(repo, "rev-parse", "HEAD")
    w3 = commit_file(repo, "w3.txt", "w3", "mainline work three")

    # merge-base(f1, w3) = f1, which is NOT on w3's first-parent chain
    boundary = release_range_base(repo, "pom-jipipe-1.72.0", w3)
    assert boundary == w1, "the chain boundary, not the off-chain merge-base"

    cms = FakeCms()
    import_range(repo, cms, FakeLlm(items=[VALID_DRAFT]), version="1.73.0",
                 baseline=boundary, head=w3,
                 mr_provider=lambda sha: [], apply=True)
    assert len(cms.created) >= 1, "the range enumerates without ReleaseError"


def test_list_by_slug_prefix_surfaces_slug_at_top_level():
    from release.changelog_cms import SquidexCmsClient

    class PageTransport:
        def __init__(self):
            self.calls = []
            self.api_calls = 0

        def __call__(self, method, url, headers, params, timeout,
                     json_body=None, form_body=None):
            if "connect/token" in url:
                return 200, {}, {"access_token": "t", "expires_in": 3600}
            self.calls.append(dict(params or {}))
            if len(self.calls) == 1:
                return 200, {}, {"total": 3, "items": [
                    {"id": "i1", "status": "Draft",
                     "data": {"slug": "pending-1-a"}},
                    {"id": "i2", "status": "Draft",
                     "data": {"slug": "pending-1-b"}},
                ]}
            return 200, {}, {"total": 3, "items": [
                {"id": "i3", "status": "Draft",
                 "data": {"slug": "pending-1-c"}},
            ]}

    client = SquidexCmsClient(base_url="https://cms.example",
                              app="jipipe-website", client_id="c",
                              client_secret="s", transport=PageTransport())
    items = client.list_by_slug_prefix("changelog-item", "pending-1-",
                                       page_size=2)
    assert [i["slug"] for i in items] == ["pending-1-a", "pending-1-b",
                                          "pending-1-c"]
    assert client._transport.calls[0]["$orderby"] == "id desc"
    assert client._transport.calls[1]["$skip"] == "2"


def test_pending_curated_imports_from_snapshot_singleton(repo_factory):
    """Task 9 gap: pending (version=None) curated highlights come from the
    snapshot singleton - the volvox blob IS the in-progress next-release
    changelog. The slug keeps the pending- prefix, the version field stays
    omitted (it is stamped later), and first-volvox-version rides along
    like on every other pending item."""
    from release.changelog import import_range

    def image(src):
        return {"type": "image", "attrs": {"src": src, "alt": "",
                                           "title": None}}

    blob_doc = {"type": "doc", "content": [
        {"type": "paragraph", "content": [
            {"type": "text",
             "text": "The next JIPipe release brings the volvox workflow."}]},
        {"type": "heading", "attrs": {"level": 3}, "content": [
            {"type": "text", "text": "New algorithms"}]},
        image("https://asb.hki-jena.de/cms/api/assets/jipipe-website/"
              "aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee/volvox.png"),
    ]}
    cms = FakeCms(
        releases=[{"id": "r1", "data": {
            "version": "5.3.0",
            "content": {"type": "doc", "content": []}}}],
        snapshot={"id": "snap", "data": {"version": "6.0.0",
                                         "content": blob_doc}},
    )
    repo = repo_factory()
    baseline = commit_file(repo, "base.txt", "base", "baseline")
    head = commit_file(repo, "w.txt", "w", "work\n\nIssue: #701")

    result = import_range(
        repo, cms, FakeLlm(items=[VALID_DRAFT]), version=None,
        baseline=baseline, head=head, mr_provider=lambda sha: [],
        curated="highlights", first_volvox_version="6.0.0", apply=True)

    curated = [c for c in cms.created if c["slug"] == "pending-highlights"]
    assert len(curated) == 1, f"expected the pending curated item: {result}"
    item = curated[0]
    assert item["class"] == "highlights"
    assert item["title"] == "Highlights of JIPipe 6.0.0"
    assert "version" not in item, "pending items omit version"
    assert item["first-volvox-version"] == "6.0.0"
    images = [n for n in item["content"]["content"] if n["type"] == "image"]
    assert len(images) == 1, "snapshot blob screenshots survive"
    assert item["featured-image"] == ["aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee"]
    assert item["summary"].startswith("The next JIPipe release")


def test_reimport_preserves_featured_image_on_update():
    """Regression (curated sweep): --apply updates replaced item data
    wholesale, wiping the generic covers attach-covers had set. The
    update path must preserve an existing featured-image unless the new
    payload carries an explicit one (a curated screenshot cover wins)."""
    from release.changelog import _upsert

    cms = FakeCms()
    first = {
        "title": "Add the threshold node", "slug": "5-3-0-threshold",
        "class": "features", "content": wrap_tiptap(["Users can threshold."]),
        "order": 0, "version": "5.3.0",
    }
    _upsert(cms, first)
    # attach-covers effect: the cover lands on the stored item afterwards
    cms.items["5-3-0-threshold"]["data"]["featured-image"] = ["cover-id"]

    _, action = _upsert(cms, dict(first, summary="re-drafted"))
    assert action == "updated"
    assert cms.items["5-3-0-threshold"]["data"]["featured-image"] == \
        ["cover-id"], "cover must survive the re-import"

    # an explicit new featured-image wins (curated screenshot covers)
    _upsert(cms, dict(first, **{"featured-image": ["screenshot-id"]}))
    assert cms.items["5-3-0-threshold"]["data"]["featured-image"] == \
        ["screenshot-id"]


def test_versioned_redraft_title_drift_updates_under_old_slug(repo_factory):
    """Final review I1: a versioned re-draft whose title drifted must
    update the existing item under its immutable slug (resolved via the
    group's source-shas), not orphan it next to a duplicate that the
    guarded publish would then take."""
    from release.changelog import import_range

    repo = repo_factory()
    baseline = commit_file(repo, "base.txt", "base", "baseline")
    sha = commit_file(repo, "a.txt", "a", "work one\n\nIssue: #901")

    cms = FakeCms()
    old = cms._store(f"5-3-0-old-name")
    old["data"] = {
        "title": "Old name", "slug": "5-3-0-old-name", "class": "features",
        "version": "5.3.0", "source-shas": sha,
    }
    drifted = dict(VALID_DRAFT, title="Completely new name")
    result = import_range(
        repo, cms, FakeLlm(items=[drifted]), version="5.3.0",
        baseline=baseline, head=sha, mr_provider=lambda s: [],
        curated="none", apply=True)

    assert result["created"] == 0, f"must not orphan: {result}"
    assert result["updated"] == 1
    assert old["data"]["title"] == "Completely new name"
    assert old["data"]["slug"] == "5-3-0-old-name", "slug is immutable"
    assert old["data"]["source-shas"] == sha


def test_versioned_slug_owned_by_other_group_is_not_stomped(repo_factory):
    """Final review I1: when the drafted slug belongs to an item with
    DIFFERENT provenance, the run must not overwrite that item's data;
    the group resolves via its own shas or lands on a fresh slug."""
    from release.changelog import import_range

    repo = repo_factory()
    baseline = commit_file(repo, "base.txt", "base", "baseline")
    sha = commit_file(repo, "a.txt", "a", "work one\n\nIssue: #901")

    cms = FakeCms()
    foreign = cms._store("5-3-0-shared-name")
    foreign["data"] = {
        "title": "Shared name", "slug": "5-3-0-shared-name",
        "class": "bugfixes", "version": "5.3.0",
        "source-shas": "0000000000000000000000000000000000000000",
    }
    result = import_range(
        repo, cms, FakeLlm(items=[dict(VALID_DRAFT, title="Shared Name")]),
        version="5.3.0", baseline=baseline, head=sha,
        mr_provider=lambda s: [], curated="none", apply=True)
    assert foreign["data"]["class"] == "bugfixes", "foreign item untouched"
    assert foreign["data"]["title"] == "Shared name"
    assert foreign["data"]["source-shas"] == \
        "0000000000000000000000000000000000000000"
    assert result["created"] == 1, f"the group landed on a fresh slug: {result}"


def test_publish_allows_same_group_siblings_but_refuses_cross_groups():
    """Final review I1 backstop, corrected against real data: one work
    item may legitimately be drafted into SEVERAL items sharing the same
    source shas (4.0.0 has 16 such groups) - that is never a conflict.
    A sha claimed by items with DIFFERENT sha sets is one."""
    from release.changelog import publish_version

    cms = FakeCms()
    # same full sha-set: siblings of one group - publishable
    for slug in ("5-3-0-alpha", "5-3-0-beta"):
        item = cms._store(slug)
        item["data"] = {"title": slug, "slug": slug, "class": "features",
                        "version": "5.3.0", "source-shas": "aaa bbb"}
    result = publish_version(cms, version="5.3.0", apply=True)
    assert result["conflicts"] == []
    assert result["published"] == 2

    # one shared sha but different sets: two groups claim one unit
    cms2 = FakeCms()
    for slug, shas in (("5-3-0-one", "aaa ccc"), ("5-3-0-two", "aaa ddd")):
        item = cms2._store(slug)
        item["data"] = {"title": slug, "slug": slug, "class": "features",
                        "version": "5.3.0", "source-shas": shas}
    result = publish_version(cms2, version="5.3.0", apply=True)
    assert result["published"] == 0
    assert result["conflicts"], "the cross-group overlap must be refused"
    assert cms2.published == []


def test_sibling_group_redraft_updates_by_slug_then_order():
    """A multi-item group re-drafted with drifted titles must update its
    OWN siblings: exact slug first, then by order; it must not mint
    duplicates next to them."""
    from release.changelog import _upsert

    cms = FakeCms()
    shas = "aaa bbb"
    for index, slug in enumerate(("5-3-0-first", "5-3-0-second")):
        item = cms._store(slug)
        item["data"] = {"title": slug, "slug": slug, "class": "features",
                        "version": "5.3.0", "source-shas": shas,
                        "order": index}
    sha_index = {shas: [
        {"id": cms.items["5-3-0-first"]["id"], "slug": "5-3-0-first",
         "status": "Draft", "data": dict(cms.items["5-3-0-first"]["data"])},
        {"id": cms.items["5-3-0-second"]["id"], "slug": "5-3-0-second",
         "status": "Draft", "data": dict(cms.items["5-3-0-second"]["data"])},
    ]}

    # title drift on the first sibling: resolves by order to the first
    _, action = _upsert(
        cms, {"title": "First, retitled", "slug": "5-3-0-first-retitled",
              "class": "features", "content": wrap_tiptap(["x"]),
              "order": 0, "version": "5.3.0", "source-shas": shas},
        sha_index=sha_index)
    assert action == "updated"
    assert cms.items["5-3-0-first"]["data"]["title"] == "First, retitled"
    assert len(cms.created) == 0, "no duplicate minted"


def test_report_survives_null_content_field(tmp_path_factory):
    """Final review minor 1: a raw-API-seeded item can carry
    content: null; the report must not crash (same class as N1)."""
    from release.changelog import write_report

    cms = FakeCms(releases=[{"id": "r1", "data": {"version": "1.72.0"}}])
    item = cms._store("1-72-0-hand-added")
    item["data"] = {"title": "Hand added", "slug": "1-72-0-hand-added",
                    "class": "features", "content": None}
    out = write_report(cms, tmp_path_factory.mktemp("report-null"))
    text = (out / "1-72-0.md").read_text()
    assert "Hand added" in text


def test_blob_images_keep_document_order():
    """Final review minor 4: nested images must come out in document
    order, not last-subtree-first."""
    from release.changelog import _blob_images

    def image(src):
        return {"type": "image", "attrs": {"src": src}}

    doc = {"type": "doc", "content": [
        {"type": "blockquote", "content": [image("first"), image("second")]},
        {"type": "blockquote", "content": [image("third")]},
    ]}
    srcs = [n["attrs"]["src"] for n in _blob_images(doc)]
    assert srcs == ["first", "second", "third"]


def test_upsert_skips_archived_matches():
    # the Squidex workflow refuses updates at status Archived (live
    # finding, first pending import 2026-12-10): an archived match must
    # be left alone instead of aborting the whole run
    cms = FakeCms(items={
        "pending-highlights": {"id": "i1", "status": "Archived", "data": {
            "title": "Old highlights", "slug": "pending-highlights",
            "class": "highlights"}},
    })
    from release.changelog import _upsert
    item, action = _upsert(cms, {
        "title": "Highlights of the next release", "slug": "pending-highlights",
        "class": "highlights", "content": {"type": "doc", "content": []},
    })
    assert action == "skipped-archived"
    assert cms.created == [] and cms.updated == []
