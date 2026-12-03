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
import org.hkijena.jipipe.api.compartments.algorithms.JIPipeProjectCompartment;
import org.hkijena.jipipe.api.data.JIPipeDataSlot;
import org.hkijena.jipipe.api.data.JIPipeInputDataSlot;
import org.hkijena.jipipe.api.data.JIPipeOutputDataSlot;
import org.hkijena.jipipe.api.history.diff.JIPipeGraphElementChange;
import org.hkijena.jipipe.api.nodes.JIPipeGraphNode;
import org.hkijena.jipipe.api.nodes.JIPipeNodeInfo;
import org.hkijena.jipipe.api.project.JIPipeProject;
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
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Tests the entry lifecycle of the state-diff journal: a snapshot call opens a pending entry
 * that is visible in {@link JIPipeProjectHistoryJournal#getSnapshots()} immediately, the next
 * journal interaction closes it (the after-state is captured, the delta is computed from the
 * captured before-state, an empty delta discards the entry), and retention evicts per member
 * stack. The undo/redo/goToSnapshot RESTORE bodies are placeholders in this task (Task 7
 * rewires them); the lifecycle tests observe the journal only through its public API.
 */
public class JIPipeHistoryEntryLifecycleTest {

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
     * The connected slot pair of {@link #connectNodesInCompartments}: the source output slot and
     * the target input slot that were connected.
     */
    private static final class EdgeConnection {
        final JIPipeDataSlot source;
        final JIPipeDataSlot target;

        EdgeConnection(JIPipeDataSlot source, JIPipeDataSlot target) {
            this.source = source;
            this.target = target;
        }
    }

    /**
     * Inserts one node of a candidate type into each of the two given compartments and connects a
     * compatible slot pair (an output slot of the first node to an input slot of the second),
     * trying candidate node types until a compatible pair is found (the first registered type with
     * input and output slots is not guaranteed to be self-connectable). Returns the connected
     * slots, or null if no registered node type offers a compatible pair (the test then skips via
     * assumeTrue). When a candidate type is not connectable, its two nodes are removed again so the
     * project is clean for the next candidate; the nodes of the connectable type stay in the
     * project and the caller owns them.
     */
    private static EdgeConnection connectNodesInCompartments(JIPipeProject project, UUID contextA, UUID contextB) {
        for (JIPipeNodeInfo info : JIPipe.getNodes().getRegisteredNodeInfos().values()) {
            JIPipeGraphNode first;
            JIPipeGraphNode second;
            try {
                first = info.newInstance();
                second = info.newInstance();
            } catch (Exception ignored) {
                continue;
            }
            if (first.getInputSlots().isEmpty() || first.getOutputSlots().isEmpty()
                    || second.getInputSlots().isEmpty() || second.getOutputSlots().isEmpty()) {
                continue;
            }
            project.getGraph().insertNode(first, contextA);
            project.getGraph().insertNode(second, contextB);
            for (JIPipeOutputDataSlot out : first.getOutputSlots()) {
                for (JIPipeInputDataSlot in : second.getInputSlots()) {
                    if (project.getGraph().canConnectFast(out, in, true)) {
                        project.getGraph().connect(out, in, true);
                        return new EdgeConnection(out, in);
                    }
                }
            }
            // Not connectable: remove the two nodes so the project is clean for the next candidate
            project.getGraph().removeNode(first, false);
            project.getGraph().removeNode(second, false);
        }
        return null;
    }

    @BeforeAll
    static void ensureJIPipe() {
        JIPipe.ensureInstance();
    }

    /**
     * A snapshot call opens a pending entry that is visible immediately: the entry is part of
     * getSnapshots() when the call returns, it is pending, and it holds no delta yet.
     */
    @Test
    void snapshotOpensAVisiblePendingEntry() {
        JIPipeNodeInfo info = findInstantiableNodeInfoWithInputAndOutputSlot();
        assumeTrue(info != null, "no instantiable node type with input and output slots found in this environment");
        JIPipeProject project = new JIPipeProject();
        JIPipeProjectCompartment compartment = project.addCompartment("History");
        UUID context = compartment.getProjectCompartmentUUID();
        JIPipeProjectHistoryJournal journal = (JIPipeProjectHistoryJournal) project.getHistoryJournal();
        int before = journal.getSnapshots().size();

        journal.snapshot("Add node", "A test entry", context, null);

        List<JIPipeHistoryJournalSnapshot> snapshots = journal.getSnapshots();
        assertEquals(before + 1, snapshots.size(), "snapshot(...) adds its entry before it returns");
        JIPipeHistoryEntry entry = (JIPipeHistoryEntry) snapshots.get(snapshots.size() - 1);
        assertTrue(entry.isPending(), "the freshly opened entry is pending");
        assertNull(entry.getDelta(), "a pending entry holds no delta yet");
        assertEquals(context, entry.getCompartment(), "the entry keeps its primary context");
        assertEquals("Add node", entry.getName());
        assertEquals("A test entry", entry.getDescription());
    }

    /**
     * The next journal interaction closes the pending entry: the after-state is captured, the
     * delta is computed from the captured before-state and holds exactly the mutation, and the
     * new entry is pending on top.
     */
    @Test
    void nextInteractionClosesWithExactDelta() {
        JIPipeNodeInfo info = findInstantiableNodeInfoWithInputAndOutputSlot();
        assumeTrue(info != null, "no instantiable node type with input and output slots found in this environment");
        JIPipeProject project = new JIPipeProject();
        JIPipeProjectCompartment compartment = project.addCompartment("History");
        UUID context = compartment.getProjectCompartmentUUID();
        JIPipeProjectHistoryJournal journal = (JIPipeProjectHistoryJournal) project.getHistoryJournal();

        journal.snapshot("Add node", "Closes at the next interaction", context, null);
        JIPipeGraphNode added = info.newInstance();
        UUID addedUuid = project.getGraph().insertNode(added, context);
        journal.snapshot("Close trigger", "Opens the second entry", context, null);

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
        assertTrue(first.getDelta().getCompartmentGraph().isEmpty(), "the compartment graph did not change");
        assertTrue(second.isPending(), "the second entry is pending");
        assertNull(second.getDelta());
    }

    /**
     * A mutation that changes nothing closes the pending entry with an empty delta, and the
     * journal discards the entry entirely: no-op mutations write nothing.
     */
    @Test
    void emptyDeltaDiscardsTheEntry() {
        JIPipeNodeInfo info = findInstantiableNodeInfoWithInputAndOutputSlot();
        assumeTrue(info != null, "no instantiable node type with input and output slots found in this environment");
        JIPipeProject project = new JIPipeProject();
        JIPipeProjectCompartment compartment = project.addCompartment("History");
        UUID context = compartment.getProjectCompartmentUUID();
        JIPipeProjectHistoryJournal journal = (JIPipeProjectHistoryJournal) project.getHistoryJournal();

        journal.snapshot("No-op", "Nothing happens between the snapshots", context, null);
        journal.snapshot("Close", "Closes the no-op entry", context, null);

        List<JIPipeHistoryJournalSnapshot> snapshots = journal.getSnapshots();
        assertEquals(1, snapshots.size(), "the empty-delta entry was discarded");
        assertTrue(((JIPipeHistoryEntry) snapshots.get(0)).isPending(), "the surviving entry is the pending one");
    }

    /**
     * The ids of two entries are distinct and non-empty, and each entry returns its id
     * stably (the id is assigned at open and never changes).
     */
    @Test
    void entryIdsAreStableAndUnique() {
        JIPipeNodeInfo info = findInstantiableNodeInfoWithInputAndOutputSlot();
        assumeTrue(info != null, "no instantiable node type with input and output slots found in this environment");
        JIPipeProject project = new JIPipeProject();
        JIPipeProjectCompartment compartment = project.addCompartment("History");
        UUID context = compartment.getProjectCompartmentUUID();
        JIPipeProjectHistoryJournal journal = (JIPipeProjectHistoryJournal) project.getHistoryJournal();

        journal.snapshot("First", "Entry one", context, null);
        JIPipeGraphNode added = info.newInstance();
        project.getGraph().insertNode(added, context);
        journal.snapshot("Second", "Entry two", context, null);

        List<JIPipeHistoryJournalSnapshot> snapshots = journal.getSnapshots();
        JIPipeHistoryEntry first = (JIPipeHistoryEntry) snapshots.get(0);
        JIPipeHistoryEntry second = (JIPipeHistoryEntry) snapshots.get(1);
        assertNotNull(first.getId());
        assertFalse(first.getId().isEmpty());
        assertNotNull(second.getId());
        assertFalse(second.getId().isEmpty());
        assertFalse(first.getId().equals(second.getId()), "the ids of two entries are distinct");
        assertEquals(first.getId(), first.getId(), "the same entry returns the same id twice");
    }

    /**
     * Retention evicts per member stack: with max-entries of 2, the third entry of context A
     * evicts A's oldest entry (which then leaves the journal entirely, because it was a member
     * of A only), while the single entry of context B survives.
     */
    @Test
    void retentionEvictsPerContextStack() {
        JIPipeNodeInfo info = findInstantiableNodeInfoWithInputAndOutputSlot();
        assumeTrue(info != null, "no instantiable node type with input and output slots found in this environment");
        JIPipeHistoryJournalApplicationSettings settings = JIPipeHistoryJournalApplicationSettings.getInstance();
        int previousMaxEntries = settings.getMaxEntries();
        try {
            settings.setMaxEntries(2);
            JIPipeProject project = new JIPipeProject();
            JIPipeProjectCompartment compartmentA = project.addCompartment("A");
            JIPipeProjectCompartment compartmentB = project.addCompartment("B");
            UUID contextA = compartmentA.getProjectCompartmentUUID();
            UUID contextB = compartmentB.getProjectCompartmentUUID();
            JIPipeProjectHistoryJournal journal = (JIPipeProjectHistoryJournal) project.getHistoryJournal();

            for (String name : List.of("A1", "A2", "A3")) {
                journal.snapshot(name, "Entry in A", contextA, null);
                JIPipeGraphNode node = info.newInstance();
                node.setCustomName(name);
                project.getGraph().insertNode(node, contextA);
            }
            journal.snapshot("B1", "Entry in B", contextB, null);
            JIPipeGraphNode nodeB = info.newInstance();
            nodeB.setCustomName("B1");
            project.getGraph().insertNode(nodeB, contextB);

            List<JIPipeHistoryJournalSnapshot> snapshots = journal.getSnapshots();
            assertEquals(3, snapshots.size(), "A's oldest entry was evicted, B's entry survives");
            assertTrue(snapshots.stream().noneMatch(s -> "A1".equals(s.getName())),
                    "A's oldest entry is gone from the journal");
            assertTrue(snapshots.stream().anyMatch(s -> "A2".equals(s.getName())));
            assertTrue(snapshots.stream().anyMatch(s -> "A3".equals(s.getName())));
            assertTrue(snapshots.stream().anyMatch(s -> "B1".equals(s.getName())),
                    "retention is per member stack: B's stack held only one entry");
            assertTrue(snapshots.stream().anyMatch(s -> "B1".equals(s.getName())
                            && s instanceof JIPipeHistoryEntry && ((JIPipeHistoryEntry) s).isPending()),
                    "B's entry is still pending and visible (getSnapshots counts the pending one)");
        } finally {
            settings.setMaxEntries(previousMaxEntries);
        }
    }

    /**
     * With max-entries of 0 the journal is disabled: snapshot calls write nothing, not even
     * the pending entry.
     */
    @Test
    void maxEntriesZeroDisablesJournaling() {
        JIPipeHistoryJournalApplicationSettings settings = JIPipeHistoryJournalApplicationSettings.getInstance();
        int previousMaxEntries = settings.getMaxEntries();
        try {
            settings.setMaxEntries(0);
            JIPipeProject project = new JIPipeProject();
            JIPipeProjectHistoryJournal journal = (JIPipeProjectHistoryJournal) project.getHistoryJournal();

            journal.snapshot("Disabled", "Nothing is written", null, null);
            journal.snapshotSync("Disabled", "Nothing is written", null, null);

            assertTrue(journal.getSnapshots().isEmpty(), "max-entries 0 disables journaling");
        } finally {
            settings.setMaxEntries(previousMaxEntries);
        }
    }

    /**
     * The context-less hints walk the global entry list newest-first, skipping the pending
     * entry: getUndoSnapshot returns the newest not-yet-undone entry, getRedoSnapshot returns
     * the newest already-undone entry (null while nothing is undone), and getCurrentSnapshot
     * is the last-touched entry (null until a restore, which Task 7/8 provides).
     */
    @Test
    void snapshotHintsWalkTheEntryListNewestFirst() {
        JIPipeNodeInfo info = findInstantiableNodeInfoWithInputAndOutputSlot();
        assumeTrue(info != null, "no instantiable node type with input and output slots found in this environment");
        JIPipeProject project = new JIPipeProject();
        JIPipeProjectCompartment compartment = project.addCompartment("History");
        UUID context = compartment.getProjectCompartmentUUID();
        JIPipeProjectHistoryJournal journal = (JIPipeProjectHistoryJournal) project.getHistoryJournal();

        journal.snapshot("E1", "Entry one", context, null);
        project.getGraph().insertNode(info.newInstance(), context);
        journal.snapshot("E2", "Entry two", context, null);
        project.getGraph().insertNode(info.newInstance(), context);
        journal.snapshot("E3", "Entry three", context, null);

        List<JIPipeHistoryJournalSnapshot> snapshots = journal.getSnapshots();
        JIPipeHistoryEntry e1 = (JIPipeHistoryEntry) snapshots.get(0);
        JIPipeHistoryEntry e2 = (JIPipeHistoryEntry) snapshots.get(1);
        JIPipeHistoryEntry e3 = (JIPipeHistoryEntry) snapshots.get(2);
        assertFalse(e1.isPending());
        assertFalse(e2.isPending());
        assertTrue(e3.isPending());

        assertEquals(e2, journal.getUndoSnapshot(),
                "the newest not-yet-undone entry (the pending one is skipped) is the undo hint");
        assertNull(journal.getRedoSnapshot(), "nothing is undone, so there is no redo hint");
        assertNull(journal.getCurrentSnapshot(), "the current-position hint is null until a restore");
    }

    /**
     * An entry whose delta contains an edge change closes without crashing, and the member
     * computation reads both endpoint compartments from the before and after states: an entry
     * that disconnects an edge between two compartments belongs to both contexts. (This pins
     * the edge-endpoint parsing: a wrong endpoint index used to throw an
     * ArrayIndexOutOfBoundsException out of the close path.)
     */
    @Test
    void edgeChangeClosesCleanlyAndCrossListsBothEndpointCompartments() {
        JIPipeProject project = new JIPipeProject();
        JIPipeProjectCompartment compartmentA = project.addCompartment("A");
        JIPipeProjectCompartment compartmentB = project.addCompartment("B");
        UUID contextA = compartmentA.getProjectCompartmentUUID();
        UUID contextB = compartmentB.getProjectCompartmentUUID();
        JIPipeProjectHistoryJournal journal = (JIPipeProjectHistoryJournal) project.getHistoryJournal();

        EdgeConnection connection = connectNodesInCompartments(project, contextA, contextB);
        assumeTrue(connection != null, "no node type with a compatible slot pair found in this environment");
        assertEquals(1, project.getGraph().getSlotEdges().size(), "the edge was created");

        journal.snapshot("Connect", "Entry that removes a cross edge", contextA, null);
        assertTrue(project.getGraph().disconnect(connection.source, connection.target, true), "the edge was disconnected");
        journal.snapshot("Close", "Closes the edge entry", contextA, null);

        List<JIPipeHistoryJournalSnapshot> snapshots = journal.getSnapshots();
        assertEquals(2, snapshots.size(), "the closed edge entry and the pending close entry exist");
        JIPipeHistoryEntry edgeEntry = (JIPipeHistoryEntry) snapshots.get(0);
        assertFalse(edgeEntry.isPending(), "the edge entry was closed by the next snapshot");
        assertNotNull(edgeEntry.getDelta(), "the closed entry holds its delta");
        assertFalse(edgeEntry.getDelta().isEmpty(), "the edge change is not an empty delta");
        assertEquals(1, edgeEntry.getDelta().getGraph().getEdgeChanges().size(),
                "the delta holds exactly the removed edge");
        assertEquals(JIPipeGraphElementChange.Type.Removed,
                edgeEntry.getDelta().getGraph().getEdgeChanges().get(0).getType());
        assertTrue(edgeEntry.getDelta().getGraph().getNodeChanges().isEmpty(),
                "no node changed, only the edge");
        assertTrue(edgeEntry.getMemberContexts().contains(contextA),
                "the entry belongs to the source node's compartment");
        assertTrue(edgeEntry.getMemberContexts().contains(contextB),
                "the entry belongs to the target node's compartment");
    }

    /**
     * Retention eviction is per member stack: an entry evicted from one context's stack because
     * of that stack's max-entries cap stays on the other contexts' stacks and in getSnapshots()
     * until it is evicted from its LAST member stack. (This pins the cross-listed retention: a
     * first eviction from one stack used to drop the entry from the journal entirely.)
     */
    @Test
    void retentionEvictionKeepsCrossListedEntriesOnTheirOtherStacks() {
        JIPipeHistoryJournalApplicationSettings settings = JIPipeHistoryJournalApplicationSettings.getInstance();
        int previousMaxEntries = settings.getMaxEntries();
        try {
            settings.setMaxEntries(2);
            JIPipeProject project = new JIPipeProject();
            JIPipeProjectCompartment compartmentA = project.addCompartment("A");
            JIPipeProjectCompartment compartmentB = project.addCompartment("B");
            UUID contextA = compartmentA.getProjectCompartmentUUID();
            UUID contextB = compartmentB.getProjectCompartmentUUID();
            JIPipeProjectHistoryJournal journal = (JIPipeProjectHistoryJournal) project.getHistoryJournal();

            EdgeConnection connection = connectNodesInCompartments(project, contextA, contextB);
            assumeTrue(connection != null, "no node type with a compatible slot pair found in this environment");
            JIPipeNodeInfo fillInfo = findInstantiableNodeInfoWithInputAndOutputSlot();
            assumeTrue(fillInfo != null, "no instantiable node type with input and output slots found in this environment");

            // X: a cross-listed entry (attributed to A, touching B through the edge)
            journal.snapshot("X", "Cross-listed entry in A", contextA, null);
            assertTrue(project.getGraph().disconnect(connection.source, connection.target, true), "the edge was disconnected");
            // A1 and A2: single-member entries in A, each with a real mutation
            journal.snapshot("A1", "Entry in A", contextA, null);
            project.getGraph().insertNode(fillInfo.newInstance(), contextA);
            journal.snapshot("A2", "Entry in A", contextA, null);
            project.getGraph().insertNode(fillInfo.newInstance(), contextA);
            // A3: closing A2 fills A's stack to max-entries and evicts its oldest member, X
            journal.snapshot("A3", "Entry in A", contextA, null);
            project.getGraph().insertNode(fillInfo.newInstance(), contextA);

            List<JIPipeHistoryJournalSnapshot> snapshots = journal.getSnapshots();
            assertEquals(4, snapshots.size(),
                    "X was evicted from A's stack but stays in the journal on B's stack");
            assertEquals("X", snapshots.get(0).getName(), "the entries are in creation order");
            JIPipeHistoryEntry x = (JIPipeHistoryEntry) snapshots.get(0);
            assertFalse(x.isPending(), "X was closed by the A1 snapshot");
            assertEquals(2, x.getMemberContexts().size(), "X belongs to A and B");
            assertTrue(x.getMemberContexts().contains(contextA));
            assertTrue(x.getMemberContexts().contains(contextB));
            assertEquals("A1", snapshots.get(1).getName());
            assertEquals("A2", snapshots.get(2).getName());
            assertTrue(((JIPipeHistoryEntry) snapshots.get(3)).isPending(), "A3 is still pending");
        } finally {
            settings.setMaxEntries(previousMaxEntries);
        }
    }

    /**
     * clear() drops everything, including the pending entry (no delta is computed), resets the
     * refusal reason and the current-position hint, and emits a HistoryChangedEvent.
     */
    @Test
    void clearRemovesEverything() {
        JIPipeNodeInfo info = findInstantiableNodeInfoWithInputAndOutputSlot();
        assumeTrue(info != null, "no instantiable node type with input and output slots found in this environment");
        JIPipeProject project = new JIPipeProject();
        JIPipeProjectCompartment compartment = project.addCompartment("History");
        UUID context = compartment.getProjectCompartmentUUID();
        JIPipeProjectHistoryJournal journal = (JIPipeProjectHistoryJournal) project.getHistoryJournal();
        AtomicInteger events = new AtomicInteger();
        journal.getHistoryChangedEventEmitter().subscribeLambda((emitter, event) -> events.incrementAndGet());

        journal.snapshot("Entry", "A closed entry", context, null);
        JIPipeGraphNode node = info.newInstance();
        project.getGraph().insertNode(node, context);
        journal.snapshot("Pending", "A pending entry", context, null);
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
    }
}
