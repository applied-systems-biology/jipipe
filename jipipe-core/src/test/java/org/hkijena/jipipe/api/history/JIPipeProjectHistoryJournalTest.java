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
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Tests the snapshot capture of the project history journal: an entry taken immediately before a
 * mutation holds the PRE-mutation state, captured synchronously on the calling thread, so the
 * mutation that follows the call cannot leak into the entry.
 * <p>
 * Disabled while the undo/redo bodies of wave C1 are placeholders (Task 6 rewired the journal to
 * delta-based entries; the restore machinery comes back in Task 7, which removes this annotation).
 */
@Disabled("rewired in Task 7")
public class JIPipeProjectHistoryJournalTest {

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
     * The entry written by snapshot(...) exists when the call returns and restores the state
     * BEFORE the mutation that followed the call: the graphs are copied on the calling thread,
     * before the mutation happens.
     */
    @Test
    void snapshotCapturesPreMutationStateSynchronously() {
        JIPipeNodeInfo info = findInstantiableNodeInfoWithInputAndOutputSlot();
        assumeTrue(info != null, "no instantiable node type with input and output slots found in this environment");
        JIPipeProject project = new JIPipeProject();
        JIPipeProjectCompartment compartment = project.addCompartment("History");
        UUID compartmentUuid = compartment.getProjectCompartmentUUID();
        JIPipeGraphNode seed = info.newInstance();
        project.getGraph().insertNode(seed, compartmentUuid);
        assertEquals(1, project.getGraph().getGraphNodes().size());
        int before = project.getHistoryJournal().getSnapshots().size();

        project.getHistoryJournal().snapshot("Test snapshot", "Captured before the mutation", compartmentUuid, null);
        assertEquals(before + 1, project.getHistoryJournal().getSnapshots().size(),
                "snapshot(...) adds its entry before it returns");

        JIPipeGraphNode second = info.newInstance();
        project.getGraph().insertNode(second, compartmentUuid);
        assertEquals(2, project.getGraph().getGraphNodes().size(), "the mutation happened");

        assertTrue(project.getHistoryJournal().undo(compartmentUuid), "the entry written before the mutation undoes");
        assertEquals(1, project.getGraph().getGraphNodes().size(),
                "the restored graph is the pre-mutation state: the second node is gone again");
    }
}
