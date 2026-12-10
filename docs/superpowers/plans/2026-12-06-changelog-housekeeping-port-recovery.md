# Changelog Housekeeping: Port + Recovery (work item #9 follow-up) Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:executing-plans to implement this plan task-by-task (native mode, per user choice). Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Replace the hand-written rich-text changelog blobs with the structured `changelog-item` system for **all** released versions (git-derived items + curated highlights), then recover 5.3.0 -> 6.0.0 as pending items. Draft-first cutover: nothing goes live until a per-release verification report is approved.

**Architecture:** A housekeeping module in the release controller (`RGerst/jipipe`, checkout `/fastdata/src/jipipe-3`, package `release/`): a stdlib-only Squidex content client, an OpenAI-compatible LLM client with a digest-keyed decision cache (pi.py pattern), and a porting engine that reuses `UnitEnumerator`/`AttributionResolver` over a **dedicated bare git mirror** (the user's checkout is never touched). Ops phases run the engine inside **podman** with credentials injected from the local `opencode.jsonc` / Squidex secret files (values never printed or committed). Imports create **unpublished** items; an explicit, guarded publish step goes live only after approval.

**Tech Stack:** Python 3 stdlib only (CI image has no PyYAML; `cipublish.py` precedent), pytest (existing `release/tests` tree), podman 5.7.0, Squidex Content/Assets APIs, GitHub tags as the historical baseline source.

**Spec:** `/fastdata/src/jipipe-cms-website/docs/superpowers/specs/2026-12-06-changelog-and-version-archive-design.md` - section 2 (payload contract), section 5 as revised 2026-12-06 (git-first, draft-first), rollout step 4.

**Recon facts this plan is built on (verified 2026-12-06):**
- All 27 `pom-jipipe-*` tags exist on the GitHub remote (`https://github.com/applied-systems-biology/jipipe.git`, configured as remote `github` in `/fastdata/src/jipipe`); local history is complete (not shallow); 0 tags exist locally or on the GitLab origin.
- `AttributionResolver(repo, mr_provider).resolve_all(baseline, head)` -> `{sha: Attribution}` with `issue_iids`, `mr_iids`, `milestone_ids`, `flags`; `UnitEnumerator(repo, mr_provider).enumerate(baseline, head)` -> `IntegrationUnit` list; both raise `ReleaseError` when the baseline is not an ancestor of head.
- The production `mr_provider` construction lives in the release controller (see where `AttributionResolver`/`UnitEnumerator` are constructed outside tests; reuse it).
- jipipe-3 MR contract (AGENTS.md): branch `<issue-id>-<kebab>` from master, work item(s) linked in the MR description must carry an OPEN project milestone, exactly one `semver::*` label (`semver::nobump` for `release/` changes), no worktrees, no em/en dashes in code or comments, tests must pass `python3 -m pytest release/tests -q` (CI job `release_controller_test`).
- The existing CMS `release` items: 23 published items (1.72.0 - 5.3.0) with rich-text blobs; image nodes carry full asset URLs.
- The `changelog-item` schema: unique slug index (behaviorally verified), `version`/`class`/`featured-image`/`source-shas`/`work-item-url`/`commit-url` fields as deployed (`docs/superpowers/squidex/changelog-item.schema.json` in jipipe-cms-website).

## Global Constraints

- **Draft-first:** imports create items WITHOUT `?publish=true`. The website's queries filter `status eq 'Published'`, so the live site keeps showing legacy blobs until the publish step. Publishing happens only in Task 8/9 after explicit user approval.
- **No host-side secret exposure:** LLM credentials are extracted from `~/.config/opencode/opencode.jsonc` by the runner into a 0600 env file; Squidex ops credentials from `/home/ruman/tmp/squidex-secret.txt`. Secret values are never echoed, logged, committed, or passed as CLI arguments (visible in `ps`); they travel only via env inside the podman container.
- **User's checkout is sacred:** all git archaeology runs against a dedicated bare mirror in the plan workspace; nothing writes into `/fastdata/src/jipipe` or `/fastdata/src/jipipe-3` except the tooling branch commits in jipipe-3 itself.
- **Payload contract (spec section 2):** partitioned fields `{"field": {"iv": value}}`; pending items OMIT `version` (never `""`); title/slug/class validated before POST, violating items skipped + logged (fail-closed); slug is the idempotency key (unique index).
- **Slug scheme:** ported git-derived items `<version>-<kebab-title>`; curated highlight item `<version>-highlights`; blob-parsed items `<version>-<kebab-title>`; recovery items `pending-<iid>-<kebab>` (issue iid, else `mr<iid>`). Upsert-by-slug: existing slug -> update, never duplicate.
- **Mutation safety:** every CLI subcommand that writes runs dry-run by default; mutations require `--apply` (script-safety rule; the dry-run prints exactly what would be created/updated/published).
- **Publish guard:** the publish subcommand only touches items whose slug starts with this tool's prefixes AND whose status is `Draft`; anything else is refused.
- **jipipe-3 test policy:** tests cover non-trivial contracts only (idempotency, fail-closed, grouping, ordering); no getter/shape re-statements. Python code contains no em/en dashes.
- **Verification:** every command verified by exit code (plan-9 lesson: never grep-only loops).
- Branch/MR work happens in `/fastdata/src/jipipe-3` in place (no worktree, per its AGENTS.md). NOTE: this checkout will sit on the tooling branch during the ops phases; if Ruman needs it for Java work meanwhile, coordinate before switching branches.

## Review Focus

1. **Secret hygiene:** no code path prints, logs, or persists credential values; credentials enter the container only via env file (0600) mounted/`--env-file`; no secrets in CLI argv.
2. **Draft-only until guarded publish:** `create_draft` never sends `?publish=true`; the publish path refuses items outside the tool's slug prefixes or in any status other than `Draft`; no code path deletes CMS content.
3. **Idempotency:** re-running any import produces updates, never duplicates (upsert-by-slug); proven by test AND by a live re-run of one version.
4. **Payload contract:** pending items omit `version`; partitioned payloads; pre-POST validation with fail-closed skip + log (spec section 2).
5. **Content fidelity:** curated items copy the blob's TipTap nodes verbatim (image nodes survive bit-exact); git-derived content wraps LLM paragraph strings into a TipTap doc via JSON encoding (no HTML string concatenation); the OData/URL layer URL-encodes query parameters.
6. **Baseline integrity:** `import-range` refuses a version whose baseline is not an ancestor of its head (ReleaseError surfaces per version, version downgraded in the mapping, never silently skipped).

---

### Task 1: Work item, branch, docs (jipipe-3)

**Files:**
- Branch: `<issue-id>-changelog-housekeeping` cut from `master` in `/fastdata/src/jipipe-3`

- [ ] **Step 1: Create the GitLab work item** in `RGerst/jipipe` ("Changelog housekeeping: structured changelogs for all releases + 5.3.0..6.0.0 recovery"), assign an OPEN project milestone (list milestones first; the MR gate requires one), note its iid.

- [ ] **Step 2: Cut the branch** from `master` in `/fastdata/src/jipipe-3` (confirm clean status first; coordinate with Ruman about the checkout, see Global Constraints). Copy this plan file into `docs/superpowers/plans/` of jipipe-3 for traceability, commit: `docs: changelog housekeeping plan (<issue-id>)`.

### Task 2: Squidex content client `release/changelog_cms.py` (TDD)

**Files:**
- Create: `release/changelog_cms.py`
- Test: `release/tests/test_changelog_cms.py` (FakeTransport idiom, mirroring `test_gitlab_client.py`)

**Interfaces:**
- `class SquidexCmsError(RuntimeError)`
- `class SquidexCmsClient(base_url, app, client_id, client_secret, transport=None)`; env fallbacks `SQUIDEX_BASE_URL` (default `https://asb-cms.hki-jena.de`), `SQUIDEX_APP` (default `jipipe-website`), `SQUIDEX_CLIENT_ID`, `SQUIDEX_CLIENT_SECRET` (required - constructor fails closed if missing and no args).
  - `find_by_slug(schema, slug)` -> item dict or None (OData `data/slug/iv eq '<escaped>'`, quote-doubled; URL-encoded query)
  - `create_draft(schema, data)` -> item dict; **no `?publish=true`**; payloads partitioned
  - `update(schema, item_id, data)` -> item dict
  - `publish(schema, item_id)` -> None (PUT `.../publish`)
  - `get_release_items()` -> list of published `release` items (orderby version)
  - `get_release_item(version)` -> dict or None (filter `data/version/iv eq '<escaped>'`)
  - `get_snapshot_item()` -> dict or None
  - `upload_asset(file_path, file_name)` -> asset id (multipart POST; used once for the 5 generic covers)
- `flatten(data)` / `partition(data)` helpers for the `{"field": {"iv": v}}` shape.

- [ ] **Step 1: Write failing tests** (non-trivial contracts only): upsert helper `create_or_update` does create-then-update on second call (assert one POST + one PUT via FakeTransport calls); `create_draft` asserts the URL contains NO `publish` query param and the body is partitioned; `find_by_slug` asserts single-quoted escaping of a `'`-containing slug and URL-encoded query; HTTP 400 -> `SquidexCmsError` carrying a body excerpt; publish asserts the `.../publish` PUT path.
- [ ] **Step 2: RED** - `python3 -m pytest release/tests/test_changelog_cms.py -q`; expect import error. Check exit code.
- [ ] **Step 3: GREEN** - implement per Interfaces; token cached in-memory until expiry.
- [ ] **Step 4: GREEN verified** - same command, exit 0.
- [ ] **Step 5: Commit** - `feat: squidex content client for changelog housekeeping`

### Task 3: LLM drafting client `release/changelog_llm.py` (TDD)

**Files:**
- Create: `release/changelog_llm.py`
- Test: `release/tests/test_changelog_llm.py`

**Interfaces:**
- `class LlmError(RuntimeError)`
- `class ChangelogLlmClient(base_url, api_key, model, transport=None, decision_store=None)`; env `LLM_BASE_URL`, `LLM_API_KEY`, `LLM_MODEL` (required, fail-closed).
  - `draft_group(*, version, group)` -> list of validated item dicts. `group` = `{"key": str, "issue_iids": [...], "mr_iids": [...], "units": [{"sha", "subject", "body", "kind"}]}`.
  - `draft_blob(*, version, blob_doc)` -> list of validated item dicts (blob-parsing mode; `blob_doc` is the release item's TipTap content JSON serialized compactly into the prompt).
- **Validated item shape** (fail-closed validation before returning): `item_class` in `{highlights, features, improvements, minors, bugfixes}`, `title` (3..120 chars), `summary` (<= 280 chars), `content_paragraphs` (1..6 plain strings; commit refs/paths stay plain text), `content_bullets` (optional list of plain strings). Any violation -> `LlmError` (caller skips + logs; never partial items).
- **Decision cache:** mirror pi.py's record convention (read `release/pi.py` first: record = `{input_digest, decision, command}` keyed by sha256 of the canonical input; store under `<decision_store>/<digest>.json`, default `.releases/changelog-decisions/`). A cache hit skips the HTTP call entirely; a malformed LLM response is NOT cached (retry after a fix must re-draft).
- One retry on transient transport errors; response JSON extracted from possible code fences; temperature 0.

- [ ] **Step 1: Failing tests**: valid response -> parsed + validated items; malformed JSON -> `LlmError`; item missing `summary` -> `LlmError` (whole call fails closed, not partial); cache hit -> no transport call (assert via FakeTransport call count); unknown `item_class` value -> `LlmError`.
- [ ] **Step 2: RED** (import error), **Step 3: GREEN**, **Step 4: verified** (exit codes).
- [ ] **Step 5: Commit** - `feat: llm drafting client with digest-keyed decision cache`

### Task 4: Porting engine + CLI `release/changelog.py` (TDD)

**Files:**
- Create: `release/changelog.py` (argparse CLI `python3 -m release.changelog`), `release/changelog-covers/` (5 SVGs: `highlights`, `features`, `improvements`, `minors`, `bugfixes` - simple branded cards, JIPipe palette, class name text)
- Test: `release/tests/test_changelog_housekeeping.py` (fixture git repo builder, mirroring `test_units.py`'s idiom; fake cms + fake llm)

**Interfaces:**
- `kebab(text)` -> lowercase kebab (slug-pattern safe).
- `wrap_tiptap(paragraphs, bullets)` -> TipTap doc dict (paragraphs; optional bulletList). JSON-encoded strings, no HTML assembly.
- `group_units(units_with_attribution)` -> ordered groups: by issue iid (units sharing an issue merge, order by first unit's `order`); units without issues group per MR iid; key `pending-<iid>` / `pending-mr<iid>` naming input.
- `slug_for(version, group_or_title)` -> `pending-<iid>-<kebab>` when `version is None` else `<version>-<kebab>`.
- `plan_source(repo, cms_client)` -> list of rows `{version, tag, tag_found, baseline_tag, baseline_ok, unit_count, issue_count}` for every CMS release version (descending) + the recovery row (`5.3.0..HEAD`). `baseline_ok` = tag is ancestor of head (never raises; catches `ReleaseError` per version).
- `import_range(repo, cms, llm, *, version, baseline, head, curated=None, first_volvox_version=None, apply=False)`:
  - `resolve_all(baseline, head)` -> groups; LLM-draft per group; build items with `title`, `summary`, `content` (wrap_tiptap), `class`, `slug`, `version` (OMITTED when None), `first-volvox-version` (when given), `work-item-url` (`https://asb-git.hki-jena.de/RGerst/jipipe/-/work_items/<iid>`, first issue), `commit-url` (`.../-/commit/<first-sha>`), `source-shas` (space-joined group SHAs); upsert each (`--apply`), else print the plan.
  - `curated="highlights"` (default for ported versions): copy the blob's leading showcase TipTap nodes VERBATIM (deep-copy of the doc's initial nodes up to the first heading) into one item, class `highlights`, slug `<version>-highlights`, image nodes untouched.
  - LLM failure on one group: log + skip that group, continue (fail-closed per item).
- `import_blob(cms, llm, *, version, apply=False)`: full blob parse fallback (LLM structures the blob into items; classes from headings; images preserved by copying the original nodes for sections that contain them).
- `attach_covers(cms, *, version=None, apply=False)`: ensure the 5 generic covers exist as assets (upload once; record asset ids in `<workspace>/.releases/changelog-covers.json`; reuse on re-runs); set `featured-image` (asset id array) on the version's items lacking one.
- `publish_version(cms, *, version, apply=False)`: publish Draft items whose slug starts with `<version>-` (ported) or, for `version="pending"`, `pending-`; refuses anything else.
- `report(cms, repo, out_dir)` -> markdown per version: item counts by class, titles, blob-coverage (blob list-entry count vs item count), image counts in curated items, groups skipped with reasons, sample item bodies; plus a summary table.
- Subcommands: `plan-source`, `import-range`, `import-blob`, `attach-covers`, `publish`, `report`. All mutations dry-run without `--apply`.

- [ ] **Step 1: Failing tests** (non-trivial only): grouping merges multi-unit issues into one group and keeps MR-only units separate; `slug_for` both forms; `wrap_tiptap` produces `doc > paragraph > text` and escapes strings via json (assert round-trip); `import_range` end-to-end against a fixture repo (2 units, one issue) with fake llm+cms: `--apply` creates exactly the expected items with partitioned payloads, `source-shas` and provenance filled, `version` omitted for the pending case; re-run -> updates not duplicates (assert cms call counts); LLM garbage on one group -> other group still imported + skip logged; curated copy preserves an image node byte-exact (fixture blob with image node); baseline-not-ancestor -> `ReleaseError` propagates (refusal, not skip); publish guard refuses a Draft item with a foreign slug.
- [ ] **Step 2: RED**, **Step 3: GREEN**, **Step 4: full release suite** `python3 -m pytest release/tests -q` exit 0.
- [ ] **Step 5: Commit** - `feat: changelog housekeeping engine and CLI`

### Task 5: Source mapping (ops, read-only)

- [ ] **Step 1: Bare mirror** in the plan workspace: `git clone --mirror https://github.com/applied-systems-biology/jipipe.git <workspace>/jipipe.git` (includes tags; one-time; check size, report if > 5 GB).
- [ ] **Step 2: Run `plan-source`** inside podman against the mirror (dry-run by nature). Note: `mirror` clone's HEAD/refs layout differs from a normal clone - the runner passes the mirror path and `HEAD` resolves via the mirror's default branch; verify `plan-source` finds master before proceeding.
- [ ] **Step 3: Present the mapping table** to Ruman: per version, git-derived+highlights vs blob-only, unit/issue counts, the recovery range size. Approve or adjust (e.g. skip curated for thin blobs - rule: curated only when the blob has a distinct showcase section AND >= 2 image nodes or >= 1 heading structure).

### Task 6: Draft imports - port (ops, podman)

**Files:**
- Create (in jipipe-3 branch): `release/changelog-podman.sh`, `release/Containerfile` (python:3.12-slim + git; nothing else)

- [ ] **Step 1: Runner**: `release/changelog-podman.sh <args...>` builds the image once, extracts `LLM_BASE_URL/LLM_API_KEY/LLM_MODEL` from `~/.config/opencode/opencode.jsonc` and `SQUIDEX_CLIENT_ID/SECRET` from `/home/ruman/tmp/squidex-secret.txt` (client id `jipipe-website:opencode`) into a 0600 env file under the workspace, mounts the bare mirror (ro), the jipipe-3 `release/` tree (ro), and a rw workdir, then execs `python3 -m release.changelog "$@"`. Env file removed on exit. No secret value is ever echoed (verify by grepping the script's own output in a smoke run).
- [ ] **Step 2: Smoke**: one small version first (e.g. `1.75.2`): `import-range --version 1.75.2 --apply`, then query the CMS: drafts exist (status Draft, NOT published), `changelog-item` published count unchanged; re-run the same import -> update-not-duplicate (live idempotency proof for Review Focus 3).
- [ ] **Step 3: Full port run** per the approved mapping, version by version (background, resumable via the decision cache; expect roughly 500-1500 LLM calls total across all versions - run in batches, log per-version progress).
- [ ] **Step 4: Commit** the runner + Containerfile: `feat: podman runner for changelog housekeeping`

### Task 7: Verification report + approval (ops)

- [ ] **Step 1: Generate `report`** into the workspace; summarize to Ruman: per version - counts by class, coverage vs blob, skipped groups, curated highlights preserved (image counts), sample items.
- [ ] **Step 2: Ruman reviews** (report + optional CMS spot-checks); collect corrections; re-run affected imports (upsert makes fixes cheap); iterate until approved. Record the approval per version.

### Task 8: Publish + live verification (ops)

- [ ] **Step 1: Publish** approved versions via `publish --version <v> --apply` (guarded; Draft-only, own slugs only).
- [ ] **Step 2: Live verify**: run the cms-website locally (`mvn spring-boot:run` in `/fastdata/src/jipipe-cms-website` on `master`) and check: `/download/<v>` renders the changelog panel (markers `changelog-panel`, `changelog-highlight` where applicable) and NO legacy blob text; versions not yet published still show their blobs; `/versions` shows the new changelog counts. Fallback if local run is blocked by config: verify via Squidex API that items are Published + per-version queries return them (data-level floor), and note the gap.
- [ ] **Step 3: Fix anything found** (website fixes = small branch/MR in jipipe-cms-website; data fixes = re-import).

### Task 9: Recovery 5.3.0 -> 6.0.0 (ops)

- [ ] **Step 1: `import-range --pending --baseline pom-jipipe-5.3.0 --head HEAD --apply`** on the mirror (`--pending` maps to `version=None`: items omit `version`, slugs `pending-<iid>-<kebab>`, `first-volvox-version` from the snapshot singleton's version when available, `source-shas` + provenance filled). Report + Ruman approval, then `publish --version pending --apply`.
- [ ] **Step 2: Verify the volvox page**: pending items render under "Changes since stable 5.3.0" (spring-boot:run check or API floor as in Task 8). The snapshot blob stays until this publish replaces it.
- [ ] **Step 3: Note for 6.0.0**: the stamping of these items requires Plan C (CI stamping step) to be live before 6.0.0 ships - restate in the close-out.

### Task 10: Merge request + close-out

- [ ] **Step 1: Push the branch; open the MR** into `master` referencing the work item (milestone attached) with exactly one `semver::nobump` label; MR pipeline (`release_controller_test`) must pass. Merge after the ops validation (Tasks 5-9) proved the tooling; delete the branch after merge.
- [ ] **Step 2: Close-out**: update the design doc rollout (housekeeping done), record rulings + deferred minors resolution in the ledger, summarize: what went live, what remains (Plan C before 6.0.0 ships).

## Deferred minors

- (empty - record here during execution; resolve before the MR merge per policy)
