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
import org.hkijena.jipipe.api.history.diff.JIPipeGraphElementChange;
import org.hkijena.jipipe.api.nodes.JIPipeGraphNode;
import org.hkijena.jipipe.api.nodes.JIPipeNodeInfo;
import org.hkijena.jipipe.api.project.JIPipeProject;
import org.hkijena.jipipe.plugins.settings.application.JIPipeHistoryJournalApplicationSettings;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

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
 * Re-pinned on the state-diff semantics of wave C1 in Task 7: the journal is observed through
 * its public API only (the reflection into the stacks is gone), and one test changes semantics
 * deliberately (cross-listing restores instead of refusing: a change that dropped a
 * cross-compartment edge is visible and undoable in both compartments). The three go-to tests
 * stay disabled until Task 8 rewires the restore body.
 */
public class JIPipeProjectHistoryJournalScopingTest {

    /**
     * The most recently opened journal entry. Under the lazy-close model of wave C1 a snapshot
     * call opens a PENDING entry, and the context-less {@code getUndoSnapshot()} hint skips
     * pending entries (a pinned Task-6 behavior), so the just-opened entry is retrieved from
     * the creation-ordered {@code getSnapshots()} list instead (it is the last element).
     */
    private static JIPipeHistoryJournalSnapshot newestEntry(JIPipeProjectHistoryJournal journal) {
        List<JIPipeHistoryJournalSnapshot> snapshots = journal.getSnapshots();
        return snapshots.get(snapshots.size() - 1);
    }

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
     * The undo walk is per-context: undo in A reverts A's newest entry and moves it to the
     * redo side of A's stack, while B's entries (including its newer one) stay on B's undo
     * side. The redo side is observable through the public API: a following undo in A refuses
     * (its undo stack is empty), and redo in A restores the entry.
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
        assertTrue(journal.getSnapshots().stream().anyMatch(s -> "Add a2".equals(s.getName())
                        && s instanceof JIPipeHistoryEntry && ((JIPipeHistoryEntry) s).isUndone()),
                "the undone entry stays visible in the journal, now on the redo side");
        assertFalse(journal.undo(contextA), "A's undo stack is empty after the undo");
        assertEquals("no changes to undo in this context", journal.getRefusalReason());
        assertTrue(journal.redo(contextA), "redo in A re-applies the entry from the redo side");
        assertTrue(project.getGraph().getNodesWithinCompartment(contextA).stream()
                        .anyMatch(n -> n.getUUIDInParentGraph().equals(a2Uuid)),
                "a2 is back after the redo");
        assertTrue(journal.getSnapshots().stream().anyMatch(s -> "Add a2".equals(s.getName())
                        && s instanceof JIPipeHistoryEntry && !((JIPipeHistoryEntry) s).isUndone()),
                "the entry is back on the undo side after the redo");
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
        UUID a2Uuid = project.getGraph().insertNode(a2, context);
        assertEquals(2, project.getGraph().getGraphNodes().size());

        assertTrue(project.getHistoryJournal().undo(context));
        assertEquals(1, project.getGraph().getGraphNodes().size());
        JIPipeProjectHistoryJournal journal = (JIPipeProjectHistoryJournal) project.getHistoryJournal();
        JIPipeHistoryEntry entry = (JIPipeHistoryEntry) journal.getSnapshots().get(0);
        assertFalse(entry.isPending(), "the entry was closed by the undo");
        assertNotNull(entry.getDelta(), "the undone entry holds its delta");
        assertFalse(entry.getDelta().isEmpty(), "the delta is non-empty");
        assertEquals(1, entry.getDelta().getGraph().getNodeChanges().size(),
                "the delta holds exactly the added node");
        JIPipeGraphElementChange change = entry.getDelta().getGraph().getNodeChanges().get(0);
        assertEquals(JIPipeGraphElementChange.Type.Added, change.getType());
        assertEquals(a2Uuid.toString(), change.getKey(), "the change is keyed by the node UUID");

        assertTrue(project.getHistoryJournal().redo(context), "redo re-applies the captured after-state");
        assertEquals(2, project.getGraph().getGraphNodes().size(), "the node count is back to the post-entry state");
        assertTrue(project.getGraph().getNodesWithinCompartment(context).stream()
                        .anyMatch(n -> "Second".equals(n.getName())),
                "the surviving node's name is back to the post-entry state");
    }

    /**
     * Restore to an older entry (the attributed path, undo direction): the acting context's
     * mutations above the target revert as one bulk chain, the foreign compartment's entry is
     * untouched, a new "Restore to 'A1'" entry records the pre-restore state on the acting
     * context, and the current-position hint points at the restored entry. Redoing the restore
     * entry (the acting context's only redo-side entry) returns the pre-restore state: all
     * three nodes back.
     */
    @Test
    void restoreToOlderEntryJumpsAndRecordsThePreRestoreState() {
        JIPipeNodeInfo info = findInstantiableNodeInfoWithInputAndOutputSlot();
        assumeTrue(info != null, "no instantiable node type with input and output slots found in this environment");
        JIPipeProject project = new JIPipeProject();
        JIPipeProjectCompartment compartmentA = project.addCompartment("A");
        JIPipeProjectCompartment compartmentB = project.addCompartment("B");
        UUID contextA = compartmentA.getProjectCompartmentUUID();
        UUID contextB = compartmentB.getProjectCompartmentUUID();
        JIPipeProjectHistoryJournal journal = (JIPipeProjectHistoryJournal) project.getHistoryJournal();

        journal.snapshot("A1", "Entry A1", contextA, null);
        JIPipeHistoryJournalSnapshot a1 = newestEntry(journal);
        project.getGraph().insertNode(info.newInstance(), contextA);
        journal.snapshot("B1", "Entry B1", contextB, null);
        project.getGraph().insertNode(info.newInstance(), contextB);
        journal.snapshot("A2", "Entry A2", contextA, null);
        JIPipeHistoryJournalSnapshot a2 = newestEntry(journal);
        project.getGraph().insertNode(info.newInstance(), contextA);

        assertTrue(journal.goToSnapshot(a1, contextA), "the restore to A1 succeeds");
        assertNull(journal.getRefusalReason(), "the successful restore leaves no refusal reason");
        // The B1 mutation survives (foreign entries untouched), the A-mutations are reverted
        assertEquals(1, project.getGraph().getNodesWithinCompartment(contextB).size(),
                "B's mutation survives the restore in A");
        assertTrue(project.getGraph().getNodesWithinCompartment(contextA).isEmpty(),
                "the A-mutations are reverted");
        // The restore entry is recorded, attributed to contextA, and the target is current
        JIPipeHistoryEntry restoreEntry = (JIPipeHistoryEntry) newestEntry(journal);
        assertEquals("Restore to 'A1'", restoreEntry.getName(), "the restore entry is recorded");
        assertEquals("Restored the state of entry 'A1'", restoreEntry.getDescription(),
                "the restore entry describes the jump");
        assertEquals(contextA, restoreEntry.getCompartment(), "the restore entry is attributed to contextA");
        assertEquals(java.util.Set.of(contextA), restoreEntry.getMemberContexts(),
                "the members are computed uniformly (this restore delta touches A only)");
        assertSame(a1, journal.getCurrentSnapshot(), "the current-position hint points at the restored entry");
        // EVERY chain entry (the target included) is discarded for the acting context: the
        // single-context A entries leave the journal, the redo side holds exactly the restore
        // entry, and the undo side is empty (the target was A's oldest entry)
        assertTrue(journal.getSnapshots().stream().noneMatch(s -> s == a1),
                "the restored target is discarded for this context and leaves the journal");
        assertTrue(journal.getSnapshots().stream().noneMatch(s -> "A2".equals(s.getName())),
                "the jumped-over entry is discarded for this context");
        assertTrue(((JIPipeHistoryEntry) a1).isUndone(), "the target's inverse was applied");
        assertTrue(((JIPipeHistoryEntry) a2).isUndone(), "the jumped-over entry's inverse was applied");
        assertFalse(journal.undo(contextA), "the undo side is empty right after the restore");
        assertEquals("no changes to undo in this context", journal.getRefusalReason(),
                "the undo refusal carries an explanation");
        // The toggle: redo re-applies the restore entry's delta in one operation (the
        // pre-restore state, all three nodes back), undo inverts it (the restored state)
        assertTrue(journal.redo(contextA), "redo re-applies the restore entry's delta");
        assertEquals(2, project.getGraph().getNodesWithinCompartment(contextA).size(),
                "the pre-restore A-nodes are back");
        assertEquals(1, project.getGraph().getNodesWithinCompartment(contextB).size(),
                "B is untouched by the redo of the restore");
        assertTrue(journal.undo(contextA), "undo inverts the restore entry");
        assertTrue(project.getGraph().getNodesWithinCompartment(contextA).isEmpty(),
                "the restored state is back");
        assertFalse(journal.undo(contextA), "the undo side is empty again: the toggle never re-targets a jumped-over entry");
    }

    /**
     * A go-to is refused when the entry belongs to a different editing context, and the refusal
     * is atomic: the graphs are untouched, the stacks are untouched, and the next plain undo of
     * the context still targets the same newest entry as before the attempt. A restore-direction
     * go-to (the target is undone) forward-applies the chain and records the restore entry.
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

        journal.snapshot("Add a2", "Entry in A", contextA, null);
        JIPipeGraphNode a2 = info.newInstance();
        UUID a2Uuid = project.getGraph().insertNode(a2, contextA);
        journal.snapshot("Entry B", "Entry in B", contextB, null);
        JIPipeHistoryJournalSnapshot b1Entry = newestEntry(journal);
        project.getGraph().getNodeByUUID(b1Uuid).setCustomName("B1-renamed");

        // The attribution refusal: the entry belongs to a different editing context
        assertFalse(journal.goToSnapshot(b1Entry, contextA),
                "the go-to is refused: the entry belongs to a different editing context");
        assertEquals("the entry belongs to a different editing context", journal.getRefusalReason(),
                "the refusal carries an explanation");
        // The graphs are untouched (the setup state: a1, b1, and a2)
        assertEquals(3, project.getGraph().getGraphNodes().size(), "the graphs are untouched");
        assertEquals("B1-renamed", project.getGraph().getNodeByUUID(b1Uuid).getName(),
                "B's rename is untouched");
        assertNotNull(project.getGraph().getNodeByUUID(a2Uuid), "a2 is still there");
        assertEquals(1, project.getGraph().getSlotEdges().size(), "the edge is still there");
        // The stacks are untouched: the next plain undo still targets A's newest entry
        assertTrue(journal.undo(contextA), "the next plain undo still targets A's newest entry");
        assertTrue(project.getGraph().getNodesWithinCompartment(contextA).stream()
                        .noneMatch(n -> n.getUUIDInParentGraph().equals(a2Uuid)),
                "the plain undo removed a2 (the newest A entry)");
        assertNotNull(project.getGraph().getNodeByUUID(a1Uuid), "a1 is untouched by the plain undo");
        assertTrue(journal.redo(contextA), "the redo side of A is untouched by the refusal");

        // The restore direction: undo the entry, then restore to it (a redo-direction jump
        // forward-applies the chain and records the restore entry)
        assertTrue(journal.undo(contextA), "the A entry is undone");
        JIPipeHistoryEntry undoneEntry = (JIPipeHistoryEntry) journal.getSnapshots().stream()
                .filter(s -> "Add a2".equals(s.getName()) && s instanceof JIPipeHistoryEntry
                        && ((JIPipeHistoryEntry) s).isUndone())
                .findFirst().orElseThrow();
        int nodeCount = project.getGraph().getGraphNodes().size();

        assertTrue(journal.goToSnapshot(undoneEntry, contextA),
                "the restore-direction go-to forward-applies the chain");
        assertNull(journal.getRefusalReason(), "the successful restore leaves no refusal reason");
        assertFalse(undoneEntry.isUndone(), "the target entry was forward-applied (not undone anymore)");
        assertEquals(3, project.getGraph().getGraphNodes().size(),
                "the live state is the target entry's after-state: a2 is back");
        JIPipeHistoryEntry restoreEntry = (JIPipeHistoryEntry) newestEntry(journal);
        assertEquals("Restore to 'Add a2'", restoreEntry.getName(), "the restore entry is recorded");
        assertEquals(contextA, restoreEntry.getCompartment(), "the restore entry is attributed to contextA");
        assertSame(undoneEntry, journal.getCurrentSnapshot(),
                "the current-position hint points at the restored entry");
        assertTrue(journal.redo(contextA), "redo re-applies the restore entry's delta");
        assertEquals(nodeCount, project.getGraph().getGraphNodes().size(),
                "the pre-restore state is back: the same node count");
        assertTrue(project.getGraph().getNodesWithinCompartment(contextA).stream()
                        .noneMatch(n -> n.getUUIDInParentGraph().equals(a2Uuid)),
                "the pre-restore state is back: a2 is gone again");
    }

    /**
     * The refusal handling of undo and redo is pinned on the public API: a real mutation
     * between the snapshots keeps every entry non-empty (back-to-back snapshots without a
     * change close with empty deltas and are discarded), and the refusal reason is byte
     * identical for each refusal case.
     */
    @Test
    void undoWithUnknownContextRefuses() {
        JIPipeNodeInfo info = findInstantiableNodeInfoWithInputAndOutputSlot();
        assumeTrue(info != null, "no instantiable node type with input and output slots found in this environment");
        JIPipeProject project = new JIPipeProject();
        JIPipeProjectCompartment compartment = project.addCompartment("A");
        UUID context = compartment.getProjectCompartmentUUID();
        JIPipeProjectHistoryJournal journal = (JIPipeProjectHistoryJournal) project.getHistoryJournal();
        journal.snapshot("Entry", "Entry in A", context, null);
        project.getGraph().insertNode(info.newInstance(), context);
        journal.snapshot("Entry", "Entry in A", context, null);
        project.getGraph().insertNode(info.newInstance(), context);
        assertEquals(2, journal.getSnapshots().size(), "both entries closed with a non-empty delta");

        assertFalse(journal.undo(UUID.randomUUID()), "undo with an unknown context refuses");
        assertEquals(2, journal.getSnapshots().size(), "the refusal changes nothing");
        assertEquals("no changes to undo in this context", journal.getRefusalReason(),
                "the refusal carries an explanation");

        assertFalse(journal.undo(null), "undo without a context fails closed");
        assertEquals(2, journal.getSnapshots().size(), "the refusal changes nothing");
        assertEquals("no editing context given", journal.getRefusalReason(),
                "the refusal carries an explanation");

        assertFalse(journal.redo(context), "redo with nothing to redo refuses");
        assertEquals("no changes to redo in this context", journal.getRefusalReason(),
                "the refusal carries an explanation");
        assertFalse(journal.redo(null), "redo without a context fails closed");
        assertEquals("no editing context given", journal.getRefusalReason(),
                "the refusal carries an explanation");

        journal.snapshot("Entry", "Entry in A", context, null);
        project.getGraph().insertNode(info.newInstance(), context);
        assertTrue(journal.undo(context), "a known context still undoes");
        assertNull(journal.getRefusalReason(), "a successful attempt clears the refusal reason");
    }

    @Test
    void compartmentHelpersAttributedToCompartmentsContext() {
        JIPipeProject project = new JIPipeProject();
        JIPipeProjectHistoryJournal journal = (JIPipeProjectHistoryJournal) project.getHistoryJournal();

        journal.snapshotBeforeAddCompartment("C");
        assertEquals(JIPipeProjectHistoryJournal.COMPARTMENTS_CONTEXT, newestEntry(journal).getCompartment(),
                "adding a compartment is attributed to the compartments context");

        JIPipeProjectCompartment compartment = project.addCompartment("D");
        journal.snapshotBeforeRemoveCompartment(compartment);
        assertEquals(JIPipeProjectHistoryJournal.COMPARTMENTS_CONTEXT, newestEntry(journal).getCompartment(),
                "removing a compartment is attributed to the compartments context");

        JIPipeProjectCompartment compartmentToCut = project.addCompartment("E");
        journal.snapshotBeforeCutCompartment(compartmentToCut);
        assertEquals(JIPipeProjectHistoryJournal.COMPARTMENTS_CONTEXT, newestEntry(journal).getCompartment(),
                "cutting a compartment is attributed to the compartments context");
    }

    @Test
    void compartmentEntriesAreNotAttributedToTheCompartmentsUuid() {
        JIPipeProject project = new JIPipeProject();
        JIPipeProjectHistoryJournal journal = (JIPipeProjectHistoryJournal) project.getHistoryJournal();
        JIPipeProjectCompartment compartment = project.addCompartment("C");

        journal.snapshotBeforeRemoveCompartment(compartment);
        assertFalse(compartment.getProjectCompartmentUUID().equals(newestEntry(journal).getCompartment()),
                "a compartment entry is not attributed to the compartment that was removed");
    }

    /**
     * An entry keeps its primary attribution across the close: the mutation between the two
     * snapshots is real, so the first entry closes with a non-empty delta (an empty delta
     * would discard it) and the second stays pending; both keep their attributions.
     */
    @Test
    void entriesKeepTheirAttribution() {
        JIPipeNodeInfo info = findInstantiableNodeInfoWithInputAndOutputSlot();
        assumeTrue(info != null, "no instantiable node type with input and output slots found in this environment");
        JIPipeProject project = new JIPipeProject();
        JIPipeProjectCompartment compartment = project.addCompartment("A");
        UUID context = compartment.getProjectCompartmentUUID();
        JIPipeProjectHistoryJournal journal = (JIPipeProjectHistoryJournal) project.getHistoryJournal();

        JIPipeGraphNode node = project.getCompartmentGraph().getGraphNodes().iterator().next();
        journal.snapshotBeforeAddNode(node, context);
        project.getGraph().insertNode(info.newInstance(), context);
        journal.snapshotBeforeAddNodes(List.of(node), null);
        assertEquals(2, journal.getSnapshots().size(),
                "both entries exist: the first closed with a non-empty delta, the second is pending");
        assertFalse(((JIPipeHistoryEntry) journal.getSnapshots().get(0)).isPending(),
                "the first entry was closed by the second snapshot");
        assertTrue(((JIPipeHistoryEntry) journal.getSnapshots().get(1)).isPending(),
                "the second entry is still pending");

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
        JIPipeHistoryJournalSnapshot entry = newestEntry(journal);
        JIPipeGraphNode added = info.newInstance();
        UUID addedUuid = project.getGraph().insertNode(added, context);
        assertEquals(2, project.getGraph().getGraphNodes().size());

        assertTrue(journal.goToSnapshot(entry, null), "the unattributed entry restores with a null context");
        assertEquals(1, project.getGraph().getGraphNodes().size(), "the pre-entry state is restored");
        assertTrue(((JIPipeHistoryEntry) entry).isUndone(), "the entry moved to the redo stack");

        assertTrue(journal.goToSnapshot(entry, null), "the entry re-applies from the redo stack");
        assertEquals(2, project.getGraph().getGraphNodes().size(), "the post-entry state is restored");
        assertTrue(project.getGraph().getNodesWithinCompartment(context).stream()
                        .anyMatch(n -> n.getUUIDInParentGraph().equals(addedUuid)),
                "the added node is back");
    }

    /**
     * Undo in A reverts only A's entry: B's changes live in a SEPARATE entry (its own
     * snapshot attributed to contextB), so under the delta model B's node, its parameter
     * values, and B's edge survive the undo of A's entry. (The wave-A full-copy entry that
     * silently captured B's changes cannot exist anymore: a single entry spanning A and B
     * would be cross-listed and its undo would revert both.)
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
        journal.snapshot("Add b2", "Entry in B", contextB, null);
        JIPipeGraphNode b2 = info.newInstance();
        b2.setCustomName("B2");
        UUID b2Uuid = project.getGraph().insertNode(b2, contextB);
        project.getGraph().connect(b1.getFirstOutputSlot(), b2.getFirstInputSlot());
        journal.snapshot("Close", "Closes B's entry", contextB, null);
        assertEquals(3, journal.getSnapshots().size(), "the A entry, the B entry, and the pending close entry");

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
     * A change that drops a cross-compartment edge is visible (and undoable) in both
     * compartments: the removal entry's delta holds both the node removal and the edge
     * removal (removeNode disconnects), so it is cross-listed into A (the killed edge
     * touched A), and A's undo re-adds b1 and the edge. This replaces wave A's refusal:
     * under the cross-listing rule the other context undoes the entry that dropped the edge
     * instead of being refused.
     */
    @Test
    void crossListedRemovalIsUndoableFromTheOtherCompartment() {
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

        journal.snapshot("Connect", "Entry in A", contextA, null);
        project.getGraph().connect(a1.getFirstOutputSlot(), b1.getFirstInputSlot());
        journal.snapshot("Remove b1", "Entry in B", contextB, null);
        project.getGraph().removeNode(project.getGraph().getNodeByUUID(b1Uuid), false);
        assertEquals(2, journal.getSnapshots().size(), "the connect entry and the pending removal entry");

        JIPipeHistoryEntry removalEntry = (JIPipeHistoryEntry) journal.getSnapshots().get(1);
        assertTrue(removalEntry.isPending(), "the removal entry is still pending before the undo");
        JIPipeHistoryEntry connectEntry = (JIPipeHistoryEntry) journal.getSnapshots().get(0);
        assertFalse(connectEntry.isPending(), "the connect entry was closed by the remove snapshot");
        assertEquals(1, connectEntry.getDelta().getGraph().getEdgeChanges().size(),
                "the connect entry holds exactly the added edge");

        assertTrue(journal.undo(contextA), "undo in A succeeds: the removal is cross-listed into A");
        assertNull(journal.getRefusalReason(), "the successful undo leaves no refusal reason");
        assertFalse(removalEntry.isPending(), "the pending removal entry was closed by the undo");
        assertTrue(removalEntry.isUndone(), "the removal entry moved to the redo side");
        assertTrue(removalEntry.getMemberContexts().contains(contextA),
                "the removal entry is cross-listed into A (the killed edge touched A)");
        assertTrue(removalEntry.getMemberContexts().contains(contextB),
                "the removal entry is attributed to B");
        assertEquals(1, removalEntry.getDelta().getGraph().getNodeChanges().size(),
                "the delta holds the node removal");
        assertEquals(JIPipeGraphElementChange.Type.Removed,
                removalEntry.getDelta().getGraph().getNodeChanges().get(0).getType());
        assertEquals(b1Uuid.toString(),
                removalEntry.getDelta().getGraph().getNodeChanges().get(0).getKey());
        assertEquals(1, removalEntry.getDelta().getGraph().getEdgeChanges().size(),
                "the delta holds the edge removal (removeNode disconnects)");

        assertSame(b1, project.getGraph().getNodeByUUID(b1Uuid),
                "the re-added node is the same instance (identity contract through cross-listing)");
        assertEquals(1, project.getGraph().getNodesWithinCompartment(contextA).size(),
                "a1 is still present");
        assertTrue(project.getGraph().getSlotEdges().stream().anyMatch(edge ->
                        edge.getKey().getNode().getUUIDInParentGraph().equals(a1Uuid) &&
                        edge.getValue().getNode().getUUIDInParentGraph().equals(b1Uuid)),
                "the cross edge exists again");

        assertFalse(connectEntry.isUndone(),
                "the older connect entry is untouched by the undo of the newer removal entry");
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
        assertEquals(2, journal.getSnapshots().size(), "the refusal changes nothing on the stacks");
        assertFalse(journal.redo(JIPipeProjectHistoryJournal.COMPARTMENTS_CONTEXT),
                "the refusal changes nothing: the compartments context has nothing to redo");
    }

    /**
     * The retention boundary: the undo stack of a context holds at most max-entries entries
     * after an add, not one more. Every snapshot carries a real mutation (empty deltas
     * discard their entry), and the stack is observed through getSnapshots(): the evicted
     * oldest entry leaves the journal entirely (its only member stack was the one that
     * overflowed).
     */
    @Test
    void undoStackHoldsAtMostMaxEntries() {
        JIPipeNodeInfo info = findInstantiableNodeInfoWithInputAndOutputSlot();
        assumeTrue(info != null, "no instantiable node type with input and output slots found in this environment");
        JIPipeHistoryJournalApplicationSettings settings = JIPipeHistoryJournalApplicationSettings.getInstance();
        int previousMaxEntries = settings.getMaxEntries();
        try {
            settings.setMaxEntries(2);
            JIPipeProject project = new JIPipeProject();
            JIPipeProjectCompartment compartment = project.addCompartment("A");
            UUID context = compartment.getProjectCompartmentUUID();
            JIPipeProjectHistoryJournal journal = (JIPipeProjectHistoryJournal) project.getHistoryJournal();

            journal.snapshot("1", "", context, null);
            project.getGraph().insertNode(info.newInstance(), context);
            journal.snapshot("2", "", context, null);
            project.getGraph().insertNode(info.newInstance(), context);
            journal.snapshot("3", "", context, null);
            project.getGraph().insertNode(info.newInstance(), context);
            // After snapshot "3": "1" and "2" are closed and on the undo stack (reaching
            // max-entries exactly), "3" is pending (not yet on the stack)
            assertEquals(3, journal.getSnapshots().size(), "two closed entries and the pending one");

            journal.snapshot("4", "", context, null);
            project.getGraph().insertNode(info.newInstance(), context);
            // snapshot "4" closes "3" and registers it: the stack is full (2 >= max-entries),
            // so its oldest entry ("1") is evicted first and leaves the journal entirely
            // (A was its only member); the stack then holds "2" and "3" (max-entries exactly)
            // and "4" is pending
            assertEquals(3, journal.getSnapshots().size(), "the stack never exceeds max-entries");
            assertTrue(journal.getSnapshots().stream().noneMatch(s -> "1".equals(s.getName())),
                    "the oldest entry is evicted from the journal");
            assertEquals("2", journal.getSnapshots().get(0).getName(), "the next oldest entry is now first");
            assertEquals("3", journal.getSnapshots().get(1).getName());
        } finally {
            settings.setMaxEntries(previousMaxEntries);
        }
    }
}
