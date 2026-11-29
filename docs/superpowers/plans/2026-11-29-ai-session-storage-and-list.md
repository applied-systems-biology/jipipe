# AI session storage split and session list UX Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Split the JIPX `ai-sessions` part into one file per session (manifest-inventoried), and rework the session list UX (context menu, double-click/Enter to open, measured title ellipsis).

**Architecture:** The per-session layout reuses the existing manifest parts table (path → part key): one entry per session with key `ai-sessions:<id>`; the legacy exact key `ai-sessions` stays as a read-only tolerance. The workspace writer emits the files, removes the legacy file, and prunes stale session files. The reader merges legacy + per-session parts. The session list panel gets standard desktop list behavior and a context menu wired to the owning assistant panel's lifecycle callbacks.

**Tech Stack:** Java 21, Jackson, JUnit 5, Swing.

**Spec:** `docs/superpowers/specs/2026-11-29-ai-session-storage-and-list-design.md`

## Global Constraints

- No em dashes or en dashes anywhere (code, Javadoc, comments, copy).
- No Swing interaction tests: UI behavior is verified by the owner in the running app. Engine-level tests only, per the project test policy.
- No version bump: the ai-sessions part never shipped in a release (owner ruling). The JIPX `format-version` stays 1; the RO-Crate profile stays 1.0.
- Registration/file-format identifiers are stable string literals.
- The transcript serialization keeps its own plain `ObjectMapper` in `JIPipeAISessionsPart` (the global mapper drops the annotation-free `AcpTranscriptEntry`).
- Launcher tests need `-am`: `mvn -pl jipipe-launcher -am test`; clean stale surefire reports before aggregating.

## Review Focus

- A session file's inner record id differing from its manifest key (id edited by a foreign tool): the record's own id wins; the next save writes it under the new name and prunes the old file. Pinned by the stale-cleanup test in Task 2.
- Blank or unsafe record ids: `sanitizedId` falls back to `session` for blank and replaces every char outside `[A-Za-z0-9._-]`; production ids are UUIDs so sanitization is injective in practice. Pinned by the codec test in Task 1.
- A malformed per-session file (not a JSON object, or not a record): reader fails with the same user-facing corruption dialog as today's part handling, naming the file. Pinned in Task 3.
- Delete while the session's turn streams in another document tab: the shared runtime handle is closed and the other panel shows the closed session. Owner-verified in the app (no Swing tests).
- Double-click into empty list space must not open anything: the row-bounds guard (already the pattern in the panel) applies to the double-click path too. Pinned by the renderer/menu structure review in Task 4 (owner-verified).

---

### Task 1: Per-session codec and key/path helpers in `JIPipeAISessionsPart`

**Files:**
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/api/project/jipx/JIPipeAISessionsPart.java`
- Test: `jipipe-core/src/test/java/org/hkijena/jipipe/api/project/jipx/JIPipeXAISessionsPartCodecTest.java` (create)

**Interfaces:**
- Consumes: existing `JIPipeAISessionsPart` mapper and `AcpSessionRecord`.
- Produces (used by Tasks 2 and 3):
  - `public static final String SESSION_KEY_PREFIX` = `"ai-sessions:"` (build from `PART_KEY + ":"`)
  - `public static String sanitizedId(String recordId)` - every char outside `[A-Za-z0-9._-]` replaced by `_`; blank/null → `"session"`
  - `public static String sessionPartKey(String recordId)` - `SESSION_KEY_PREFIX + sanitizedId(recordId)`
  - `public static String sessionPartPath(String recordId)` - `"project/ai-sessions/" + sanitizedId(recordId) + ".json"`
  - `public static String recordIdFromSessionKey(String partKey)` - the part after `SESSION_KEY_PREFIX`, or `null` when the key is not a session key (exact legacy key included)
  - `public static byte[] writeRecord(AcpSessionRecord record)` - single-record JSON document (pretty-printed, own mapper)
  - `public static AcpSessionRecord readRecord(byte[] bytes)` - parses one record; `UncheckedIOException` on malformed input
  - `public static AcpSessionRecord readRecordFromNode(JsonNode node)` - same from a parsed tree; used by the reader to avoid re-serializing

- [ ] **Step 1: Write the failing test** `JIPipeXAISessionsPartCodecTest`: `sessionPartKey("9a877344-692e-4d03-88fb-09590a2b3e7f")` equals `"ai-sessions:9a877344-692e-4d03-88fb-09590a2b3e7f"`; `recordIdFromSessionKey` inverts it and returns null for the exact key `"ai-sessions"` and for `"graph"`; `sanitizedId("weird/id\\name")` equals `"weird_id_name"` and `sanitizedId("")` equals `"session"`; `writeRecord`/`readRecord` round-trips a record with a one-entry transcript (transcript type and text survive, pinning the own-mapper contract).

- [ ] **Step 2: Run test to verify it fails**

Run: `mvn -pl jipipe-core test -Dtest=JIPipeXAISessionsPartCodecTest -Dsurefire.failIfNoSpecifiedTests=false -o`
Expected: compilation error (methods missing) or FAIL

- [ ] **Step 3: Implement the helpers in `JIPipeAISessionsPart`**

The single-record methods use the same private `MAPPER` as the existing `write`/`readFromNode`.

- [ ] **Step 4: Run test to verify it passes**

Run: `mvn -pl jipipe-core test -Dtest=JIPipeXAISessionsPartCodecTest -Dsurefire.failIfNoSpecifiedTests=false -o`
Expected: PASS

- [ ] **Step 5: Commit**

```bash
git add jipipe-core/src/main/java/org/hkijena/jipipe/api/project/jipx/JIPipeAISessionsPart.java jipipe-core/src/test/java/org/hkijena/jipipe/api/project/jipx/JIPipeXAISessionsPartCodecTest.java
git commit -m "JIPX ai-sessions: per-session part codec and key/path helpers"
```

---

### Task 2: Workspace writes per-session files, prunes legacy and stale files

**Files:**
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/api/project/jipx/JIPipeLocalProjectWorkspace.java` (the `materializeFromModel` ai-sessions block, around lines 100-155)
- Test: `jipipe-core/src/test/java/org/hkijena/jipipe/api/project/jipx/JIPipeXAISessionsPartOrderTest.java` (update: the layout it pins changes)
- Test: `jipipe-core/src/test/java/org/hkijena/jipipe/api/project/jipx/JIPipeXAISessionsSplitStorageTest.java` (create)

**Interfaces:**
- Consumes: Task 1's `sessionPartKey`, `sessionPartPath`, `writeRecord`.
- Produces: a materialized workspace whose manifest lists `ai-sessions:<id>` entries at the ai-sessions position (in `project.getAiSessions()` list order), files under `project/ai-sessions/`, no `project/ai-sessions.json`.

- [ ] **Step 1: Update `JIPipeXAISessionsPartOrderTest` to the new layout**

`emitsAiSessionsPartBetweenCompartmentsAndDocParameters`: assert the manifest maps `project/ai-sessions/s1.json` to `ai-sessions:s1`, that this entry sits directly after `project/compartments.json` and directly before `project/jipipe-doc-parameters.json`, that the file exists and round-trips through `writeRecord`/`readRecord`. Extend `assertPartsOrderWithinPartKeys` so a key starting with `ai-sessions:` counts at the ai-sessions position (index of `PART_KEY` in `PART_KEYS`). `prunesAiSessionsPartAndManifestEntryWhenNoSessions`: additionally assert the `project/ai-sessions/` directory holds no `*.json` files after materializing an empty session list.

- [ ] **Step 2: Write the failing tests in `JIPipeXAISessionsSplitStorageTest`**

Three tests, each driving `new JIPipeLocalProjectWorkspace(dir, project)` + `materializeFromModel(JIPipeProgressInfo.SILENT)` (the pattern of `JIPipeXAISessionsPartOrderTest`):
1. `writesOneFilePerSession`: two records → two files `project/ai-sessions/<id>.json`, each round-trips its own record (id + transcript), manifest has both `ai-sessions:` entries in list order, no `project/ai-sessions.json` exists.
2. `migratesLegacySingleFileOnSave`: pre-plant `project/ai-sessions.json` (bytes from the legacy `JIPipeAISessionsPart.write(List.of(record))`) plus a manifest listing it, then materialize with the same project (session list containing that record's id under the NEW layout expectation: re-create the record via `AcpSessionRecord.create` with the same id) → the legacy file is gone, the per-session file exists, the manifest lists only the `ai-sessions:<id>` entry.
3. `prunesStaleSessionFiles`: materialize with record A, then materialize the same workspace with only record B → `project/ai-sessions/` holds exactly B's file and the manifest lists exactly B's entry.

- [ ] **Step 3: Run the tests to verify they fail**

Run: `mvn -pl jipipe-core test -Dtest='JIPipeXAISessionsPartOrderTest,JIPipeXAISessionsSplitStorageTest' -Dsurefire.failIfNoSpecifiedTests=false -o`
Expected: FAIL (the writer still emits the single legacy part)

- [ ] **Step 4: Implement in `JIPipeLocalProjectWorkspace.materializeFromModel`**

Replace the single-file `Files.write(aiSessionsFile, ...)` block: write one file per record via `JIPipeAISessionsPart.writeRecord`; add one manifest entry per record (`sessionPartPath` → `sessionPartKey`) at the `JIPipeAISessionsPart.PART_KEY` position of the existing `PART_KEYS` loop, in list order. After writing, delete `project/ai-sessions.json` when present and delete `*.json` files under `project/ai-sessions/` whose sanitized id is not in the current record set (the directory is JIPipe-owned; the unknown/payload preservation contract is untouched).

- [ ] **Step 5: Run the tests to verify they pass**

Run: `mvn -pl jipipe-core test -Dtest='JIPipeXAISessionsPartOrderTest,JIPipeXAISessionsSplitStorageTest' -Dsurefire.failIfNoSpecifiedTests=false -o`
Expected: PASS

- [ ] **Step 6: Commit**

```bash
git add jipipe-core/src/main/java/org/hkijena/jipipe/api/project/jipx/JIPipeLocalProjectWorkspace.java jipipe-core/src/test/java/org/hkijena/jipipe/api/project/jipx/JIPipeXAISessionsPartOrderTest.java jipipe-core/src/test/java/org/hkijena/jipipe/api/project/jipx/JIPipeXAISessionsSplitStorageTest.java
git commit -m "JIPX ai-sessions: one file per session, legacy migration, stale-file pruning"
```

---

### Task 3: Reader merges legacy and per-session parts

**Files:**
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/api/project/jipx/JIPipeXProjectReader.java` (the `(e1)` block, around lines 138-149)
- Test: `jipipe-launcher/src/test/java/org/hkijena/jipipe/api/project/jipx/JIPipeXProjectReaderTest.java` (extend)

**Interfaces:**
- Consumes: Task 1's `recordIdFromSessionKey`, `readRecordFromNode`; the reader's existing parts map (from `readParts()`, manifest order) and its corruption-error pattern (`JIPipeValidationRuntimeException`).
- Produces: `project.setAiSessions(...)` populated from both layouts.

- [ ] **Step 1: Write the failing tests** in `JIPipeXProjectReaderTest` (the existing harness builds real `.jipx` zips: manifest + parts + zip4j):
1. `readsPerSessionAiSessionsParts`: a container whose manifest lists two `project/ai-sessions/<id>.json` entries (keys `ai-sessions:<id>`, each file one record object from `writeRecord`) → the reader's project holds both records with transcripts intact.
2. `readsLegacySingleFileAiSessionsPart`: a container with the legacy exact-key entry (`project/ai-sessions.json`, a JSON array from `JIPipeAISessionsPart.write`) → still loads.
3. `rejectsMalformedSessionFile`: a session file containing a JSON array instead of a record object → the reader throws `JIPipeValidationRuntimeException` whose message names the file.

- [ ] **Step 2: Run the tests to verify they fail**

Run: `mvn -pl jipipe-launcher -am test -Dtest=JIPipeXProjectReaderTest -Dsurefire.failIfNoSpecifiedTests=false -o`
Expected: tests 1 and 2 FAIL (session list empty: prefixed keys are ignored), test 3 FAIL (no error raised)

- [ ] **Step 3: Implement in the `(e1)` block of `JIPipeXProjectReader`**

Collect the records: the legacy exact-key part (array, via the existing `readFromNode`) plus every manifest entry whose key passes `recordIdFromSessionKey != null` (single record object via `readRecordFromNode`, in manifest iteration order). Any malformed input throws the existing `JIPipeValidationRuntimeException` corruption error with the offending file named in the message.

- [ ] **Step 4: Run the tests to verify they pass**

Run: `mvn -pl jipipe-launcher -am test -Dtest=JIPipeXProjectReaderTest -Dsurefire.failIfNoSpecifiedTests=false -o`
Expected: PASS

- [ ] **Step 5: Commit**

```bash
git add jipipe-core/src/main/java/org/hkijena/jipipe/api/project/jipx/JIPipeXProjectReader.java jipipe-launcher/src/test/java/org/hkijena/jipipe/api/project/jipx/JIPipeXProjectReaderTest.java
git commit -m "JIPX reader: merge legacy and per-session ai-sessions parts"
```

---

### Task 4: Session list UX (context menu, open interaction, measured ellipsis)

**Files:**
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/ai/assistant/JIPipeDesktopAcpSessionListPanel.java`
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/ai/assistant/JIPipeDesktopAIAssistantPanel.java`

**Interfaces:**
- Consumes: `JIPipeDesktopDialogs.inputText(parent, title, message, initialValue)` (returns `Optional<String>`), `JIPipeDesktopDialogs.confirm(parent, title, message)`, `AcpTranscriptExport` (via the panel's export method), `workbench.getAcpAgentRuntime().getSessions().peekSession(recordId)` + `handle.close()`, the project's `getAiSessions()` (live list) / `setAiSessions`.
- Produces (list panel API for the owning panel):
  - `public void setExportHandler(java.util.function.BiConsumer<AcpSessionRecord, AcpTranscriptExportFormat> handler)`
  - `public void setDeleteHandler(java.util.function.Consumer<AcpSessionRecord> handler)`
  - the existing `setSessionSelectedCallback` becomes the double-click / Enter / Continue target
- Produces (assistant panel): `public void exportTranscript(AcpSessionRecord record, AcpTranscriptExportFormat format)` - the existing `exportTranscript(format)` delegates with `activeRecord`.

- [ ] **Step 1: Renderer ellipsis + tooltip**

In `SessionListCellRenderer.getListCellRendererComponent`: drop the 40-char cut. Compute the available width from measured parts: `list.getWidth()` minus the list's left/right insets, the renderer border's left/right insets, the `IndicatorBar` preferred width (6) and the `BorderLayout` hgap (8). Elide with `SwingUtilities.layoutCompoundLabel(title.getFontMetrics(title.getFont()), titleText, null, 0, 0, 0, 0, new Rectangle(0, 0, available, 1), new Rectangle(), new Rectangle())` and set the returned (possibly clipped) text. Set the FULL title as the renderer panel's tooltip (`setToolTipText(titleText)`); clear it for null records. No character limit anywhere.

- [ ] **Step 2: Open interaction**

Replace the `mouseClicked` open with: left button AND `getClickCount() == 2` AND the existing row-bounds guard → `sessionSelectedCallback.accept(...)`; right button (BUTTON3) with the bounds guard → select the row (`setSelectedIndex`, `ensureIndexIsVisible`) and show the context menu. Add an Enter action to the list's `WHEN_FOCUSED` `InputMap`/`ActionMap` that opens the selected record (no-op when the selection is empty).

- [ ] **Step 3: Context menu**

Build a fresh `JPopupMenu` per invocation: Continue (opens via `sessionSelectedCallback`), Rename... (`JIPipeDesktopDialogs.inputText` prefilled with the current title; a submitted non-blank value calls `record.setTitle`, `getDesktopProjectWorkbench().setProjectModified(true)`, `refresh()`), Export transcript (submenu: JSON, Markdown → `exportHandler.accept(record, format)`; the submenu is absent when no handler is set), Delete (`deleteHandler.accept(record)`; absent when no handler is set).

- [ ] **Step 4: Assistant panel wiring**

Refactor `exportTranscript(AcpTranscriptExportFormat)` into a record-parameterized public method (same body, the record as parameter; the old method delegates with `activeRecord`). In the constructor where `sessionListPanel.setSessionSelectedCallback(this::openSession)` is wired, also set:
- `setExportHandler(this::exportTranscript)`
- `setDeleteHandler(this::deleteSession)`

`deleteSession(record)` (private, EDT): `JIPipeDesktopDialogs.confirm` ("Delete session", names the record title); on confirm: close a live handle via `peekSession(record.getId())` (`handle.close()`), remove the record from `getProject().getAiSessions()` (mutate the live list or copy-modify-`setAiSessions`), reset the panel's active state when `activeRecord` is the deleted record (`activeHandle.set(null)`, `activeRecord = null`, show the list card), `setProjectModified(true)`, `sessionListPanel.refresh()`.

- [ ] **Step 5: Compile and verify the full core suite**

Run: `mvn -pl jipipe-core test -o -q`
Expected: PASS (UI behavior itself is owner-verified; the suite guards the touched engine surfaces)

- [ ] **Step 6: Commit**

```bash
git add jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/ai/assistant/JIPipeDesktopAcpSessionListPanel.java jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/ai/assistant/JIPipeDesktopAIAssistantPanel.java
git commit -m "AI session list: context menu, double-click/Enter open, measured title ellipsis"
```

---

### Task 5: Workflow RO-Crate spec page update (jipipe-cms-website)

**Files:**
- Modify: `/fastdata/src/jipipe-cms-website/src/main/resources/templates/ro_crate_spec.html` (the container-structure section, section 5 "Manifest" area)

**Interfaces:**
- Consumes: the shipped part convention (`project/ai-sessions/<id>.json`, manifest keys `ai-sessions:<id>`).

- [ ] **Step 1: Amend the spec page in place (no version bump)**

In section 5 ("Manifest"), extend the part-file description: JIPipe writes additional container-level parts beyond the monolith slices; as of this version the AI session part is stored as one JSON file per session under `project/ai-sessions/`, one manifest entry per file with part key `ai-sessions:<session-id>`. One sentence noting that older writers used a single `project/ai-sessions.json` array file (readers tolerate it). State that this addition needs no profile version change because the AI session part was never part of a released profile.

- [ ] **Step 2: Commit in the website repo**

```bash
cd /fastdata/src/jipipe-cms-website
git add src/main/resources/templates/ro_crate_spec.html
git commit -m "Workflow RO-Crate spec: document per-session ai-sessions parts, no version bump"
```

---

### Task 6: Full verification

- [ ] **Step 1: Clean the stale surefire reports, run the core suite**

Run: `rm -rf jipipe-core/target/surefire-reports && mvn -pl jipipe-core test -o -q`
Expected: exit 0

- [ ] **Step 2: Run the launcher suite**

Run: `rm -rf jipipe-launcher/target/surefire-reports && mvn -pl jipipe-launcher -am test -o -q`
Expected: exit 0

- [ ] **Step 3: Dash check over the diff**

Run: `git diff origin/HEAD... 2>/dev/null | true; git diff HEAD~5 -- . | grep -cP "\x{2013}|\x{2014}" || true`
Expected: 0

- [ ] **Step 4: Report the commit list; push and MR only after the owner's explicit confirmation**
