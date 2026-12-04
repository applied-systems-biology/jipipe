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
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.api.JIPipeProgressInfo;
import org.hkijena.jipipe.api.compartments.algorithms.JIPipeProjectCompartment;
import org.hkijena.jipipe.api.compartments.datatypes.JIPipeCompartmentOutputData;
import org.hkijena.jipipe.api.data.JIPipeDataSlot;
import org.hkijena.jipipe.api.data.JIPipeDefaultMutableSlotConfiguration;
import org.hkijena.jipipe.api.data.JIPipeInputDataSlot;
import org.hkijena.jipipe.api.data.JIPipeOutputDataSlot;
import org.hkijena.jipipe.api.history.diff.JIPipeGraphDiffer;
import org.hkijena.jipipe.api.history.diff.JIPipeGraphState;
import org.hkijena.jipipe.api.history.diff.JIPipeProjectDelta;
import org.hkijena.jipipe.api.history.diff.JIPipeProjectState;
import org.hkijena.jipipe.api.nodes.JIPipeGraph;
import org.hkijena.jipipe.api.nodes.JIPipeGraphNode;
import org.hkijena.jipipe.api.nodes.JIPipeNodeInfo;
import org.hkijena.jipipe.api.notifications.JIPipeNotificationInbox;
import org.hkijena.jipipe.api.project.JIPipeProject;
import org.hkijena.jipipe.api.project.jipx.JIPipeAISessionsPart;
import org.hkijena.jipipe.api.project.jipx.JIPipeProjectParts;
import org.hkijena.jipipe.api.validation.JIPipeValidationReport;
import org.hkijena.jipipe.api.validation.JIPipeValidationReportContext;
import org.hkijena.jipipe.utils.json.JsonUtils;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Tests the snapshot materializer: a project's materialized state becomes
 * content-addressed snapshot objects ({@link JIPipeSnapshotContent}) whose shape matches
 * the C1 diff engine's capture exactly. Pinned here: the tree path scheme (per-element
 * paths for both graphs plus one whole-document object per present optional part, no
 * ai-sessions), byte-stable hashing of identical states (the dedup key), the isolation of
 * changes (changing one node's parameter changes exactly that node's object), the
 * equivalence of the two materialization triggers (live project vs already-sliced part
 * documents), and the engine equivalence: the sliced node objects and edge records are the
 * capture's maps, and a project reassembled from the snapshot objects (the reload path)
 * diffs EMPTY against the capture of the live project, for both graphs.
 * <p>
 * The tests use the public API only (no reflection), real projects, and pick node infos by
 * capability with {@code assumeTrue}, matching the C1 history suites.
 */
public class JIPipePersistentSnapshotsTest {

    @BeforeAll
    static void ensureJIPipe() {
        JIPipe.ensureInstance();
    }

    /**
     * Returns the infos of registered node types that can be instantiated and have at least
     * one input slot and one output slot.
     */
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
     * The fixture: a project with two connected compartments "A" and "B" (compartment A has
     * an output slot, so the project graph holds the auto-created compartment-output node
     * with its derived visibility in B), two nodes of the same capability-picked type in A
     * connected by one edge, and one node in B. The first node carries a custom name, which
     * is the node's {@code jipipe:node:name} parameter: the renamed node with a set
     * parameter.
     * <p>
     * Edges are connected with the API default ({@code connect(slot, slot)}), so the
     * {@code user-can-disconnect} flag is true: the omit-when-default convention of
     * the serialization writes no flag into the edge's metadata, and the sliced edge
     * record derives {@code true} (absent = the deserialization default).
     */
    private static final class Fixture {
        JIPipeProject project;
        JIPipeGraphNode nodeA;
        JIPipeGraphNode nodeB;
        JIPipeGraphNode nodeC;
        UUID nodeAUuid;
        UUID nodeBUuid;
        UUID nodeCUuid;
        UUID contextA;
        UUID contextB;
    }

    private static Fixture fixture() {
        List<JIPipeNodeInfo> infos = findConnectableNodeInfos();
        assumeTrue(!infos.isEmpty(), "no node type with input and output slots found in this environment");
        Fixture f = new Fixture();
        f.project = new JIPipeProject();
        JIPipeProjectCompartment a = f.project.addCompartment("A");
        JIPipeProjectCompartment b = f.project.addCompartment("B");
        f.contextA = a.getProjectCompartmentUUID();
        f.contextB = b.getProjectCompartmentUUID();
        // A fresh compartment has only its sealed input slot; the wiring needs an output
        // slot (connectCompartments wires the first output slot to the target's input slot;
        // adding the slot also auto-creates the compartment-output node in the project graph)
        JIPipeDefaultMutableSlotConfiguration compartmentSlots =
                (JIPipeDefaultMutableSlotConfiguration) a.getSlotConfiguration();
        compartmentSlots.addOutputSlot("Out", "Compartment output", JIPipeCompartmentOutputData.class, true);
        f.project.connectCompartments(a, b);

        f.nodeA = infos.get(0).newInstance();
        f.nodeA.setCustomName("Renamed node");
        f.nodeAUuid = f.project.getGraph().insertNode(f.nodeA, f.contextA);
        f.nodeB = infos.get(0).newInstance();
        f.nodeBUuid = f.project.getGraph().insertNode(f.nodeB, f.contextA);
        f.nodeC = infos.get(0).newInstance();
        f.nodeCUuid = f.project.getGraph().insertNode(f.nodeC, f.contextB);

        boolean connected = false;
        outer:
        for (JIPipeOutputDataSlot out : f.nodeA.getOutputSlots()) {
            for (JIPipeInputDataSlot in : f.nodeB.getInputSlots()) {
                if (f.project.getGraph().canConnectFast(out, in, true)) {
                    f.project.getGraph().connect(out, in);
                    connected = true;
                    break outer;
                }
            }
        }
        assumeTrue(connected, "no compatible slot pair for the candidate node type");
        return f;
    }

    /**
     * The engine edge keys of a graph's edges.
     */
    private static Set<String> edgeKeys(JIPipeGraph graph) {
        Set<String> result = new LinkedHashSet<>();
        for (Map.Entry<JIPipeDataSlot, JIPipeDataSlot> edge : graph.getSlotEdges()) {
            result.add(JIPipeGraphState.edgeKey(graph.getUUIDOf(edge.getKey().getNode()), edge.getKey().getName(),
                    graph.getUUIDOf(edge.getValue().getNode()), edge.getValue().getName()));
        }
        return result;
    }

    /**
     * The tree paths of a graph's nodes under the given prefix.
     */
    private static Set<String> nodePaths(JIPipeGraph graph, String prefix) {
        Set<String> result = new LinkedHashSet<>();
        for (JIPipeGraphNode node : graph.getGraphNodes()) {
            result.add(prefix + "/nodes/" + graph.getUUIDOf(node));
        }
        return result;
    }

    /**
     * The JSON object stored under a tree path (parsed from the snapshot's canonical bytes).
     */
    private static JsonNode objectOf(JIPipeSnapshotContent content, String path) throws IOException {
        String hash = content.getTree().get(path);
        assertNotNull(hash, "the tree holds the path: " + path);
        byte[] bytes = content.getObjects().get(hash);
        assertNotNull(bytes, "the snapshot holds the object of the path: " + path);
        return JsonUtils.getObjectMapper().readTree(bytes);
    }

    /**
     * The canonical compact JSON string of a node (the comparison key for the normalized
     * dependencies array, whose element order the save does not stabilize).
     */
    private static String canonicalJson(JsonNode node) throws IOException {
        return new String(JsonUtils.getObjectMapper().writeValueAsBytes(node), StandardCharsets.UTF_8);
    }

    /**
     * The sorted canonical JSON strings of an array's elements.
     */
    private static List<String> sortedCanonicalElements(JsonNode array) throws IOException {
        List<String> result = new ArrayList<>();
        for (JsonNode element : array) {
            result.add(canonicalJson(element));
        }
        result.sort(String::compareTo);
        return result;
    }

    /**
     * Asserts that the sliced node object is the captured node state with the captured
     * visibility set stamped in (the {@code jipipe:visible-compartments} field of the
     * engine's comparison form, absent for an empty set): the shape the differ compares.
     */
    private static void assertSlicedNodeMatchesCapture(JsonNode sliced, JsonNode captured,
                                                       Set<UUID> capturedVisibility, String label) {
        assertTrue(sliced.isObject(), label + ": the sliced node object is an object");
        ObjectNode base = sliced.deepCopy();
        JsonNode stamp = base.remove(JIPipeGraphDiffer.VISIBLE_COMPARTMENTS_FIELD);
        assertEquals(captured, base, label + ": the sliced object is the captured node state");
        if (capturedVisibility == null || capturedVisibility.isEmpty()) {
            assertNull(stamp, label + ": no visibility stamp for an empty captured set");
        } else {
            assertNotNull(stamp, label + ": the visibility stamp is present");
            ArrayNode expected = JsonUtils.getObjectMapper().createArrayNode();
            for (UUID uuid : new TreeSet<>(capturedVisibility)) {
                expected.add(uuid.toString());
            }
            assertEquals(expected, stamp, label + ": the stamp equals the captured visibility set");
        }
    }

    /**
     * Reassembles the part documents from the snapshot's objects: the two graph documents
     * from their per-element objects, every whole-document part from its object. This is
     * the reload path: the result feeds {@link JIPipeProjectParts#assembleParts} and
     * {@link JIPipeProject#fromJson}.
     */
    private static Map<String, JsonNode> reassembleParts(JIPipeSnapshotContent content) throws IOException {
        ObjectMapper mapper = JsonUtils.getObjectMapper();
        Map<String, JsonNode> parts = new LinkedHashMap<>();
        for (String prefix : List.of("graph", "compartment-graph")) {
            ObjectNode document = mapper.createObjectNode();
            ObjectNode nodes = document.putObject("nodes");
            ArrayNode edges = document.putArray("edges");
            String nodesPrefix = prefix + "/nodes/";
            String edgesPrefix = prefix + "/edges/";
            for (Map.Entry<String, String> entry : content.getTree().entrySet()) {
                String path = entry.getKey();
                if (path.startsWith(nodesPrefix)) {
                    nodes.set(path.substring(nodesPrefix.length()), objectOf(content, path));
                } else if (path.startsWith(edgesPrefix)) {
                    String key = path.substring(edgesPrefix.length());
                    JsonNode record = objectOf(content, path);
                    int arrow = key.indexOf("->");
                    assertTrue(arrow > 0, "the edge key has the engine format: " + key);
                    String source = key.substring(0, arrow);
                    String target = key.substring(arrow + 2);
                    int sourcePipe = source.indexOf('|');
                    int targetPipe = target.indexOf('|');
                    assertTrue(sourcePipe > 0 && targetPipe > 0, "the edge key has the engine format: " + key);
                    ObjectNode edge = edges.addObject();
                    edge.put("source-node", source.substring(0, sourcePipe));
                    edge.put("source-slot", source.substring(sourcePipe + 1));
                    edge.put("target-node", target.substring(0, targetPipe));
                    edge.put("target-slot", target.substring(targetPipe + 1));
                    edge.set("metadata", record.get("metadata"));
                }
            }
            if (prefix.equals("graph")) {
                parts.put("graph", document);
            } else {
                ObjectNode compartments = mapper.createObjectNode();
                compartments.set("compartment-graph", document);
                parts.put("compartments", compartments);
            }
        }
        for (String path : content.getTree().keySet()) {
            if (path.contains("/")) {
                continue;
            }
            parts.put(path, objectOf(content, path));
        }
        return parts;
    }

    /**
     * The tree holds a path for every node and edge of both graphs and one whole-document
     * path per present optional part; no ai-sessions path exists. Every path references a
     * stored object; the whole-document objects are the part documents (the dependencies
     * array up to its element order, which the save does not stabilize).
     */
    @Test
    void treeCoversAllGraphElementsAndDocuments() throws IOException {
        Fixture f = fixture();
        JIPipeSnapshotContent content = JIPipePersistentSnapshots.materialize(f.project);
        Map<String, String> tree = content.getTree();

        for (String path : nodePaths(f.project.getGraph(), "graph")) {
            assertTrue(tree.containsKey(path), "the tree holds the graph node path: " + path);
        }
        for (String path : nodePaths(f.project.getCompartmentGraph(), "compartment-graph")) {
            assertTrue(tree.containsKey(path), "the tree holds the compartment graph node path: " + path);
        }
        for (String key : edgeKeys(f.project.getGraph())) {
            assertTrue(tree.containsKey("graph/edges/" + key), "the tree holds the graph edge path: " + key);
        }
        for (String key : edgeKeys(f.project.getCompartmentGraph())) {
            assertTrue(tree.containsKey("compartment-graph/edges/" + key),
                    "the tree holds the compartment graph edge path: " + key);
        }

        // One whole-document path per present part (the two graph parts are sliced
        // per element instead; ai-sessions is never a document part)
        Map<String, JsonNode> parts = JIPipeProjectParts.sliceParts(f.project);
        int documentParts = 0;
        for (String partKey : parts.keySet()) {
            if (partKey.equals("graph") || partKey.equals("compartments")
                    || partKey.equals(JIPipeAISessionsPart.PART_KEY)) {
                continue;
            }
            documentParts++;
            assertTrue(tree.containsKey(partKey), "the tree holds the document part: " + partKey);
            JsonNode sliced = objectOf(content, partKey);
            if (partKey.equals("dependencies")) {
                assertEquals(sortedCanonicalElements(parts.get(partKey)), sortedCanonicalElements(sliced),
                        "the dependencies object holds the part's elements (order normalized)");
            } else {
                assertEquals(parts.get(partKey), sliced, "the object of the part equals the part document");
            }
        }

        int expectedSize = nodePaths(f.project.getGraph(), "graph").size()
                + nodePaths(f.project.getCompartmentGraph(), "compartment-graph").size()
                + edgeKeys(f.project.getGraph()).size()
                + edgeKeys(f.project.getCompartmentGraph()).size()
                + documentParts;
        assertEquals(expectedSize, tree.size(), "the tree holds exactly the element and document paths");

        for (String path : tree.keySet()) {
            assertFalse(path.startsWith(JIPipeAISessionsPart.PART_KEY), "no ai-sessions path: " + path);
        }
        for (Map.Entry<String, String> entry : tree.entrySet()) {
            assertTrue(content.getObjects().containsKey(entry.getValue()),
                    "the object of the path is stored: " + entry.getKey());
            assertNotNull(objectOf(content, entry.getKey()), "the object parses as JSON: " + entry.getKey());
        }
    }

    /**
     * Materializing twice without changes produces equal tree documents (byte-equal), equal
     * tree hashes, and byte-equal objects: the dedup key of a snapshot is stable.
     */
    @Test
    void identicalStatesProduceIdenticalHashes() throws IOException {
        Fixture f = fixture();
        JIPipeSnapshotContent first = JIPipePersistentSnapshots.materialize(f.project);
        JIPipeSnapshotContent second = JIPipePersistentSnapshots.materialize(f.project);

        assertArrayEquals(first.getTreeDocument(), second.getTreeDocument(),
                "the tree documents are byte-equal");
        assertEquals(first.getTreeHash(), second.getTreeHash(), "the tree hashes are equal");
        assertEquals(first.getTree(), second.getTree(), "the trees assign the same hashes");
        for (Map.Entry<String, String> entry : first.getTree().entrySet()) {
            assertArrayEquals(first.getObjects().get(entry.getValue()), second.getObjects().get(entry.getValue()),
                    "the objects are byte-equal: " + entry.getKey());
        }
    }

    /**
     * Changing one node's parameter (the node name) changes exactly that node's object
     * hash; all other hashes are equal.
     */
    @Test
    void changedStateChangesOnlyTheChangedObjects() throws IOException {
        Fixture f = fixture();
        JIPipeSnapshotContent before = JIPipePersistentSnapshots.materialize(f.project);

        f.nodeA.setCustomName("Changed parameter value");

        JIPipeSnapshotContent after = JIPipePersistentSnapshots.materialize(f.project);
        assertNotEquals(before.getTreeHash(), after.getTreeHash(), "the tree hash changed");

        Set<String> changedPaths = new TreeSet<>();
        for (String path : before.getTree().keySet()) {
            if (!before.getTree().get(path).equals(after.getTree().get(path))) {
                changedPaths.add(path);
            }
        }
        assertEquals(Set.of("graph/nodes/" + f.nodeAUuid), changedPaths,
                "exactly the changed node's object hash differs");
    }

    /**
     * materialize(project) and materialize over the sliced part documents produce identical
     * trees: the two triggers share one implementation (the writer hands over the parts it
     * already materialized; no second project serialization).
     */
    @Test
    void partSliceMatchesFileSlice() throws IOException {
        Fixture f = fixture();
        JIPipeSnapshotContent fromProject = JIPipePersistentSnapshots.materialize(f.project);
        JIPipeSnapshotContent fromParts = JIPipePersistentSnapshots.materialize(JIPipeProjectParts.sliceParts(f.project));

        assertEquals(fromProject.getTree(), fromParts.getTree(), "the trees are identical");
        assertArrayEquals(fromProject.getTreeDocument(), fromParts.getTreeDocument(),
                "the tree documents are byte-equal");
        assertEquals(fromProject.getTreeHash(), fromParts.getTreeHash(), "the tree hashes are equal");
    }

    /**
     * THE equivalence test: the sliced objects are the engine capture's maps (node objects
     * with the captured visibility sets stamped in, edge records equal, both graphs), and a
     * project reassembled from the snapshot objects (the reload path: assembleParts +
     * fromJson) diffs EMPTY against the capture of the live project, for both graphs.
     */
    @Test
    void persistedSnapshotMatchesEngineCapture() throws IOException {
        Fixture f = fixture();
        JIPipeSnapshotContent content = JIPipePersistentSnapshots.materialize(f.project);
        JIPipeProjectState live = JIPipeProjectState.capture(f.project);

        // The sliced node objects and edge records ARE the capture's maps
        for (Map.Entry<String, JsonNode> entry : live.getGraph().getNodeStates().entrySet()) {
            assertSlicedNodeMatchesCapture(objectOf(content, "graph/nodes/" + entry.getKey()), entry.getValue(),
                    live.getGraph().getVisibilitySets().get(entry.getKey()),
                    "graph node " + entry.getKey());
        }
        for (Map.Entry<String, JsonNode> entry : live.getGraph().getEdgeStates().entrySet()) {
            assertEquals(entry.getValue(), objectOf(content, "graph/edges/" + entry.getKey()),
                    "the sliced edge record equals the captured edge state: " + entry.getKey());
        }
        for (Map.Entry<String, JsonNode> entry : live.getCompartmentGraph().getNodeStates().entrySet()) {
            assertSlicedNodeMatchesCapture(objectOf(content, "compartment-graph/nodes/" + entry.getKey()),
                    entry.getValue(), live.getCompartmentGraph().getVisibilitySets().get(entry.getKey()),
                    "compartment graph node " + entry.getKey());
        }
        for (Map.Entry<String, JsonNode> entry : live.getCompartmentGraph().getEdgeStates().entrySet()) {
            assertEquals(entry.getValue(), objectOf(content, "compartment-graph/edges/" + entry.getKey()),
                    "the sliced compartment edge record equals the captured edge state: " + entry.getKey());
        }

        // End to end: reassembling the parts from the snapshot (the reload path) and
        // loading them into a fresh project diffs EMPTY against the live capture, for
        // both graphs
        Map<String, JsonNode> parts = reassembleParts(content);
        JsonNode monolith = JIPipeProjectParts.assembleParts(parts, JIPipe.getJIPipeVersion());
        JIPipeProject reloaded = new JIPipeProject();
        reloaded.fromJson(monolith, JIPipeValidationReportContext.UNSPECIFIED,
                new JIPipeValidationReport(), new JIPipeNotificationInbox(), JIPipeProgressInfo.SILENT);

        JIPipeProjectDelta delta = JIPipeGraphDiffer.diff(JIPipeProjectState.capture(reloaded), live);
        assertTrue(delta.isEmpty(), "the reloaded project diffs empty against the live capture, both graphs: "
                + delta.toJson());
    }

    /**
     * The fixture for the false-flag tests: one compartment, two connectable nodes
     * of the same capability-picked type in it, connected with {@code connect(slot,
     * slot, false)}, so the live edge cannot be disconnected by users. (The nodes
     * need a compartment: the project reader treats an empty compartment string as
     * a legacy compartment id and removes the node as a ghost.)
     */
    private static final class FalseFlagFixture {
        JIPipeProject project;
        JIPipeGraphNode source;
        JIPipeGraphNode target;
        JIPipeDataSlot sourceSlot;
        JIPipeDataSlot targetSlot;
    }

    private static FalseFlagFixture falseFlagFixture() {
        List<JIPipeNodeInfo> infos = findConnectableNodeInfos();
        assumeTrue(!infos.isEmpty(), "no node type with input and output slots found in this environment");
        FalseFlagFixture f = new FalseFlagFixture();
        f.project = new JIPipeProject();
        UUID context = f.project.addCompartment("A").getProjectCompartmentUUID();
        f.source = infos.get(0).newInstance();
        f.project.getGraph().insertNode(f.source, context);
        f.target = infos.get(0).newInstance();
        f.project.getGraph().insertNode(f.target, context);
        boolean connected = false;
        outer:
        for (JIPipeOutputDataSlot out : f.source.getOutputSlots()) {
            for (JIPipeInputDataSlot in : f.target.getInputSlots()) {
                if (f.project.getGraph().canConnectFast(out, in, true)) {
                    f.project.getGraph().connect(out, in, false);
                    f.sourceSlot = out;
                    f.targetSlot = in;
                    connected = true;
                    break outer;
                }
            }
        }
        assumeTrue(connected, "no compatible slot pair for the candidate node type");
        return f;
    }

    /**
     * The engine edge key of a graph's slot edge (the source/target slots must be
     * edges of the given graph).
     */
    private static String slotEdgeKey(JIPipeGraph graph, JIPipeDataSlot source, JIPipeDataSlot target) {
        return JIPipeGraphState.edgeKey(graph.getUUIDOf(source.getNode()), source.getName(),
                graph.getUUIDOf(target.getNode()), target.getName());
    }

    /**
     * The container-bytes pin for existing projects: an all-default edge (flag true)
     * serializes exactly the legacy metadata shape (ui-shape, uuid, control-points)
     * with NO user-can-disconnect property (the omit-when-default convention), so the
     * graph part bytes of every existing container are unchanged by the flag's
     * serialization.
     */
    @Test
    void defaultEdgesKeepTheLegacyMetadataShape() throws IOException {
        Fixture f = fixture();
        JIPipeSnapshotContent content = JIPipePersistentSnapshots.materialize(f.project);
        List<String> prefixes = List.of("graph", "compartment-graph");
        for (String prefix : prefixes) {
            JIPipeGraph graph = prefix.equals("graph") ? f.project.getGraph() : f.project.getCompartmentGraph();
            for (Map.Entry<JIPipeDataSlot, JIPipeDataSlot> edge : graph.getSlotEdges()) {
                String path = prefix + "/edges/" + slotEdgeKey(graph, edge.getKey(), edge.getValue());
                JsonNode record = objectOf(content, path);
                assertTrue(record.get("user-can-disconnect").asBoolean(),
                        path + ": the default edge records the deserialization default true");
                JsonNode metadata = record.get("metadata");
                assertFalse(metadata.has("user-can-disconnect"),
                        path + ": omit-when-default - no flag is written for a default edge "
                                + "(existing containers keep byte-identical round trips)");
                Set<String> fieldNames = new TreeSet<>();
                metadata.fieldNames().forEachRemaining(fieldNames::add);
                assertEquals(new TreeSet<>(List.of("ui-shape", "uuid", "control-points")), fieldNames,
                        path + ": the metadata keeps the legacy shape");
            }
        }
    }

    /**
     * A false-flag edge round-trips: the snapshot record carries the flag (the
     * serialized metadata carries it too, written only when false), the record equals
     * the engine capture of the live edge, the reload path reconnects the edge with
     * the false flag, and the reloaded project diffs EMPTY against the live capture.
     */
    @Test
    void falseFlagEdgeMatchesCaptureAndRoundTrips() throws IOException {
        FalseFlagFixture f = falseFlagFixture();
        JIPipeGraph graph = f.project.getGraph();
        String key = slotEdgeKey(graph, f.sourceSlot, f.targetSlot);
        assertFalse(graph.canUserDisconnect(f.sourceSlot, f.targetSlot), "fixture: the live edge is connected with false");

        JIPipeSnapshotContent content = JIPipePersistentSnapshots.materialize(f.project);
        JsonNode record = objectOf(content, "graph/edges/" + key);
        assertFalse(record.get("user-can-disconnect").asBoolean(), "the snapshot record carries the false flag");
        assertTrue(record.get("metadata").has("user-can-disconnect"),
                "the serialized metadata carries the flag (written only when false)");
        assertFalse(record.get("metadata").get("user-can-disconnect").asBoolean());

        JIPipeProjectState live = JIPipeProjectState.capture(f.project);
        assertEquals(live.getGraph().getEdgeStates().get(key), record,
                "the sliced edge record equals the captured edge state of the false-flag edge");

        Map<String, JsonNode> parts = reassembleParts(content);
        JsonNode monolith = JIPipeProjectParts.assembleParts(parts, JIPipe.getJIPipeVersion());
        JIPipeProject reloaded = new JIPipeProject();
        reloaded.fromJson(monolith, JIPipeValidationReportContext.UNSPECIFIED,
                new JIPipeValidationReport(), new JIPipeNotificationInbox(), JIPipeProgressInfo.SILENT);

        JIPipeGraphNode reloadedSource = reloaded.getGraph().getNodeByUUID(graph.getUUIDOf(f.source));
        JIPipeGraphNode reloadedTarget = reloaded.getGraph().getNodeByUUID(graph.getUUIDOf(f.target));
        assertNotNull(reloadedSource);
        assertNotNull(reloadedTarget);
        assertFalse(reloaded.getGraph().canUserDisconnect(
                        reloadedSource.getOutputSlotMap().get(f.sourceSlot.getName()),
                        reloadedTarget.getInputSlotMap().get(f.targetSlot.getName())),
                "the reloaded edge keeps the false flag");

        JIPipeProjectDelta delta = JIPipeGraphDiffer.diff(JIPipeProjectState.capture(reloaded), live);
        assertTrue(delta.isEmpty(), "the reloaded project diffs empty against the live capture: " + delta.toJson());
    }

    /**
     * {@code edgesFromJson} honors the stored flag at the reconnect: an explicit
     * false reconnects false, an explicit true and an ABSENT flag reconnect true.
     * The graph document is the exact graph part document of a live false-flag
     * project, with the edge's metadata flag rewritten per case.
     */
    @Test
    void edgesFromJsonHonorsTheStoredFlag() throws IOException {
        FalseFlagFixture f = falseFlagFixture();
        JIPipeGraph graph = f.project.getGraph();
        String sourceSlotName = f.sourceSlot.getName();
        String targetSlotName = f.targetSlot.getName();
        UUID sourceUuid = graph.getUUIDOf(f.source);
        UUID targetUuid = graph.getUUIDOf(f.target);

        ObjectNode graphDocument = (ObjectNode) JIPipeProjectParts.sliceParts(f.project).get("graph");
        ObjectNode metadata = null;
        for (JsonNode edge : graphDocument.get("edges")) {
            if (edge.get("source-node").asText().equals(sourceUuid.toString())
                    && edge.get("target-node").asText().equals(targetUuid.toString())
                    && edge.get("source-slot").asText().equals(sourceSlotName)) {
                metadata = (ObjectNode) edge.get("metadata");
                break;
            }
        }
        assertNotNull(metadata, "the edge document carries a metadata object");
        assertFalse(metadata.path("user-can-disconnect").asBoolean(true), "fixture: the writer omitted nothing, the flag is false");

        // Explicit false
        JIPipeGraph reloaded = new JIPipeGraph();
        reloaded.fromJson(graphDocument.deepCopy(), JIPipeValidationReportContext.UNSPECIFIED,
                new JIPipeValidationReport(), new JIPipeNotificationInbox());
        assertFalse(reloaded.canUserDisconnect(
                        reloaded.getNodeByUUID(sourceUuid).getOutputSlotMap().get(sourceSlotName),
                        reloaded.getNodeByUUID(targetUuid).getInputSlotMap().get(targetSlotName)),
                "an explicit false reconnects false");

        // Explicit true
        metadata.put("user-can-disconnect", true);
        reloaded = new JIPipeGraph();
        reloaded.fromJson(graphDocument.deepCopy(), JIPipeValidationReportContext.UNSPECIFIED,
                new JIPipeValidationReport(), new JIPipeNotificationInbox());
        assertTrue(reloaded.canUserDisconnect(
                        reloaded.getNodeByUUID(sourceUuid).getOutputSlotMap().get(sourceSlotName),
                        reloaded.getNodeByUUID(targetUuid).getInputSlotMap().get(targetSlotName)),
                "an explicit true reconnects true");

        // Absent (the pre-#1435 container shape)
        metadata.remove("user-can-disconnect");
        reloaded = new JIPipeGraph();
        reloaded.fromJson(graphDocument.deepCopy(), JIPipeValidationReportContext.UNSPECIFIED,
                new JIPipeValidationReport(), new JIPipeNotificationInbox());
        assertTrue(reloaded.canUserDisconnect(
                        reloaded.getNodeByUUID(sourceUuid).getOutputSlotMap().get(sourceSlotName),
                        reloaded.getNodeByUUID(targetUuid).getInputSlotMap().get(targetSlotName)),
                "an absent flag reconnects true (the default)");
    }
}
