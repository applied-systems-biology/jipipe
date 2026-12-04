# Wave C2 (#1417) Implementation Plan: editor integration of the state-diff journal

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Route every mutation (user, parameter, agent) through the C1 state-diff journal, make entries understandable (per-action summaries, reworked dock), and expose journal undo/redo plus read-only history to agents with the enriched Ask flow.

**Architecture:** Headless first (Tasks 1-7 in jipipe-core): a journal recording API for precomputed deltas, a per-node parameter burst coalescer feeding it, delta-to-summary rendering, agent entry attribution, four automation operations (undo/redo/list_history/diff_history), and the Ask envelope extension (user note, "User is afk"). Then one desktop task wires the UI: dock rework, cross-context undo/restore warning dialog, flush commit points. A final task runs the gates and the deferred-minors sweep.

**Tech Stack:** Java 21, Maven (`-o`), Swing (desktop, verified by eye), JUnit 5, the C1 engine (`org.hkijena.jipipe.api.history[.diff]`), the automation layer (`org.hkijena.jipipe.api.automation[.endpoint,.permissions]`).

**Spec:** docs/superpowers/specs/2026-12-01-undo-redo-history-redesign-design.md - sections 4 (parameter journaling and coalescing), 5 (editor integration), 6 (agent and MCP surface); section 3's OK/Cancel/Preview dialog; section 1's context list (names only for project-overview/settings). Recon: `.superpowers/sdd/2026-12-04-undo-redo-history-wave-c2/recon-journal-ui.md` and `recon-automation.md` (exact signatures + line numbers; read them before implementing).

## Global Constraints

- Registration/operation ids are stable string literals, never code-derived (`"undo"`, `"redo"`, `"list_history"`, `"diff_history"`).
- No em dashes or en dashes anywhere in code, Javadoc, comments, user-facing strings, or commit messages.
- No assumed text sizes in new UI: measure (`FontMetrics`/preferred sizes) or use fixed sizes only as gaps; dialogs may use sensible fixed sizes.
- Swing UI structure is verified by the user by eye, not by tests. Tests cover journal model, coalescing, summaries, envelope, permissions, schemas.
- Never pin exact registry sizes; presence assertions only.
- Tests never use reflection into journal internals; public API only.
- Maven runs offline: `mvn -o ...`. Full gate: `mvn -o -pl jipipe-core clean test` (baseline after C1: ~2561 tests, 0 failures, 2 pre-existing environment skips).
- Never `git add -A`; stage exactly the files touched. No worktrees: work in the primary checkout.
- All pinned C1 refusal strings and entry-name patterns are reused VERBATIM (list in the C1 plan's Design Decisions): "no changes to undo in this context", "no changes to redo in this context", "the entry's changes do not match the current state anymore", "would hide nodes ...", "the entry does not belong to this journal", "the entry is not part of the journal", "the entry has no editing context", "the entry belongs to a different editing context", "Agent: <operationId>", "Restore to '<target name>'".
- Branch: `1417-editor-integration`. MR closes #1417; parent #1332 stays open (D remains).

## Design decisions (rulings, binding unless the user amends)

1. **Parameter bursts are per-node entries recorded through a new journal API, not the single pending entry.** The design says "per node, bursts ... into one entry" labeled "Change parameters of node X"; C1's journal allows at most one pending entry, so concurrent bursts (multi-node dialog) cannot reuse it. A coalescer keeps per-node burst state and records closed attributed entries via the new `recordDelta`.
2. **`recordDelta` validates like every entry; on refusal it returns null and records nothing** (a burst whose node vanished mid-burst dies silently - the removing entry's before-state already contains the parameter changes, so nothing is lost). It closes any open pending entry first WITHOUT invoking the flush hook (no recursion), computes members via `computeMembers` (cross-listing for free), applies retention, fires `HistoryChangedEvent`.
3. **The flush hook is invoked at the journal funnel points only**: top of `moveNewestEntry` (undo/redo), `goToSnapshot`, and `snapshot`/`snapshotSync` - plus save, tab switch, dialog close, and parameter-panel focus loss (desktop/core seams below). The hook is the coalescer's `flushAll()`, wired by `JIPipeProject` (it owns both). Consequence (pin it): undo after an unflushed burst first records the parameter entry, so Ctrl+Z undoes the typing, not the older structural entry.
4. **Debounce = 750 ms constant** (`PARAMETER_BURST_DEBOUNCE_MS` in the coalescer), NOT a settings entry. Scheduling goes through a tiny scheduler interface so headless tests flush deterministically.
5. **Agent attribution:** `snapshotAgentHistory(ctx, opId, description, UUID compartment)`; ops with a `compartment-id` param pass the resolved UUID; compartment-graph ops (add/remove/disconnect compartment) pass `COMPARTMENTS_CONTEXT`; genuinely project-level ops (`set_project_metadata`, `create_note`) keep null attribution (their graph deltas are empty anyway and self-destruct at close). Attributed agent entries cross-list like user entries and are UI-undoable (the carried wave-A item).
6. **The parity test is deliberately modified in this wave** (scope item): keep the "Agent: " names, no-op writes nothing, restorability; agent restore moves from the legacy `goToSnapshot(entry, null)` path to the attributed path `goToSnapshot(entry, <compartment>)`, and new assertions pin `getCompartment()` and UI-undoability via `undo(compartment)`.
7. **Named contexts:** two new journal sentinels next to `COMPARTMENTS_CONTEXT`: `PROJECT_OVERVIEW_CONTEXT = 54d11e06-aa38-4ac7-8cc1-14a8ce05bfb1`, `PROJECT_SETTINGS_CONTEXT = 1aa808ec-dc2c-4dd3-9019-a2a474ed82a0`. They are accepted by the undo/redo/list_history selectors and resolve to empty stacks (pinned refusal) because producing overview/settings entries is NOT in #1417's scope (the delta model has no metadata section); documented as a known limit.
8. **Undo/redo operations:** default context = the automation context's graph override when one is set (no production setter exists in MCP dispatch today; implement the branch anyway), else the explicit selector, else fail with an `invalid` error naming the accepted selectors. Unknown compartment UUIDs fail `invalid` (consistent with `requireCompartment`). Refusals surface as `failed` with `getRefusalReason()` verbatim. `requiresEdt()`: match the precedent of the existing mutating operations.
9. **Parameter undo keeps C1's Changed-apply semantics** (whole-node replacement under the same UUID, same events). In-place per-key application would break the design's "restore applies exactly that change in reverse". UI churn from instance replacement is an eye-verification concern, not an engine change (Review Focus).
10. **The wave-A dock status feedback stays for refusals**; the carried "dock feedback rework" item is delivered as the reworked dock itself (scope selector, summaries, Restore, warning dialog).
11. **The undo/restore warning gate is UI-layer**: it consults `getNextUndoEntry`/`getNextRedoEntry`/`previewRestore` and shows OK/Cancel/Preview when the affected contexts exceed the acting one. The journal behavior is unchanged (cross-listing already applies once everywhere).

## Review Focus

- Rapid keystroke bursts (parameter text editors commit per keystroke): typing then pausing yields exactly one entry, and Ctrl+Z right after typing undoes the typing, not the previous action. Pinned by `burstIsCoalescedIntoOneEntry` and `undoFlushesTheBurstFirst` (Task 2).
- An unflushed burst on a node that is deleted before flush writes no orphan entry and leaves stacks consistent. Pinned by `burstOnDeletedNodeWritesNothing` (Task 2).
- Agent and user actions interleave in one compartment's stack in global recency order, and undoing crosses the boundary cleanly. Pinned by `agentAndUserEntriesInterleaveInOneStack` (Task 4).
- A compartment-structure change undone from a pipeline tab warns about the Compartments context (members include `COMPARTMENTS_CONTEXT`). Headless half pinned by `previewRestoreReportsCompartmentContext` (Task 1); dialog behavior verified by eye (Task 8).
- `list_history`/`diff_history` on a journal with a pending entry and `maxEntries=0` answer without mutating stacks or closing the pending entry. Pinned by `listHistoryToleratesPendingEntryAndZeroRetention` (Task 6).

---

### Task 1: Journal recording API, flush hook, and restore preview

**Files:**
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/api/history/JIPipeProjectHistoryJournal.java`
- Test: `jipipe-core/src/test/java/org/hkijena/jipipe/api/history/JIPipeProjectJournalRecordingTest.java`

**Interfaces:**
- Consumes: C1 internals (`closePending` L622, `computeMembers` L799, `registerEntryOnStacks` L685-696, validator via `JIPipeGraphDiffer`).
- Produces (Tasks 2, 5, 6, 8 rely on these):
  - `public JIPipeHistoryEntry recordDelta(JIPipeProjectDelta delta, String name, String description, Icon icon, UUID primaryContext)` - validates the delta against a fresh capture (same validator as undo/redo); on refusal returns null (no state change); on success closes the pending entry (without the flush hook), computes members uniformly via `computeMembers(delta, primaryContext, before, after)` using the folded before/after states, registers with retention, fires `HistoryChangedEvent`, returns the entry. An empty delta returns null.
  - `public void setFlushHook(Runnable flushHook)` + private invocation at the top of `moveNewestEntry`, `goToSnapshot`, `snapshot` (and the `snapshotSync` default funnels into `snapshot`, verify). Package-private setter is fine while `JIPipeProject` is the only caller (same package? `JIPipeProject` is `api.project` - use public setter with a doc comment "internal, set by the owning project").
  - `public JIPipeHistoryEntry getNextUndoEntry(UUID context)` / `public JIPipeHistoryEntry getNextRedoEntry(UUID context)` - newest entry of the context's stack without mutating anything; null when empty; null context returns null.
  - `public static final class JIPipeRestorePreview` (nested in the journal): `getRefusalReason()` (null = applicable), `getDelta()` (the union delta that would be applied), `getAffectedContexts()` (Set<UUID> from `computeMembers` of the union delta with the acting context as primary).
  - `public JIPipeRestorePreview previewRestore(JIPipeHistoryJournalSnapshot entry, UUID context)` - pure query: no stack mutation, no entry creation, no graph change; refusal reasons identical to `goToSnapshot`'s (identity, attribution, chain validation).
  - `public static final UUID PROJECT_OVERVIEW_CONTEXT` / `PROJECT_SETTINGS_CONTEXT` (literal UUIDs from Design decision 7).

- [ ] **Step 1: Write the failing tests** in `JIPipeProjectJournalRecordingTest` (setup pattern: `JIPipe.ensureInstance()`, `new JIPipeProject()`, capability-picked node infos with `assumeTrue`):
  - `recordDeltaRegistersAttributedEntry`: record a one-node Changed delta attributed to compartment A; assert the entry is closed, `getCompartment()` == A, member contexts == {A}, listed in `getSnapshots()`, undo(A) applies the inverse (node back to before-state).
  - `recordDeltaCrossListsLikeEveryEntry`: delta touching A and B -> members {A, B}; one apply.
  - `recordDeltaRefusalReturnsNull`: a Changed for a UUID that does not exist -> null, stacks and graphs untouched, no entry listed.
  - `recordDeltaEmptyDeltaReturnsNull`.
  - `flushHookRunsBeforeUndoRedoGoToAndSnapshot`: set the hook to a counting runnable; call undo, redo, goToSnapshot, snapshot; assert 4 invocations and that each ran BEFORE the operation (observable via an ordering flag; the hook writes a marker entry count).
  - `nextUndoAndRedoEntries`: empty context -> null; after two entries -> newest first; does not move entries (calling twice returns the same).
  - `previewRestoreIsPure`: build E1, E2 (same context), restore-preview to E1 -> refusalReason null, affectedContexts {A}, stacks and graphs byte-identical after the query, no "Restore to" entry recorded.
  - `previewRestoreRefusal`: foreign-context entry -> the pinned refusal string, nothing mutated.
  - `previewRestoreReportsCompartmentContext`: an entry whose delta includes a compartment-graph change -> affectedContexts contains `COMPARTMENTS_CONTEXT` and the acting context.
- [ ] **Step 2: Run:** `mvn -o -pl jipipe-core test -Dtest=JIPipeProjectJournalRecordingTest` - expect FAIL (methods missing).
- [ ] **Step 3: Implement** the five API surfaces. Reuse the existing validation/registration paths; do not duplicate validator or member logic.
- [ ] **Step 4: Run** the new class AND `mvn -o -pl jipipe-core test -Dtest='JIPipeProjectJournalRestoreTest,JIPipeProjectHistoryJournalScopingTest,JIPipeProjectJournalCrossListingTest,JIPipeHistoryEntryLifecycleTest,JIPipeProjectHistoryJournalTest,AutomationHistoryParityTest'` - expect all PASS (no C1 behavior change).
- [ ] **Step 5: Commit** `feat(#1417): journal recording api, flush hook, and restore preview`

### Task 2: Parameter burst coalescer

**Files:**
- Create: `jipipe-core/src/main/java/org/hkijena/jipipe/api/history/JIPipeParameterBurstScheduler.java` (interface)
- Create: `jipipe-core/src/main/java/org/hkijena/jipipe/api/history/ExecutorJIPipeParameterBurstScheduler.java` (daemon `ScheduledExecutorService` impl)
- Create: `jipipe-core/src/main/java/org/hkijena/jipipe/api/history/JIPipeParameterJournalCoalescer.java`
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/api/project/JIPipeProject.java` (construct + wire the coalescer next to the journal at ctor L160 area; public `flushParameterHistory()`; flush at the top of the `saveProject` funnel)
- Test: `jipipe-core/src/test/java/org/hkijena/jipipe/api/history/JIPipeParameterJournalCoalescerTest.java`

**Interfaces:**
- Consumes: Task 1's `recordDelta` + `setFlushHook`; `JIPipeGraphNode` parameter emitters (`ParameterChangedEvent`, key `String`); the FindPanel per-node subscription precedent (`JIPipeDesktopFindPanel` L589-601: subscribe on graph node-added, weak/unsubscribe on node-removed - read it and mirror the mechanism); `journal.isApplying()`.
- Produces:
  - `public class JIPipeParameterJournalCoalescer`: ctor `(JIPipeProject project, JIPipeProjectHistoryJournal journal, JIPipeParameterBurstScheduler scheduler)`; `public static final int PARAMETER_BURST_DEBOUNCE_MS = 750`; `public void flushAll()`; `public void flushNode(UUID nodeUuid)`; `public void close()` (cancel timer, unsubscribe everything).
  - `public interface JIPipeParameterBurstScheduler`: `void schedule(UUID nodeUuid, Runnable flush, long delayMs)`; `void cancel(UUID nodeUuid)`. The executor impl replaces any pending flush for the same node (debounce).
  - Coalescer behavior: parameter events fire AFTER the write, so the before-state cannot be captured at the first event (ERRATUM 2026-12-04, controller: the original "capture before-JSON at the first event" wording was impossible - the event's payload already contains the first-written value). Instead the coalescer keeps a per-node pre-state cache: captured when the node is subscribed (graph node-added), pinned as the burst's before at burst open, refreshed after each flush; at flush the pinned tree's structural fields (compartment, alias, slots, metadata, visibility stamp) are synced from the live node so the recorded entry is a PURE parameter delta (structural changes belong to their own entries). If different, build `JIPipeProjectDelta` with a single project-graph `Changed` node change and `recordDelta(delta, "Change parameters of node " + node.getDisplayname(), <description listing the changed keys>, <existing icon of your choice, e.g. actions/edit.png>, <node's current compartment UUID from the after-state>)`; null result = discard (deleted mid-burst). A node's display name changes via the SAME path (key `jipipe:node:name` - renames are parameter changes; direct `setCustomName` bypasses the event and stays an accepted limitation, recon-journal-ui 4).
  - `JIPipeProject.flushParameterHistory()`: coalescer.flushAll(); called by the save funnel and by the desktop seams (Task 8).
- Test scheduler: a manual in-test implementation that records scheduled flushes and runs them on demand.

- [ ] **Step 1: Write the failing tests** (real project + graph, manual scheduler):
  - `burstIsCoalescedIntoOneEntry`: 10 rapid `setParameter` calls on one node (values a=1..10), then run the scheduled flush once: exactly one entry, name `Change parameters of node <name>`, attributed to the node's compartment.
  - `firstBeforeLastAfter`: node param starts 0; burst sets 1 then 2 then 3; flush; the entry's delta before-JSON holds 0, after-JSON holds 3 (parse the stored trees).
  - `separateNodesProduceSeparateEntries`: interleaved bursts on two nodes, flush both: two entries, each single-node.
  - `rescheduleDebouncesTheFlush`: two events 100 events apart, only ONE flush runnable per node pending (scheduler saw a cancel + reschedule), flush runs once.
  - `undoFlushesTheBurstFirst`: structural entry E1 (add node via journal), then open a burst on that node, then `journal.undo(context)` WITHOUT manual flush: the undo applies the just-recorded parameter entry (node back to pre-burst state), E1 still on the undo stack.
  - `burstOnDeletedNodeWritesNothing`: open a burst, remove the node via a journal-attributed path, flush: no new entry, stacks consistent, no exception.
  - `echoSuppressionDuringApply`: run `journal.undo(context)` that replaces a node (Changed apply) while the coalescer is attached: no new parameter entry is recorded from the apply's own events.
  - `renameIsAParameterEntry`: set the node's name parameter key inside a burst -> entry delta carries the `jipipe:node:name` change.
  - `saveFlushes`: burst open, then save through the `JIPipeProject.saveProject` overload the other overloads delegate to (recon-journal-ui 5 lists the candidates L521/604/614/1757 - flush at that single funnel point), burst closed without the timer: entry exists.
  - `maxEntriesZeroWritesNothing`: journal with maxEntries 0 -> bursts record nothing.
- [ ] **Step 2: Run:** `mvn -o -pl jipipe-core test -Dtest=JIPipeParameterJournalCoalescerTest` - expect FAIL.
- [ ] **Step 3: Implement** the coalescer + scheduler + project wiring. Keep the subscription lifecycle tight: subscribe on node-added, unsubscribe on node-removed, `close()` on project disposal if a disposal hook exists (if none, document the daemon thread as project-lifetime).
- [ ] **Step 4: Run** the new class + the Task 1 class + the C1 history suites (Step 4 list of Task 1) - all PASS.
- [ ] **Step 5: Commit** `feat(#1417): parameter burst coalescing into journal entries`

### Task 3: Delta summaries (headless renderer for dock and dialogs)

**Files:**
- Create: `jipipe-core/src/main/java/org/hkijena/jipipe/api/history/diff/JIPipeDeltaSummaries.java`
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/api/history/diff/JIPipeGraphState.java` (extract a package-visible `static UUID compartmentOf(JsonNode nodeJson)` reused by the journal's `computeMembers` and the summarizer - no duplicated parsing)
- Test: `jipipe-core/src/test/java/org/hkijena/jipipe/api/history/diff/JIPipeDeltaSummariesTest.java`

**Interfaces:**
- Produces:
  - `public final class JIPipeDeltaSummaries`: `public static List<String> summarize(JIPipeProjectDelta delta, NameResolver resolver)` and `public static Map<UUID, List<String>> summarizeByContext(JIPipeProjectDelta delta, NameResolver resolver)`.
  - `public interface JIPipeDeltaSummaries.NameResolver`: `String nodeName(String nodeUuid)` (null when unknown), `String compartmentName(UUID compartmentUuid)`.
  - Summary grammar (pin EXACTLY in tests): "Added node 'X'", "Removed node 'X'", "Changed parameter 'key' of node 'X'", "Changed 3 parameters of node 'X'", "Moved node 'X' to compartment 'B'", "Moved 3 nodes to compartment 'B'", "Connected 'X' to 'Y'", "Disconnected 'X' from 'Y'", "Changed connection between 'X' and 'Y'", "Added compartment 'B'", "Removed compartment 'B'"; a change kind not covered (e.g. visibility-set-only) renders "Changed node 'X'". Node display names come from the stored JSONs when present (key `jipipe:node:name`, fallback `jipipe:node-info-id`), else the resolver. ERRATUM 2026-12-04 (task-review adjudication): edge `Changed` changes and compartment-graph edge changes MUST render a line - the design's section-3 preview shows "exactly what will change", and both are producible by journaled actions (the edge ui-shape toggle; removeCompartment's boundary rewire). "Changed connection between 'X' and 'Y'" resolves endpoint names like the other edge lines (compartment names for compartment-graph edges).
  - Context grouping per change: node changes -> before- and after-compartment (parsed via the extracted helper); edge changes -> the compartments of both endpoints (resolver or delta); compartment-graph changes -> `COMPARTMENTS_CONTEXT` plus the changed compartment UUIDs. Contexts with no resolvable name render as their UUID string.
- [ ] **Step 1: Write the failing tests** - one per grammar line above (build deltas by performing real journal actions on a real project, then summarize; assert exact strings), plus `groupingCoversAllTouchedContexts` (a delta touching A, B, and the compartment graph groups under all three).
- [ ] **Step 2: Run:** `mvn -o -pl jipipe-core test -Dtest=JIPipeDeltaSummariesTest` - expect FAIL.
- [ ] **Step 3: Implement.** No UI code here. Reuse the tree diff for parameter-key extraction (which keys differ between before/after trees under the parameters subtree) - the C1 tree diff already does dotted-key comparison.
- [ ] **Step 4: Run** the new class + Task 1/2 classes - PASS.
- [ ] **Step 5: Commit** `feat(#1417): per-action delta summaries with context grouping`

### Task 4: Agent entry attribution

**Files:**
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/api/automation/JIPipeAutomationAPI.java` (new overload at L800 area; thread the compartment through the ~16 call sites: L815, 848, 1258, 1597, 1933, 2122, 2145, 2195, 2325, 2350, 2422, 2477; `ArrangeOperations.java` L240, `ModificationOperations.java` L742, `SlotOperations.java` L215, L308)
- Modify: `jipipe-core/src/test/java/org/hkijena/jipipe/api/automation/AutomationHistoryParityTest.java` (deliberate modification, Design decision 6)
- Test: `jipipe-core/src/test/java/org/hkijena/jipipe/api/automation/AutomationHistoryParityTest.java` (extended)

**Interfaces:**
- Consumes: `snapshotSync(name, description, compartment, icon)` (arg 3 = the context); `requireCompartment`/`resolveCompartmentUUID` (JIPipeAutomationAPI L3140/L3467); `COMPARTMENTS_CONTEXT`.
- Produces: `public static void snapshotAgentHistory(AutomationContext ctx, String operationId, String description, UUID compartment)` - delegates to `snapshotSync("Agent: " + operationId, description, compartment, null)`. The old 3-arg overload stays for project-level ops.
- Call-site mapping: ops with a resolved `compartment-id` pass it (add_node, remove_node, move_node, set_parameter, connect/disconnect ops, expand_canvas, arrange, slot ops, modification ops); compartment-graph ops (add_compartment L2325, remove_compartment L2350, disconnect_compartment L2422) pass `COMPARTMENTS_CONTEXT`; set_project_metadata L2477 keeps the 3-arg overload (metadata is not part of `JIPipeProjectState`, so its delta is empty and self-destructs). ERRATUM 2026-12-04 (controller, after the implementer flagged it): create_note L1597 ALSO passes the resolved compartment - notes are captured graph nodes, so its delta is NOT empty; an unattributed note entry would sit invisible on the null pseudo-stack, against #1417's "entries land on the context the operation mutates".

- [ ] **Step 1: Extend the parity test FIRST (RED):**
  - Keep: "Agent: " name prefixes, `readOnlyOperationsDoNotSnapshot`, `placeNodeCommitWritesExactlyOneEntry`, `arrangeNodesWritesHistoryOnlyWhenApplied`, `expandCanvasOfAnEmptyCompartmentWritesNoEntry`, no-op writes nothing.
  - Change: `agentMutationSnapshotRestoresThePreMutationState` and `rapidFireMutationsKeepEveryEntryRestorable` restore via `goToSnapshot(entry, <compartment A>)` (attributed path - expect the "Restore to ..." entry in the count assertions); add `agentEntriesAreAttributedAndUiUndoable`: after `add_node` into compartment A assert `entry.getCompartment()` equals A, members contain A, `journal.undo(A)` restores the pre-mutation state (Ctrl+Z parity), and a SECOND undo undoes the user/older entry (interleaving); add `agentAndUserEntriesInterleaveInOneStack`: user snapshot action then agent add_node then user action, undo(A) twice crosses the agent entry cleanly.
- [ ] **Step 2: Run** the parity test - expect FAIL on the new attribution assertions.
- [ ] **Step 3: Implement** the overload + thread the ~16 call sites.
- [ ] **Step 4: Run** the full parity class + `JIPipeProjectJournalRestoreTest` (attribution changes member computation) - PASS.
- [ ] **Step 5: Commit** `feat(#1417): attribute agent history entries to the mutated context`

### Task 5: Undo/redo automation operations

**Files:**
- Create: `jipipe-core/src/main/java/org/hkijena/jipipe/api/automation/operations/HistoryOperations.java` (undo + redo inner classes; list/diff join in Task 6)
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/plugins/automation/AutomationPlugin.java` (register `"undo"`, `"redo"`)
- Test: `jipipe-core/src/test/java/org/hkijena/jipipe/api/automation/operations/AutomationUndoRedoOperationsTest.java`
- Modify: `jipipe-core/src/test/java/org/hkijena/jipipe/api/automation/permissions/AutomationPermissionServiceTest.java` (presence assertions for the new ids)

**Interfaces:**
- Consumes: Task 1 journal API; `journal.undo(context)`/`redo(context)` + `getRefusalReason()` (verbatim); `requireCompartment`; the C1 refusal strings.
- Produces:
  - Operation id `"undo"` (and `"redo"`): schema `{"type":"object","additionalProperties":false,"properties":{"compartment-id":{"type":"string","description":"Compartment UUID, or a named context: compartments, project-overview, project-settings. Omit to use the agent's stage context when one is set."}}}`. Resolution order: explicit selector (named -> sentinel constants; UUID -> `requireCompartment`) > graph override from `AutomationContext` (if `getGraph()` returns a non-default override - implement the branch, no production setter exists) > IAE (endpoint code `invalid`) with message naming the accepted selectors.
  - `isReadOnly()` false (Ask default; NO extra `setDefaultState` pin needed - the service test already pins non-read-only -> Ask), `getCategory()` per the existing mutating-op precedent, `requiresEdt()` matching the existing mutating ops (check `add_node`).
  - Execution: `boolean ok = journal.undo(resolved)`; false -> `throw new IllegalStateException(journal.getRefusalReason())` (endpoint code `failed`, reason verbatim); true -> result `{"undone": true}` (redo: `{"redone": true}`).

- [ ] **Step 1: Write the failing tests:** `schemaIsClosedAndDocumentsSelectors` (parse `getInputSchema()`: additionalProperties false, optional compartment-id, description lists the three named contexts); `undoAppliesTheInverseDeltaViaTheJournal` (attributed entry -> op with compartment-id -> pre-mutation state, `{"undone":true}`); `refusalSurfacesVerbatim` (empty stack -> exception message exactly "no changes to undo in this context"); `namedContextsResolve` (compartments -> COMPARTMENTS_CONTEXT works on a compartment-graph entry; project-overview/project-settings resolve and refuse with the pinned empty-stack string); `unknownCompartmentFailsInvalid` (IAE from `requireCompartment`); `missingSelectorFailsNamingSelectors` (no compartment-id, no override -> IAE listing accepted selectors); permission test: `resolve(undo) == Ask` and `resolve(list_history) == Allow` (Task 6 id, added here to keep the permission roundtrip in one place).
- [ ] **Step 2: Run:** `mvn -o -pl jipipe-core test -Dtest=AutomationUndoRedoOperationsTest` - expect FAIL.
- [ ] **Step 3: Implement** the two operations + registration.
- [ ] **Step 4: Run** the new class + `AutomationPermissionServiceTest` + the parity suite - PASS.
- [ ] **Step 5: Commit** `feat(#1417): permission-gated undo and redo automation operations`

### Task 6: list_history and diff_history operations

**Files:**
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/api/automation/operations/HistoryOperations.java` (add the two read-only inner classes)
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/plugins/automation/AutomationPlugin.java` (register `"list_history"`, `"diff_history"`)
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/api/history/JIPipeProjectHistoryJournal.java` (add `public JIPipeProjectDelta diffToCurrent(JIPipeHistoryJournalSnapshot entry)` - fold the entry's state via the existing journal-private chain walk, capture live, `JIPipeGraphDiffer.diff`; foreign/unknown entry -> `IllegalStateException` with the pinned strings; pure query, no mutation)
- Test: `jipipe-core/src/test/java/org/hkijena/jipipe/api/automation/operations/AutomationHistoryOperationsTest.java`

**Interfaces:**
- Produces:
  - `"list_history"`: read-only, schema `{compartment-id?: string}` (same selector grammar; absent = ALL journal entries, the merged view). Result: array of `{"id", "timestamp" (ISO-8601), "name", "description", "context" (primary UUID or null), "pending": bool, "undone": bool}` in creation order. Read-only calls never close a pending entry and never flush.
  - `"diff_history"`: read-only, schema `{"entry-id": string (required)}`; result = the entry's `diffToCurrent` delta rendered through `JIPipeProjectDelta.toJson()` (the documented `jipipe-graph-delta` envelope, verbatim schema).
- [ ] **Step 1: Write the failing tests:** `listHistoryReturnsEntriesInCreationOrder` (name/timestamp/id present); `listHistoryFiltersByContext` (memberships); `listHistoryToleratesPendingEntryAndZeroRetention` (pending entry listed with `"pending": true`, stacks unchanged after the call, no entry closed - assert via `getNextUndoEntry` equality and entry count); `diffHistoryReturnsTheJournalEnvelope` (entry id -> envelope with format `jipipe-graph-delta`, version 1, matching a hand-derived delta); `diffHistoryRefusesUnknownAndForeign` (pinned strings); both ops are `isReadOnly()` true (permission Allow).
- [ ] **Step 2: Run:** `mvn -o -pl jipipe-core test -Dtest=AutomationHistoryOperationsTest` - expect FAIL.
- [ ] **Step 3: Implement** the ops + `diffToCurrent` (reuse the chain walk; do not duplicate fold logic).
- [ ] **Step 4: Run** the new class + Task 5 class + parity - PASS.
- [ ] **Step 5: Commit** `feat(#1417): read-only list_history and diff_history operations`

### Task 7: Enriched Ask flow: user note, preview payload, and the afk status

**Files:**
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/api/automation/endpoint/AutomationInstanceEndpoint.java` (ask answer carrier + envelope)
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/automation/JIPipeDesktopMCPIntegration.java` (PendingAsk payload + answer carrier; `answerAsk` overload with note; timeout -> afk)
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/automation/MCPAskPresenter.java` + `DefaultAskPresenter` (bubble content: Preview button + note field)
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/servers/mcp/MCPBrokerServer.java` (`postToInstance` reads the error `code` instead of collapsing; `forward` maps `afk` and appends `user-note`)
- Modify: `docs/superpowers/specs/2026-11-16-mcp-server-design.md` (envelope codes + afk + note, sections 6 and 13)
- Test: `jipipe-core/src/test/java/org/hkijena/jipipe/api/automation/endpoint/AutomationAskEnvelopeTest.java`

**Interfaces:**
- Produces:
  - `public final class AutomationAskAnswer` (in `api/automation`): static factories `approved(String note)`, `denied(String note)`, `afk()`; accessors `isApproved()`, `getNote()` (nullable), `isAfk()`. `AskPromptHandler.ask` (endpoint seam) returns `AutomationAskAnswer` instead of boolean; `PendingAsk.answer(...)` carries it; the 300 s timeout path answers `afk()`.
  - Envelope: deny -> `{"ok":false,"code":"denied",...}` (unchanged); afk -> `{"ok":false,"code":"afk","error":"User is afk: no decision within 300 seconds"}`; approved with a note -> `{"ok":true,"result":...,"user-note":"<note>"}` (field omitted when the note is blank).
  - Broker: `postToInstance` parses `code` from the error JSON (no more IOException collapse); `forward` renders `afk` as the distinct agent-visible text "User is afk: the request timed out without a decision. You may retry later." and appends "User note: <note>" to the result text when present.
  - Bubble (UI, verified by eye): the ask balloon gains a Preview button opening a modal dialog with operation id, description, category, project, and the pretty-printed input params, plus allow once / allow everything (this project) / deny and an optional single-line note field; `answerAsk(ask, approved, grantAlways, note)`. The 360 s `FORWARD_TIMEOUT` > 300 s ask bound invariant stays (document it next to the constant).
- [ ] **Step 1: Write the failing tests** (headless; drive the endpoint mapping through its ask-handler seam with a stub handler if the endpoint needs a live server, extract the mapping into a package-visible helper so the test stays headless): `denyProducesDeniedCode`, `afkProducesAfkCodeWithDistinctMessage`, `noteTravelsInUserNoteField`, `blankNoteOmitsTheField`, `brokerForwardsAfkTextAndNote` (broker-side mapping unit; if the broker class is not headless-testable, test the mapping helper and note it in the report).
- [ ] **Step 2: Run:** `mvn -o -pl jipipe-core test -Dtest=AutomationAskEnvelopeTest` - expect FAIL.
- [ ] **Step 3: Implement** the carrier, envelope, broker mapping, and the bubble changes.
- [ ] **Step 4: Run** the new class + the automation operation tests + parity - PASS.
- [ ] **Step 5: Commit** `feat(#1417): enriched ask flow - user note, preview payload, afk status`

### Task 8: Desktop integration: dock rework, warning dialog, flush seams

**Files:**
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/apps/grapheditor/history/JIPipeDesktopHistoryJournalUI.java` (verify exact path from recon; scope selector, summary rendering, Restore + warning dialog)
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/apps/grapheditor/JIPipeDesktopGraphEditorUI.java` (undo/redo interception L1275-1315; Group/Isolate context fix - the actions passing a node UUID as journal context)
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/utils/JIPipeDesktopTabPane.java` (public tab-activation listener near L87/L193)
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/components/parameter/JIPipeDesktopParameterFormPanel.java` (flush on `showDialog` close; focus-loss flush seam)
- Modify: project workbench/editor wiring to register the tab-activation flush (exact site: wherever editors receive the project)
- Create: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/apps/grapheditor/history/JIPipeDesktopCrossContextUndoDialog.java` (OK/Cancel/Preview)

**Interfaces:**
- Consumes: Tasks 1-3 (`getNextUndoEntry`, `getNextRedoEntry`, `previewRestore`, `JIPipeDeltaSummaries`), `project.flushParameterHistory()` (Task 2).
- Behavior (UI, verified by eye; NO Swing structure tests):
  - Dock: scope selector "This tab" (filter `entry.getMemberContexts().contains(context)`) / "All contexts" (every entry); rows render the entry name plus the delta summary line(s) (summaries of a non-pending entry; pending rows show the name only); buttons: Undo, Redo, Restore (replaces Go to; calls `previewRestore` -> dialog when affected contexts exceed the acting one, else direct `goToSnapshot`), Snapshot, Clear. Refusal feedback stays on the status bar.
  - Editor undo/redo (shortcuts and buttons): before dispatching, check `getNextUndoEntry`/`getNextRedoEntry`; when the entry's member contexts exceed the acting context, show the same OK/Cancel/Preview dialog (default = plain warning text with the other context names; Preview expands the per-context summary groups); Cancel aborts.
  - Flush seams: tab activation -> `project.flushParameterHistory()`; parameter dialog close -> same; focus loss from the node-parameters dock -> same (KeyboardFocusManager-based check scoped to the dock, or per-editor focus listeners - implementer's choice, eye-verified).
  - Group/Isolate actions pass the editor's editing context instead of a node UUID.
- [ ] **Step 1: Implement** the dock, dialog, interception, and flush wiring. Measure text-dependent sizes; dialog sized like every other app dialog.
- [ ] **Step 2: Compile + run the focused history suites:** `mvn -o -pl jipipe-core test -Dtest='JIPipeProjectJournalRecordingTest,JIPipeParameterJournalCoalescerTest,JIPipeDeltaSummariesTest,AutomationHistoryParityTest'` - PASS (no headless regressions from UI wiring).
- [ ] **Step 3: Commit** `feat(#1417): history dock rework, cross-context warning dialog, flush seams`

### Task 9: Cleanup, gates, deferred-minors sweep

**Files:** whatever the sweep touches.

- [ ] **Step 1: Dead-code and consistency sweep:** no leftover boolean ask paths (`grep -rn "answerAsk(.*boolean" `), the old 3-arg `snapshotAgentHistory` used only by the project-level ops, no duplicate compartment-parsing (Task 3's extraction actually used by `computeMembers`), Javadoc coherent (envelope codes, selector grammar, sentinels).
- [ ] **Step 2: Full core gate:** `mvn -o -pl jipipe-core clean test` - expect 0 failures, the 2 pre-existing environment skips (count grows only by the new suites' skips).
- [ ] **Step 3: Launcher gate:** `mvn -o -pl jipipe-launcher test -Dtest=TaxonomyFullValidationTest` (reinstall core to `.m2` first to avoid the stale-jar trap).
- [ ] **Step 4: Resolve the wave's deferred-minors list** (ledgered during tasks; nothing deferred survives to merge).
- [ ] **Step 5: Commit** `refactor(#1417): wave C2 cleanup and gates` (only if the sweep changed files).

## Verification (whole wave)

- Focused suites per task; full core gate at Task 9 and before the MR.
- `AutomationHistoryParityTest` green WITH the new attribution pins; C1's scoping/restore/cross-listing suites untouched and green.
- The dock, warning dialog, Ask bubble/preview, and parameter flush seams are verified by the user by eye in the running app after the MR is open (the user tests from the main checkout).
