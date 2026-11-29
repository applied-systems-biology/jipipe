# AI session storage split and session list UX

Date: 2026-11-29. Status: approved (approach A picked by the owner; the
session-list design below was proposed in the same message and not
corrected).

## Intent and why

A single small AI session (the blob test session) bloats the project
container's `ai-sessions` part to 600 KB because every record embeds its
full transcript and all records share one JSON file. The file grows with
every session and every turn, and the whole array is rewritten on each
save. Before the branch merges, the storage splits into multiple files.
The same round fixes three session-list UX gaps the owner hit: right-click
opens the session instead of offering actions, the title is truncated at a
hardcoded 40 characters (violates the measure-don't-assume rule), and a
single click opens the session.

## Goals

- One file per AI session in the JIPX container; no monolithic
  ai-sessions JSON.
- Old containers (single-file `ai-sessions` part) keep loading.
- Saving a loaded legacy container migrates it (legacy file removed).
- Session list: context menu (Continue, Rename, Export transcript,
  Delete), double-click / Enter to open, single click selects only,
  measured title ellipsis with the full title as tooltip.
- The Workflow RO-Crate spec page (jipipe-cms-website) documents the
  per-session part convention.

## Non-goals

- No transcript trimming or compression (the 600 KB per session is the
  transcript's real size; lossy storage is a separate decision).
- No lazy transcript loading (all sessions load with the project, as
  today).
- No version bump of the RO-Crate profile or the JIPX format version:
  the ai-sessions part never shipped in a release (owner ruling,
  "override versioning bump because uses not yet released").

## Constraints

- The manifest's parts table (zip entry path to part key) stays the
  single inventory of container parts; unknown-entry preservation is
  untouched.
- The transcript serialization contract (own mapper in
  `JIPipeAISessionsPart`, because the global mapper would drop the
  transcript) carries over unchanged.
- Deleting a session must not leave its file in the saved container.

## Approaches

- **A (picked): per-session files in the manifest.** One file per
  record, `project/ai-sessions/<session-id>.json` (the full record
  including transcript). One manifest parts-table entry per file, part
  key `ai-sessions:<session-id>`. The reader collects every
  `ai-sessions:`-prefixed part plus the legacy exact-key part. The
  writer removes the legacy file and stale per-session files of deleted
  sessions. Chosen because the manifest stays the single source of
  truth, the RO-Crate inventory story stays intact, and there is no
  second source of truth to drift.
- **B (rejected): index file + per-session transcript files.** Faster
  index read and a path to lazy loading later, but two sources of truth
  (index vs files) and the manifest no longer inventories the sessions,
  working against the profile's container-inventory rule.

## Decided how

- Part key convention: `ai-sessions:<session-id>`; the exact key
  `ai-sessions` keeps meaning the legacy single-file part (read
  tolerance only, never written again).
- Filename: the record id, sanitized to `[A-Za-z0-9._-]` (defensive;
  production ids are UUIDs).
- `assembleParts` needs no change (it assembles only the fixed
  PART_KEYS list, so prefixed keys never enter the monolith tree).
- Workspace materialization writes one file per current record, drops
  the legacy `project/ai-sessions.json` when present, and removes
  `project/ai-sessions/*.json` files whose id is not in the current
  record set (that directory is JIPipe-owned; the unknown/payload
  preservation contract is not affected).
- Reader: sessions = legacy part (if present) + every
  `ai-sessions:`-prefixed part; a malformed session file gets the same
  user-facing corruption error as today's part handling.
- List UX: single click selects; double-click and Enter open; right-click
  selects the row and opens the menu (Continue, Rename..., Export
  transcript > JSON / Markdown, Delete). Rename is a one-line dialog;
  Delete confirms, removes the record, closes a live runtime handle
  (`peekSession`), and the showing panel falls back to the list card.
  Export goes through `AcpTranscriptExport` parameterized by the row's
  record (the panel's current export is active-record-bound).
- Title: no character limit; the renderer measures the available width
  (list width minus indicator bar, insets, and gap) with the title
  label's FontMetrics via `SwingUtilities.layoutCompoundLabel` and
  elides only on real overflow; tooltip carries the full title.
- Spec update: the spec page's container-structure section gains the
  ai-sessions convention (container-level parts beyond the monolith
  slices, per-session files, manifest keys), edited in place, no version
  bump.

## Left to the builder

- Exact wording and placement of the spec-page amendment.
- Test split across jipipe-core (storage round-trip, legacy tolerance,
  migration, stale-file cleanup) - UI behavior is verified by the owner
  in the running app (no Swing interaction tests).
