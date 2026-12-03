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

package org.hkijena.jipipe.api.automation;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.api.JIPipeProgressInfo;
import org.hkijena.jipipe.api.history.JIPipeHistoryJournalSnapshot;
import org.hkijena.jipipe.api.compartments.algorithms.JIPipeProjectCompartment;
import org.hkijena.jipipe.api.nodes.JIPipeGraphNode;
import org.hkijena.jipipe.api.nodes.JIPipeNodeInfo;
import org.hkijena.jipipe.api.project.JIPipeProject;
import org.hkijena.jipipe.api.automation.operations.ArrangeOperations;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Tests the history-journal parity of the agent mutations: every operation whose execute mutates
 * project state snapshots into the project's history journal BEFORE the mutation (the same journal
 * the canvas snapshots into before a user connect/disconnect), so agent actions appear in the
 * history panel and are undoable exactly like user actions. The parity core is the restore
 * contract: the entry written before a mutation restores the PRE-mutation state.
 */
public class AutomationHistoryParityTest {

    private static AutomationContext createContext(JIPipeProject project) {
        InstrumentationEventBus eventBus = new InstrumentationEventBus();
        InstrumentationJobManager jobManager = new InstrumentationJobManager(eventBus, "test");
        return new AutomationContext(project, "test", new JIPipeProgressInfo(), eventBus, jobManager);
    }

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

    @Test
    void agentMutationsLandInTheHistoryJournal() {
        JIPipeNodeInfo info = findInstantiableNodeInfo();
        assumeTrue(info != null, "no instantiable node type found in this environment");
        JIPipeProject project = new JIPipeProject();
        JIPipeProjectCompartment compartment = project.addCompartment("History");
        AutomationContext ctx = createContext(project);
        String compartmentId = compartment.getProjectCompartmentUUID().toString();
        int before = project.getHistoryJournal().getSnapshots().size();

        String alias = JIPipeAutomationAPI.addNode(ctx, compartmentId, info.getId(), 0, 0);
        JIPipeAutomationAPI.removeNode(ctx, alias);

        var snapshots = project.getHistoryJournal().getSnapshots();
        assertTrue(snapshots.size() > before, "the agent mutations add journal entries");
        assertTrue(snapshots.stream().anyMatch(s -> s.getName().startsWith("Agent: add_node")),
                "the add_node entry carries the Agent: prefix");
        assertTrue(snapshots.stream().anyMatch(s -> s.getName().startsWith("Agent: remove_node")),
                "the remove_node entry carries the Agent: prefix");
    }

    @Test
    void readOnlyOperationsDoNotSnapshot() {
        JIPipeNodeInfo info = findInstantiableNodeInfo();
        assumeTrue(info != null, "no instantiable node type found in this environment");
        JIPipeProject project = new JIPipeProject();
        JIPipeProjectCompartment compartment = project.addCompartment("Read Only");
        AutomationContext ctx = createContext(project);
        JIPipeAutomationAPI.addNode(ctx, compartment.getProjectCompartmentUUID().toString(), info.getId(), 0, 0);
        int before = project.getHistoryJournal().getSnapshots().size();

        JIPipeAutomationAPI.queryGraph(ctx, null);

        assertEquals(before, project.getHistoryJournal().getSnapshots().size(),
                "a read-only operation must not write a journal entry");
    }

    /**
     * The parity core: the entry written before an agent mutation restores the PRE-mutation
     * state. Capture is synchronous (Task 1 of #1420 removed the asynchronous queue that used
     * to race with the mutation following the call), so the entry deterministically holds the
     * pre-mutation state.
     * <p>
     * Disabled while the goToSnapshot body of wave C1 is a placeholder (Task 6 rewired the
     * journal to delta-based entries; the restore machinery comes back in Task 8, which removes
     * this annotation).
     */
    @Disabled("rewired in Task 8")
    @Test
    void agentMutationSnapshotRestoresThePreMutationState() {
        JIPipeNodeInfo info = findInstantiableNodeInfo();
        assumeTrue(info != null, "no instantiable node type found in this environment");
        JIPipeProject project = new JIPipeProject();
        JIPipeProjectCompartment compartment = project.addCompartment("Restore");
        AutomationContext ctx = createContext(project);
        String compartmentId = compartment.getProjectCompartmentUUID().toString();
        // The pre-state: one node placed directly into the graph (no journal entry, the state
        // the entry must restore)
        JIPipeGraphNode seed = info.newInstance();
        project.getGraph().insertNode(seed, compartment.getProjectCompartmentUUID());
        int before = project.getHistoryJournal().getSnapshots().size();
        assertEquals(1, project.getGraph().getGraphNodes().size());

        JIPipeAutomationAPI.addNode(ctx, compartmentId, info.getId(), 4, 2);

        var snapshots = project.getHistoryJournal().getSnapshots();
        assertEquals(before + 1, snapshots.size(), "exactly one entry for the mutation");
        JIPipeHistoryJournalSnapshot agentEntry = snapshots.get(snapshots.size() - 1);
        assertEquals("Agent: add_node", agentEntry.getName());
        assertEquals(2, project.getGraph().getGraphNodes().size(), "the mutation happened");

        assertTrue(project.getHistoryJournal().goToSnapshot(agentEntry, null),
                "the agent entry restores");
        assertEquals(1, project.getGraph().getGraphNodes().size(),
                "the restored graph is the pre-mutation state: the added node is gone again");
    }

    /**
     * The placement protocol's commit delegates its write to addNode: the commit writes exactly
     * ONE journal entry (no double snapshot), and the tester phase (commit false) writes none.
     */
    @Test
    void placeNodeCommitWritesExactlyOneEntry() {
        JIPipeNodeInfo info = findInstantiableNodeInfo();
        assumeTrue(info != null, "no instantiable node type found in this environment");
        JIPipeProject project = new JIPipeProject();
        JIPipeProjectCompartment compartment = project.addCompartment("Placement");
        AutomationContext ctx = createContext(project);
        String compartmentId = compartment.getProjectCompartmentUUID().toString();
        ObjectMapper mapper = new ObjectMapper();
        var position = mapper.createObjectNode().put("x", 0).put("y", 0);
        int before = project.getHistoryJournal().getSnapshots().size();

        // The tester phase creates nothing: no entry, no node
        JIPipeAutomationAPI.placeNode(ctx, compartmentId, info.getId(), position, false, false, null, null);
        assertEquals(before, project.getHistoryJournal().getSnapshots().size(),
                "the tester phase writes no journal entry");
        assertEquals(0, project.getGraph().getGraphNodes().size());

        // The commit writes the node through addNode: exactly one entry
        JIPipeAutomationAPI.placeNode(ctx, compartmentId, info.getId(), position, true, false, null, null);
        var snapshots = project.getHistoryJournal().getSnapshots();
        assertEquals(before + 1, snapshots.size(), "the commit writes exactly one journal entry");
        assertEquals(1, project.getGraph().getGraphNodes().size());
        assertTrue(snapshots.stream().anyMatch(s -> s.getName().equals("Agent: add_node")),
                "the commit's entry carries the Agent: prefix");
    }

    /**
     * The rapid-fire agent case: two mutations back to back (the second starts microseconds
     * after the first) keep every entry restorable, because each synchronous capture completes
     * before snapshotSync returns: no queue coalescing can drop intermediate entries, and the
     * first entry restores the state BEFORE the first mutation.
     * <p>
     * Disabled while the goToSnapshot body of wave C1 is a placeholder (Task 6 rewired the
     * journal to delta-based entries; the restore machinery comes back in Task 8, which removes
     * this annotation).
     */
    @Disabled("rewired in Task 8")
    @Test
    void rapidFireMutationsKeepEveryEntryRestorable() {
        JIPipeNodeInfo info = findInstantiableNodeInfo();
        assumeTrue(info != null, "no instantiable node type found in this environment");
        JIPipeProject project = new JIPipeProject();
        JIPipeProjectCompartment compartment = project.addCompartment("Rapid Fire");
        AutomationContext ctx = createContext(project);
        String compartmentId = compartment.getProjectCompartmentUUID().toString();
        JIPipeGraphNode seed = info.newInstance();
        project.getGraph().insertNode(seed, compartment.getProjectCompartmentUUID());

        String alias1 = JIPipeAutomationAPI.addNode(ctx, compartmentId, info.getId(), 0, 0);
        String alias2 = JIPipeAutomationAPI.addNode(ctx, compartmentId, info.getId(), 8, 0);

        var snapshots = project.getHistoryJournal().getSnapshots();
        assertEquals(2, snapshots.size(), "both rapid-fire mutations wrote their own entry");
        assertEquals("Agent: add_node", snapshots.get(0).getName());
        assertEquals("Agent: add_node", snapshots.get(1).getName());
        assertEquals(3, project.getGraph().getGraphNodes().size(), "both mutations happened");

        assertTrue(project.getHistoryJournal().goToSnapshot(snapshots.get(0), null),
                "the first entry restores");
        assertEquals(1, project.getGraph().getGraphNodes().size(),
                "the first entry restores the state before the first mutation: both added nodes are gone");
        assertNull(project.getGraph().findNode(alias1), "the first added node is gone");
        assertNull(project.getGraph().findNode(alias2), "the second added node is gone");
    }

    /**
     * The UI's "Auto-layout all nodes" menu item snapshots ("Auto-layout") before applying the
     * layout, so the agent's arrange_nodes with apply true carries the entry too; the preview
     * (apply false, the default) writes nothing, like the tester phases of the placement protocol.
     */
    @Test
    void arrangeNodesWritesHistoryOnlyWhenApplied() {
        JIPipeNodeInfo info = findInstantiableNodeInfo();
        assumeTrue(info != null, "no instantiable node type found in this environment");
        JIPipeProject project = new JIPipeProject();
        JIPipeProjectCompartment compartment = project.addCompartment("Arrange");
        AutomationContext ctx = createContext(project);
        String compartmentId = compartment.getProjectCompartmentUUID().toString();
        JIPipeAutomationAPI.addNode(ctx, compartmentId, info.getId(), 0, 0);
        ObjectMapper mapper = new ObjectMapper();
        int before = project.getHistoryJournal().getSnapshots().size();

        // The preview applies nothing: no entry
        var preview = mapper.createObjectNode().put("compartment", compartmentId).put("apply", false);
        ArrangeOperations.ArrangeNodes arrange = new ArrangeOperations.ArrangeNodes();
        arrange.execute(ctx, preview);
        assertEquals(before, project.getHistoryJournal().getSnapshots().size(),
                "the arrange preview writes no journal entry");

        // The apply writes the positions: exactly one entry
        var applied = mapper.createObjectNode().put("compartment", compartmentId).put("apply", true);
        arrange.execute(ctx, applied);
        var snapshots = project.getHistoryJournal().getSnapshots();
        assertEquals(before + 1, snapshots.size(), "the applied arrange writes exactly one journal entry");
        assertEquals("Agent: arrange_nodes", snapshots.get(snapshots.size() - 1).getName());
    }

    /**
     * A no-op mutation writes no journal entry: expanding the canvas of an empty compartment
     * changes nothing (delta {0, 0}), so there is nothing to undo and no entry belongs in the
     * panel.
     */
    @Test
    void expandCanvasOfAnEmptyCompartmentWritesNoEntry() {
        JIPipeProject project = new JIPipeProject();
        JIPipeProjectCompartment compartment = project.addCompartment("Empty");
        AutomationContext ctx = createContext(project);
        String compartmentId = compartment.getProjectCompartmentUUID().toString();
        int before = project.getHistoryJournal().getSnapshots().size();

        var response = JIPipeAutomationAPI.expandCanvas(ctx, compartmentId, "both", 3);

        assertEquals(3, response.path("delta").path("dx").asInt(),
                "the requested delta is still reported (the agent's coordinate bookkeeping)");
        assertEquals(3, response.path("delta").path("dy").asInt(),
                "the requested delta is still reported (the agent's coordinate bookkeeping)");
        assertEquals(before, project.getHistoryJournal().getSnapshots().size(),
                "a no-op expand writes no journal entry");
    }
}
