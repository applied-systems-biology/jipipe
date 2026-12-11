"""Changelog housekeeping engine and CLI (work item #1440, plan task 4).

Fills the CMS changelog system with real data, draft-first:

- import-range derives proper changelog items from git history: it
  enumerates the first-parent range of one release, attributes the units
  (issues/MRs), groups them per work item and asks the LLM to draft one
  validated item per group with real provenance.
- import-blob restructures an existing hand-written rich-text changelog
  (fallback for versions whose baseline is not recoverable).
- A curated highlights item copies the blob's showcase TipTap nodes
  verbatim, preserving prose and screenshots.
- publish flips the tool's own Draft items only after explicit approval.

Every mutating subcommand runs dry-run unless --apply is given. Nothing
here deletes CMS content, and publishing never touches foreign slugs.
"""

import argparse
import json
import os
import re
import subprocess
import sys
import time
from datetime import datetime, timezone
from pathlib import Path

from release.attribution import AttributionResolver
from release.changelog_cms import SquidexCmsError, create_or_update
from release.changelog_llm import ALLOWED_CLASSES, LlmError
from release.gitlab import GitLabError
from release.units import ReleaseError

GITLAB_URL = "https://asb-git.hki-jena.de/RGerst/jipipe"
WORK_ITEM_URL = GITLAB_URL + "/-/work_items"
COMMIT_URL = GITLAB_URL + "/-/commit"
TAG_PREFIX = "pom-jipipe-"
SLUG_PATTERN = re.compile(r"^[a-z0-9]+(-[a-z0-9]+)*$")


def _git_message(repo, sha):
    return _run_git_output(repo, "show", "-s", "--format=%B", sha)


def _run_git_output(repo, *args):
    result = subprocess.run(
        ["git", "-C", str(repo), *args], capture_output=True, text=True
    )
    if result.returncode != 0:
        raise ReleaseError(
            f"git {' '.join(args)} failed: {result.stderr.strip()}"
        )
    return result.stdout.strip()


def _unit_payload(repo, unit):
    """IntegrationUnit -> plain dict for the LLM client, with the commit
    body (message minus subject) attached."""
    message = _git_message(repo, unit.sha)
    lines = message.splitlines()
    body = "\n".join(lines[1:]).strip() if len(lines) > 1 else ""
    return {
        "sha": unit.sha,
        "kind": unit.kind,
        "subject": unit.subject,
        "body": body[:4000],
    }


def _is_ancestor(repo, baseline, head):
    result = subprocess.run(
        ["git", "-C", str(repo), "merge-base", "--is-ancestor", baseline, head],
        capture_output=True, text=True,
    )
    return result.returncode == 0


def kebab(text):
    """Slug-pattern-safe kebab case (schema pattern ^[a-z0-9]+(-[a-z0-9]+)*$).
    Strip AFTER truncating: cutting at 60 chars can otherwise leave a
    trailing dash, which the pre-POST validator would (correctly) reject."""
    cleaned = re.sub(r"[^a-z0-9]+", "-", (text or "").lower()).strip("-")
    return cleaned[:60].strip("-") or "item"


def slug_for(version, group_key, title):
    """Versioned slugs key on the kebab-cased version (the deployed slug
    pattern forbids dots, so '5.3.0' becomes '5-3-0', per the spec's
    6-0-0-roi-table-export example); pending slugs keep their
    pending-<group> prefix forever (spec: slugs are immutable)."""
    if version is None:
        return f"{group_key}-{kebab(title)}"
    return f"{kebab(version)}-{kebab(title)}"


def _version_prefix(version):
    """The slug prefix that identifies this tool's items of one target.

    Note: prefixes are not nesting-safe ('1-72-0-' also matches a
    hypothetical 1.72.0.1's items); no such versions exist - if one ever
    does, publish/report scoping needs a boundary check (final review
    minor 9)."""
    return "pending-" if version is None else f"{kebab(version)}-"


def wrap_tiptap(paragraphs, bullets=None):
    """Plain strings -> TipTap doc. Strings travel as JSON values, never
    as assembled HTML."""
    content = [
        {"type": "paragraph", "content": [{"type": "text", "text": p}]}
        for p in paragraphs
    ]
    if bullets:
        content.append({
            "type": "bulletList",
            "content": [
                {"type": "listItem", "content": [
                    {"type": "paragraph", "content": [{"type": "text", "text": b}]}
                ]}
                for b in bullets
            ],
        })
    return {"type": "doc", "content": content}


def _node_text(node):
    """Concatenated plain text of a TipTap subtree (best effort)."""
    parts = []
    if isinstance(node, dict):
        if node.get("text"):
            parts.append(node["text"])
        for child in node.get("content") or []:
            parts.append(_node_text(child))
    return " ".join(p for p in parts if p)


def _curated_nodes(blob_doc, max_nodes=20):
    """The blob's leading showcase nodes, verbatim (deep copy): everything
    before the first heading. This is what preserves prose and screenshots."""
    nodes = (blob_doc or {}).get("content") or []
    taken = []
    for node in nodes:
        if node.get("type") == "heading":
            break
        taken.append(json.loads(json.dumps(node)))
        if len(taken) >= max_nodes:
            break
    return taken


def _blob_images(blob_doc):
    """Every image node of the blob, verbatim and de-duplicated by src,
    in document order (pre-order traversal; final review minor 4).

    The screenshots live inside the release sections (the intro is usually
    image-less), so the curated highlights item collects them from the
    whole document - first batch finding: 16 of 23 releases carry 13-17
    embedded screenshots that the leading-section-only cut dropped."""
    images = []
    seen = set()

    def walk(nodes):
        for node in nodes:
            if not isinstance(node, dict):
                continue
            if node.get("type") == "image":
                src = (node.get("attrs") or {}).get("src") or ""
                if src not in seen:
                    seen.add(src)
                    images.append(json.loads(json.dumps(node)))
            walk(node.get("content") or [])

    walk((blob_doc or {}).get("content") or [])
    return images


def _asset_id_from_url(src):
    """Squidex asset URLs embed the asset id:
    .../api/assets/<app>/<id>/<filename>."""
    match = re.search(r"/api/assets/[^/]+/([0-9a-f-]{36})/", src or "")
    return match.group(1) if match else None


def group_units(units, attributions):
    """Group attributed units per work item: units sharing an issue merge
    (one item per issue); MR-only units group per MR; the rest per commit.
    Order is stable by first appearance (first-parent order)."""
    groups = {}
    for unit in units:
        attribution = attributions.get(unit.sha)
        issues = sorted(attribution.issue_iids) if attribution else []
        mrs = sorted(attribution.mr_iids) if attribution else []
        if issues:
            key = f"pending-{issues[0]}"
        elif mrs:
            key = f"pending-mr{mrs[0]}"
        else:
            key = f"pending-{unit.sha[:12]}"
        group = groups.setdefault(key, {
            "key": key,
            "issue_iids": list(issues),
            "mr_iids": list(mrs),
            "units": [],
        })
        group["units"].append(unit)
        if issues:
            merged = set(group["issue_iids"]) | set(issues)
            group["issue_iids"] = sorted(merged)
        if mrs:
            merged = set(group["mr_iids"]) | set(mrs)
            group["mr_iids"] = sorted(merged)
    return list(groups.values())


def _item_data(*, item, version, group, used_slugs, order_counter,
               first_volvox_version=None):
    """CMS payload for one drafted item; enforces the payload contract.
    Provenance fields are conditional: blob-parsed items have no units and
    no issues, so they carry no work-item/commit references."""
    base_slug = slug_for(version, group["key"], item["title"])
    slug = base_slug
    suffix = 2
    while slug in used_slugs:
        slug = f"{base_slug}-{suffix}"
        suffix += 1
    used_slugs.add(slug)
    units = group["units"]
    data = {
        "title": item["title"],
        "slug": slug,
        "class": item["item_class"],
        "summary": item["summary"],
        "content": wrap_tiptap(item["content_paragraphs"],
                               item.get("content_bullets")),
        "order": order_counter[0],
    }
    order_counter[0] += 1
    if version is not None:
        # pending items OMIT version entirely (never an empty string:
        # 'eq null' does not match '')
        data["version"] = version
    if first_volvox_version:
        data["first-volvox-version"] = first_volvox_version
    if group["issue_iids"]:
        data["work-item-url"] = f"{WORK_ITEM_URL}/{group['issue_iids'][0]}"
    if units:
        data["commit-url"] = f"{COMMIT_URL}/{units[0]['sha']}"
        data["source-shas"] = " ".join(unit["sha"] for unit in units)
    return data


def _validate_payload(data):
    """Pre-POST payload validation (spec section 2): title non-empty, slug
    matching the deployed schema pattern, class among the five values.
    Returns a list of problems; empty means the payload may be sent."""
    problems = []
    if not isinstance(data.get("title"), str) or not data["title"].strip():
        problems.append("title is empty")
    if not SLUG_PATTERN.match(data.get("slug") or ""):
        problems.append(f"slug {data.get('slug')!r} violates the schema "
                        "pattern ^[a-z0-9]+(-[a-z0-9]+)*$")
    if data.get("class") not in ALLOWED_CLASSES:
        problems.append(f"class {data.get('class')!r} is not one of "
                        f"{', '.join(ALLOWED_CLASSES)}")
    return problems


def _upsert(cms, data, *, alias_prefix=None, sha_index=None):
    """Upsert one item. When the exact slug is unknown and an alias prefix
    matches exactly one existing item (the stable pending-<iid>- prefix),
    update that item under its IMMUTABLE slug instead of minting a new
    one. Versioned runs pass sha_index (source-shas -> items of the
    version): a re-draft whose title drifted resolves to the existing
    item via provenance, and a slug owned by an item with DIFFERENT
    provenance is never stomped.

    Known accepted behavior: an update replaces the payload wholesale, so
    hand edits made in the CMS between runs are overwritten by a re-run
    (the report gate runs BEFORE publish; after publish the rewrite warns
    loudly). Returns (item, action); action is created or updated."""
    existing = cms.find_by_slug("changelog-item", data["slug"])
    if existing is not None and sha_index is not None:
        existing_shas = (existing.get("data") or {}).get("source-shas")
        if existing_shas and existing_shas != data.get("source-shas"):
            print(
                f"[warn] slug {data['slug']!r} belongs to an item with "
                "different source shas; not stomping it - resolving via "
                "provenance instead",
                file=sys.stderr,
            )
            existing = None
    if existing is None and alias_prefix:
        matches = cms.list_by_slug_prefix("changelog-item", alias_prefix)
        if len(matches) == 1:
            existing = matches[0]
            data = dict(data, slug=matches[0]["slug"])
        elif len(matches) > 1:
            print(
                f"[warn] alias prefix {alias_prefix!r} matches "
                f"{len(matches)} items; falling back to the exact slug - "
                "this run may create a new item next to them",
                file=sys.stderr,
            )
    if existing is None and sha_index is not None:
        provenance = data.get("source-shas") or ""
        if provenance:
            provenance_matches = sha_index.get(provenance) or []
            if len(provenance_matches) == 1:
                existing = provenance_matches[0]
                data = dict(data, slug=existing["slug"])
            elif len(provenance_matches) > 1:
                # one group drafted into several items (same full sha
                # set, 4.0.0 has 16 such groups): pair by exact slug,
                # fall back to order - never mint a duplicate
                by_slug = [m for m in provenance_matches
                           if m.get("slug") == data["slug"]]
                existing = (by_slug or provenance_matches)[0]
                data = dict(data, slug=existing["slug"])
    if existing is None:
        item = cms.create_draft("changelog-item", data)
        return item, "created"
    if existing.get("status") == "Archived":
        # the Squidex workflow refuses updates at status Archived (live
        # finding, 2026-12-10): the item is dead by definition - leave it
        # alone instead of aborting the run with a 400
        print(f"[skip] slug {existing.get('slug')!r} is Archived; "
              "the workflow refuses updates - leaving it alone",
              file=sys.stderr)
        return existing, "skipped-archived"
    if "version" not in data and (existing.get("data") or {}).get("version"):
        # a pending re-draft may not touch an item already stamped for a
        # release: the wholesale update would strip its version (live
        # corruption 2026-12-10, review of the first rollout run)
        print(f"[skip] {existing.get('slug')!r} is already stamped for "
              f"{(existing.get('data') or {}).get('version')!r}; a pending "
              "re-draft must not touch released items", file=sys.stderr)
        return existing, "skipped-released"
    # covers are tool-attached state (attach-covers or the curated
    # screenshot cover): a re-import payload does not carry one, and the
    # wholesale data update would wipe it (curated-sweep regression).
    # An explicit featured-image in the new payload wins.
    if "featured-image" not in data:
        existing_image = (existing.get("data") or {}).get("featured-image")
        if existing_image:
            data = dict(data, **{"featured-image": existing_image})
    create_or_update(cms, "changelog-item", data, existing=existing)
    return existing, "updated"


def _upsert_group_items(*, cms, items, version, group, used_slugs,
                        order_counter, apply, first_volvox_version=None,
                        sha_index=None):
    created = updated = skipped = 0
    alias_prefix = group["key"] + "-" if version is None else None
    for item in items:
        data = _item_data(
            item=item, version=version, group=group, used_slugs=used_slugs,
            order_counter=order_counter,
            first_volvox_version=first_volvox_version,
        )
        problems = _validate_payload(data)
        if problems:
            skipped += 1
            print(f"[skip] slug={data.get('slug')}: {'; '.join(problems)}",
                  file=sys.stderr)
            continue
        if not apply:
            print(f"[dry-run] would upsert changelog-item slug={data['slug']}"
                  f" class={data['class']} title={data['title']!r}")
            continue
        _, action = _upsert(cms, data, alias_prefix=alias_prefix,
                            sha_index=sha_index)
        if action == "conflict":
            skipped += 1
            print(f"[skip] slug={data['slug']}: provenance conflict",
                  file=sys.stderr)
        elif action == "created":
            created += 1
        else:
            updated += 1
    return created, updated, skipped


def import_range(repo, cms, llm, *, version, baseline, head,
                 mr_provider=None, curated=None, first_volvox_version=None,
                 apply=False):
    """Draft changelog items from the git range baseline..head of one
    release. version=None drafts pending items (version omitted). Returns
    a summary dict including skipped groups (fail-closed per group)."""
    if version is not None and baseline is None:
        raise ReleaseError("import-range needs a baseline for versioned runs")
    if baseline is not None and not _is_ancestor(repo, baseline, head):
        raise ReleaseError(
            f"baseline {baseline[:12]} is not an ancestor of {head[:12]}: "
            "refusing to draft from a broken range"
        )
    resolver = AttributionResolver(repo, mr_provider=mr_provider)
    units = resolver.enumerator.enumerate(baseline, head)
    if version is None:
        # units already reported by a stamped changelog item never
        # re-draft: the wholesale pending update would strip the stamped
        # item's version (live corruption 2026-12-10, items pending-1443
        # and pending-1372). The CMS is the authority on what is
        # reported - the promotion ledger does not cover hand-stamped
        # transitions like the 6.0.0 bootstrap.
        reported = set()
        for item in cms.list_by_slug_prefix("changelog-item", "pending-"):
            data = item.get("data") or {}
            if data.get("version"):
                reported.update((data.get("source-shas") or "").split())
        if reported:
            units = [unit for unit in units if unit.sha not in reported]
        if not units:
            return {"version": None, "groups": 0, "created": 0,
                    "updated": 0, "skipped": [], "skipped_items": 0}
    attributions = {unit.sha: resolver.resolve_unit(unit) for unit in units}
    groups = group_units(units, attributions)
    for group in groups:
        group["units"] = [_unit_payload(repo, unit) for unit in group["units"]]

    used_slugs = set()
    order_counter = [0]
    created = updated = skipped_items = 0
    skipped = []
    # versioned runs resolve re-drafts by provenance: seed the slug set
    # and the source-shas index from the items already in the CMS, so a
    # title drift updates under the old slug and a slug owned by another
    # group's item is never stomped (final review I1)
    sha_index = None
    if version is not None:
        existing_items = cms.list_by_slug_prefix(
            "changelog-item", _version_prefix(version))
        used_slugs = {item["slug"] for item in existing_items}
        sha_index = {}
        for existing_item in existing_items:
            shas = (existing_item.get("data") or {}).get("source-shas")
            if shas:
                sha_index.setdefault(shas, []).append(existing_item)
    if curated == "highlights":
        curated_created, curated_updated = _import_curated(
            cms=cms, version=version, used_slugs=used_slugs,
            order_counter=order_counter, apply=apply,
            first_volvox_version=first_volvox_version,
        )
        created += curated_created
        updated += curated_updated

    for group in groups:
        try:
            items = llm.draft_group(version=version, group=group)
        except LlmError as error:
            skipped.append((group["key"], str(error)))
            _log_skip(version, group["key"], str(error), apply)
            print(f"[skip] group {group['key']}: {error}", file=sys.stderr)
            continue
        group_created, group_updated, group_skipped = _upsert_group_items(
            cms=cms, items=items, version=version, group=group,
            used_slugs=used_slugs, order_counter=order_counter, apply=apply,
            first_volvox_version=first_volvox_version, sha_index=sha_index,
        )
        created += group_created
        updated += group_updated
        skipped_items += group_skipped
        _log_skip(version, group["key"], None, apply)
    if skipped_items:
        _log_skip(version, "_validation",
                  f"{skipped_items} item(s) rejected by payload validation",
                  apply)
    return {
        "version": version,
        "groups": len(groups),
        "created": created,
        "updated": updated,
        "skipped": skipped,
        "skipped_items": skipped_items,
    }


def _log_skip(version, group_key, reason, apply):
    """Append group outcomes to the sidecar the report picks up, so the
    approval gate can see coverage and skips even across runs. Records
    are mode-stamped; the report keeps the latest per group."""
    try:
        path = _skip_log_path()
        path.parent.mkdir(parents=True, exist_ok=True)
        record = {
            "at": time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime()),
            "mode": "apply" if apply else "dry-run",
            "version": version,
            "group": group_key,
            "reason": reason,
        }
        with open(path, "a") as handle:
            handle.write(json.dumps(record) + "\n")
    except OSError as error:
        print(f"[warn] could not write skip log: {error}", file=sys.stderr)


def _skip_log_path():
    return Path(os.environ.get(
        "JIPIPE_CHANGELOG_SKIP_LOG", ".releases/import-skips.jsonl"))


def _import_curated(*, cms, version, used_slugs, order_counter, apply,
                    first_volvox_version=None):
    """One curated highlights item per release, copied verbatim from the
    blob: the leading intro section plus every embedded screenshot, and
    the first screenshot as the card cover. For pending (version=None)
    the blob source is the snapshot singleton - the volvox blob is the
    in-progress next-release changelog."""
    if version is None:
        release = cms.get_snapshot_item()
        label = first_volvox_version
    else:
        release = cms.get_release_item(version)
        label = version
    blob_doc = (release or {}).get("data", {}).get("content")
    intro = _curated_nodes(blob_doc)
    images = _blob_images(blob_doc)
    if not intro and not images:
        print(f"[curated] nothing to preserve for {label or 'pending'}; "
              "skipping")
        return 0, 0
    slug = f"{_version_prefix(version)}highlights"
    summary = _truncate_words(_node_text({"content": intro}), 280)
    # the intro's own screenshots also appear in the whole-blob scan:
    # deduplicate by src, keeping the first (intro) position
    content_nodes = []
    seen_srcs = set()
    for node in intro + images:
        src = ((node.get("attrs") or {}).get("src")
               if node.get("type") == "image" else None)
        if src:
            if src in seen_srcs:
                continue
            seen_srcs.add(src)
        content_nodes.append(node)
    data = {
        "title": (f"Highlights of JIPipe {label}" if label
                  else "Highlights of the next release"),
        "slug": slug,
        "class": "highlights",
        "content": {"type": "doc", "content": content_nodes},
        "order": order_counter[0],
    }
    if version is not None:
        data["version"] = version
    elif first_volvox_version:
        # pending items omit version but carry the volvox stamp like
        # every other pending item
        data["first-volvox-version"] = first_volvox_version
    if summary:
        data["summary"] = summary
    elif images:
        # a blob that opens with a heading but carries screenshots would
        # otherwise ship a textless card (final review minor 5)
        data["summary"] = (
            f"Highlights of JIPipe {label}."
            if label else "Highlights of the next release.")
    for image in images:
        asset_id = _asset_id_from_url(
            (image.get("attrs") or {}).get("src") or "")
        if asset_id:
            data["featured-image"] = [asset_id]
            break
    order_counter[0] += 1
    used_slugs.add(slug)
    if not apply:
        print(f"[dry-run] would upsert curated highlights slug={slug} "
              f"({len(images)} screenshots)")
        return 0, 0
    _, action = _upsert(cms, data)
    return (1, 0) if action == "created" else (0, 1)


def _truncate_words(text, limit):
    """Truncate at a word boundary, ellipsis included in the limit."""
    if len(text) <= limit:
        return text
    cut = text[:limit - 3].rsplit(" ", 1)[0].rstrip(",;:. ")
    return cut + "..."


def import_blob(cms, llm, *, version, apply=False):
    """Fallback: restructure the whole blob into items via the LLM."""
    release = cms.get_release_item(version)
    blob_doc = (release or {}).get("data", {}).get("content")
    if not blob_doc:
        raise ReleaseError(f"release {version} has no content blob to parse")
    try:
        items = llm.draft_blob(version=version, blob_doc=blob_doc)
    except LlmError as error:
        print(f"[skip] blob {version}: {error}", file=sys.stderr)
        return {"version": version, "created": 0, "updated": 0,
                "skipped": [(f"blob-{version}", str(error))]}
    used_slugs = set()
    order_counter = [0]
    created = updated = skipped_items = 0
    for item in items:
        group = {"key": f"blob-{version}", "issue_iids": [], "mr_iids": [],
                 "units": []}
        data = _item_data(
            item=item, version=version, group=group, used_slugs=used_slugs,
            order_counter=order_counter,
        )
        problems = _validate_payload(data)
        if problems:
            skipped_items += 1
            print(f"[skip] slug={data.get('slug')}: {'; '.join(problems)}",
                  file=sys.stderr)
            continue
        if not apply:
            print(f"[dry-run] would upsert changelog-item slug={data['slug']}"
                  f" class={data['class']} title={data['title']!r}")
            continue
        _, action = _upsert(cms, data)
        created += action == "created"
        updated += action == "updated"
    return {"version": version, "created": created, "updated": updated,
            "skipped": [], "skipped_items": skipped_items}


def source_sha_conflicts(items):
    """Draft pair conflicts: a source sha claimed by items with DIFFERENT
    full sha sets (one group drafted into several items shares ONE set -
    that is legitimate). Returns [{"sha", "slugs"}]."""
    set_by_sha = {}
    conflicts = []
    for item in items:
        shas = (item.get("data") or {}).get("source-shas") or ""
        for sha in shas.split():
            if sha in set_by_sha and set_by_sha[sha][0] != shas:
                conflicts.append({"sha": sha, "slugs": [
                    set_by_sha[sha][1], item["slug"]]})
            set_by_sha[sha] = (shas, item["slug"])
    return conflicts


def publish_version(cms, *, version, apply=False):
    """Publish this tool's own Draft items: versioned slugs for a release,
    pending- prefixed items for version=None. Foreign slugs are refused
    by construction; already-published items are left alone. Drafts with
    overlapping source-shas are duplicates (final review I1): the whole
    version is refused until an operator resolves them."""
    targets = [
        item for item in cms.list_by_slug_prefix(
            "changelog-item", _version_prefix(version))
        if item.get("status") == "Draft"
    ]
    conflicts = source_sha_conflicts(targets)
    if conflicts:
        print(
            f"[error] {version or 'pending'}: {len(conflicts)} draft pair(s) "
            "claim the same source shas - resolve the duplicates before "
            "publishing:",
            file=sys.stderr,
        )
        for conflict in conflicts:
            print(f"  {conflict['slugs'][0]} <-> {conflict['slugs'][1]} "
                  f"(sha {conflict['sha'][:12]})", file=sys.stderr)
        return {"published": 0, "candidates": len(targets),
                "conflicts": conflicts}
    if not apply:
        for item in targets:
            print(f"[dry-run] would publish slug={item['slug']}")
        return {"published": 0, "candidates": len(targets), "conflicts": []}
    for item in targets:
        cms.publish("changelog-item", item["id"])
        print(f"[publish] {item['slug']}")
    return {"published": len(targets), "candidates": len(targets),
            "conflicts": []}


def stamp_pending(cms, *, version, repo=".", ledger_ref="HEAD", apply=False):
    """Stamp and publish the pending items that fully belong to one stable
    promotion (work item #1442, spec section 2 of the changelog design).

    Candidates are Draft items with a `pending-` slug and no version yet;
    an item is stamped iff its ENTIRE source-shas set is contained in the
    promotion ledger's promoted shas (a feature ships when all of its
    parts are in; items without source shas can never prove containment
    and stay pending). Stamping sets `version` and a deterministic
    `order`, then publishes in the same step: the site queries published
    content only, and `publish --version` cannot see stamped items
    because slugs are immutable and keep their `pending-` prefix.

    Idempotent: stamped items carry a version and are skipped on re-runs.
    Refuses the whole run on source-sha conflicts (same rule as
    publish_version)."""
    from release.ledger import IntegrationLedger

    promoted = IntegrationLedger.load_from_git(
        repo, ledger_ref).promoted_source_shas
    all_pending = cms.list_by_slug_prefix("changelog-item", "pending-")
    stampable = []
    to_publish = []
    stayed_pending = []
    for item in all_pending:
        if item.get("status") != "Draft":
            continue
        data = item.get("data") or {}
        item_version = data.get("version")
        shas = (data.get("source-shas") or "").split()
        if item_version == version:
            # a crash between update and publish left this item stamped
            # but invisible (published-only site queries, and
            # `publish --version` cannot see pending- slugs): heal it by
            # re-publishing with its order kept (review I1)
            to_publish.append(item)
        elif item_version:
            stayed_pending.append(item["slug"])
        elif shas and set(shas) <= promoted:
            stampable.append(item)
        else:
            stayed_pending.append(item["slug"])
    # the conflict scan covers everything that carries or will carry a
    # version - the stampable set, the heal set, and already-stamped items
    # of earlier promotions (review I2): a draft claiming a sha that any
    # of those claims with a different sha set would double-report the
    # unit across versions. Permanently partial drafts never publish, so
    # they do not block the stamp; the guard fires on the day they would.
    conflicts = source_sha_conflicts(
        stampable + to_publish
        + [item for item in all_pending
           if (item.get("data") or {}).get("version")])
    if conflicts:
        print(
            f"[error] {version}: {len(conflicts)} pending draft pair(s) "
            "claim the same source shas - resolve the duplicates before "
            "stamping:",
            file=sys.stderr,
        )
        for conflict in conflicts:
            print(f"  {conflict['slugs'][0]} <-> {conflict['slugs'][1]} "
                  f"(sha {conflict['sha'][:12]})", file=sys.stderr)
        return {"stamped": [], "stayed_pending": stayed_pending,
                "conflicts": conflicts}

    def _rank(item):
        item_class = (item.get("data") or {}).get("class")
        if item_class not in ALLOWED_CLASSES:
            raise ReleaseError(
                f"pending item {item['slug']!r} carries class "
                f"{item_class!r}, not one of {', '.join(ALLOWED_CLASSES)}")
        return ALLOWED_CLASSES.index(item_class)

    stampable.sort(key=lambda item: (
        _rank(item),
        (item.get("data") or {}).get("order") or 0,
        item["slug"],
    ))
    # numbering continues after what this version already carries: a
    # partial stamp followed by a retry must not collide orders (review M4)
    next_order = 1 + max(
        [((item.get("data") or {}).get("order") or 0)
         for item in all_pending
         if (item.get("data") or {}).get("version") == version]
        or [-1])
    stamped = []
    for item in to_publish:
        stamped.append(item["slug"])
        if not apply:
            print(f"[dry-run] would publish half-stamped slug={item['slug']}")
            continue
        cms.publish("changelog-item", item["id"])
        print(f"[stamp] {item['slug']} -> {version} (healed)")
    for offset, item in enumerate(stampable):
        order = next_order + offset
        stamped.append(item["slug"])
        if not apply:
            print(f"[dry-run] would stamp+publish slug={item['slug']} "
                  f"version={version} order={order}")
            continue
        data = dict(item.get("data") or {})
        data["version"] = version
        data["order"] = order
        cms.update("changelog-item", item["id"], data)
        cms.publish("changelog-item", item["id"])
        print(f"[stamp] {item['slug']} -> {version} (order {order})")
    return {"stamped": stamped, "stayed_pending": stayed_pending,
            "conflicts": []}


def first_paragraph_text(doc):
    """Plain text of a TipTap doc's first content node ('' for None or
    empty), whitespace-normalized: the release entry's summary (#1442)."""
    nodes = (doc or {}).get("content") or []
    if not nodes:
        return ""
    return " ".join(_node_text(nodes[0]).split())


def download_entry(url):
    """One Squidex release-download entry from a GitHub release asset URL,
    or None for launcher-named assets (launcher releases are a separate
    line; their entries stay editorial)."""
    name = url.rstrip("/").rsplit("/", 1)[-1]
    lowered = name.lower()
    if lowered.startswith("jipipe-launcher") or lowered.startswith("launcher"):
        return None
    if "Win64" in name:
        os_name = "windows"
    elif "macOS" in name:
        os_name = "macos"
    elif "Linux64" in name:
        os_name = "linux"
    else:
        os_name = "misc"
    return {"os": os_name, "name": name, "url": url}


_UNKNOWN_FIELD_RE = re.compile(r"([\w-]+): Not a known field")


def _send_tolerating_schema_lag(send, data):
    """Run one CMS create/update, tolerating a schema that lags the
    payload (live finding, stable publication 2026-12-11: the release
    schema predates the #1442 'launcherVersion' field and Squidex
    rejects unknown fields with HTTP 400 'launcherVersion: Not a known
    field', failing the whole changelog step). Unknown fields named by
    the validation error are dropped with a warning and the send is
    retried once; once the schema adds the fields the full payload
    flows again with no code change. Other errors propagate."""
    try:
        return send(data)
    except SquidexCmsError as error:
        message = str(error)
        unknown = sorted(set(_UNKNOWN_FIELD_RE.findall(message)))
        if not unknown or "HTTP 400" not in message:
            raise
        print(f"[release-entry] WARNING: the CMS schema does not know "
              f"the field(s) {', '.join(unknown)}; sending the payload "
              f"without them (extend the schema to restore the full "
              f"payload)")
        return send({k: v for k, v in data.items() if k not in unknown})


def release_entry(cms, *, version, release_date, download_urls, apply=False):
    """Create or refresh the Squidex `release` item of one stable version
    (work item #1442, spec section 2 of the changelog design).

    Field ownership keeps hand edits safe: on CREATE the editorial content
    is copied verbatim from the snapshot singleton (copy, not move - the
    snapshot keeps serving the rolling channel) and the summary is its
    first paragraph; a missing snapshot degrades to an empty doc, never a
    failure. On re-runs against an already-Published entry only the
    CI-owned fields (release-date, downloads) are refreshed; a Draft
    left behind by a failed run is replaced wholesale. Idempotent by the
    version field; the slug is the kebab-cased version."""
    existing = cms.find_release_item_any_status(version)
    raw_downloads = [entry for entry in
                     (download_entry(url) for url in download_urls) if entry]
    release_date_value = f"{release_date}T00:00:00Z"
    slug = kebab(version)
    # hand-added fields on existing download entries (mirrorUrl,
    # sha256Url) survive a CI-owned refresh: merge per entry by name
    # (review M7)
    if existing is not None:
        by_name = {entry.get("name"): entry
                   for entry in (existing.get("data") or {}).get("downloads") or []}
        downloads = []
        for entry in raw_downloads:
            prior = by_name.get(entry.get("name")) or {}
            downloads.append({**prior, **entry})
    else:
        downloads = raw_downloads
    if existing is None or existing.get("status") == "Draft":
        snapshot = cms.get_snapshot_item()
        content = ((snapshot or {}).get("data") or {}).get("content")
        if not content:
            content = wrap_tiptap([])
        data = {
            "version": version,
            "release-date": release_date_value,
            "summary": first_paragraph_text(content),
            "content": content,
            "downloads": downloads,
            "launcherVersion": None,
        }
        action = "created" if existing is None else "updated"
        if not apply:
            print(f"[dry-run] would {action} release slug={slug} "
                  f"version={version} downloads={len(downloads)}")
            return {"slug": slug, "action": action}
        if existing is None:
            item = _send_tolerating_schema_lag(
                lambda d: cms.create_draft("release", d), data)
            cms.publish("release", item["id"])
        else:
            _send_tolerating_schema_lag(
                lambda d: cms.update("release", existing["id"], d), data)
            cms.publish("release", existing["id"])
        print(f"[release-entry] {action} {slug} ({version})")
        return {"slug": slug, "action": action}
    # Published: refresh CI-owned fields only; content and summary are
    # editorial after publication and are sent back unchanged.
    data = dict(existing.get("data") or {})
    changed = (data.get("release-date") != release_date_value
               or data.get("downloads") != downloads)
    action = "updated-ci-fields" if changed else "unchanged"
    if changed and apply:
        data["release-date"] = release_date_value
        data["downloads"] = downloads
        cms.update("release", existing["id"], data)
        # a PUT on a Published item stays invisible until it is
        # republished (live finding of #1440 on this same instance): the
        # refresh must go live, and it carries content back unchanged
        # (review I3)
        cms.publish("release", existing["id"])
    if changed:
        print(f"[dry-run] would refresh release slug={slug} ({version})"
              if not apply else
              f"[release-entry] refreshed {slug} ({version})")
    return {"slug": existing.get("slug") or slug, "action": action}


def release_range_base(repo, prev_ref, head):
    """The commit where head's first-parent chain enters history already
    contained in prev_ref: the correct range base for a first-parent
    enumeration of a release.

    The release tags hang off-mainline (maven-release-plugin bump
    commits), so the raw merge-base of the two tags can sit on a side
    line - then it is an ancestor of head but NOT on the walked chain,
    and units.py refuses the range. The chain boundary is always on the
    chain, and the walked set is exactly the newest chain segment the
    previous release does not contain.

    A missing prev_ref would make every _is_ancestor call false and walk
    the whole chain for nothing - refuse it up front (final review
    minor 2)."""
    if not _ref_exists(repo, prev_ref):
        return None
    chain = _run_git_output(
        repo, "rev-list", "--first-parent", head).splitlines()
    for sha in chain:  # newest -> oldest
        if _is_ancestor(repo, sha, prev_ref):
            return sha
    return None


def plan_source(repo, cms, head="HEAD"):
    """Per CMS release version: is the tag recoverable, where does the
    release range anchor, how many units would be enumerated. Read-only;
    plus the recovery row (last tagged release .. head).

    Range anchoring: the release tags hang one maven-release-plugin bump
    commit off the mainline (verified 2026-12-06: no tag is an ancestor
    of a later tag or of master), so a release's range is
    merge-base(prev_tag, tag)..tag, which excludes exactly the previous
    release's bump commit."""
    releases = cms.get_release_items()
    versions = sorted(
        (release["data"].get("version") for release in releases
         if release["data"].get("version")),
        key=lambda v: [int(p) for p in re.findall(r"\d+", v)][:4] or [0],
    )
    rows = []
    for index, version in enumerate(versions):
        tag = TAG_PREFIX + version
        tag_found = _ref_exists(repo, tag)
        baseline_tag = TAG_PREFIX + versions[index - 1] if index else None
        row = {
            "version": version,
            "tag": tag,
            "tag_found": tag_found,
            "baseline": baseline_tag if index else None,
            "baseline_ok": None,
            "range_base": None,
            "unit_count": None,
            "issue_count": None,
        }
        if index and baseline_tag:
            boundary = (
                release_range_base(repo, baseline_tag, tag)
                if tag_found else None
            )
            row["baseline_ok"] = boundary is not None
            row["range_base"] = boundary
            if boundary is not None:
                row["unit_count"] = _count_units(repo, boundary, tag)
        elif tag_found:
            # first version: no previous tag; enumerating the whole chain
            # would be meaningless - the mapping should prefer the blob
            # fallback here, the count is informational only
            row["unit_count"] = _count_units(repo, None, tag)
        rows.append(row)
    if versions:
        # recovery baseline = the newest version whose tag is recoverable
        recovery_baseline = next(
            (version for version in reversed(versions)
             if _ref_exists(repo, TAG_PREFIX + version)),
            None,
        )
        if recovery_baseline:
            baseline_tag = TAG_PREFIX + recovery_baseline
            boundary = release_range_base(repo, baseline_tag, head)
            rows.append({
                "version": None,
                "tag": None,
                "tag_found": None,
                "baseline": baseline_tag,
                "baseline_ok": boundary is not None,
                "range_base": boundary,
                "unit_count": (
                    _count_units(repo, boundary, head)
                    if boundary is not None else None
                ),
                "issue_count": None,
            })
    return rows


def _ref_exists(repo, ref):
    result = subprocess.run(
        ["git", "-C", str(repo), "rev-parse", "--verify", "--quiet",
         ref + "^{commit}"],
        capture_output=True, text=True,
    )
    return result.returncode == 0


def _count_units(repo, baseline, head):
    if baseline is None:
        result = subprocess.run(
            ["git", "-C", str(repo), "rev-list", "--count", "--first-parent", head],
            capture_output=True, text=True,
        )
    else:
        result = subprocess.run(
            ["git", "-C", str(repo), "rev-list", "--count", "--first-parent",
             f"{baseline}..{head}"],
            capture_output=True, text=True,
        )
    if result.returncode != 0:
        return None
    return int(result.stdout.strip() or 0)


def pending_baseline(repo, ref="origin/stable", head="HEAD"):
    """First-parent range base of head against ref: the baseline of the
    nightly pending-item draft (the units merged since the ref's state;
    #1442 spec section 2). None when head's chain is fully contained."""
    if not _ref_exists(repo, ref):
        return None
    return release_range_base(repo, ref, head)


def build_parser():
    parser = argparse.ArgumentParser(
        prog="python3 -m release.changelog",
        description="Changelog housekeeping: draft-first CMS imports.",
    )
    sub = parser.add_subparsers(dest="command", required=True)

    def add_common(sub_parser, needs_version=True):
        sub_parser.add_argument("--repo", default=os.environ.get(
            "JIPIPE_CHANGELOG_REPO",
            os.environ.get("JIPIPE_CHANGELOG_MIRROR", "")),
            help="git repository (bare mirror) to enumerate")
        if needs_version:
            target = sub_parser.add_mutually_exclusive_group()
            target.add_argument("--version", help="stable version to stamp")
            target.add_argument("--pending", action="store_true",
                                help="draft pending items (version omitted)")
        sub_parser.add_argument("--apply", action="store_true",
                                help="actually write (default: dry-run)")

    p_source = sub.add_parser("plan-source", help="tag recoverability map")
    add_common(p_source, needs_version=False)

    p_range = sub.add_parser("import-range", help="git-derived items")
    add_common(p_range)
    p_range.add_argument("--baseline", required=True,
                         help="range base (use the range_base from "
                              "plan-source: the tags hang off-mainline)")
    p_range.add_argument("--head", default=None,
                         help="range head; defaults to the release tag for "
                              "versioned imports, HEAD for --pending")
    p_range.add_argument("--first-volvox-version", default=None)
    p_range.add_argument("--curated", choices=["none", "highlights"],
                         default="highlights")

    p_blob = sub.add_parser("import-blob", help="blob-parsing fallback")
    add_common(p_blob)

    p_covers = sub.add_parser("attach-covers", help="generic class covers")
    add_common(p_covers)
    p_covers.add_argument("--cover-dir", default=None)
    p_covers.add_argument("--state", default=None)

    p_publish = sub.add_parser("publish", help="publish own drafts")
    add_common(p_publish)

    p_report = sub.add_parser("report", help="verification report")
    p_report.add_argument("--out", required=True)

    p_stamp = sub.add_parser(
        "stamp", help="stamp + publish the promotion-contained pending items")
    add_common(p_stamp, needs_version=False)
    p_stamp.add_argument("--version", required=True,
                         help="stable version to stamp")
    p_stamp.add_argument("--ledger-ref", default="HEAD",
                         help="git ref carrying .releases/promotions "
                              "(default HEAD)")

    p_entry = sub.add_parser(
        "release-entry", help="create or refresh the release item")
    p_entry.add_argument("--version", required=True,
                         help="stable version of the release")
    p_entry.add_argument("--date", default=None,
                         help="release date YYYY-MM-DD (default: today UTC)")
    p_entry.add_argument("--download-url", action="append", default=[],
                         dest="download_urls",
                         help="published GitHub release asset URL (repeatable)")
    p_entry.add_argument("--apply", action="store_true",
                         help="actually write (default: dry-run)")

    p_baseline = sub.add_parser(
        "pending-baseline", help="range base of the units pending since a ref")
    add_common(p_baseline, needs_version=False)
    p_baseline.add_argument("--ref", default="origin/stable",
                            help="ref the pending units are newer than")
    p_baseline.add_argument("--head", default="HEAD")

    return parser


def main(argv=None):
    parser = build_parser()
    args = parser.parse_args(argv)
    cms = None

    def _cms():
        # built lazily: pending-baseline runs without CMS credentials
        nonlocal cms
        if cms is None:
            from release.changelog_cms import SquidexCmsClient
            cms = SquidexCmsClient()
        return cms

    if args.command == "pending-baseline":
        baseline = pending_baseline(args.repo, ref=args.ref, head=args.head)
        if baseline is None:
            # a contained head always yields baseline == head, so None
            # means the histories do not connect in the walked chain
            # (missing fetch depth, unrelated branch): refuse (review M6)
            if not _ref_exists(args.repo, args.ref):
                print(f"[error] ref {args.ref} not found in {args.repo}; "
                      "fetch it first", file=sys.stderr)
            else:
                print(f"[error] no shared first-parent chain between "
                      f"{args.head} and {args.ref}; refusing to guess a "
                      "pending range", file=sys.stderr)
            return 2
        print(baseline)
        return 0
    if args.command == "stamp":
        result = stamp_pending(_cms(), version=args.version, repo=args.repo,
                               ledger_ref=args.ledger_ref, apply=args.apply)
        print(json.dumps(result, indent=1, default=str))
        return 1 if result["conflicts"] else 0
    if args.command == "release-entry":
        release_date = args.date or datetime.now(timezone.utc).date().isoformat()
        result = release_entry(_cms(), version=args.version,
                               release_date=release_date,
                               download_urls=args.download_urls,
                               apply=args.apply)
        print(json.dumps(result, indent=1, default=str))
        return 0
    if args.command == "plan-source":
        rows = plan_source(args.repo, _cms())
        print(json.dumps(rows, indent=1))
        return 0
    if args.command == "import-range":
        version = None if args.pending else args.version
        if version is None and not args.pending:
            parser.error("either --version or --pending is required")
        _echo_config()
        head = args.head
        if version is not None and head is None:
            # never draft merge-base..HEAD for a versioned import: anchor
            # at the release tag (review finding I4)
            head = TAG_PREFIX + version
            if not _ref_exists(args.repo, head):
                print(f"[error] tag {head} not found in {args.repo}; "
                      "pass --head explicitly", file=sys.stderr)
                return 2
        if version is None and head is None:
            head = "HEAD"
        if version is None and args.first_volvox_version is None:
            snapshot = _cms().get_snapshot_item()
            snapshot_version = (snapshot or {}).get("data", {}).get("version")
            if snapshot_version:
                args.first_volvox_version = snapshot_version
        result = import_range(
            args.repo, _cms(), _llm_client(), version=version,
            baseline=args.baseline, head=head,
            mr_provider=_mr_provider(),
            curated=None if args.curated == "none" else args.curated,
            first_volvox_version=args.first_volvox_version,
            apply=args.apply,
        )
        print(json.dumps(result, indent=1, default=str))
        return 1 if (result["skipped"] or result.get("skipped_items")) else 0
    if args.command == "import-blob":
        _echo_config()
        result = import_blob(_cms(), _llm_client(), version=args.version,
                             apply=args.apply)
        print(json.dumps(result, indent=1, default=str))
        return 1 if (result["skipped"] or result.get("skipped_items")) else 0
    if args.command == "publish":
        version = None if args.pending else args.version
        if version is None and not args.pending:
            parser.error("either --version or --pending is required")
        result = publish_version(_cms(), version=version, apply=args.apply)
        print(json.dumps(result))
        return 1 if result.get("conflicts") else 0
    if args.command == "attach-covers":
        result = attach_covers(_cms(), version=args.version, apply=args.apply,
                               cover_dir=args.cover_dir, state_path=args.state)
        print(json.dumps(result, indent=1, default=str))
        return 0
    if args.command == "report":
        write_report(_cms(), Path(args.out))
        return 0
    parser.error(f"unknown command {args.command}")


def _echo_config():
    """Make cwd-relative state visible: a wrong cwd silently degrades to
    re-drafting (review minor 4)."""
    decisions = os.environ.get(
        "JIPIPE_CHANGELOG_DECISIONS", ".releases/changelog-decisions")
    skips = os.environ.get(
        "JIPIPE_CHANGELOG_SKIP_LOG", ".releases/import-skips.jsonl")
    print(f"[config] decision cache: {decisions} | skip log: {skips} "
          f"| cwd: {os.getcwd()}")


def _llm_client():
    from release.changelog_llm import ChangelogLlmClient
    store = os.environ.get(
        "JIPIPE_CHANGELOG_DECISIONS", ".releases/changelog-decisions")
    return ChangelogLlmClient(decision_store=store)


def tolerant_mr_provider(provider):
    """GitLab does not know every historical commit the GitHub mirror has
    (verified 2026-12-06: the maven-release-plugin bump commits were never
    pushed). A 404 for a commit means "no MR provenance here" - the unit
    stays unattributed and the flow continues. Server-side failures after
    the client's own retries still fail closed."""

    def wrapper(sha):
        try:
            return provider(sha)
        except GitLabError as error:
            if "status 404" in str(error):
                return []
            raise

    return wrapper


def _mr_provider():
    """Production MR provenance (historical MRs resolve the same way)."""
    from release.gitlab import GitLabClient, gitlab_mr_provider
    token = (os.environ.get("JIPIPE_RELEASE_GITLAB_TOKEN")
             or os.environ.get("GITLAB_API_TOKEN"))
    if not token:
        raise ReleaseError(
            "no GitLab API token: set JIPIPE_RELEASE_GITLAB_TOKEN (or the "
            "CI's GITLAB_API_TOKEN); cannot attribute MRs"
        )
    base_url = os.environ.get(
        "JIPIPE_RELEASE_GITLAB_URL", "https://asb-git.hki-jena.de")
    project_id = os.environ.get("JIPIPE_RELEASE_PROJECT_ID", "131")
    return tolerant_mr_provider(gitlab_mr_provider(
        GitLabClient(base_url=base_url, project_id=project_id, token=token)))


def attach_covers(cms, *, version=None, apply=False, cover_dir=None,
                  state_path=None):
    """Upload the five generic class covers once (ids cached in the state
    file, written incrementally so a crash never duplicates assets) and
    set featured-image on the target items lacking one. version=None
    targets the pending (volvox) items."""
    covers_dir = Path(cover_dir or Path(__file__).parent / "changelog-covers")
    state_path = Path(state_path or ".releases/changelog-covers.json")
    classes = ["highlights", "features", "improvements", "minors", "bugfixes"]
    asset_ids = {}
    if state_path.is_file():
        try:
            asset_ids = json.loads(state_path.read_text())
        except ValueError as error:
            print(f"[warn] covers state file {state_path} is malformed "
                  f"({error}); re-uploading covers", file=sys.stderr)
            asset_ids = {}
    for item_class in classes:
        if item_class in asset_ids:
            continue
        if not apply:
            print(f"[dry-run] would upload cover for {item_class}")
            continue
        path = covers_dir / f"{item_class}.svg"
        asset_ids[item_class] = cms.upload_asset(path, f"{item_class}.svg")
        state_path.parent.mkdir(parents=True, exist_ok=True)
        # atomic write, like the decision cache: a torn state file would
        # re-upload and duplicate assets on the next run (final review
        # minor 3)
        tmp = state_path.with_suffix(".json.tmp")
        tmp.write_text(json.dumps(asset_ids, indent=1, sort_keys=True) + "\n")
        os.replace(tmp, state_path)
    prefix = _version_prefix(version)
    updated = 0
    for item in cms.list_by_slug_prefix("changelog-item", prefix):
        data = item.get("data") or {}
        if data.get("featured-image"):
            continue
        item_class = data.get("class")
        if item_class not in classes:
            continue
        if not apply:
            print(f"[dry-run] would attach the {item_class} cover to "
                  f"{item['slug']}")
            continue
        # merge onto the item's CURRENT data: a concurrent stamp may have
        # set the version between the listing and this wholesale PUT,
        # which would strip it (review M5)
        fresh = cms.find_by_slug("changelog-item", item["slug"])
        data = dict((fresh or {}).get("data") or data)
        if data.get("featured-image"):
            continue
        data["featured-image"] = [asset_ids[item_class]]
        cms.update("changelog-item", item["id"], data)
        updated += 1
    return {"asset_ids": asset_ids, "updated": updated}


def write_report(cms, out_dir):
    """Per-version verification markdown: counts by class, titles, blob
    coverage (blob list entries vs items), images preserved in curated
    items, skipped groups from the sidecar log, a sample summary - the
    publish approval gate reads this."""
    out_dir = Path(out_dir)
    out_dir.mkdir(parents=True, exist_ok=True)
    versions = sorted(
        (release["data"].get("version")
         for release in cms.get_release_items()
         if release["data"].get("version")),
        key=lambda v: [int(p) for p in re.findall(r"\d+", v)][:4] or [0],
        reverse=True,
    )
    skips = _read_skips()
    latest = {}
    for record in skips:
        latest[(record.get("version") or None, record.get("group"))] = record
    summary = ["# Changelog housekeeping verification report", ""]
    for version in versions + [None]:
        prefix = _version_prefix(version)
        items = cms.list_by_slug_prefix("changelog-item", prefix)
        counts = {}
        lines = [f"## {version or 'pending (volvox)'}", ""]
        images = 0
        for item in items:
            data = item.get("data") or {}
            counts[data.get("class")] = counts.get(data.get("class"), 0) + 1
            images += sum(
                1 for node in ((data.get("content") or {}).get("content") or [])
                if isinstance(node, dict) and node.get("type") == "image"
            )
            lines.append(f"- [{data.get('class')}] {data.get('title')} "
                         f"(slug: {item['slug']}, status: {item['status']})")
        lines.insert(1, f"items: {len(items)}, images: {images}, "
                        f"by class: {counts or '{}'}")
        if version is not None:
            blob = (cms.get_release_item(version) or {}).get("data", {}) \
                .get("content") or {}
            blob_entries = _count_list_entries(blob)
            lines.insert(2, f"blob coverage: {blob_entries} list entries in "
                            f"the legacy blob vs {len(items)} items")
        version_skips = [
            record for (v, _), record in sorted(latest.items(), key=str)
            if (v or None) == (version or None) and record.get("reason")
        ]
        if version_skips:
            lines.append("")
            lines.append(f"### skipped groups ({len(version_skips)})")
            for skip in version_skips:
                lines.append(f"- {skip['group']}: {skip['reason']}")
        if items:
            first = items[0].get("data") or {}
            sample = _first_paragraph_text(first)
            if sample:
                lines.append("")
                lines.append(f"sample (\"{first.get('title')}\"): {sample}")
        lines.append("")
        name = "pending.md" if version is None else f"{kebab(version)}.md"
        (out_dir / name).write_text("\n".join(lines))
        summary.append(f"- {version or 'pending'}: {len(items)} items, "
                       f"{images} images")
    (out_dir / "summary.md").write_text("\n".join(summary) + "\n")
    print(f"report written to {out_dir}")
    return out_dir


def _first_paragraph_text(data):
    """The first non-empty paragraph's text; safe against the empty
    content lists the Squidex UI produces on human edits (review N1)."""
    for node in ((data.get("content") or {}).get("content") or []):
        if not isinstance(node, dict) or node.get("type") != "paragraph":
            continue
        parts = [
            child.get("text", "")
            for child in (node.get("content") or [])
            if isinstance(child, dict)
        ]
        text = "".join(parts).strip()
        if text:
            return text
    return ""


def _count_list_entries(blob_doc):
    """List entries (bullet points) in a legacy blob - the coverage baseline."""
    count = 0
    stack = [blob_doc]
    while stack:
        node = stack.pop()
        if not isinstance(node, dict):
            continue
        if node.get("type") in ("bulletList", "orderedList"):
            count += sum(
                1 for child in node.get("content") or []
                if isinstance(child, dict) and child.get("type") == "listItem"
            )
        stack.extend(node.get("content") or [])
    return count


def _read_skips():
    path = Path(os.environ.get(
        "JIPIPE_CHANGELOG_SKIP_LOG", ".releases/import-skips.jsonl"))
    if not path.is_file():
        return []
    records = []
    for line in path.read_text().splitlines():
        if not line.strip():
            continue
        try:
            records.append(json.loads(line))
        except ValueError:
            continue
    return records


if __name__ == "__main__":
    sys.exit(main())
