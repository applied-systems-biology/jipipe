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
 * records the pre-restore state as a new "Restore to ..." entry (members computed uniformly,
 * registered on top of every member's redo stack; the acting context's redo side then holds
 * exactly the restore entry), a restore to a newer undone entry forward-applies the chain,
 * EVERY chain entry (the target included) is discarded for the acting context, and a refused
 * restore is atomic.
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
     * After a restore to E1 EVERY chain entry is discarded for the acting context - the
     * jumped-over E2 AND the target E1 itself - and both leave the journal (their only member
     * stacks were the acting context's): the restore entry is the only journal entry left, and
     * the target's content stays reachable through the restore toggle.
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
        JIPipeGraphNode node1 = info.newInstance();
        node1.setCustomName("Node1");
        UUID node1Uuid = project.getGraph().insertNode(node1, context);
        journal.snapshot("E2", "adds node2", context, null);
        JIPipeGraphNode node2 = info.newInstance();
        node2.setCustomName("Node2");
        UUID node2Uuid = project.getGraph().insertNode(node2, context);
        assertEquals(2, journal.getSnapshots().size(), "E1 and E2 exist before the restore");
        JIPipeHistoryJournalSnapshot e1 = journal.getSnapshots().get(0);

        assertTrue(journal.goToSnapshot(e1, context), "the restore to E1 succeeds");
        assertEquals(1, journal.getSnapshots().size(),
                "E2 is gone, the target E1 is discarded too, the restore entry is new");
        assertTrue(journal.getSnapshots().stream().noneMatch(s -> "E2".equals(s.getName())),
                "E2 is gone from getSnapshots()");
        assertTrue(journal.getSnapshots().stream().noneMatch(s -> "E1".equals(s.getName())),
                "the target E1 is discarded for this context and leaves the journal");
        assertEquals("Restore to 'E1'", newestEntry(journal).getName(),
                "the restore entry is the newest journal entry");
        assertSame(e1, journal.getCurrentSnapshot(), "the current-position hint points at E1");
        // The target's content stays reachable through the restore toggle
        assertTrue(journal.redo(context), "redo re-applies the restore entry's delta");
        assertEquals(2, project.getGraph().getGraphNodes().size(), "the pre-restore state is back");
        assertEquals("Node1", project.getGraph().getNodeByUUID(node1Uuid).getName(),
                "the target's addition is reachable through the toggle");
        assertEquals("Node2", project.getGraph().getNodeByUUID(node2Uuid).getName(),
                "the jumped-over entry's addition is reachable through the toggle");
        assertTrue(journal.undo(context), "undo inverts the toggle");
        assertEquals(0, project.getGraph().getGraphNodes().size(), "the restored state is back");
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
        assertTrue(journal.getSnapshots().stream().noneMatch(s -> s == e2),
                "the restored target is discarded for this context too");
        assertTrue(journal.getSnapshots().stream().anyMatch(s -> "E3".equals(s.getName())),
                "the entry below the target on the redo side was not walked and stays");
        assertTrue(journal.getSnapshots().stream().anyMatch(s -> "E1".equals(s.getName())),
                "the entries older than the target stay on the undo side");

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
     * The crossing case (re-pinned on the final-review contract): a cross-listed entry between
     * the top and the target on the acting context's redo side. The redo-direction walk from
     * the top crosses it to reach the target; after the restore EVERY chain entry (the target
     * included) is discarded for the acting context - the cross-listed ones survive via their
     * other member context, the single-context ones leave the journal - the acting context's
     * undo side is empty, and the restore entry (whose delta touches both compartments, so it
     * is cross-listed too) toggles between the restored and the pre-restore state. The
     * target's content stays reachable: through the toggle, and through B's own undo/redo of
     * the target entry.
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
        journal.snapshot("E3", "adds node3 and node3b", contextA, null);
        JIPipeGraphNode node3 = info.newInstance();
        node3.setCustomName("Node3");
        UUID node3Uuid = project.getGraph().insertNode(node3, contextA);
        JIPipeGraphNode node3b = info.newInstance();
        node3b.setCustomName("Node3b");
        UUID node3bUuid = project.getGraph().insertNode(node3b, contextB);
        assertEquals(5, project.getGraph().getGraphNodes().size(),
                "node1, node2, node3 in A; node2b, node3b in B");
        JIPipeHistoryEntry e1 = (JIPipeHistoryEntry) journal.getSnapshots().get(0);
        JIPipeHistoryEntry e2 = (JIPipeHistoryEntry) journal.getSnapshots().get(1);
        JIPipeHistoryEntry e3 = (JIPipeHistoryEntry) journal.getSnapshots().get(2);
        assertTrue(e2.getMemberContexts().contains(contextA) && e2.getMemberContexts().contains(contextB),
                "E2 is cross-listed into A and B");
        // (E3 is still pending here: its members are computed at close, so its cross-listing is
        // pinned after the restore - its post-discard members {B} prove it was {A, B} at close.)

        // Undo three times in A: E3, E2, E1 all undone. A's redo side holds E3 (bottom), E2,
        // E1 (top); B's redo side holds E3 and E2. The target E3 is the oldest undone entry:
        // the redo-direction walk from the top crosses the cross-listed E2.
        assertTrue(journal.undo(contextA), "the first undo removes node3 and node3b");
        assertTrue(journal.undo(contextA), "the second undo removes node2 and node2b");
        assertTrue(journal.undo(contextA), "the third undo removes node1");
        assertEquals(0, project.getGraph().getGraphNodes().size());

        assertTrue(journal.goToSnapshot(e3, contextA), "the restore to E3 crosses E2 and succeeds");
        assertNull(journal.getRefusalReason(), "the successful restore leaves no refusal reason");
        // The target's state is reachable: the live state is E3's after-state
        assertEquals(5, project.getGraph().getGraphNodes().size(),
                "the live state is E3's after-state");
        assertEquals("Node3", project.getGraph().getNodeByUUID(node3Uuid).getName(), "node3 is back");
        assertEquals("Node3b", project.getGraph().getNodeByUUID(node3bUuid).getName(), "node3b is back");
        // The restore delta touches both compartments: the restore entry is cross-listed
        JIPipeHistoryEntry restoreEntry = (JIPipeHistoryEntry) newestEntry(journal);
        assertEquals("Restore to 'E3'", restoreEntry.getName(), "the restore entry is recorded");
        assertEquals(java.util.Set.of(contextA, contextB), restoreEntry.getMemberContexts(),
                "the restore entry's members are computed uniformly: it is cross-listed into B");
        // EVERY chain entry is discarded for the acting context: the target E3 and the crossed
        // E2 survive only via B, the single-context E1 leaves the journal
        assertEquals(java.util.Set.of(contextB), e3.getMemberContexts(),
                "the target is discarded for the acting context, kept via its other member context");
        assertEquals(java.util.Set.of(contextB), e2.getMemberContexts(),
                "the crossed entry is discarded for the acting context, kept via B");
        assertFalse(e3.isUndone(), "the re-applied target is not undone");
        assertFalse(e2.isUndone(), "the crossed entry was forward-applied");
        assertTrue(journal.getSnapshots().stream().anyMatch(s -> s == e3),
                "the cross-listed target stays in the journal via B");
        assertTrue(journal.getSnapshots().stream().anyMatch(s -> s == e2),
                "the cross-listed crossed entry stays in the journal via B");
        assertTrue(journal.getSnapshots().stream().noneMatch(s -> s == e1),
                "the single-context entry above the target left the journal");
        assertSame(e3, journal.getCurrentSnapshot(), "the current-position hint points at the target");
        // The acting context's undo side is empty: undo refuses, and the toggle owns the way back
        assertFalse(journal.undo(contextA), "the undo side is empty right after the restore");
        assertEquals("no changes to undo in this context", journal.getRefusalReason(),
                "the undo refusal carries an explanation");
        assertTrue(journal.redo(contextA), "redo re-applies the restore entry's delta");
        assertEquals(0, project.getGraph().getGraphNodes().size(), "the pre-restore state is back");
        assertTrue(journal.undo(contextA), "undo inverts the restore entry");
        assertEquals("Node3", project.getGraph().getNodeByUUID(node3Uuid).getName(),
                "the target's content is reachable through the restore toggle");

        // The cross-listed survival via B: B's undo side holds the re-applied E2 and E3
        assertTrue(journal.undo(contextB), "B undoes the target entry");
        assertEquals(3, project.getGraph().getGraphNodes().size(),
                "E3's inverse removed node3 (A) and node3b (B)");
        assertTrue(journal.undo(contextB), "B undoes the crossed entry");
        assertEquals(1, project.getGraph().getGraphNodes().size(),
                "E2's inverse removed node2 (A) and node2b (B)");
        assertNotNull(project.getGraph().getNodeByUUID(node1Uuid), "node1 is untouched by B's undos");
        // A's line was never resurrected: A's undo side is still empty
        assertFalse(journal.undo(contextA), "the discarded entries never re-enter A's stacks");
        assertEquals("no changes to undo in this context", journal.getRefusalReason(),
                "the undo refusal carries an explanation");
    }

    /**
     * A restore whose delta removes a node attributed to another compartment cross-lists the
     * restore entry there (the members are computed uniformly), and the other context's
     * undo/redo of the restore entry behaves as a member action: B's redo re-applies the
     * restore entry's delta (to the pre-restore state), B's undo inverts it (back to the
     * restored state), with the acting context's stacks moving in sync (a shared entry).
     */
    @Test
    void restoreDeltaTouchingAnotherCompartmentCrossListsTheRestoreEntry() {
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
        journal.snapshot("E2", "adds nodeB", contextB, null);
        JIPipeGraphNode nodeB = info.newInstance();
        nodeB.setCustomName("NodeB");
        UUID nodeBUuid = project.getGraph().insertNode(nodeB, contextB);
        journal.snapshot("E3", "removes nodeB", contextA, null);
        project.getGraph().removeNode(project.getGraph().getNodeByUUID(nodeBUuid), false);
        assertEquals(1, project.getGraph().getGraphNodes().size());
        JIPipeHistoryEntry e1 = (JIPipeHistoryEntry) journal.getSnapshots().get(0);
        // (E3 is still pending here: its cross-listing is observable only after it closes, which
        // the restore's post-discard members {B} for E3 pin below.)

        // restore(A) to E1: the chain is [E3, E1] (E2 is B-only, not on A's stacks); the
        // inverse re-adds nodeB (E3's removal undone) and removes node1 (E1's addition undone),
        // so the restore delta removes nodeB - a node attributed to B
        assertTrue(journal.goToSnapshot(e1, contextA), "the restore to E1 succeeds");
        assertNull(journal.getRefusalReason(), "the successful restore leaves no refusal reason");
        assertEquals(1, project.getGraph().getGraphNodes().size(),
                "the restored state: nodeB is back (E3's removal undone), node1 is gone");
        assertNotNull(project.getGraph().getNodeByUUID(nodeBUuid), "nodeB is back");
        assertNull(project.getGraph().getNodeByUUID(node1Uuid), "node1 is gone");
        JIPipeHistoryEntry restoreEntry = (JIPipeHistoryEntry) newestEntry(journal);
        assertEquals("Restore to 'E1'", restoreEntry.getName(), "the restore entry is recorded");
        assertEquals(java.util.Set.of(contextA, contextB), restoreEntry.getMemberContexts(),
                "the restore entry is cross-listed into B (its delta removes B's node)");
        // E3's post-discard members {B} prove it was cross-listed {A, B} at close
        JIPipeHistoryEntry e3 = (JIPipeHistoryEntry) journal.getSnapshots().stream()
                .filter(s -> "E3".equals(s.getName())).findFirst().orElseThrow();
        assertEquals(java.util.Set.of(contextB), e3.getMemberContexts(),
                "the removal entry was cross-listed {A, B} at close; the restore pruned A");

        // The other context's redo/undo of the restore entry behaves as a member action
        assertTrue(journal.redo(contextB), "B's redo re-applies the restore entry's delta");
        assertEquals(1, project.getGraph().getGraphNodes().size(),
                "the pre-restore state: node1 is back, nodeB is gone");
        assertEquals("Node1", project.getGraph().getNodeByUUID(node1Uuid).getName(), "node1 is back");
        assertNull(project.getGraph().getNodeByUUID(nodeBUuid), "nodeB is gone");
        assertTrue(journal.undo(contextB), "B's undo inverts the restore entry");
        assertEquals(1, project.getGraph().getGraphNodes().size(),
                "the restored state: nodeB is back, node1 is gone");
        assertNotNull(project.getGraph().getNodeByUUID(nodeBUuid), "nodeB is back");
        assertNull(project.getGraph().getNodeByUUID(node1Uuid), "node1 is gone");
        assertEquals(java.util.Set.of(contextA, contextB), restoreEntry.getMemberContexts(),
                "the shared restore entry keeps both member contexts through the toggle");
    }

    /**
     * The restore toggle is stable across three full redo/undo cycles: no entry is created per
     * cycle (getSnapshots() keeps its size), the same delta is applied each cycle (the same
     * node UUIDs and names come back), and the node instances are stable from the second cycle
     * onward (the first re-add deserializes; the detached copy is retained and re-registered
     * afterwards - the documented trade-off of the restore entry's delta).
     */
    @Test
    void restoreToggleIsStableAcrossThreeCycles() {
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

        assertTrue(journal.goToSnapshot(e1, context), "the restore to E1 succeeds");
        assertEquals(0, project.getGraph().getGraphNodes().size(), "the restored state");
        assertEquals(1, journal.getSnapshots().size(), "only the restore entry remains");
        JIPipeHistoryEntry restoreEntry = (JIPipeHistoryEntry) newestEntry(journal);
        assertEquals("Restore to 'E1'", restoreEntry.getName(), "the restore entry is recorded");

        // Three full redo/undo cycles; the node instance is captured after the redo of cycle 2
        JIPipeGraphNode secondCycleInstance = null;
        for (int cycle = 1; cycle <= 3; cycle++) {
            assertTrue(journal.redo(context), "redo " + cycle + " re-applies the restore entry's delta");
            assertEquals(2, project.getGraph().getGraphNodes().size(),
                    "cycle " + cycle + ": the pre-restore state (an equal delta each cycle)");
            assertEquals("Node1", project.getGraph().getNodeByUUID(node1Uuid).getName(),
                    "cycle " + cycle + ": node1 with the same UUID and name");
            assertEquals("Node2", project.getGraph().getNodeByUUID(node2Uuid).getName(),
                    "cycle " + cycle + ": node2 with the same UUID and name");
            assertEquals(1, journal.getSnapshots().size(),
                    "cycle " + cycle + ": no entry is created per cycle");
            if (cycle == 2) {
                secondCycleInstance = project.getGraph().getNodeByUUID(node1Uuid);
            }
            if (cycle == 3) {
                assertSame(secondCycleInstance, project.getGraph().getNodeByUUID(node1Uuid),
                        "the detached copy is retained and re-registered: the instance is stable from the second cycle onward");
            }
            assertTrue(journal.undo(context), "undo " + cycle + " inverts the restore entry");
            assertEquals(0, project.getGraph().getGraphNodes().size(),
                    "cycle " + cycle + ": the restored state is back");
            assertEquals(1, journal.getSnapshots().size(),
                    "cycle " + cycle + ": the toggle creates nothing");
        }
    }

    /**
     * An empty restore delta (the folded target state equals the live state) records NO entry:
     * the restore succeeds, the chain is still discarded for the acting context (there is
     * nothing to toggle), the current-position hint points at the target, and the event fires.
     */
    @Test
    void emptyRestoreDeltaRecordsNoEntry() {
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
        journal.snapshot("E2", "removes node1", context, null);
        project.getGraph().removeNode(project.getGraph().getNodeByUUID(node1Uuid), false);
        assertEquals(0, project.getGraph().getGraphNodes().size());
        JIPipeHistoryJournalSnapshot e1 = journal.getSnapshots().get(0);

        // Restoring to E1: the chain is [E2's inverse, E1's inverse], whose net effect re-adds
        // and re-removes node1 - the folded target state equals the live state
        assertTrue(journal.goToSnapshot(e1, context), "the restore succeeds");
        assertNull(journal.getRefusalReason(), "the successful restore leaves no refusal reason");
        assertEquals(0, project.getGraph().getGraphNodes().size(), "the live state is unchanged");
        assertTrue(journal.getSnapshots().stream().noneMatch(s -> s.getName().startsWith("Restore to")),
                "an empty restore delta records no entry");
        assertEquals(0, journal.getSnapshots().size(),
                "the chain entries are still discarded for the acting context (both left the journal)");
        assertSame(e1, journal.getCurrentSnapshot(), "the current-position hint points at the target");
        assertFalse(journal.redo(context), "there is nothing to toggle: the redo side is empty");
        assertEquals("no changes to redo in this context", journal.getRefusalReason(),
                "the redo refusal carries an explanation");
        assertFalse(journal.undo(context), "there is nothing to toggle: the undo side is empty");
    }
}
