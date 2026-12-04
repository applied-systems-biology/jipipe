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
import org.hkijena.jipipe.api.history.JIPipeHistoryEntry;
import org.hkijena.jipipe.api.history.JIPipeHistoryJournalSnapshot;
import org.hkijena.jipipe.api.history.JIPipeProjectHistoryJournal;
import org.hkijena.jipipe.api.compartments.algorithms.JIPipeProjectCompartment;
import org.hkijena.jipipe.api.nodes.JIPipeGraphNode;
import org.hkijena.jipipe.api.nodes.JIPipeNodeInfo;
import org.hkijena.jipipe.api.project.JIPipeProject;
import org.hkijena.jipipe.api.automation.operations.ArrangeOperations;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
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
     * pre-mutation state. The entry is attributed to the compartment the mutation wrote into
     * (wave C2 Task 4), so the restore takes the ATTRIBUTED path of the delta journal: the
     * jump is validated as one bulk operation and records a "Restore to '...'" entry (the
     * jump's inverse, the acting context's redo side holds exactly it). The walked agent entry
     * is discarded from the journal and replaced by the restore entry, so the journal ends at
     * {@code before + 1} (the one restore entry) instead of the legacy path's unchanged count.
     */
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

        UUID compartmentUUID = compartment.getProjectCompartmentUUID();
        assertTrue(project.getHistoryJournal().goToSnapshot(agentEntry, compartmentUUID),
                "the agent entry restores from its own compartment");
        assertEquals(1, project.getGraph().getGraphNodes().size(),
                "the restored graph is the pre-mutation state: the added node is gone again");
        // The attributed path records the jump itself as one restorable step: the restore
        // entry (the jump's inverse) exists, the walked agent entry was discarded from the
        // journal, and the restore entry is the only one left in the acting context's redo
        // side.
        var after = project.getHistoryJournal().getSnapshots();
        assertEquals(before + 1, after.size(), "the agent entry was discarded and replaced by the restore entry");
        JIPipeHistoryJournalSnapshot restoreEntry = after.get(after.size() - 1);
        assertEquals("Restore to 'Agent: add_node'", restoreEntry.getName(),
                "the attributed restore records a 'Restore to ...' entry");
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
     * first entry restores the state BEFORE the first mutation. The restore is the attributed
     * path of the delta journal: the walked entries (both mutations' entries) are validated
     * and applied newest-first inverse as one bulk operation, and the jump records a single
     * "Restore to ..." entry (the first entry's name, the target of the jump) that replaces
     * both walked agent entries in the journal, so the count assertion expects the two agent
     * entries to be replaced by the one restore entry.
     */
    @Test
    void rapidFireMutationsKeepEveryEntryRestorable() {
        JIPipeNodeInfo info = findInstantiableNodeInfo();
        assumeTrue(info != null, "no instantiable node type found in this environment");
        JIPipeProject project = new JIPipeProject();
        JIPipeProjectCompartment compartment = project.addCompartment("Rapid Fire");
        AutomationContext ctx = createContext(project);
        String compartmentId = compartment.getProjectCompartmentUUID().toString();
        UUID compartmentUUID = compartment.getProjectCompartmentUUID();
        JIPipeGraphNode seed = info.newInstance();
        project.getGraph().insertNode(seed, compartmentUUID);

        String alias1 = JIPipeAutomationAPI.addNode(ctx, compartmentId, info.getId(), 0, 0);
        String alias2 = JIPipeAutomationAPI.addNode(ctx, compartmentId, info.getId(), 8, 0);

        var snapshots = project.getHistoryJournal().getSnapshots();
        assertEquals(2, snapshots.size(), "both rapid-fire mutations wrote their own entry");
        assertEquals("Agent: add_node", snapshots.get(0).getName());
        assertEquals("Agent: add_node", snapshots.get(1).getName());
        assertEquals(3, project.getGraph().getGraphNodes().size(), "both mutations happened");

        assertTrue(project.getHistoryJournal().goToSnapshot(snapshots.get(0), compartmentUUID),
                "the first entry restores from its own compartment");
        assertEquals(1, project.getGraph().getGraphNodes().size(),
                "the first entry restores the state before the first mutation: both added nodes are gone");
        assertNull(project.getGraph().findNode(alias1), "the first added node is gone");
        assertNull(project.getGraph().findNode(alias2), "the second added node is gone");
        // The attributed path records the jump as one restore entry and discards the two
        // walked agent entries: the journal holds exactly that restore entry.
        var after = project.getHistoryJournal().getSnapshots();
        assertEquals(1, after.size(), "both agent entries were replaced by the one restore entry");
        assertEquals("Restore to 'Agent: add_node'", after.get(0).getName());
    }

    /**
     * The agent's set_parameter writes EXACTLY ONE journal entry: the attributed "Agent:
     * set_parameter" entry whose pending close holds the full delta. The parameter write is
     * wrapped in the scoped parameter-journaling suppression, so the burst coalescer does not
     * duplicate it into a "Change parameters of node" entry that would double-undo (the
     * blind spot of the earlier parity rounds: isApplying is false during agent ops). The
     * undo in the compartment context restores the pre-value, and a subsequent USER burst on
     * the same node still coalesces normally (the suppression is scoped to the wrapped
     * write).
     */
    @Test
    void agentSetParameterWritesExactlyOneEntry() {
        JIPipeNodeInfo info = findInstantiableNodeInfo();
        assumeTrue(info != null, "no instantiable node type found in this environment");
        JIPipeProject project = new JIPipeProject();
        JIPipeProjectCompartment compartment = project.addCompartment("Echo");
        UUID contextA = compartment.getProjectCompartmentUUID();
        AutomationContext ctx = createContext(project);
        JIPipeGraphNode node = info.newInstance();
        node.setCustomName("Before");
        UUID nodeUuid = project.getGraph().insertNode(node, contextA);

        JIPipeAutomationAPI.setParameter(ctx, nodeUuid.toString(), "jipipe:node:name", "After");

        var snapshots = project.getHistoryJournal().getSnapshots();
        assertEquals(1, snapshots.size(), "exactly one entry for the agent parameter edit");
        assertEquals("Agent: set_parameter", snapshots.get(0).getName(),
                "the entry is the attributed agent entry");
        assertTrue(snapshots.stream().noneMatch(s -> s.getName().startsWith("Change parameters of node")),
                "the coalescer must not duplicate the agent edit");

        assertTrue(project.getHistoryJournal().undo(contextA),
                "the agent entry is undoable in the compartment context");
        assertEquals("Before", project.getGraph().getNodeByUUID(nodeUuid).getName(),
                "the undo restores the pre-value");

        // A subsequent USER burst coalesces normally (the suppression was scoped to the
        // wrapped agent write)
        JIPipeGraphNode liveNode = project.getGraph().getNodeByUUID(nodeUuid);
        liveNode.setParameter("jipipe:node:name", "Typed");
        project.flushParameterHistory();
        var after = project.getHistoryJournal().getSnapshots();
        assertEquals(2, after.size(), "the user burst records exactly one more entry");
        assertTrue(after.get(1).getName().startsWith("Change parameters of node"),
                "the user burst is a coalesced entry");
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

    /**
     * The agent entry is attributed to the compartment it mutated (wave C2 Task 4): its
     * primary context is the compartment, its member set contains it, and it is undoable with
     * the plain Ctrl+Z path the UI uses (journal.undo(context)): the agent entry reverts the
     * mutation, and a SECOND undo from the same context crosses to the older user entry
     * without any special handling (interleaving).
     */
    @Test
    void agentEntriesAreAttributedAndUiUndoable() {
        JIPipeNodeInfo info = findInstantiableNodeInfo();
        assumeTrue(info != null, "no instantiable node type found in this environment");
        JIPipeProject project = new JIPipeProject();
        JIPipeProjectCompartment compartment = project.addCompartment("Attributed");
        UUID context = compartment.getProjectCompartmentUUID();
        AutomationContext ctx = createContext(project);
        String compartmentId = context.toString();
        JIPipeProjectHistoryJournal journal = project.getHistoryJournal();

        // The older user entry: a seed node added into the compartment (its entry opens, the
        // agent mutation below closes it)
        journal.snapshot("User add", "A user action in the compartment", context, null);
        JIPipeGraphNode seed = info.newInstance();
        UUID seedUuid = project.getGraph().insertNode(seed, context);
        // The agent mutation: closes the user entry and opens its own (attributed) entry
        JIPipeAutomationAPI.addNode(ctx, compartmentId, info.getId(), 4, 2);
        // Close the agent entry (the trailing pending entry stays empty and is discarded on
        // the next interaction)
        journal.snapshot("Close", "Closes the agent entry", context, null);

        JIPipeHistoryEntry agentEntry = (JIPipeHistoryEntry) journal.getSnapshots().stream()
                .filter(s -> "Agent: add_node".equals(s.getName()))
                .findFirst()
                .orElseThrow();
        assertFalse(agentEntry.isPending(), "the agent entry was closed by the next snapshot");
        assertEquals(context, agentEntry.getCompartment(),
                "the agent entry is attributed to the compartment it mutated");
        assertTrue(agentEntry.getMemberContexts().contains(context),
                "the compartment is a member context of the agent entry");
        assertEquals(2, project.getGraph().getGraphNodes().size(), "the mutation happened");

        // The Ctrl+Z parity: a plain undo from the compartment reverts the agent mutation
        assertTrue(journal.undo(context), "undo(compartment) reverts the agent entry");
        assertEquals(1, project.getGraph().getGraphNodes().size(),
                "the agent-added node is gone again: the pre-mutation state is restored");
        assertSame(seed, project.getGraph().getNodeByUUID(seedUuid),
                "the seed node survived the agent-entry undo (identity contract)");

        // A second undo crosses to the older user entry in the same context's stack
        assertTrue(journal.undo(context), "a second undo from the same context crosses to the older user entry");
        assertEquals(0, project.getGraph().getGraphNodes().size(),
                "the user entry undoes the seed node: the stack interleaves cleanly");
    }

    /**
     * create_note is a graph mutation of the same kind as add_node (a note is a captured
     * graph node): its entry is attributed to the note's compartment and reverts with the
     * plain Ctrl+Z path, so a note the agent placed is undoable from the compartment's canvas
     * like any other node.
     */
    @Test
    void createNoteEntriesAreAttributedToTheNoteCompartment() {
        JIPipeProject project = new JIPipeProject();
        JIPipeProjectCompartment compartment = project.addCompartment("Notes");
        UUID context = compartment.getProjectCompartmentUUID();
        AutomationContext ctx = createContext(project);
        JIPipeProjectHistoryJournal journal = project.getHistoryJournal();

        JIPipeAutomationAPI.createNote(ctx, context.toString(), "text-box", "A note", null, 1, 1, null, null);

        JIPipeHistoryEntry noteEntry = (JIPipeHistoryEntry) journal.getSnapshots().stream()
                .filter(s -> "Agent: create_note".equals(s.getName()))
                .findFirst()
                .orElseThrow();
        assertTrue(noteEntry.isPending(),
                "the entry is still open: no journal interaction has closed it yet (the undo below closes it)");
        assertEquals(context, noteEntry.getCompartment(),
                "the note entry is attributed to the compartment the note was placed in");

        // The Ctrl+Z parity: a plain undo from the compartment reverts the note placement
        assertTrue(journal.undo(context), "undo(compartment) reverts the create_note entry");
        assertEquals(0, project.getGraph().getGraphNodes().size(),
                "the note is gone again: the pre-mutation state is restored");
    }

    /**
     * Agent and user entries share ONE undo stack per editing context: a user action, then an
     * agent action, then a user action, all in the same compartment. Two plain undos from the
     * compartment walk user -> agent -> user without any special handling: the first crosses
     * the newest user entry, the second crosses the agent entry (the agent's mutation is
     * reverted), and the compartment's remaining state is exactly the post-first-user-action
     * state.
     */
    @Test
    void agentAndUserEntriesInterleaveInOneStack() {
        JIPipeNodeInfo info = findInstantiableNodeInfo();
        assumeTrue(info != null, "no instantiable node type found in this environment");
        JIPipeProject project = new JIPipeProject();
        JIPipeProjectCompartment compartment = project.addCompartment("Interleave");
        UUID context = compartment.getProjectCompartmentUUID();
        AutomationContext ctx = createContext(project);
        String compartmentId = context.toString();
        JIPipeProjectHistoryJournal journal = project.getHistoryJournal();

        // User action 1: adds node1 (its entry opens; the agent mutation below closes it)
        journal.snapshot("User 1", "User action one", context, null);
        JIPipeGraphNode node1 = info.newInstance();
        UUID node1Uuid = project.getGraph().insertNode(node1, context);
        // Agent action: adds node2 (its entry is attributed to the compartment)
        JIPipeAutomationAPI.addNode(ctx, compartmentId, info.getId(), 4, 2);
        // User action 2: adds node3 (its entry opens and stays pending until the first undo)
        journal.snapshot("User 2", "User action two", context, null);
        JIPipeGraphNode node3 = info.newInstance();
        UUID node3Uuid = project.getGraph().insertNode(node3, context);

        assertEquals(3, project.getGraph().getGraphNodes().size(), "all three mutations happened");

        // The agent entry sits between the two user entries, attributed to the same context
        JIPipeHistoryEntry agentEntry = (JIPipeHistoryEntry) journal.getSnapshots().stream()
                .filter(s -> "Agent: add_node".equals(s.getName()))
                .findFirst()
                .orElseThrow();
        assertEquals(context, agentEntry.getCompartment(),
                "the agent entry is attributed to the same context as the user entries");

        // Undo 1: the newest user entry (node3 is removed)
        assertTrue(journal.undo(context), "the first undo crosses the newest user entry");
        assertEquals(2, project.getGraph().getGraphNodes().size());
        assertNull(project.getGraph().getNodeByUUID(node3Uuid), "the second user node is gone");

        // Undo 2: the agent entry (node2 is removed) - no special handling needed
        assertTrue(journal.undo(context), "the second undo crosses the agent entry cleanly");
        assertEquals(1, project.getGraph().getGraphNodes().size(),
                "the agent node is gone: the state after the first user action");
        assertSame(node1, project.getGraph().getNodeByUUID(node1Uuid),
                "the first user node survives both undos (identity contract)");
    }
}
