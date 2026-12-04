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

package org.hkijena.jipipe.api.history.persistent;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.api.JIPipeProgressInfo;
import org.hkijena.jipipe.api.compartments.algorithms.JIPipeProjectCompartment;
import org.hkijena.jipipe.api.compartments.datatypes.JIPipeCompartmentOutputData;
import org.hkijena.jipipe.api.data.JIPipeDefaultMutableSlotConfiguration;
import org.hkijena.jipipe.api.data.JIPipeInputDataSlot;
import org.hkijena.jipipe.api.data.JIPipeOutputDataSlot;
import org.hkijena.jipipe.api.history.JIPipeProjectHistoryJournal;
import org.hkijena.jipipe.api.history.diff.JIPipeGraphDiffer;
import org.hkijena.jipipe.api.history.diff.JIPipeGraphElementChange;
import org.hkijena.jipipe.api.history.diff.JIPipeGraphState;
import org.hkijena.jipipe.api.history.diff.JIPipeProjectDelta;
import org.hkijena.jipipe.api.history.diff.JIPipeProjectState;
import org.hkijena.jipipe.api.nodes.JIPipeGraph;
import org.hkijena.jipipe.api.nodes.JIPipeGraphNode;
import org.hkijena.jipipe.api.nodes.JIPipeNodeInfo;
import org.hkijena.jipipe.api.notifications.JIPipeNotificationInbox;
import org.hkijena.jipipe.api.project.JIPipeProject;
import org.hkijena.jipipe.api.project.jipx.JIPipeProjectParts;
import org.hkijena.jipipe.api.project.jipx.JIPipeXProjectWriter;
import org.hkijena.jipipe.api.validation.JIPipeValidationReport;
import org.hkijena.jipipe.api.validation.JIPipeValidationReportContext;
import org.hkijena.jipipe.utils.json.JsonUtils;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Tests the selective restore engine and the document-level jump (wave D, #1419, task 4):
 * {@link JIPipeSnapshotRestorer} assembles deltas from persisted snapshot objects, the
 * journal's {@code applyDocumentJump} applies them and resets the session undo stacks,
 * and the selection semantics (dangling edges, incident edges of removed nodes, the
 * compartment orphan refusal) hold.
 * <p>
 * Headless: real projects saved through the real {@link JIPipeXProjectWriter} (real
 * persisted snapshots), the real journal, public API only, no reflection, no Swing.
 */
public class JIPipeSnapshotRestorerTest {

    @TempDir
    Path tmp;

    @BeforeAll
    static void ensureJIPipe() {
        JIPipe.ensureInstance();
    }

    /**
     * The fixture: a project with two connected compartments "A" and "B" (A has an
     * output slot, so the project graph holds the auto-created compartment-output
     * node with its derived visibility in B) and three capability-picked nodes (two
     * in A connected by one edge, one in B). Mirrors the other persistent-history
     * suites so the snapshot tree is non-trivial.
     */
    private static final class Fixture {
        JIPipeProject project;
        JIPipeGraphNode nodeA;
        JIPipeGraphNode nodeB;
        UUID nodeAUuid;
        UUID nodeBUuid;
        String nodeASlotName;
        String nodeBSlotName;
        JIPipeProjectCompartment compartmentA;
        JIPipeProjectCompartment compartmentB;
    }

    private static Fixture fixture() {
        List<JIPipeNodeInfo> infos = findConnectableNodeInfos();
        assumeTrue(!infos.isEmpty(), "no node type with input and output slots found in this environment");
        Fixture f = new Fixture();
        f.project = new JIPipeProject();
        f.compartmentA = f.project.addCompartment("A");
        f.compartmentB = f.project.addCompartment("B");
        JIPipeDefaultMutableSlotConfiguration compartmentSlots =
                (JIPipeDefaultMutableSlotConfiguration) f.compartmentA.getSlotConfiguration();
        compartmentSlots.addOutputSlot("Out", "Compartment output", JIPipeCompartmentOutputData.class, true);
        f.project.connectCompartments(f.compartmentA, f.compartmentB);

        f.nodeA = infos.get(0).newInstance();
        f.nodeA.setCustomName("Renamed node");
        f.nodeAUuid = f.project.getGraph().insertNode(f.nodeA, f.compartmentA.getProjectCompartmentUUID());
        f.nodeB = infos.get(0).newInstance();
        f.nodeB.setCustomName("Second node");
        f.nodeBUuid = f.project.getGraph().insertNode(f.nodeB, f.compartmentA.getProjectCompartmentUUID());
        JIPipeGraphNode nodeC = infos.get(0).newInstance();
        f.project.getGraph().insertNode(nodeC, f.compartmentB.getProjectCompartmentUUID());

        String[] slots = connect(f.project.getGraph(), f.nodeA, f.nodeB);
        f.nodeASlotName = slots[0];
        f.nodeBSlotName = slots[1];
        return f;
    }

    private static List<JIPipeNodeInfo> findConnectableNodeInfos() {
        List<JIPipeNodeInfo> result = new ArrayList<>();
        for (JIPipeNodeInfo info : JIPipe.getNodes().getRegisteredNodeInfos().values()) {
            try {
                JIPipeGraphNode instance = info.newInstance();
                if (!instance.getInputSlots().isEmpty() && !instance.getOutputSlots().isEmpty()) {
                    result.add(info);
                }
            } catch (Exception ignored) {
                // Uninstantiable node types are skipped
            }
        }
        return result;
    }

    /**
     * Connects the first compatible slot pair of the two nodes and returns the
     * connected slot names as {@code [outputSlotName, inputSlotName]}.
     */
    private static String[] connect(JIPipeGraph graph, JIPipeGraphNode from, JIPipeGraphNode to) {
        for (JIPipeOutputDataSlot out : from.getOutputSlots()) {
            for (JIPipeInputDataSlot in : to.getInputSlots()) {
                if (graph.canConnectFast(out, in, true)) {
                    graph.connect(out, in);
                    return new String[]{out.getName(), in.getName()};
                }
            }
        }
        throw new IllegalStateException("no compatible slot pair for the candidate node type");
    }

    /**
     * The real writer save seam (what {@link JIPipeProject#saveProject} and the GUI
     * save both dispatch to for a .jipx target).
     */
    private static void saveAsJipx(JIPipeProject project, Path target) throws IOException {
        new JIPipeXProjectWriter().write(project, target, JIPipeProgressInfo.SILENT);
    }

    /**
     * Assembles one graph's state from the snapshot content's objects through the
     * new public {@link JIPipeGraphState#assemble} factory (the visibility sets are
     * read from the nodes' {@code jipipe:visible-compartments} stamps, the form the
     * materializer writes).
     */
    private static JIPipeGraphState assembleGraphFromContent(JIPipeSnapshotContent content, String prefix) throws IOException {
        Map<String, JsonNode> nodeStates = new LinkedHashMap<>();
        Map<String, JsonNode> edgeStates = new LinkedHashMap<>();
        Map<String, Set<String>> visibilitySets = new LinkedHashMap<>();
        String nodesPrefix = prefix + "/nodes/";
        String edgesPrefix = prefix + "/edges/";
        for (Map.Entry<String, String> entry : content.getTree().entrySet()) {
            if (entry.getKey().startsWith(nodesPrefix)) {
                JsonNode node = JsonUtils.getObjectMapper().readTree(content.getObjects().get(entry.getValue()));
                String uuid = entry.getKey().substring(nodesPrefix.length());
                nodeStates.put(uuid, node);
                Set<String> visibility = new TreeSet<>();
                JsonNode stamp = node.get(JIPipeGraphDiffer.VISIBLE_COMPARTMENTS_FIELD);
                if (stamp != null && stamp.isArray()) {
                    for (JsonNode item : stamp) {
                        visibility.add(item.asText());
                    }
                }
                visibilitySets.put(uuid, visibility);
            } else if (entry.getKey().startsWith(edgesPrefix)) {
                edgeStates.put(entry.getKey().substring(edgesPrefix.length()),
                        JsonUtils.getObjectMapper().readTree(content.getObjects().get(entry.getValue())));
            }
        }
        return JIPipeGraphState.assemble(nodeStates, edgeStates, visibilitySets);
    }

    /**
     * The canonical compact JSON bytes of a node tree.
     */
    private static byte[] compactBytes(JsonNode node) throws IOException {
        return JsonUtils.getObjectMapper().writeValueAsBytes(node);
    }

    /**
     * The sorted canonical JSON strings of an array's elements (the comparison form
     * for the dependencies document, whose element order the save does not stabilize).
     */
    private static List<String> sortedCanonicalElements(JsonNode array) throws IOException {
        List<String> result = new ArrayList<>();
        for (JsonNode element : array) {
            result.add(new String(compactBytes(element), StandardCharsets.UTF_8));
        }
        result.sort(String::compareTo);
        return result;
    }

    // ---------------------------------------------------------------------
    // 1. restoreAllRightAfterSaveIsEmpty
    // ---------------------------------------------------------------------

    /**
     * Saving materializes the snapshot from the state the save writes, so the delta
     * of the snapshot against the unchanged live project is empty (both graphs).
     */
    @Test
    void restoreAllRightAfterSaveIsEmpty() throws IOException {
        Fixture f = fixture();
        Path target = tmp.resolve("restore-empty.jipx");
        saveAsJipx(f.project, target);

        JIPipePersistentHistory store = f.project.getPersistentHistory();
        assertEquals(1, store.getEntries().size(), "the save appended exactly one entry");
        JIPipeSnapshotRestorer restorer = new JIPipeSnapshotRestorer(store);
        JIPipeProjectDelta delta = restorer.diffAgainstLive(f.project, store.getEntries().get(0));
        assertTrue(delta.isEmpty(), "right after the save the snapshot equals the live state: " + delta.toJson());
    }

    // ---------------------------------------------------------------------
    // 2. restoreAllAppliesTheSnapshot
    // ---------------------------------------------------------------------

    /**
     * The document jump applies the snapshot-vs-live delta and resets the session
     * undo stacks: the live state equals the snapshot again, undo refuses with the
     * pinned "no changes to undo in this context", and the session journal is empty.
     * The pre-restore state was queued into the store BEFORE the jump (the caller's
     * contract, exercised here; the persistence of the queued entry is pinned by
     * {@link #queuedPreRestoreThenJumpThenSavePersistsBoth()}).
     */
    @Test
    void restoreAllAppliesTheSnapshot() throws IOException {
        Fixture f = fixture();
        Path target = tmp.resolve("restore-all.jipx");
        saveAsJipx(f.project, target);
        JIPipePersistentHistory store = f.project.getPersistentHistory();
        JIPipePersistentHistoryEntry entry = store.getEntries().get(0);
        JIPipeProjectHistoryJournal journal = (JIPipeProjectHistoryJournal) f.project.getHistoryJournal();
        UUID context = f.compartmentA.getProjectCompartmentUUID();

        // A journaled mutation, so the undo stack holds an entry the jump must reset
        journal.snapshot("E1", "renames nodeA and removes nodeB", context, null);
        f.nodeA.setCustomName("Renamed node v2");
        f.project.getGraph().removeNode(f.nodeB, true);
        journal.snapshot("E2", "opens the next entry", context, null);
        assertNotNull(journal.getNextUndoEntry(context), "the pre-jump journal holds an undoable entry");

        // The caller queues the pre-restore snapshot BEFORE the jump
        store.queuePreRestoreSnapshot("Before restore", "the pre-restore state",
                JIPipePersistentSnapshots.materialize(f.project));

        JIPipeSnapshotRestorer restorer = new JIPipeSnapshotRestorer(store);
        JIPipeProjectDelta delta = restorer.diffAgainstLive(f.project, entry);
        assertFalse(delta.isEmpty(), "the mutated state differs from the snapshot");
        journal.applyDocumentJump(delta);

        // The live state equals the snapshot again
        assertEquals("Renamed node", f.project.getGraph().getNodeByUUID(f.nodeAUuid).getName(),
                "the renamed node carries the snapshot's name");
        assertNotNull(f.project.getGraph().getNodeByUUID(f.nodeBUuid), "the removed node is restored");
        assertTrue(restorer.diffAgainstLive(f.project, entry).isEmpty(),
                "the live state diffs empty against the restored snapshot");

        // The session stacks were reset
        assertTrue(journal.getSnapshots().isEmpty(), "the jump resets the session journal");
        assertFalse(journal.undo(context), "undo refuses after the jump");
        assertEquals("no changes to undo in this context", journal.getRefusalReason(),
                "the pinned refusal string of the empty post-jump stack");
    }

    // ---------------------------------------------------------------------
    // 3. selectionRestoresOnlySelectedElements
    // ---------------------------------------------------------------------

    /**
     * A selection with one node restores exactly that node; the unselected second
     * node keeps its live (mutated) value.
     */
    @Test
    void selectionRestoresOnlySelectedElements() throws IOException {
        Fixture f = fixture();
        Path target = tmp.resolve("restore-selection.jipx");
        saveAsJipx(f.project, target);
        JIPipePersistentHistory store = f.project.getPersistentHistory();
        JIPipePersistentHistoryEntry entry = store.getEntries().get(0);
        JIPipeProjectHistoryJournal journal = (JIPipeProjectHistoryJournal) f.project.getHistoryJournal();

        f.nodeA.setCustomName("Renamed A v2");
        f.nodeB.setCustomName("Renamed B v2");
        store.queuePreRestoreSnapshot("Before restore", "the pre-restore state",
                JIPipePersistentSnapshots.materialize(f.project));

        JIPipeSnapshotRestorer restorer = new JIPipeSnapshotRestorer(store);
        JIPipeSnapshotRestorer.Selection selection = new JIPipeSnapshotRestorer.Selection(
                Set.of(f.nodeAUuid.toString()), Set.of(), Set.of(), Set.of(), Set.of());
        JIPipeProjectDelta delta = restorer.buildSelectionDelta(f.project, entry, selection);
        assertEquals(1, delta.getGraph().getNodeChanges().size(), "only the selected node is in the delta");
        assertEquals(f.nodeAUuid.toString(), delta.getGraph().getNodeChanges().get(0).getKey());
        assertTrue(delta.getGraph().getEdgeChanges().isEmpty(), "no edge changes for a parameter-only selection");
        assertTrue(delta.getCompartmentGraph().isEmpty(), "no compartment changes");
        journal.applyDocumentJump(delta);

        assertEquals("Renamed node", f.project.getGraph().getNodeByUUID(f.nodeAUuid).getName(),
                "the selected node is restored to the snapshot's name");
        assertEquals("Renamed B v2", f.project.getGraph().getNodeByUUID(f.nodeBUuid).getName(),
                "the unselected node keeps its live name");
    }

    // ---------------------------------------------------------------------
    // 4. danglingEdgeKeysFindsUnselectedIncidentEdges
    // ---------------------------------------------------------------------

    /**
     * Edges present in the snapshot, incident to a selected node, and not selected
     * themselves are the dangling edges (the dialog warns about them): the graph
     * edge A to B for a selection of node B, and the compartment-graph edge for a
     * selection of compartment A. Selecting the edges as well clears the set.
     */
    @Test
    void danglingEdgeKeysFindsUnselectedIncidentEdges() throws IOException {
        Fixture f = fixture();
        Path target = tmp.resolve("dangling.jipx");
        saveAsJipx(f.project, target);
        JIPipePersistentHistory store = f.project.getPersistentHistory();
        JIPipePersistentHistoryEntry entry = store.getEntries().get(0);
        JIPipeSnapshotContent content = store.getEntryContent(entry);

        String graphEdgeKey = JIPipeGraphState.edgeKey(f.nodeAUuid, f.nodeASlotName, f.nodeBUuid, f.nodeBSlotName);
        assertTrue(content.getTree().containsKey("graph/edges/" + graphEdgeKey),
                "the fixture's graph edge is in the snapshot");
        String compartmentEdgeKey = null;
        for (String path : content.getTree().keySet()) {
            if (path.startsWith("compartment-graph/edges/")
                    && path.contains(f.compartmentA.getProjectCompartmentUUID().toString())) {
                compartmentEdgeKey = path.substring("compartment-graph/edges/".length());
            }
        }
        assertNotNull(compartmentEdgeKey, "the fixture's compartment edge is in the snapshot");

        JIPipeSnapshotRestorer.Selection selection = new JIPipeSnapshotRestorer.Selection(
                Set.of(f.nodeBUuid.toString()), Set.of(),
                Set.of(f.compartmentA.getProjectCompartmentUUID().toString()), Set.of(), Set.of());
        Set<String> dangling = JIPipeSnapshotRestorer.danglingEdgeKeys(f.project, entry, selection);
        assertEquals(Set.of(graphEdgeKey, compartmentEdgeKey), dangling,
                "the unselected incident edges of both graphs are dangling");

        JIPipeSnapshotRestorer.Selection withEdges = new JIPipeSnapshotRestorer.Selection(
                Set.of(f.nodeBUuid.toString()), Set.of(graphEdgeKey),
                Set.of(f.compartmentA.getProjectCompartmentUUID().toString()), Set.of(compartmentEdgeKey), Set.of());
        assertTrue(JIPipeSnapshotRestorer.danglingEdgeKeys(f.project, entry, withEdges).isEmpty(),
                "selected edges are not dangling");
    }

    // ---------------------------------------------------------------------
    // 5. selectionDeltaValidatesAgainstLive
    // ---------------------------------------------------------------------

    /**
     * A selection that removes a node whose edges are NOT selected still validates
     * and applies: the selection contract includes the live edges incident to a
     * node the restore removes (an edge cannot outlive its endpoint), so the folded
     * state stays structurally sound and the differ's refusals are not triggered.
     * The node is removed with its edges; the untouched nodes and their edges stay.
     */
    @Test
    void selectionDeltaValidatesAgainstLive() throws IOException {
        Fixture f = fixture();
        Path target = tmp.resolve("selection-validates.jipx");
        saveAsJipx(f.project, target);
        JIPipePersistentHistory store = f.project.getPersistentHistory();
        JIPipePersistentHistoryEntry entry = store.getEntries().get(0);
        JIPipeProjectHistoryJournal journal = (JIPipeProjectHistoryJournal) f.project.getHistoryJournal();

        // A node that exists only in the live project (added after the snapshot),
        // connected to nodeA
        List<JIPipeNodeInfo> infos = findConnectableNodeInfos();
        JIPipeGraphNode nodeD = infos.get(0).newInstance();
        nodeD.setCustomName("Later node");
        UUID nodeDUuid = f.project.getGraph().insertNode(nodeD, f.compartmentA.getProjectCompartmentUUID());
        String[] slots = connect(f.project.getGraph(), f.nodeA, nodeD);
        String edgeKey = JIPipeGraphState.edgeKey(f.nodeAUuid, slots[0], nodeDUuid, slots[1]);

        store.queuePreRestoreSnapshot("Before restore", "the pre-restore state",
                JIPipePersistentSnapshots.materialize(f.project));

        // Select ONLY the node for removal: its live edge is not selected. The delta
        // validates (the incident live edge is part of the delta, so the folded state
        // drops the node WITH its edge - the structural check cannot trip).
        JIPipeSnapshotRestorer restorer = new JIPipeSnapshotRestorer(store);
        JIPipeSnapshotRestorer.Selection selection = new JIPipeSnapshotRestorer.Selection(
                Set.of(nodeDUuid.toString()), Set.of(), Set.of(), Set.of(), Set.of());
        JIPipeProjectDelta delta = restorer.buildSelectionDelta(f.project, entry, selection);
        assertEquals(1, delta.getGraph().getNodeChanges().size(), "only the selected node is in the delta");
        assertEquals(nodeDUuid.toString(), delta.getGraph().getNodeChanges().get(0).getKey());
        assertEquals(JIPipeGraphElementChange.Type.Added, delta.getGraph().getNodeChanges().get(0).getType(),
                "the node exists only in the live project: the restore removes it");
        assertEquals(1, delta.getGraph().getEdgeChanges().size(),
                "the live edge incident to the removed node is part of the delta");
        assertEquals(edgeKey, delta.getGraph().getEdgeChanges().get(0).getKey());

        journal.applyDocumentJump(delta);
        assertNull(f.project.getGraph().getNodeByUUID(nodeDUuid), "the selected node is removed");
        assertNotNull(f.project.getGraph().getNodeByUUID(f.nodeAUuid), "the untouched node stays");
        assertNotNull(f.project.getGraph().getNodeByUUID(f.nodeBUuid), "the other untouched node stays");
    }

    /**
     * The compartment-orphan refusal: a selection that removes a compartment while
     * an unselected member node remains is incoherent ("unselected elements stay as
     * live has them" is impossible - their compartment would vanish), so the builder
     * fails closed with the differ's pinned orphan refusal. The one way a selection
     * can reach the orphan check (see the restorer's Javadoc).
     */
    @Test
    void selectionRemovingCompartmentWithMembersRefuses() throws IOException {
        Fixture f = fixture();
        Path target = tmp.resolve("selection-orphan.jipx");
        saveAsJipx(f.project, target);
        JIPipePersistentHistory store = f.project.getPersistentHistory();
        JIPipePersistentHistoryEntry entry = store.getEntries().get(0);

        // A compartment with a member node, added after the snapshot (live only)
        JIPipeProjectCompartment c = f.project.addCompartment("C");
        List<JIPipeNodeInfo> infos = findConnectableNodeInfos();
        JIPipeGraphNode nodeInC = infos.get(0).newInstance();
        f.project.getGraph().insertNode(nodeInC, c.getProjectCompartmentUUID());

        JIPipeSnapshotRestorer restorer = new JIPipeSnapshotRestorer(store);
        JIPipeSnapshotRestorer.Selection selection = new JIPipeSnapshotRestorer.Selection(
                Set.of(), Set.of(), Set.of(c.getProjectCompartmentUUID().toString()), Set.of(), Set.of());
        IllegalStateException exception = assertThrows(IllegalStateException.class,
                () -> restorer.buildSelectionDelta(f.project, entry, selection),
                "an incoherent selection (compartment removal without its members) fails closed");
        assertTrue(exception.getMessage().contains("would hide nodes that were added into compartment"),
                "the pinned orphan refusal surfaces: " + exception.getMessage());
    }

    // ---------------------------------------------------------------------
    // 6. restoreIntoNewProjectIsCoherent
    // ---------------------------------------------------------------------

    /**
     * The project restored into a new project is coherent: its graph state diffs
     * EMPTY against the snapshot's assembled state (both graphs, via the public
     * {@link JIPipeGraphState#assemble} factory), and the metadata/settings
     * documents are byte-equal to the snapshot's objects (dependencies element-equal
     * up to its element order, which the save does not stabilize). The live
     * project's later mutations do not leak into the new project.
     */
    @Test
    void restoreIntoNewProjectIsCoherent() throws IOException {
        Fixture f = fixture();
        Path target = tmp.resolve("restore-new.jipx");
        saveAsJipx(f.project, target);
        JIPipePersistentHistory store = f.project.getPersistentHistory();
        JIPipePersistentHistoryEntry entry = store.getEntries().get(0);
        JIPipeSnapshotContent content = store.getEntryContent(entry);

        // The live project mutates after the save; the restored project must not see it
        f.nodeA.setCustomName("Renamed node v2");

        JIPipeSnapshotRestorer restorer = new JIPipeSnapshotRestorer(store);
        JIPipeProject restored = restorer.restoreIntoNewProject(entry);

        // The graph state of the new project diffs empty against the assembled snapshot state
        JIPipeGraphState snapshotGraph = assembleGraphFromContent(content, "graph");
        JIPipeGraphState snapshotCompartmentGraph = assembleGraphFromContent(content, "compartment-graph");
        assertTrue(JIPipeGraphDiffer.diff(snapshotGraph, JIPipeProjectState.capture(restored).getGraph()).isEmpty(),
                "the new project's graph state equals the snapshot's assembled state");
        assertTrue(JIPipeGraphDiffer.diff(snapshotCompartmentGraph, JIPipeProjectState.capture(restored).getCompartmentGraph()).isEmpty(),
                "the new project's compartment graph state equals the snapshot's assembled state");

        // The document parts
        Map<String, JsonNode> restoredParts = JIPipeProjectParts.sliceParts(restored);
        assertTrue(content.getTree().containsKey("metadata"), "the snapshot holds the metadata document");
        assertArrayEquals(content.getObjects().get(content.getTree().get("metadata")),
                compactBytes(restoredParts.get("metadata")), "the metadata document is byte-equal");
        if (content.getTree().containsKey("settings")) {
            assertArrayEquals(content.getObjects().get(content.getTree().get("settings")),
                    compactBytes(restoredParts.get("settings")), "the settings document is byte-equal");
        }
        if (content.getTree().containsKey("dependencies")) {
            assertEquals(
                    sortedCanonicalElements(JsonUtils.getObjectMapper().readTree(
                            content.getObjects().get(content.getTree().get("dependencies")))),
                    sortedCanonicalElements(restoredParts.get("dependencies")),
                    "the dependencies document holds the snapshot's elements (order normalized)");
        }

        // The restored node carries the snapshot's name, not the live mutation
        assertEquals("Renamed node", restored.getGraph().getNodeByUUID(f.nodeAUuid).getName(),
                "the live mutation does not leak into the restored project");
    }

    // ---------------------------------------------------------------------
    // 7. queuedPreRestoreThenJumpThenSavePersistsBoth
    // ---------------------------------------------------------------------

    /**
     * The full loop: mutate unsaved, queue the pre-restore snapshot via the store,
     * jump to the last save's snapshot, save. The persisted manifest holds the
     * first save's entry, then the queued pre-restore entry, then the post-jump
     * save's own "Saved" entry (the pinned ordering: the queued entry lands before
     * the save's own snapshot). The post-jump save's tree differs from the queued
     * pre-restore tree (the restored state is distinct from the pre-restore state).
     * Since the byte-stability fix of the derived {@code jipipe:doc:parameters}
     * documentation part (TreeMap-ed outer maps, TreeSet-ordered reference
     * iteration, fixed per-parameter key insertion), the part is byte-stable across
     * node instance replacements, so the post-jump save - whose logical state is
     * exactly the first save's state - reproduces the first save's tree hash
     * (identical states dedup after a jump; the graph STATE equality itself is
     * pinned by {@link #restoreAllAppliesTheSnapshot()}).
     */
    @Test
    void queuedPreRestoreThenJumpThenSavePersistsBoth() throws IOException {
        Fixture f = fixture();
        Path target = tmp.resolve("queue-jump-save.jipx");
        saveAsJipx(f.project, target);
        JIPipePersistentHistory store = f.project.getPersistentHistory();
        JIPipePersistentHistoryEntry firstSave = store.getEntries().get(0);
        JIPipeProjectHistoryJournal journal = (JIPipeProjectHistoryJournal) f.project.getHistoryJournal();

        // Mutate unsaved, queue the pre-restore state
        f.nodeA.setCustomName("Renamed node v2");
        JIPipeSnapshotContent preRestore = JIPipePersistentSnapshots.materialize(f.project);
        store.queuePreRestoreSnapshot("Before restore", "the pre-restore state", preRestore);
        assertTrue(store.hasQueuedPreRestoreSnapshot());

        // Jump back to the first save's snapshot, then save
        JIPipeSnapshotRestorer restorer = new JIPipeSnapshotRestorer(store);
        journal.applyDocumentJump(restorer.diffAgainstLive(f.project, firstSave));
        saveAsJipx(f.project, target);

        // The persisted manifest: the first save's entry, then the queued
        // pre-restore entry, then the post-jump save's own entry (the pinned
        // ordering: the queued entry lands before the save's own snapshot)
        try (java.util.zip.ZipFile zip = new java.util.zip.ZipFile(target.toFile())) {
            JsonNode manifest = JsonUtils.getObjectMapper().readTree(
                    zip.getInputStream(zip.getEntry(JIPipePersistentHistory.MANIFEST_PATH)));
            var entries = manifest.path("entries");
            assertEquals(3, entries.size(), "the first save, the queued entry, and the post-jump save");
            assertEquals("Saved", entries.get(0).path("label").asText(), "the first save's entry");
            assertEquals("Before restore", entries.get(1).path("label").asText(),
                    "the queued pre-restore entry lands BEFORE the save's own snapshot");
            assertEquals(preRestore.getTreeHash(), entries.get(1).path("tree").asText(),
                    "the queued entry carries the pre-restore tree");
            assertEquals("Saved", entries.get(2).path("label").asText(), "the post-jump save follows");
            assertNotEquals(entries.get(1).path("tree").asText(), entries.get(2).path("tree").asText(),
                    "the post-jump save's state (the restored snapshot) differs from the queued pre-restore state");
            // The byte-stability pin: the post-jump save's logical state is exactly
            // the first save's state (the jump restored it, and the derived
            // jipipe:doc:parameters part is byte-stable across the node instance
            // replacement the jump performs), so its tree reproduces the first
            // save's tree hash and dedups against it. The churn the guard against
            // is the per-node types/docs maps of that part being keyed by node
            // uuid: pre-TreeMap they were HashMaps whose iteration order flips
            // after the jump removes and re-inserts the nodes, so the pin fails
            // on that code. This was verified empirically: with the outer maps
            // as HashMap/HashSet the only churning tree path is jipipe:doc:parameters.
            assertEquals(entries.get(0).path("tree").asText(), entries.get(2).path("tree").asText(),
                    "the post-jump save's tree equals the first save's tree (the doc:parameters part is byte-stable across the jump's node instance replacement)");
        }
    }

    // ---------------------------------------------------------------------
    // Extras: the loaded store's on-disk fallback and the loading refusal
    // ---------------------------------------------------------------------

    /**
     * After a reopen the store holds only the manifest (no in-memory content); the
     * restorer falls back to the workspace files on disk and the reopened project
     * diffs empty against its own saved snapshot.
     */
    @Test
    void loadedStoreResolvesContentFromDisk() throws IOException {
        Fixture f = fixture();
        Path target = tmp.resolve("reopen.jipx");
        saveAsJipx(f.project, target);

        JIPipeProject loaded = JIPipeProject.loadProject(target, JIPipeValidationReportContext.UNSPECIFIED,
                new JIPipeValidationReport(), new JIPipeNotificationInbox(), JIPipeProgressInfo.SILENT);
        JIPipePersistentHistory store = loaded.getPersistentHistory();
        assertEquals(1, store.getEntries().size(), "the reopened store holds the save's entry");
        assertNull(store.getEntryContent(store.getEntries().get(0)),
                "the loaded store holds no in-memory content (manifest only)");

        JIPipeSnapshotRestorer restorer = new JIPipeSnapshotRestorer(store);
        assertTrue(restorer.diffAgainstLive(loaded, store.getEntries().get(0)).isEmpty(),
                "the reopened project diffs empty against its saved snapshot (on-disk fallback)");
    }

    /**
     * An entry whose snapshot cannot be resolved (a tree hash the store does not
     * know and cannot load) refuses fail-closed with the pinned string.
     */
    @Test
    void unloadableEntryRefusesWithPinnedString() {
        Fixture f = fixture();
        JIPipePersistentHistory store = f.project.getPersistentHistory();
        JIPipePersistentHistoryEntry bogus = new JIPipePersistentHistoryEntry(
                "bogus-id", java.time.LocalDateTime.now(), "Bogus", "not in the store", "deadbeef");
        JIPipeSnapshotRestorer restorer = new JIPipeSnapshotRestorer(store);
        IllegalStateException exception = assertThrows(IllegalStateException.class,
                () -> restorer.diffAgainstLive(f.project, bogus));
        assertTrue(exception.getMessage().startsWith(JIPipeSnapshotRestorer.CANNOT_LOAD_REFUSAL),
                "the pinned loading refusal surfaces: " + exception.getMessage());
    }

    // ---------------------------------------------------------------------
    // Fix round 1: unknown node types fail closed, the state assembler seam
    // ---------------------------------------------------------------------

    /**
     * The SHA-256 hex of the given bytes (the object hashes of a hand-crafted
     * content must be real: the restorer verifies the integrity of every object).
     */
    private static String sha256Hex(byte[] bytes) {
        try {
            return java.util.HexFormat.of().formatHex(
                    java.security.MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 is not available", e);
        }
    }

    /**
     * A hand-crafted snapshot content: the base content plus one extra graph node
     * whose serialized JSON carries a node info id that is not known to this
     * JIPipe (the corruption a removed extension produces).
     */
    private static JIPipeSnapshotContent craftContentWithBogusNode(JIPipeSnapshotContent base) throws IOException {
        Map<String, String> tree = new LinkedHashMap<>(base.getTree());
        Map<String, byte[]> objects = new LinkedHashMap<>(base.getObjects());
        ObjectNode bogusNode = JsonUtils.getObjectMapper().createObjectNode();
        bogusNode.put("jipipe:node-info-id", "bogus:unknown-node-type");
        byte[] bytes = JsonUtils.getObjectMapper().writeValueAsBytes(bogusNode);
        String hash = sha256Hex(bytes);
        objects.put(hash, bytes);
        tree.put("graph/nodes/" + UUID.randomUUID(), hash);
        return new JIPipeSnapshotContent(tree, objects);
    }

    /**
     * A delta whose before-trees carry an unknown jipipe:node-info-id refuses at
     * BUILD time (before the caller can queue or apply anything) with the pinned
     * unknown-node-type refusal. A selection that excludes the broken node still
     * builds (the selective restore around a broken node keeps working).
     */
    @Test
    void unknownNodeTypeRefusesAtBuildTime() throws IOException {
        Fixture f = fixture();
        Path target = tmp.resolve("unknown-type.jipx");
        saveAsJipx(f.project, target);
        JIPipePersistentHistory store = f.project.getPersistentHistory();
        JIPipeSnapshotContent crafted = craftContentWithBogusNode(store.getEntryContent(store.getEntries().get(0)));
        JIPipePersistentHistoryEntry entry = store.append("Bogus snapshot", "hand-crafted content", crafted);

        JIPipeSnapshotRestorer restorer = new JIPipeSnapshotRestorer(store);
        IllegalStateException deltaException = assertThrows(IllegalStateException.class,
                () -> restorer.diffAgainstLive(f.project, entry),
                "the full snapshot-vs-live delta refuses at build time");
        assertTrue(deltaException.getMessage().startsWith(JIPipeSnapshotRestorer.UNKNOWN_NODE_TYPE_REFUSAL),
                "the pinned unknown-node-type refusal surfaces: " + deltaException.getMessage());
        assertTrue(deltaException.getMessage().contains("bogus:unknown-node-type"),
                "the refusal names the unknown id: " + deltaException.getMessage());

        // A selection that excludes the broken node never trips the check
        JIPipeProjectDelta around = restorer.buildSelectionDelta(f.project, entry, new JIPipeSnapshotRestorer.Selection());
        assertTrue(around.isEmpty(), "the selection around the broken node builds an empty delta");
    }

    /**
     * The reload path skips node types unknown to this JIPipe (the reader's
     * tolerance), so restoreIntoNewProject verifies the reloaded project against
     * the assembled snapshot state and refuses instead of silently losing nodes.
     */
    @Test
    void unknownNodeTypeRefusesRestoreIntoNewProject() throws IOException {
        Fixture f = fixture();
        Path target = tmp.resolve("unknown-type-new.jipx");
        saveAsJipx(f.project, target);
        JIPipePersistentHistory store = f.project.getPersistentHistory();
        JIPipeSnapshotContent crafted = craftContentWithBogusNode(store.getEntryContent(store.getEntries().get(0)));
        JIPipePersistentHistoryEntry entry = store.append("Bogus snapshot", "hand-crafted content", crafted);

        JIPipeSnapshotRestorer restorer = new JIPipeSnapshotRestorer(store);
        IllegalStateException exception = assertThrows(IllegalStateException.class,
                () -> restorer.restoreIntoNewProject(entry),
                "the silent node loss of the reload path is refused");
        assertTrue(exception.getMessage().startsWith(JIPipeSnapshotRestorer.CANNOT_LOAD_REFUSAL),
                "the pinned loading refusal prefix surfaces: " + exception.getMessage());
        assertTrue(exception.getMessage().contains("does not reassemble into a coherent project"),
                "the refusal names the incoherence: " + exception.getMessage());
        assertTrue(exception.getMessage().contains("entry '" + entry.getId() + "'"),
                "the refusal names the entry: " + exception.getMessage());
    }

    /**
     * The state assembler seam (Task 5's diff_history pair diffs consume it): the
     * assembled state of an entry diffs EMPTY against the live capture right after
     * the save (the Task 2 materialization equivalence, through the new seam).
     */
    @Test
    void assembleStateMatchesLiveCaptureAfterSave() throws IOException {
        Fixture f = fixture();
        Path target = tmp.resolve("assemble-state.jipx");
        saveAsJipx(f.project, target);
        JIPipePersistentHistory store = f.project.getPersistentHistory();
        JIPipeSnapshotRestorer restorer = new JIPipeSnapshotRestorer(store);
        JIPipeProjectState assembled = restorer.assembleState(store.getEntries().get(0));
        assertTrue(JIPipeGraphDiffer.diff(assembled, JIPipeProjectState.capture(f.project)).isEmpty(),
                "the assembled state diffs empty against the live capture, both graphs: "
                        + JIPipeGraphDiffer.diff(assembled, JIPipeProjectState.capture(f.project)).toJson());
    }
}
