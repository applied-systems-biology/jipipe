# Wave D (#1419) Implementation Plan: persistent history (time machine) in the .jipx container

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Every save of a .jipx project appends a content-addressed history snapshot to a reserved `history/` slot inside the container; a timeline in the project window and a time-machine restore dialog (selectable diff tree, preview, restore selection/all/into-new-project) make it usable; agents get a snapshot operation, persistent entries in `list_history`, and snapshot diffs.

**Architecture:** Headless first (Tasks 1-5 in jipipe-core): a project-owned persistent history store (manifest + content-addressed objects/trees, retention cap, queued pre-restore snapshot), snapshot materialization sliced from the same parts the save writes, writer/reader integration with the container round-trip contract, a selective-restore engine that reuses the C1 differ, and the agent surface. Then one desktop task: the timeline tab, the time-machine dialog, and the producer wiring. A final task runs the gates and the deferred-minors sweep.

**Tech Stack:** Java 21, Maven (`-o`), Swing (desktop, verified by eye), JUnit 5, the C1 engine (`org.hkijena.jipipe.api.history[.diff]`), the .jipx container (`api/project/jipx`, `api/project/io`), the automation layer.

**Spec:** docs/superpowers/specs/2026-12-01-undo-redo-history-redesign-design.md - sections 7 (the `history/` slot) and 8 (time-machine dialog); section 6's read-access and guidance paragraphs; section 1's entry-id sentence. Recon (read before implementing): `.superpowers/sdd/2026-12-04-undo-redo-history-wave-d/recon-container-io.md` and `recon-journal-dock-automation.md` (exact paths, signatures, line numbers).

## Global Constraints

- Registration ids and format ids are stable string literals, never code-derived (`"snapshot"`, format id `"jipipe-document-history"`, version 1).
- No em dashes or en dashes anywhere in code, Javadoc, comments, user-facing strings, or commit messages.
- No assumed text sizes in new UI: measure or use fixed sizes only as gaps; dialogs may use sensible fixed sizes. Swing structure is verified by the user by eye; tests cover headless logic only.
- Never pin exact live-registry sizes; curated ship sets (e.g. `EXPECTED_CORE_OPERATION_IDS`) excepted. Tests use public API only, no reflection.
- Maven offline: `mvn -o ...`. Full gate: `mvn -o -pl jipipe-core clean test` (baseline after C2: 2654 tests, 0 failures, 2 pre-existing environment skips).
- Never `git add -A`; stage exactly the files touched. No worktrees: work in the primary checkout. Branch: `1419-persistent-history-time-machine`. MR closes #1419; parent #1332 then has all waves landed.
- `history/` stays OUT of the manifest parts table (`JIPipeProjectParts.PART_KEYS`) and out of the crate entity list; history entries are never RO-Crate entities. Objects use the FLAT layout `history/objects/<sha256>` (not the backup store's sharded layout).
- `.jip` projects: no persistent history anywhere (legacy writer never appends, reader never reads, timeline surfaces hidden). The timer-based backup system stays as-is (the append must NOT live inside `materializeFromModel`, which backups share).
- Session undo stacks are never persisted; undo stays session-scoped (spec non-goal). The session journal (`JIPipeProjectHistoryJournal`) keeps its C2 behavior and its pinned refusal/entry-name strings verbatim.
- Every successful `.jipx` save appends exactly one snapshot (save-with-no-changes included; dedup makes it cheap). The save snapshot is sliced from the SAME materialization the save writes - no second full-project serialization on the save path.
- Round trip: existing history entries are preserved verbatim (append-only); the byte-fixpoint container gates are updated to normalize the `history/` slot out of byte comparisons and instead assert history append-only behavior (deliberate contract-gate change, flagged to the user).
- Retention: no age-based thinning; one optional cap `persistent-history-max-snapshots` (default 200, 0 = unlimited); after trimming, unreferenced objects/trees are garbage-collected; the user can clear history manually.
- Restore into the live project never destroys the pre-restore state: it is queued into the history stream for the next save (skipped when its tree hash equals the newest entry's); time-machine restore is a document-level jump that resets the session undo stacks; restore stays UI-only for agents.

## Design decisions (rulings, binding unless the user amends)

1. **Two axes, one id space.** The session journal (deltas, undo/redo, dock) stays exactly as C2 delivered. The persistent document history is a NEW project-owned store: full-state snapshots, never deltas, never appended to the journal's entry list (the journal's restore/diff methods refuse foreign snapshot objects by design). Persistent entries get fresh UUID ids in the same engine namespace; ids are stable across reopen (the container manifest is the source of truth). That delivers the spec's "entry ids ... carry into the persistent manifest, so agents and UI can reference the same entry".
2. **The single container funnel is `JIPipeXProjectWriter.writeWithViolations`** (recon-container-io 3: the GUI save calls it directly, bypassing `JIPipeProject.saveProject(Path)`). The history append runs inside its `synchronized (workspace)` block, between `materializeFromModel` (L332) and `zipWorkspace` (L360). Container-level atomicity is inherited from the existing `.jipx.part` + `Files.move` sequence.
3. **Snapshot tree paths** (tree = `{path -> object hash}`): `graph/nodes/<uuid>`, `graph/edges/<edge-key>`, `compartment-graph/nodes/<uuid>`, `compartment-graph/edges/<edge-key>` sliced from the materialized `project/graph.json` / `project/compartments.json` part files, plus one whole-document object per remaining part document: `metadata`, `dependencies`, `runtime-partitions`, `run-sets`, `settings`, `additional-metadata`, `jipipe:doc:parameters`. No `ai-sessions` (session artifacts, not document state).
4. **Object bytes are canonical compact JSON** (UTF-8, `JsonUtils`-serialized subtree, no pretty print); trees and the history manifest are compact JSON too. Hash = SHA-256 hex via `HexFormat` (backup-store precedent). Same content must produce the same hash (dedup test pins byte-stability).
5. **One materialization path, two triggers:** saves slice the part files the writer just wrote (zero second serialization); manual/agent snapshots call `JIPipeProjectParts.sliceParts(project)` (an explicit serialization is inherent to a mid-session snapshot). The engine's `JIPipeGraphState.capture` maps and the sliced node objects must be equivalent - pinned by test (Review Focus 2).
6. **Selective restore needs no state factory:** the delta is hand-built from public API - `JIPipeProjectState.capture(project)` for the live side, the snapshot's objects for the target side, `JIPipeGraphElementChange`/`JIPipeGraphDelta`/`JIPipeProjectDelta` public constructors - then `JIPipeGraphDiffer.validate` + `applyToProject`. Snapshot-vs-live and snapshot-vs-snapshot diffs DO need state construction: add one public static `assemble` factory on `JIPipeGraphState` (documented; the package-private constructor stays).
7. **The document jump lives in the journal:** a new journal method applies the (validated) delta inside the `isApplying()` echo-suppression scope, then `clear()`s the journal (spec: "starts a fresh editing session (undo stacks reset)"). The pre-restore state is queued into the persistent store by the caller BEFORE the jump; the jump also flushes parameter history first (the C2 funnel rule). Session-level restores (`goToSnapshot` via the dock) are unchanged and do NOT queue persistent snapshots.
8. **Preview rendering = structured change list.** The time-machine dialog's right pane renders per-context summary groups (`JIPipeDeltaSummaries`) plus a per-element detail list; canvas embedding is NOT built (the spec explicitly allows the fallback: "falls back to a structured change list if canvas embedding is disproportionate"). Canvas embedding can be added later behind the same dialog.
9. **Labels:** automatic saves label the entry `"Saved"` (description = the file name); the manual snapshot button and the agent operation prompt/accept an optional label (defaults `"Manual snapshot"` / `"Agent snapshot"`).
10. **Timeline surface = workbench singleton tab** (`registerSingletonTab` precedent), listing manifest entries newest-first; entry points: a workbench menu item and a dock "Timeline" button. Hidden when the project save path is a `.jip` path; empty-state ("history starts with the first save") for unsaved projects.
11. **The agent `snapshot` operation is read-only (Allow by default):** it records a bookmark, mutating no project content; ask-gating it would defeat the spec's guidance to snapshot before larger change blocks. A manual/agent snapshot on an unsaved project is allowed (it queues with the first save).
12. **`list_history` gains persistent entries additively:** every result entry carries `"source": "session" | "document"`; document entries render `{id, timestamp, name, description, source}` (no context/pending/undone - those are session concepts). Absent selector = merged chronological view; an explicit `compartment-id` selector lists session entries only (document snapshots are not context-scoped; the schema description documents this).
13. **`diff_history` accepts document ids:** `entry-id` resolves session entries first, then document snapshots; an optional `against-entry-id` diffs two states (session-session, document-document, or mixed). Result = the documented `jipipe-graph-delta` envelope, verbatim.
14. **The container fixpoint gates are updated deliberately:** `JipxRoundTripFixpointTest` / `CorpusRoundTripFixpointTest` (and siblings that compare container bytes) normalize `history/` out of the byte comparison and assert instead: history entries are append-only across the round trip (existing entries byte-identical, at most the entries the saves append).

## Review Focus

- A failed save after history files are written but before the container move succeeds must not corrupt anything: the in-memory store may briefly hold an entry the container lacks; the next successful save persists it (self-healing). Pinned by `failedSaveSelfHealsOnNextSave` (Task 3), using an impossible target path (parent is a regular file, ENOTDIR for every user - never permission bits).
- The two materializations must agree: save a project, load the persisted snapshot back, assemble its state, `diff` against a fresh capture of the same live project = EMPTY delta. Pinned by `persistedSnapshotMatchesEngineCapture` (Task 2).
- Containers without history (older saves, `.jip` origin) load with an empty store and stay readable; `.jip` saves never append. Pinned by `absentHistoryTolerated` and `jipSavesNeverAppend` (Task 3).
- Retention GC must never delete an object a surviving entry references. Pinned by `gcKeepsReferencedObjects` (Task 1).
- Restoring into a new project yields a coherent project: graph state equal (empty diff), metadata/settings/dependencies documents equal. Pinned by `restoreIntoNewProjectIsCoherent` (Task 4).

---

### Task 1: Persistent history store model, settings, project wiring

**Files:**
- Create: `jipipe-core/src/main/java/org/hkijena/jipipe/api/history/persistent/JIPipePersistentHistory.java`
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/api/project/JIPipeProject.java` (field + getter next to the journal, ctor L164-167 area)
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/plugins/settings/application/JIPipeHistoryJournalApplicationSettings.java` (verify exact path from recon-container-io 10)
- Test: `jipipe-core/src/test/java/org/hkijena/jipipe/api/history/persistent/JIPipePersistentHistoryTest.java`

**Interfaces:**
- Produces (Tasks 2-6 rely on these):
  - `public class JIPipePersistentHistoryEntry`: `String getId()` (UUID string), `LocalDateTime getTimestamp()`, `String getLabel()`, `String getDescription()`, `String getTreeHash()`. Immutable; serialized to the manifest as `{"id", "timestamp" (ISO-8601 string), "label", "description", "tree"}`.
  - `public class JIPipePersistentHistory`: ctor `(JIPipeProject project)`.
    - `public List<JIPipePersistentHistoryEntry> getEntries()` (ordered, oldest first; defensive copy).
    - `public JIPipePersistentHistoryEntry append(String label, String description, JIPipeSnapshotContent content)` - appends the entry, applies the retention cap (trim oldest; then `gcUnreferenced()`), returns the entry.
    - `public void queuePreRestoreSnapshot(String label, String description, JIPipeSnapshotContent content)` - holds a fully materialized snapshot (with its object bytes in memory) that the NEXT save appends BEFORE its own snapshot; a no-op when the content's tree hash equals the newest entry's tree hash (ruling: the state is already the newest timeline entry).
    - `public boolean hasQueuedPreRestoreSnapshot()`; `public void clear()` (drops all entries AND any queued snapshot; fired by the timeline's Clear and after ... nothing else).
    - `public int getCapacity()` / cap handling: reads `persistent-history-max-snapshots` from `JIPipeHistoryJournalApplicationSettings` at append time (0 = unlimited).
  - `public final class JIPipeSnapshotContent` (same package): the materialized snapshot - `Map<String, String> getTree()` (path -> object hash), `Map<String, byte[]> getObjects()` (hash -> canonical JSON bytes), `byte[] getTreeDocument()` (the serialized `{path -> hash}` JSON), `String getTreeHash()` (SHA-256 hex of the tree document). Immutable.
    - `public int gcUnreferenced()` - returns the number of removed object/tree hashes (pure bookkeeping here; file deletion is Task 3's IO concern).
  - Manifest envelope (pinned in tests): `{"format": "jipipe-document-history", "version": 1, "entries": [...]}`.
  - `JIPipeProject.getPersistentHistory()`.
  - Settings: `@JIPipeParameter("persistent-history-max-snapshots")` int, default 200, `@SetJIPipeDocumentation` ("Maximum number of snapshots kept in the document history. 0 keeps everything."), on the existing `org.hkijena.jipipe:history-journal` sheet.

- [ ] **Step 1: Write the failing tests** in `JIPipePersistentHistoryTest` (plain headless; a stub `JIPipeSnapshotContent` built by hand is fine here):
  - `appendReturnsOrderedEntries` (two appends -> oldest-first order, ids unique UUIDs, timestamp set, label/description/tree hash carried).
  - `capTrimsOldestAndCountsGc` (cap 3 via the settings object: append 5 -> 3 entries remain, oldest dropped; `gcUnreferenced` counts the dropped trees/objects when contents differ).
  - `gcKeepsReferencedObjects` (two contents sharing an object hash; trim the first -> the shared object is NOT counted as garbage).
  - `capZeroKeepsEverything`.
  - `queuePreRestoreSnapshotAppendsBeforeTheNextSave` (queue X, append Y -> the store's pending queue holds X; the ordering contract is pinned in Task 3's writer test - here assert the queue state and the duplicate skip).
  - `queueSkipsWhenTreeHashEqualsNewestEntry`.
  - `clearDropsEntriesAndQueue`.
- [ ] **Step 2: Run:** `mvn -o -pl jipipe-core test -Dtest=JIPipePersistentHistoryTest` - expect FAIL (classes missing).
- [ ] **Step 3: Implement** the model, the project wiring, and the settings parameter.
- [ ] **Step 4: Run** the new class + `mvn -o -pl jipipe-core test -Dtest='JIPipeProjectJournalRecordingTest,JIPipeParameterJournalCoalescerTest'` (the journal/coalescer suites guard the `JIPipeProject` ctor change) - PASS.
- [ ] **Step 5: Commit** `feat(#1419): persistent history store model with retention and pre-restore queue`

### Task 2: Snapshot materialization from the save's parts + equivalence

**Files:**
- Create: `jipipe-core/src/main/java/org/hkijena/jipipe/api/history/persistent/JIPipePersistentSnapshots.java` (static materializer)
- Test: `jipipe-core/src/test/java/org/hkijena/jipipe/api/history/persistent/JIPipePersistentSnapshotsTest.java`

**Interfaces:**
- Consumes: `JIPipeProjectParts.sliceParts(project)` (public static, recon-container-io 3); `JIPipeProjectState.capture(project)` + `JIPipeGraphState` getters (public); `JsonUtils`; `HexFormat` SHA-256 (backup-store precedent, recon-container-io 5).
- Produces:
  - `public static JIPipeSnapshotContent materialize(JIPipeProject project)` - the manual/agent path: `sliceParts`, then slice per-element objects per Design decision 3's path scheme; canonical compact JSON bytes; SHA-256 hex hashes; the tree document `{"<path>": "<hash>"}` as bytes.
  - `public static JIPipeSnapshotContent materialize(Map<String, JsonNode> partDocuments)` - the save path: identical slicing over the already-materialized part documents (the writer hands these over; no second project serialization).
  - Path scheme (pinned exactly): per graph element `graph/nodes/<node-uuid>`, `graph/edges/<edge-key>`, `compartment-graph/nodes/<uuid>`, `compartment-graph/edges/<edge-key>`; whole-document objects `metadata`, `dependencies`, `runtime-partitions`, `run-sets`, `settings`, `additional-metadata`, `jipipe:doc:parameters` (part key names as in `JIPipeProjectParts.PART_KEYS`; a missing optional part is omitted from the tree, not stored as null).
  - Edge keys use the C1 `JIPipeGraphState.edgeKey` format (`src|slot->tgt|slot`) - the sliced edge object stores `{user-can-disconnect, metadata}` exactly as the engine's capture does.
- [ ] **Step 1: Write the failing tests** (real project with two compartments, nodes, edges, a renamed node, parameters; setup per the existing history suites: `JIPipe.ensureInstance()`, capability-picked node infos, `assumeTrue`):
  - `treeCoversAllGraphElementsAndDocuments` (paths exist for every node/edge of both graphs and every present document part; no ai-sessions path).
  - `identicalStatesProduceIdenticalHashes` (materialize twice without changes -> equal tree documents, byte-equal objects).
  - `changedStateChangesOnlyTheChangedObjects` (change one node's parameter -> exactly that node's object hash differs; all other hashes equal).
  - `partSliceMatchesFileSlice` (materialize(project) vs materialize over `sliceParts` output -> identical trees; pins the two-trigger equivalence).
  - `persistedSnapshotMatchesEngineCapture` (THE equivalence test: materialize, then assemble the graph maps from the snapshot objects (via Task 4's assembler or inline here), `JIPipeGraphDiffer.diff` against `JIPipeProjectState.capture(project)` -> EMPTY delta both graphs).
- [ ] **Step 2: Run:** `mvn -o -pl jipipe-core test -Dtest=JIPipePersistentSnapshotsTest` - expect FAIL.
- [ ] **Step 3: Implement** the materializer. If `persistedSnapshotMatchesEngineCapture` exposes a shape mismatch between the part-file node JSON and the engine capture (e.g. the visibility stamp), normalize in the slicer and document it - do NOT switch to a capture-based save path (escalate to the controller instead).
- [ ] **Step 4: Run** the new class + Task 1 class - PASS.
- [ ] **Step 5: Commit** `feat(#1419): content-addressed snapshot materialization from the save parts`

### Task 3: Writer + reader integration and the container contract gates

**Files:**
- Create: `jipipe-core/src/main/java/org/hkijena/jipipe/api/history/persistent/JIPipePersistentHistoryIO.java`
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/api/project/jipx/JIPipeXProjectWriter.java` (the append between materialize L332 and zipWorkspace L360, inside `synchronized (workspace)`)
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/api/project/jipx/JIPipeXProjectReader.java` (read the store after parts, near L114-135)
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/api/project/JIPipeProject.java` (`loadProject` hands the store to the reader's result - verify the exact seam with the recon)
- Test: `jipipe-core/src/test/java/org/hkijena/jipipe/api/history/persistent/JIPipePersistentHistoryIOTest.java`
- Modify: `jipipe-launcher/src/test/java/org/hkijena/jipipe/api/project/jipx/JipxRoundTripFixpointTest.java` and `jipipe-core/src/test/java/org/hkijena/jipipe/api/project/io/CorpusRoundTripFixpointTest.java` (Design decision 14; check `SaveQueueSerializationTest` / `NewProjectWorkspaceLifecycleAuditTest` and update only if they compare container bytes)

**Interfaces:**
- Consumes: Task 1 store, Task 2 materializer; `JIPipeXProjectWriter.writeWithViolations` L303-390; `JIPipeLocalProjectWorkspace` (the workspace directory is the IO root); `JIPipeXManifest` unknown-map handling.
- Produces:
  - `JIPipePersistentHistoryIO.write(JIPipePersistentHistory store, Path workspaceDir)`: writes/updates `history/manifest.json`, new `history/objects/<sha256>` files (skip existing = dedup), new `history/trees/<sha256>` files, deletes GC'd files, and registers the `history/` paths in the container manifest's unknown map per `JIPipeXManifest`'s documented contract ("the reserved slots ... appear in unknown when non-empty" - read the class and match its exact shape). Called AFTER the queued pre-restore snapshot is appended and BEFORE the save's own append; both entries land in one manifest write.
  - `JIPipePersistentHistoryIO.read(Path workspaceDir, JIPipePersistentHistory store)`: manifest only (trees/objects load on demand); absent `history/` -> empty store.
  - On-demand loaders on the store or IO: `loadTree(String treeHash)` -> `Map<String, String>`; `loadObject(String objectHash)` -> `JsonNode` (workspace-dir backed; the store remembers its IO root).
  - Writer commit order (pinned): flush is NOT here (already in `saveProject(Path)`; the GUI path flushes via the dock/dialog seams - verify the GUI save path flushes parameter history before `writeWithViolations` and add the flush at the window's save step if it does not) -> append queued pre-restore (if any) -> append save snapshot (from the part documents) -> `IO.write` -> zip -> verify -> move. No rollback on move failure (self-healing, Review Focus 1).
- [ ] **Step 1: Write the failing tests** in `JIPipePersistentHistoryIOTest` (headless: real project + real writer against a temp directory; `@TempDir`):
  - `firstSaveAppendsOneSnapshot` (container contains `history/manifest.json` with exactly 1 entry labeled "Saved"; objects/ and trees/ populated; jipx.json unknown map lists the history paths).
  - `reSaveAppendsAndPreservesVerbatim` (save, mutate, save -> 2 entries; the FIRST entry's manifest JSON is byte-identical to before; the first tree/objects still exist).
  - `identicalSavesDedup` (save twice without changes -> 2 entries, same tree hash, objects/ file count unchanged).
  - `loadRestoresTheStore` (save, load into a new project -> store entries equal the container manifest; trees load on demand).
  - `absentHistoryTolerated` (a `.jipx` written with the store emptied/disabled - or hand-strip `history/` from a saved container - loads with an empty store).
  - `jipSavesNeverAppend` (save the same project as `.jip` -> no history anywhere; the legacy writer contract test stays untouched).
  - `failedSaveSelfHealsOnNextSave` (target path whose parent is a regular file -> write fails; the store holds the appended entry, the old container is unchanged; a following successful save persists the entry).
  - `queuedPreRestoreSnapshotLandsBeforeTheSaveSnapshot` (queue, then save -> manifest order: queued entry first, then "Saved").
- [ ] **Step 2: Run:** `mvn -o -pl jipipe-core test -Dtest=JIPipePersistentHistoryIOTest` - expect FAIL.
- [ ] **Step 3: Implement** the IO, the writer hook, the reader hook, and the unknown-map registration.
- [ ] **Step 4: Update the fixpoint gates** per Design decision 14 (normalize `history/` out of the byte comparison; assert append-only). Run: `mvn -o -pl jipipe-launcher test -Dtest='JipxRoundTripFixpointTest,JIPipeXProjectWriterTest,JIPipeXProjectReaderTest,SaveQueueSerializationTest,NewProjectWorkspaceLifecycleAuditTest'` (reinstall core to `.m2` first) and `mvn -o -pl jipipe-core test -Dtest='CorpusRoundTripFixpointTest,LegacyProjectWriterContractTest'` - PASS.
- [ ] **Step 5: Run** the new class + Task 1/2 classes - PASS.
- [ ] **Step 6: Commit** `feat(#1419): history slot in the jipx container with round-trip contract`

### Task 4: Selective restore engine and the document jump

**Files:**
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/api/history/diff/JIPipeGraphState.java` (add `public static JIPipeGraphState assemble(Map<String, JsonNode> nodeStates, Map<String, JsonNode> edgeStates, Map<String, Set<String>> visibilitySets)` - documented; the package-private ctor stays)
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/api/history/JIPipeProjectHistoryJournal.java` (add `public void applyDocumentJump(JIPipeProjectDelta delta)`: flush via the existing hook, `isApplying` scope + `JIPipeGraphDiffer.applyToProject`, then `clear()`; fires `HistoryChangedEvent`)
- Create: `jipipe-core/src/main/java/org/hkijena/jipipe/api/history/persistent/JIPipeSnapshotRestorer.java`
- Test: `jipipe-core/src/test/java/org/hkijena/jipipe/api/history/persistent/JIPipeSnapshotRestorerTest.java`

**Interfaces:**
- Consumes: Task 2/3 (store with on-demand loaders, materializer); `JIPipeProjectState.capture` (public); the public delta constructors (`JIPipeGraphElementChange` L87, `JIPipeGraphDelta` L83, `JIPipeProjectDelta` L55); `JIPipeGraphDiffer.validate/applyToProject`; `JIPipeTreeDiff` for per-aspect detail.
- Produces:
  - `public JIPipeProjectDelta diffAgainstLive(JIPipeProject project, JIPipePersistentHistoryEntry entry)` - full snapshot-vs-live delta (document + both graphs), built from the snapshot's assembled state vs the live capture. Refuses (IllegalStateException, pinned string of your choice documented on the method) when the entry's tree/objects cannot be loaded.
  - `public JIPipeProjectDelta buildSelectionDelta(JIPipeProject project, JIPipePersistentHistoryEntry entry, Selection selection)` - only the selected elements; unselected elements stay as live has them. `Selection` = sets of node uuids / edge keys / document paths per graph (a small public class in the same file).
  - `public static Set<String> danglingEdgeKeys(JIPipeProject project, JIPipePersistentHistoryEntry entry, Selection selection)` - edges present in the snapshot, incident to a selected node, and NOT selected themselves (the dialog warns about these before applying; a restored node gets its edges back only if the edges are selected too).
  - `public JIPipeProject restoreIntoNewProject(JIPipePersistentHistoryEntry entry)` - reassembles the part documents from the snapshot's objects (`JIPipeProjectParts.assembleParts` shape), `new JIPipeProject()` + `fromJson`; metadata/settings/dependencies included; no ai-sessions.
  - Validation contract: every delta this class builds is `JIPipeGraphDiffer.validate`d against the live capture before returning; an invalid assembly (e.g. corrupted snapshot) throws IllegalStateException - fail-closed.
- [ ] **Step 1: Write the failing tests** (real projects; save through the writer to get real persisted snapshots, then restore):
  - `restoreAllRightAfterSaveIsEmpty` (save, `diffAgainstLive` -> empty delta).
  - `restoreAllAppliesTheSnapshot` (save, mutate a node's parameter + remove a node, `applyDocumentJump(diffAgainstLive)` -> state equals the snapshot; `undo(compartment)` refuses with the pinned "no changes to undo in this context" - stacks were reset; `getSnapshots()` empty).
  - `selectionRestoresOnlySelectedElements` (select one node's parameter change -> only that node changes; the unselected second node keeps its live value).
  - `danglingEdgeKeysFindsUnselectedIncidentEdges`.
  - `selectionDeltaValidatesAgainstLive` (a selection that would hide nodes - removing a node whose edges are not selected - still validates; the differ's orphan refusal is NOT triggered because edges are handled by the selection contract - document the exact semantics you implement).
  - `restoreIntoNewProjectIsCoherent` (Review Focus 5: new project's graph state diffs empty against the snapshot's assembled state; metadata/settings/dependencies documents byte-equal).
  - `queuedPreRestoreThenJumpThenSavePersistsBoth` (mutate unsaved, queue via the store, jump, save -> manifest holds the pre-restore entry then "Saved").
- [ ] **Step 2: Run:** `mvn -o -pl jipipe-core test -Dtest=JIPipeSnapshotRestorerTest` - expect FAIL.
- [ ] **Step 3: Implement** the assembler factory, the journal jump, and the restorer.
- [ ] **Step 4: Run** the new class + Tasks 1-3 classes + `JIPipeProjectJournalRestoreTest,JIPipeProjectHistoryJournalScopingTest` (the journal change must not disturb session restore) - PASS.
- [ ] **Step 5: Commit** `feat(#1419): selective restore engine and the document-level jump`

### Task 5: Agent surface: snapshot operation, list/diff extension, guidance

**Files:**
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/api/automation/operations/HistoryOperations.java` (new `Snapshot` inner class; `ListHistory` source field + merged view; `DiffHistory` document ids + `against-entry-id`)
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/plugins/automation/AutomationPlugin.java` (register `"snapshot"`)
- Modify: `jipipe-core/src/test/java/org/hkijena/jipipe/api/automation/AutomationOperationsSchemaTest.java` (`EXPECTED_CORE_OPERATION_IDS` += `"snapshot"`)
- Modify: `jipipe-core/src/main/resources/org/hkijena/jipipe/api/acp/context/agents-block.md` (new Rule bullets: make a manual snapshot via the snapshot operation before a block of larger changes; list_history includes document snapshots; diff_history accepts them)
- Test: `jipipe-core/src/test/java/org/hkijena/jipipe/api/automation/operations/AutomationSnapshotOperationsTest.java`

**Interfaces:**
- Consumes: Task 4 restorer (diff against live / between snapshots); Task 1 store + Task 2 materializer; the C2 selector helpers; `requireCompartment` (public since C2).
- Produces:
  - `"snapshot"`: read-only (`isReadOnly()` true - Design decision 11; permission test pins Allow), `requiresEdt()` matching the existing mutating ops (it serializes the project), schema `{"type":"object","additionalProperties":false,"properties":{"label":{"type":"string","description":"Optional snapshot label. Default: Agent snapshot."},"description":{"type":"string","description":"Optional snapshot description."}}}`. Execution: `materialize(project)` -> `store.append(label/description defaults per Design decision 9)`; result `{"snapshot-id": "<id>", "queued": <bool>}` where `queued` is true when the project has no saved `.jipx` container yet (the snapshot lands with the first save).
  - `ListHistory`: every entry gains `"source": "session" | "document"`; absent selector = session + document merged in timestamp order; explicit `compartment-id` = session only (schema description documents this).
  - `DiffHistory`: schema `{"entry-id": string (required), "against-entry-id": string (optional)}`; resolution: session entries first, then document snapshots (the journal's pinned ISE strings stay for session misses; a document miss throws with a documented ISE). One id = vs live (session: the journal's `diffToCurrent`; document: the restorer's `diffAgainstLive`). Two ids = uniform state materialization: a session entry's state = `JIPipeGraphDiffer.fold(liveCapture, diffToCurrent(entry), false)` (pure; verify the fold-direction semantics against the journal's own usage in `previewRestore`), a document's state = assemble from its objects; pair diff = `JIPipeGraphDiffer.diff(stateA, stateB)`. This covers session-session, document-document, and mixed. Result = the `jipipe-graph-delta` envelope.
- [ ] **Step 1: Write the failing tests:** `snapshotSchemaIsClosedAndDocumentsDefaults`; `snapshotWritesADocumentEntry` (op -> `list_history` shows the entry with `source: "document"`, label default "Agent snapshot"); `snapshotOnUnsavedProjectQueues` (`queued: true`; after `saveProject(Path)` the manifest holds it before the save's own entry); `snapshotPermissionResolvesAllow`; `listHistoryMergesSessionAndDocument`; `listHistoryWithSelectorListsSessionOnly`; `diffHistoryAcceptsDocumentId` (document id vs live = the documented envelope, matching `diffAgainstLive`); `diffHistoryBetweenTwoSnapshots`; `diffHistorySessionVsDocument` (mixed pair via the uniform materialization); `diffHistoryUnknownDocumentIdRefuses`; parity suite untouched and green.
- [ ] **Step 2: Run:** `mvn -o -pl jipipe-core test -Dtest=AutomationSnapshotOperationsTest` - expect FAIL.
- [ ] **Step 3: Implement** the operation, the extensions, the curation list, and the guidance text.
- [ ] **Step 4: Run** the new class + `AutomationHistoryOperationsTest,AutomationUndoRedoOperationsTest,AutomationPermissionServiceTest,AutomationHistoryParityTest,AutomationOperationsSchemaTest` - PASS.
- [ ] **Step 5: Commit** `feat(#1419): agent snapshot operation and persistent history access`

### Task 6: Desktop: timeline tab, time-machine dialog, producer wiring

**Files:**
- Create: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/history/JIPipeDesktopDocumentHistoryPanel.java` (the timeline; workbench singleton tab)
- Create: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/history/JIPipeDesktopTimeMachineDialog.java`
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/JIPipeDesktopProjectWorkbench.java` (singleton tab registration near L590-640; menu item near the backup manager's L1562 area)
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/history/JIPipeDesktopHistoryJournalUI.java` (Snapshot button becomes the persisted producer for jipx projects: label prompt via `JIPipeDesktopDialogs`, `materialize` + `store.append`; `.jip`-saved projects keep the C2 session snapshot; add a "Timeline" button opening the workbench tab)
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/JIPipeDesktopProjectWindow.java` ONLY IF the GUI save path needs the parameter-history flush added before `writeWithViolations` (Task 3 verifies)

**Interfaces:**
- Consumes: Tasks 1-5 (`JIPipePersistentHistory`, `JIPipePersistentSnapshots.materialize`, `JIPipeSnapshotRestorer.diffAgainstLive/buildSelectionDelta/danglingEdgeKeys/restoreIntoNewProject`, `journal.applyDocumentJump`, the `"snapshot"` semantics), `JIPipeDeltaSummaries`, `JIPipeDesktopDialogs`.
- Behavior (UI, verified by eye; NO Swing structure tests):
  - Timeline tab: list of manifest entries newest-first (label, timestamp, description; a queued-but-unsaved pre-restore entry marked); buttons: "Time machine" (opens the dialog for the selected entry), "Manual snapshot" (label prompt, default "Manual snapshot"), "Clear history" (confirm; clears the store - the container updates on next save). Visibility per Design decision 10 (hidden for `.jip` save paths; empty-state for unsaved).
  - Time-machine dialog (split pane, sized like every other app dialog, per spec section 8): header "Restore \"<label>\" from <timestamp>"; left: selectable tree of what differs between the live state and the chosen snapshot - grouped per context (compartments, Compartments-context structural changes), nodes with per-aspect detail (which parameter keys, position, name - via `JIPipeTreeDiff`), edges, compartment layout; default all selected; right: read-only preview (structured change list per Design decision 8); buttons "Restore selection", "Restore all", "Restore into new project", "Cancel". Before applying into the live project: `danglingEdgeKeys` warning when non-empty; unsaved-changes confirmation (`workbench.isProjectModified()`); queue the pre-restore snapshot (store) + `workbench.setProjectModified(true)`; then `journal.applyDocumentJump(delta)`; the dialog closes and the timeline refreshes. "Restore into new project" opens the assembled project via `JIPipeDesktopProjectWindow.openCreatedProjectWindow` (Context per the `ProjectOperations.create_project` pattern).
  - Dock: Snapshot = persisted producer (jipx) / session snapshot (.jip); new "Timeline" button.
- [ ] **Step 1: Implement** the timeline, the dialog, and the wiring. Measure text-dependent sizes; dialogs sized like every other app dialog.
- [ ] **Step 2: Verify** headless suites stay green: `mvn -o -pl jipipe-core test -Dtest='JIPipePersistentHistoryTest,JIPipePersistentSnapshotsTest,JIPipePersistentHistoryIOTest,JIPipeSnapshotRestorerTest,AutomationSnapshotOperationsTest,JIPipeProjectJournalRecordingTest'` - PASS.
- [ ] **Step 3: Commit** `feat(#1419): document history timeline and time-machine restore dialog`

### Task 7: Cleanup, gates, deferred-minors sweep

**Files:** whatever the sweep touches.

- [ ] **Step 1: Consistency sweep:** no stray history appends outside the writer (grep `materialize(` / `append(` call sites); `history/` absent from `PART_KEYS` and the crate builder; the GUI save path flushes parameter history; Javadoc coherent (format id, tree path scheme, queue semantics, the unknown-map contract, the assemble factory); the MCP design doc mentions the snapshot op if it lists operation ids.
- [ ] **Step 2: Full core gate:** `mvn -o -pl jipipe-core clean test` - expect 0 failures, the 2 pre-existing environment skips.
- [ ] **Step 3: Launcher gate:** reinstall core to `.m2` (`mvn -o -pl jipipe-core install -DskipTests -q`), then `mvn -o -pl jipipe-launcher test -Dtest='TaxonomyFullValidationTest,JipxRoundTripFixpointTest'` - PASS.
- [ ] **Step 4: Resolve the wave's deferred-minors list** (ledgered during tasks; nothing deferred survives to merge).
- [ ] **Step 5: Commit** `refactor(#1419): wave D cleanup and gates` (only if the sweep changed files).

## Verification (whole wave)

- Focused suites per task; full core gate at Task 7 and before the MR; the container fixpoint gates green with the history normalization.
- `AutomationHistoryParityTest` untouched and green; C1/C2 journal suites untouched and green.
- Eye-verification checklist for the user (post-MR, from the running app): save a project twice, open the timeline (2 "Saved" entries); manual snapshot with a label; time-machine dialog tree + preview; restore-all onto a changed project (pre-restore entry appears in the timeline, undo stacks reset); restore into new project; the dock's Snapshot/Timeline buttons; a `.jip` project shows no timeline.
