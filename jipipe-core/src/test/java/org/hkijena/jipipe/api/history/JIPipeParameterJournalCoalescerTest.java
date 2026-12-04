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
import org.hkijena.jipipe.api.parameters.JIPipeParameterCollection;
import org.hkijena.jipipe.api.project.JIPipeProject;
import org.hkijena.jipipe.plugins.settings.application.JIPipeHistoryJournalApplicationSettings;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Tests the parameter burst coalescer (wave C2): per-node bursts of
 * {@link JIPipeParameterCollection.ParameterChangedEvent} are coalesced into exactly ONE
 * "Change parameters of node" journal entry per burst (first-before/last-after), recorded
 * through the journal's {@code recordDelta} API. One spinner drag or one dialog session is
 * one undo step.
 * <p>
 * The tests drive the coalescer with a manual in-test scheduler (the production scheduler
 * is the daemon executor, which the debounce constant parameterizes), a real project, and a
 * real graph. The journal's flush hook is pointed at the coalescer under test, so the tests
 * also pin the undo/redo/restore and save funnel behavior.
 * <p>
 * The tests use the public API only (no reflection) and pick a node info by instantiability
 * with {@code assumeTrue}, matching the C1/C2 history suites.
 */
public class JIPipeParameterJournalCoalescerTest {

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

    /**
     * The manual in-test scheduler: records every schedule and cancel call and holds the
     * pending flush runnables so the tests run them on demand (deterministic, no waiting).
     */
    private static class ManualBurstScheduler implements JIPipeParameterBurstScheduler {

        private final Map<UUID, Runnable> pending = new LinkedHashMap<>();
        private final List<UUID> scheduled = new ArrayList<>();
        private final List<UUID> cancelled = new ArrayList<>();
        private long lastDelayMs = -1;

        @Override
        public void schedule(UUID nodeUuid, Runnable flush, long delayMs) {
            // Debounce semantics: a schedule replaces any pending flush of the same node
            pending.put(nodeUuid, flush);
            scheduled.add(nodeUuid);
            lastDelayMs = delayMs;
        }

        @Override
        public void cancel(UUID nodeUuid) {
            pending.remove(nodeUuid);
            cancelled.add(nodeUuid);
        }

        /**
         * Runs the pending flush of one node (removing it from the pending set first, like
         * a fired timer would).
         */
        void runPending(UUID nodeUuid) {
            Runnable runnable = pending.remove(nodeUuid);
            if (runnable != null) {
                runnable.run();
            }
        }

        /**
         * Runs every pending flush (one per bursting node).
         */
        void runAll() {
            for (UUID nodeUuid : new ArrayList<>(pending.keySet())) {
                runPending(nodeUuid);
            }
        }
    }

    /**
     * Replaces the project's built-in coalescer (the daemon executor scheduler) with a
     * manual-scheduler one: the built-in coalescer is closed (unsubscribed, timer cancelled),
     * the manual one is attached, and the journal's flush hook is pointed at the coalescer
     * under test (the hook is what makes undo, redo, restore, and save flush first).
     */
    private static JIPipeParameterJournalCoalescer attachManualCoalescer(JIPipeProject project, ManualBurstScheduler scheduler) {
        JIPipeProjectHistoryJournal journal = (JIPipeProjectHistoryJournal) project.getHistoryJournal();
        project.getParameterJournalCoalescer().close();
        JIPipeParameterJournalCoalescer coalescer = new JIPipeParameterJournalCoalescer(project, journal, scheduler);
        journal.setFlushHook(coalescer::flushAll);
        return coalescer;
    }

    @BeforeAll
    static void ensureJIPipe() {
        JIPipe.ensureInstance();
    }

    /**
     * Ten rapid parameter writes on one node are ONE burst: the flush runs once and exactly
     * one entry is recorded, named "Change parameters of node &lt;display name&gt;", attributed to
     * the node's compartment, holding a single node change whose after-state is the last
     * written value.
     */
    @Test
    void burstIsCoalescedIntoOneEntry() {
        JIPipeNodeInfo info = findInstantiableNodeInfo();
        assumeTrue(info != null, "no instantiable node type found in this environment");
        JIPipeProject project = new JIPipeProject();
        JIPipeProjectCompartment compartment = project.addCompartment("A");
        UUID contextA = compartment.getProjectCompartmentUUID();
        JIPipeProjectHistoryJournal journal = (JIPipeProjectHistoryJournal) project.getHistoryJournal();
        ManualBurstScheduler scheduler = new ManualBurstScheduler();
        attachManualCoalescer(project, scheduler);

        JIPipeGraphNode node = info.newInstance();
        UUID nodeUuid = project.getGraph().insertNode(node, contextA);

        for (int i = 1; i <= 10; i++) {
            node.setParameter("jipipe:node:name", String.valueOf(i));
        }

        assertEquals(10, scheduler.scheduled.size(), "every event attempted a flush schedule");
        assertEquals(9, scheduler.cancelled.size(), "every event after the first cancelled the pending flush");
        assertEquals(1, scheduler.pending.size(), "only ONE flush runnable is pending for the node");
        assertEquals(JIPipeParameterJournalCoalescer.PARAMETER_BURST_DEBOUNCE_MS, scheduler.lastDelayMs,
                "the flush is scheduled with the debounce constant");
        assertEquals(750, JIPipeParameterJournalCoalescer.PARAMETER_BURST_DEBOUNCE_MS,
                "the debounce constant is 750 ms and is not user-facing");

        scheduler.runPending(nodeUuid);

        assertEquals(1, journal.getSnapshots().size(), "the burst is exactly one entry");
        JIPipeHistoryEntry entry = (JIPipeHistoryEntry) journal.getSnapshots().get(0);
        assertFalse(entry.isPending(), "the entry is closed");
        assertEquals("Change parameters of node " + node.getDisplayName(), entry.getName(),
                "the entry is named after the node");
        assertEquals(contextA, entry.getCompartment(), "the entry is attributed to the node's compartment");
        assertEquals(Set.of(contextA), entry.getMemberContexts(), "the entry is a single-compartment change");
        assertEquals(1, entry.getDelta().getGraph().getNodeChanges().size(), "exactly one node change");
        assertEquals(nodeUuid.toString(), entry.getDelta().getGraph().getNodeChanges().get(0).getKey(),
                "the change is keyed by the node UUID");
        assertEquals("10", entry.getDelta().getGraph().getNodeChanges().get(0).getAfter().get("jipipe:node:name").asText(),
                "the after-state holds the last written value");

        // A second flush attempt is a no-op: the burst is consumed
        scheduler.runPending(nodeUuid);
        assertEquals(1, journal.getSnapshots().size(), "the consumed burst records nothing more");
    }

    /**
     * The burst captures the node's serialized state at the FIRST event (before) and at the
     * flush (after), so the entry's delta holds the pre-burst value first and the final
     * value last.
     */
    @Test
    void firstBeforeLastAfter() {
        JIPipeNodeInfo info = findInstantiableNodeInfo();
        assumeTrue(info != null, "no instantiable node type found in this environment");
        JIPipeProject project = new JIPipeProject();
        JIPipeProjectCompartment compartment = project.addCompartment("A");
        UUID contextA = compartment.getProjectCompartmentUUID();
        JIPipeProjectHistoryJournal journal = (JIPipeProjectHistoryJournal) project.getHistoryJournal();
        ManualBurstScheduler scheduler = new ManualBurstScheduler();
        attachManualCoalescer(project, scheduler);

        JIPipeGraphNode node = info.newInstance();
        node.setCustomName("0");
        UUID nodeUuid = project.getGraph().insertNode(node, contextA);

        node.setParameter("jipipe:node:name", "1");
        node.setParameter("jipipe:node:name", "2");
        node.setParameter("jipipe:node:name", "3");

        scheduler.runPending(nodeUuid);

        assertEquals(1, journal.getSnapshots().size(), "the burst is one entry");
        JIPipeHistoryEntry entry = (JIPipeHistoryEntry) journal.getSnapshots().get(0);
        JIPipeGraphElementChange change = entry.getDelta().getGraph().getNodeChanges().get(0);
        assertEquals(nodeUuid.toString(), change.getKey());
        assertEquals(JIPipeGraphElementChange.Type.Changed, change.getType(), "the change is a Changed node change");
        assertEquals("0", change.getBefore().get("jipipe:node:name").asText(),
                "the before tree holds the value at the first event of the burst");
        assertEquals("3", change.getAfter().get("jipipe:node:name").asText(),
                "the after tree holds the value at the flush");
    }

    /**
     * Interleaved bursts on two nodes produce two independent entries, each holding exactly
     * one node change (bursts are per node; a multi-node dialog session is several entries).
     */
    @Test
    void separateNodesProduceSeparateEntries() {
        JIPipeNodeInfo info = findInstantiableNodeInfo();
        assumeTrue(info != null, "no instantiable node type found in this environment");
        JIPipeProject project = new JIPipeProject();
        JIPipeProjectCompartment compartment = project.addCompartment("A");
        UUID contextA = compartment.getProjectCompartmentUUID();
        JIPipeProjectHistoryJournal journal = (JIPipeProjectHistoryJournal) project.getHistoryJournal();
        ManualBurstScheduler scheduler = new ManualBurstScheduler();
        attachManualCoalescer(project, scheduler);

        JIPipeGraphNode nodeA = info.newInstance();
        UUID nodeAUuid = project.getGraph().insertNode(nodeA, contextA);
        JIPipeGraphNode nodeB = info.newInstance();
        UUID nodeBUuid = project.getGraph().insertNode(nodeB, contextA);

        nodeA.setParameter("jipipe:node:name", "a1");
        nodeB.setParameter("jipipe:node:name", "b1");
        nodeA.setParameter("jipipe:node:name", "a2");
        nodeB.setParameter("jipipe:node:name", "b2");

        assertEquals(2, scheduler.pending.size(), "one pending flush per bursting node");

        scheduler.runAll();

        assertEquals(2, journal.getSnapshots().size(), "two entries, one per node");
        Map<UUID, JIPipeHistoryEntry> entryByNode = new LinkedHashMap<>();
        for (JIPipeHistoryJournalSnapshot snapshot : journal.getSnapshots()) {
            JIPipeHistoryEntry entry = (JIPipeHistoryEntry) snapshot;
            assertEquals(1, entry.getDelta().getGraph().getNodeChanges().size(), "each entry is single-node");
            entryByNode.put(UUID.fromString(entry.getDelta().getGraph().getNodeChanges().get(0).getKey()), entry);
        }
        assertTrue(entryByNode.containsKey(nodeAUuid) && entryByNode.containsKey(nodeBUuid),
                "one entry per burst node");
        assertEquals(contextA, entryByNode.get(nodeAUuid).getCompartment(), "A's entry is attributed to the compartment");
        assertEquals(contextA, entryByNode.get(nodeBUuid).getCompartment(), "B's entry is attributed to the compartment");
        assertEquals("a2", entryByNode.get(nodeAUuid).getDelta().getGraph().getNodeChanges().get(0).getAfter().get("jipipe:node:name").asText(),
                "A's entry holds A's last value");
        assertEquals("b2", entryByNode.get(nodeBUuid).getDelta().getGraph().getNodeChanges().get(0).getAfter().get("jipipe:node:name").asText(),
                "B's entry holds B's last value");
    }

    /**
     * A second event inside a burst cancels the pending flush and reschedules it, so exactly
     * ONE flush runnable stays pending and the whole burst closes into one entry when it runs.
     */
    @Test
    void rescheduleDebouncesTheFlush() {
        JIPipeNodeInfo info = findInstantiableNodeInfo();
        assumeTrue(info != null, "no instantiable node type found in this environment");
        JIPipeProject project = new JIPipeProject();
        JIPipeProjectCompartment compartment = project.addCompartment("A");
        UUID contextA = compartment.getProjectCompartmentUUID();
        JIPipeProjectHistoryJournal journal = (JIPipeProjectHistoryJournal) project.getHistoryJournal();
        ManualBurstScheduler scheduler = new ManualBurstScheduler();
        attachManualCoalescer(project, scheduler);

        JIPipeGraphNode node = info.newInstance();
        UUID nodeUuid = project.getGraph().insertNode(node, contextA);

        node.setParameter("jipipe:node:name", "first");
        assertEquals(1, scheduler.pending.size(), "the first event scheduled one flush");
        Runnable firstFlush = scheduler.pending.get(nodeUuid);
        assertNotNull(firstFlush);

        node.setParameter("jipipe:node:name", "second");
        assertEquals(1, scheduler.pending.size(), "the reschedule replaced the pending flush (debounce)");
        assertSame(firstFlush, scheduler.pending.get(nodeUuid), "the pending flush runnable is the same one, rescheduled");
        assertEquals(2, scheduler.scheduled.size(), "both events scheduled");
        assertEquals(1, scheduler.cancelled.size(), "the second event cancelled the pending flush once");

        scheduler.runPending(nodeUuid);

        assertEquals(1, journal.getSnapshots().size(), "the debounced burst is one entry");
        assertEquals("second", ((JIPipeHistoryEntry) journal.getSnapshots().get(0)).getDelta().getGraph().getNodeChanges().get(0)
                .getAfter().get("jipipe:node:name").asText(), "the entry holds the final value");
        assertTrue(scheduler.pending.isEmpty(), "nothing stays pending after the flush ran");
    }

    /**
     * An undo with an unflushed burst records the burst FIRST (the journal's flush hook) and
     * undoes it: Ctrl+Z undoes the typing, not the older structural entry, and the structural
     * entry stays on the undo stack.
     */
    @Test
    void undoFlushesTheBurstFirst() {
        JIPipeNodeInfo info = findInstantiableNodeInfo();
        assumeTrue(info != null, "no instantiable node type found in this environment");
        JIPipeProject project = new JIPipeProject();
        JIPipeProjectCompartment compartment = project.addCompartment("A");
        UUID contextA = compartment.getProjectCompartmentUUID();
        JIPipeProjectHistoryJournal journal = (JIPipeProjectHistoryJournal) project.getHistoryJournal();
        ManualBurstScheduler scheduler = new ManualBurstScheduler();
        attachManualCoalescer(project, scheduler);

        // E1: the structural add-node entry (its pending close folds in the typed name below)
        journal.snapshot("Add node", "adds the node", contextA, null);
        JIPipeGraphNode node = info.newInstance();
        node.setCustomName("Before");
        UUID nodeUuid = project.getGraph().insertNode(node, contextA);

        // The burst opens and is NOT flushed manually
        node.setParameter("jipipe:node:name", "Typed");

        // Closing the structural entry records the burst first (the flush hook runs at the
        // top of every snapshot): E1 closes (the added node), then the parameter entry is
        // recorded. The "Close" snapshot leaves a pending entry that folds away (empty
        // delta) at the undo below.
        journal.snapshot("Close", "", contextA, null);

        assertTrue(journal.undo(contextA), "the undo succeeds");

        assertEquals(2, journal.getSnapshots().size(),
                "the flush recorded the burst as one entry; the empty pending entry was discarded");
        assertEquals("Before", project.getGraph().getNodeByUUID(nodeUuid).getName(),
                "the undo applied the parameter entry: the node is back to its pre-burst state");
        JIPipeHistoryEntry e1 = (JIPipeHistoryEntry) journal.getSnapshots().get(0);
        assertSame(e1, journal.getNextUndoEntry(contextA), "E1 is still on the undo stack");
        JIPipeHistoryEntry parameterEntry = (JIPipeHistoryEntry) journal.getSnapshots().get(1);
        assertTrue(parameterEntry.isUndone(), "the flushed parameter entry is the one the undo applied");
        assertTrue(parameterEntry.getName().startsWith("Change parameters of node"),
                "the undone entry is the parameter entry");
    }

    /**
     * A burst on a node that is deleted before its flush writes no orphan entry and leaves
     * the stacks consistent: the journal-attributed removal first flushes the open burst
     * (the flush hook), and a plain removal leaves the burst to die silently at the flush
     * (recordDelta refuses or the node is gone). Undoing the removal brings the node back
     * with its typed parameters.
     */
    @Test
    void burstOnDeletedNodeWritesNothing() {
        JIPipeNodeInfo info = findInstantiableNodeInfo();
        assumeTrue(info != null, "no instantiable node type found in this environment");
        JIPipeProject project = new JIPipeProject();
        JIPipeProjectCompartment compartment = project.addCompartment("A");
        UUID contextA = compartment.getProjectCompartmentUUID();
        JIPipeProjectHistoryJournal journal = (JIPipeProjectHistoryJournal) project.getHistoryJournal();
        ManualBurstScheduler scheduler = new ManualBurstScheduler();
        attachManualCoalescer(project, scheduler);

        // Phase 1: the journal-attributed removal (snapshotBeforeRemoveNode + removeNode)
        journal.snapshot("Add node", "adds the node", contextA, null);
        JIPipeGraphNode node = info.newInstance();
        node.setCustomName("Before");
        UUID nodeUuid = project.getGraph().insertNode(node, contextA);
        node.setParameter("jipipe:node:name", "Typed");
        // The removal snapshot flushes the burst first (node still present: the parameter
        // entry is recorded), then opens the removal entry
        journal.snapshotBeforeRemoveNode(node, contextA);
        project.getGraph().removeNode(node, false);
        journal.snapshot("After removal", "", contextA, null);
        int entriesAfterRemoval = journal.getSnapshots().size();

        // The flush after the removal writes nothing (the burst was consumed by the flush
        // hook before the node vanished)
        project.flushParameterHistory();
        scheduler.runAll();
        assertEquals(entriesAfterRemoval, journal.getSnapshots().size(), "no new entry after the removal");

        // The stacks are consistent: undoing the removal restores the node with its typed
        // parameters (they were recorded as their own entry before the removal)
        assertTrue(journal.undo(contextA), "the removal entry is undoable");
        JIPipeGraphNode restored = project.getGraph().getNodeByUUID(nodeUuid);
        assertNotNull(restored, "the removal entry's undo brings the node back");
        assertEquals("Typed", restored.getName(), "the typed parameters survived the removal undo");

        // Phase 2: a plain (non-journal) removal with an open burst: the burst dies silently
        // at the flush (no entry, no exception)
        JIPipeGraphNode node2 = info.newInstance();
        UUID node2Uuid = project.getGraph().insertNode(node2, contextA);
        node2.setParameter("jipipe:node:name", "Vanished");
        assertEquals(1, scheduler.pending.size(), "the burst is pending");
        project.getGraph().removeNode(node2, false);
        int entriesBeforeFlush = journal.getSnapshots().size();
        scheduler.runPending(node2Uuid);
        assertEquals(entriesBeforeFlush, journal.getSnapshots().size(), "the burst of the deleted node writes nothing");
        assertTrue(scheduler.pending.isEmpty(), "the consumed burst's flush is no longer pending");
    }

    /**
     * While the journal applies a delta (undo/redo/restore), the coalescer ignores the
     * apply's own parameter events: no parameter entry is recorded from the apply.
     */
    @Test
    void echoSuppressionDuringApply() {
        JIPipeNodeInfo info = findInstantiableNodeInfo();
        assumeTrue(info != null, "no instantiable node type found in this environment");
        JIPipeProject project = new JIPipeProject();
        JIPipeProjectCompartment compartment = project.addCompartment("A");
        UUID contextA = compartment.getProjectCompartmentUUID();
        JIPipeProjectHistoryJournal journal = (JIPipeProjectHistoryJournal) project.getHistoryJournal();
        ManualBurstScheduler scheduler = new ManualBurstScheduler();
        attachManualCoalescer(project, scheduler);

        journal.snapshot("Add node", "adds the node", contextA, null);
        JIPipeGraphNode node = info.newInstance();
        node.setCustomName("Before");
        UUID nodeUuid = project.getGraph().insertNode(node, contextA);
        node.setParameter("jipipe:node:name", "Typed");
        journal.snapshot("Close", "", contextA, null);

        // The undo records the burst (flush hook) and then applies its inverse: a Changed
        // apply that replaces the node instance
        assertTrue(journal.undo(contextA), "the undo succeeds");
        assertEquals(2, journal.getSnapshots().size(), "the apply recorded no parameter entry of its own");
        assertEquals("Before", project.getGraph().getNodeByUUID(nodeUuid).getName(), "the node is back to its pre-burst state");

        // The redo re-applies the parameter entry (the forward Changed apply): still no echo
        assertTrue(journal.redo(contextA), "the redo succeeds");
        assertEquals(2, journal.getSnapshots().size(), "the redo recorded no parameter entry of its own");
        assertEquals("Typed", project.getGraph().getNodeByUUID(nodeUuid).getName(), "the node is back to its post-burst state");
    }

    /**
     * A node rename through the parameter system (key {@code jipipe:node:name}) is a
     * parameter entry: the delta carries the name change and the description names the key.
     */
    @Test
    void renameIsAParameterEntry() {
        JIPipeNodeInfo info = findInstantiableNodeInfo();
        assumeTrue(info != null, "no instantiable node type found in this environment");
        JIPipeProject project = new JIPipeProject();
        JIPipeProjectCompartment compartment = project.addCompartment("A");
        UUID contextA = compartment.getProjectCompartmentUUID();
        JIPipeProjectHistoryJournal journal = (JIPipeProjectHistoryJournal) project.getHistoryJournal();
        ManualBurstScheduler scheduler = new ManualBurstScheduler();
        attachManualCoalescer(project, scheduler);

        JIPipeGraphNode node = info.newInstance();
        node.setCustomName("Original");
        UUID nodeUuid = project.getGraph().insertNode(node, contextA);

        node.setParameter("jipipe:node:name", "Renamed");

        scheduler.runPending(nodeUuid);

        assertEquals(1, journal.getSnapshots().size(), "the rename burst is one entry");
        JIPipeHistoryEntry entry = (JIPipeHistoryEntry) journal.getSnapshots().get(0);
        JIPipeGraphElementChange change = entry.getDelta().getGraph().getNodeChanges().get(0);
        assertEquals(nodeUuid.toString(), change.getKey());
        assertEquals("Original", change.getBefore().get("jipipe:node:name").asText(), "the before name");
        assertEquals("Renamed", change.getAfter().get("jipipe:node:name").asText(), "the after name");
        assertTrue(entry.getDescription().contains("jipipe:node:name"), "the description lists the changed key");
    }

    /**
     * Saving the project flushes the open burst (the save funnel calls
     * {@code flushParameterHistory()}), so the entry exists without the debounce timer ever
     * firing.
     */
    @Test
    void saveFlushes(@TempDir Path tempDir) throws IOException {
        JIPipeNodeInfo info = findInstantiableNodeInfo();
        assumeTrue(info != null, "no instantiable node type found in this environment");
        JIPipeProject project = new JIPipeProject();
        JIPipeProjectCompartment compartment = project.addCompartment("A");
        UUID contextA = compartment.getProjectCompartmentUUID();
        JIPipeProjectHistoryJournal journal = (JIPipeProjectHistoryJournal) project.getHistoryJournal();

        JIPipeGraphNode node = info.newInstance();
        node.setCustomName("Before");
        UUID nodeUuid = project.getGraph().insertNode(node, contextA);

        // The burst opens on the project's built-in coalescer (the executor scheduler); the
        // timer never fires: the save flushes first
        node.setParameter("jipipe:node:name", "Saved");

        project.saveProject(tempDir.resolve("project.jip"), false);

        assertEquals(1, journal.getSnapshots().size(), "the save flushed the burst into one entry");
        JIPipeHistoryEntry entry = (JIPipeHistoryEntry) journal.getSnapshots().get(0);
        assertFalse(entry.isPending(), "the entry is closed");
        assertEquals("Change parameters of node " + node.getDisplayName(), entry.getName());
        assertEquals(contextA, entry.getCompartment(), "the entry is attributed to the node's compartment");
        assertEquals(nodeUuid.toString(), entry.getDelta().getGraph().getNodeChanges().get(0).getKey());
        assertEquals("Saved", entry.getDelta().getGraph().getNodeChanges().get(0).getAfter().get("jipipe:node:name").asText());
    }

    /**
     * With the journal disabled (max-entries 0) a burst still opens and flushes, but records
     * nothing (the coalescer has no max-entries logic of its own: recordDelta refuses). The
     * setting is restored in a finally.
     */
    @Test
    void maxEntriesZeroWritesNothing() {
        JIPipeNodeInfo info = findInstantiableNodeInfo();
        assumeTrue(info != null, "no instantiable node type found in this environment");
        JIPipeHistoryJournalApplicationSettings settings = JIPipeHistoryJournalApplicationSettings.getInstance();
        int previousMaxEntries = settings.getMaxEntries();
        try {
            settings.setMaxEntries(0);
            JIPipeProject project = new JIPipeProject();
            JIPipeProjectCompartment compartment = project.addCompartment("A");
            UUID contextA = compartment.getProjectCompartmentUUID();
            JIPipeProjectHistoryJournal journal = (JIPipeProjectHistoryJournal) project.getHistoryJournal();
            ManualBurstScheduler scheduler = new ManualBurstScheduler();
            attachManualCoalescer(project, scheduler);

            JIPipeGraphNode node = info.newInstance();
            UUID nodeUuid = project.getGraph().insertNode(node, contextA);

            node.setParameter("jipipe:node:name", "Changed");

            assertEquals(1, scheduler.pending.size(), "the burst opened (the coalescer has no max-entries logic)");
            scheduler.runPending(nodeUuid);

            assertTrue(journal.getSnapshots().isEmpty(), "the burst recorded nothing");
            assertTrue(journal.getNextUndoEntry(contextA) == null, "nothing was added to the undo stack");
            assertTrue(scheduler.pending.isEmpty(), "the burst is consumed");
            assertEquals("Changed", project.getGraph().getNodeByUUID(nodeUuid).getName(),
                    "the live graph is untouched (the parameter value stays)");
        } finally {
            settings.setMaxEntries(previousMaxEntries);
        }
    }
}
