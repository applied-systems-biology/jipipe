# Wave A: Undo/Redo Correctness Fixes (#1420) - Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Undo/redo stops changing state the user cannot see: restore is scoped to the acting editing context, snapshots are captured synchronously, and tooltips route through the shortcut registry.

**Architecture:** The project journal keeps its full-copy snapshots but learns context attribution and scoped restore: undo from a pipeline tab restores only that compartment's subgraph (nodes by UUID, edges from that side), undo from the Compartments tab restores only the compartment graph plus node memberships, and anything else is refused with a status-bar explanation instead of applied silently. Redo state is captured per entry at undo time (`afterState`), replacing the synthetic "Before undo" entry. The async snapshot queue is deleted; capture is always synchronous.

**Tech Stack:** Java 21, Maven multi-module, JUnit 5 (jipipe-core), Swing (wiring only, no UI tests).

**Spec:** `docs/superpowers/specs/2026-12-01-undo-redo-history-redesign-design.md` (section 9 "Wave A interim fixes"; sections 1-3 for the context model this wave previews)

## Global Constraints

- No em dashes or en dashes anywhere in code, Javadoc, comments, or strings.
- `COMPARTMENTS_CONTEXT` is a fixed `UUID.fromString` literal constant, documented as a session-scope sentinel (the journal is in-memory; nothing here is persisted).
- Do not change any registration id, shortcut action id (`org.hkijena.jipipe.graph.undo` / `...redo`), or persisted format.
- Swing UI structure has no tests (the user verifies by eye); tests cover the journal model only.
- Tests must not pin live-registry sizes; pick node infos by capability, not by index.
- Do not touch `ImageJLegacyPatcherLauncherSessionListener` or its service file.
- `AutomationHistoryParityTest` must stay green throughout (agent parity is a decided contract).
- Work on branch `1420-undo-scoping` off current `master`; commit messages follow `fix(#1420): ...` / `feat(#1420): ...` / `test(#1420): ...`.
- Test runs: `mvn -o -pl jipipe-core test -Dtest=<ClassName>` from the repo root. Strip ANSI when parsing output. Known environment quirks: if the build fails with "waiting for other jobs", re-run once before investigating.

## Review Focus

- Undo in compartment A while compartment B has newer changes must leave B byte-identical (nodes, edges, parameters) - pinned by `undoInALeavesBUntouched` (Task 3).
- A cross-compartment edge whose far endpoint no longer exists must refuse the undo (status text, return false), never crash or silently drop the edge - pinned by `crossEdgeToRemovedNodeRefuses` (Task 3).
- Undo then redo must return the compartment exactly to the pre-undo state - pinned by `undoCapturesAfterStateAndRedoReapplies` (Task 2) and `scopedRedoRestoresEdgesAndParameters` (Task 3).
- A snapshot taken immediately before a mutation must hold the pre-mutation state (no torn or lost captures) - pinned by `snapshotCapturesPreMutationStateSynchronously` (Task 1).
- Compartment-graph undo from the Compartments tab must not alter node contents (parameters, edges within compartments), only memberships - pinned by `compartmentGraphRestorePreservesNodeContents` (Task 3).
- A refused undo must say why in the status bar, not just "unsuccessful" - pinned by `undoWithUnknownContextRefuses` reason assertion (Task 2) and wired to the status bar in Task 4.

---

### Task 1: Synchronous snapshot capture (P4)

**Files:**
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/api/history/JIPipeProjectHistoryJournal.java` (fields at :32-36, `snapshot()` at :48-68, `CreateSnapshotRun` at :278-325, ctor :38-42)
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/api/project/JIPipeProject.java` (:55 import, :101 field, :161 ctor arg, :470-471 getter)
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/JIPipeDesktopProjectWorkbench.java` (:766 indicator line)
- Test: `jipipe-core/src/test/java/org/hkijena/jipipe/api/history/JIPipeProjectHistoryJournalTest.java` (create)

**Interfaces:**
- Consumes: existing `JIPipeProject`, `JIPipeGraph` copy constructor `new JIPipeGraph(other)`.
- Produces: `JIPipeProjectHistoryJournal(JIPipeProject project)` (single-arg constructor; the queue parameter is gone). `snapshot(...)` and `snapshotSync(...)` are now semantically identical; both stay (call sites unchanged).

- [ ] **Step 1: Write the failing test**

Create `JIPipeProjectHistoryJournalTest` modeled on `AutomationHistoryParityTest`'s setup (`new JIPipeProject()`, `project.addCompartment("History")`, node from `JIPipe.getNodes().getRegisteredNodeInfos()` picked by capability - first info whose `newInstance()` has at least one input and one output slot; `assumeTrue` skip if none). Test:

```java
@Test
void snapshotCapturesPreMutationStateSynchronously() {
    // one node exists; journal.snapshot(...) is called; a second node is added
    // immediately after; undoing the entry must remove the second node again
    // (the entry holds the pre-mutation state, captured on the calling thread)
}
```

Assertions: entry count +1 after `snapshot(...)`; `undo(compartmentUuid)` returns true; graph node count is back to 1.

- [ ] **Step 2: Run test to verify it fails**

Run: `mvn -o -pl jipipe-core test -Dtest=JIPipeProjectHistoryJournalTest`
Expected: FAIL (the async path's `cancelAll`/retry makes the undo miss or hold post-mutation state, or the entry count differs).

- [ ] **Step 3: Make capture synchronous**

In `JIPipeProjectHistoryJournal`: `snapshot(...)` delegates to `snapshotSync(...)`; delete the `snapshotQueue` field, the `JIPipeQueuedRunnableExecutor` import, the `CreateSnapshotRun` class, and the queue constructor parameter (update the Javadoc that documents the async race). In `JIPipeProject`: delete the field at :101, the import at :55, the ctor argument at :161, and the `getSnapshotQueue()` getter at :470. In `JIPipeDesktopProjectWorkbench`: delete the `backgroundQueuesIndicator.addQueue(project.getSnapshotQueue(), ...)` line at :766 (the clock indicator disappears; capture no longer queues).

- [ ] **Step 4: Run tests to verify they pass**

Run: `mvn -o -pl jipipe-core test -Dtest=JIPipeProjectHistoryJournalTest`
Expected: PASS.
Run: `mvn -o -pl jipipe-core test -Dtest=AutomationHistoryParityTest`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add -A
git commit -m "fix(#1420): snapshots capture synchronously; the async queue is gone (P4)"
```

---

### Task 2: Context attribution and per-context stack walk (headless core)

**Files:**
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/api/history/JIPipeProjectHistoryJournal.java` (Snapshot class :218-276, `goToSnapshot` :112-156, undo/redo bookkeeping)
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/api/history/JIPipeHistoryJournal.java` (the `snapshotBefore*Compartment` default methods at :93-98, :248-253, :299-304; `JIPipeHistoryJournalSnapshot` gains `getCompartment()`)
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/api/history/JIPipeHistoryJournalSnapshot.java`
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/api/history/JIPipeDedicatedGraphHistoryJournal.java` (implement the new interface method, return `null`; its `undo/redo/goToSnapshot` keep single-graph behavior, ignoring the context argument)
- Test: `jipipe-core/src/test/java/org/hkijena/jipipe/api/history/JIPipeProjectHistoryJournalScopingTest.java` (create)

**Interfaces:**
- Consumes: Task 1's synchronous capture.
- Produces (Task 3 and Task 4 build on these exact names):
  - `public static final UUID COMPARTMENTS_CONTEXT` on `JIPipeProjectHistoryJournal`.
  - `JIPipeHistoryJournalSnapshot#getCompartment()` returning the entry's context attribution (may be null for dedicated-journal entries).
  - `Snapshot` carries `UUID compartment` (constructor parameter, after `icon`) and `setAfterState(JIPipeGraph graph, JIPipeGraph compartmentGraph)` / getters `getAfterGraph()`, `getAfterCompartmentGraph()`.
  - `undo(UUID context)` / `redo(UUID context)` on the project journal: walk the respective stack top-down for the first entry with `getCompartment()` equal to `context`; restore scoped; move exactly that entry between stacks. Unknown or mismatched context: return `false`.
  - `goToSnapshot(snapshot, context)`: null `context` falls back to `snapshot.getCompartment()`; if both null, return `false` (fail-closed). Moves all context-attributed entries from the target's position to the top of the undo stack onto the redo stack (appended top-first so the oldest becomes the next redo).
  - Refusal reasons: `JIPipeHistoryJournal` gains `default String getRefusalReason() { return null; }`; the project journal sets a human-readable reason (cleared at the start of each undo/redo/goTo attempt) whenever a path returns `false` - e.g. "no changes to undo in this context" or "the change affects compartment 'X' whose state has since changed".

- [ ] **Step 1: Write the failing tests**

In `JIPipeProjectHistoryJournalScopingTest` (same setup pattern as Task 1; two compartments `A` and `B` via `project.addCompartment`):

```java
@Test
void undoSkipsForeignEntriesAndRestoresOwnCompartment() {
    // entry in A (add node a2), then entry in B (add node b2), then undo(A):
    // a2 is gone, b2 is still present
}

@Test
void undoCapturesAfterStateAndRedoReapplies() {
    // entry in A, undo(A), redo(A): node count and the surviving node's
    // display name are back to the post-entry state
}

@Test
void goToSnapshotMovesOnlyContextEntries() {
    // entries A1, B1, A2; goToSnapshot(A1, A): undo stack keeps B1,
    // redo stack holds A2 then A1 (A1 is the next redo for A)
}

@Test
void undoWithUnknownContextRefuses() {
    // undo(UUID.randomUUID()) returns false, changes nothing, and
    // getRefusalReason() returns a non-null explanation
}

@Test
void compartmentHelpersAttributedToCompartmentsContext() {
    // journal.snapshotBeforeAddCompartment("C") writes an entry whose
    // getCompartment() == COMPARTMENTS_CONTEXT (same assertion for
    // snapshotBeforeRemoveCompartment via a real JIPipeProjectCompartment)
}
```

- [ ] **Step 2: Run tests to verify they fail**

Run: `mvn -o -pl jipipe-core test -Dtest=JIPipeProjectHistoryJournalScopingTest`
Expected: FAIL (compilation errors count as failure here: `COMPARTMENTS_CONTEXT` and `getCompartment()` do not exist yet).

- [ ] **Step 3: Implement attribution, afterState, and the context walk**

In `JIPipeProjectHistoryJournal`: add `COMPARTMENTS_CONTEXT`; extend `Snapshot` with the `compartment` field and after-state fields/setters (set `afterState` at undo time, synchronously, before restoring - full copies of both live graphs; one extra copy per undo is acceptable in this wave); rewrite `undo`/`redo`/`goToSnapshot` per the Produces contracts above; delete the synthetic "Before undo" entry block from `goToSnapshot` (afterState replaces it); `getUndoSnapshot()`/`getRedoSnapshot()` keep their meaning for the dock (top-most entry of each stack). In `JIPipeHistoryJournal`: add `UUID getCompartment()` to `JIPipeHistoryJournalSnapshot` (Javadoc: context attribution, may be null); change the three compartment `snapshotBefore*` default methods to pass `JIPipeProjectHistoryJournal.COMPARTMENTS_CONTEXT` instead of `null`/the removed compartment's UUID (they are issued from the Compartments tab). In `JIPipeDedicatedGraphHistoryJournal`: return `null` from `getCompartment()`; leave restore behavior unchanged.

- [ ] **Step 4: Run tests to verify they pass**

Run: `mvn -o -pl jipipe-core test -Dtest=JIPipeProjectHistoryJournalScopingTest`
Expected: PASS.
Run: `mvn -o -pl jipipe-core test -Dtest=AutomationHistoryParityTest`
Expected: PASS (its `goToSnapshot(entry, null)` now resolves the entry's own compartment attribution and scoped-restores it; the single-compartment scenario yields the same node counts - if it fails here, fix the null-fallback before proceeding).

- [ ] **Step 5: Commit**

```bash
git add -A
git commit -m "feat(#1420): journal entries carry their editing context; undo walks per-context"
```

---

### Task 3: Scoped restore: compartment subgraph and compartment graph

**Files:**
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/api/nodes/JIPipeGraph.java` (new public mutator near `removeCompartment` at :520)
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/api/history/JIPipeProjectHistoryJournal.java` (`Snapshot.restore()` at :253-258 gains scoped variants; `goToSnapshot` dispatches by resolved context)
- Test: `jipipe-core/src/test/java/org/hkijena/jipipe/api/history/JIPipeProjectHistoryJournalScopingTest.java` (extend)

**Interfaces:**
- Consumes: Task 2's context resolution, `Snapshot.compartment`, after-state fields.
- Produces:
  - `JIPipeGraph#moveNodeToCompartment(UUID nodeUuid, UUID compartment)` - updates the node's compartment assignment in place (no remove/re-insert, no slot churn).
  - `Snapshot#restoreCompartmentSubgraph(UUID compartment)` - returns `false` (refusal) instead of applying when a needed cross-compartment neighbor node is missing in the live graph.
  - `Snapshot#restoreCompartmentGraph()` - replaces the live compartment graph with the snapshot's, rebuilds compartments, and syncs node memberships; refuses (returns `false`) when a snapshot membership references a compartment that no longer exists live.
  - Dispatch rule in `goToSnapshot`: resolved context == `COMPARTMENTS_CONTEXT` -> `restoreCompartmentGraph()`; otherwise -> `restoreCompartmentSubgraph(context)`; redo paths use the after-state graphs with the same two variants.

- [ ] **Step 1: Write the failing tests**

Extend `JIPipeProjectHistoryJournalScopingTest` (edge-capable node info from Task 1's helper; connect via `project.getGraph().connect(outputSlot, inputSlot)`):

```java
@Test
void undoInALeavesBUntouched() {
    // A has a1; entry: add a2 to A; entry: add b2 to B; undo(A):
    // A's subgraph matches the first entry's snapshot; B's node count,
    // its node's parameter values, and B's edges are unchanged
}

@Test
void crossEdgeToRemovedNodeRefuses() {
    // a1 in A connected to b1 in B (cross edge); entry X = current state;
    // remove b1 (later entry attributed B); undo(A-entry) returns false,
    // status unchanged (a1 still present, still connected as before)
}

@Test
void crossEdgeSurvivesScopedRestore() {
    // a1->b1 cross edge exists; entry: disconnect it from A's side;
    // undo(A): the edge exists again (b1 was never removed)
}

@Test
void scopedRedoRestoresEdgesAndParameters() {
    // entry: rename a1 and connect a1->a2; undo(A); redo(A):
    // the rename and the edge are back
}

@Test
void compartmentGraphRestorePreservesNodeContents() {
    // entry (compartments context): addCompartment("C"); move a1 into C
    // (membership change via moveNodeToCompartment); undo(COMPARTMENTS_CONTEXT):
    // C is gone, a1 is back in A, a1's parameter values and its edges
    // within A are unchanged
}
```

- [ ] **Step 2: Run tests to verify they fail**

Run: `mvn -o -pl jipipe-core test -Dtest=JIPipeProjectHistoryJournalScopingTest`
Expected: FAIL (the scoped variants do not exist; the current restore swaps whole graphs).

- [ ] **Step 3: Implement the scoped restores**

In `JIPipeGraph`: add `moveNodeToCompartment(UUID nodeUuid, UUID compartment)` (guard: unknown uuid or unknown target compartment -> no-op returning void; keep it minimal, it is an interim helper).

In `JIPipeProjectHistoryJournal.Snapshot`:

- `restoreCompartmentSubgraph(UUID x)`: work on `historyJournal.getProject().getGraph()` (live) and the stored `graph` (snapshot). (1) Node sync by UUID within `x`: snapshot-side nodes via `snapshotGraph.getNodesWithinCompartment(x)` and `snapshotGraph.getUUIDOf(node)`; live-side via the live graph. Missing live -> `liveGraph.insertNode(uuid, snapshotNode.getInfo().duplicate(snapshotNode), x)` inserting a duplicate under the snapshot's UUID (the find panel keys rows by UUID, so instance identity is not required; the duplicate keeps the journal's stored state immutable - inserting the stored instance itself would alias the entry's state, and edits made after the undo would resurface on a later restore); extra live node -> `liveGraph.removeNode(node, false)`; present in both -> remove the live instance and insert a duplicate of the snapshot node under the same UUID. Unlike the full-swap behavior this replaces, which also duplicated (via `new JIPipeGraph(graph)` before `replaceWith`), the duplicate-on-insert is what keeps the journal immutable here. (2) Refusal check: for every snapshot edge from `snapshotGraph.getSlotEdges()` with exactly one endpoint owned by an `x` node, the outside endpoint's owner node UUID must exist in the live graph; if not, undo the partial node sync is NOT attempted - return `false` before touching anything (do the check first, before step 1 mutates). (3) Edge sync from the x side: desired = snapshot edges with at least one endpoint in `x`; current = live `getSlotEdges()` with at least one endpoint in `x`; resolve slots through the surviving/re-inserted live nodes (match the snapshot slot's owning node UUID to the live node, then the slot by name within that node's input/output slots); connect missing, disconnect extra via `liveGraph.disconnect(liveGraph.getConnection(src, dst), false)`. Return `true`.
- `restoreCompartmentGraph()`: refuse first - every compartment UUID in the snapshot's compartment graph must exist in the live compartment graph after replacement is feasible (i.e. memberships referencing removed compartments -> `false`). Apply: `project.getCompartmentGraph().replaceWith(new JIPipeGraph(compartmentGraph))`, then for each live project-graph node whose UUID exists in the snapshot graph and whose snapshot compartment differs from its live one: `liveGraph.moveNodeToCompartment(uuid, snapshotCompartment)`; then `project.rebuildCompartmentsFromGraph()`. Never touch node contents. Return `true`.
- Dispatch in `goToSnapshot` and in the redo path per the Produces rule; the whole-graph `restore()` remains only for the dedicated journal.

- [ ] **Step 4: Run tests to verify they pass**

Run: `mvn -o -pl jipipe-core test -Dtest=JIPipeProjectHistoryJournalScopingTest`
Expected: PASS.
Run: `mvn -o -pl jipipe-core test -Dtest=AutomationHistoryParityTest`
Expected: PASS.
Run: `mvn -o -pl jipipe-core test` (full module)
Expected: PASS (no regressions elsewhere; the graph event consumers - find panel, node finder - are event-driven and covered indirectly by existing tests).

- [ ] **Step 5: Commit**

```bash
git add -A
git commit -m "feat(#1420): restore is scoped to the acting compartment (P1)"
```

---

### Task 4: Editor and dock wiring (contexts become real)

**Files:**
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/history/JIPipeDesktopHistoryJournalUI.java` (ctor :28-33, buttons :44-69, snapshot :82-84)
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/grapheditor/flavors/pipeline/JIPipeDesktopPipelineGraphEditorUI.java` (:300)
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/grapheditor/flavors/compartments/JIPipeDesktopCompartmentsGraphEditorUI.java` (:191)
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/grapheditor/commons/JIPipeDesktopGraphEditorUI.java` (undo :1259-1268, redo :1243-1252, for the refusal reasons of Step 2)

**Interfaces:**
- Consumes: Task 2's `COMPARTMENTS_CONTEXT` and context-aware `undo/redo/goToSnapshot`.
- Produces: `new JIPipeDesktopHistoryJournalUI(JIPipeHistoryJournal journal, Supplier<UUID> contextSupplier)` - the dock's Undo, Redo, "Go to", and Snapshot buttons pass `contextSupplier.get()` instead of `null`. The pipeline editor passes `this::getCompartment`; the compartments editor passes `() -> JIPipeProjectHistoryJournal.COMPARTMENTS_CONTEXT`. There is no remaining `null`-context caller in production code.

- [ ] **Step 1: Wire the dock and both editors**

Change the dock constructor to take the supplier and use it in all four actions (Undo :45, Redo :49, "Go to" :56, Snapshot :83). Update both instantiation sites with the exact supplier expressions above. When the supplier yields `null` (defensive; neither production site does), the buttons keep the current call and the journal fails closed (Task 2), surfacing via the refusal reason in the status bar.

- [ ] **Step 2: Wire the refusal reasons into the status bar**

In `JIPipeDesktopGraphEditorUI.undo()` (:1259-1268) and `redo()` (:1243-1252): on failure, read `getHistoryJournal().getRefusalReason()`; when non-null send "Undo refused: <reason>" (respectively "Redo refused: <reason>"), otherwise keep "Undo unsuccessful"/"Redo unsuccessful".

- [ ] **Step 3: Verify compile and existing tests**

Run: `mvn -o -pl jipipe-core clean compile` then `mvn -o -pl jipipe-core test`
Expected: BUILD SUCCESS; all tests pass.

- [ ] **Step 4: Commit**

```bash
git add -A
git commit -m "feat(#1420): history dock and editors act on their own editing context (P6)"
```

---

### Task 5: Shortcut-registry tooltips (P9)

**Files:**
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/grapheditor/commons/JIPipeDesktopGraphEditorUI.java` (:716 and :722)

**Interfaces:**
- Consumes: the file's own `shortcutVariantsText(String actionId)` helper (already used at :912) and `TooltipUtils.createTooltipWithShortcutText(String name, String description, String shortcutText)`.

- [ ] **Step 1: Replace the hardcoded tooltips**

```java
undoButton.setToolTipText(TooltipUtils.createTooltipWithShortcutText("Undo", null, shortcutVariantsText(JIPipeShortcutActions.EDITOR_UNDO.id())));
redoButton.setToolTipText(TooltipUtils.createTooltipWithShortcutText("Redo", null, shortcutVariantsText(JIPipeShortcutActions.EDITOR_REDO.id())));
```

- [ ] **Step 2: Verify compile**

Run: `mvn -o -pl jipipe-core clean compile`
Expected: BUILD SUCCESS. (Rendering is verified by the user by eye; no test.)

- [ ] **Step 3: Commit**

```bash
git add -A
git commit -m "fix(#1420): undo/redo tooltips render through the shortcut registry (P9)"
```

---

### Final gate (part of Task 5's step 2 mindset, run once more before the MR)

- [ ] Run the full core suite: `mvn -o -pl jipipe-core clean test` - all green, including `AutomationHistoryParityTest`, `JIPipeProjectHistoryJournalTest`, `JIPipeProjectHistoryJournalScopingTest`.
- [ ] `git log --oneline origin/master..HEAD` shows one commit per task, messages tagged `(#1420)`.
- [ ] Push `1420-undo-scoping` and open the MR to `master`, closing #1420 on merge; the MR description lists P1, P4, P6, P9 with the test names that pin them.
