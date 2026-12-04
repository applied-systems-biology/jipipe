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
import org.hkijena.jipipe.api.history.JIPipeProjectHistoryJournal;
import org.hkijena.jipipe.api.history.diff.JIPipeGraphDiffer;
import org.hkijena.jipipe.api.history.diff.JIPipeProjectDelta;
import org.hkijena.jipipe.api.history.diff.JIPipeProjectState;
import org.hkijena.jipipe.api.history.persistent.JIPipePersistentHistory;
import org.hkijena.jipipe.api.history.persistent.JIPipePersistentHistoryEntry;
import org.hkijena.jipipe.api.history.persistent.JIPipePersistentSnapshots;
import org.hkijena.jipipe.api.history.persistent.JIPipeSnapshotRestorer;
import org.hkijena.jipipe.api.nodes.JIPipeGraphNode;
import org.hkijena.jipipe.api.nodes.JIPipeNodeInfo;
import org.hkijena.jipipe.api.project.JIPipeProject;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.UUID;
import java.util.zip.ZipFile;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Tests the agent surface of the persistent document history (wave D, #1419, task 5):
 * the {@code snapshot} operation (a read-only bookmark that appends a full-state document
 * snapshot, queued for the first save on an unsaved project), the {@code list_history}
 * extension (a {@code source: "session" | "document"} field on every entry, with an absent
 * selector merging both histories in timestamp order and an explicit selector listing
 * session entries only), and the {@code diff_history} extension (document snapshot ids,
 * plus an optional {@code against-entry-id} for a uniform state-vs-state pair diff).
 * <p>
 * Headless: real projects saved through the real {@code saveProject(Path, true)} funnel
 * (the JIPX writer appends the persistent history), the real journal and the real
 * restorer, public API only, no reflection, no Swing.
 */
public class AutomationSnapshotOperationsTest {

    @TempDir
    Path tmp;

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
     * Finds the merged-list entry with the given id, or null.
     */
    private static JsonNode findEntry(JsonNode list, String id) {
        for (JsonNode entry : list) {
            if (entry.has("id") && id.equals(entry.get("id").asText())) {
                return entry;
            }
        }
        return null;
    }

    /**
     * The index of the merged-list entry with the given id, or -1 when absent.
     */
    private static int indexOf(JsonNode list, String id) {
        int index = 0;
        for (JsonNode entry : list) {
            if (entry.has("id") && id.equals(entry.get("id").asText())) {
                return index;
            }
            index++;
        }
        return -1;
    }

    // ---------------------------------------------------------------------
    // 1. snapshotSchemaIsClosedAndDocumentsDefaults
    // ---------------------------------------------------------------------

    /**
     * The schema is a closed object with the two optional string parameters, documents the
     * "Agent snapshot" label default, declares no required property, and the operation is
     * read-only (Design decision 11) but EDT-bound (it serializes the live project graph).
     */
    @Test
    void snapshotSchemaIsClosedAndDocumentsDefaults() {
        JsonNode schema = new HistoryOperations.Snapshot().getInputSchema();
        assertEquals("object", schema.get("type").asText(), "the input schema must be an object");
        assertFalse(schema.get("additionalProperties").asBoolean(),
                "the schema must be closed (additionalProperties false)");

        JsonNode label = schema.get("properties").get("label");
        assertNotNull(label, "the schema must declare the label property");
        assertEquals("string", label.get("type").asText());
        assertTrue(label.get("description").asText().contains("Agent snapshot"),
                "the label description must document the default: " + label.get("description").asText());

        JsonNode description = schema.get("properties").get("description");
        assertNotNull(description, "the schema must declare the description property");
        assertEquals("string", description.get("type").asText());
        assertFalse(description.get("description").asText().isBlank(),
                "the description property must carry a description");

        JsonNode required = schema.get("required");
        boolean hasRequired = required != null && required.isArray() && !required.isEmpty();
        assertFalse(hasRequired, "both parameters are optional");

        HistoryOperations.Snapshot op = new HistoryOperations.Snapshot();
        assertTrue(op.isReadOnly(), "snapshot is read-only (Design decision 11)");
        assertTrue(op.requiresEdt(), "snapshot serializes the live project graph, so it is EDT-bound like the mutating ops");
    }

    // ---------------------------------------------------------------------
    // 2. snapshotWritesADocumentEntry
    // ---------------------------------------------------------------------

    /**
     * The operation appends a document snapshot to the project's persistent history: the
     * returned snapshot-id is a new store entry (label default "Agent snapshot", description
     * absent), it is already materialized (diffable), and list_history renders it with
     * source "document" and no session-only fields. A project that already has a saved .jipx
     * container reports queued=false.
     */
    @Test
    void snapshotWritesADocumentEntry() throws Exception {
        JIPipeNodeInfo info = findInstantiableNodeInfo();
        assumeTrue(info != null, "no instantiable node type found in this environment");
        JIPipeProject project = new JIPipeProject();
        JIPipeProjectCompartment compartment = project.addCompartment("Snapshot");
        JIPipeGraphNode node = info.newInstance();
        project.getGraph().insertNode(node, compartment.getProjectCompartmentUUID());
        // A saved .jipx container, so the snapshot appends to an existing manifest (queued=false)
        project.saveProject(tmp.resolve("snapshot-writes.jipx"), true);
        AutomationContext ctx = createContext(project);
        JIPipePersistentHistory store = project.getPersistentHistory();
        int before = store.getEntries().size();
        assertTrue(before >= 1, "the save appended at least one entry (sanity)");

        JsonNode result = new HistoryOperations.Snapshot().execute(ctx, mapper.createObjectNode());
        String snapshotId = result.get("snapshot-id").asText();
        assertFalse(snapshotId.isBlank(), "the result carries the snapshot id: " + result);
        assertFalse(result.get("queued").asBoolean(),
                "a project with a saved .jipx container reports queued=false: " + result);

        // The store gained exactly the entry; the defaults per Design decision 9
        assertEquals(before + 1, store.getEntries().size(), "the snapshot appended exactly one document entry");
        JIPipePersistentHistoryEntry entry = store.getEntryById(snapshotId);
        assertNotNull(entry, "the returned id resolves in the store");
        assertEquals("Agent snapshot", entry.getLabel(), "the label defaults to 'Agent snapshot'");
        assertNull(entry.getDescription(), "the description is absent by default");
        assertNotNull(store.getEntryContent(entry), "the snapshot is materialized (diffable)");

        // list_history renders it as a document entry with the documented shape
        JsonNode list = new HistoryOperations.ListHistory().execute(ctx, mapper.createObjectNode());
        JsonNode doc = findEntry(list, snapshotId);
        assertNotNull(doc, "list_history lists the new document entry");
        assertEquals("document", doc.get("source").asText(), "the entry's source is 'document'");
        assertEquals("Agent snapshot", doc.get("name").asText(), "the label renders as the entry name");
        assertTrue(doc.has("timestamp") && !doc.get("timestamp").asText().isBlank(),
                "the document entry carries a timestamp");
        assertFalse(doc.has("context"), "the document entry carries no session 'context'");
        assertFalse(doc.has("pending"), "the document entry carries no session 'pending'");
        assertFalse(doc.has("undone"), "the document entry carries no session 'undone'");
    }

    // ---------------------------------------------------------------------
    // 3. snapshotOnUnsavedProjectQueues
    // ---------------------------------------------------------------------

    /**
     * A snapshot taken on a project with no saved .jipx container yet reports queued=true
     * (the snapshot lands with the first save). After a real save, the container manifest
     * holds the agent snapshot BEFORE the save's own "Saved" entry (the Task 3 writer's
     * pinned ordering).
     */
    @Test
    void snapshotOnUnsavedProjectQueues() throws Exception {
        JIPipeNodeInfo info = findInstantiableNodeInfo();
        assumeTrue(info != null, "no instantiable node type found in this environment");
        Path target = tmp.resolve("unsaved-snapshot.jipx"); // does not exist yet
        JIPipeProject project = new JIPipeProject(); // no project file: unsaved
        JIPipeProjectCompartment compartment = project.addCompartment("Queue");
        JIPipeGraphNode node = info.newInstance();
        project.getGraph().insertNode(node, compartment.getProjectCompartmentUUID());
        AutomationContext ctx = createContext(project);
        JIPipePersistentHistory store = project.getPersistentHistory();
        assertTrue(store.getEntries().isEmpty(), "the store starts empty (sanity)");

        JsonNode result = new HistoryOperations.Snapshot().execute(ctx, mapper.createObjectNode());
        assertTrue(result.get("queued").asBoolean(),
                "an unsaved project has no .jipx container yet, so the snapshot is queued: " + result);
        String snapshotId = result.get("snapshot-id").asText();
        // The entry is already visible in the in-memory store (diffable before the save)
        assertEquals(1, store.getEntries().size(), "the snapshot is a store entry now");
        assertNotNull(store.getEntryContent(store.getEntryById(snapshotId)),
                "the queued snapshot is materialized (a diff_history on it works before the save)");

        // The real writer save: it appends the queued snapshot first, then its own entry
        project.saveProject(target, true);
        try (ZipFile zip = new ZipFile(target.toFile())) {
            JsonNode manifest = mapper.readTree(zip.getInputStream(zip.getEntry("history/manifest.json")));
            JsonNode entries = manifest.path("entries");
            assertEquals(2, entries.size(), "the manifest holds the agent snapshot and the save's entry: " + entries);
            assertEquals(snapshotId, entries.get(0).path("id").asText(),
                    "the agent snapshot lands BEFORE the save's own entry");
            assertEquals("Agent snapshot", entries.get(0).path("label").asText(),
                    "the queued entry keeps its label");
            assertEquals("Saved", entries.get(1).path("label").asText(),
                    "the save's own entry follows");
        }
    }

    // ---------------------------------------------------------------------
    // 4. snapshotPermissionResolvesAllow
    // ---------------------------------------------------------------------

    /**
     * The permission pin (Design decision 11): snapshot is read-only, so the permission
     * service resolves it to Allow by default (the category fallback), with no Ask gate.
     */
    @Test
    void snapshotPermissionResolvesAllow() {
        AutomationPermissionService service = new AutomationPermissionService();
        HistoryOperations.Snapshot op = new HistoryOperations.Snapshot();
        assertTrue(op.isReadOnly(), "snapshot is read-only");
        assertEquals(AutomationPermissionState.Allow,
                service.resolve(op, "project-a"),
                "a read-only operation must resolve Allow by default");
    }

    // ---------------------------------------------------------------------
    // 5. listHistoryMergesSessionAndDocument
    // ---------------------------------------------------------------------

    /**
     * With an absent selector, list_history merges the session journal and the document
     * history in TRUE timestamp order (an interleave, not a block concatenation): a
     * document snapshot, then a session entry, then a second document snapshot, and the
     * merged list must place the session entry STRICTLY BETWEEN the two document entries
     * (its timestamp is between theirs). Every entry carries a source field, the session
     * entry keeps its session-only fields, and the array is strictly increasing in
     * timestamp.
     * <p>
     * The session entry is created with a single {@code journal.snapshot} call (no prior
     * pending entry), so it is the ONE session entry in the merged view and its position
     * is unambiguous: index 1 of 3. A block concatenation (all session rows, then all
     * document rows, or the reverse) would put the session entry at an end, not the middle.
     */
    @Test
    void listHistoryMergesSessionAndDocument() throws Exception {
        JIPipeProject project = new JIPipeProject();
        JIPipeProjectCompartment compartment = project.addCompartment("Merge");
        UUID context = compartment.getProjectCompartmentUUID();
        AutomationContext ctx = createContext(project);
        JIPipeProjectHistoryJournal journal = project.getHistoryJournal();
        JIPipePersistentHistory store = project.getPersistentHistory();

        // A true interleave: document snapshot, then session entry, then a second
        // document snapshot. The session entry's timestamp lands BETWEEN the two
        // document timestamps, so a correct merge places it between them. The
        // sleeps force the clock (millisecond resolution) to advance between
        // captures, so the three timestamps are strictly increasing (a tie would
        // let the stable sort place the session entry at an end).
        JsonNode doc1 = new HistoryOperations.Snapshot().execute(ctx, mapper.createObjectNode().put("label", "Doc one"));
        String doc1Id = doc1.get("snapshot-id").asText();
        LocalDateTime doc1Time = store.getEntries().get(store.getEntries().size() - 1).getTimestamp();
        Thread.sleep(2);
        journal.snapshot("Session", "a session entry between two document snapshots", context, null);
        JIPipeHistoryEntry sessionEntry = (JIPipeHistoryEntry) journal.getSnapshots().get(0);
        LocalDateTime sessionTime = sessionEntry.getCreationTime();
        Thread.sleep(2);
        JsonNode doc2 = new HistoryOperations.Snapshot().execute(ctx, mapper.createObjectNode().put("label", "Doc two"));
        String doc2Id = doc2.get("snapshot-id").asText();
        LocalDateTime doc2Time = store.getEntries().get(store.getEntries().size() - 1).getTimestamp();
        // The timestamps must be strictly ordered, or the interleave is not observable.
        assertTrue(doc1Time.isBefore(sessionTime) && sessionTime.isBefore(doc2Time),
                "the three entries must have strictly increasing timestamps so the interleave is observable: "
                        + doc1Time + " < " + sessionTime + " < " + doc2Time);

        JsonNode merged = new HistoryOperations.ListHistory().execute(ctx, mapper.createObjectNode());
        assertEquals(3, merged.size(),
                "the merged view lists every session and document entry: " + merged);

        // The interleave: the session entry sorts BETWEEN the two document entries.
        int indexDoc1 = indexOf(merged, doc1Id);
        int indexSession = indexOf(merged, sessionEntry.getId());
        int indexDoc2 = indexOf(merged, doc2Id);
        assertEquals(0, indexDoc1, "the first document entry comes first: " + merged);
        assertEquals(1, indexSession, "the session entry sorts BETWEEN the document entries: " + merged);
        assertEquals(2, indexDoc2, "the second document entry comes last: " + merged);

        // Every entry carries a valid source; the session entry keeps its
        // session-only fields; the array is strictly increasing in timestamp.
        LocalDateTime previous = null;
        for (JsonNode entry : merged) {
            assertTrue(entry.has("source") && (entry.get("source").asText().equals("session")
                    || entry.get("source").asText().equals("document")),
                    "every merged entry carries a valid source: " + entry);
            if (entry.get("source").asText().equals("session")) {
                assertTrue(entry.has("pending") && entry.has("undone"),
                        "the session entry keeps its session-only fields: " + entry);
            }
            LocalDateTime timestamp = LocalDateTime.parse(entry.get("timestamp").asText());
            if (previous != null) {
                assertTrue(timestamp.isAfter(previous),
                        "the merged view is strictly increasing in timestamp: " + entry.get("timestamp"));
            }
            previous = timestamp;
        }

        JsonNode doc1Node = findEntry(merged, doc1Id);
        assertEquals("document", doc1Node.get("source").asText(), "the first document entry is tagged 'document'");
        assertEquals("Doc one", doc1Node.get("name").asText(), "the document entry renders its label");
        JsonNode doc2Node = findEntry(merged, doc2Id);
        assertEquals("document", doc2Node.get("source").asText(), "the second document entry is tagged 'document'");
        assertEquals("Doc two", doc2Node.get("name").asText(), "the second document entry renders its label");
    }

    // ---------------------------------------------------------------------
    // 6. listHistoryWithSelectorListsSessionOnly
    // ---------------------------------------------------------------------

    /**
     * An explicit compartment-id selector lists SESSION entries only: the document snapshot
     * (which is not context-scoped) is excluded. The merged view (no selector) still lists
     * both, so the selector is the discriminator.
     */
    @Test
    void listHistoryWithSelectorListsSessionOnly() throws Exception {
        JIPipeNodeInfo info = findInstantiableNodeInfo();
        assumeTrue(info != null, "no instantiable node type found in this environment");
        JIPipeProject project = new JIPipeProject();
        JIPipeProjectCompartment compartment = project.addCompartment("Selector");
        UUID context = compartment.getProjectCompartmentUUID();
        AutomationContext ctx = createContext(project);
        JIPipeProjectHistoryJournal journal = project.getHistoryJournal();

        JIPipeAutomationAPI.addNode(ctx, context.toString(), info.getId(), 0, 0);
        journal.snapshot("Close", "closes the agent entry", context, null);
        String sessionEntryId = ((JIPipeHistoryEntry) journal.getSnapshots().get(0)).getId();
        String docEntryId = new HistoryOperations.Snapshot().execute(ctx, mapper.createObjectNode())
                .get("snapshot-id").asText();

        // The merged view has both
        JsonNode merged = new HistoryOperations.ListHistory().execute(ctx, mapper.createObjectNode());
        assertNotNull(findEntry(merged, sessionEntryId), "the merged view lists the session entry");
        assertNotNull(findEntry(merged, docEntryId), "the merged view lists the document entry");

        // The explicit selector lists session entries only
        JsonNode sessionOnly = new HistoryOperations.ListHistory().execute(ctx,
                mapper.createObjectNode().put("compartment-id", context.toString()));
        assertEquals(1, sessionOnly.size(), "the compartment selector lists exactly the session entry: " + sessionOnly);
        assertEquals(sessionEntryId, sessionOnly.get(0).get("id").asText());
        assertEquals("session", sessionOnly.get(0).get("source").asText());
        assertNull(findEntry(sessionOnly, docEntryId),
                "the document snapshot is excluded from the compartment-filtered view (it is not context-scoped)");
    }

    // ---------------------------------------------------------------------
    // 7. diffHistoryAcceptsDocumentId
    // ---------------------------------------------------------------------

    /**
     * A document snapshot id resolves to the restorer's diffAgainstLive (not the session
     * journal's diffToCurrent, which would refuse a non-session id). The result is the
     * documented envelope, matching the restorer's own delta verbatim.
     */
    @Test
    void diffHistoryAcceptsDocumentId() throws Exception {
        JIPipeNodeInfo info = findInstantiableNodeInfo();
        assumeTrue(info != null, "no instantiable node type found in this environment");
        Path target = tmp.resolve("doc-diff.jipx");
        JIPipeProject project = new JIPipeProject();
        JIPipeProjectCompartment compartment = project.addCompartment("DocDiff");
        AutomationContext ctx = createContext(project);

        // A seed node, then a real save: the "Saved" document entry is the snapshot
        JIPipeGraphNode seed = info.newInstance();
        project.getGraph().insertNode(seed, compartment.getProjectCompartmentUUID());
        project.saveProject(target, true);
        JIPipePersistentHistory store = project.getPersistentHistory();
        JIPipePersistentHistoryEntry saved = store.getEntries().get(0);
        assertEquals("Saved", saved.getLabel(), "the save appended its 'Saved' entry (sanity)");

        // A mutation after the save: the live state now differs from the snapshot
        JIPipeGraphNode added = info.newInstance();
        UUID addedUuid = project.getGraph().insertNode(added, compartment.getProjectCompartmentUUID());

        // The documented envelope, matching the restorer's own delta
        JsonNode result = new HistoryOperations.DiffHistory().execute(ctx,
                mapper.createObjectNode().put("entry-id", saved.getId()));
        assertEquals("jipipe-graph-delta", result.get("format").asText(),
                "the envelope format is the pinned identifier");
        assertEquals(1, result.get("version").asInt(), "the envelope version is 1");
        JIPipeProjectDelta expected = new JIPipeSnapshotRestorer(store).diffAgainstLive(project, saved);
        assertEquals(expected.toJson(), result, "the document-id diff equals restorer.diffAgainstLive");
        JsonNode nodes = result.get("graph").get("nodes");
        assertEquals(1, nodes.size(), "the delta names exactly the post-save addition: " + result);
        assertEquals(addedUuid.toString(), nodes.get(0).get("uuid").asText(),
                "the delta is the added node (the live state vs the snapshot)");
        assertEquals("added", nodes.get(0).get("change").asText(), "the change type is the pinned 'added'");
    }

    // ---------------------------------------------------------------------
    // 8. diffHistoryBetweenTwoSnapshots
    // ---------------------------------------------------------------------

    /**
     * Two document snapshot ids produce a uniform state-vs-state pair diff (document-document):
     * each state is assembled from its objects, and the delta is diff(stateA, stateB). The
     * result matches the hand-derived uniform materialization verbatim.
     */
    @Test
    void diffHistoryBetweenTwoSnapshots() throws Exception {
        JIPipeNodeInfo info = findInstantiableNodeInfo();
        assumeTrue(info != null, "no instantiable node type found in this environment");
        Path target = tmp.resolve("two-snapshots.jipx");
        JIPipeProject project = new JIPipeProject();
        JIPipeProjectCompartment compartment = project.addCompartment("TwoSnaps");
        AutomationContext ctx = createContext(project);
        JIPipePersistentHistory store = project.getPersistentHistory();

        // State 1: a seed node, saved (document snapshot 1)
        JIPipeGraphNode seed = info.newInstance();
        project.getGraph().insertNode(seed, compartment.getProjectCompartmentUUID());
        project.saveProject(target, true);
        JIPipePersistentHistoryEntry snap1 = store.getEntries().get(0);

        // State 2: add a node, then take an agent snapshot (document snapshot 2)
        JIPipeGraphNode added = info.newInstance();
        UUID addedUuid = project.getGraph().insertNode(added, compartment.getProjectCompartmentUUID());
        JsonNode snapshotResult = new HistoryOperations.Snapshot().execute(ctx, mapper.createObjectNode());
        JIPipePersistentHistoryEntry snap2 = store.getEntryById(snapshotResult.get("snapshot-id").asText());
        assertNotNull(snap2, "the second snapshot is a store entry");
        assertEquals(2, store.getEntries().size(), "the store holds both snapshots");

        JsonNode result = new HistoryOperations.DiffHistory().execute(ctx,
                mapper.createObjectNode().put("entry-id", snap1.getId()).put("against-entry-id", snap2.getId()));
        assertEquals("jipipe-graph-delta", result.get("format").asText(), "the pair diff is the documented envelope");
        JIPipeSnapshotRestorer restorer = new JIPipeSnapshotRestorer(store);
        JIPipeProjectDelta expected = JIPipeGraphDiffer.diff(restorer.assembleState(snap1), restorer.assembleState(snap2));
        assertEquals(expected.toJson(), result, "the pair diff matches the uniform state materialization");
        JsonNode nodes = result.get("graph").get("nodes");
        assertEquals(1, nodes.size(), "the pair diff is exactly the node added between the two snapshots");
        assertEquals(addedUuid.toString(), nodes.get(0).get("uuid").asText(),
                "snap2 (the later state) adds the node relative to snap1");
        assertEquals("added", nodes.get(0).get("change").asText(), "the change is relative to snap1 as the before-state");
    }

    // ---------------------------------------------------------------------
    // 9. diffHistorySessionVsDocument
    // ---------------------------------------------------------------------

    /**
     * A mixed session-document pair diff: the session entry's state is folded from a live
     * capture (fold(live, diffToCurrent(entry), false), the journal's own usage), the document
     * entry's state is assembled from its objects, and the delta is diff(stateA, stateB).
     */
    @Test
    void diffHistorySessionVsDocument() throws Exception {
        JIPipeNodeInfo info = findInstantiableNodeInfo();
        assumeTrue(info != null, "no instantiable node type found in this environment");
        JIPipeProject project = new JIPipeProject();
        JIPipeProjectCompartment compartment = project.addCompartment("Mixed");
        UUID context = compartment.getProjectCompartmentUUID();
        AutomationContext ctx = createContext(project);
        JIPipeProjectHistoryJournal journal = project.getHistoryJournal();
        JIPipePersistentHistory store = project.getPersistentHistory();

        // State 0: a seed node (no journal)
        JIPipeGraphNode seed = info.newInstance();
        project.getGraph().insertNode(seed, context);

        // A session entry (the addNode, closed by the next snapshot), then a document
        // snapshot of the post-add state. The session entry's state is the PRE-add state
        // (the seed only); the document snapshot's state is the post-add state (seed + node).
        JIPipeAutomationAPI.addNode(ctx, context.toString(), info.getId(), 0, 0);
        journal.snapshot("Close", "closes the agent entry", context, null);
        JIPipeHistoryEntry sessionEntry = (JIPipeHistoryEntry) journal.getSnapshots().get(0);
        assertFalse(sessionEntry.isPending(), "the session entry is closed (on the undo stack)");
        JIPipePersistentHistoryEntry docEntry = store.append("Agent snapshot", null,
                JIPipePersistentSnapshots.materialize(project));

        JsonNode result = new HistoryOperations.DiffHistory().execute(ctx,
                mapper.createObjectNode().put("entry-id", sessionEntry.getId())
                        .put("against-entry-id", docEntry.getId()));
        assertEquals("jipipe-graph-delta", result.get("format").asText(), "the mixed pair diff is the documented envelope");

        // The hand-derived uniform materialization: the session state folded from the live
        // capture, the document state assembled from its objects
        JIPipeProjectState live = JIPipeProjectState.capture(project);
        JIPipeProjectState sessionState = JIPipeGraphDiffer.fold(live, journal.diffToCurrent(sessionEntry), false);
        JIPipeProjectState docState = new JIPipeSnapshotRestorer(store).assembleState(docEntry);
        JIPipeProjectDelta expected = JIPipeGraphDiffer.diff(sessionState, docState);
        assertEquals(expected.toJson(), result, "the mixed pair diff matches the uniform state materialization");
        assertFalse(result.get("graph").get("nodes").isEmpty(),
                "the mixed pair diff is non-empty: the session state (pre-add) and the document state (post-add) differ");
    }

    // ---------------------------------------------------------------------
    // 10. diffHistoryUnknownDocumentIdRefuses
    // ---------------------------------------------------------------------

    /**
     * An id that is neither a session journal entry nor a document snapshot is refused
     * fail-closed with the journal's pinned string verbatim (the documented ISE, endpoint
     * code 'failed'): the id is well-formed but not found in either namespace.
     */
    @Test
    void diffHistoryUnknownDocumentIdRefuses() throws Exception {
        JIPipeNodeInfo info = findInstantiableNodeInfo();
        assumeTrue(info != null, "no instantiable node type found in this environment");
        Path target = tmp.resolve("unknown-doc.jipx");
        JIPipeProject project = new JIPipeProject();
        JIPipeProjectCompartment compartment = project.addCompartment("Unknown");
        JIPipeGraphNode seed = info.newInstance();
        project.getGraph().insertNode(seed, compartment.getProjectCompartmentUUID());
        project.saveProject(target, true);
        assertFalse(project.getPersistentHistory().getEntries().isEmpty(), "the store is populated (sanity)");
        AutomationContext ctx = createContext(project);

        IllegalStateException ex = assertThrows(IllegalStateException.class,
                () -> new HistoryOperations.DiffHistory().execute(ctx,
                        mapper.createObjectNode().put("entry-id", UUID.randomUUID().toString())));
        assertEquals("the entry is not part of the journal", ex.getMessage(),
                "an id unknown to both namespaces is refused with the documented ISE, verbatim");
    }
}
