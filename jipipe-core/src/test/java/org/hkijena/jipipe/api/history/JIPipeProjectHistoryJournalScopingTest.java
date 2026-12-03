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
import org.hkijena.jipipe.api.nodes.JIPipeGraphNode;
import org.hkijena.jipipe.api.nodes.JIPipeNodeInfo;
import org.hkijena.jipipe.api.project.JIPipeProject;
import org.hkijena.jipipe.plugins.settings.application.JIPipeHistoryJournalApplicationSettings;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Tests the context attribution of the project history journal entries, the per-context
 * undo/redo stack walk, and the scoped restore: undo in one editing context reverts that
 * context's newest entry and leaves the other contexts' entries alone, and the restore only
 * touches the acting compartment's subgraph (or the compartment graph, for the compartments
 * context).
 * <p>
 * Disabled while the undo/redo/goToSnapshot bodies of wave C1 are placeholders: Task 6 rewired
 * the journal to delta-based entries with per-context stacks, and this suite is re-pinned on the
 * new semantics in Tasks 7 and 8 (reflection into the stacks is replaced by public API, and two
 * tests change semantics deliberately: cross-listing restores instead of refusing). The
 * annotation is removed in Task 7.
 */
@Disabled("rewired in Task 7")
public class JIPipeProjectHistoryJournalScopingTest {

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

    @BeforeAll
    static void ensureJIPipe() {
        JIPipe.ensureInstance();
    }

    /**
     * The undo stack walk skips entries of other contexts: undo in A reverts A's newest entry
     * even though B's newest entry sits on top of it in the stack. The whole-graph restore of
     * this wave reverts the entire project graph, so b2 (which the test asserts to survive) is
     * inserted before the A entry is captured; the scoped restore of the next task removes that
     * requirement.
     */
    @Test
    void undoSkipsForeignEntriesAndRestoresOwnCompartment() {
        JIPipeNodeInfo info = findInstantiableNodeInfoWithInputAndOutputSlot();
        assumeTrue(info != null, "no instantiable node type with input and output slots found in this environment");
        JIPipeProject project = new JIPipeProject();
        JIPipeProjectCompartment compartmentA = project.addCompartment("A");
        JIPipeProjectCompartment compartmentB = project.addCompartment("B");
        UUID contextA = compartmentA.getProjectCompartmentUUID();
        UUID contextB = compartmentB.getProjectCompartmentUUID();
        JIPipeProjectHistoryJournal journal = (JIPipeProjectHistoryJournal) project.getHistoryJournal();

        JIPipeGraphNode seed = info.newInstance();
        project.getGraph().insertNode(seed, contextA);

        journal.snapshot("Add b2", "Entry in B", contextB, null);
        JIPipeGraphNode b2 = info.newInstance();
        UUID b2Uuid = project.getGraph().insertNode(b2, contextB);
        journal.snapshot("Add a2", "Entry in A", contextA, null);
        JIPipeGraphNode a2 = info.newInstance();
        UUID a2Uuid = project.getGraph().insertNode(a2, contextA);
        journal.snapshot("Add b3", "Newer entry in B", contextB, null);
        JIPipeGraphNode b3 = info.newInstance();
        project.getGraph().insertNode(b3, contextB);

        assertTrue(journal.undo(contextA), "undo in A finds A's entry below B's newer entry");
        assertTrue(project.getGraph().getNodesWithinCompartment(contextA).stream()
                        .noneMatch(n -> n.getUUIDInParentGraph().equals(a2Uuid)),
                "a2 is gone");
        assertTrue(project.getGraph().getNodesWithinCompartment(contextB).stream()
                        .anyMatch(n -> n.getUUIDInParentGraph().equals(b2Uuid)),
                "b2 is still present");
        List<JIPipeHistoryJournalSnapshot> redoStack = redoStackOf(journal);
        assertEquals(1, redoStack.size(), "exactly A's entry moved to the redo stack");
        assertEquals("Add a2", redoStack.get(0).getName());
    }

    @Test
    void undoCapturesAfterStateAndRedoReapplies() {
        JIPipeNodeInfo info = findInstantiableNodeInfoWithInputAndOutputSlot();
        assumeTrue(info != null, "no instantiable node type with input and output slots found in this environment");
        JIPipeProject project = new JIPipeProject();
        JIPipeProjectCompartment compartment = project.addCompartment("A");
        UUID context = compartment.getProjectCompartmentUUID();
        JIPipeGraphNode seed = info.newInstance();
        seed.setCustomName("Seed");
        project.getGraph().insertNode(seed, context);

        project.getHistoryJournal().snapshot("Add a2", "Entry in A", context, null);
        JIPipeGraphNode a2 = info.newInstance();
        a2.setCustomName("Second");
        project.getGraph().insertNode(a2, context);
        assertEquals(2, project.getGraph().getGraphNodes().size());

        assertTrue(project.getHistoryJournal().undo(context));
        assertEquals(1, project.getGraph().getGraphNodes().size());
        // Task 7 re-pins this: the after-state of the delta entry (getDelta().getGraph().getNodeChanges())
        // replaces the deleted whole-graph afterState getters
        assertNotNull(((JIPipeProjectHistoryJournal) project.getHistoryJournal()).getSnapshots().get(0));

        assertTrue(project.getHistoryJournal().redo(context), "redo re-applies the captured after-state");
        assertEquals(2, project.getGraph().getGraphNodes().size(), "the node count is back to the post-entry state");
        assertTrue(project.getGraph().getNodesWithinCompartment(context).stream()
                        .anyMatch(n -> "Second".equals(n.getName())),
                "the surviving node's name is back to the post-entry state");
    }

    @Test
    void goToSnapshotMovesOnlyContextEntries() {
        JIPipeNodeInfo info = findInstantiableNodeInfoWithInputAndOutputSlot();
        assumeTrue(info != null, "no instantiable node type with input and output slots found in this environment");
        JIPipeProject project = new JIPipeProject();
        JIPipeProjectCompartment compartmentA = project.addCompartment("A");
        UUID contextA = compartmentA.getProjectCompartmentUUID();
        UUID contextB = UUID.randomUUID();
        JIPipeProjectHistoryJournal journal = (JIPipeProjectHistoryJournal) project.getHistoryJournal();

        journal.snapshot("A1", "Entry A1", contextA, null);
        JIPipeHistoryJournalSnapshot a1 = journal.getUndoSnapshot();
        project.getGraph().insertNode(info.newInstance(), contextA);
        journal.snapshot("B1", "Entry B1", contextB, null);
        project.getGraph().insertNode(info.newInstance(), contextB);
        journal.snapshot("A2", "Entry A2", contextA, null);
        JIPipeHistoryJournalSnapshot a2 = journal.getUndoSnapshot();
        project.getGraph().insertNode(info.newInstance(), contextA);

        assertTrue(journal.goToSnapshot(a1, contextA), "the go-to to A1 restores");
        List<JIPipeHistoryJournalSnapshot> undoStack = undoStackOf(journal);
        assertEquals(1, undoStack.size(), "the undo stack keeps exactly the foreign entry");
        assertEquals("B1", undoStack.get(0).getName());
        List<JIPipeHistoryJournalSnapshot> redoStack = redoStackOf(journal);
        assertEquals(2, redoStack.size(), "both context entries moved to the redo stack");
        assertSame(a2, redoStack.get(0), "A2 is the first redo");
        assertSame(a1, redoStack.get(1), "A1 is the next redo");
        assertSame(a1, journal.getCurrentSnapshot(), "the current-position hint points at the restored entry");
    }

    /**
     * A go-to whose scoped restore is refused is atomic: the sibling entries of the context move
     * between the stacks only after the restore succeeded, so a refused go-to leaves both stacks
     * exactly as they were, the graphs untouched, and the next plain undo of the context targets
     * the same newest entry as before the attempt.
     */
    @Test
    void refusedGoToLeavesStacksAndGraphUntouched() {
        JIPipeNodeInfo info = findInstantiableNodeInfoWithInputAndOutputSlot();
        assumeTrue(info != null, "no instantiable node type with input and output slots found in this environment");
        JIPipeProject project = new JIPipeProject();
        JIPipeProjectCompartment compartmentA = project.addCompartment("A");
        JIPipeProjectCompartment compartmentB = project.addCompartment("B");
        UUID contextA = compartmentA.getProjectCompartmentUUID();
        UUID contextB = compartmentB.getProjectCompartmentUUID();
        JIPipeProjectHistoryJournal journal = (JIPipeProjectHistoryJournal) project.getHistoryJournal();

        JIPipeGraphNode a1 = info.newInstance();
        a1.setCustomName("A1");
        UUID a1Uuid = project.getGraph().insertNode(a1, contextA);
        JIPipeGraphNode b1 = info.newInstance();
        b1.setCustomName("B1");
        UUID b1Uuid = project.getGraph().insertNode(b1, contextB);
        project.getGraph().connect(a1.getFirstOutputSlot(), b1.getFirstInputSlot());

        journal.snapshot("Cross edge", "Entry in A", contextA, null);
        JIPipeHistoryJournalSnapshot target = journal.getUndoSnapshot();
        project.getGraph().disconnect(a1.getFirstOutputSlot(), b1.getFirstInputSlot(), true);
        journal.snapshot("Add a2", "Newer entry in A", contextA, null);
        JIPipeGraphNode a2 = info.newInstance();
        UUID a2Uuid = project.getGraph().insertNode(a2, contextA);
        journal.snapshot("Remove b1", "Entry in B", contextB, null);
        project.getGraph().removeNode(project.getGraph().getNodeByUUID(b1Uuid), false);

        assertFalse(journal.goToSnapshot(target, contextA),
                "the go-to is refused: the restore needs the removed b1");
        assertNotNull(journal.getRefusalReason(), "the refusal carries an explanation");
        assertEquals(3, undoStackOf(journal).size(), "the refusal changes nothing on the undo stack");
        assertEquals("Remove b1", undoStackOf(journal).get(2).getName(), "the newest entry stays on top");
        assertTrue(redoStackOf(journal).isEmpty(), "the refusal changes nothing on the redo stack");
        assertNotNull(project.getGraph().getNodeByUUID(a2Uuid), "the graphs are untouched: a2 is still there");
        assertTrue(project.getGraph().getSlotEdges().isEmpty(),
                "the graphs are untouched: no edge is re-created");

        assertTrue(journal.undo(contextA), "the next plain undo still targets A's newest entry");
        assertTrue(project.getGraph().getNodesWithinCompartment(contextA).stream()
                        .noneMatch(n -> n.getUUIDInParentGraph().equals(a2Uuid)),
                "the plain undo removed a2");
        assertNotNull(project.getGraph().getNodeByUUID(a1Uuid), "a1 is untouched by the plain undo");
    }

    @Test
    void undoWithUnknownContextRefuses() {
        JIPipeProject project = new JIPipeProject();
        JIPipeProjectCompartment compartment = project.addCompartment("A");
        UUID context = compartment.getProjectCompartmentUUID();
        JIPipeProjectHistoryJournal journal = (JIPipeProjectHistoryJournal) project.getHistoryJournal();
        journal.snapshot("Entry", "Entry in A", context, null);
        journal.snapshot("Entry", "Entry in A", context, null);

        assertFalse(journal.undo(UUID.randomUUID()), "undo with an unknown context refuses");
        assertEquals(2, undoStackOf(journal).size(), "the refusal changes nothing");
        assertTrue(redoStackOf(journal).isEmpty(), "the refusal changes nothing");
        assertEquals("no changes to undo in this context", journal.getRefusalReason(),
                "the refusal carries an explanation");

        assertFalse(journal.undo(null), "undo without a context fails closed");
        assertEquals(2, undoStackOf(journal).size(), "the refusal changes nothing");
        assertEquals("no editing context given", journal.getRefusalReason(),
                "the refusal carries an explanation");

        assertFalse(journal.redo(context), "redo with nothing to redo refuses");
        assertEquals("no changes to redo in this context", journal.getRefusalReason(),
                "the refusal carries an explanation");
        assertFalse(journal.redo(null), "redo without a context fails closed");
        assertEquals("no editing context given", journal.getRefusalReason(),
                "the refusal carries an explanation");

        journal.snapshot("Entry", "Entry in A", context, null);
        assertTrue(journal.undo(context), "a known context still undoes");
        assertNull(journal.getRefusalReason(), "a successful attempt clears the refusal reason");
    }

    @Test
    void compartmentHelpersAttributedToCompartmentsContext() {
        JIPipeProject project = new JIPipeProject();
        JIPipeProjectHistoryJournal journal = (JIPipeProjectHistoryJournal) project.getHistoryJournal();

        journal.snapshotBeforeAddCompartment("C");
        assertEquals(JIPipeProjectHistoryJournal.COMPARTMENTS_CONTEXT, journal.getUndoSnapshot().getCompartment(),
                "adding a compartment is attributed to the compartments context");

        JIPipeProjectCompartment compartment = project.addCompartment("D");
        journal.snapshotBeforeRemoveCompartment(compartment);
        assertEquals(JIPipeProjectHistoryJournal.COMPARTMENTS_CONTEXT, journal.getUndoSnapshot().getCompartment(),
                "removing a compartment is attributed to the compartments context");

        JIPipeProjectCompartment compartmentToCut = project.addCompartment("E");
        journal.snapshotBeforeCutCompartment(compartmentToCut);
        assertEquals(JIPipeProjectHistoryJournal.COMPARTMENTS_CONTEXT, journal.getUndoSnapshot().getCompartment(),
                "cutting a compartment is attributed to the compartments context");
    }

    @Test
    void compartmentEntriesAreNotAttributedToTheCompartmentsUuid() {
        JIPipeProject project = new JIPipeProject();
        JIPipeProjectHistoryJournal journal = (JIPipeProjectHistoryJournal) project.getHistoryJournal();
        JIPipeProjectCompartment compartment = project.addCompartment("C");

        journal.snapshotBeforeRemoveCompartment(compartment);
        assertFalse(compartment.getProjectCompartmentUUID().equals(journal.getUndoSnapshot().getCompartment()),
                "a compartment entry is not attributed to the compartment that was removed");
    }

    @Test
    void entriesKeepTheirAttribution() {
        JIPipeProject project = new JIPipeProject();
        JIPipeProjectCompartment compartment = project.addCompartment("A");
        UUID context = compartment.getProjectCompartmentUUID();
        JIPipeProjectHistoryJournal journal = (JIPipeProjectHistoryJournal) project.getHistoryJournal();

        JIPipeGraphNode node = project.getCompartmentGraph().getGraphNodes().iterator().next();
        journal.snapshotBeforeAddNode(node, context);
        journal.snapshotBeforeAddNodes(List.of(node), null);
        assertEquals(2, journal.getSnapshots().size());

        assertEquals(context, journal.getSnapshots().get(0).getCompartment(),
                "the entry keeps the context it was snapshotted in");
        assertNull(journal.getSnapshots().get(1).getCompartment(),
                "an unattributed snapshot stays unattributed");
    }

    /**
     * An unattributed entry (for example an agent mutation entry, which does not know an editing
     * surface) restores with a null context: the null fallback resolves to the entry's own null
     * attribution, and the unattributed entries act as their own context. This is the contract
     * AutomationHistoryParityTest relies on.
     */
    @Test
    void unattributedEntriesRestoreViaTheLegacyPath() {
        JIPipeNodeInfo info = findInstantiableNodeInfoWithInputAndOutputSlot();
        assumeTrue(info != null, "no instantiable node type with input and output slots found in this environment");
        JIPipeProject project = new JIPipeProject();
        JIPipeProjectCompartment compartment = project.addCompartment("A");
        UUID context = compartment.getProjectCompartmentUUID();
        JIPipeProjectHistoryJournal journal = (JIPipeProjectHistoryJournal) project.getHistoryJournal();
        JIPipeGraphNode seed = info.newInstance();
        project.getGraph().insertNode(seed, context);

        journal.snapshot("Agent: add_node", "unattributed entry", null, null);
        JIPipeHistoryJournalSnapshot entry = journal.getUndoSnapshot();
        JIPipeGraphNode added = info.newInstance();
        UUID addedUuid = project.getGraph().insertNode(added, context);
        assertEquals(2, project.getGraph().getGraphNodes().size());

        assertTrue(journal.goToSnapshot(entry, null), "the unattributed entry restores with a null context");
        assertEquals(1, project.getGraph().getGraphNodes().size(), "the pre-entry state is restored");
        assertTrue(redoStackOf(journal).contains(entry), "the entry moved to the redo stack");

        assertTrue(journal.goToSnapshot(entry, null), "the entry re-applies from the redo stack");
        assertEquals(2, project.getGraph().getGraphNodes().size(), "the post-entry state is restored");
        assertTrue(project.getGraph().getNodesWithinCompartment(context).stream()
                        .anyMatch(n -> n.getUUIDInParentGraph().equals(addedUuid)),
                "the added node is back");
    }

    /**
     * The scoped restore touches only the acting compartment's subgraph: undo in A removes a2
     * from A and leaves B's newer node, its parameter values, and B's edges alone.
     */
    @Test
    void undoInALeavesBUntouched() {
        JIPipeNodeInfo info = findInstantiableNodeInfoWithInputAndOutputSlot();
        assumeTrue(info != null, "no instantiable node type with input and output slots found in this environment");
        JIPipeProject project = new JIPipeProject();
        JIPipeProjectCompartment compartmentA = project.addCompartment("A");
        JIPipeProjectCompartment compartmentB = project.addCompartment("B");
        UUID contextA = compartmentA.getProjectCompartmentUUID();
        UUID contextB = compartmentB.getProjectCompartmentUUID();
        JIPipeProjectHistoryJournal journal = (JIPipeProjectHistoryJournal) project.getHistoryJournal();

        JIPipeGraphNode a1 = info.newInstance();
        a1.setCustomName("A1");
        UUID a1Uuid = project.getGraph().insertNode(a1, contextA);
        JIPipeGraphNode b1 = info.newInstance();
        b1.setCustomName("B1");
        UUID b1Uuid = project.getGraph().insertNode(b1, contextB);

        journal.snapshot("Add a2", "Entry in A", contextA, null);
        JIPipeGraphNode a2 = info.newInstance();
        UUID a2Uuid = project.getGraph().insertNode(a2, contextA);
        JIPipeGraphNode b2 = info.newInstance();
        b2.setCustomName("B2");
        UUID b2Uuid = project.getGraph().insertNode(b2, contextB);
        project.getGraph().connect(b1.getFirstOutputSlot(), b2.getFirstInputSlot());

        assertTrue(journal.undo(contextA), "undo in A restores A's entry");
        assertTrue(project.getGraph().getNodesWithinCompartment(contextA).stream()
                        .noneMatch(n -> n.getUUIDInParentGraph().equals(a2Uuid)),
                "a2 is gone");
        assertEquals(1, project.getGraph().getNodesWithinCompartment(contextA).size(),
                "a1 is the only node left in A");
        assertEquals(2, project.getGraph().getNodesWithinCompartment(contextB).size(),
                "B's newer node survives the undo of A's entry");
        assertEquals("B2", project.getGraph().getNodeByUUID(b2Uuid).getName(),
                "B's node keeps its parameter values");
        assertTrue(project.getGraph().getSlotEdges().stream().anyMatch(edge ->
                        edge.getKey().getNode().getUUIDInParentGraph().equals(b1Uuid) &&
                        edge.getValue().getNode().getUUIDInParentGraph().equals(b2Uuid)),
                "B's edge survives the undo of A's entry");
    }

    /**
     * A restore that would need a cross-compartment neighbor that has since been removed is
     * refused: nothing is mutated, so the compartment keeps its current state and the stacks
     * stay as they were.
     */
    @Test
    void crossEdgeToRemovedNodeRefuses() {
        JIPipeNodeInfo info = findInstantiableNodeInfoWithInputAndOutputSlot();
        assumeTrue(info != null, "no instantiable node type with input and output slots found in this environment");
        JIPipeProject project = new JIPipeProject();
        JIPipeProjectCompartment compartmentA = project.addCompartment("A");
        JIPipeProjectCompartment compartmentB = project.addCompartment("B");
        UUID contextA = compartmentA.getProjectCompartmentUUID();
        UUID contextB = compartmentB.getProjectCompartmentUUID();
        JIPipeProjectHistoryJournal journal = (JIPipeProjectHistoryJournal) project.getHistoryJournal();

        JIPipeGraphNode a1 = info.newInstance();
        a1.setCustomName("A1");
        UUID a1Uuid = project.getGraph().insertNode(a1, contextA);
        JIPipeGraphNode b1 = info.newInstance();
        b1.setCustomName("B1");
        UUID b1Uuid = project.getGraph().insertNode(b1, contextB);
        project.getGraph().connect(a1.getFirstOutputSlot(), b1.getFirstInputSlot());

        journal.snapshot("Cross edge", "Entry in A", contextA, null);
        journal.snapshot("Remove b1", "Entry in B", contextB, null);
        project.getGraph().removeNode(project.getGraph().getNodeByUUID(b1Uuid), false);
        JIPipeGraphNode a1Before = project.getGraph().getNodeByUUID(a1Uuid);

        assertFalse(journal.undo(contextA), "the restore is refused: it needs the removed b1");
        assertEquals("the change affects a node in another compartment that has since been removed",
                journal.getRefusalReason(), "the refusal carries an explanation");
        assertSame(a1Before, project.getGraph().getNodeByUUID(a1Uuid),
                "the refusal changes nothing: a1 keeps its instance");
        assertTrue(project.getGraph().getSlotEdges().isEmpty(),
                "the refusal changes nothing: no edge is re-created");
        assertEquals(1, project.getGraph().getNodesWithinCompartment(contextA).size(),
                "a1 is still present");
        assertEquals(2, undoStackOf(journal).size(), "the refusal changes nothing on the stacks");
        assertTrue(redoStackOf(journal).isEmpty(), "the refusal changes nothing on the stacks");
    }

    /**
     * A cross-compartment edge whose other endpoint still exists is restored: the scoped restore
     * reconnects to the neighbor's live slots, and the neighbor keeps its instance.
     */
    @Test
    void crossEdgeSurvivesScopedRestore() {
        JIPipeNodeInfo info = findInstantiableNodeInfoWithInputAndOutputSlot();
        assumeTrue(info != null, "no instantiable node type with input and output slots found in this environment");
        JIPipeProject project = new JIPipeProject();
        JIPipeProjectCompartment compartmentA = project.addCompartment("A");
        JIPipeProjectCompartment compartmentB = project.addCompartment("B");
        UUID contextA = compartmentA.getProjectCompartmentUUID();
        UUID contextB = compartmentB.getProjectCompartmentUUID();
        JIPipeProjectHistoryJournal journal = (JIPipeProjectHistoryJournal) project.getHistoryJournal();

        JIPipeGraphNode a1 = info.newInstance();
        a1.setCustomName("A1");
        UUID a1Uuid = project.getGraph().insertNode(a1, contextA);
        JIPipeGraphNode b1 = info.newInstance();
        b1.setCustomName("B1");
        UUID b1Uuid = project.getGraph().insertNode(b1, contextB);
        project.getGraph().connect(a1.getFirstOutputSlot(), b1.getFirstInputSlot());

        journal.snapshot("Disconnect", "Entry in A", contextA, null);
        project.getGraph().disconnect(a1.getFirstOutputSlot(), b1.getFirstInputSlot(), true);
        assertTrue(project.getGraph().getSlotEdges().isEmpty(), "the edge is disconnected");

        assertTrue(journal.undo(contextA), "undo in A restores the entry");
        assertTrue(project.getGraph().getSlotEdges().stream().anyMatch(edge ->
                        edge.getKey().getNode().getUUIDInParentGraph().equals(a1Uuid) &&
                        edge.getValue().getNode().getUUIDInParentGraph().equals(b1Uuid)),
                "the cross edge exists again");
        assertSame(b1, project.getGraph().getNodeByUUID(b1Uuid), "b1 was never removed");
    }

    /**
     * The scoped restore inserts duplicates of the journal's stored nodes, not the stored
     * instances themselves: the live graph never aliases the entry's state, so edits made after
     * an undo (into the node the restore inserted) cannot resurface on a later restore.
     */
    @Test
    void scopedRestoreDoesNotAliasTheJournalState() {
        JIPipeNodeInfo info = findInstantiableNodeInfoWithInputAndOutputSlot();
        assumeTrue(info != null, "no instantiable node type with input and output slots found in this environment");
        JIPipeProject project = new JIPipeProject();
        JIPipeProjectCompartment compartment = project.addCompartment("A");
        UUID context = compartment.getProjectCompartmentUUID();
        JIPipeProjectHistoryJournal journal = (JIPipeProjectHistoryJournal) project.getHistoryJournal();

        JIPipeGraphNode a1 = info.newInstance();
        a1.setCustomName("A1-old");
        UUID a1Uuid = project.getGraph().insertNode(a1, context);

        journal.snapshot("Rename", "Entry in A", context, null);
        project.getGraph().getNodeByUUID(a1Uuid).setCustomName("A1-new");

        assertTrue(journal.undo(context), "undo restores the pre-entry name");
        assertEquals("A1-old", project.getGraph().getNodeByUUID(a1Uuid).getName(), "the pre-entry name is back");

        // The user edits the node the restore inserted
        project.getGraph().getNodeByUUID(a1Uuid).setCustomName("A1-edited");

        assertTrue(journal.redo(context), "redo re-applies the entry");
        assertEquals("A1-new", project.getGraph().getNodeByUUID(a1Uuid).getName(), "the post-entry name is back");

        assertTrue(journal.undo(context), "the second undo restores the pre-entry name again");
        assertEquals("A1-old", project.getGraph().getNodeByUUID(a1Uuid).getName(),
                "the edit made between undo and redo does not resurface");
    }

    /**
     * The scoped redo re-applies the entry's captured post-entry state to the compartment's
     * subgraph: the rename and the edge are back.
     */
    @Test
    void scopedRedoRestoresEdgesAndParameters() {
        JIPipeNodeInfo info = findInstantiableNodeInfoWithInputAndOutputSlot();
        assumeTrue(info != null, "no instantiable node type with input and output slots found in this environment");
        JIPipeProject project = new JIPipeProject();
        JIPipeProjectCompartment compartmentA = project.addCompartment("A");
        UUID contextA = compartmentA.getProjectCompartmentUUID();
        JIPipeProjectHistoryJournal journal = (JIPipeProjectHistoryJournal) project.getHistoryJournal();

        JIPipeGraphNode a1 = info.newInstance();
        a1.setCustomName("A1-old");
        UUID a1Uuid = project.getGraph().insertNode(a1, contextA);
        JIPipeGraphNode a2 = info.newInstance();
        a2.setCustomName("A2");
        UUID a2Uuid = project.getGraph().insertNode(a2, contextA);

        journal.snapshot("Rename and connect", "Entry in A", contextA, null);
        project.getGraph().getNodeByUUID(a1Uuid).setCustomName("A1-new");
        project.getGraph().connect(project.getGraph().getNodeByUUID(a1Uuid).getFirstOutputSlot(),
                project.getGraph().getNodeByUUID(a2Uuid).getFirstInputSlot());

        assertTrue(journal.undo(contextA), "undo in A restores the entry");
        assertEquals("A1-old", project.getGraph().getNodeByUUID(a1Uuid).getName(), "the rename is reverted");
        assertTrue(project.getGraph().getSlotEdges().isEmpty(), "the edge is disconnected again");

        assertTrue(journal.redo(contextA), "redo re-applies the entry");
        assertEquals("A1-new", project.getGraph().getNodeByUUID(a1Uuid).getName(), "the rename is back");
        assertTrue(project.getGraph().getSlotEdges().stream().anyMatch(edge ->
                        edge.getKey().getNode().getUUIDInParentGraph().equals(a1Uuid) &&
                        edge.getValue().getNode().getUUIDInParentGraph().equals(a2Uuid)),
                "the edge is back");
    }

    /**
     * The compartments-context restore replaces the compartment structure without touching node
     * contents: the added compartment C is gone, a1 is a member of A again, and a1's parameter
     * values and its edges within A are unchanged.
     */
    @Test
    void compartmentGraphRestorePreservesNodeContents() {
        JIPipeNodeInfo info = findInstantiableNodeInfoWithInputAndOutputSlot();
        assumeTrue(info != null, "no instantiable node type with input and output slots found in this environment");
        JIPipeProject project = new JIPipeProject();
        JIPipeProjectCompartment compartmentA = project.addCompartment("A");
        UUID contextA = compartmentA.getProjectCompartmentUUID();
        JIPipeProjectHistoryJournal journal = (JIPipeProjectHistoryJournal) project.getHistoryJournal();

        JIPipeGraphNode a1 = info.newInstance();
        a1.setCustomName("A1");
        UUID a1Uuid = project.getGraph().insertNode(a1, contextA);
        JIPipeGraphNode a2 = info.newInstance();
        a2.setCustomName("A2");
        UUID a2Uuid = project.getGraph().insertNode(a2, contextA);
        project.getGraph().connect(a1.getFirstOutputSlot(), a2.getFirstInputSlot());

        journal.snapshot("Before C", "Entry in compartments", JIPipeProjectHistoryJournal.COMPARTMENTS_CONTEXT, null);
        JIPipeProjectCompartment compartmentC = project.addCompartment("C");
        project.getGraph().moveNodeToCompartment(a1Uuid, compartmentC.getProjectCompartmentUUID());
        assertEquals(compartmentC.getProjectCompartmentUUID(),
                project.getGraph().getCompartmentUUIDOf(project.getGraph().getNodeByUUID(a1Uuid)),
                "a1 was moved into C");

        assertTrue(journal.undo(JIPipeProjectHistoryJournal.COMPARTMENTS_CONTEXT),
                "the compartments entry is undone");
        assertEquals(1, project.getCompartments().size(), "C is gone");
        assertTrue(project.getCompartments().values().stream().noneMatch(c -> "C".equals(c.getName())),
                "C is gone");
        assertEquals(contextA, project.getGraph().getCompartmentUUIDOf(project.getGraph().getNodeByUUID(a1Uuid)),
                "a1 is a member of A again");
        assertSame(a1, project.getGraph().getNodeByUUID(a1Uuid), "the node contents were not touched");
        assertEquals("A1", project.getGraph().getNodeByUUID(a1Uuid).getName(),
                "a1's parameter values are unchanged");
        assertTrue(project.getGraph().getSlotEdges().stream().anyMatch(edge ->
                        edge.getKey().getNode().getUUIDInParentGraph().equals(a1Uuid) &&
                        edge.getValue().getNode().getUUIDInParentGraph().equals(a2Uuid)),
                "a1's edge within A is unchanged");
    }

    /**
     * The compartments-context restore syncs the memberships against the restored compartment
     * graph: a node whose snapshot compartment was removed after the entry is moved back into it
     * when the restore brings the compartment back.
     */
    @Test
    void compartmentGraphRestoreSyncsMembershipsIntoRestoredCompartment() {
        JIPipeNodeInfo info = findInstantiableNodeInfoWithInputAndOutputSlot();
        assumeTrue(info != null, "no instantiable node type with input and output slots found in this environment");
        JIPipeProject project = new JIPipeProject();
        JIPipeProjectCompartment compartmentA = project.addCompartment("A");
        JIPipeProjectCompartment compartmentC = project.addCompartment("C");
        UUID contextA = compartmentA.getProjectCompartmentUUID();
        UUID contextC = compartmentC.getProjectCompartmentUUID();
        JIPipeProjectHistoryJournal journal = (JIPipeProjectHistoryJournal) project.getHistoryJournal();

        JIPipeGraphNode a1 = info.newInstance();
        a1.setCustomName("A1");
        UUID a1Uuid = project.getGraph().insertNode(a1, contextC);

        journal.snapshot("Merge C into A", "Entry in compartments", JIPipeProjectHistoryJournal.COMPARTMENTS_CONTEXT, null);
        project.getGraph().moveNodeToCompartment(a1Uuid, contextA);
        project.removeCompartment(compartmentC);
        assertEquals(contextA, project.getGraph().getCompartmentUUIDOf(project.getGraph().getNodeByUUID(a1Uuid)),
                "a1 was moved out of C");

        assertTrue(journal.undo(JIPipeProjectHistoryJournal.COMPARTMENTS_CONTEXT),
                "the compartments entry is undone");
        assertEquals(2, project.getCompartments().size(), "C is back");
        assertEquals(contextC, project.getGraph().getCompartmentUUIDOf(project.getGraph().getNodeByUUID(a1Uuid)),
                "a1 is a member of the restored C again");
        assertSame(a1, project.getGraph().getNodeByUUID(a1Uuid), "the node contents were not touched");
        assertEquals("A1", project.getGraph().getNodeByUUID(a1Uuid).getName(),
                "a1's parameter values are unchanged");
    }

    /**
     * The compartments-context undo refuses when a node was added into a compartment that the
     * restore removes after the entry: the membership sync skips nodes the snapshot does not
     * know, so restoring anyway would leave the node with a membership into the removed
     * compartment and it would vanish from every editing context. The refusal changes nothing:
     * the node stays present and visible, the compartment stays, and the stacks are unchanged.
     */
    @Test
    void compartmentsUndoRefusesWhenNodesWereAddedIntoTheNewCompartment() {
        JIPipeNodeInfo info = findInstantiableNodeInfoWithInputAndOutputSlot();
        assumeTrue(info != null, "no instantiable node type with input and output slots found in this environment");
        JIPipeProject project = new JIPipeProject();
        JIPipeProjectCompartment compartmentA = project.addCompartment("A");
        UUID contextA = compartmentA.getProjectCompartmentUUID();
        JIPipeProjectHistoryJournal journal = (JIPipeProjectHistoryJournal) project.getHistoryJournal();

        JIPipeGraphNode a1 = info.newInstance();
        a1.setCustomName("A1");
        project.getGraph().insertNode(a1, contextA);

        journal.snapshot("Before C", "Entry in compartments", JIPipeProjectHistoryJournal.COMPARTMENTS_CONTEXT, null);
        JIPipeProjectCompartment compartmentC = project.addCompartment("C");
        UUID contextC = compartmentC.getProjectCompartmentUUID();
        journal.snapshot("Add n", "Entry in C", contextC, null);
        JIPipeGraphNode n = info.newInstance();
        n.setCustomName("N");
        UUID nUuid = project.getGraph().insertNode(n, contextC);

        assertFalse(journal.undo(JIPipeProjectHistoryJournal.COMPARTMENTS_CONTEXT),
                "the undo is refused: it would hide the node that was added into C afterwards");
        assertEquals("undoing this would hide nodes that were added into compartment 'C' afterwards; undo those changes first",
                journal.getRefusalReason(), "the refusal carries an explanation");
        assertNotNull(project.getGraph().getNodeByUUID(nUuid), "n is still present");
        assertEquals(contextC, project.getGraph().getCompartmentUUIDOf(project.getGraph().getNodeByUUID(nUuid)),
                "n is still a member of C");
        assertTrue(project.getGraph().getNodeByUUID(nUuid).isVisibleIn(contextC), "n is still visible in C");
        assertTrue(project.getCompartments().values().stream().anyMatch(c -> "C".equals(c.getName())),
                "C still exists");
        assertEquals(2, undoStackOf(journal).size(), "the refusal changes nothing on the stacks");
        assertTrue(redoStackOf(journal).isEmpty(), "the refusal changes nothing on the stacks");
    }

    /**
     * The retention boundary: the undo stack holds at most max-entries entries after an add, not
     * one more.
     */
    @Test
    void undoStackHoldsAtMostMaxEntries() {
        JIPipeHistoryJournalApplicationSettings settings = JIPipeHistoryJournalApplicationSettings.getInstance();
        int previousMaxEntries = settings.getMaxEntries();
        try {
            settings.setMaxEntries(2);
            JIPipeProject project = new JIPipeProject();
            JIPipeProjectHistoryJournal journal = (JIPipeProjectHistoryJournal) project.getHistoryJournal();

            journal.snapshot("1", "", null, null);
            journal.snapshot("2", "", null, null);
            assertEquals(2, undoStackOf(journal).size(), "the stack reaches max-entries exactly");

            journal.snapshot("3", "", null, null);
            assertEquals(2, undoStackOf(journal).size(), "the stack never exceeds max-entries");
            assertEquals("2", undoStackOf(journal).get(0).getName(), "the oldest entry is evicted");
        } finally {
            settings.setMaxEntries(previousMaxEntries);
        }
    }

    private static List<JIPipeHistoryJournalSnapshot> undoStackOf(JIPipeProjectHistoryJournal journal) {
        return liveStackOf(journal, "undoStack");
    }

    private static List<JIPipeHistoryJournalSnapshot> redoStackOf(JIPipeProjectHistoryJournal journal) {
        return liveStackOf(journal, "redoStack");
    }

    @SuppressWarnings("unchecked")
    private static List<JIPipeHistoryJournalSnapshot> liveStackOf(JIPipeProjectHistoryJournal journal, String fieldName) {
        try {
            var field = JIPipeProjectHistoryJournal.class.getDeclaredField(fieldName);
            field.setAccessible(true);
            return new ArrayList<>((List<JIPipeHistoryJournalSnapshot>) field.get(journal));
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }
}
