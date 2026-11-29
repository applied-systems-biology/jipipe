# ACP Agent Context, Auth, Export and Working Spinner Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Give ACP agents (opencode, Claude Code, ...) first-class context, login, transcript export and turn progress in JIPipe's AI chat, and fix the compartment-removal permission and event gaps.

**Architecture:** Engine-level additions live in `org.hkijena.jipipe.api.acp` (provisioner, exporters, typed auth exception); UI additions in the existing chat and assistant panels; new discovery read-back goes through two `Meta` automation operations. Everything engine-side is headless and unit-tested; the UI is verified by eye.

**Tech Stack:** Java 21, Maven, Swing (FlatLaf), Jackson 2, ACP SDK 0.81.0, JUnit 5.

**Spec:** `docs/superpowers/specs/2026-11-25-acp-agent-context-auth-export-design.md`

## Global Constraints

- No em dashes (U+2014) or en dashes (U+2013) anywhere: code, Javadoc, comments, UI strings.
- Registered ids (operations, functions, data types, tiers) are stable string literals; never code-derived.
- No Swing interaction/structure tests. The user verifies UI by eye. Tests only for non-trivial logic: algorithms, serialization round-trips, id stability, ordering, idempotency, fail-closed guards, ship-set pins.
- Registry-aware tests assert presence, never an exact count, for anything a plugin can register into. Exact counts are allowed for generated ship sets with one owner.
- Commits: `type(#1376): subject` with a lowercase imperative subject; stage files explicitly (no `git add -A`).
- Never assume text sizes: measure via `FontMetrics` / preferred sizes; `setPreferredSize` on text-bearing components is a review defect unless measured or a pure gap.
- Secrets: never write tokens or endpoint credentials into provisioned files or logs.
- Run `mvn -q compile -pl jipipe-core` before claiming any Java step done.

## Review Focus

1. **User's `AGENTS.md` already has content.** A user file with their own rules must keep every byte outside the managed markers, and a second provisioning run must not duplicate or grow the file.
2. **Agent cwd is not writable / is a temp dir.** Provisioning must log and continue; the session must open regardless.
3. **Transcript with tool groups and streamed chunks.** The Markdown export must not emit one line per chunk; a 200-chunk answer is one paragraph.
4. **open() fails for a reason that is not auth.** The typed exception must only be raised for `AUTHENTICATION_REQUIRED`; every other failure keeps its current message path.
5. **Compartment removal when the user granted broad Modify.** It must still ask; and a refused/empty compartment removal must not report false success.

---

### Task 1: Picker search control + inventory quickies

**Files:**
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/ai/assistant/JIPipeDesktopAgentPickerPanel.java`
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/api/acp/AcpSessionUpdateTranslator.java`
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/api/acp/AcpSessionManager.java`
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/ai/assistant/JIPipeDesktopAcpSessionListPanel.java`
- Test: `jipipe-core/src/test/java/org/hkijena/jipipe/api/acp/AcpSessionManagerInMemoryTest.java`

**Interfaces:**
- Consumes: existing `AcpSession.captureProtocolState(AcpSchema.SessionUpdate)`.
- Produces: `void AcpSessionManager.onMetadataChange(Consumer<String> sessionRecordId)`; `AcpSessionRecord.getUpdatedAtEpochMs()` / `setUpdatedAtEpochMs(long)` (already present).

- [ ] **Step 1: Write the failing test** in `AcpSessionManagerInMemoryTest`: a metadata-change test that opens a session against the mock agent, sends a `session_info_update` with a title, and asserts (a) exactly one metadata event fires with the record id, (b) the record title is the new one, (c) an `updatedAt` ISO-8601 value moves `getUpdatedAtEpochMs()` forward.

- [ ] **Step 2: Run it and confirm it fails** because `onMetadataChange` does not exist.

Run: `mvn test -pl jipipe-core -Dtest=AcpSessionManagerInMemoryTest -Dsurefire.failIfNoSpecifiedTests=false`

- [ ] **Step 3: Implement**

In `AcpSessionManager`: add `private final CopyOnWriteArrayList<Consumer<String>> metadataConsumers` and `public void onMetadataChange(Consumer<String> consumer)`. In `AcpSession.captureProtocolState`, for `SessionInfoUpdate`: set the title when non-null, parse `updatedAt()` with `java.time.OffsetDateTime.parse` / `Instant.parse` inside a `try/catch (DateTimeParseException ignored)`, and return true. At the end of a state-changing capture, fan out the record id to the metadata consumers (catch and log consumer exceptions, the same way the update fan-out does). In `AcpSessionUpdateTranslator`, the final `return Optional.empty()` branch logs `logger.debug("Ignoring unknown session update: {}", update.getClass().getSimpleName())` when the update is an `AcpSchema.UnknownSessionUpdate`.

In `JIPipeDesktopAcpSessionListPanel`: subscribe to the manager's metadata channel once the panel is attached to a runtime (the same place it obtains its chat log / runtime today), and on a metadata event for the rendered record re-render that row (`repaint()` is enough; the renderer reads the record live).

In `JIPipeDesktopAgentPickerPanel`: replace `private final JTextField searchField = new JTextField();` with `private final JIPipeDesktopSearchTextField searchField = new JIPipeDesktopSearchTextField();`; all reads of `searchField.getText()` become `searchField.getTextField().getText()`; the placeholder is set on `searchField.getTextField().putClientProperty("JTextField.placeholderText", "Search agents")` (the same shape `JIPipeDesktopAISettingsStorePage:328-330` uses). Remove the now-unused `JTextField` import if nothing else uses it.

- [ ] **Step 4: Run the test and the class suite; both green.**

Run: `mvn test -pl jipipe-core -Dtest='AcpSessionManagerInMemoryTest,AcpSessionUpdateTranslatorTest,AcpDebugAgentSdkChainTest' -Dsurefire.failIfNoSpecifiedTests=false`

- [ ] **Step 5: Commit**

```bash
git add jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/ai/assistant/JIPipeDesktopAgentPickerPanel.java \
        jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/ai/assistant/JIPipeDesktopAcpSessionListPanel.java \
        jipipe-core/src/main/java/org/hkijena/jipipe/api/acp/AcpSessionManager.java \
        jipipe-core/src/main/java/org/hkijena/jipipe/api/acp/AcpSessionUpdateTranslator.java \
        jipipe-core/src/test/java/org/hkijena/jipipe/api/acp/AcpSessionManagerInMemoryTest.java
git commit -m "feat(#1376): live session metadata and the picker search control"
```

---

### Task 2: Compartment removal permission, events, and the false-success fix

**Files:**
- Create: `jipipe-core/src/main/java/org/hkijena/jipipe/api/automation/operations/CompartmentOperations.java`
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/api/automation/JIPipeAutomationAPI.java` (add `removeCompartment`, fix `removeNode`)
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/api/automation/permissions/AutomationPermissionService.java`
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/plugins/automation/AutomationPlugin.java` (register the operation)
- Test: `jipipe-core/src/test/java/org/hkijena/jipipe/api/automation/permissions/AutomationPermissionServiceTest.java` (extend, it exists)
- Test: `jipipe-core/src/test/java/org/hkijena/jipipe/api/automation/CompartmentRemovalTest.java`

**Interfaces:**
- Consumes: `JIPipeProject.removeCompartment(JIPipeProjectCompartment)` (already emits `CompartmentRemovedEvent` on the project emitter), `JIPipeProject.findCompartment(String)`, `TaxonomyView.behaviorFlags`, the existing bus event `CompartmentChangedEvent(projectId, compartmentId, name, action)` (actions "added"/"renamed" already published).
- Produces: operation id `graph.remove_compartment`; `AutomationPermissionService#setDefaultState(String operationId, AutomationPermissionState state)`; `JIPipeAutomationAPI.removeCompartment(AutomationContext ctx, String compartmentId) -> void`; bus event action `"removed"`.

**Controller amendment (2026-11-25, pre-dispatch):** the plan originally created a new `CompartmentRemovedEvent` bus event class; ruled against - the existing `CompartmentChangedEvent` already carries an `action` field and is published with "added" and "renamed" today, so removal publishes `CompartmentChangedEvent(..., "removed")`. Consistent vocabulary, one fewer class.

- [ ] **Step 1: Write the failing permission test**

```java
@Test
void removeCompartmentAsksEvenWithBroadModifyGrant() {
    AutomationPermissionService service = new AutomationPermissionService();
    service.grantAlways("add_node", "project-a");          // a broad Modify grant
    AutomationOperation op = new CompartmentOperations.RemoveCompartment();
    assertEquals(AutomationPermissionState.Ask, service.resolve(op, "project-a"),
            "compartment removal has its own default and is not covered by another operation's grant");
}

@Test
void explicitUserAllowWins() {
    AutomationPermissionService service = new AutomationPermissionService();
    service.setUserState("graph.remove_compartment", AutomationPermissionState.Allow);
    assertEquals(AutomationPermissionState.Allow,
            service.resolve(new CompartmentOperations.RemoveCompartment(), "project-a"));
}
```

- [ ] **Step 2: Run it, confirm it fails** (`RemoveCompartment` / `setDefaultState` missing).

- [ ] **Step 3: Implement the permission part**

`AutomationPermissionService`: add a `ConcurrentHashMap<String, AutomationPermissionState> defaultStates` and `public void setDefaultState(String operationId, AutomationPermissionState state)`. Resolution order becomes: CLI override, user state, `defaultStates.get(operationId)`, then `isReadOnly() ? Allow : Ask`.

`CompartmentOperations.RemoveCompartment` (inner class, `AutomationOperation`): id `graph.remove_compartment`, category `Modify`, `isReadOnly()` false, schema `object().string("compartment-id", "Compartment UUID or alias to remove").required()`, description ending with "Removes the compartment and every node inside it. Asks for its own permission; not covered by graph edit grants." Register it in `AutomationPlugin.register()` next to the other modification operations, and call `setDefaultState("graph.remove_compartment", Ask)` once at registration (Ask is already the fallback, so this only documents and pins the default against a future change of the generic rule).

- [ ] **Step 4: Write the failing event/contract test**

```java
@Test
void removalEmitsTheProjectEventAndTheBusEvent() {
    // build a project with one compartment holding one node
    List<JIPipeProject.CompartmentRemovedEvent> uiEvents = new ArrayList<>();
    project.getCompartmentRemovedEventEmitter().subscribeLambda((emitter, event) -> uiEvents.add(event));
    List<Object> busEvents = new ArrayList<>();
    ctx.getEventBus().subscribe(event -> busEvents.add(event));
    JIPipeAutomationAPI.removeCompartment(ctx, compartmentAlias);
    assertEquals(1, uiEvents.size(), "the open workbench is told (UI refresh)");
    assertTrue(busEvents.stream().anyMatch(e -> e instanceof CompartmentChangedEvent
            && "removed".equals(((CompartmentChangedEvent) e).getAction())
            && compartmentId.toString().equals(((CompartmentChangedEvent) e).getCompartmentId())));
    assertTrue(project.getCompartments().isEmpty());
}

@Test
void removingANonRemovableNodeReportsAnError() {
    // removeNode(node, true) bails out silently when behaviorFlags(info).canExtract() is false.
    // Today only JIPipeEmptyNodeInfo (never registered) carries that flag, so the guard is
    // unreachable through the public node registry; the test pins the CONTRACT instead:
    // a refused removal must never publish NodeRemovedEvent.
    assertThrows(IllegalStateException.class,
            () -> JIPipeAutomationAPI.removeNode(ctx, "a-node-that-was-not-removed"));
}
```

- [ ] **Step 5: Implement the event part**

`JIPipeAutomationAPI.removeCompartment(AutomationContext ctx, String compartmentId)`: resolve the compartment through `ctx.getProject().findCompartment(compartmentId)` (null: `IllegalArgumentException("Compartment not found: ...")`, the same shape the rename operation uses), capture its UUID and node aliases for the event, then call `ctx.getProject().removeCompartment(compartment)` (this drives the UI emitter through the workbench's subscription) and publish one `CompartmentChangedEvent(ctx.getProjectId(), uuid, name, "removed")` on `ctx.getEventBus()`.

`JIPipeAutomationAPI.removeNode`: call `graph.removeNode(node, true)` and then verify the node is gone (`ctx.getGraph().findNode(nodeId) == null`). Only then publish `NodeRemovedEvent`; otherwise throw `IllegalStateException("Node '" + nodeId + "' was not removed")`, which the operation layer surfaces as a failed dispatch (the same contract `IllegalArgumentException` follows for bad parameters). Note in the Javadoc that the guard is latent today: `TaxonomyView.behaviorFlags(...).canExtract()` is true for every registered node and false only for `JIPipeEmptyNodeInfo`, but the unconditional event publish was still wrong.

- [ ] **Step 6: Run both test classes, green.**

Run: `mvn test -pl jipipe-core -Dtest='AutomationPermissionServiceTest,CompartmentRemovalTest' -Dsurefire.failIfNoSpecifiedTests=false`

- [ ] **Step 7: Commit**

```bash
git add jipipe-core/src/main/java/org/hkijena/jipipe/api/automation/operations/CompartmentOperations.java \
        jipipe-core/src/main/java/org/hkijena/jipipe/api/automation/events/CompartmentRemovedEvent.java \
        jipipe-core/src/main/java/org/hkijena/jipipe/api/automation/JIPipeAutomationAPI.java \
        jipipe-core/src/main/java/org/hkijena/jipipe/api/automation/permissions/AutomationPermissionService.java \
        jipipe-core/src/main/java/org/hkijena/jipipe/plugins/automation/AutomationPlugin.java \
        jipipe-core/src/test/java/org/hkijena/jipipe/api/automation/AutomationPermissionServiceTest.java \
        jipipe-core/src/test/java/org/hkijena/jipipe/api/automation/CompartmentRemovalTest.java
git commit -m "fix(#1376): compartment removal asks for its own permission and raises its events"
```

---

### Task 2b: Compartment disconnect - dedicated operation, permission, boundary guard

**Files:**
- Create: `jipipe-core/src/main/java/org/hkijena/jipipe/api/automation/operations/CompartmentDisconnectOperations.java` (or fold into `CompartmentOperations.java` from Task 2 if it exists by then - prefer folding)
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/api/automation/JIPipeAutomationAPI.java` (add `disconnectCompartment`, guard the generic connection removal)
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/plugins/automation/AutomationPlugin.java`
- Test: `jipipe-core/src/test/java/org/hkijena/jipipe/api/automation/CompartmentDisconnectTest.java`

**Interfaces:**
- Consumes: `JIPipeProject.getCompartmentGraph()`, `JIPipeGraph.disconnect(JIPipeGraphConnection, boolean)`, `updateCompartmentVisibility()` (runs on compartment graph change), `IOInterfaceAlgorithm`, `ConnectionChangedEvent(projectId, source, sourceSlot, target, targetSlot, action)`.
- Produces: operation id `graph.disconnect_compartment`; `JIPipeAutomationAPI.disconnectCompartment(AutomationContext ctx, String sourceCompartmentId, String targetCompartmentId, String outputSlotName)` (slot name nullable when the source has exactly one output).

**Controller rulings baked in (from the spec):** removal (Task 2) and disconnect are separate operations, each default Ask. The generic connection-removal operation refuses edges whose source node is a `JIPipeProjectCompartmentOutput`, directing the agent to `graph.disconnect_compartment`; plain `IOInterfaceAlgorithm` nodes stay freely editable. UI behavior unchanged.

- [ ] **Step 1: Write the failing tests**

```java
@Test
void disconnectRunsTheCompartmentCascadeAndEmitsEvents() {
    // compartment A with one output feeding compartment B through the boundary node
    List<Object> busEvents = new ArrayList<>();
    ctx.getEventBus().subscribe(busEvents::add);
    JIPipeAutomationAPI.disconnectCompartment(ctx, compartmentA, compartmentB, null);
    // cascade: the boundary node's main-graph edges into B are gone
    assertTrue(graph.getOutputOutgoingTargetSlots(boundaryOutputSlot).isEmpty(),
            "the invalidated main-graph edges are force-disconnected");
    // transfer: an IOInterfaceAlgorithm now sits at the boundary in B
    assertTrue(graph.getGraphNodes().stream().anyMatch(n -> n instanceof IOInterfaceAlgorithm
            && n.getCompartmentUUIDInParentGraph().equals(compartmentBUuid)));
    // bus: one ConnectionChangedEvent with action "removed" for the severed compartment connection
    assertTrue(busEvents.stream().anyMatch(e -> e instanceof ConnectionChangedEvent
            && "removed".equals(((ConnectionChangedEvent) e).getAction())));
}

@Test
void genericConnectionRemovalRefusesLiveBoundaryEdges() {
    assertThrows(IllegalArgumentException.class,
            () -> JIPipeAutomationAPI.removeConnection(ctx, boundaryNodeId, outputSlotName, targetNodeId, inputSlotName),
            "the agent must be routed to graph.disconnect_compartment");
}

@Test
void ioInterfaceEdgesStayEditable() {
    // after the disconnect, removing an IOInterface edge through the generic op succeeds
    assertDoesNotThrow(() -> JIPipeAutomationAPI.removeConnection(ctx, ioInterfaceId, out, targetId, in));
}
```

- [ ] **Step 2: Run, confirm failure** (`disconnectCompartment` missing).

- [ ] **Step 3: Implement**

`disconnectCompartment`: resolve both compartments (`findCompartment`), locate the compartment graph edge from the source's output slot (by name, or the single output) to the target's first input slot (missing edge: `IllegalArgumentException` naming both compartments); snapshot the main-graph edges that will be invalidated; call `compartmentGraph.disconnect(connection, true)` - the project's own listener runs `updateCompartmentVisibility()`, which force-disconnects and inserts the IO interface; verify the cascade happened (an `IOInterfaceAlgorithm` exists in the target compartment where the boundary fed it) and throw `IllegalStateException` if not; publish one `ConnectionChangedEvent(projectId, sourceCompartmentUuid, outputSlotName, targetCompartmentUuid, "input", "removed")`.

Generic connection removal guard: in the operation that disconnects main-graph edges, when the source node is a `JIPipeProjectCompartmentOutput`, throw `IllegalArgumentException("... use graph.disconnect_compartment ...")` BEFORE touching the graph.

- [ ] **Step 4: Run the test class, green** (plus the Task 2 classes to prove no interference).

Run: `mvn test -pl jipipe-core -Dtest='CompartmentDisconnectTest,CompartmentRemovalTest,AutomationPermissionServiceTest' -Dsurefire.failIfNoSpecifiedTests=false`

- [ ] **Step 5: Commit**

```bash
git add jipipe-core/src/main/java/org/hkijena/jipipe/api/automation/operations/CompartmentOperations.java \
        jipipe-core/src/main/java/org/hkijena/jipipe/api/automation/JIPipeAutomationAPI.java \
        jipipe-core/src/main/java/org/hkijena/jipipe/plugins/automation/AutomationPlugin.java \
        jipipe-core/src/test/java/org/hkijena/jipipe/api/automation/CompartmentDisconnectTest.java
git commit -m "feat(#1376): compartment disconnect runs the real cascade behind its own permission"
```

---

### Task 3: Working spinner at the transcript end

**Files:**
- Create: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/chat/ui/JIPipeDesktopAcpWorkingRow.java`
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/chat/ui/JIPipeDesktopAcpChatLogUI.java`
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/chat/ui/JIPipeDesktopAcpChatUI.java`
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/ai/assistant/JIPipeDesktopAIAssistantPanel.java`

**Interfaces:**
- Consumes: `JIPipeDesktopAcpChatUI.setBusySupplier(Supplier<Boolean>)` (existing), `JIPipeDesktopAcpChatLogUI`'s `formPanel.getContentPanel()`.
- Produces: `void JIPipeDesktopAcpChatLogUI.setWorkingSupplier(Supplier<String> workingLabel)`; `class JIPipeDesktopAcpWorkingRow extends JPanel` with `JIPipeDesktopAcpWorkingRow(String label)` and `void setLabel(String)`.

- [ ] **Step 1: Implement `JIPipeDesktopAcpWorkingRow`**

A `JPanel` with a 16x16 self-painted arc: an inner `JComponent` whose `paintComponent` draws an antialiased arc of the theme accent color, stroke 2, `startAngle` advanced by a `javax.swing.Timer` (50 ms, 12 degrees per tick). Next to it a `JLabel` whose text is the label plus the elapsed `m:ss` since construction, updated by the same timer. Start/stop the timer from `addNotify()`/`removeNotify()` so a detached row never ticks. No glyphs, no font-dependent sizes: the arc size is a fixed icon-size constant and the row's width comes from the layout. Document on the class that it is render-only and never persisted.

- [ ] **Step 2: Wire it into `JIPipeDesktopAcpChatLogUI`**

Add `private Supplier<String> workingLabel = null;` and `private JIPipeDesktopAcpWorkingRow workingRow;` plus `public void setWorkingSupplier(Supplier<String> supplier)`. In `applyQueuedEvents()`, after the batch is applied, call `syncWorkingRow(contentPanel)`; also call it from `reloadChatLog()` and from the supplier setter. `syncWorkingRow`:
- computes `String label = workingLabel == null ? null : workingLabel.get();`
- when `label == null`: remove `workingRow` if present, null it, revalidate.
- when non-null and no row exists: create it, add it to the content panel (the panel's layout the rows use), keep it last.
- before every batch apply in `applyQueuedEvents()`, if the row exists, remove it from the content panel first so streamed rows land before it, then `syncWorkingRow` re-adds it at the end.

- [ ] **Step 3: Feed it from the chat UI**

In `JIPipeDesktopAcpChatUI.refreshBusyState()`, after the existing enable/stop-button work, call `chatLogUI.setWorkingSupplier(busy ? () -> workingLabel() : null)`. `workingLabel()` returns the agent display name when known (`"<agent> is working..."`, e.g. `"OpenCode is working..."`) and `"The agent is working..."` otherwise. Read the agent name from the session controls handle's launch config name if the chat UI has it; otherwise use the generic form.

- [ ] **Step 4: Manual verification (the user's eye test)**

Build and run the app, start a session with the debug agent, send `/slow`, and confirm: a spinner appears below the last entry with a growing elapsed time, stays last while chunks stream in, and disappears when the turn ends or is stopped. Nothing appears in the persisted transcript after reload.

- [ ] **Step 5: Commit**

```bash
git add jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/chat/ui/JIPipeDesktopAcpWorkingRow.java \
        jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/chat/ui/JIPipeDesktopAcpChatLogUI.java \
        jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/chat/ui/JIPipeDesktopAcpChatUI.java \
        jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/ai/assistant/JIPipeDesktopAIAssistantPanel.java
git commit -m "feat(#1376): show a working spinner at the end of the transcript"
```

---

### Task 2c: History-journal parity for agent mutations (user principle: the agent can only do things the user can do)

**Files:**
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/api/automation/JIPipeAutomationAPI.java` (snapshot helper + calls in the mutation methods)
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/api/automation/operations/ModificationOperations.java` (snapshot in operations that mutate directly)
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/api/automation/operations/CompartmentOperations.java` (snapshot in rename/remove/disconnect)
- Test: `jipipe-core/src/test/java/org/hkijena/jipipe/api/automation/AutomationHistoryParityTest.java`

**Interfaces:**
- Consumes: `JIPipeProject.getHistoryJournal()` -> `JIPipeProjectHistoryJournal.snapshot(String name, String description, UUID compartment, Icon icon)` (the same journal the UI's undo/history panel renders; the canvas snapshots before connect/disconnect - the parity target).
- Produces: `static void JIPipeAutomationAPI.snapshotAgentHistory(AutomationContext ctx, String operationId, String description)` - resolves the project (null project: return silently, matching the ops that tolerate no project), calls `snapshot("Agent: " + operationId, description, compartmentOrNull, null)`.

**Controller rulings baked in:**
- Snapshot BEFORE the mutation (the UI's `snapshotBeforeConnect/Disconnect` precedent), so the journal entry restores the pre-mutation state.
- Name format exactly `"Agent: " + operationId` (e.g. `Agent: add_node`) so the history panel distinguishes agent actions at a glance.
- Every operation whose execute mutates project state snapshots: `add_node`, `place_node` (commit branch only), `create_note`/`place_note`, `add_connection`, `remove_connection`, `remove_node`, `move_node`, `set_parameter`, `add_compartment`, `rename_compartment`, `graph.remove_compartment`, `graph.disconnect_compartment`, `add_slot`, `remove_slot`, `expand_canvas`, `arrange_nodes`, `set_project_metadata`. The implementer enumerates the final list from the registry (`isReadOnly() == false` plus any read-only-category op that still writes) and reports it.
- A mutating operation that later fails (e.g. `disconnect_compartment`'s fail-loud post-check) still leaves its snapshot: the journal then holds a restorable pre-state, which is the desired behavior, not a leak.

- [ ] **Step 1: Write the failing test**

```java
@Test
void agentMutationsLandInTheHistoryJournal() {
    int before = project.getHistoryJournal().getSnapshots().size(); // or the journal's list accessor
    JIPipeAutomationAPI.addNode(ctx, compartmentId, nodeType, 0, 0);
    JIPipeAutomationAPI.removeNode(ctx, alias);
    assertTrue(project.getHistoryJournal().getSnapshots().size() > before);
    assertTrue(project.getHistoryJournal().getSnapshots().stream()
            .anyMatch(s -> s.getName().startsWith("Agent: add_node")));
}

@Test
void readOnlyOperationsDoNotSnapshot() {
    int before = project.getHistoryJournal().getSnapshots().size();
    JIPipeAutomationAPI.queryGraph(ctx); // or any representative read-only call
    assertEquals(before, project.getHistoryJournal().getSnapshots().size());
}
```

(Adjust accessors to the real journal API; the assertions, not the accessor names, are the contract.)

- [ ] **Step 2: Run, confirm failure** (no `Agent:` entries).

- [ ] **Step 3: Implement** the helper and thread it through every mutating site; report the final op list.

- [ ] **Step 4: Run the test class green** plus the Task 2/2b classes (`CompartmentRemovalTest`, `CompartmentDisconnectTest`, `AutomationPermissionServiceTest`) to prove no interference.

Run: `mvn test -pl jipipe-core -Dtest='AutomationHistoryParityTest,CompartmentRemovalTest,CompartmentDisconnectTest,AutomationPermissionServiceTest' -Dsurefire.failIfNoSpecifiedTests=false`

- [ ] **Step 5: Commit**

```bash
git add jipipe-core/src/main/java/org/hkijena/jipipe/api/automation/JIPipeAutomationAPI.java \
        jipipe-core/src/main/java/org/hkijena/jipipe/api/automation/operations/ModificationOperations.java \
        jipipe-core/src/main/java/org/hkijena/jipipe/api/automation/operations/CompartmentOperations.java \
        jipipe-core/src/test/java/org/hkijena/jipipe/api/automation/AutomationHistoryParityTest.java
git commit -m "feat(#1376): agent mutations land in the undo history like user actions"
```

---

### Task 4: Transcript export (JSON and Markdown)

**Files:**
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/api/acp/AcpTranscriptExport.java`
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/chat/ui/JIPipeDesktopAcpChatUI.java`
- Test: `jipipe-core/src/test/java/org/hkijena/jipipe/api/acp/AcpTranscriptExportUserTest.java`

**Interfaces:**
- Consumes: `AcpSessionRecord` accessors (id, title, launchConfigId, agentSideSessionId, cwd, createdAtEpochMs, updatedAtEpochMs, transcript), `AcpTranscriptEntry` record, existing `AcpTranscriptExport.toMarkdown(record, maxBytes)` (the restore primer; DO NOT change it).
- Produces: `static String AcpTranscriptExport.toUserMarkdown(AcpSessionRecord record)`; `static String AcpTranscriptExport.toJson(AcpSessionRecord record) throws JsonProcessingException`; `static String AcpTranscriptExport.suggestFileName(AcpSessionRecord record, String extension)`.

- [ ] **Step 1: Write the failing tests**

```java
@Test
void streamedChunksBecomeOneParagraph() {
    AcpSessionRecord r = recordWith(List.of(
            chunk("a1", "m1", AGENT_MESSAGE, "Hello "),
            chunk("a2", "m1", AGENT_MESSAGE, "world"),
            chunk("a3", "m1", AGENT_MESSAGE, ".")));
    String md = AcpTranscriptExport.toUserMarkdown(r);
    assertTrue(md.contains("Hello world."));
    assertEquals(1, md.lines().filter(l -> l.startsWith("### Agent")).count());
}

@Test
void jsonRoundTripsTheTranscript() throws Exception {
    AcpSessionRecord r = recordWith(List.of(chunk("a1", "m1", AGENT_MESSAGE, "Hi")));
    String json = AcpTranscriptExport.toJson(r);
    assertEquals(1, new ObjectMapper().readTree(json).path("transcript").size());
    assertTrue(new ObjectMapper().readTree(json).path("session").path("title").asText().equals(r.getTitle()));
}

@Test
void primerFormatIsUnchanged() {
    AcpSessionRecord r = recordWith(List.of(chunk("a1", "m1", AGENT_MESSAGE, "Hi")));
    assertTrue(AcpTranscriptExport.toMarkdown(r, 100_000).contains("**Agent:**"));
}
```

The test class also pins: tool-call entries render one line each and are NOT merged; the usage entry becomes a footer line; an empty transcript yields a header-only document; the file name contains the title slug and the extension.

- [ ] **Step 2: Run, confirm failure** (`toUserMarkdown` missing).

- [ ] **Step 3: Implement**

`toUserMarkdown`: iterate entries in order; merge consecutive `AGENT_MESSAGE` / `USER_MESSAGE` / `THOUGHT` entries that share a `messageId` into one block; tool calls (`TOOL_CALL`-family types) each become `- (<status>) <toolName>: <text>`; `USAGE` becomes a trailing `_usage: used / size (cost)_`; plans become a `### Plan` block with one `-` line per entry; prune blank entries. Do not touch `toMarkdown`.

`toJson`: one `ObjectMapper` (JIPipe's `JsonMapperProvider` equivalent, matching how the project persists transcripts) writing `{formatVersion, exportedAt, session:{...}, transcript:[...]}`.

`suggestFileName`: title slugified (non-alphanumerics to `-`, lowercase, trimmed to 60 chars), fallback `session-<id>`, plus `-yyyyMMdd-HHmm` and the given extension.

- [ ] **Step 4: Wire the toolbar**

In `JIPipeDesktopAcpChatUI`: add an icon-only `exportButton` (`actions/document-save.png`) to the left cluster after `commandsButton`, hidden while there is no active record. Its popup offers `Export as JSON` and `Export as Markdown`; both open a save dialog through the desktop save wrapper (the same `JIPipeDesktop` helper the project save uses), write the string with `Files.writeString(UTF_8)`, and on failure show an error dialog. The active `AcpSessionRecord` is read from the assistant panel through a new setter `setActiveRecordSupplier(Supplier<AcpSessionRecord>)`, wired next to `setBusySupplier`.

- [ ] **Step 5: Run the tests, green; verify export by eye once.**

- [ ] **Step 6: Commit**

```bash
git add jipipe-core/src/main/java/org/hkijena/jipipe/api/acp/AcpTranscriptExport.java \
        jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/chat/ui/JIPipeDesktopAcpChatUI.java \
        jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/ai/assistant/JIPipeDesktopAIAssistantPanel.java \
        jipipe-core/src/test/java/org/hkijena/jipipe/api/acp/AcpTranscriptExportUserTest.java
git commit -m "feat(#1376): export the session transcript as JSON or Markdown"
```

---

### Task 5: Skill discovery operations (`list_skills`, `load_skill`)

**Files:**
- Create: `jipipe-core/src/main/java/org/hkijena/jipipe/api/acp/AcpAgentSkillCatalog.java`
- Create: `jipipe-core/src/main/java/org/hkijena/jipipe/api/automation/operations/SkillOperations.java`
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/plugins/automation/AutomationPlugin.java`
- Test: `jipipe-core/src/test/java/org/hkijena/jipipe/api/acp/AcpAgentSkillCatalogTest.java`

**Interfaces:**
- Consumes: the context directory layout `JIPipeDesktopProjectWorkbench.resolveAcpCwd()` returns (the provisioner writes there in Task 6).
- Produces: `record AcpAgentSkill(String id, String name, String description)`; `List<AcpAgentSkill> AcpAgentSkillCatalog.list(Path contextDir)`; `Optional<String> AcpAgentSkillCatalog.body(Path contextDir, String id)`.

- [ ] **Step 1: Write the failing test**

```java
@Test
void listsProvisionedSkillsAndReadsBodies(@TempDir Path dir) throws IOException {
    writeSkill(dir, "jipipe-pipelines", "jipipe-pipelines", "Build and edit the graph");
    writeSkill(dir, "jipipe-app", "jipipe-app", "Drive the app");
    List<AcpAgentSkill> skills = AcpAgentSkillCatalog.list(dir);
    assertEquals(List.of("jipipe-app", "jipipe-pipelines"), skills.stream().map(AcpAgentSkill::id).toList());
    assertTrue(AcpAgentSkillCatalog.body(dir, "jipipe-app").orElseThrow().contains("Drive the app"));
}

@Test
void unknownIdAndMissingDirectoryFailClosed(@TempDir Path dir) {
    assertTrue(AcpAgentSkillCatalog.list(dir).isEmpty());
    assertTrue(AcpAgentSkillCatalog.body(dir, "nope").isEmpty());
}
```

- [ ] **Step 2: Run, confirm failure.**

- [ ] **Step 3: Implement**

`AcpAgentSkillCatalog`: read `<contextDir>/.opencode/skills/*/SKILL.md`; parse YAML frontmatter with a minimal parser (lines between the first two `---` lines, `name:` and `description:` keys; multi-line folded descriptions are not needed since the provisioner writes single-line values); skip a skill whose frontmatter is malformed. Sort by id. `body()` returns everything after the closing `---` line, trimmed. Never throws on a missing directory.

`SkillOperations` (two `AutomationOperation`s, category `Meta`, read-only): `list_skills` (no params) resolves the context directory from `ctx` (the open project's work directory) and returns an array `[{id, name, description}]`; `load_skill` takes required `id` and returns `{id, body}`, mapping an unknown id to the operation layer's `invalid` error naming the available ids. Register both in `AutomationPlugin`.

- [ ] **Step 4: Run the test, green; check the two operations appear in `list_operations`.**

- [ ] **Step 5: Commit**

```bash
git add jipipe-core/src/main/java/org/hkijena/jipipe/api/acp/AcpAgentSkillCatalog.java \
        jipipe-core/src/main/java/org/hkijena/jipipe/api/automation/operations/SkillOperations.java \
        jipipe-core/src/main/java/org/hkijena/jipipe/plugins/automation/AutomationPlugin.java \
        jipipe-core/src/test/java/org/hkijena/jipipe/api/acp/AcpAgentSkillCatalogTest.java
git commit -m "feat(#1376): serve the provisioned agent skills over MCP"
```

---

### Task 6: Context provisioning (AGENTS.md, CLAUDE.md, seven skills)

**Files:**
- Create: `jipipe-core/src/main/java/org/hkijena/jipipe/api/acp/AcpAgentContextProvisioner.java`
- Create: `jipipe-core/src/main/resources/org/hkijena/jipipe/api/acp/context/agents-block.md`
- Create: `jipipe-core/src/main/resources/org/hkijena/jipipe/api/acp/context/skills/<id>/SKILL.md` (seven: `jipipe-pipelines`, `jipipe-data-tables`, `jipipe-image-analysis`, `jipipe-machine-learning`, `jipipe-scripting`, `jipipe-visualization`, `jipipe-app`)
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/api/acp/AcpSessionManager.java` (call the provisioner from `open()`)
- Test: `jipipe-core/src/test/java/org/hkijena/jipipe/api/acp/AcpAgentContextProvisionerTest.java`
- Test: `jipipe-core/src/test/java/org/hkijena/jipipe/api/acp/AcpAgentContextShipSetTest.java`

**Interfaces:**
- Consumes: the skill resource layout above.
- Produces: `static void AcpAgentContextProvisioner.provision(Path contextDir)`; `static final List<String> AcpAgentContextProvisioner.SKILL_IDS`; markers `AcpAgentContextProvisioner.BEGIN_MARKER` / `END_MARKER`.

- [ ] **Step 1: Write the failing provisioner tests** (headless, `@TempDir`)

1. `createsAgentsAndClaudeMdWhenAbsent` - both files exist and contain exactly one block between the markers.
2. `preservesUserContentAndAppendsWhenUnmarked` - pre-write a file `"# My rules\nUse tabs.\n"`, provision, assert the user text is unchanged, appears before the block, and the markers are present.
3. `replacesTheBlockInPlace` - provision twice with a different block resource, assert one block, the newest content, user text intact.
4. `writesSevenSkillsToBothLocations` - `.opencode/skills/<id>/SKILL.md` and `.claude/skills/<id>/SKILL.md` exist for every `SKILL_IDS` entry.
5. `isByteStable` - provision, hash every file, provision again, hash again, identical.
6. `neverThrowsOnUnwritableDirectory` - provision a path beneath a file (cannot be created), assert no exception.

- [ ] **Step 2: Write the failing ship-set test**

`AcpAgentContextShipSetTest`: read every resource under `context/skills/`; assert exactly the seven ids; for each, the frontmatter `name` equals the directory id, `description` is non-empty and at most 1024 chars, and the body is non-empty. Also assert the `agents-block.md` names none of the skill bodies' content and contains the routing index line `"load the 2-3 skills your request touches"`. Pin the validation rule (spec: validation by visualization): `jipipe-image-analysis`, `jipipe-data-tables`, and `jipipe-machine-learning` bodies contain a `"Validate visually"` section, and `agents-block.md` contains `"Numbers without a view are not validation"`.

- [ ] **Step 3: Run both, confirm they fail.**

- [ ] **Step 4: Write the resources**

`agents-block.md`: a short managed block in the same Markdown the repo uses (plain hyphens, no em dashes) containing: what JIPipe is (one line), the working directory is the project directory, the routing table (scenario to skill name, seven rows), the rule "load the 2-3 skills your request touches", the knowledge rule ("your skills name the knowledge-base domains to search; call `search_knowledge` before answering a non-trivial question"), the MCP rule ("the JIPipe MCP operations are the supported way to read and change the project; never unzip the project file"), and the validation rule ("prefer pipelines whose intermediate and final results are visible: plots, overlays, exports. Numbers without a view are not validation; add the plot before you declare done"). No skill body text.

Each of the seven `SKILL.md` files: frontmatter (`name`, `description`; the description says WHEN to use it, in one sentence), a "workflow" section describing the operations to use in order, a "typical pipeline shape" section distilled from `/data/JIPipe/Example workflows` (the recurring node chains, citing the workflow names they came from), and a "Deeper knowledge" line naming its `KdbDomain` domains and the `KdbEntryKind` kinds to expect, with the `search_knowledge` instruction. The builder must first confirm the node ids against a real node registry (`JIPipe.getNodes()`) and the domain ids against `KdbDomain`; a wrong node id in a skill is worse than no hint.

`jipipe-image-analysis`, `jipipe-data-tables`, and `jipipe-machine-learning` additionally carry a mandatory **"Validate visually"** section (spec: validation by visualization): after each analysis stage the agent produces a visual artifact a human can check - plot node on the measured table, segmentation overlay/export on the input image, result histogram - and the section names the concrete mechanics (the plotting nodes for that domain, plus the Render/Viewer/Screenshot MCP operations). The rule in one line the section repeats: a result the user cannot see is not validated; do not declare an analysis done before its visual check exists. `jipipe-visualization` covers the plotting mechanics in depth and links back; it does not repeat the rule.

- [ ] **Step 5: Implement `AcpAgentContextProvisioner`**

`provision(Path contextDir)`: read `agents-block.md` from the classpath, upsert it into `AGENTS.md` and `CLAUDE.md` between `<!-- JIPipe:begin (managed by JIPipe, edits inside are replaced) -->` and `<!-- JIPipe:end -->` (created when absent, appended when the markers are missing, spliced in place when present), then write each skill body to both locations with `Files.createDirectories` and `Files.writeString(UTF_8)`. Wrap the whole method: a failure logs WARN with the path and returns.

- [ ] **Step 6: Call it from `AcpSessionManager.open()`** right after the working directory is normalized (`cwdPath(record)`), before any client call, so a provisioning failure cannot block the open.

- [ ] **Step 7: Run both test classes, green.**

- [ ] **Step 8: Verify by eye** with opencode: start a session in a saved project, confirm `AGENTS.md`/`CLAUDE.md`/`.opencode/skills/*` appear in the project directory, opencode lists the seven skills, and the blob-images prompt no longer unzips the `.jipx` (it calls `query_graph` instead).

- [ ] **Step 9: Commit**

```bash
git add jipipe-core/src/main/java/org/hkijena/jipipe/api/acp/AcpAgentContextProvisioner.java \
        jipipe-core/src/main/java/org/hkijena/jipipe/api/acp/AcpSessionManager.java \
        jipipe-core/src/main/resources/org/hkijena/jipipe/api/acp/context \
        jipipe-core/src/test/java/org/hkijena/jipipe/api/acp/AcpAgentContextProvisionerTest.java \
        jipipe-core/src/test/java/org/hkijena/jipipe/api/acp/AcpAgentContextShipSetTest.java
git commit -m "feat(#1376): provision AGENTS.md, CLAUDE.md and the segmented JIPipe skills"
```

---

### Task 7: Auth flow (`authMethods`, `auth_required`, visible terminal login)

**Files:**
- Create: `jipipe-core/src/main/java/org/hkijena/jipipe/api/acp/AcpAuthenticationRequiredException.java`
- Create: `jipipe-core/src/main/java/org/hkijena/jipipe/api/acp/AcpTerminalLoginRunner.java`
- Create: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/ai/assistant/JIPipeDesktopAcpAuthDialog.java`
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/api/acp/AcpConnection.java` (advertise `auth.terminal`, keep `authMethods`)
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/api/acp/AcpConnectionManager.java` (evict + recreate a connection)
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/api/acp/AcpSessionManager.java` (typed exception, no re-injection fallback on auth)
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/api/acp/AcpDebugAgentProcess.java` (auth modes)
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/ai/assistant/JIPipeDesktopAIAssistantPanel.java` (catch, dialog, retry once)
- Test: `jipipe-core/src/test/java/org/hkijena/jipipe/api/acp/AcpDebugAgentAuthChainTest.java`
- Test: `jipipe-core/src/test/java/org/hkijena/jipipe/api/acp/AcpTerminalLoginRunnerTest.java`

**Interfaces:**
- Consumes: `AcpSyncClient.authenticate(...)`, `AcpSchema.AuthMethodAgent`, `AcpSchema.AuthMethodTerminal`, `AcpLaunchConfig` (command, args), `AcpConnection.start()`.
- Produces: `AcpAuthenticationRequiredException(List<AcpSchema.AuthMethod> methods)`; `AcpConnectionManager#restart(String launchConfigId)`; `AcpTerminalLoginRunner.run(AcpLaunchConfig config, AcpSchema.AuthMethodTerminal method, Consumer<String> outputLine) -> int` (exit code).

- [ ] **Step 1: Add the debug agent's auth modes and write the failing chain tests**

Debug agent: when `JIPIPE_DEBUG_AGENT_AUTH_METHOD` is set, `initialize` advertises one method `{id: value, name: "Debug login", description: "..."}` of type agent, `session/new` and `session/load` answer error `-32000` with `data.authRequired = true` until an `authenticate` request with that id arrives; when `JIPIPE_DEBUG_AGENT_LOGIN` is `1`, the process prints the method args and exits 0 immediately.

`AcpDebugAgentAuthChainTest` (mirrors `AcpDebugAgentSdkChainTest`), three tests:

1. `authRequiredRaisesTheTypedException` - start the debug agent in auth mode, assert `manager.open(record)` throws `AcpAuthenticationRequiredException` carrying one method whose id is the configured one.
2. `authenticateThenOpenSucceeds` - after `client.authenticate`, a second `open` succeeds and the session answers a prompt.
3. `otherOpenFailuresKeepTheirOwnPath` (Review Focus 4) - start the debug agent with a nonexistent launch command; assert `open` throws something that is NOT `AcpAuthenticationRequiredException` and still carries its connection-state detail (the current `IllegalStateException("Cannot open a session: connection ... is FAILED")` message shape).

- [ ] **Step 2: Run, confirm failure** (exception type missing).

- [ ] **Step 3: Implement the engine side**

`AcpConnection`: add `auth.terminal: true` to the client capabilities it sends in `initialize`, and keep `result.authMethods()` in a field with a getter `List<AcpSchema.AuthMethod> getAuthMethods()`.

`AcpAuthenticationRequiredException extends RuntimeException`, carrying the method list.

`AcpSessionManager.open`: in every rung, when the thrown `AcpProtocolException` (or the wrapped cause) has an `AUTHENTICATION_REQUIRED` code or an `authRequired` data flag, raise `AcpAuthenticationRequiredException` with the connection's methods; on the `session/load` rung this happens BEFORE the re-injection fallback (auth is not fallbackable).

`AcpConnectionManager.restart(launchConfigId)`: close and evict the cached connection, then create a fresh one through `connectionFor(config)` and `start()` it; document that other live sessions on the same agent receive the standard connection-death notice. Keep it off the EDT.

`AcpTerminalLoginRunner`: `ProcessBuilder` with `config.command()` + `config.args()` + `method.args()`, `method.env()` added to the environment, merged stdout/stderr streamed line by line to the consumer, returns the exit code; a timeout of 300 seconds kills the process and returns a non-zero code.

- [ ] **Step 4: Implement the dialog and the panel wiring**

`JIPipeDesktopAcpAuthDialog`: modal; a radio list of the methods (name + description), a read-only output pane with a monospace font, `Login` and `Cancel`. On `Login`: agent-type methods invoke `session/authenticate` on the active connection (on a worker thread, then re-enable the buttons); terminal-type methods run `AcpTerminalLoginRunner` with lines appended to the pane. Exit 0 closes with success; anything else keeps the dialog open and shows the exit code.

`JIPipeDesktopAIAssistantPanel.startOpenJob`: catch `AcpAuthenticationRequiredException` instead of the generic branch; on the EDT show the dialog; on success enqueue a new open job (the single automatic retry, tracked with a boolean so a second auth failure shows the error instead of looping); on cancel append the current error notice.

- [ ] **Step 5: Write and run the terminal runner test**

`AcpTerminalLoginRunnerTest`: launch the debug agent with `JIPIPE_DEBUG_AGENT_LOGIN=1`, an `AuthMethodTerminal`-like method (args and env), capture the lines, assert exit 0 and that the args reached the process. In plain JUnit, construct the method through its JSON binding (`new ObjectMapper()` reading a small JSON) so no production method is added only for tests.

- [ ] **Step 6: Run the auth tests, green; verify by eye** with opencode logged out (`opencode auth logout`): the prompt to log in appears, the terminal login pane streams, and the session opens after a successful login.

- [ ] **Step 7: Commit**

```bash
git add jipipe-core/src/main/java/org/hkijena/jipipe/api/acp/AcpAuthenticationRequiredException.java \
        jipipe-core/src/main/java/org/hkijena/jipipe/api/acp/AcpTerminalLoginRunner.java \
        jipipe-core/src/main/java/org/hkijena/jipipe/api/acp/AcpConnection.java \
        jipipe-core/src/main/java/org/hkijena/jipipe/api/acp/AcpConnectionManager.java \
        jipipe-core/src/main/java/org/hkijena/jipipe/api/acp/AcpSessionManager.java \
        jipipe-core/src/main/java/org/hkijena/jipipe/api/acp/AcpDebugAgentProcess.java \
        jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/ai/assistant/JIPipeDesktopAcpAuthDialog.java \
        jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/ai/assistant/JIPipeDesktopAIAssistantPanel.java \
        jipipe-core/src/test/java/org/hkijena/jipipe/api/acp/AcpDebugAgentAuthChainTest.java \
        jipipe-core/src/test/java/org/hkijena/jipipe/api/acp/AcpTerminalLoginRunnerTest.java
git commit -m "feat(#1376): guide the user through agent login when authentication is required"
```

---

### Task 8: Full verification and ledger

- [ ] **Step 1: Full suites**

Run: `mvn -q clean test -pl jipipe-core` then `mvn test -pl jipipe-launcher -am`. Expect core 1985+ new tests, launcher 173, zero failures. Revert the launcher side-effect files (`utils/fresh-node-slots.json`, `utils/taxonomy-research/registry.json`) before committing anything else.

- [ ] **Step 2: Check the deferred-minors ledger** in `docs/superpowers/specs/2026-11-24-agent-icons-and-settings-search-design.md` and this spec's Deferred section; fold in anything cheap.

- [ ] **Step 3: Record the wave** in the spec (what shipped, what remains deferred) and commit.

```bash
git add docs/superpowers/specs/2026-11-25-acp-agent-context-auth-export-design.md
git commit -m "docs(#1376): record the agent context, auth, export and spinner wave"
```