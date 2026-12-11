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


def _repo_with_ledger(repo_factory, shas, name="repo"):
    repo = repo_factory(name)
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
from release.changelog_cms import SquidexCmsError

import pytest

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


class _LaggingSchemaCms(FakeCms):
    """FakeCms mimicking the live release schema of the 2026-12-11
    stable publication: it predates 'launcherVersion' and rejects
    unknown payload fields the way Squidex does (HTTP 400 validation
    error naming the field)."""

    KNOWN_FIELDS = {"version", "release-date", "summary", "content",
                    "downloads"}

    def _reject_unknown(self, method, schema, data):
        unknown = sorted(set(data) - self.KNOWN_FIELDS)
        if unknown:
            details = ", ".join(f"{k}: Not a known field." for k in unknown)
            raise SquidexCmsError(
                f"{method} /api/content/jipipe-website/{schema} failed "
                f'with HTTP 400: {{"message": "Validation error", '
                f'"details": [{details}]}}')

    def create_draft(self, schema, data):
        self._reject_unknown("POST", schema, data)
        return super().create_draft(schema, data)

    def update(self, schema, item_id, data):
        self._reject_unknown("PUT", schema, data)
        return super().update(schema, item_id, data)


def test_release_entry_tolerates_cms_schema_lag_on_create():
    cms = _LaggingSchemaCms(snapshot=SNAPSHOT)
    result = release_entry(cms, version="6.1.0", release_date="2026-12-09",
                           download_urls=[URL + "JIPipe-6.1.0-Installer-Win64.exe"], apply=True)
    assert result["action"] == "created"
    item = cms.releases[0]
    assert item["status"] == "Published"  # the publish still runs
    assert "launcherVersion" not in item["data"]  # dropped, not sent
    assert item["data"]["version"] == "6.1.0"
    assert item["data"]["downloads"]  # the rest of the payload is intact


def test_release_entry_tolerates_cms_schema_lag_on_draft_replace():
    cms = _LaggingSchemaCms(snapshot=SNAPSHOT)
    # a draft left behind by the failed run of the same publication
    cms.releases.append({"id": "r-draft", "status": "Draft", "data": {
        "version": "6.1.0", "summary": "s",
        "content": {"type": "doc", "content": []},
        "downloads": [], "launcherVersion": None}})
    result = release_entry(cms, version="6.1.0", release_date="2026-12-09",
                           download_urls=[], apply=True)
    assert result["action"] == "updated"
    item = cms.releases[0]
    assert item["status"] == "Published"
    assert "launcherVersion" not in item["data"]  # replaced wholesale


def test_release_entry_propagates_non_schema_cms_errors():
    class _DownCms(FakeCms):
        def create_draft(self, schema, data):
            raise SquidexCmsError(
                "POST /api/content/jipipe-website/release failed with "
                "HTTP 500: upstream unavailable")

    cms = _DownCms(snapshot=SNAPSHOT)
    with pytest.raises(SquidexCmsError):
        release_entry(cms, version="6.1.0", release_date="2026-12-09",
                      download_urls=[], apply=True)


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
    assert "r1" in cms.published  # a PUT on Published is invisible until republished (I3)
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


def test_stamp_heals_half_stamped_item(repo_factory):
    # a crash between update and publish leaves a Draft with the version
    # set: the site never shows it and a naive retry would skip it (I1)
    repo = _repo_with_ledger(repo_factory, ["a"])
    cms = FakeCms(items={
        "pending-5-crash": {"id": "i5", "status": "Draft", "data": {
            "title": "Crash", "slug": "pending-5-crash", "class": "improvements",
            "order": 4, "version": "6.1.0", "source-shas": "a"}},
    })
    result = stamp_pending(cms, version="6.1.0", repo=repo, apply=True)
    assert result["stamped"] == ["pending-5-crash"]
    assert cms.items["pending-5-crash"]["status"] == "Published"
    assert cms.items["pending-5-crash"]["data"]["order"] == 4  # kept


def test_stamp_continues_order_after_partial_stamp(repo_factory):
    repo = _repo_with_ledger(repo_factory, ["a", "b"])
    cms = FakeCms(items={
        "pending-7-old": {"id": "i7", "status": "Published", "data": {
            "title": "Old", "slug": "pending-7-old", "class": "features",
            "order": 0, "version": "6.1.0", "source-shas": "a"}},
        "pending-8-new": {"id": "i8", "status": "Draft", "data": {
            "title": "New", "slug": "pending-8-new", "class": "bugfixes",
            "order": 9, "source-shas": "b"}},
    })
    result = stamp_pending(cms, version="6.1.0", repo=repo, apply=True)
    assert result["stamped"] == ["pending-8-new"]
    assert cms.items["pending-8-new"]["data"]["order"] == 1  # continues, not 0


def test_stamp_overlap_between_pending_drafts_fires_on_the_later_stamp(repo_factory):
    # temporal duplicate (I2), phase 1: b is containable now and Y {b}
    # stamps; X {a b} is a permanent partial and must not block it
    repo = _repo_with_ledger(repo_factory, ["b"])
    cms = FakeCms(items={
        "pending-1-x": {"id": "i1", "status": "Draft", "data": {
            "title": "X", "slug": "pending-1-x", "class": "features",
            "source-shas": "a b"}},
        "pending-2-y": {"id": "i2", "status": "Draft", "data": {
            "title": "Y", "slug": "pending-2-y", "class": "features",
            "source-shas": "b"}},
    })
    result = stamp_pending(cms, version="6.1.0", repo=repo, apply=True)
    assert result["stamped"] == ["pending-2-y"]
    assert result["conflicts"] == []
    after_phase1 = (len(cms.updated), len(cms.published))
    # phase 2: a later promotion contains a and b; stamping X into 6.2.0
    # would double-report b (already shipped via Y) - refused now
    repo2 = _repo_with_ledger(repo_factory, ["a", "b"], name="repo2")
    result = stamp_pending(cms, version="6.2.0", repo=repo2, apply=True)
    assert [c["sha"] for c in result["conflicts"]] == ["b"]
    assert result["stamped"] == []
    assert (len(cms.updated), len(cms.published)) == after_phase1


def test_attach_covers_keeps_a_concurrently_stamped_version(repo_factory, tmp_path, monkeypatch):
    # attach_covers PUTs wholesale: a concurrent stamp's version field must
    # survive, so the update merges onto the item's CURRENT data (M5)
    from release.changelog import attach_covers
    cms = FakeCms(items={
        "pending-1-x": {"id": "i1", "status": "Draft", "data": {
            "title": "X", "slug": "pending-1-x", "class": "features"}},
    })
    stale = cms.list_by_slug_prefix("changelog-item", "pending-")
    cms.items["pending-1-x"]["data"]["version"] = "6.1.0"  # concurrent stamp
    monkeypatch.setattr(cms, "list_by_slug_prefix", lambda schema, prefix: stale)
    result = attach_covers(cms, apply=True, state_path=tmp_path / "state.json")
    assert result["updated"] == 1
    assert cms.items["pending-1-x"]["data"]["version"] == "6.1.0"
    assert cms.items["pending-1-x"]["data"]["featured-image"]


def test_pending_baseline_divergent_ref_fails_closed(repo_factory):
    # a ref that shares no chain with head must fail loudly, not report
    # "nothing pending" (M6)
    from release.changelog import main
    repo = repo_factory()
    commit_file(repo, "base.txt", "base", "baseline")
    run_git(repo, "checkout", "-q", "--orphan", "unrelated")
    run_git(repo, "commit", "-q", "--allow-empty", "-m", "orphan work")
    run_git(repo, "checkout", "-q", "master")
    assert main(["pending-baseline", "--repo", str(repo), "--ref", "unrelated"]) == 2


def test_release_entry_published_rerun_keeps_hand_download_fields():
    # mirrorUrl/sha256Url are hand-added in the CMS: a CI-owned refresh
    # must not strip them (M7)
    cms = FakeCms(releases=[{"id": "r1", "status": "Published", "data": {
        "version": "6.1.0", "release-date": "2026-12-08T00:00:00Z", "summary": "s",
        "content": {"type": "doc", "content": []},
        "downloads": [{"os": "windows", "name": "JIPipe-6.1.0-Installer-Win64.exe",
                        "url": URL + "JIPipe-6.1.0-Installer-Win64.exe",
                        "mirrorUrl": "https://mirror.example/x"}]}}],
        snapshot=SNAPSHOT)
    result = release_entry(cms, version="6.1.0", release_date="2026-12-09",
                           download_urls=[URL + "JIPipe-6.1.0-Installer-Win64.exe"], apply=True)
    assert result["action"] == "updated-ci-fields"
    entry = cms.releases[0]["data"]["downloads"][0]
    assert entry["mirrorUrl"] == "https://mirror.example/x"


def test_mr_provider_falls_back_to_the_ci_token(monkeypatch):
    # the nightly job carries the CI's GITLAB_API_TOKEN, not the release
    # controller's JIPIPE_RELEASE_GITLAB_TOKEN: attribution must accept
    # either (first scheduled run, 2026-12-10)
    import os

    from release.changelog import _mr_provider
    from release.units import ReleaseError

    monkeypatch.delenv("JIPIPE_RELEASE_GITLAB_TOKEN", raising=False)
    monkeypatch.setenv("GITLAB_API_TOKEN", "ci-token")
    assert callable(_mr_provider())


def test_mr_provider_fails_closed_without_any_token(monkeypatch):
    import os

    import pytest

    from release.changelog import _mr_provider
    from release.units import ReleaseError

    monkeypatch.delenv("JIPIPE_RELEASE_GITLAB_TOKEN", raising=False)
    monkeypatch.delenv("GITLAB_API_TOKEN", raising=False)
    with pytest.raises(ReleaseError):
        _mr_provider()


def test_import_range_pending_skips_released_units(repo_factory):
    # units already reported by a stamped changelog item never re-draft:
    # a re-draft's wholesale update stripped the stamped version on the
    # live CMS (2026-12-10, items pending-1443/pending-1372)
    from release.tests.test_changelog_housekeeping import (
        FakeLlm, VALID_DRAFT, build_issue_history, make_attributed_engine,
    )
    from release.changelog import import_range
    repo = repo_factory()
    baseline, shas = build_issue_history(repo)
    cms = FakeCms(items={
        "pending-101-existing": {"id": "i1", "status": "Published", "data": {
            "title": "Existing", "slug": "pending-101-existing",
            "class": "features", "version": "6.0.0",
            "source-shas": f"{shas[0]} {shas[1]}"}},
    })
    llm = FakeLlm(items=[VALID_DRAFT])
    result = import_range(
        repo, cms, llm, version=None, baseline=baseline,
        head=shas[-1], mr_provider=make_attributed_engine(repo, shas),
        apply=True,
    )
    assert llm.group_calls == ["pending-mr55"]  # only unreported units draft
    assert result["groups"] == 1 and result["created"] == 1
    assert cms.items["pending-101-existing"]["data"]["version"] == "6.0.0"


def test_upsert_pending_never_touches_released_items():
    # defense in depth: a version-less (pending) payload must not update
    # an item that already carries a release stamp
    from release.changelog import _upsert
    cms = FakeCms(items={
        "pending-101-existing": {"id": "i1", "status": "Published", "data": {
            "title": "Existing", "slug": "pending-101-existing",
            "class": "features", "version": "6.0.0"}},
    })
    item, action = _upsert(cms, {
        "title": "Existing", "slug": "pending-101-existing",
        "class": "features", "content": {"type": "doc", "content": []},
    })
    assert action == "skipped-released"
    assert cms.items["pending-101-existing"]["data"]["version"] == "6.0.0"
    assert cms.updated == []

    # versioned payloads keep the normal update path
    item, action = _upsert(cms, {
        "title": "Existing", "slug": "pending-101-existing",
        "class": "features", "version": "6.1.0",
        "content": {"type": "doc", "content": []},
    })
    assert action == "updated"
    assert cms.items["pending-101-existing"]["data"]["version"] == "6.1.0"
