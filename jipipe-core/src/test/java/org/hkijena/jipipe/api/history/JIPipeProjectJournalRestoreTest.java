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
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Tests the chain-based restore semantics of the state-diff journal (wave C1 Task 8): a restore
 * to an older entry reverts the acting context's mutations as one validated bulk chain and
 * records the pre-restore state as a new "Restore to ..." entry (the acting context's only
 * redo-side entry), a restore to a newer undone entry forward-applies the chain, the
 * jumped-over entries are discarded for the acting context, and a refused restore is atomic.
 */
public class JIPipeProjectJournalRestoreTest {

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
     * The most recently opened journal entry: the last element of the creation-ordered
     * {@code getSnapshots()} list (see the scoping test's helper).
     */
    private static JIPipeHistoryJournalSnapshot newestEntry(JIPipeProjectHistoryJournal journal) {
        var snapshots = journal.getSnapshots();
        return snapshots.get(snapshots.size() - 1);
    }

    @BeforeAll
    static void ensureJIPipe() {
        JIPipe.ensureInstance();
    }

    /**
     * The restore is redo-deterministic: E1 adds node1, E2 adds node2 (same context); restore to
     * E1 records the restore entry and discards E2 for this context; then the user mutates again
     * (add node3); redo(context) re-applies the restore entry's delta in ONE operation: node3
     * and the pre-restore additions (node1, node2) are all present again. Deterministic, no
     * jump-time capture: the wave-A muddle (redo re-restoring jump-time state for middle
     * entries) is structurally gone.
     */
    @Test
    void restoreIsRedoDeterministic() {
        JIPipeNodeInfo info = findInstantiableNodeInfoWithInputAndOutputSlot();
        assumeTrue(info != null, "no instantiable node type with input and output slots found in this environment");
        JIPipeProject project = new JIPipeProject();
        JIPipeProjectCompartment compartment = project.addCompartment("A");
        UUID context = compartment.getProjectCompartmentUUID();
        JIPipeProjectHistoryJournal journal = (JIPipeProjectHistoryJournal) project.getHistoryJournal();

        journal.snapshot("E1", "adds node1", context, null);
        JIPipeGraphNode node1 = info.newInstance();
        node1.setCustomName("Node1");
        UUID node1Uuid = project.getGraph().insertNode(node1, context);
        journal.snapshot("E2", "adds node2", context, null);
        JIPipeGraphNode node2 = info.newInstance();
        node2.setCustomName("Node2");
        UUID node2Uuid = project.getGraph().insertNode(node2, context);
        JIPipeHistoryJournalSnapshot e1 = journal.getSnapshots().get(0);

        // Restore to E1: the pre-restore state ({node1, node2}) is recorded, the live state is
        // E1's pre-state (empty)
        assertTrue(journal.goToSnapshot(e1, context), "the restore to E1 succeeds");
        assertEquals(0, project.getGraph().getGraphNodes().size(), "the restored state is E1's pre-state");
        JIPipeHistoryEntry restoreEntry = (JIPipeHistoryEntry) newestEntry(journal);
        assertEquals("Restore to 'E1'", restoreEntry.getName(), "the restore entry is recorded");
        assertTrue(restoreEntry.isUndone(), "the restore entry is recorded undone (the redo side)");
        assertTrue(journal.getSnapshots().stream().noneMatch(s -> "E2".equals(s.getName())),
                "E2 is discarded for this context (it left the journal)");

        // The user mutates again (a journaled mutation: node3)
        journal.snapshot("E3", "adds node3", context, null);
        UUID node3Uuid = project.getGraph().insertNode(info.newInstance(), context);
        assertEquals(1, project.getGraph().getGraphNodes().size());

        // redo(context) re-applies the restore entry's delta in one operation: node3 and the
        // pre-restore additions (node1, node2) are all present again
        assertTrue(journal.redo(context), "redo re-applies the restore entry's delta");
        assertEquals(3, project.getGraph().getGraphNodes().size(),
                "node3 and the pre-restore additions are all present again");
        assertEquals("Node1", project.getGraph().getNodeByUUID(node1Uuid).getName(),
                "node1 is back (the restore entry's delta, not a jump-time capture)");
        assertEquals("Node2", project.getGraph().getNodeByUUID(node2Uuid).getName(),
                "node2 is back");
        assertNotNull(project.getGraph().getNodeByUUID(node3Uuid),
                "the later mutation survives the redo (no jump-time capture)");
        assertNull(journal.getRefusalReason(), "the successful redo leaves no refusal reason");

        // undo inverts it again: back to the restored state (node3 survives, the additions gone)
        assertTrue(journal.undo(context), "undo inverts the restore entry");
        assertEquals(1, project.getGraph().getGraphNodes().size(),
                "the restored state is back: only node3 remains");
        assertNotNull(project.getGraph().getNodeByUUID(node3Uuid), "node3 is untouched");
    }

    /**
     * After a restore to E1 the jumped-over entry E2 is gone from getSnapshots() (its only
     * member stack was the acting context's), and the restore entry is the newest journal entry.
     */
    @Test
    void restoreDiscardsTheSkippedEntries() {
        JIPipeNodeInfo info = findInstantiableNodeInfoWithInputAndOutputSlot();
        assumeTrue(info != null, "no instantiable node type with input and output slots found in this environment");
        JIPipeProject project = new JIPipeProject();
        JIPipeProjectCompartment compartment = project.addCompartment("A");
        UUID context = compartment.getProjectCompartmentUUID();
        JIPipeProjectHistoryJournal journal = (JIPipeProjectHistoryJournal) project.getHistoryJournal();

        journal.snapshot("E1", "adds node1", context, null);
        project.getGraph().insertNode(info.newInstance(), context);
        journal.snapshot("E2", "adds node2", context, null);
        project.getGraph().insertNode(info.newInstance(), context);
        assertEquals(2, journal.getSnapshots().size(), "E1 and E2 exist before the restore");
        JIPipeHistoryJournalSnapshot e1 = journal.getSnapshots().get(0);

        assertTrue(journal.goToSnapshot(e1, context), "the restore to E1 succeeds");
        assertEquals(2, journal.getSnapshots().size(), "E1 stays, E2 is gone, the restore entry is new");
        assertTrue(journal.getSnapshots().stream().noneMatch(s -> "E2".equals(s.getName())),
                "E2 is gone from getSnapshots()");
        assertEquals("Restore to 'E1'", newestEntry(journal).getName(),
                "the restore entry is the newest journal entry");
        assertSame(e1, journal.getSnapshots().get(0), "E1 stays in the journal");
    }

    /**
     * A restore to a newer undone entry applies the chain forward: undo twice, then restore to
     * the older undone entry - the live state becomes that entry's after-state.
     */
    @Test
    void restoreToNewerUndoneEntryAppliesForward() {
        JIPipeNodeInfo info = findInstantiableNodeInfoWithInputAndOutputSlot();
        assumeTrue(info != null, "no instantiable node type with input and output slots found in this environment");
        JIPipeProject project = new JIPipeProject();
        JIPipeProjectCompartment compartment = project.addCompartment("A");
        UUID context = compartment.getProjectCompartmentUUID();
        JIPipeProjectHistoryJournal journal = (JIPipeProjectHistoryJournal) project.getHistoryJournal();

        journal.snapshot("E1", "adds node1", context, null);
        JIPipeGraphNode node1 = info.newInstance();
        node1.setCustomName("Node1");
        UUID node1Uuid = project.getGraph().insertNode(node1, context);
        journal.snapshot("E2", "adds node2", context, null);
        JIPipeGraphNode node2 = info.newInstance();
        node2.setCustomName("Node2");
        UUID node2Uuid = project.getGraph().insertNode(node2, context);
        journal.snapshot("E3", "adds node3", context, null);
        JIPipeGraphNode node3 = info.newInstance();
        node3.setCustomName("Node3");
        UUID node3Uuid = project.getGraph().insertNode(node3, context);
        assertEquals(3, project.getGraph().getGraphNodes().size());

        // Undo twice: node3 and node2 are gone; the redo side holds E2 and E3
        assertTrue(journal.undo(context), "the first undo removes node3");
        assertEquals(2, project.getGraph().getGraphNodes().size());
        assertTrue(journal.undo(context), "the second undo removes node2");
        assertEquals(1, project.getGraph().getGraphNodes().size());

        // Restore to the older undone entry E2: the forward chain applies E2 and the live state
        // becomes E2's after-state (node1 and node2 present, node3 not re-applied)
        JIPipeHistoryJournalSnapshot e2 = journal.getSnapshots().get(1);
        assertTrue(journal.goToSnapshot(e2, context), "the restore to the undone E2 succeeds");
        assertNull(journal.getRefusalReason(), "the successful restore leaves no refusal reason");
        assertEquals(2, project.getGraph().getGraphNodes().size(),
                "the live state is E2's after-state");
        assertEquals("Node2", project.getGraph().getNodeByUUID(node2Uuid).getName(),
                "node2 is back (the forward chain applied E2)");
        assertEquals("Node1", project.getGraph().getNodeByUUID(node1Uuid).getName(),
                "node1 was never removed");
        assertNull(project.getGraph().getNodeByUUID(node3Uuid),
                "node3 is not re-applied (it is newer than the target)");
        JIPipeHistoryEntry restoreEntry = (JIPipeHistoryEntry) newestEntry(journal);
        assertEquals("Restore to 'E2'", restoreEntry.getName(), "the restore entry is recorded");
        assertSame(e2, journal.getCurrentSnapshot(), "the current-position hint points at E2");

        // The restore entry is the acting context's only redo-side entry: redo returns the
        // pre-restore state (the state before the restore, node3 still absent)
        assertTrue(journal.redo(context), "redo re-applies the restore entry's delta");
        assertEquals(1, project.getGraph().getGraphNodes().size(), "the pre-restore state is back");
        assertEquals("Node1", project.getGraph().getNodeByUUID(node1Uuid).getName(),
                "the pre-restore state is back");
        assertNull(project.getGraph().getNodeByUUID(node3Uuid), "node3 is still undone");
    }

    /**
     * A restore whose chain fails validation refuses atomically: the node the chain needs was
     * removed by a later entry that is not restorable in this context (the entry above the
     * target was cross-listed and already undone from the other compartment), the refusal uses
     * the generic string, and the graphs and stacks are unchanged.
     */
    @Test
    void refusedRestoreIsAtomic() {
        JIPipeNodeInfo info = findInstantiableNodeInfoWithInputAndOutputSlot();
        assumeTrue(info != null, "no instantiable node type with input and output slots found in this environment");
        JIPipeProject project = new JIPipeProject();
        JIPipeProjectCompartment compartment = project.addCompartment("A");
        UUID context = compartment.getProjectCompartmentUUID();
        JIPipeProjectHistoryJournal journal = (JIPipeProjectHistoryJournal) project.getHistoryJournal();

        journal.snapshot("E1", "adds node1", context, null);
        JIPipeGraphNode node1 = info.newInstance();
        node1.setCustomName("Node1");
        UUID node1Uuid = project.getGraph().insertNode(node1, context);
        journal.snapshot("E2", "adds node2", context, null);
        JIPipeGraphNode node2 = info.newInstance();
        node2.setCustomName("Node2");
        UUID node2Uuid = project.getGraph().insertNode(node2, context);
        assertEquals(2, project.getGraph().getGraphNodes().size());
        int entryCount = journal.getSnapshots().size();

        // The failing chain: undo E2 (node2 removed, E2 on the redo side), then remove node1
        // without a journal entry. Restoring to E1 walks E1's undo-stack segment: E1 is the
        // only entry left on A's undo stack (E2 moved to the redo side), so the chain is exactly
        // E1's own inverse, which re-adds node1: the presence check fails (node1 is not present
        // anymore) and the whole restore refuses.
        assertTrue(journal.undo(context), "E2 is undone: node2 is gone");
        assertEquals(1, project.getGraph().getGraphNodes().size());
        project.getGraph().removeNode(project.getGraph().getNodeByUUID(node1Uuid), false);
        assertEquals(0, project.getGraph().getGraphNodes().size());

        assertFalse(journal.goToSnapshot(journal.getSnapshots().get(0), context),
                "the restore is refused: the chain does not match the live state");
        assertEquals("the entry's changes do not match the current state anymore", journal.getRefusalReason(),
                "the refusal uses the generic string");
        assertEquals(0, project.getGraph().getGraphNodes().size(), "the graphs are untouched");
        assertEquals(entryCount, journal.getSnapshots().size(), "the stacks are untouched: no new entry");
        assertTrue(journal.getSnapshots().stream().noneMatch(s -> s.getName().startsWith("Restore to")),
                "no restore entry was recorded");
        assertTrue(journal.redo(context), "the redo side is untouched: E2 can still be redone");
        assertEquals(1, project.getGraph().getGraphNodes().size(), "the redo re-added node2");
        // node1 stays gone (it was removed without a journal entry and the refused restore
        // did not touch anything)
        assertNull(project.getGraph().getNodeByUUID(node1Uuid), "the refusal did not re-add node1");
        JIPipeHistoryEntry e2 = (JIPipeHistoryEntry) journal.getSnapshots().stream()
                .filter(s -> "E2".equals(s.getName())).findFirst().orElseThrow();
        assertFalse(e2.isUndone(), "the entry is back on the undo side after the redo");
    }

    /**
     * The crossing case: a cross-listed entry between the top and the target on the acting
     * context's redo side. The redo-direction walk from the top crosses it to reach the target;
     * after the restore the cross-listed entry is discarded for the acting context (the acting
     * context is pruned from its member contexts, so a later move by the other member context
     * can never re-add it there), the walked single-context entry above the target left the
     * journal (zero remaining members), and the TARGET stays in the journal as a member of the
     * acting context on its undo side (the re-applied target is never dropped), with its state
     * reachable in the live graphs. The acting context's undo line stays linear: after the
     * other context moves the discarded entry, the acting context's next undo is the target,
     * not the discarded entry.
     */
    @Test
    void restoreCrossingADiscardedCrossListedEntryKeepsTheTargetInTheJournal() {
        JIPipeNodeInfo info = findInstantiableNodeInfoWithInputAndOutputSlot();
        assumeTrue(info != null, "no instantiable node type with input and output slots found in this environment");
        JIPipeProject project = new JIPipeProject();
        JIPipeProjectCompartment compartmentA = project.addCompartment("A");
        JIPipeProjectCompartment compartmentB = project.addCompartment("B");
        UUID contextA = compartmentA.getProjectCompartmentUUID();
        UUID contextB = compartmentB.getProjectCompartmentUUID();
        JIPipeProjectHistoryJournal journal = (JIPipeProjectHistoryJournal) project.getHistoryJournal();

        journal.snapshot("E1", "adds node1", contextA, null);
        JIPipeGraphNode node1 = info.newInstance();
        node1.setCustomName("Node1");
        UUID node1Uuid = project.getGraph().insertNode(node1, contextA);
        journal.snapshot("E2", "adds node2 and node2b", contextA, null);
        JIPipeGraphNode node2 = info.newInstance();
        node2.setCustomName("Node2");
        UUID node2Uuid = project.getGraph().insertNode(node2, contextA);
        JIPipeGraphNode node2b = info.newInstance();
        node2b.setCustomName("Node2b");
        UUID node2bUuid = project.getGraph().insertNode(node2b, contextB);
        journal.snapshot("E3", "adds node3", contextA, null);
        JIPipeGraphNode node3 = info.newInstance();
        node3.setCustomName("Node3");
        UUID node3Uuid = project.getGraph().insertNode(node3, contextA);
        assertEquals(4, project.getGraph().getGraphNodes().size(),
                "node1, node2, node2b (the cross-listed entry's B-side node), and node3");
        JIPipeHistoryEntry e1 = (JIPipeHistoryEntry) journal.getSnapshots().get(0);
        JIPipeHistoryEntry e2 = (JIPipeHistoryEntry) journal.getSnapshots().get(1);
        JIPipeHistoryEntry e3 = (JIPipeHistoryEntry) journal.getSnapshots().get(2);
        assertTrue(e2.getMemberContexts().contains(contextA) && e2.getMemberContexts().contains(contextB),
                "E2 is cross-listed into A and B");

        // Undo three times in A: E3, E2, E1 all undone. A's redo side holds E3 (bottom), E2,
        // E1 (top); B's redo side holds E2. The target E3 is the oldest undone entry: the
        // redo-direction walk from the top crosses the cross-listed E2.
        assertTrue(journal.undo(contextA), "the first undo removes node3");
        assertTrue(journal.undo(contextA), "the second undo removes node2 and node2b");
        assertTrue(journal.undo(contextA), "the third undo removes node1");
        assertEquals(0, project.getGraph().getGraphNodes().size());

        assertTrue(journal.goToSnapshot(e3, contextA), "the restore to E3 crosses E2 and succeeds");
        assertNull(journal.getRefusalReason(), "the successful restore leaves no refusal reason");
        // The target's state is reachable: the live state is E3's after-state
        assertEquals(4, project.getGraph().getGraphNodes().size(),
                "the live state is E3's after-state (node1, node2, node2b, node3)");
        assertEquals("Node3", project.getGraph().getNodeByUUID(node3Uuid).getName(), "node3 is back");
        assertEquals("Node2b", project.getGraph().getNodeByUUID(node2bUuid).getName(), "node2b is back");
        // The target keeps the acting context and its journal membership (never dropped)
        assertTrue(journal.getSnapshots().stream().anyMatch(s -> s == e3),
                "the target stays in the journal");
        assertTrue(e3.getMemberContexts().contains(contextA), "the target keeps the acting context");
        assertFalse(e3.isUndone(), "the re-applied target is not undone");
        assertSame(e3, journal.getCurrentSnapshot(), "the current-position hint points at the target");
        // The crossed cross-listed entry is discarded for the acting context: pruned from its
        // members, living only in B's stacks
        assertEquals(java.util.Set.of(contextB), e2.getMemberContexts(),
                "the acting context is pruned from the discarded entry's members");
        assertFalse(e2.isUndone(), "the crossed entry was forward-applied");
        // The walked single-context entry above the target left the journal (zero members)
        assertTrue(journal.getSnapshots().stream().noneMatch(s -> s == e1),
                "the single-context entry above the target left the journal");
        assertEquals("Restore to 'E3'", newestEntry(journal).getName(), "the restore entry is recorded");

        // A later move by B does not resurrect the discarded entry into A's stacks: after
        // undo(B), A's next undo is the target E3, not the discarded E2
        assertTrue(journal.undo(contextB), "B undoes the crossed entry");
        assertEquals(2, project.getGraph().getGraphNodes().size(),
                "E2's inverse removed node2 (A) and node2b (B)");
        assertTrue(journal.undo(contextA), "A's undo targets the target entry, not the discarded one");
        assertNull(journal.getRefusalReason(), "A's undo succeeds (the discarded entry was not resurrected)");
        assertEquals(1, project.getGraph().getGraphNodes().size(), "only node1 remains (E3's inverse)");
        assertNotNull(project.getGraph().getNodeByUUID(node1Uuid), "node1 is untouched");
    }
}
