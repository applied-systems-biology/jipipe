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

package org.hkijena.jipipe.desktop.app.history;

import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.api.compartments.algorithms.JIPipeProjectCompartment;
import org.hkijena.jipipe.api.history.JIPipeHistoryEntry;
import org.hkijena.jipipe.api.history.JIPipeProjectHistoryJournal;
import org.hkijena.jipipe.api.history.diff.JIPipeDeltaSummaries;
import org.hkijena.jipipe.api.history.diff.JIPipeProjectDelta;
import org.hkijena.jipipe.api.nodes.JIPipeGraphNode;
import org.hkijena.jipipe.api.nodes.JIPipeNodeInfo;
import org.hkijena.jipipe.api.project.JIPipeProject;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Tests the headless halves of the cross-context warning dialog: the affected-others
 * computation (the member contexts minus the acting one) and the effect delta (the delta
 * the journal call would apply: the inverse of the recorded change for an undo, the
 * recorded change for a redo). The dialog itself (Swing) is verified by eye; these tests
 * never open one.
 * <p>
 * The tests use the public API only and pick node infos by capability with {@code
 * assumeTrue}, matching the C1/C2 history suites.
 */
public class JIPipeDesktopCrossContextUndoDialogTest {

    @BeforeAll
    static void ensureJIPipe() {
        JIPipe.ensureInstance();
    }

    /**
     * Returns the info of any registered node type that can be instantiated, or null.
     */
    private static JIPipeNodeInfo findInstantiableNodeInfo() {
        for (JIPipeNodeInfo info : JIPipe.getNodes().getRegisteredNodeInfos().values()) {
            try {
                return info.newInstance().getInfo();
            } catch (Exception ignored) {
                // Uninstantiable node types are skipped
            }
        }
        return null;
    }

    /**
     * A null-tolerant set: the member contexts deliberately tolerate a null element (the
     * unattributed pseudo-context).
     */
    private static Set<UUID> setOf(UUID... contexts) {
        return new LinkedHashSet<>(Arrays.asList(contexts));
    }

    /**
     * An "Added node" entry recorded the way the journal records it: a snapshot opens the
     * pending entry (the before-state), the node is inserted, and the next snapshot closes
     * it (the delta is the node addition).
     */
    private static JIPipeHistoryEntry recordAddedNodeEntry(JIPipeProject project, JIPipeProjectHistoryJournal journal,
                                                           UUID context, JIPipeNodeInfo info, String name) {
        journal.snapshot("Before add", "", context, null);
        JIPipeGraphNode node = info.newInstance();
        node.setCustomName(name);
        project.getGraph().insertNode(node, context);
        journal.snapshot("After add", "", context, null);
        JIPipeHistoryEntry entry = journal.getNextUndoEntry(context);
        assertNotNull(entry);
        assertFalse(entry.isPending());
        return entry;
    }

    /**
     * The affected others are the member contexts minus the acting one; a null acting
     * context (the unattributed pseudo-context) removes only the unattributed membership,
     * so an unattributed entry never warns about itself.
     */
    @Test
    void affectedOthersIsMembershipMinusActing() {
        UUID acting = UUID.randomUUID();
        UUID other = UUID.randomUUID();
        assertEquals(setOf(other), JIPipeDesktopCrossContextUndoDialog.affectedOthers(setOf(acting, other), acting));
        // The unattributed membership (the null element the member set deliberately tolerates)
        // is not the acting context, so it stays among the warned contexts
        assertEquals(setOf(other, null), JIPipeDesktopCrossContextUndoDialog.affectedOthers(setOf(acting, other, null), acting));
        // Unattributed acting context: an unattributed entry acts alone
        assertTrue(JIPipeDesktopCrossContextUndoDialog.affectedOthers(setOf((UUID) null), null).isEmpty());
        assertTrue(JIPipeDesktopCrossContextUndoDialog.affectedOthers(setOf(acting), acting).isEmpty());
    }

    /**
     * The undo effect is the INVERSE of the recorded change: an entry that added a node
     * renders "Removed node" (what the undo will do), not the recorded addition.
     */
    @Test
    void undoEffectIsTheInverseChange() {
        JIPipeNodeInfo info = findInstantiableNodeInfo();
        assumeTrue(info != null, "no instantiable node type found in this environment");
        JIPipeProject project = new JIPipeProject();
        JIPipeProjectCompartment compartment = project.addCompartment("A");
        UUID context = compartment.getProjectCompartmentUUID();
        JIPipeProjectHistoryJournal journal = (JIPipeProjectHistoryJournal) project.getHistoryJournal();

        JIPipeHistoryEntry entry = recordAddedNodeEntry(project, journal, context, info, "Node A");
        assertEquals("Added node 'Node A'",
                JIPipeDeltaSummaries.summarize(entry.getDelta(), null).get(0),
                "the recorded entry itself is the addition");

        JIPipeProjectDelta effect = JIPipeDesktopCrossContextUndoDialog.effectDelta(project, entry, true);
        assertNotNull(effect);
        assertEquals(List.of("Removed node 'Node A'"), JIPipeDeltaSummaries.summarize(effect, null));
    }

    /**
     * The redo effect is the recorded change itself: an entry that added a node, once it is
     * undone (an entry is only redoable then), re-applies "Added node".
     */
    @Test
    void redoEffectIsTheRecordedChange() {
        JIPipeNodeInfo info = findInstantiableNodeInfo();
        assumeTrue(info != null, "no instantiable node type found in this environment");
        JIPipeProject project = new JIPipeProject();
        JIPipeProjectCompartment compartment = project.addCompartment("A");
        UUID context = compartment.getProjectCompartmentUUID();
        JIPipeProjectHistoryJournal journal = (JIPipeProjectHistoryJournal) project.getHistoryJournal();

        JIPipeHistoryEntry entry = recordAddedNodeEntry(project, journal, context, info, "Node A");
        journal.undo(context);
        assertSame(entry, journal.getNextRedoEntry(context), "the undone entry is the redo target");

        JIPipeProjectDelta effect = JIPipeDesktopCrossContextUndoDialog.effectDelta(project, entry, false);
        assertNotNull(effect);
        assertEquals(List.of("Added node 'Node A'"), JIPipeDeltaSummaries.summarize(effect, null));
    }

    /**
     * When the change no longer matches the live state, the undo summary is unavailable
     * (null): the journal call itself will refuse, and the dialog shows no delta preview
     * instead of a stale one. The validation is presence-based, so a direct removal of the
     * node (no journal recording) invalidates the undo (its inverse needs the node present)
     * while the forward direction (a redo would re-add it) stays applicable.
     */
    @Test
    void staleChangeYieldsNoUndoEffect() {
        JIPipeNodeInfo info = findInstantiableNodeInfo();
        assumeTrue(info != null, "no instantiable node type found in this environment");
        JIPipeProject project = new JIPipeProject();
        JIPipeProjectCompartment compartment = project.addCompartment("A");
        UUID context = compartment.getProjectCompartmentUUID();
        JIPipeProjectHistoryJournal journal = (JIPipeProjectHistoryJournal) project.getHistoryJournal();

        JIPipeHistoryEntry entry = recordAddedNodeEntry(project, journal, context, info, "Node A");
        JIPipeGraphNode node = project.getGraph().getGraphNodes().iterator().next();
        project.getGraph().removeNode(node, true);

        assertNull(JIPipeDesktopCrossContextUndoDialog.effectDelta(project, entry, true));
        assertNotNull(JIPipeDesktopCrossContextUndoDialog.effectDelta(project, entry, false));
    }
}
