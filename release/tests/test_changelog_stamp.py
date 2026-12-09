"""Tests for the changelog stamp and release-entry machinery (#1442)."""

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


import json

from release.tests.conftest import commit_file, run_git, repo_factory  # noqa: F401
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
    (repo / ".releases" / "promotions").mkdir(parents=True)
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


from release.changelog import download_entry, first_paragraph_text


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
        "os": "windows", "name": "JIPipe-6.1.0-Installer-Win64.exe",
        "url": base + "JIPipe-6.1.0-Installer-Win64.exe"}
    assert download_entry(base + "JIPipe-6.1.0-Prepackaged-macOS.zip")["os"] == "macos"
    assert download_entry(base + "JIPipe-6.1.0-Prepackaged-Linux64.tar.gz")["os"] == "linux"
    assert download_entry(base + "JIPipe-6.1.0.zip")["os"] == "misc"
    assert download_entry(base + "jipipe-launcher-1.2.3.exe") is None


from release.changelog import release_entry

SNAPSHOT = {"id": "snap", "data": {"enabled": True, "version": "6.1",
                                   "content": {"type": "doc", "content": [
                                       {"type": "paragraph", "content": [
                                           {"type": "text", "text": "Cellpose 5 intro"}]}]}}}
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
        "content": {"type": "doc", "content": []}, "downloads": []}}], snapshot=SNAPSHOT)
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


def test_release_entry_dry_run_touches_nothing():
    cms = FakeCms(snapshot=SNAPSHOT)
    result = release_entry(cms, version="6.1.0", release_date="2026-12-09", download_urls=[])
    assert result["action"] == "created"
    assert cms.releases == []


def test_release_entry_draft_rerun_replaces():
    cms = FakeCms(releases=[{"id": "r1", "status": "Draft", "data": {
        "version": "6.1.0", "content": {"type": "doc", "content": []}}}], snapshot=SNAPSHOT)
    result = release_entry(cms, version="6.1.0", release_date="2026-12-09",
                           download_urls=[URL + "JIPipe-6.1.0-Installer-Win64.exe"], apply=True)
    assert result["action"] == "updated"
    assert cms.releases[0]["status"] == "Published"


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
    run_git(repo, "update-ref", "refs/remotes/origin/stable", baseline)
    head = commit_file(repo, "w.txt", "w", "new work")
    assert pending_baseline(str(repo)) == baseline
    assert pending_baseline(str(repo), head=head) == baseline
    assert pending_baseline(str(repo), ref="stable") == baseline
