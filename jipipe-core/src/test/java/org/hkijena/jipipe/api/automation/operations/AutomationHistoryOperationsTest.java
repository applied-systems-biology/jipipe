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

package org.hkijena.jipipe.api.automation.operations;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.api.JIPipeProgressInfo;
import org.hkijena.jipipe.api.automation.AutomationContext;
import org.hkijena.jipipe.api.automation.InstrumentationEventBus;
import org.hkijena.jipipe.api.automation.InstrumentationJobManager;
import org.hkijena.jipipe.api.automation.JIPipeAutomationAPI;
import org.hkijena.jipipe.api.automation.permissions.AutomationPermissionService;
import org.hkijena.jipipe.api.automation.permissions.AutomationPermissionState;
import org.hkijena.jipipe.api.compartments.algorithms.JIPipeProjectCompartment;
import org.hkijena.jipipe.api.history.JIPipeHistoryEntry;
import org.hkijena.jipipe.api.history.JIPipeHistoryJournalSnapshot;
import org.hkijena.jipipe.api.history.JIPipeProjectHistoryJournal;
import org.hkijena.jipipe.api.history.diff.JIPipeGraphDiffer;
import org.hkijena.jipipe.api.history.diff.JIPipeGraphElementChange;
import org.hkijena.jipipe.api.history.diff.JIPipeProjectDelta;
import org.hkijena.jipipe.api.history.diff.JIPipeProjectState;
import org.hkijena.jipipe.api.nodes.JIPipeGraphNode;
import org.hkijena.jipipe.api.nodes.JIPipeNodeInfo;
import org.hkijena.jipipe.api.project.JIPipeProject;
import org.hkijena.jipipe.plugins.settings.application.JIPipeHistoryJournalApplicationSettings;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Tests the read-only {@code list_history} and {@code diff_history} automation
 * operations: an agent compares its own history and the delta of a chosen entry
 * against the live state before deciding to undo. Both operations are pure
 * reads: they never close a pending entry, never flush, never move stacks, and
 * never touch the graph. The list's {@code compartment-id} filter follows the
 * same selector grammar as {@code undo}/{@code redo} (a named context to its
 * journal sentinel, otherwise a compartment reference via the
 * requireCompartment contract), with an absent selector meaning the merged
 * view of ALL journal entries. The diff returns the entry's state versus the
 * live state rendered through the journal's pinned
 * {@code jipipe-graph-delta} envelope; an unknown or foreign entry-id fails
 * with the journal's pinned strings verbatim (a failed execution, never an
 * invented message).
 */
public class AutomationHistoryOperationsTest {

    private static final ObjectMapper mapper = new ObjectMapper();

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

    /**
     * The merged view (no selector) lists every journal entry in creation
     * order, each with id, ISO-8601 timestamp, name, description, its primary
     * context UUID, and the pending/undone flags.
     */
    @Test
    void listHistoryReturnsEntriesInCreationOrder() {
        JIPipeNodeInfo info = findInstantiableNodeInfo();
        assumeTrue(info != null, "no instantiable node type found in this environment");
        JIPipeProject project = new JIPipeProject();
        JIPipeProjectCompartment compartment = project.addCompartment("Order");
        UUID context = compartment.getProjectCompartmentUUID();
        AutomationContext ctx = createContext(project);
        JIPipeProjectHistoryJournal journal = project.getHistoryJournal();

        // Two real mutations, each writing one attributed entry, in order; a
        // final no-op snapshot closes the second mutation's entry (its delta
        // is non-empty: the second node) and opens a pending entry of its own
        // (empty delta so far). The journal therefore holds three entries:
        // two closed mutation entries and one pending closing entry.
        JIPipeAutomationAPI.addNode(ctx, context.toString(), info.getId(), 0, 0);
        JIPipeAutomationAPI.addNode(ctx, context.toString(), info.getId(), 4, 0);
        journal.snapshot("Close", "closes the second entry", context, null);

        JsonNode result = new HistoryOperations.ListHistory().execute(ctx, mapper.createObjectNode());
        assertTrue(result.isArray(), "the result must be an array: " + result);
        assertEquals(3, result.size(), "all three entries are listed (merged view, no selector)");

        List<JIPipeHistoryEntry> snapshots = new ArrayList<>();
        for (JIPipeHistoryJournalSnapshot s : journal.getSnapshots()) {
            snapshots.add((JIPipeHistoryEntry) s);
        }
        for (int i = 0; i < 3; i++) {
            JsonNode entry = result.get(i);
            // The creation order: same ids as the journal's snapshot list
            assertEquals(snapshots.get(i).getId(), entry.get("id").asText(),
                    "the entries are listed in creation order");
            assertEquals(snapshots.get(i).getName(), entry.get("name").asText());
            assertEquals(i < 2 ? "Agent: add_node" : "Close", entry.get("name").asText());
            assertNotNull(entry.get("description"), "each entry carries its description");
            assertEquals(context.toString(), entry.get("context").asText(),
                    "the context field is the entry's primary compartment UUID");
            assertEquals(i == 2, entry.get("pending").asBoolean(),
                    "the two mutation entries are closed, the closing entry is pending");
            assertFalse(entry.get("undone").asBoolean(), "not-undone entries report undone=false");
            // The ISO-8601 timestamp matches the entry's creation time
            assertEquals(snapshots.get(i).getCreationTime().toString(),
                    entry.get("timestamp").asText(),
                    "the timestamp is the entry's creation time, ISO-8601");
            assertEquals(snapshots.get(i).getCreationTime(),
                    LocalDateTime.parse(entry.get("timestamp").asText()),
                    "the timestamp parses as ISO-8601 back to the creation time");
        }
    }

    /**
     * The compartment-id filter follows the undo/redo selector grammar: a
     * compartment reference keeps only the entries whose member contexts
     * include it, a named context resolves to its journal sentinel (not an
     * unknown-compartment refusal), and an unknown reference fails with the
     * requireCompartment contract (endpoint code 'invalid').
     */
    @Test
    void listHistoryFiltersByContext() {
        JIPipeNodeInfo info = findInstantiableNodeInfo();
        assumeTrue(info != null, "no instantiable node type found in this environment");
        JIPipeProject project = new JIPipeProject();
        JIPipeProjectCompartment a = project.addCompartment("A");
        JIPipeProjectCompartment b = project.addCompartment("B");
        AutomationContext ctx = createContext(project);

        // One entry per compartment, attributed to the compartment the mutation
        // wrote into
        JIPipeAutomationAPI.addNode(ctx, a.getProjectCompartmentUUID().toString(), info.getId(), 0, 0);
        JIPipeAutomationAPI.addNode(ctx, b.getProjectCompartmentUUID().toString(), info.getId(), 0, 0);

        JsonNode all = new HistoryOperations.ListHistory().execute(ctx, mapper.createObjectNode());
        assertEquals(2, all.size(), "the merged view lists both entries");

        JsonNode onlyA = new HistoryOperations.ListHistory().execute(ctx,
                mapper.createObjectNode().put("compartment-id", a.getProjectCompartmentUUID().toString()));
        assertEquals(1, onlyA.size(), "the A filter lists exactly the A entry");
        assertEquals("Agent: add_node", onlyA.get(0).get("name").asText());
        assertEquals(a.getProjectCompartmentUUID().toString(), onlyA.get(0).get("context").asText());

        // The named 'compartments' context resolves to the COMPARTMENTS_CONTEXT
        // sentinel (a real selector, not an unknown-compartment refusal) and
        // filters to the entries that belong to it: none in this scenario
        JsonNode none = new HistoryOperations.ListHistory().execute(ctx,
                mapper.createObjectNode().put("compartment-id", "compartments"));
        assertTrue(none.isArray(), "the result is an array for a named selector");
        assertEquals(0, none.size(), "no entry belongs to the COMPARTMENTS_CONTEXT in this scenario");

        // An unknown compartment reference fails with the requireCompartment
        // contract (an IllegalArgumentException, endpoint code 'invalid')
        IllegalArgumentException unknown = assertThrows(IllegalArgumentException.class,
                () -> new HistoryOperations.ListHistory().execute(ctx,
                        mapper.createObjectNode().put("compartment-id", "not-a-real-compartment")));
        assertTrue(unknown.getMessage().contains("Compartment not found"),
                "the unknown-compartment refusal uses the requireCompartment message: " + unknown.getMessage());
    }

    /**
     * The read-only contract (Review Focus): with a pending entry open AND
     * retention disabled (max-entries 0), list_history answers without closing
     * the pending entry, without flushing, and without moving any stack. The
     * pending entry is listed with "pending": true and a null delta; the
     * earlier real entry survives on the stack; and, once the NEXT journal
     * interaction closes the burst under 0 retention, it is discarded without
     * a delta (it never reaches the stacks).
     */
    @Test
    void listHistoryToleratesPendingEntryAndZeroRetention() {
        JIPipeNodeInfo info = findInstantiableNodeInfo();
        assumeTrue(info != null, "no instantiable node type found in this environment");
        JIPipeHistoryJournalApplicationSettings settings = JIPipeHistoryJournalApplicationSettings.getInstance();
        int previousMaxEntries = settings.getMaxEntries();
        JIPipeProject project = new JIPipeProject();
        JIPipeProjectCompartment compartment = project.addCompartment("Retention");
        UUID context = compartment.getProjectCompartmentUUID();
        AutomationContext ctx = createContext(project);
        JIPipeProjectHistoryJournal journal = project.getHistoryJournal();
        try {
            // A real entry with a delta, closed while retention is still > 0:
            // the agent's entry is closed by the next snapshot (non-empty
            // delta: the node) and registered on the stack, and that snapshot
            // leaves a pending entry of its own (empty delta so far)
            JIPipeAutomationAPI.addNode(ctx, context.toString(), info.getId(), 0, 0);
            journal.snapshot("Burst", "the pending entry (an open burst)", context, null);
            JIPipeHistoryEntry first = (JIPipeHistoryEntry) journal.getSnapshots().get(0);
            assertFalse(first.isPending(), "the first entry is closed (sanity)");
            assertSame(first, journal.getNextUndoEntry(context),
                    "the first entry is on the undo stack (sanity)");

            // Now disable retention while the pending entry is still open: it
            // stays open, because only the NEXT journal interaction closes
            // (and would discard) it. A mutation lands in the open burst.
            settings.setMaxEntries(0);
            project.getGraph().insertNode(info.newInstance(), context);

            // The read-only call must answer WITHOUT closing the pending entry
            JsonNode result = new HistoryOperations.ListHistory().execute(ctx, mapper.createObjectNode());
            assertTrue(result.isArray(), "the result must be an array: " + result);
            assertEquals(2, result.size(),
                    "the real entry and the pending entry are listed");
            assertEquals("Agent: add_node", result.get(0).get("name").asText());
            assertFalse(result.get(0).get("pending").asBoolean(), "the real entry is closed");
            assertEquals("Burst", result.get(1).get("name").asText());
            assertTrue(result.get(1).get("pending").asBoolean(),
                    "the pending entry is listed with pending=true");
            assertFalse(result.get(1).get("undone").asBoolean(), "the pending entry reports undone=false");

            // Nothing was changed by the call: the pending entry is still open
            // (not closed, no delta computed), the entry count is unchanged,
            // the stacks still hold exactly the first entry, and the graph is
            // untouched
            assertEquals(2, journal.getSnapshots().size(), "no entry was closed or added by the list call");
            assertSame(first, (JIPipeHistoryEntry) journal.getSnapshots().get(0),
                    "the real entry is still the first journal entry");
            assertTrue(((JIPipeHistoryEntry) journal.getSnapshots().get(1)).isPending(),
                    "the pending entry was not closed by the read-only call");
            assertSame(first, journal.getNextUndoEntry(context),
                    "the stacks are unchanged: the same entry is the next undo");
            assertEquals(2, project.getGraph().getGraphNodes().size(), "the graph is untouched");

            // And the 0-retention half: the NEXT journal interaction (the one
            // that actually closes) discards the pending entry without
            // computing a delta - the burst never reaches the stacks
            journal.snapshot("After", "closes and discards the burst under 0 retention", context, null);
            assertEquals(1, journal.getSnapshots().size(),
                    "only the real entry remains (the pending entry was discarded at 0 retention)");
            assertSame(first, (JIPipeHistoryEntry) journal.getSnapshots().get(0));
            assertSame(first, journal.getNextUndoEntry(context),
                    "the discarded burst never reached the stacks");
        } finally {
            settings.setMaxEntries(previousMaxEntries);
        }
    }

    /**
     * The envelope and content contract: the result for an entry-id is the
     * entry's state versus the live state, rendered through the journal's
     * pinned envelope (format jipipe-graph-delta, version 1, the graph and
     * compartment-graph sections), and the node changes match a hand-derived
     * delta.
     */
    @Test
    void diffHistoryReturnsTheJournalEnvelope() {
        JIPipeNodeInfo info = findInstantiableNodeInfo();
        assumeTrue(info != null, "no instantiable node type found in this environment");
        JIPipeProject project = new JIPipeProject();
        JIPipeProjectCompartment compartment = project.addCompartment("Diff");
        UUID context = compartment.getProjectCompartmentUUID();
        AutomationContext ctx = createContext(project);
        JIPipeProjectHistoryJournal journal = project.getHistoryJournal();

        // Pre-state: one seed node (not journaled)
        JIPipeGraphNode seed = info.newInstance();
        project.getGraph().insertNode(seed, context);
        JIPipeProjectState pre1 = JIPipeProjectState.capture(project);

        // Entry 1: add node1 (its own delta = "node1 added"). Entry 2: add
        // node2 (closes entry 1). A final no-op snapshot closes entry 2
        // (its delta = "node2 added") and opens a pending entry of its own
        // (empty delta so far), so BOTH entries are on the stack. The pure
        // walk of entry 1 folds the inverse of entry 2 and of entry 1 to its
        // PRE-state (seed only, the same state a restore to it would apply),
        // and the diff against the live state (seed + node1 + node2) is
        // "node1 added" and "node2 added".
        String node1Alias = JIPipeAutomationAPI.addNode(ctx, context.toString(), info.getId(), 0, 0);
        String node2Alias = JIPipeAutomationAPI.addNode(ctx, context.toString(), info.getId(), 4, 0);
        journal.snapshot("Close", "closes the second entry", context, null);
        JIPipeProjectState live = JIPipeProjectState.capture(project);

        // The merged list carries entry 1 (closed) and its id
        JsonNode list = new HistoryOperations.ListHistory().execute(ctx, mapper.createObjectNode());
        assertEquals(3, list.size(), "all three entries are listed (two closed, one pending)");
        assertFalse(list.get(0).get("pending").asBoolean(), "entry 1 is closed");
        assertFalse(list.get(1).get("pending").asBoolean(), "entry 2 is closed");
        String entry1Id = list.get(0).get("id").asText();

        JsonNode result = new HistoryOperations.DiffHistory().execute(ctx,
                mapper.createObjectNode().put("entry-id", entry1Id));

        // The pinned journal envelope, verbatim
        assertEquals("jipipe-graph-delta", result.get("format").asText(),
                "the envelope format is the journal's pinned identifier");
        assertEquals(1, result.get("version").asInt(), "the envelope version is 1");
        assertTrue(result.get("graph").has("nodes") && result.get("graph").has("edges"),
                "the envelope carries the graph section (nodes and edges arrays)");
        assertTrue(result.get("compartment-graph").has("nodes") && result.get("compartment-graph").has("edges"),
                "the envelope carries the compartment-graph section");

        // The hand-derived delta: entry 1's state (its pre-state, seed only)
        // versus the live state is exactly the addition of node1 and node2
        JIPipeProjectDelta expected = JIPipeGraphDiffer.diff(pre1, live);
        assertEquals(2, expected.getGraph().getNodeChanges().size(),
                "the hand-derived delta has exactly two node changes (sanity)");
        assertTrue(expected.getGraph().getNodeChanges().stream()
                        .allMatch(c -> c.getType() == JIPipeGraphElementChange.Type.Added),
                "the hand-derived changes are both additions");
        String node1Uuid = project.getGraph().getUUIDOf(project.getGraph().findNode(node1Alias)).toString();
        String node2Uuid = project.getGraph().getUUIDOf(project.getGraph().findNode(node2Alias)).toString();
        assertEquals(List.of(node1Uuid, node2Uuid),
                expected.getGraph().getNodeChanges().stream()
                        .map(JIPipeGraphElementChange::getKey)
                        .toList(),
                "the hand-derived delta adds node1 and node2 (sanity)");
        JsonNode nodes = result.get("graph").get("nodes");
        assertEquals(expected.getGraph().getNodeChanges().size(), nodes.size(),
                "the envelope's node changes match the hand-derived delta count");
        assertEquals(node1Uuid, nodes.get(0).get("uuid").asText(),
                "the envelope names node1 first (state order)");
        assertEquals(node2Uuid, nodes.get(1).get("uuid").asText(),
                "the envelope names node2 second (state order)");
        for (JsonNode change : nodes) {
            assertEquals("added", change.get("change").asText(),
                    "the envelope's change type is the pinned lowercase spelling 'added'");
            assertTrue(change.get("after").isObject(), "the added node carries its after-state");
            assertTrue(change.get("before").isNull(), "the added node has no before-state");
        }
        assertTrue(result.get("compartment-graph").get("nodes").isEmpty(),
                "no compartment-graph changes");
    }

    /**
     * Both operations are read-only: isReadOnly() is true, so the permission
     * service resolves them to Allow by default (the category fallback), with
     * no Ask gate. The Allow assertion lives here per the pre-flight ruling
     * (Task 5 deferred it: list_history was not yet a real operation there).
     */
    @Test
    void readOnlyOperationsResolveAllowByDefault() {
        AutomationPermissionService service = new AutomationPermissionService();
        assertTrue(new HistoryOperations.ListHistory().isReadOnly(), "list_history is read-only");
        assertTrue(new HistoryOperations.DiffHistory().isReadOnly(), "diff_history is read-only");
        assertFalse(new HistoryOperations.ListHistory().requiresEdt(),
                "list_history is a pure read: it does not require the EDT (matches query_graph)");
        assertFalse(new HistoryOperations.DiffHistory().requiresEdt(),
                "diff_history is a pure read: it does not require the EDT (matches query_graph)");
        assertEquals(AutomationPermissionState.Allow,
                service.resolve(new HistoryOperations.ListHistory(), "project-a"),
                "list_history is read-only and must resolve Allow by default");
        assertEquals(AutomationPermissionState.Allow,
                service.resolve(new HistoryOperations.DiffHistory(), "project-a"),
                "diff_history is read-only and must resolve Allow by default");
    }

    /**
     * An unknown or foreign entry-id fails with the journal's pinned strings
     * verbatim (a failed execution, never an invented message). The operation
     * looks up the id in its own journal, so an unknown id (well-formed, no
     * such entry here) and a foreign id (an entry of a different journal) both
     * miss the lookup and carry the "not part of the journal" string; the
     * journal's object-level guard carries the "does not belong to this
     * journal" string for a foreign ENTRY OBJECT, the same distinction
     * goToSnapshot makes.
     */
    @Test
    void diffHistoryRefusesUnknownAndForeign() {
        JIPipeNodeInfo info = findInstantiableNodeInfo();
        assumeTrue(info != null, "no instantiable node type found in this environment");
        JIPipeProject project = new JIPipeProject();
        AutomationContext ctx = createContext(project);

        // Unknown id (well-formed, no such entry in this journal)
        IllegalStateException unknown = assertThrows(IllegalStateException.class,
                () -> new HistoryOperations.DiffHistory().execute(ctx, mapper.createObjectNode()
                        .put("entry-id", UUID.randomUUID().toString())));
        assertEquals("the entry is not part of the journal", unknown.getMessage(),
                "the unknown-entry refusal is the journal's pinned string, verbatim");

        // Foreign id: a perfectly good entry of a DIFFERENT journal, passed as
        // an id to this journal's operation - the lookup misses, so the same
        // "not part" string applies
        JIPipeProject other = new JIPipeProject();
        JIPipeProjectCompartment otherCompartment = other.addCompartment("Other");
        JIPipeAutomationAPI.addNode(createContext(other),
                otherCompartment.getProjectCompartmentUUID().toString(), info.getId(), 0, 0);
        JIPipeHistoryEntry foreignEntry = (JIPipeHistoryEntry) other.getHistoryJournal().getSnapshots().get(0);

        IllegalStateException foreignById = assertThrows(IllegalStateException.class,
                () -> new HistoryOperations.DiffHistory().execute(ctx,
                        mapper.createObjectNode().put("entry-id", foreignEntry.getId())));
        assertEquals("the entry is not part of the journal", foreignById.getMessage(),
                "a foreign entry id (an entry of a different journal) misses this journal's lookup: "
                        + "the pinned 'not part' string");

        // The journal's object-level guard (what the operation delegates to):
        // a foreign ENTRY OBJECT is refused with the other pinned string,
        // exactly as goToSnapshot distinguishes the two cases
        IllegalStateException foreignByObject = assertThrows(IllegalStateException.class,
                () -> project.getHistoryJournal().diffToCurrent(foreignEntry));
        assertEquals("the entry does not belong to this journal", foreignByObject.getMessage(),
                "the foreign-entry refusal is the journal's pinned string, verbatim");
    }
}
