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

import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Tests the cross-listing of the state-diff project history journal: an entry whose delta
 * touches more than one compartment sits in the undo stacks of all of those contexts at
 * once (one entry object, several lists), a shared entry is applied exactly once no matter
 * which member context undoes or redoes it, and the journal's own applies are invisible to
 * the journal (echo suppression): graph events fired by an apply must not open new entries.
 * The journal is observed only through its public API.
 */
public class JIPipeProjectJournalCrossListingTest {

    /**
     * Returns the info of any registered node type that can be instantiated, or null.
     */
    private static JIPipeNodeInfo findInstantiableNodeInfo() {
        for (JIPipeNodeInfo info : JIPipe.getNodes().getRegisteredNodeInfos().values()) {
            try {
                info.newInstance();
                return info;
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
     * An entry whose delta adds a node in compartment A and one in compartment B is
     * cross-listed: its member contexts contain both compartments, so it is undoable from
     * either one.
     */
    @Test
    void crossListedEntryIsOnEveryAffectedStack() {
        JIPipeNodeInfo info = findInstantiableNodeInfo();
        assumeTrue(info != null, "no instantiable node type found in this environment");
        JIPipeProject project = new JIPipeProject();
        JIPipeProjectCompartment compartmentA = project.addCompartment("A");
        JIPipeProjectCompartment compartmentB = project.addCompartment("B");
        UUID contextA = compartmentA.getProjectCompartmentUUID();
        UUID contextB = compartmentB.getProjectCompartmentUUID();
        JIPipeProjectHistoryJournal journal = (JIPipeProjectHistoryJournal) project.getHistoryJournal();

        journal.snapshot("Add both", "One entry touching two compartments", contextA, null);
        project.getGraph().insertNode(info.newInstance(), contextA);
        project.getGraph().insertNode(info.newInstance(), contextB);
        journal.snapshot("Close", "Closes the cross-listed entry", contextA, null);

        List<JIPipeHistoryJournalSnapshot> snapshots = journal.getSnapshots();
        assertEquals(2, snapshots.size(), "the closed entry and the pending close entry");
        JIPipeHistoryEntry entry = (JIPipeHistoryEntry) snapshots.get(0);
        assertFalse(entry.isPending(), "the entry was closed by the second snapshot");
        assertTrue(entry.getMemberContexts().contains(contextA),
                "the entry is a member of A (its primary context)");
        assertTrue(entry.getMemberContexts().contains(contextB),
                "the entry is a member of B (the delta added a node there)");
        assertEquals(2, entry.getMemberContexts().size(),
                "the entry belongs to exactly the two affected contexts");
    }

    /**
     * A cross-listed entry is applied exactly once: undoing it from one member context moves
     * it to the redo side of EVERY member stack at once, so a second undo from any member
     * context refuses (the entry is already undone), and a redo from any member context
     * re-applies it (both nodes come back, and the entry is back on the undo side for all
     * members).
     */
    @Test
    void crossListedEntryAppliesOnce() {
        JIPipeNodeInfo info = findInstantiableNodeInfo();
        assumeTrue(info != null, "no instantiable node type found in this environment");
        JIPipeProject project = new JIPipeProject();
        JIPipeProjectCompartment compartmentA = project.addCompartment("A");
        JIPipeProjectCompartment compartmentB = project.addCompartment("B");
        UUID contextA = compartmentA.getProjectCompartmentUUID();
        UUID contextB = compartmentB.getProjectCompartmentUUID();
        JIPipeProjectHistoryJournal journal = (JIPipeProjectHistoryJournal) project.getHistoryJournal();

        journal.snapshot("Add both", "One entry touching two compartments", contextA, null);
        JIPipeGraphNode addedA = info.newInstance();
        UUID addedAUuid = project.getGraph().insertNode(addedA, contextA);
        JIPipeGraphNode addedB = info.newInstance();
        UUID addedBUuid = project.getGraph().insertNode(addedB, contextB);
        assertEquals(2, project.getGraph().getGraphNodes().size(), "both nodes are present");

        assertTrue(journal.undo(contextA), "undo in A reverts the cross-listed entry");
        assertEquals(0, project.getGraph().getGraphNodes().size(),
                "both nodes are gone: the entry applied once and covered both compartments");

        assertFalse(journal.undo(contextA), "A's undo stack is empty after the undo");
        assertEquals("no changes to undo in this context", journal.getRefusalReason());
        assertFalse(journal.undo(contextB), "B's undo stack is empty too: the shared entry moved once");
        assertEquals("no changes to undo in this context", journal.getRefusalReason());

        assertTrue(journal.redo(contextB), "redo in B re-applies the entry from the redo side");
        assertEquals(2, project.getGraph().getGraphNodes().size(), "both nodes are back");
        assertSame(addedA, project.getGraph().getNodeByUUID(addedAUuid),
                "A's node is the same instance (identity contract)");
        assertSame(addedB, project.getGraph().getNodeByUUID(addedBUuid),
                "B's node is the same instance (identity contract)");
    }

    /**
     * Echo suppression: a listener that snapshots on graph events (like the canvas listeners
     * of the next wave) must not record the journal's own work. A node-ADDING apply (a redo
     * of an add) fires the same NodeAddedEvent that a user mutation fires, and the listener's
     * snapshot call is ignored while the journal applies: isApplying() is true during the
     * apply and false before and after it, and the apply writes no new entry.
     */
    @Test
    void journalIgnoresItsOwnApplies() {
        JIPipeNodeInfo info = findInstantiableNodeInfo();
        assumeTrue(info != null, "no instantiable node type found in this environment");
        JIPipeProject project = new JIPipeProject();
        JIPipeProjectCompartment compartment = project.addCompartment("A");
        UUID context = compartment.getProjectCompartmentUUID();
        JIPipeProjectHistoryJournal journal = (JIPipeProjectHistoryJournal) project.getHistoryJournal();

        JIPipeGraphNode seed = info.newInstance();
        project.getGraph().insertNode(seed, context);
        assertEquals(1, project.getGraph().getGraphNodes().size(), "the seed node is present");

        journal.snapshot("Add node", "An add to undo", context, null);
        JIPipeGraphNode added = info.newInstance();
        project.getGraph().insertNode(added, context);
        assertEquals(2, project.getGraph().getGraphNodes().size(), "the added node is present");
        assertFalse(journal.isApplying(), "the journal is not applying before the undo");

        // The listener a future UI wave installs: it snapshots on every node addition
        AtomicBoolean applyingSeen = new AtomicBoolean(false);
        AtomicInteger listenerHits = new AtomicInteger(0);
        project.getGraph().getNodeAddedEventEmitter().subscribeLambda((emitter, event) -> {
            if (journal.isApplying()) {
                applyingSeen.set(true);
            }
            listenerHits.incrementAndGet();
            journal.snapshot("Listener snapshot", "Opened from a graph event", context, null);
        });

        List<JIPipeHistoryJournalSnapshot> before = journal.getSnapshots();
        assertEquals(1, before.size(), "only the add entry (pending) is in the journal");

        // The undo of the add REMOVES the node, so it fires NodeRemovedEvent: the
        // NodeAddedEvent listener does not fire, and no entry is written either way
        assertTrue(journal.undo(context), "the undo of the add applies");
        assertEquals(1, project.getGraph().getGraphNodes().size(), "the added node is gone");
        assertEquals(before.size(), journal.getSnapshots().size(), "the undo wrote no new entry");

        // The redo re-adds the node: the apply fires NodeAddedEvent, and the listener's
        // snapshot call is ignored (echo suppression)
        assertTrue(journal.redo(context), "redo re-applies the entry (re-adds the node)");
        assertEquals(2, project.getGraph().getGraphNodes().size(), "the node is back");
        List<JIPipeHistoryJournalSnapshot> after = journal.getSnapshots();
        assertEquals(before.size(), after.size(), "the apply wrote no new entry (echo suppressed)");
        for (int i = 0; i < before.size(); i++) {
            assertSame(before.get(i), after.get(i), "the existing entries are untouched");
        }
        assertTrue(listenerHits.get() >= 1, "the listener observed the apply's NodeAddedEvent");
        assertTrue(applyingSeen.get(), "the listener saw isApplying() true during the apply");
        assertFalse(journal.isApplying(), "the journal is not applying after the redo");
    }
}
