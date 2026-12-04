/*
 * Copyright by Zoltán Cseresnyés, Ruman Gerst
 *
 * Research Group Applied Systems Biology - Head: Prof. Dr. Marc Thilo Figge
 * https://www.leibniz-hki.de/en/applied-systems-biology.html
 * HKI-Center for Systems Biology of Infection
 * Leibniz Institute for Natural Product Research and Infection Biology - Hans Knöll Institute (HKI)
 * Adolf-Reichwein-Straße 23, 07745 Jena, Germany
 *
 * The project code is licensed under MIT.
 * See the LICENSE file provided with the code for the full license.
 */

package org.hkijena.jipipe.api.history;

import com.fasterxml.jackson.databind.JsonNode;
import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.api.compartments.algorithms.JIPipeProjectCompartment;
import org.hkijena.jipipe.api.history.diff.JIPipeGraphDiffer;
import org.hkijena.jipipe.api.history.diff.JIPipeGraphDelta;
import org.hkijena.jipipe.api.history.diff.JIPipeGraphElementChange;
import org.hkijena.jipipe.api.history.diff.JIPipeProjectDelta;
import org.hkijena.jipipe.api.history.diff.JIPipeProjectState;
import org.hkijena.jipipe.api.nodes.JIPipeGraphNode;
import org.hkijena.jipipe.api.nodes.JIPipeNodeInfo;
import org.hkijena.jipipe.api.project.JIPipeProject;
import org.hkijena.jipipe.plugins.settings.application.JIPipeHistoryJournalApplicationSettings;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Tests the wave C2 recording API of the project history journal: {@code recordDelta}
 * (registering a precomputed delta as a closed entry, with cross-listing, refusal, and
 * empty-delta handling), the flush hook (invoked at the top of undo/redo/go-to/snapshot,
 * before the operation), the {@code getNextUndoEntry}/{@code getNextRedoEntry} peeks, and
 * {@code previewRestore} (a pure restore query: no stack mutation, no entry creation, no
 * graph change, refusal reasons identical to {@code goToSnapshot}).
 * <p>
 * The tests use the public API only (no reflection into journal internals) and pick node
 * infos by capability with {@code assumeTrue}, matching the C1 history suites.
 */
public class JIPipeProjectJournalRecordingTest {

    /**
     * Returns the info of any registered node type that can be instantiated and has at least one
     * input and one output slot, or null.
     */
    private static JIPipeNodeInfo findInstantiableNodeInfoWithInputAndOutputSlot() {
        for (JIPipeNodeInfo info : JIPipe.getNodes().getRegisteredNodeInfos().values()) {
            try {
                JIPipeGraphNode node = info.newInstance();
                if (!node.getInputSlots().isEmpty() && !node.getOutputSlots().isEmpty()) {
                    return info;
                }
            } catch (Exception ignored) {
                // Uninstantiable node types are skipped
            }
        }
        return null;
    }

    /**
     * The node UUIDs of the project's live graph: a lightweight "graph content" fingerprint
     * for asserting that a query changed nothing.
     */
    private static Set<String> nodeUuids(JIPipeProject project) {
        return project.getGraph().getGraphNodes().stream()
                .map(n -> project.getGraph().getUUIDOf(n).toString())
                .collect(Collectors.toSet());
    }

    @BeforeAll
    static void ensureJIPipe() {
        JIPipe.ensureInstance();
    }

    /**
     * recordDelta registers a closed entry attributed to the primary context, with members
     * computed uniformly ({@code {A}} for a single-compartment change), and the entry is undoable:
     * undo applies the inverse and the node is back to its before-state.
     */
    @Test
    void recordDeltaRegistersAttributedEntry() {
        JIPipeNodeInfo info = findInstantiableNodeInfoWithInputAndOutputSlot();
        assumeTrue(info != null, "no instantiable node type with input and output slots found in this environment");
        JIPipeProject project = new JIPipeProject();
        JIPipeProjectCompartment compartment = project.addCompartment("A");
        UUID contextA = compartment.getProjectCompartmentUUID();
        JIPipeProjectHistoryJournal journal = (JIPipeProjectHistoryJournal) project.getHistoryJournal();

        JIPipeGraphNode node = info.newInstance();
        node.setCustomName("Before");
        UUID nodeUuid = project.getGraph().insertNode(node, contextA);

        // Build a real one-node Changed delta: rename the node. The live state IS the after
        // state (the rename already happened), so the delta is forward-applicable.
        JIPipeProjectState before = JIPipeProjectState.capture(project);
        node.setCustomName("After");
        JIPipeProjectState after = JIPipeProjectState.capture(project);
        JIPipeProjectDelta delta = JIPipeGraphDiffer.diff(before, after);
        assertFalse(delta.isEmpty(), "the rename produced a non-empty delta");
        assertEquals(1, delta.getGraph().getNodeChanges().size(), "exactly one node change");

        JIPipeHistoryEntry entry = journal.recordDelta(delta, "Rename", "renames the node", null, contextA);
        assertNotNull(entry, "the entry is recorded");
        assertFalse(entry.isPending(), "the entry is closed");
        assertEquals(contextA, entry.getCompartment(), "the entry is attributed to the primary context");
        assertEquals(Set.of(contextA), entry.getMemberContexts(), "the members are computed uniformly ({A})");
        assertTrue(journal.getSnapshots().contains(entry), "the entry is listed in getSnapshots()");

        assertTrue(journal.undo(contextA), "undo applies the inverse of the recorded delta");
        assertEquals("Before", project.getGraph().getNodeByUUID(nodeUuid).getName(),
                "the node is back to its before-state");
    }

    /**
     * A recordDelta whose delta touches two compartments cross-lists the entry into both
     * ({@code {A, B}}), and a single undo from either context applies the change once to both
     * nodes (a shared entry applies exactly once).
     */
    @Test
    void recordDeltaCrossListsLikeEveryEntry() {
        JIPipeNodeInfo info = findInstantiableNodeInfoWithInputAndOutputSlot();
        assumeTrue(info != null, "no instantiable node type with input and output slots found in this environment");
        JIPipeProject project = new JIPipeProject();
        JIPipeProjectCompartment compartmentA = project.addCompartment("A");
        JIPipeProjectCompartment compartmentB = project.addCompartment("B");
        UUID contextA = compartmentA.getProjectCompartmentUUID();
        UUID contextB = compartmentB.getProjectCompartmentUUID();
        JIPipeProjectHistoryJournal journal = (JIPipeProjectHistoryJournal) project.getHistoryJournal();

        JIPipeGraphNode nodeA = info.newInstance();
        nodeA.setCustomName("N1");
        UUID nodeAUuid = project.getGraph().insertNode(nodeA, contextA);
        JIPipeGraphNode nodeB = info.newInstance();
        nodeB.setCustomName("N2");
        UUID nodeBUuid = project.getGraph().insertNode(nodeB, contextB);

        // A delta that touches both compartments: rename a node in A and a node in B.
        JIPipeProjectState before = JIPipeProjectState.capture(project);
        nodeA.setCustomName("N1b");
        nodeB.setCustomName("N2b");
        JIPipeProjectState after = JIPipeProjectState.capture(project);
        JIPipeProjectDelta delta = JIPipeGraphDiffer.diff(before, after);
        assertEquals(2, delta.getGraph().getNodeChanges().size(), "one change per touched node");

        JIPipeHistoryEntry entry = journal.recordDelta(delta, "Rename both", "renames a node in A and a node in B",
                null, contextA);
        assertNotNull(entry, "the entry is recorded");
        assertEquals(Set.of(contextA, contextB), entry.getMemberContexts(),
                "the entry is cross-listed into both compartments");

        // One undo from A reverts BOTH nodes (a single shared apply)
        assertTrue(journal.undo(contextA), "undo from A applies the cross-listed entry");
        assertEquals("N1", project.getGraph().getNodeByUUID(nodeAUuid).getName(), "A's node is back");
        assertEquals("N2", project.getGraph().getNodeByUUID(nodeBUuid).getName(), "B's node is back (one apply)");
        assertTrue(entry.isUndone(), "the shared entry is undone");

        // The same entry is redone from B (it is shared, applies once across members)
        assertTrue(journal.redo(contextB), "redo from B re-applies the same shared entry");
        assertEquals("N1b", project.getGraph().getNodeByUUID(nodeAUuid).getName(), "A's name is back");
        assertEquals("N2b", project.getGraph().getNodeByUUID(nodeBUuid).getName(), "B's name is back");
        assertFalse(entry.isUndone(), "the shared entry is undone-flagged false again");
    }

    /**
     * A recordDelta whose delta cannot be validated against the live state (a Changed change for
     * a UUID that does not exist) refuses: it returns null and changes nothing (no entry is
     * listed, the graph is untouched).
     */
    @Test
    void recordDeltaRefusalReturnsNull() {
        JIPipeNodeInfo info = findInstantiableNodeInfoWithInputAndOutputSlot();
        assumeTrue(info != null, "no instantiable node type with input and output slots found in this environment");
        JIPipeProject project = new JIPipeProject();
        JIPipeProjectCompartment compartment = project.addCompartment("A");
        UUID contextA = compartment.getProjectCompartmentUUID();
        JIPipeProjectHistoryJournal journal = (JIPipeProjectHistoryJournal) project.getHistoryJournal();

        JIPipeGraphNode node = info.newInstance();
        node.setCustomName("Original");
        UUID nodeUuid = project.getGraph().insertNode(node, contextA);
        Set<String> uuidsBefore = nodeUuids(project);

        // A Changed change keyed by a UUID that does not exist in the live graph: validation
        // (presence expectations) must refuse it.
        JIPipeProjectState state = JIPipeProjectState.capture(project);
        JsonNode tree = state.getGraph().getNodeStates().get(nodeUuid.toString());
        UUID fakeUuid = UUID.randomUUID();
        JIPipeGraphElementChange bogus = new JIPipeGraphElementChange(
                JIPipeGraphElementChange.Type.Changed,
                JIPipeGraphElementChange.ElementKind.Node,
                fakeUuid.toString(),
                tree, tree);
        JIPipeProjectDelta bogusDelta = new JIPipeProjectDelta(
                new JIPipeGraphDelta(List.of(bogus), List.of()),
                new JIPipeGraphDelta(List.of(), List.of()));

        // A pending entry is open before the refused record: the refusal must not close it
        // (no state change of any kind), so it stays pending afterwards.
        journal.snapshot("Pending", "an open entry", contextA, null);
        assertEquals(1, journal.getSnapshots().size(), "a pending entry is open");

        JIPipeHistoryEntry entry = journal.recordDelta(bogusDelta, "Bogus", "touches a non-existent node",
                null, contextA);
        assertNull(entry, "the refused delta returns null");
        assertEquals(uuidsBefore, nodeUuids(project), "the graph is untouched");
        assertEquals("Original", project.getGraph().getNodeByUUID(nodeUuid).getName(), "the node is untouched");
        assertEquals(1, journal.getSnapshots().size(), "no entry was listed or closed");
        assertTrue(((JIPipeHistoryEntry) journal.getSnapshots().get(0)).isPending(),
                "the pending entry was not closed by the refusal");
        assertNull(journal.getRefusalReason(), "the refusal is silent: no refusal reason is set");
    }

    /**
     * A recordDelta with an empty delta returns null and records nothing.
     */
    @Test
    void recordDeltaEmptyDeltaReturnsNull() {
        JIPipeNodeInfo info = findInstantiableNodeInfoWithInputAndOutputSlot();
        assumeTrue(info != null, "no instantiable node type with input and output slots found in this environment");
        JIPipeProject project = new JIPipeProject();
        JIPipeProjectCompartment compartment = project.addCompartment("A");
        UUID contextA = compartment.getProjectCompartmentUUID();
        JIPipeProjectHistoryJournal journal = (JIPipeProjectHistoryJournal) project.getHistoryJournal();

        JIPipeGraphNode node = info.newInstance();
        project.getGraph().insertNode(node, contextA);
        JIPipeProjectState s1 = JIPipeProjectState.capture(project);
        JIPipeProjectState s2 = JIPipeProjectState.capture(project);
        JIPipeProjectDelta emptyDelta = JIPipeGraphDiffer.diff(s1, s2);
        assertTrue(emptyDelta.isEmpty(), "two identical states diff to an empty delta");

        JIPipeHistoryEntry entry = journal.recordDelta(emptyDelta, "Noop", "an empty delta", null, contextA);
        assertNull(entry, "an empty delta returns null");
        assertTrue(journal.getSnapshots().isEmpty(), "no entry is recorded");
    }

    /**
     * The flush hook is invoked at the TOP of undo, redo, goToSnapshot, and snapshot, once per
     * call, and BEFORE the operation's work. The hook records the current entry count as a
     * marker, and the ordering list proves each flush immediately precedes its operation.
     */
    @Test
    void flushHookRunsBeforeUndoRedoGoToAndSnapshot() {
        JIPipeNodeInfo info = findInstantiableNodeInfoWithInputAndOutputSlot();
        assumeTrue(info != null, "no instantiable node type with input and output slots found in this environment");
        JIPipeProject project = new JIPipeProject();
        JIPipeProjectCompartment compartment = project.addCompartment("A");
        UUID contextA = compartment.getProjectCompartmentUUID();
        JIPipeProjectHistoryJournal journal = (JIPipeProjectHistoryJournal) project.getHistoryJournal();

        // E1 adds n1, E2 adds n2 (E2 is pending at this point)
        journal.snapshot("E1", "", contextA, null);
        project.getGraph().insertNode(info.newInstance(), contextA);
        journal.snapshot("E2", "", contextA, null);
        project.getGraph().insertNode(info.newInstance(), contextA);
        JIPipeHistoryJournalSnapshot e1 = journal.getSnapshots().get(0);

        List<String> order = new ArrayList<>();
        journal.setFlushHook(() -> order.add("flush:" + journal.getSnapshots().size()));

        assertTrue(journal.undo(contextA), "undo succeeds");
        order.add("undo");
        assertTrue(journal.redo(contextA), "redo succeeds");
        order.add("redo");
        assertTrue(journal.goToSnapshot(e1, contextA), "the go-to succeeds");
        order.add("goto");
        journal.snapshot("S", "", contextA, null);
        order.add("snapshot");

        // Four invocations, each immediately before its operation:
        //  - undo/redo/goTo see 2 entries (E1, E2); the go-to discards them and records one
        //    restore entry, so the snapshot sees 1.
        assertEquals(List.of("flush:2", "undo", "flush:2", "redo", "flush:2", "goto", "flush:1", "snapshot"), order,
                "the flush hook runs at the top of each of undo, redo, goToSnapshot, and snapshot");
        long flushes = order.stream().filter(s -> s.startsWith("flush:")).count();
        assertEquals(4, flushes, "exactly four flush invocations");
    }

    /**
     * getNextUndoEntry / getNextRedoEntry are pure peeks: null for an empty or null context,
     * newest-first for a populated stack, and calling them twice returns the same entry without
     * moving anything.
     */
    @Test
    void nextUndoAndRedoEntries() {
        JIPipeNodeInfo info = findInstantiableNodeInfoWithInputAndOutputSlot();
        assumeTrue(info != null, "no instantiable node type with input and output slots found in this environment");
        JIPipeProject project = new JIPipeProject();
        JIPipeProjectCompartment compartment = project.addCompartment("A");
        UUID contextA = compartment.getProjectCompartmentUUID();
        JIPipeProjectHistoryJournal journal = (JIPipeProjectHistoryJournal) project.getHistoryJournal();

        // Empty context -> null; null context -> null
        assertNull(journal.getNextUndoEntry(UUID.randomUUID()), "an unknown context has no undo entry");
        assertNull(journal.getNextRedoEntry(UUID.randomUUID()), "an unknown context has no redo entry");
        assertNull(journal.getNextUndoEntry(null), "a null context returns null");
        assertNull(journal.getNextRedoEntry(null), "a null context returns null");

        // E1 and E2 closed (E3 pending), both on A's undo stack
        journal.snapshot("E1", "", contextA, null);
        project.getGraph().insertNode(info.newInstance(), contextA);
        journal.snapshot("E2", "", contextA, null);
        project.getGraph().insertNode(info.newInstance(), contextA);
        journal.snapshot("E3", "", contextA, null);
        JIPipeHistoryEntry e1 = (JIPipeHistoryEntry) journal.getSnapshots().get(0);
        JIPipeHistoryEntry e2 = (JIPipeHistoryEntry) journal.getSnapshots().get(1);

        assertSame(e2, journal.getNextUndoEntry(contextA), "the newest closed entry is returned");
        assertSame(e2, journal.getNextUndoEntry(contextA), "the peek does not move the entry");
        assertNull(journal.getNextRedoEntry(contextA), "nothing is undone yet");

        // An undo moves E2 to the redo side; the peeks now reflect that
        assertTrue(journal.undo(contextA), "undo E2");
        assertSame(e2, journal.getNextRedoEntry(contextA), "E2 is now the next redo");
        assertSame(e1, journal.getNextUndoEntry(contextA), "E1 is now the next undo");
    }

    /**
     * previewRestore is a PURE query: restoring to an older entry in the same context yields a
     * null refusal reason and the affected contexts ({@code {A}}), without touching the stacks,
     * the graph, or recording any "Restore to" entry.
     */
    @Test
    void previewRestoreIsPure() {
        JIPipeNodeInfo info = findInstantiableNodeInfoWithInputAndOutputSlot();
        assumeTrue(info != null, "no instantiable node type with input and output slots found in this environment");
        JIPipeProject project = new JIPipeProject();
        JIPipeProjectCompartment compartment = project.addCompartment("A");
        UUID contextA = compartment.getProjectCompartmentUUID();
        JIPipeProjectHistoryJournal journal = (JIPipeProjectHistoryJournal) project.getHistoryJournal();

        journal.snapshot("E1", "", contextA, null);
        UUID node1Uuid = project.getGraph().insertNode(info.newInstance(), contextA);
        journal.snapshot("E2", "", contextA, null);
        UUID node2Uuid = project.getGraph().insertNode(info.newInstance(), contextA);
        journal.snapshot("E3", "", contextA, null);
        JIPipeHistoryJournalSnapshot e1 = journal.getSnapshots().get(0);

        Set<String> uuidsBefore = nodeUuids(project);
        int entryCountBefore = journal.getSnapshots().size();
        JIPipeHistoryEntry nextUndoBefore = journal.getNextUndoEntry(contextA);
        JIPipeHistoryEntry nextRedoBefore = journal.getNextRedoEntry(contextA);

        JIPipeProjectHistoryJournal.JIPipeRestorePreview preview = journal.previewRestore(e1, contextA);
        assertNotNull(preview, "a preview is returned");
        assertNull(preview.getRefusalReason(), "restoring to an older entry in the same context is applicable");
        assertEquals(Set.of(contextA), preview.getAffectedContexts(), "the affected contexts are {A}");
        assertNotNull(preview.getDelta(), "the preview carries the union delta");
        assertFalse(preview.getDelta().isEmpty(), "the union delta is non-empty");

        // Nothing was mutated: the graph, the stacks, and the entry list are all unchanged
        assertEquals(uuidsBefore, nodeUuids(project), "the graph is untouched");
        assertNotNull(project.getGraph().getNodeByUUID(node1Uuid), "node1 is still present");
        assertNotNull(project.getGraph().getNodeByUUID(node2Uuid), "node2 is still present");
        assertEquals(entryCountBefore, journal.getSnapshots().size(), "no entry was created");
        assertTrue(journal.getSnapshots().stream().noneMatch(s -> s.getName().startsWith("Restore to")),
                "no restore entry was recorded");
        assertSame(nextUndoBefore, journal.getNextUndoEntry(contextA), "the undo stack is untouched");
        assertSame(nextRedoBefore, journal.getNextRedoEntry(contextA), "the redo stack is untouched");
    }

    /**
     * previewRestore of a foreign-context entry returns the pinned cross-context refusal string
     * and mutates nothing (no graph change, no entry).
     */
    @Test
    void previewRestoreRefusal() {
        JIPipeNodeInfo info = findInstantiableNodeInfoWithInputAndOutputSlot();
        assumeTrue(info != null, "no instantiable node type with input and output slots found in this environment");
        JIPipeProject project = new JIPipeProject();
        JIPipeProjectCompartment compartmentA = project.addCompartment("A");
        JIPipeProjectCompartment compartmentB = project.addCompartment("B");
        UUID contextA = compartmentA.getProjectCompartmentUUID();
        UUID contextB = compartmentB.getProjectCompartmentUUID();
        JIPipeProjectHistoryJournal journal = (JIPipeProjectHistoryJournal) project.getHistoryJournal();

        journal.snapshot("E1", "", contextA, null);
        UUID nodeAUuid = project.getGraph().insertNode(info.newInstance(), contextA);
        journal.snapshot("E2", "", contextB, null);
        UUID nodeBUuid = project.getGraph().insertNode(info.newInstance(), contextB);
        journal.snapshot("E3", "", contextB, null);
        JIPipeHistoryJournalSnapshot e2 = journal.getSnapshots().get(1);

        Set<String> uuidsBefore = nodeUuids(project);
        int entryCountBefore = journal.getSnapshots().size();

        JIPipeProjectHistoryJournal.JIPipeRestorePreview preview = journal.previewRestore(e2, contextA);
        assertEquals("the entry belongs to a different editing context", preview.getRefusalReason(),
                "the cross-context refusal is the pinned string");
        assertNull(preview.getDelta(), "a refused preview carries no delta");

        // Nothing was mutated
        assertEquals(uuidsBefore, nodeUuids(project), "the graph is untouched");
        assertNotNull(project.getGraph().getNodeByUUID(nodeAUuid), "A's node is still present");
        assertNotNull(project.getGraph().getNodeByUUID(nodeBUuid), "B's node is still present");
        assertEquals(entryCountBefore, journal.getSnapshots().size(), "no entry was created");
        assertTrue(journal.getSnapshots().stream().noneMatch(s -> s.getName().startsWith("Restore to")),
                "no restore entry was recorded");
    }

    /**
     * previewRestore of an entry whose delta includes a compartment-graph change reports the
     * COMPARTMENTS_CONTEXT among the affected contexts (alongside the acting context), so the
     * editor's warning dialog can tell the user the restore reaches beyond the acting compartment.
     */
    @Test
    void previewRestoreReportsCompartmentContext() {
        JIPipeNodeInfo info = findInstantiableNodeInfoWithInputAndOutputSlot();
        assumeTrue(info != null, "no instantiable node type with input and output slots found in this environment");
        JIPipeProject project = new JIPipeProject();
        JIPipeProjectCompartment compartmentA = project.addCompartment("A");
        UUID contextA = compartmentA.getProjectCompartmentUUID();
        JIPipeProjectHistoryJournal journal = (JIPipeProjectHistoryJournal) project.getHistoryJournal();

        JIPipeGraphNode node = info.newInstance();
        node.setCustomName("N1");
        UUID nodeUuid = project.getGraph().insertNode(node, contextA);

        // An entry attributed to A whose mutation adds a compartment (a compartment-graph
        // change) and moves the node into it, so the delta touches both the project graph and
        // the compartment graph.
        journal.snapshot("AddCompartment", "adds C and moves N1 into it", contextA, null);
        JIPipeProjectCompartment compartmentC = project.addCompartment("C");
        project.getGraph().moveNodeToCompartment(nodeUuid, compartmentC.getProjectCompartmentUUID());
        journal.snapshot("Close", "", contextA, null);
        JIPipeHistoryJournalSnapshot addComp = journal.getSnapshots().get(0);

        JIPipeProjectHistoryJournal.JIPipeRestorePreview preview = journal.previewRestore(addComp, contextA);
        assertNull(preview.getRefusalReason(), "restoring the entry from its own context is applicable");
        Set<UUID> affected = preview.getAffectedContexts();
        assertTrue(affected.contains(JIPipeProjectHistoryJournal.COMPARTMENTS_CONTEXT),
                "the compartments context is affected (the delta touches the compartment graph)");
        assertTrue(affected.contains(contextA), "the acting context is affected");
    }

    /**
     * The preview union delta is the FORWARD restore effect (before = the pre-restore live
     * state, after = the folded target state), i.e. exactly what the restore would change in the
     * graph (design section 3), NOT the toggle delta the recorded restore entry carries (the
     * jump's inverse, which would list the same nodes as ADDED). Restoring to a middle entry
     * reports the nodes added by the target and every entry above it as REMOVED (the restore
     * deletes them), while the node added below the target survives.
     */
    @Test
    void previewRestoreDeltaIsTheForwardRestoreEffect() {
        JIPipeNodeInfo info = findInstantiableNodeInfoWithInputAndOutputSlot();
        assumeTrue(info != null, "no instantiable node type with input and output slots found in this environment");
        JIPipeProject project = new JIPipeProject();
        JIPipeProjectCompartment compartment = project.addCompartment("A");
        UUID contextA = compartment.getProjectCompartmentUUID();
        JIPipeProjectHistoryJournal journal = (JIPipeProjectHistoryJournal) project.getHistoryJournal();

        // E1 adds n1, E2 adds n2, E3 adds n3, E4 adds n4 (E4 pending, the rest closed).
        journal.snapshot("E1", "adds n1", contextA, null);
        UUID n1Uuid = project.getGraph().insertNode(info.newInstance(), contextA);
        journal.snapshot("E2", "adds n2", contextA, null);
        UUID n2Uuid = project.getGraph().insertNode(info.newInstance(), contextA);
        journal.snapshot("E3", "adds n3", contextA, null);
        UUID n3Uuid = project.getGraph().insertNode(info.newInstance(), contextA);
        journal.snapshot("E4", "adds n4", contextA, null);
        UUID n4Uuid = project.getGraph().insertNode(info.newInstance(), contextA);
        JIPipeHistoryJournalSnapshot e2 = journal.getSnapshots().get(1);

        // Preview the restore to E2 (a middle entry): the restore reverts E2 and the entries
        // above it (E3) but not the entry below it (E1). The pending E4 is not walked (the pure
        // preview reports its pre-close view).
        JIPipeProjectHistoryJournal.JIPipeRestorePreview preview = journal.previewRestore(e2, contextA);
        assertNull(preview.getRefusalReason(), "the restore to E2 is applicable");
        JIPipeProjectDelta delta = preview.getDelta();
        assertNotNull(delta, "the preview carries the union delta");
        assertEquals(2, delta.getGraph().getNodeChanges().size(),
                "the restore removes the nodes added by E2 and E3");
        assertTrue(delta.getGraph().getNodeChanges().stream()
                        .allMatch(c -> c.getType() == JIPipeGraphElementChange.Type.Removed),
                "the preview delta is the FORWARD restore effect (the reverted nodes are REMOVED, not ADDED)");
        assertTrue(delta.getGraph().getNodeChanges().stream()
                        .map(JIPipeGraphElementChange::getKey)
                        .anyMatch(n2Uuid.toString()::equals),
                "n2 (added by the target E2) is removed by the restore");
        assertTrue(delta.getGraph().getNodeChanges().stream()
                        .map(JIPipeGraphElementChange::getKey)
                        .anyMatch(n3Uuid.toString()::equals),
                "n3 (added above the target by E3) is removed by the restore");
        assertTrue(delta.getGraph().getNodeChanges().stream()
                        .noneMatch(c -> c.getKey().equals(n1Uuid.toString())),
                "n1 (added below the target by E1) survives the restore");
        assertTrue(delta.getGraph().getNodeChanges().stream()
                        .noneMatch(c -> c.getKey().equals(n4Uuid.toString())),
                "n4 (the pending E4) is not walked by the pure preview (its pre-close view)");
    }

    /**
     * recordDelta honors the journal's disabled mode (max-entries 0): it returns null and records
     * nothing, so an open parameter burst cannot grow the stacks unboundedly while the history is
     * off (mirrors snapshot()'s early return). The setting is restored in a finally.
     */
    @Test
    void recordDeltaWritesNothingWhenMaxEntriesIsZero() {
        JIPipeNodeInfo info = findInstantiableNodeInfoWithInputAndOutputSlot();
        assumeTrue(info != null, "no instantiable node type with input and output slots found in this environment");
        JIPipeHistoryJournalApplicationSettings settings = JIPipeHistoryJournalApplicationSettings.getInstance();
        int previousMaxEntries = settings.getMaxEntries();
        try {
            settings.setMaxEntries(0);
            JIPipeProject project = new JIPipeProject();
            JIPipeProjectCompartment compartment = project.addCompartment("A");
            UUID contextA = compartment.getProjectCompartmentUUID();
            JIPipeProjectHistoryJournal journal = (JIPipeProjectHistoryJournal) project.getHistoryJournal();

            JIPipeGraphNode node = info.newInstance();
            node.setCustomName("Before");
            UUID nodeUuid = project.getGraph().insertNode(node, contextA);

            // A real, non-empty, valid delta (rename the node)
            JIPipeProjectState before = JIPipeProjectState.capture(project);
            node.setCustomName("After");
            JIPipeProjectState after = JIPipeProjectState.capture(project);
            JIPipeProjectDelta delta = JIPipeGraphDiffer.diff(before, after);
            assertFalse(delta.isEmpty(), "the rename produced a non-empty delta");

            JIPipeHistoryEntry entry = journal.recordDelta(delta, "Rename", "renames the node", null, contextA);
            assertNull(entry, "journaling is disabled (max-entries 0): the delta is not recorded");
            assertTrue(journal.getSnapshots().isEmpty(), "no entry is listed");
            assertEquals("After", project.getGraph().getNodeByUUID(nodeUuid).getName(),
                    "the live graph is untouched (the rename was already applied before the record)");
            assertNull(journal.getNextUndoEntry(contextA), "nothing was added to the undo stack");
        } finally {
            settings.setMaxEntries(previousMaxEntries);
        }
    }
}
