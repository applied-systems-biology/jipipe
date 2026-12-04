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

import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.api.history.diff.JIPipeGraphDiffer;
import org.hkijena.jipipe.api.history.diff.JIPipeGraphElementChange;
import org.hkijena.jipipe.api.nodes.JIPipeGraph;
import org.hkijena.jipipe.api.nodes.JIPipeGraphNode;
import org.hkijena.jipipe.api.nodes.JIPipeNodeInfo;
import org.hkijena.jipipe.plugins.settings.application.JIPipeHistoryJournalApplicationSettings;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Tests the state-diff reimplementation of {@link JIPipeDedicatedGraphHistoryJournal}: the
 * snapshot/undo/redo lifecycle over the single null-context pseudo-stack (delta-based, no
 * full-graph snapshots), the unattributed legacy go-to path in both directions, retention,
 * and the lazy close that computes the exact delta of the mutation between two snapshots.
 * The journal operates on a standalone {@link JIPipeGraph} (no project).
 */
public class JIPipeDedicatedGraphHistoryJournalTest {

    /**
     * Returns the info of any registered node type that can be instantiated, or null.
     */
    private static JIPipeNodeInfo findInstantiableNodeInfo() {
        for (JIPipeNodeInfo info : JIPipe.getNodes().getRegisteredNodeInfos().values()) {
            try {
                if (info.newInstance() != null) {
                    return info;
                }
            } catch (Exception ignored) {
                // Uninstantiable node types are skipped
            }
        }
        return null;
    }

    /**
     * Inserts a node into the graph and returns it with its assigned UUID.
     */
    private static UUID insertNode(JIPipeGraph graph, JIPipeNodeInfo info, String customName) {
        JIPipeGraphNode node = info.newInstance();
        if (customName != null) {
            node.setCustomName(customName);
        }
        return graph.insertNode(node, null);
    }

    @BeforeAll
    static void ensureJIPipe() {
        JIPipe.ensureInstance();
    }

    /**
     * Snapshot, mutation, undo, redo over the capture-based lifecycle: the snapshot opens an
     * entry holding the PRE-mutation state, undo removes the added node (and returns it to
     * the redo side), redo re-adds it (identity preserved: the same UUID and name come back,
     * via the retained instance).
     */
    @Test
    void snapshotMutateUndoRedo() {
        JIPipeNodeInfo info = findInstantiableNodeInfo();
        assumeTrue(info != null, "no instantiable node type found in this environment");
        JIPipeGraph graph = new JIPipeGraph();
        JIPipeDedicatedGraphHistoryJournal journal = new JIPipeDedicatedGraphHistoryJournal(graph);
        JIPipeGraphNode seed = info.newInstance();
        graph.insertNode(seed, null);

        journal.snapshot("Add node", "Captured before the mutation", null, null);
        assertEquals(1, journal.getSnapshots().size(), "the pending entry is visible immediately");
        UUID addedUuid = insertNode(graph, info, "Added");
        assertEquals(2, graph.getGraphNodes().size(), "the mutation happened");

        assertTrue(journal.undo(null), "undo succeeds");
        assertNull(journal.getRefusalReason(), "a successful undo leaves no refusal reason");
        assertEquals(1, graph.getGraphNodes().size(), "the added node is gone after undo");
        assertNull(graph.getNodeByUUID(addedUuid), "the added node's UUID is unregistered");

        assertTrue(journal.redo(null), "redo succeeds");
        assertNull(journal.getRefusalReason(), "a successful redo leaves no refusal reason");
        assertEquals(2, graph.getGraphNodes().size(), "the added node is back after redo");
        assertNotNull(graph.getNodeByUUID(addedUuid), "the added node keeps its UUID after redo");
        assertEquals("Added", graph.getNodeByUUID(addedUuid).getName(), "the node's identity (name) survives the round trip");
    }

    /**
     * The go-to (restore) works in both directions over the single pseudo-stack: to an
     * older entry (the undo direction, the entries above the target flip to the redo side)
     * and back to a newer undone entry (the redo direction, forward-applied). No restore
     * entry is recorded on this path (the unattributed legacy semantics).
     */
    @Test
    void goToSnapshotWorksBothDirections() {
        JIPipeNodeInfo info = findInstantiableNodeInfo();
        assumeTrue(info != null, "no instantiable node type found in this environment");
        JIPipeGraph graph = new JIPipeGraph();
        JIPipeDedicatedGraphHistoryJournal journal = new JIPipeDedicatedGraphHistoryJournal(graph);

        journal.snapshot("E1", "Adds node1", null, null);
        UUID node1Uuid = insertNode(graph, info, "Node1");
        journal.snapshot("E2", "Adds node2", null, null);
        UUID node2Uuid = insertNode(graph, info, "Node2");
        journal.snapshot("E3", "Adds node3", null, null);
        UUID node3Uuid = insertNode(graph, info, "Node3");
        assertEquals(3, graph.getGraphNodes().size());

        // Undo direction: restore to E1 (the state BEFORE node1) - E2 and E3 flip to the redo side
        JIPipeHistoryEntry e1 = (JIPipeHistoryEntry) journal.getSnapshots().get(0);
        assertTrue(journal.goToSnapshot(e1, UUID.randomUUID()), "the go-to to the older entry succeeds (a foreign compartment argument is ignored)");
        assertNull(journal.getRefusalReason(), "a successful go-to leaves no refusal reason");
        assertEquals(0, graph.getGraphNodes().size(), "the live state is E1's pre-state (empty)");
        assertNull(graph.getNodeByUUID(node1Uuid));
        assertNull(graph.getNodeByUUID(node2Uuid));
        assertNull(graph.getNodeByUUID(node3Uuid));
        assertSame(e1, journal.getCurrentSnapshot(), "the current-position hint points at the target");
        assertEquals(3, journal.getSnapshots().size(), "no restore entry is recorded on the unattributed path");

        // The walked entries are on the redo side now: redo re-adds node1 (E1's forward delta)
        JIPipeHistoryEntry e2 = (JIPipeHistoryEntry) journal.getSnapshots().get(1);
        JIPipeHistoryEntry e3 = (JIPipeHistoryEntry) journal.getSnapshots().get(2);
        assertTrue(journal.redo(null), "redo re-applies E1 (the target became the next redo)");
        assertEquals(1, graph.getGraphNodes().size(), "node1 is back");
        assertNotNull(graph.getNodeByUUID(node1Uuid));

        // Redo direction: restore to the newer undone entry E3 - the forward chain re-applies
        // E2 and E3, the live state is E3's after-state (all three nodes)
        assertTrue(journal.goToSnapshot(e3, null), "the go-to to the newer undone entry succeeds");
        assertEquals(3, graph.getGraphNodes().size(), "the live state is E3's after-state");
        assertNotNull(graph.getNodeByUUID(node1Uuid));
        assertNotNull(graph.getNodeByUUID(node2Uuid));
        assertNotNull(graph.getNodeByUUID(node3Uuid));
        assertSame(e3, journal.getCurrentSnapshot());
        assertFalse(e3.isUndone(), "the re-applied target is back on the undo side");
    }

    /**
     * Retention uses the max-entries setting: with a cap of 2, registering the third entry
     * evicts the oldest one (which leaves the journal entirely, because the dedicated journal
     * has a single pseudo-stack), and the evicted entry is no longer undoable: the undo side
     * empties after only the two surviving entries are undone.
     */
    @Test
    void retentionUsesTheSetting() {
        JIPipeNodeInfo info = findInstantiableNodeInfo();
        assumeTrue(info != null, "no instantiable node type found in this environment");
        JIPipeHistoryJournalApplicationSettings settings = JIPipeHistoryJournalApplicationSettings.getInstance();
        int previousMaxEntries = settings.getMaxEntries();
        try {
            settings.setMaxEntries(2);
            JIPipeGraph graph = new JIPipeGraph();
            JIPipeDedicatedGraphHistoryJournal journal = new JIPipeDedicatedGraphHistoryJournal(graph);

            for (String name : List.of("A1", "A2", "A3")) {
                journal.snapshot(name, "Adds a node", null, null);
                insertNode(graph, info, name);
            }
            // A fourth snapshot closes A3: its registration fills the pseudo-stack to the cap
            // and evicts A1, then A4 itself is pending (and empty, since no mutation follows)
            journal.snapshot("A4", "Closes A3 and triggers the eviction", null, null);
            assertEquals(3, graph.getGraphNodes().size());

            // The first undo closes the pending A4 (empty: discarded) and undoes A3
            assertTrue(journal.undo(null), "the first undo closes A4 and undoes A3");
            assertEquals(2, graph.getGraphNodes().size(), "A3's node is undone");

            List<JIPipeHistoryJournalSnapshot> snapshots = journal.getSnapshots();
            assertEquals(2, snapshots.size(), "A1 was evicted and the empty A4 was discarded");
            assertTrue(snapshots.stream().noneMatch(s -> "A1".equals(s.getName())),
                    "A1 left the journal entirely");
            assertEquals("A2", snapshots.get(0).getName(), "the oldest SURVIVOR is A2");
            assertEquals("A3", snapshots.get(1).getName());

            // A1 is gone: only A2 can still be undone, and the next undo refuses
            assertTrue(journal.undo(null), "A2 undoes");
            assertEquals(1, graph.getGraphNodes().size(), "only A1's node remains (never journaled back)");
            assertFalse(journal.undo(null), "nothing left to undo (A1 is gone)");
            assertEquals("no changes to undo", journal.getRefusalReason());
        } finally {
            settings.setMaxEntries(previousMaxEntries);
        }
    }

    /**
     * Lazy close computes exact deltas: two snapshots around one mutation - the first entry's
     * delta is EXACTLY that mutation (one Added node, no edge changes), closed by the second
     * snapshot, while the second entry is still pending on top.
     */
    @Test
    void lazyCloseComputesExactDeltas() {
        JIPipeNodeInfo info = findInstantiableNodeInfo();
        assumeTrue(info != null, "no instantiable node type found in this environment");
        JIPipeGraph graph = new JIPipeGraph();
        JIPipeDedicatedGraphHistoryJournal journal = new JIPipeDedicatedGraphHistoryJournal(graph);

        journal.snapshot("First", "Closes at the next snapshot", null, null);
        UUID addedUuid = insertNode(graph, info, "Lazy");
        journal.snapshot("Second", "Opens the second entry", null, null);

        List<JIPipeHistoryJournalSnapshot> snapshots = journal.getSnapshots();
        assertEquals(2, snapshots.size());
        JIPipeHistoryEntry first = (JIPipeHistoryEntry) snapshots.get(0);
        JIPipeHistoryEntry second = (JIPipeHistoryEntry) snapshots.get(1);
        assertFalse(first.isPending(), "the first entry was closed by the second snapshot");
        assertNotNull(first.getDelta(), "the closed entry holds its delta");
        List<JIPipeGraphElementChange> nodeChanges = first.getDelta().getGraph().getNodeChanges();
        assertEquals(1, nodeChanges.size(), "the delta holds exactly the added node");
        JIPipeGraphElementChange change = nodeChanges.get(0);
        assertEquals(JIPipeGraphElementChange.Type.Added, change.getType());
        assertEquals(addedUuid.toString(), change.getKey(), "the change is keyed by the node UUID");
        assertTrue(first.getDelta().getGraph().getEdgeChanges().isEmpty(), "the edge state did not change");
        assertTrue(second.isPending(), "the second entry is still pending");
        assertNull(second.getDelta(), "a pending entry holds no delta yet");
    }

    /**
     * A mutation that changes nothing closes the pending entry with an empty delta, and the
     * journal discards the entry entirely: no-op mutations write nothing.
     */
    @Test
    void emptyDeltaDiscardsTheEntry() {
        JIPipeNodeInfo info = findInstantiableNodeInfo();
        assumeTrue(info != null, "no instantiable node type found in this environment");
        JIPipeGraph graph = new JIPipeGraph();
        JIPipeGraphNode seed = info.newInstance();
        graph.insertNode(seed, null);
        JIPipeDedicatedGraphHistoryJournal journal = new JIPipeDedicatedGraphHistoryJournal(graph);

        journal.snapshot("No-op", "Nothing happens between the snapshots", null, null);
        journal.snapshot("Close", "Closes the no-op entry", null, null);

        List<JIPipeHistoryJournalSnapshot> snapshots = journal.getSnapshots();
        assertEquals(1, snapshots.size(), "the empty-delta entry was discarded");
        assertTrue(((JIPipeHistoryEntry) snapshots.get(0)).isPending(), "the surviving entry is the pending one");
    }

    /**
     * With max-entries of 0 the journal is disabled: snapshot calls write nothing, not even
     * the pending entry, and undo/redo refuse.
     */
    @Test
    void maxEntriesZeroDisablesJournaling() {
        JIPipeNodeInfo info = findInstantiableNodeInfo();
        assumeTrue(info != null, "no instantiable node type found in this environment");
        JIPipeHistoryJournalApplicationSettings settings = JIPipeHistoryJournalApplicationSettings.getInstance();
        int previousMaxEntries = settings.getMaxEntries();
        try {
            settings.setMaxEntries(0);
            JIPipeGraph graph = new JIPipeGraph();
            JIPipeDedicatedGraphHistoryJournal journal = new JIPipeDedicatedGraphHistoryJournal(graph);

            journal.snapshot("Disabled", "Nothing is written", null, null);
            journal.snapshotSync("Disabled", "Nothing is written", null, null);
            insertNode(graph, info, "ShouldNotMatter");

            assertTrue(journal.getSnapshots().isEmpty(), "max-entries 0 disables journaling");
            assertFalse(journal.undo(null), "nothing to undo in a disabled journal");
            assertEquals("no changes to undo", journal.getRefusalReason());
        } finally {
            settings.setMaxEntries(previousMaxEntries);
        }
    }

    /**
     * The context-less hints walk the entry list newest-first, skipping the pending entry,
     * and an undo on an EMPTY pseudo-stack is refused with a plain "no changes to undo"
     * reason (the dedicated journal has no context-refusal strings). A successful undo/redo
     * leaves no refusal reason and updates both hints.
     */
    @Test
    void hintsAndEmptyUndoRefusal() {
        JIPipeNodeInfo info = findInstantiableNodeInfo();
        assumeTrue(info != null, "no instantiable node type found in this environment");
        JIPipeGraph graph = new JIPipeGraph();
        JIPipeDedicatedGraphHistoryJournal journal = new JIPipeDedicatedGraphHistoryJournal(graph);

        assertNull(journal.getCurrentSnapshot(), "the current-position hint is null until a restore");

        // An empty journal: both hints are null and the undo refuses with the plain string
        assertNull(journal.getUndoSnapshot(), "nothing to undo yet");
        assertNull(journal.getRedoSnapshot(), "nothing to redo yet");
        assertFalse(journal.undo(null), "undo on an empty journal is refused");
        assertEquals("no changes to undo", journal.getRefusalReason(),
                "the refusal uses the plain string (no context-refusal strings)");
        assertFalse(journal.redo(null), "redo on an empty journal is refused");
        assertEquals("no changes to redo", journal.getRefusalReason());

        journal.snapshot("E1", "Adds node1", null, null);
        UUID node1Uuid = insertNode(graph, info, "Node1");
        journal.snapshot("E2", "Adds node2", null, null);
        UUID node2Uuid = insertNode(graph, info, "Node2");
        journal.snapshot("E3", "Pending", null, null);

        List<JIPipeHistoryJournalSnapshot> snapshots = journal.getSnapshots();
        JIPipeHistoryEntry e1 = (JIPipeHistoryEntry) snapshots.get(0);
        JIPipeHistoryEntry e2 = (JIPipeHistoryEntry) snapshots.get(1);
        JIPipeHistoryEntry e3 = (JIPipeHistoryEntry) snapshots.get(2);
        assertFalse(e2.isPending());
        assertTrue(e3.isPending(), "the last entry is pending");
        assertSame(e2, journal.getUndoSnapshot(), "the newest not-yet-undone entry (pending skipped) is the undo hint");
        assertNull(journal.getRedoSnapshot(), "nothing is undone, so there is no redo hint");

        // The undo closes the pending E3 (empty: discarded), undoes E2, and sets the redo hint
        assertTrue(journal.undo(null), "the undo succeeds");
        assertNull(journal.getRefusalReason(), "a successful undo leaves no refusal reason");
        assertEquals(1, graph.getGraphNodes().size(), "node2 is gone, node1 remains");
        assertNotNull(graph.getNodeByUUID(node1Uuid), "node1 is untouched");
        assertNull(graph.getNodeByUUID(node2Uuid), "node2 was undone");
        assertSame(e1, journal.getUndoSnapshot(), "the next undo hint is now E1");
        assertSame(e2, journal.getRedoSnapshot(), "the next redo hint is E2");

        // The redo re-applies E2
        assertTrue(journal.redo(null), "the redo succeeds");
        assertNull(journal.getRefusalReason(), "a successful redo leaves no refusal reason");
        assertEquals(2, graph.getGraphNodes().size(), "node2 is back");
        assertNotNull(graph.getNodeByUUID(node2Uuid), "node2 was redone");
        assertSame(e2, journal.getUndoSnapshot(), "the next undo hint is E2 again");
        assertNull(journal.getRedoSnapshot(), "nothing is undone, so there is no redo hint");
    }

    /**
     * clear() drops everything, including the pending entry (no delta is computed), resets
     * the refusal reason and the current-position hint, and emits a HistoryChangedEvent.
     */
    @Test
    void clearRemovesEverything() {
        JIPipeNodeInfo info = findInstantiableNodeInfo();
        assumeTrue(info != null, "no instantiable node type found in this environment");
        JIPipeGraph graph = new JIPipeGraph();
        JIPipeDedicatedGraphHistoryJournal journal = new JIPipeDedicatedGraphHistoryJournal(graph);
        AtomicInteger events = new AtomicInteger();
        journal.getHistoryChangedEventEmitter().subscribeLambda((emitter, event) -> events.incrementAndGet());

        journal.snapshot("Entry", "A closed entry", null, null);
        insertNode(graph, info, "Entry");
        journal.snapshot("Pending", "A pending entry", null, null);
        assertEquals(2, journal.getSnapshots().size(), "one closed and one pending entry exist");
        assertFalse(((JIPipeHistoryEntry) journal.getSnapshots().get(0)).isPending());
        assertTrue(((JIPipeHistoryEntry) journal.getSnapshots().get(1)).isPending());
        int eventsBeforeClear = events.get();
        assertTrue(eventsBeforeClear > 0, "the snapshots emitted events");

        journal.clear();

        assertTrue(journal.getSnapshots().isEmpty(), "clear removed every entry, pending included");
        assertNull(journal.getRefusalReason(), "clear reset the refusal reason");
        assertNull(journal.getCurrentSnapshot(), "clear reset the current-position hint");
        assertTrue(events.get() > eventsBeforeClear, "clear emitted a HistoryChangedEvent");
        assertEquals(1, graph.getGraphNodes().size(), "clear does not touch the graph");
        assertFalse(journal.undo(null), "nothing to undo after clear");
    }

    /**
     * The go-to is refused atomically when the walked chain no longer matches the live state
     * (an intervening un-journaled mutation breaks the presence expectations): the graph,
     * the stacks, and the entry list are untouched, and no restore entry is recorded.
     */
    @Test
    void refusedGoToIsAtomic() {
        JIPipeNodeInfo info = findInstantiableNodeInfo();
        assumeTrue(info != null, "no instantiable node type found in this environment");
        JIPipeGraph graph = new JIPipeGraph();
        JIPipeDedicatedGraphHistoryJournal journal = new JIPipeDedicatedGraphHistoryJournal(graph);

        journal.snapshot("E1", "Adds node1", null, null);
        UUID node1Uuid = insertNode(graph, info, "Node1");
        journal.snapshot("E2", "Adds node2", null, null);
        UUID node2Uuid = insertNode(graph, info, "Node2");
        JIPipeHistoryEntry e1 = (JIPipeHistoryEntry) journal.getSnapshots().get(0);

        // Break the chain: undo E2 (legit, node2 goes to the redo side), then remove node1
        // WITHOUT a journal entry. Restoring to E1 walks E1's inverse (the removal of the
        // added node1), whose presence expectation (inverse Added: the node must be present)
        // fails because node1 is gone.
        assertTrue(journal.undo(null), "E2 is undone: node2 is gone");
        int entryCount = journal.getSnapshots().size();
        graph.removeNode(graph.getNodeByUUID(node1Uuid), false);
        assertEquals(0, graph.getGraphNodes().size());

        assertFalse(journal.goToSnapshot(e1, null), "the go-to is refused: the chain does not match the live state");
        assertEquals(JIPipeGraphDiffer.GENERIC_REFUSAL, journal.getRefusalReason(),
                "the refusal uses the validator's generic string");
        assertEquals(0, graph.getGraphNodes().size(), "the graph is untouched");
        assertEquals(entryCount, journal.getSnapshots().size(), "the entry list is untouched");
        assertTrue(journal.getSnapshots().stream().noneMatch(s -> s.getName().startsWith("Restore to")),
                "no restore entry was recorded on the unattributed path");
        assertTrue(journal.redo(null), "the redo side is untouched: E2 can still be redone");
        assertEquals(1, graph.getGraphNodes().size(), "the redo re-added node2");
        assertNull(graph.getNodeByUUID(node1Uuid), "the refusal did not re-add node1");
    }

    /**
     * The entries of the dedicated journal are unattributed: getCompartment() is null, and
     * restore() (which re-enters the go-to with the entry's own attribution) works.
     */
    @Test
    void entriesAreUnattributedAndRestorable() {
        JIPipeNodeInfo info = findInstantiableNodeInfo();
        assumeTrue(info != null, "no instantiable node type found in this environment");
        JIPipeGraph graph = new JIPipeGraph();
        JIPipeDedicatedGraphHistoryJournal journal = new JIPipeDedicatedGraphHistoryJournal(graph);

        journal.snapshot("E1", "Adds node1", null, null);
        UUID node1Uuid = insertNode(graph, info, "Node1");
        journal.snapshot("Close", "Closes E1", null, null);

        JIPipeHistoryEntry e1 = (JIPipeHistoryEntry) journal.getSnapshots().get(0);
        assertNull(e1.getCompartment(), "the entry has no context attribution");
        assertTrue(e1.restore(), "restore() re-enters the go-to and succeeds");
        assertEquals(0, graph.getGraphNodes().size(), "the restored state is E1's pre-state");
        assertNull(graph.getNodeByUUID(node1Uuid));
        assertSame(e1, journal.getCurrentSnapshot(), "the current-position hint points at the restored entry");
    }
}
