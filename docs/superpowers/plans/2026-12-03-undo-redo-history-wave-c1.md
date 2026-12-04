# Wave C1: State-Diff Journal Core (#1418) - Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** The history journal stops storing full graph copies and stores per-element deltas instead: entries chain by delta, undo/redo applies exactly one entry's inverse/forward delta to the live graphs, and restore reconstructs any entry by chain - headless, behind the existing `JIPipeHistoryJournal` interface.

**Architecture:** A pure diff engine (`api/history/diff`) captures a graph as serialized per-element state (node JSON, edge records, visibility sets), computes whole-element deltas between two states, folds/validates them, and applies them to the live graphs through the normal mutation primitives (so the same events fire). The project journal is rebuilt on top: a snapshot call opens a pending entry (capturing the before-state synchronously), the entry closes lazily at the next journal interaction by diffing before vs. after, and entries are cross-listed onto the stacks of every compartment their delta visibly touches. Restore-to-entry is a validated bulk chain plus a recorded pre-restore entry.

**Tech Stack:** Java 21, Maven multi-module (`jipipe-core`), JUnit 5, Jackson (`JsonUtils.getObjectMapper()`), JGraphT (via existing `JIPipeGraph` primitives). No Swing tests.

**Spec:** `docs/superpowers/specs/2026-12-01-undo-redo-history-redesign-design.md` sections 1-3 (journal model, diff/apply engine, undo/redo semantics). Child task: #1418. The two carried-over items from wave A (#1418 checklist) are resolved here: per-node visibility-set restore (Task 5) and go-to chain semantics (Task 8).

## Global Constraints

- No em dashes or en dashes anywhere in code, Javadoc, comments, or strings.
- `JIPipeProjectHistoryJournal.COMPARTMENTS_CONTEXT` stays the literal `UUID.fromString("5f1e8c6a-3b7d-4e92-a1c4-8d2b6f0a9e37")`, documented as session-scope sentinel; nothing in this wave is persisted.
- `AutomationHistoryParityTest` stays green UNCHANGED (agent parity is a decided contract; entry names `"Agent: <operationId>"`, null attribution, no entries for read-only/no-op operations, `goToSnapshot(entry, null)` restores pre-mutation state).
- `JIPipeDummyGraphHistoryJournal` stays a no-op (only the inherited `isApplying()` default applies to it).
- The `JIPipeHistoryJournal` interface keeps every existing method with unchanged signatures; the only addition is `isApplying()`. All UI call sites keep compiling untouched.
- Retention: `JIPipeHistoryJournalApplicationSettings.maxEntries` (0 disables journaling of new entries, negative unlimited, positive caps per context stack). Setting id `org.hkijena.jipipe:history-journal` unchanged.
- Pinned refusal strings that must survive byte-identical (asserted by tests): `"no editing context given"`, `"no changes to undo in this context"`, `"no changes to redo in this context"`, `"the entry does not belong to this journal"`, `"the entry is not part of the journal"`, `"the entry has no editing context"`, `"the entry belongs to a different editing context"`, `"undoing this would hide nodes that were added into compartment '<name>' afterwards; undo those changes first"`.
- Tests must not pin live-registry sizes; pick node infos by capability (`newInstance()` with input+output slots), `assumeTrue` skip when none.
- No tests read journal internals reflectively; observe through public API only.
- Do not touch `ImageJLegacyPatcherLauncherSessionListener` or its service file.
- Never `git add -A` (untracked `utils/taxonomy-research/` artifacts must not be committed); stage files explicitly.
- Branch `1418-state-diff-journal-core` off current `master`; commits `feat(#1418): ...` / `test(#1418): ...` / `refactor(#1418): ...`.
- Test runs: `mvn -o -pl jipipe-core test -Dtest=<ClassName>` from the repo root; full gate `mvn -o -pl jipipe-core clean test`. Strip ANSI when parsing output. A stale-target `NoSuchMethodError` in `JIPipeStatisticsRegistryTest` means re-run with `clean`, not a real failure.

## Design Decisions (binding; the executor does not re-derive these)

**State and delta model.** `JIPipeGraphState` captures one graph as: node UUID string -> full serialized node JSON (via `JsonUtils.toJsonNode(node)`, which routes through `JIPipeGraphNode.toJson` and includes `jipipe:graph-compartment`, `jipipe:alias-id`, slot configuration, `jipipe:metadata-v1` UI positions, parameters), edge key -> edge record JSON, and node UUID string -> visibility-set copy. Edge key format: `<sourceNodeUuid>|<sourceSlotName>-><targetNodeUuid>|<targetSlotName>` (the `EdgeKey` precedent of wave A, serialized). Edge record JSON: `{"user-can-disconnect": <bool>, "metadata": <edge JSON>}` where the bool comes from `graph.canUserDisconnect(source, target)` and the metadata from `JsonUtils.toJsonNode(edge)` (ui-shape, control points). Membership is inside the node JSON (`jipipe:graph-compartment`, empty string = null), so a compartment move is a node `Changed` delta. A delta is a list of `JIPipeGraphElementChange{Type Added|Removed|Changed, ElementKind Node|Edge, key, before, after}` per graph; a `JIPipeProjectDelta` pairs the project-graph delta with the compartment-graph delta. Granularity is whole-element: a changed node stores both complete serialized trees; aspect-level facts are derived by comparing the trees with the tree diff, never stored.

**Delta JSON envelope** (documented on `JIPipeGraphDelta`, `FORMAT_ID = "jipipe-graph-delta"`, `FORMAT_VERSION = 1`):

```json
{
  "format": "jipipe-graph-delta",
  "version": 1,
  "graph": {
    "nodes": [ { "change": "added|removed|changed", "uuid": "...", "before": {...}|null, "after": {...}|null } ],
    "edges": [ { "change": "added|removed|changed", "key": "...", "before": {...}|null, "after": {...}|null } ]
  },
  "compartment-graph": { "nodes": [...], "edges": [...] }
}
```

**Entry lifecycle (lazy close).** `snapshot(...)`/`snapshotSync(...)` close any open pending entry, then open a new one: the entry (id, timestamp, name, description, icon, primary context) is created and VISIBLE in `getSnapshots()` immediately, and the full before-state plus a uuid -> live node instance reference map is captured synchronously on the calling thread. At most one entry is pending. The entry closes lazily at the next journal interaction (next snapshot open, undo, redo, go-to, clear-less paths): the after-state is captured, `delta = diff(before, after)`, and the before/after states are dropped (steady-state memory is deltas only). A closed delta that `isEmpty()` discards the entry entirely (no-op mutations write nothing; this also structurally enforces the parity no-op contract). If `maxEntries == 0`, `snapshot()` does nothing. The engine applies deltas with `applying = true`; `snapshot()` calls made while `isApplying()` are ignored (echo suppression), and every apply path closes the pending entry first.

**Entries, stacks, cross-listing.** `JIPipeHistoryEntry` implements `JIPipeHistoryJournalSnapshot`; it carries a session-stable id (`UUID.randomUUID().toString()`, assigned at open, wave D persists it), the delta, a shared `undone` flag, and a set of member contexts. The journal keeps per-context undo and redo stacks, each an ordered list of references to (possibly shared) entries - the wave-A stack architecture, minus the whole-graph storage. At close, members are computed from the delta: the primary context always; for attributed entries additionally the before- and after-compartment of every node change (parsed from the stored JSONs), the compartments of both endpoints of every edge change, and for a non-empty compartment-graph delta the `COMPARTMENTS_CONTEXT` plus the compartment UUIDs of the compartment-graph node changes. Unattributed entries (agents) get members `{null}` only - they act as their own context and are never cross-listed (attribution is wave C2 work; the parity contract depends on this). A closed entry is added to the undo stacks of all its member contexts (one object, several lists). `getSnapshots()` returns every journal entry (closed, either side, and the pending one) in creation order. Retention evicts the oldest entry of a context stack per member stack independently; an entry leaves the journal (and `getSnapshots()`) only once evicted from every member stack.

**Undo/redo semantics.** `undo(context)`: null context refuses with the pinned string; close the pending entry; take the newest entry of the context's undo stack; validate its inverse against a fresh capture (see below); apply the inverse; set `undone = true`; move the entry from the context's undo stack to its redo stack (shared entries move in every member stack at once); `currentSnapshot = entry`; emit `HistoryChangedEvent`. An empty stack refuses with the pinned string. `redo(context)` mirrors (the context's redo stack, forward delta, `undone = false`, undo stack side). A validation failure refuses the whole attempt and touches nothing. `getUndoSnapshot()`/`getRedoSnapshot()` (context-less, kept for the interface defaults) walk the global entry list newest-first for the first entry not yet undone / already undone; `getCurrentSnapshot()` stays the last-restored/touched entry hint.

**Validation (refusal-first, force-set).** Validation folds the delta (or chain) over a serialized capture of the live state and checks PRESENCE expectations only: forward Added / inverse Removed require the element absent; forward Removed / inverse Added require it present; Changed requires it present on both sides but does NOT compare its current content - the apply force-sets the stored state, so an intervening edit of the same node is overwritten (this is pinned by the existing no-aliasing test: an edit between undo and redo must not resurface). After folding, the result must be structurally sound: every node's compartment exists in the folded compartment graph (or is null), every edge's endpoints exist. Violations refuse with: the compartment-orphan case producing the pinned "would hide nodes" string (compartment name from the stored compartment node JSON), everything else the new generic string `"the entry's changes do not match the current state anymore"`. Wave A's cross-compartment refusal string is retired: under cross-listing, a change that killed a cross-compartment edge is itself visible in the other compartment's stack, so the other context undoes that entry (restoring the node) instead of being refused - tests 4 and 11 of the scoping suite are re-pinned accordingly (Task 7/8).

**Apply.** `applyToProject` wraps the apply in `project.runWithDeferredCompartmentMaintenance(...)` and calls `project.rebuildCompartmentsFromGraph()` afterwards when the compartment-graph delta is non-empty OR a node's membership changed. It does NOT rebuild for project-graph-only content or edge changes: the rebuild runs the full compartment maintenance (`updateCompartmentVisibility`), which disconnects any edge whose source node is not `isVisibleIn` the target's compartment, and a graph state may legitimately hold such an edge (wave-A's scoped restore re-creates cross-compartment edges and the pre-delta journal's whole-graph capture stored them); a rebuild after every apply would destroy the very edges the apply restored. (Cost accepted: a compartment OUTPUT node's exported-slot parameter change reaches `updateCompartmentOutputs` only at the next maintenance trigger, as in wave A.) `applyToGraph` never touches project maintenance. Node Changed applies by aspect, derived from the stored trees: only `jipipe:graph-compartment` differs -> `moveNodeToCompartment(uuid, compartment)` in place (instance identity preserved); only the visibility set differs -> replace the set in place via `graph.getVisibleCompartmentUUIDsOf(node)` (writable set: clear + addAll); anything else -> remove the live node and insert a fresh deserialized one under the same UUID (mirroring `JIPipeGraph.nodesFromJson`: `jipipe:node-info-id` -> `JIPipe.getNodes().getInfoById(...).newInstance()`, `node.fromJson(...)`, `graph.insertNode(uuid, node, compartment)`, then alias override via the new `JIPipeGraph.setAliasIdOf`, then visibility-set restore). Node Removed inverse (re-add) re-registers the RETAINED instance when one is held (identity contract, pinned with `assertSame`), else deserializes from the before-JSON; the retained reference is cleared once re-registered and re-captured from the detached instance whenever an apply removes the node. Edge changes use `connect(source, target, userCanDisconnect)` / `disconnect(source, target, false)` with slots resolved by name via the node's `getOutputSlotMap()` / `getInputSlotMap()` (the `edgesFromJson` precedent). On a project, any apply whose compartment-graph delta is non-empty or that changes any node's compartment runs inside `project.runWithDeferredCompartmentMaintenance(...)` and calls `project.rebuildCompartmentsFromGraph()` afterwards (the wave-A pattern). All primitives fire the same events user mutations fire (insertNode/removeNode/connect/disconnect); `replaceWith` is not used.

**Restore (go-to) semantics.** `goToSnapshot(entry, context)`: close the pending entry; resolve the entry (unknown -> pinned `"the entry does not belong to this journal"`); effective context = argument, else the entry's own attribution; attribution mismatch refuses with the pinned strings. Two paths:
- Unattributed legacy path (entry context null and argument null, the agent/parity contract and the dedicated journal): wave-A movement semantics on the null pseudo-stack - the entry moves between the pseudo-stack's undo and redo sides, and the chain of deltas from the current state to the entry's state is validated and applied as one bulk operation. No restore entry is recorded. This keeps `goToSnapshot(entry, null)` restorable in both directions exactly as the parity and scoping tests pin it.
- Attributed path (the design's "restore"): undo direction (target applied) - the chain is the target's context-stack entries above the target plus the target itself, newest-first inverse; redo direction (target undone) - the redo-side entries from the oldest up to and including the target, oldest-first forward. Validate the whole chain by folding; on success, record a NEW entry - name `"Restore to '<target name>'"`, description `"Restored the state of entry '<target name>'"`, icon `actions/go-jump.png`, delta = `diff(foldedTargetState, preRestoreCapture)` (before = the restored state, after = the pre-restore capture; forward is what `redo` re-applies), closed immediately (never pending), members computed uniformly via `computeMembers` like every entry (cross-listed when the delta touches other compartments). Then apply the chain to the live graphs and discard EVERY chain entry (the target included) from the acting context's stacks (`removeMember`; journal exit when no members remain; cross-listed entries keep their other contexts). The acting context's redo side then holds exactly the restore entry, flagged undone: `redo(actingContext)` re-applies its delta in one deterministic operation (to the pre-restore state), `undo(actingContext)` inverts it (back to the restored state), and the two form a stable toggle - no entry is created per cycle, no jumped-over entry is resurrected, and node instances are stable from the second toggle onward (the first re-add deserializes; the detached copy is retained and re-registered afterwards). `undo` past the toggle continues into entries older than the target (never re-targets the restore entry or a jumped-over one). An empty restore delta (target state == live state) records no entry. Set `currentSnapshot = target`, emit. An empty chain (target already current) succeeds without recording anything. ERRATUM 2026-12-04 (final-review adjudication): the earlier wording was ambiguous about which entries are discarded - it is ALL chain entries including the target; the target's content stays reachable through the restore toggle and the older entries, its per-entry redoability is the documented "state, not per-entry granularity" trade-off.

**Existing suites.** `JIPipeProjectHistoryJournalTest` keeps passing unchanged (the open-entry contract). The 18 scoping tests are re-pinned in Tasks 7 and 8: most survive with assertions rewritten from reflection to public API; two change semantics deliberately (cross-listing restores instead of refusing; see Task 7). The parity test is never modified.

## Review Focus

- Undo in compartment A while compartment B has newer changes must leave B byte-identical - pinned by `undoInALeavesBUntouched` (Task 7).
- A cross-listed entry must apply exactly once: undoing it from one member stack makes it skip/redo consistently in the other - pinned by `crossListedEntryAppliesOnce` (Task 7).
- A no-op mutation must write no entry and a rapid-fire sequence of mutations must keep every entry restorable - pinned by `emptyDeltaDiscardsTheEntry` (Task 6) and the unchanged parity suite (Task 10).
- Restore to an older entry must be deterministic on both sides: the recorded restore entry's delta is what redo re-applies, never a jump-time capture - pinned by `restoreIsRedoDeterministic` (Task 8).
- A re-added node must keep identity, alias, and visibility overrides - pinned by `removedNodeIsReRegisteredWithItsInstance` and `visibilitySetsSurviveRestore` (Task 5).

---

### Task 1: Graph and project state capture

**Files:**
- Create: `jipipe-core/src/main/java/org/hkijena/jipipe/api/history/diff/JIPipeGraphState.java`
- Create: `jipipe-core/src/main/java/org/hkijena/jipipe/api/history/diff/JIPipeProjectState.java`
- Test: `jipipe-core/src/test/java/org/hkijena/jipipe/api/history/diff/JIPipeGraphStateTest.java`

**Interfaces:**
- Consumes: `JIPipeGraph` (`getGraphNodes()`, `getUUIDOf(node)`, `getSlotEdges()`, `getVisibleCompartmentUUIDsOf(node)`, `canUserDisconnect(source, target)`), `JIPipeGraphNode` serialization via `JsonUtils.toJsonNode(node)`, `JsonUtils.getObjectMapper()`.
- Produces (used by every later task):
  - `public static JIPipeGraphState capture(JIPipeGraph graph)`
  - `public Map<String, JsonNode> getNodeStates()` - node UUID string -> serialized node JSON, unmodifiable, insertion-ordered
  - `public Map<String, JsonNode> getEdgeStates()` - edge key -> `{"user-can-disconnect": bool, "metadata": {...}}`, unmodifiable
  - `public Map<String, Set<UUID>> getVisibilitySets()` - node UUID string -> copied visibility set, unmodifiable
  - `public UUID getCompartmentOfNode(String nodeUuid)` - parses `jipipe:graph-compartment` from the stored JSON; empty string or missing -> null
  - `public static String edgeKey(UUID sourceNode, String sourceSlot, UUID targetNode, String targetSlot)` - format `<src>|<slot>-><tgt>|<slot>` (lives here, not in the differ, so state and delta share one definition)
  - `public static JIPipeGraphNode deserializeNode(JsonNode nodeJson, JIPipeValidationReportContext context, JIPipeValidationReport issues)` - `jipipe:node-info-id` lookup -> `newInstance()` -> `fromJson(...)`; no graph registration (the apply registers)

- [ ] **Step 1: Write the failing tests**

In `JIPipeGraphStateTest` (setup like `AutomationHistoryParityTest`: `JIPipe.ensureInstance()`, `new JIPipeProject()`, `project.addCompartment("A")`, node infos picked by capability with `assumeTrue`):

```java
@Test
void captureHoldsNodeAndEdgeState() {
    // two nodes in compartment A connected by an edge
    JIPipeGraphState state = JIPipeGraphState.capture(project.getGraph());
    assertEquals(2, state.getNodeStates().size());
    assertEquals(contextA.toString(), state.getNodeStates()
            .get(a1Uuid.toString()).get("jipipe:graph-compartment").asText());
    assertEquals(1, state.getEdgeStates().size());
    // the edge record carries the identity and the metadata
    var entry = state.getEdgeStates().values().iterator().next();
    assertTrue(entry.get("user-can-disconnect").asBoolean());
    assertNotNull(entry.get("metadata").get("ui-shape"));
}

@Test
void captureHoldsVisibilitySets() {
    project.getGraph().getVisibleCompartmentUUIDsOf(node).add(contextB);
    JIPipeGraphState state = JIPipeGraphState.capture(project.getGraph());
    assertTrue(state.getVisibilitySets().get(nodeUuid.toString()).contains(contextB));
}

@Test
void deserializeNodeReproducesNameAndInfoId() {
    node.setCustomName("Roundtrip");
    JsonNode json = state.getNodeStates().get(nodeUuid.toString());
    JIPipeGraphNode copy = JIPipeGraphState.deserializeNode(json, context, issues);
    assertEquals("Roundtrip", copy.getName());
    assertEquals(json.get("jipipe:node-info-id").asText(), copy.getInfo().getId());
    assertTrue(issues.isEmpty(), "fromJson consumed the JSON without issues");
}

@Test
void projectStatePairsBothGraphs() {
    JIPipeProjectState state = JIPipeProjectState.capture(project);
    assertEquals(2, state.getGraph().getNodeStates().size());
    assertEquals(1, state.getCompartmentGraph().getNodeStates().size(),
            "the compartment graph holds the one compartment node");
}
```

The deserialized-node test asserts the round-trip of name and info id plus an empty validation report; the node's UUID only materializes at registration time, which the apply (Task 5) is responsible for.

- [ ] **Step 2: Run to verify failure**

Run: `mvn -o -pl jipipe-core test -Dtest=JIPipeGraphStateTest`
Expected: COMPILATION ERROR (classes do not exist).

- [ ] **Step 3: Implement `JIPipeGraphState` and `JIPipeProjectState`**

Plain value holders built by `capture(...)`; no graph references retained (only JSON + copied sets). `deserializeNode` mirrors the per-node part of `JIPipeGraph.nodesFromJson` (JIPipeGraph.java:1145-1216) without registration.

- [ ] **Step 4: Run to verify pass**

Run: `mvn -o -pl jipipe-core test -Dtest=JIPipeGraphStateTest`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add jipipe-core/src/main/java/org/hkijena/jipipe/api/history/diff/ jipipe-core/src/test/java/org/hkijena/jipipe/api/history/diff/
git commit -m "feat(#1418): serialized graph/project state capture for the diff journal"
```

### Task 2: General tree diff

**Files:**
- Create: `jipipe-core/src/main/java/org/hkijena/jipipe/api/history/diff/JIPipeTreeDiff.java`
- Test: `jipipe-core/src/test/java/org/hkijena/jipipe/api/history/diff/JIPipeTreeDiffTest.java`

**Interfaces:**
- Produces: `public static List<Entry> diffTrees(JsonNode before, JsonNode after)`; `Entry` with `getPath()` (dot-separated object fields, `[i]` for array elements, e.g. `jipipe:metadata-v1.location/_.x`), `getType()` (`Added|Removed|Changed`), `getBefore()`, `getAfter()`. Equal trees -> empty list. Pure, UI-free; later shared by the dock, time machine, and the agent diff operation.

- [ ] **Step 1: Write the failing tests**

```java
@Test void identicalTreesDiffToEmpty() { /* deep-copy a node JSON twice, assert empty */ }
@Test void changedLeafIsReportedWithPath() { /* change "jipipe:node:name" in the after tree; expect one Changed entry with that path and both values */ }
@Test void addedAndRemovedFieldsAreReported() { /* remove one key, add another; expect one Removed and one Added entry */ }
@Test void arrayDifferencesUseIndices() { /* two-element array vs three-element; expect entries with "[2]" in the path */ }
```

- [ ] **Step 2: Run to verify failure**

Run: `mvn -o -pl jipipe-core test -Dtest=JIPipeTreeDiffTest`
Expected: COMPILATION ERROR.

- [ ] **Step 3: Implement `JIPipeTreeDiff`**

Recursive walk over object fields and array elements; `MissingNode`/absent = added/removed.

- [ ] **Step 4: Run to verify pass**

Run: `mvn -o -pl jipipe-core test -Dtest=JIPipeTreeDiffTest`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add jipipe-core/src/main/java/org/hkijena/jipipe/api/history/diff/JIPipeTreeDiff.java jipipe-core/src/test/java/org/hkijena/jipipe/api/history/diff/JIPipeTreeDiffTest.java
git commit -m "feat(#1418): general JsonNode tree diff for the history engine"
```

### Task 3: Delta model and diff computation

**Files:**
- Create: `jipipe-core/src/main/java/org/hkijena/jipipe/api/history/diff/JIPipeGraphElementChange.java`
- Create: `jipipe-core/src/main/java/org/hkijena/jipipe/api/history/diff/JIPipeGraphDelta.java`
- Create: `jipipe-core/src/main/java/org/hkijena/jipipe/api/history/diff/JIPipeProjectDelta.java`
- Create: `jipipe-core/src/main/java/org/hkijena/jipipe/api/history/diff/JIPipeGraphDiffer.java` (diff part only; fold/validate/apply come in Tasks 4-5)
- Test: `jipipe-core/src/test/java/org/hkijena/jipipe/api/history/diff/JIPipeGraphDifferDiffTest.java`

**Interfaces:**
- Consumes: Task 1 state classes and `edgeKey`.
- Produces:
  - `JIPipeGraphElementChange`: `enum Type { Added, Removed, Changed }`, `enum ElementKind { Node, Edge }`, `getType()`, `getElementKind()`, `getKey()`, `getBefore()`, `getAfter()`, `JIPipeGraphNode getRetainedInstance()` (Removed node changes only; nullable), `void setRetainedInstance(JIPipeGraphNode)`.
  - `JIPipeGraphDelta`: `List<JIPipeGraphElementChange> getNodeChanges()`, `List<JIPipeGraphElementChange> getEdgeChanges()` (unmodifiable), `boolean isEmpty()`, `JsonNode toJson()`, `static JIPipeGraphDelta fromJson(JsonNode)` with `FORMAT_ID`/`FORMAT_VERSION` constants and the envelope from the Design Decisions section.
  - `JIPipeProjectDelta`: `getGraph()`, `getCompartmentGraph()`, `boolean isEmpty()`.
  - `JIPipeGraphDiffer.diff(JIPipeGraphState, JIPipeGraphState)` and `diff(JIPipeProjectState, JIPipeProjectState)`.

- [ ] **Step 1: Write the failing tests**

```java
@Test void identicalStatesDiffToEmpty() { /* capture twice, both diffs isEmpty() */ }
@Test void addedNodeIsReportedAsAddedWithAfterJson() { /* capture, insertNode, capture, diff: one Added node change keyed by the new UUID, before == null */ }
@Test void removedNodeIsReportedAsRemovedWithBeforeJson() { /* the mirror case; after == null */ }
@Test void changedNodeKeepsBothTrees() { /* capture, setCustomName, capture, diff: one Changed change, before/after names differ */ }
@Test void edgeChangesUseIdentityKeys() { /* capture, connect, capture: one Added edge change whose key equals JIPipeGraphState.edgeKey(...) */ }
@Test void membershipMoveIsANodeChange() { /* capture, moveNodeToCompartment(uuid, otherContext), capture: the node is Changed, and its before/after "jipipe:graph-compartment" differ */ }
@Test void deltaJsonRoundTrips() { /* build a delta with one of each change kind, toJson -> fromJson, compare change kinds/keys/before/after; retained instances survive in memory but not in JSON (fromJson leaves getRetainedInstance() null) */ }
@Test void unchangedElementsCostNothing() { /* 200 nodes, change one: exactly one node change, no edge changes */ }
```

- [ ] **Step 2: Run to verify failure**

Run: `mvn -o -pl jipipe-core test -Dtest=JIPipeGraphDifferDiffTest`
Expected: COMPILATION ERROR.

- [ ] **Step 3: Implement the delta classes and the diff**

Diff = per-key map difference with `equals` on JsonNode (`JsonNode.equals` is deep). Edge `userCanDisconnect` lives inside the record JSON, so an edgeChanged is detected by record inequality. Node changes for Removed capture `retainedInstance` later (Task 5 passes it in) - `diff` leaves it null.

- [ ] **Step 4: Run to verify pass**

Run: `mvn -o -pl jipipe-core test -Dtest=JIPipeGraphDifferDiffTest`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add jipipe-core/src/main/java/org/hkijena/jipipe/api/history/diff/ jipipe-core/src/test/java/org/hkijena/jipipe/api/history/diff/
git commit -m "feat(#1418): whole-element graph delta model and differ"
```

### Task 4: Fold and validation (refusal strings)

**Files:**
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/api/history/diff/JIPipeGraphDiffer.java`
- Test: `jipipe-core/src/test/java/org/hkijena/jipipe/api/history/diff/JIPipeGraphDifferFoldTest.java`

**Interfaces:**
- Produces:
  - `public static JIPipeProjectState fold(JIPipeProjectState state, JIPipeProjectDelta delta, boolean forward)` - pure: returns a new state with the delta applied to the maps (forward = after-states, inverse = before-states); no graph touched
  - `public static String validate(JIPipeProjectState liveState, JIPipeProjectDelta delta, boolean forward)` - null = applicable; otherwise a refusal reason
  - `public static class ChainStep { public final JIPipeProjectDelta delta; public final boolean forward; }`
  - `public static String validateChain(JIPipeProjectState liveState, List<ChainStep> chain)` - folds step by step, first violation wins

- [ ] **Step 1: Write the failing tests**

```java
@Test void applicableDeltaValidatesToNull() { /* entry delta of an add applied inverse against the post-state: validate == null */ }
@Test void missingElementRefuses() { /* inverse of an add against a state without the node: the generic string "the entry's changes do not match the current state anymore" */ }
@Test void presentButUnexpectedElementRefuses() { /* forward of an add when the node already exists: the generic string */ }
@Test void compartmentOrphanRefusesWithPinnedString() {
    // live state: compartment C exists, node n member of C; delta inverse removes C
    // (build the delta by diffing a state with C against one without, with n absent from both node maps,
    //  then validate the inverse against a state that still has n in C)
    assertEquals("undoing this would hide nodes that were added into compartment 'C' afterwards; undo those changes first",
            JIPipeGraphDiffer.validate(live, delta, false));
}
@Test void chainValidationFoldsInOrder() { /* two steps: revert an add then revert a connect; chain valid; swapping the chain order makes the second step fail (edge before its node exists) -> refusal */ }
```

The pinned compartment string's name comes from the compartment node JSON's `jipipe:node:name` parameter of the removed compartment.

- [ ] **Step 2: Run to verify failure**

Run: `mvn -o -pl jipipe-core test -Dtest=JIPipeGraphDifferFoldTest`
Expected: COMPILATION ERROR.

- [ ] **Step 3: Implement fold and validate**

Validation checks presence only (Changed elements are force-set; see Design Decisions). Fold applies node maps and edge maps per direction, then the structural pass: compartment existence for every node's `jipipe:graph-compartment`, edge endpoints present. Validation of the compartment-removal case runs the orphan check on the folded state and formats the pinned string with the removed compartment's name (from the delta's before-JSON of the compartment node).

- [ ] **Step 4: Run to verify pass**

Run: `mvn -o -pl jipipe-core test -Dtest=JIPipeGraphDifferFoldTest`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add jipipe-core/src/main/java/org/hkijena/jipipe/api/history/diff/JIPipeGraphDiffer.java jipipe-core/src/test/java/org/hkijena/jipipe/api/history/diff/JIPipeGraphDifferFoldTest.java
git commit -m "feat(#1418): delta fold and refusal-first validation"
```

### Task 5: Live apply (identity, visibility, events)

**Files:**
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/api/nodes/JIPipeGraph.java` (add `public void setAliasIdOf(JIPipeGraphNode node, String aliasId)` next to `getAliasIdOf` at :196; writes `nodeAliasIds`, no event)
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/api/history/diff/JIPipeGraphDiffer.java` (apply part)
- Test: `jipipe-core/src/test/java/org/hkijena/jipipe/api/history/diff/JIPipeGraphDifferApplyTest.java`

**Interfaces:**
- Produces:
  - `public static void applyToProject(JIPipeProject project, JIPipeProjectDelta delta, boolean forward)`
  - `public static void applyToGraph(JIPipeGraph graph, JIPipeGraphDelta delta, boolean forward)` (single-graph variant for the dedicated journal; no compartment maintenance)
  - Project maintenance runs for compartment-graph deltas and membership changes only (see the Design Decisions Apply rule: a rebuild after every apply disconnects legitimate cross-compartment edges). Tests: `maintenanceRebuildRunsForMembershipChanges` (content-only delta alone does not rebuild; a membership-change delta rebuilds and `getCompartments()` gains the stray compartment) and `crossCompartmentEdgeSurvivesAnApply` (a legit cross-compartment edge re-created by an apply is still present afterwards).

#### Erratum recorded during wave C1 execution (2026-12-03)

Task 5 initially implemented an "always wrap + always rebuild" variant (a controller ruling), and Task 7 proved it destroys every cross-compartment edge (the rebuild's `updateCompartmentVisibility` disconnects edges whose source is not `visibleIn` the target's compartment, which is the normal state for a direct A->B node edge, and wave-A's scoped restore re-created exactly that). The ruling was reverted; the Apply rule above is binding: conditional wrap (compartment-graph delta non-empty OR any node's compartment changed). The T5 test `applyToProjectAlwaysRunsTheCompartmentMaintenanceRebuild` and the T5 fix-round commits implementing it are superseded by this erratum.
- Consumes: Task 1 `deserializeNode`, Task 3/4 model; graph primitives `insertNode(UUID, node, compartment)`, `removeNode(node, false)`, `connect(source, target, userCanDisconnect)`, `disconnect(source, target, false)`, `moveNodeToCompartment`, `getVisibleCompartmentUUIDsOf`, `getOutputSlotMap()`/`getInputSlotMap()` by name; project `runWithDeferredCompartmentMaintenance` + `rebuildCompartmentsFromGraph`.

Apply rules (from the Design Decisions section): dependency-safe ordering; Changed nodes by aspect (`jipipe:graph-compartment`-only -> in-place move; visibility-only -> in-place set replace; else remove + deserialize + insert under the same UUID + `setAliasIdOf` + visibility restore); Removed inverse re-registers the retained instance when held (and clears the reference), else deserializes; every apply that removes a node stores the detached instance as the change's `retainedInstance`.

- [ ] **Step 1: Write the failing tests**

```java
@Test void forwardThenInverseRoundTripsTheLiveGraph() {
    // capture S0; mutate (add node, connect, rename, move); capture S1; delta = diff(S0, S1)
    // applyToProject(project, delta, true) on a fresh copy of S0's graphs -> capture equals S1 (deep)
    // applyToProject(project, delta, false) -> capture equals S0 (deep)
}
@Test void removedNodeIsReRegisteredWithItsInstance() {
    // journal-free: build the delta of a removal; applyToGraph inverse;
    // assertSame(theRemovedInstance, graph.getNodeByUUID(uuid))
}
@Test void removedNodeKeepsAliasAndVisibility() {
    // node with alias (setAliasIdOf) and a visibility override removed; inverse apply;
    // assertEquals(alias, graph.getAliasIdOf(node)); assertTrue(node.isVisibleIn(otherContext))
}
@Test void membershipOnlyChangeKeepsTheInstance() {
    // delta whose node change differs only in jipipe:graph-compartment;
    // applyToProject; assertSame(instance, graph.getNodeByUUID(uuid));
    // assertEquals(newCompartment, graph.getCompartmentUUIDOf(node))
}
@Test void applyFiresTheSameEventsAsUserMutations() {
    // record NodeAdded/NodeRemoved/NodeConnected/NodeDisconnected/GraphChanged events during apply;
    // an add+connect delta fires NodeAdded then NodeConnected (and GraphChanged), not a bare GraphChanged only
}
@Test void visibilityOnlyChangeIsInPlace() { /* delta differing only in the visibility set: instance kept, set replaced */ }
```

- [ ] **Step 2: Run to verify failure**

Run: `mvn -o -pl jipipe-core test -Dtest=JIPipeGraphDifferApplyTest`
Expected: COMPILATION ERROR (apply methods missing; `setAliasIdOf` missing).

- [ ] **Step 3: Implement `setAliasIdOf` and the apply routines**

- [ ] **Step 4: Run to verify pass**

Run: `mvn -o -pl jipipe-core test -Dtest=JIPipeGraphDifferApplyTest`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add jipipe-core/src/main/java/org/hkijena/jipipe/api/nodes/JIPipeGraph.java jipipe-core/src/main/java/org/hkijena/jipipe/api/history/diff/JIPipeGraphDiffer.java jipipe-core/src/test/java/org/hkijena/jipipe/api/history/diff/JIPipeGraphDifferApplyTest.java
git commit -m "feat(#1418): live delta apply with identity contract and visibility restore"
```

### Task 6: Entry model and journal lifecycle

**Files:**
- Create: `jipipe-core/src/main/java/org/hkijena/jipipe/api/history/JIPipeHistoryEntry.java`
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/api/history/JIPipeHistoryJournal.java` (add `default boolean isApplying() { return false; }` with Javadoc: true while the journal itself applies deltas; listeners and the journal ignore journal-caused events)
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/api/history/JIPipeProjectHistoryJournal.java` (lifecycle only: fields, snapshot/snapshotSync, closePending, getSnapshots, getUndoSnapshot/getRedoSnapshot/getCurrentSnapshot, clear, isApplying; undo/redo/goToSnapshot temporarily delegate to the old behavior or throw `UnsupportedOperationException` - Task 7/8 replace them; keep the file compiling)
- Test: `jipipe-core/src/test/java/org/hkijena/jipipe/api/history/JIPipeHistoryEntryLifecycleTest.java`

**Interfaces:**
- Produces `JIPipeHistoryEntry`:
  - `String getId()` (UUID string, assigned at open), `LocalDateTime getCreationTime()`, `String getName()`, `String getDescription()`, `Icon getIcon()`, `UUID getCompartment()` (primary context), `JIPipeProjectDelta getDelta()` (null while pending), `boolean isPending()`, `boolean isUndone()`, `Set<UUID> getMemberContexts()`, `boolean restore()` (delegates to the owning journal's `goToSnapshot(this, getCompartment())`)
- Journal internals (private): `entries` (creation order, includes the pending one), per-context `undoStacks`/`redoStacks` (context UUID -> ordered entry references), `pendingEntry` + `pendingBeforeState` + `pendingNodeInstances` (uuid -> live instance references), `applying`, `refusalReason`, `currentSnapshot`; `stackOf(UUID)`; `closePending()`; `computeMembers(delta, primary)` per the Design Decisions; retention per member stack.
- `getSnapshots()` returns every journal entry (closed, either stack side, and the pending one) in creation order.

- [ ] **Step 1: Write the failing tests**

```java
@Test void snapshotOpensAVisiblePendingEntry() { /* snapshot(...): getSnapshots().size() + 1 immediately; the entry isPending() and getDelta() == null */ }
@Test void nextInteractionClosesWithExactDelta() { /* snapshot; insertNode; snapshot again: the first entry's delta holds exactly the added node (one Added change); the second is pending */ }
@Test void emptyDeltaDiscardsTheEntry() { /* snapshot; change nothing; snapshot: the first entry is gone, getSnapshots().size() == 1 */ }
@Test void undoClosesThePendingEntryFirst() { /* snapshot; mutate; undo(context): succeeds and the pending entry's delta is computed afterwards (getDelta() != null) and it is the undone entry */ }
@Test void entryIdsAreStableAndUnique() { /* two entries: distinct non-empty ids; the same entry returns the same id twice */ }
@Test void retentionEvictsPerContextStack() { /* maxEntries = 2; three entries in A, one in B: A's oldest is evicted (getSnapshots holds 3: two A + one B), B's entry survives */ }
@Test void maxEntriesZeroDisablesJournaling() { /* maxEntries = 0: snapshot writes nothing */ }
@Test void clearRemovesEverything() { /* entries, pending, refusal reason, current hint all reset; HistoryChangedEvent emitted */ }
```

- [ ] **Step 2: Run to verify failure**

Run: `mvn -o -pl jipipe-core test -Dtest=JIPipeHistoryEntryLifecycleTest`
Expected: COMPILATION ERROR.

- [ ] **Step 3: Implement the entry class and the lifecycle**

`undo`/`redo`/`goToSnapshot` bodies are still the old ones or `UnsupportedOperationException` placeholders - only lifecycle tests run in this task. Stack management (per-context undo/redo lists) exists already: `closePending` appends to the member stacks, and the lifecycle tests observe membership through `getSnapshots()`/`getMemberContexts()`, never through the internal lists. Keep `JIPipeProjectHistoryJournalTest` temporarily excluded from expectations (it asserts undo; if it now fails because undo is a placeholder, mark it with a `@Disabled("rewired in Task 7")` ONLY if needed - remove the annotation in Task 7).

- [ ] **Step 4: Run to verify pass**

Run: `mvn -o -pl jipipe-core test -Dtest=JIPipeHistoryEntryLifecycleTest`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add jipipe-core/src/main/java/org/hkijena/jipipe/api/history/ jipipe-core/src/test/java/org/hkijena/jipipe/api/history/
git commit -m "feat(#1418): delta-based journal entries with lazy close and per-context retention"
```

### Task 7: Undo, redo, and cross-listing

**Files:**
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/api/history/JIPipeProjectHistoryJournal.java` (undo/redo bodies, member computation wiring, echo suppression)
- Modify: `jipipe-core/src/test/java/org/hkijena/jipipe/api/history/JIPipeProjectHistoryJournalScopingTest.java` (re-pin)
- Create: `jipipe-core/src/test/java/org/hkijena/jipipe/api/history/JIPipeProjectJournalCrossListingTest.java`

**Interfaces:** consumes Tasks 4-6. Journal behavior per the Design Decisions (undo/redo walks, validation refusal, members from delta, echo suppression).

- [ ] **Step 1: Re-pin the scoping suite (keep names, rewrite assertions to public API)**

Per-test disposition in `JIPipeProjectHistoryJournalScopingTest`:

- KEEP unchanged: `compartmentHelpersAttributedToCompartmentsContext`, `compartmentEntriesAreNotAttributedToTheCompartmentsUuid`, `unattributedEntriesRestoreViaTheLegacyPath` (Task 8 restores its `@Disabled` - it calls go-to), `crossEdgeSurvivesScopedRestore`, `scopedRestoreDoesNotAliasTheJournalState`, `scopedRedoRestoresEdgesAndParameters`, `compartmentGraphRestorePreservesNodeContents`, `compartmentGraphRestoreSyncsMembershipsIntoRestoredCompartment`, `compartmentsUndoRefusesWhenNodesWereAddedIntoTheNewCompartment` (all their pinned strings and `assertSame` identity assertions hold under the delta engine; the last one exercises the pinned orphan string through the engine's fold validation).
- REWRITE `undoSkipsForeignEntriesAndRestoresOwnCompartment`: drop the reflection helpers; after `undo(contextA)` assert a2 gone, b2 present, and `journal.getSnapshots()` contains the `"Add a2"` entry now on A's redo side (observable via a following `undo(contextA)` refusing and `redo(contextA)` restoring a2).
- REWRITE `undoCapturesAfterStateAndRedoReapplies`: the `getAfterGraph()` assertions are gone (wave-A afterState mechanics deleted); assert instead that the undone entry's delta is non-empty and holds the `Added` node change, then that redo restores the node count and name.
- REWRITE `undoWithUnknownContextRefuses`: the scenario needs REAL mutations - back-to-back snapshots without a change produce empty deltas and are discarded. Insert a node after each snapshot so every entry is non-empty; keep every pinned refusal string byte-identical (`"no changes to undo in this context"`, `"no editing context given"`, `"no changes to redo in this context"`); the final `undo(context)` after a further snapshot + mutation must succeed.
- REWRITE `entriesKeepTheirAttribution`: add a real mutation between the two snapshots (the first would otherwise close with an empty delta and be discarded); both entries then keep their attributions (context and null).
- REWRITE `undoInALeavesBUntouched`: B's changes move into a SEPARATE entry (own snapshot attributed to contextB) - under the delta model a single entry spanning A and B is cross-listed and its undo reverts both (the wave-A full-copy entry that silently captured B's changes cannot exist). The test's intent is preserved: undo in A reverts only A's entry; B's node, its parameters, and B's edge survive.
- REWRITE `crossEdgeToRemovedNodeRefuses` -> rename to `crossListedRemovalIsUndoableFromTheOtherCompartment`: journal the connect (`snapshot("Connect", ...)` then `connect`, then `snapshot("Remove b1", contextB, null)`), remove b1, then `undo(contextA)` SUCCEEDS: the removal entry's delta holds both the node removal and the edge removal (removeNode disconnects), so it is cross-listed into A (the killed edge touched A), and A's undo re-adds b1 and the edge; pin `assertSame(b1, graph.getNodeByUUID(b1Uuid))` (identity contract through cross-listing). This replaces wave A's refusal: under the decided cross-listing rule the change that dropped a cross-compartment edge is visible (and undoable) in both compartments.
- REWRITE `undoStackHoldsAtMostMaxEntries`: public API + a real mutation per snapshot (empty deltas discard); keep it as the maxEntries pin via `getSnapshots()` sizes.

Delete the reflection helpers `undoStackOf`/`redoStackOf`/`liveStackOf`.

- [ ] **Step 2: Run to verify failure**

Run: `mvn -o -pl jipipe-core test -Dtest=JIPipeProjectHistoryJournalScopingTest`
Expected: FAIL (undo/redo still placeholders).

- [ ] **Step 3: Implement undo/redo and members**

Walks, validation via `JIPipeGraphDiffer.validate`, apply wrapped in `applying` scope, refusal strings, `currentSnapshot`, event emit. @Disabled removal scope for this task: remove the class-level `@Disabled` from `JIPipeProjectHistoryJournalTest` (it must pass unchanged) and from `JIPipeProjectHistoryJournalScopingTest`, re-annotating ONLY its three go-to tests (`goToSnapshotMovesOnlyContextEntries` in its rewritten `restoreToOlderEntryJumpsAndRecordsThePreRestoreState` form, `refusedGoToLeavesStacksAndGraphUntouched`, `unattributedEntriesRestoreViaTheLegacyPath`) with `@Disabled("rewired in Task 8")` - they call the go-to placeholder. The two parity `@Disabled`s stay until Task 8. `JIPipeProjectHistoryJournalTest` must pass again unchanged.

- [ ] **Step 4: Write the cross-listing tests**

```java
@Test void crossListedEntryIsOnEveryAffectedStack() {
    // entry delta adds a node in A and one in B (snapshot, two insertNode, snapshot);
    // the entry's getMemberContexts() contains contextA and contextB
}
@Test void crossListedEntryAppliesOnce() {
    // undo(contextA) removes both nodes; undo(contextA) again refuses ("no changes to undo in this context");
    // undo(contextB) also refuses (the entry is already undone: applied exactly once);
    // redo(contextB) re-applies both nodes
}
@Test void journalIgnoresItsOwnApplies() {
    // subscribe a listener to the graph that calls journal.snapshot(...) on NodeAddedEvent;
    // undo of an add applies one delta and writes NO new entry (getSnapshots() unchanged by the apply);
    // journal.isApplying() is false before and after, and the listener-observed flag during the apply is true
}
```

- [ ] **Step 5: Run everything**

Run: `mvn -o -pl jipipe-core test -Dtest='JIPipeProjectHistoryJournalScopingTest,JIPipeProjectJournalCrossListingTest,JIPipeHistoryEntryLifecycleTest,JIPipeProjectHistoryJournalTest,AutomationHistoryParityTest'`
Expected: PASS (parity included: `snapshotAgentHistory` writes null-attributed entries; their members are `{null}`).

- [ ] **Step 6: Commit**

```bash
git add jipipe-core/src/main/java/org/hkijena/jipipe/api/history/JIPipeProjectHistoryJournal.java jipipe-core/src/test/java/org/hkijena/jipipe/api/history/
git commit -m "feat(#1418): context-scoped undo/redo over entry deltas with cross-listing"
```

### Task 8: Restore semantics (go-to)

**Files:**
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/api/history/JIPipeProjectHistoryJournal.java` (goToSnapshot)
- Modify: `jipipe-core/src/test/java/org/hkijena/jipipe/api/history/JIPipeProjectHistoryJournalScopingTest.java` (go-to tests)
- Create: `jipipe-core/src/test/java/org/hkijena/jipipe/api/history/JIPipeProjectJournalRestoreTest.java`

**Interfaces:** consumes Task 4 `validateChain`/`ChainStep` and Task 5 apply. Behavior per the Design Decisions (legacy unattributed path vs attributed restore with the recorded pre-restore entry).

- [ ] **Step 1: Re-pin the go-to scoping tests**

- KEEP `unattributedEntriesRestoreViaTheLegacyPath` unchanged (both-direction `goToSnapshot(entry, null)`; wave-A movement semantics on the pseudo-stack).
- REWRITE `goToSnapshotMovesOnlyContextEntries` -> rename to `restoreToOlderEntryJumpsAndRecordsThePreRestoreState`: entries A1, B1, A2 as before; `goToSnapshot(a1, contextA)` succeeds; assert: the B1 mutation survives (foreign entries untouched); the A-mutations are reverted; `getSnapshots()` contains a new entry named `"Restore to 'A1'"` attributed to contextA and `getCurrentSnapshot() == a1`; a following `redo(contextA)` re-applies the restore entry's delta in one deterministic operation and restores the pre-restore state (all three nodes back) - ERRATUM 2026-12-04: the original wording said `undo`, but the Design Decisions ("the restore entry is the only redo-side entry"), wave-A parity (after a go-to the acting context's undo side is empty; the redo returns via the moved entries' jump-time states), and the pinned `restoreIsRedoDeterministic` all require `redo`; the restore entry is recorded flagged-undone on the acting context's redo side with delta `diff(foldedTargetState, preRestoreCapture)`.
- REWRITE `refusedGoToLeavesStacksAndGraphUntouched`: keep the atomicity intent via the attribution refusal - `goToSnapshot(b1Entry, contextA)` refuses with `"the entry belongs to a different editing context"`, and afterwards: the graphs are untouched, the stacks are untouched, and `undo(contextA)` still targets the same newest entry as before the attempt. Additionally pin one restore-direction case: `goToSnapshot(undoneEntry, contextA)` (redo direction) forward-applies the chain and records the restore entry.

- [ ] **Step 2: Run to verify failure**

Run: `mvn -o -pl jipipe-core test -Dtest=JIPipeProjectHistoryJournalScopingTest`
Expected: FAIL (go-to still placeholder).

- [ ] **Step 3: Implement goToSnapshot**

Both paths from the Design Decisions; refusal strings pinned; empty chain short-circuits.

- [ ] **Step 4: Write the restore tests**

```java
@Test void restoreIsRedoDeterministic() {
    // E1 adds node1, E2 adds node2 (same context); restore to E1 (records the restore entry,
    // E2 discarded for this context); then mutate again (add node3);
    // redo(context) re-applies the restore entry's delta in one operation: node3 and the
    // pre-restore additions (node1, node2) are all present again - deterministic, no jump-time capture
    // (the wave-A muddle - redo re-restoring jump-time state for middle entries - is structurally gone)
}
@Test void restoreDiscardsTheSkippedEntries() { /* after restore to E1, E2 is gone from getSnapshots(); the restore entry is the newest */ }
@Test void restoreToNewerUndoneEntryAppliesForward() { /* undo twice, restore to the older undone entry: forward chain, state at that entry's after-state */ }
@Test void refusedRestoreIsAtomic() { /* a chain whose validation fails (a node the chain needs was removed and is not restorable in this context) refuses with the generic string; graphs and stacks unchanged */ }
```

- [ ] **Step 5: Run everything**

Run: `mvn -o -pl jipipe-core test -Dtest='JIPipeProjectHistoryJournalScopingTest,JIPipeProjectJournalRestoreTest,JIPipeProjectJournalCrossListingTest,JIPipeHistoryEntryLifecycleTest,JIPipeProjectHistoryJournalTest,AutomationHistoryParityTest'`
Expected: PASS.

- [ ] **Step 6: Commit**

```bash
git add jipipe-core/src/main/java/org/hkijena/jipipe/api/history/JIPipeProjectHistoryJournal.java jipipe-core/src/test/java/org/hkijena/jipipe/api/history/
git commit -m "feat(#1418): chain-based restore with recorded pre-restore entry"
```

### Task 9: Dedicated graph journal onto the engine

**Files:**
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/api/history/JIPipeDedicatedGraphHistoryJournal.java`
- Create: `jipipe-core/src/test/java/org/hkijena/jipipe/api/history/JIPipeDedicatedGraphHistoryJournalTest.java`

**Interfaces:** reimplemented on `JIPipeGraphState`/`JIPipeGraphDelta`/`JIPipeHistoryEntry` with a single null-context pseudo-stack (its `Snapshot` inner class and the synthetic "Before undo" entry are deleted). The `compartment` arguments stay accepted-but-ignored (the standalone-graph editor passes a context that does not apply here). Public API unchanged: constructor, `getGraph()`, everything from the interface.

- [ ] **Step 1: Write the failing tests**

```java
@Test void snapshotMutateUndoRedo() { /* capture-based: snapshot, insertNode, undo -> node gone; redo -> node back */ }
@Test void goToSnapshotWorksBothDirections() { /* the unattributed legacy path over the single pseudo-stack */ }
@Test void retentionUsesTheSetting() { /* maxEntries = 2, three snapshots -> two entries */ }
@Test void lazyCloseComputesExactDeltas() { /* two snapshots around one mutation: first entry's delta is exactly that mutation */ }
```

- [ ] **Step 2: Run to verify failure**

Run: `mvn -o -pl jipipe-core test -Dtest=JIPipeDedicatedGraphHistoryJournalTest`
Expected: COMPILATION ERROR or FAIL.

- [ ] **Step 3: Reimplement on the engine**

Same open/close/undo/redo/go-to machinery as the project journal minus compartments/members/cross-listing. Note for the implementer: share code with the project journal where it is mechanical (the entry lifecycle), but do NOT force a common abstract class if the delta-only (no compartment graph) differences make it awkward - two clear implementations are acceptable; what must NOT reappear is a second diff engine or full-state storage.

- [ ] **Step 4: Run to verify pass**

Run: `mvn -o -pl jipipe-core test -Dtest=JIPipeDedicatedGraphHistoryJournalTest`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add jipipe-core/src/main/java/org/hkijena/jipipe/api/history/JIPipeDedicatedGraphHistoryJournal.java jipipe-core/src/test/java/org/hkijena/jipipe/api/history/JIPipeDedicatedGraphHistoryJournalTest.java
git commit -m "feat(#1418): dedicated graph journal on the state-diff engine"
```

### Task 10: Cleanup and full gate

**Files:**
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/api/history/JIPipeProjectHistoryJournal.java`, `JIPipeDedicatedGraphHistoryJournal.java` (dead code)
- Whole suite.

- [ ] **Step 1: Remove dead code**

The wave-A `Snapshot` inner classes, `setAfterState`/`getAfterGraph`/`getAfterCompartmentGraph`, the old full-copy fields, and unused imports. Verify with `grep -rn "getAfterGraph\|setAfterState\|Snapshot.restore()" jipipe-core/src/main/java` that nothing references them. Confirm `JIPipeDesktopHistoryJournalUI`, `JIPipeDesktopRewireConnectionsToolUI`, and the graph editor undo/redo paths compile untouched (they only use the interface).

- [ ] **Step 2: Run the full core suite**

Run: `mvn -o -pl jipipe-core clean test`
Expected: BUILD SUCCESS, 0 failures (2 skipped is the known baseline). If `JIPipeStatisticsRegistryTest` fails with `NoSuchMethodError`, re-run with `clean` before investigating.

- [ ] **Step 3: Run the launcher gate tests**

Run: `mvn -o -pl jipipe-launcher test -Dtest=TaxonomyFullValidationTest` (guards that the new package broke no registration-side contract; expected PASS or skip if the module does not carry it in this environment).

- [ ] **Step 4: Commit**

```bash
git add -u
git commit -m "refactor(#1418): remove wave-A snapshot internals superseded by the delta journal"
```

## Self-Review Notes

- Spec coverage: sections 1-3 of the design map to Tasks 1-3 (journal model data), 4-5 (engine), 6-7 (entries, stacks, cross-listing, undo/redo), 8 (restore); section 2's tree-diff is Task 2; retention is Task 6; node-identity and event parity are Task 5; both carried-over #1418 items are Tasks 5 and 8. Section 3's OK/Cancel/Preview dialog is C2 UI and intentionally absent.
- Deliberate semantic changes vs wave A (documented, re-pinned): cross-listing makes a cross-compartment removal undoable from the other compartment instead of refused (scoping test 11 rewritten); restore records a pre-restore entry and discards skipped entries (scoping test 3 rewritten); wave-A afterState accessors are gone (scoping test 2 rewritten).
- Type consistency: `JIPipeGraphState.edgeKey` is the single key definition; `JIPipeHistoryEntry` is the single entry type for both journals; `ChainStep` is shared by validateChain and the journal's restore.
