# Design: Changelog stamp and release-entry CI (work item #1442)

Date: 2026-12-09
Status: approach chosen in the milestone-9 finalization conversation (option B)
Contract source: jipipe-cms-website `docs/superpowers/specs/2026-12-06-changelog-and-version-archive-design.md`, section 2 (automation contract). That section is the payload and semantics authority; this document is the implementation design for the jipipe side and defers to it on conflicts.

## Intent and why

Structured changelog items accumulate in the CMS as `pending-` drafts, but
nothing stamps them with a released version, publishes them, or creates the
Squidex `release` item. Every stable publication therefore needs the manual
ops scripts (the 6.0.0 transition on 2026-12-07 was manual). This MR lands
the automation so the release machinery finalizes milestone 9 "Release
strategy redesign" and no manual changelog steps remain for future releases.
The imminent stable rollup promotion is the first beneficiary.

## Goals

- A stable publication stamps and publishes exactly the pending items that
  fully belong to it, and creates the Squidex `release` item for the version.
- A scheduled job keeps the pending set current (drafts new pending items from
  merged units) without touching the publication critical path.
- The known Squidex PNG upload bug (`changelog_cms.upload_asset` hardcodes
  `image/svg+xml`) is fixed.
- #1372's last leftover (the artifacts window title literal) rides along.

## Non-goals

- No changes in the jipipe-cms-website repo (its `getLatestRelease`
  lexicographic-ordering note stays tracked in #1442; harmless today).
- No launcher download entries automation (launcher releases are a separate
  line; the field stays editorial).
- No backfill: history through 6.0.0 is already imported and published.

## Anti-goals (failure modes)

- Never block or corrupt a publication: artifact publishing must not depend
  on drafting success, and stamping must be idempotent under job retry.
- Never rewrite slugs (spec rule: slugs are immutable, pending slugs keep
  their prefix forever).
- Never leak pending items into a stable version page: pending payloads keep
  `version` omitted/null (the `data/version/iv eq null` filter contract).

## Constraints

- `release/` Python stays stdlib-only (the CI base image has no PyYAML;
  `cipublish.py` precedent).
- Credentials travel only as masked, protected CI variables. The Squidex
  client `jipipe-website:ci-changelog` must be created out-of-band (Ruman).
- MR contract: branch `1442-changelog-stamp-ci` from master, milestone
  "Release strategy redesign", exactly one label `semver::nobump`.
- Payloads are partitioned (`{"field": {"iv": value}}`); the CI validates its
  own payloads fail-closed before POST; idempotency key is the slug (items)
  or the version field (release items).

## Approaches considered

1. **Bookkeeping-only close**: close #1372/#1373/#1375, re-home #1442's
   remainder into a new issue, close the milestone. Rejected: leaves every
   future release on the manual path; the automation is well-specified and
   the rollup promotion is imminent.
2. **Stamp-time drafting**: draft, stamp and publish in the publication job.
   Rejected: puts LLM latency and the weser proxy's flakiness into the
   critical publication path; the spec deliberately separates the two.
3. **Nightly pending job + stable-flow stamp (chosen; = spec section 2)**:
   drafting runs on a schedule, stamping runs in the stable publication flow.

## The decided how

### 1. `stamp` subcommand (`release/changelog.py`)

- Inputs: `--version` (required), `--repo` (default `.`), `--ledger-ref`
  (default `HEAD`), `--apply` (dry-run default, like every changelog
  subcommand).
- Promoted set: `IntegrationLedger.load_from_git(repo, ref).promoted_source_shas`.
- Candidates: `changelog-item` **Draft** items among this tool's own
  output - listed by the `pending-` slug prefix (every drafted pending
  item carries one; the prefix is the engine's view of its own output,
  the same listing `publish --pending` uses) and filtered to Draft items
  with no `version`. The stamping conflict scan covers everything that
  carries or will carry a version (stampable + heal + already-stamped
  items of earlier promotions), so a draft claiming a sha that any of
  those claims with a different sha set refuses the stamp - a
  permanently partial draft never blocks (review I2 of the 2026-12-09
  branch review). Items left half-stamped by a crash between update and
  publish (Draft with the version set) are healed by re-publishing on
  the retry (review I1).
- Containment rule: an item is stamped iff its **entire** `source-shas` set
  is contained in the promoted set (conservative: a feature ships when all of
  its parts are in; partially promoted items stay pending).
- Action per stamped item, in one step: set `data.version` and `data.order`
  (deterministic: index within the stamped set sorted by class rank, then
  existing order, then slug), then **publish** the item. Stamped-but-draft
  items would be invisible to the site (it queries published content only),
  so stamping without publishing is not a useful intermediate state.
- Idempotent: a re-run finds already-stamped/published items (version field
  plus `source-shas` provenance) and skips them; the overlapping-`source-shas`
  conflict rule of `publish_version` applies fail-closed.
- The existing `publish --pending` stays as the documented manual fallback
  (publishes unstamped pending drafts as-is).

### 2. `release-entry` subcommand (`release/changelog.py`)

- Creates or updates the Squidex `release` item for `--version`: resolve by
  `data/version/iv eq <version>` in any status (the website keys releases by
  the version field, `version desc`; a duplicate version refuses
  fail-closed). The release schema carries no slug field - the
  `slug` in the command's result is a log label only.
- Fields: `version`; `release-date` = publication date (UTC);
  `content` = verbatim copy of the snapshot singleton's `content`
  (copy, not move: the snapshot keeps serving the rolling channel, matching
  the 6.0.0 transition); `summary` = the plain text of the content's first
  paragraph; `downloads` = the version's published GitHub release assets
  mapped by filename (`Win64` -> windows, `macOS` -> macos, `Linux64` ->
  linux, other -> misc), merged per entry by name so hand-added
  `mirrorUrl`/`sha256Url` fields survive a refresh (review M7);
  `launcherVersion` left empty (editorial). A PUT on an already-published
  entry is re-published (Squidex keeps such writes invisible otherwise;
  live finding of #1440 on this instance, review I3).
- Idempotent by version.

### 3. `changelog_cms.py` PNG fix

`upload_asset` derives the multipart part's `Content-Type` from the file
extension (png, jpeg, svg, gif; default `application/octet-stream`) instead of
hardcoding `image/svg+xml` (Squidex rejects PNGs as "malicious SVG"). The
correct multipart shape already exists in the workstation's
`attach_screenshot_covers.py`; port it.

### 4. CI wiring (`.gitlab-ci.yml`)

- **`changelog_pending` job**: schedule-only (`CI_PIPELINE_SOURCE ==
  "schedule"`), on `master`. Steps: compute the range baseline (first-parent
  boundary of `HEAD` against `origin/stable`, via `release_range_base` exposed
  as a small `pending-baseline` subcommand), then
  `import-range --repo . --pending --baseline <sha> --apply`, then
  `attach-covers --pending --apply`. `first-volvox-version` per contract: the
  newest published rolling build (GitHub prerelease tag), master POM `x.y` as
  fallback. A failure is a red scheduled pipeline and retries the next night;
  it never blocks anything.
- **`publish_stable`**: after the GitLab Release step, run
  `stamp --version "$VERSION" --apply` and
  `release-entry --version "$VERSION" --apply` (asset listing via `gh` with
  the existing `GH_TOKEN`). A failure fails the job; `retry: 1` plus full
  idempotency makes the re-run safe.
- New masked, protected variables: `SQUIDEX_CLIENT_SECRET` (client
  `jipipe-website:ci-changelog`, Editor role scoped to `changelog-item`,
  `release`, `snapshot` and assets), `LLM_BASE_URL`, `LLM_API_KEY`,
  `LLM_MODEL` (nightly job only), `SQUIDEX_CMS_URL`
  (default `https://asb-cms.hki-jena.de`).

### 5. Title one-liner (#1372 acceptance criterion 4)

`JIPipeDesktopArtifactManagerUI` titles its frame via
`UIUtils.getWindowTitle("Artifacts")` instead of the literal
`"JIPipe - Artifacts"`.

## Failure posture (spec section 2)

Drafting logs and skips per group, never blocks publishing. Stamping and
release-entry creation are idempotent by slug/version and are retried by
re-running the publish job.

## Tests (non-trivial only)

- Stamp containment partition (stamp vs stay-pending), deterministic order
  assignment, and idempotent re-run, as pure logic over (pending items,
  promoted sha set) in `release/tests/` (existing pattern).
- Release-entry download mapping (filename -> operating system) and payload
  validation, fail-closed on a missing version.
- Content-type mapping helper.
- No Swing/UI tests: the title fix is verified by eye in the running app
  (repo test policy).

## Rollout order

1. This MR merges (this design doc and the plan ride on the branch).
2. Ruman (out-of-band): create the Squidex client `jipipe-website:ci-changelog`;
   set the CI variables; create the nightly schedule for `changelog_pending`.
3. First scheduled run green: the pending set starts accumulating for the
   next release.
4. Next stable promotion stamps, publishes and creates its release entry
   automatically; verify the rendered page.
5. Close #1442, then close milestone 9. #1372/#1373/#1375 close at MR time
   with evidence comments.

## Deferred minors

- jipipe-cms-website `getLatestRelease` semantic ordering: harmless today
  (templates do not use it), tracked in #1442's notes, different repo - not
  this MR.

## Left to the builder

- Exact subcommand flag ergonomics; snapshot/release schema access through
  the generic `SquidexClient`; the `pending-baseline` helper shape; whether
  the pipeline schedule is created via the GitLab API or the UI.
