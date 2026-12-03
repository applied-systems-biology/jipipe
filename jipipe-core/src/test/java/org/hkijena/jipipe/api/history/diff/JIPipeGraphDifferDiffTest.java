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

package org.hkijena.jipipe.api.history.diff;

import com.fasterxml.jackson.databind.JsonNode;
import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.api.compartments.algorithms.JIPipeProjectCompartment;
import org.hkijena.jipipe.api.data.JIPipeInputDataSlot;
import org.hkijena.jipipe.api.data.JIPipeOutputDataSlot;
import org.hkijena.jipipe.api.nodes.JIPipeGraph;
import org.hkijena.jipipe.api.nodes.JIPipeGraphNode;
import org.hkijena.jipipe.api.nodes.JIPipeNodeInfo;
import org.hkijena.jipipe.api.project.JIPipeProject;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Tests the diff computation of the state-diff journal: {@link JIPipeGraphDiffer#diff(JIPipeGraphState,
 * JIPipeGraphState)} must report exactly the changed elements (whole-element granularity) and nothing
 * else, {@link JIPipeGraphDelta#toJson()} and {@link JIPipeGraphDelta#fromJson(JsonNode)} must round-trip
 * the delta, and the unmodified elements must cost nothing. Node infos are picked by capability
 * (instantiable, at least one input and one output slot, with a compatible slot pair), never by
 * registry size or node ID.
 */
public class JIPipeGraphDifferDiffTest {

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
     * The fixture: a project with compartment "A" holding two nodes of the same candidate type.
     * The nodes are not connected, so every test starts from an edge-free graph and the
     * compartment graph holds exactly the one compartment node.
     */
    private static final class Fixture {
        JIPipeProject project;
        UUID contextA;
        JIPipeGraphNode a1;
        JIPipeGraphNode a2;
        UUID a1Uuid;
        UUID a2Uuid;
    }

    private static Fixture fixtureWithTwoNodes() {
        List<JIPipeNodeInfo> infos = findConnectableNodeInfos();
        assumeTrue(!infos.isEmpty(), "no node type with input and output slots found in this environment");
        Fixture f = new Fixture();
        f.project = new JIPipeProject();
        JIPipeProjectCompartment a = f.project.addCompartment("A");
        f.contextA = a.getProjectCompartmentUUID();

        f.a1 = infos.get(0).newInstance();
        f.a2 = infos.get(0).newInstance();
        f.a1.setCustomName("A1");
        f.a1Uuid = f.project.getGraph().insertNode(f.a1, f.contextA);
        f.a2Uuid = f.project.getGraph().insertNode(f.a2, f.contextA);
        return f;
    }

    /**
     * Connects the first compatible slot pair of a source node to a target node and returns
     * the identity key of the created edge.
     */
    private static String connectAndReturnEdgeKey(Fixture f, JIPipeGraphNode source, UUID sourceUuid,
                                                  JIPipeGraphNode target, UUID targetUuid) {
        JIPipeGraph graph = f.project.getGraph();
        for (JIPipeOutputDataSlot out : source.getOutputSlots()) {
            for (JIPipeInputDataSlot in : target.getInputSlots()) {
                if (graph.canConnectFast(out, in, true)) {
                    graph.connect(out, in);
                    return JIPipeGraphState.edgeKey(sourceUuid, out.getName(), targetUuid, in.getName());
                }
            }
        }
        throw new AssertionError("no compatible slot pair for the candidate node type");
    }

    @Test
    void identicalStatesDiffToEmpty() {
        Fixture f = fixtureWithTwoNodes();
        JIPipeGraphState state = JIPipeGraphState.capture(f.project.getGraph());
        JIPipeGraphState stateAgain = JIPipeGraphState.capture(f.project.getGraph());
        JIPipeGraphDelta delta = JIPipeGraphDiffer.diff(state, stateAgain);
        assertTrue(delta.isEmpty(), "the graph delta of identical states must be empty");

        JIPipeProjectState projectState = JIPipeProjectState.capture(f.project);
        JIPipeProjectState projectStateAgain = JIPipeProjectState.capture(f.project);
        JIPipeProjectDelta projectDelta = JIPipeGraphDiffer.diff(projectState, projectStateAgain);
        assertTrue(projectDelta.isEmpty(), "the project delta of identical states must be empty");
    }

    @Test
    void addedNodeIsReportedAsAddedWithAfterJson() {
        Fixture f = fixtureWithTwoNodes();
        JIPipeGraphState before = JIPipeGraphState.capture(f.project.getGraph());
        JIPipeGraphNode added = findConnectableNodeInfos().get(0).newInstance();
        UUID newUuid = f.project.getGraph().insertNode(added, f.contextA);
        JIPipeGraphState after = JIPipeGraphState.capture(f.project.getGraph());

        JIPipeGraphDelta delta = JIPipeGraphDiffer.diff(before, after);
        assertFalse(delta.isEmpty());
        assertEquals(1, delta.getNodeChanges().size(), "exactly the inserted node is changed");
        assertEquals(0, delta.getEdgeChanges().size(), "no edges were created");
        JIPipeGraphElementChange change = delta.getNodeChanges().get(0);
        assertEquals(JIPipeGraphElementChange.Type.Added, change.getType());
        assertEquals(JIPipeGraphElementChange.ElementKind.Node, change.getElementKind());
        assertEquals(newUuid.toString(), change.getKey());
        assertNull(change.getBefore(), "an added node has no before state");
        assertNotNull(change.getAfter());
        assertFalse(change.getAfter().get("jipipe:node-info-id").isMissingNode(),
                "sanity: the after tree is a serialized node JSON");
        assertEquals(f.contextA.toString(), change.getAfter().get("jipipe:graph-compartment").asText(),
                "the after tree holds the serialized node state at capture time");
        assertNull(change.getRetainedInstance(), "the differ leaves the retained instance null");
    }

    @Test
    void removedNodeIsReportedAsRemovedWithBeforeJson() {
        Fixture f = fixtureWithTwoNodes();
        JIPipeGraphState before = JIPipeGraphState.capture(f.project.getGraph());
        f.project.getGraph().removeNode(f.a1, false);
        JIPipeGraphState after = JIPipeGraphState.capture(f.project.getGraph());

        JIPipeGraphDelta delta = JIPipeGraphDiffer.diff(before, after);
        assertFalse(delta.isEmpty());
        assertEquals(1, delta.getNodeChanges().size(), "exactly the removed node is changed");
        assertEquals(0, delta.getEdgeChanges().size(), "no edges were created or removed");
        JIPipeGraphElementChange change = delta.getNodeChanges().get(0);
        assertEquals(JIPipeGraphElementChange.Type.Removed, change.getType());
        assertEquals(JIPipeGraphElementChange.ElementKind.Node, change.getElementKind());
        assertEquals(f.a1Uuid.toString(), change.getKey());
        assertNotNull(change.getBefore(), "a removed node keeps its before state");
        assertEquals("A1", change.getBefore().get("jipipe:node:name").asText(),
                "the before tree is the serialized node state from capture time");
        assertNull(change.getAfter(), "a removed node has no after state");
        assertNull(change.getRetainedInstance(), "the differ leaves the retained instance null");
    }

    @Test
    void changedNodeKeepsBothTrees() {
        Fixture f = fixtureWithTwoNodes();
        JIPipeGraphState before = JIPipeGraphState.capture(f.project.getGraph());
        f.a1.setCustomName("A1-renamed");
        JIPipeGraphState after = JIPipeGraphState.capture(f.project.getGraph());

        JIPipeGraphDelta delta = JIPipeGraphDiffer.diff(before, after);
        assertFalse(delta.isEmpty());
        assertEquals(1, delta.getNodeChanges().size(), "exactly the renamed node is changed");
        assertEquals(0, delta.getEdgeChanges().size());
        JIPipeGraphElementChange change = delta.getNodeChanges().get(0);
        assertEquals(JIPipeGraphElementChange.Type.Changed, change.getType());
        assertEquals(JIPipeGraphElementChange.ElementKind.Node, change.getElementKind());
        assertEquals(f.a1Uuid.toString(), change.getKey());
        assertNotNull(change.getBefore());
        assertNotNull(change.getAfter());
        assertEquals("A1", change.getBefore().get("jipipe:node:name").asText());
        assertEquals("A1-renamed", change.getAfter().get("jipipe:node:name").asText());
        assertNotEquals(change.getBefore(), change.getAfter(), "the before and after trees differ");
    }

    @Test
    void edgeChangesUseIdentityKeys() {
        Fixture f = fixtureWithTwoNodes();
        JIPipeGraphState before = JIPipeGraphState.capture(f.project.getGraph());
        JIPipeGraphNode c = findConnectableNodeInfos().get(0).newInstance();
        UUID cUuid = f.project.getGraph().insertNode(c, f.contextA);
        String expectedEdgeKey = connectAndReturnEdgeKey(f, f.a2, f.a2Uuid, c, cUuid);
        JIPipeGraphState after = JIPipeGraphState.capture(f.project.getGraph());

        JIPipeGraphDelta delta = JIPipeGraphDiffer.diff(before, after);
        assertEquals(1, delta.getNodeChanges().size(), "the inserted node is the only node change");
        assertEquals(JIPipeGraphElementChange.Type.Added, delta.getNodeChanges().get(0).getType());
        assertEquals(cUuid.toString(), delta.getNodeChanges().get(0).getKey());
        assertEquals(1, delta.getEdgeChanges().size(), "the created connection is the only edge change");
        JIPipeGraphElementChange edgeChange = delta.getEdgeChanges().get(0);
        assertEquals(JIPipeGraphElementChange.Type.Added, edgeChange.getType());
        assertEquals(JIPipeGraphElementChange.ElementKind.Edge, edgeChange.getElementKind());
        assertEquals(expectedEdgeKey, edgeChange.getKey(),
                "the edge key follows the JIPipeGraphState.edgeKey format");
        assertNull(edgeChange.getBefore());
        assertNotNull(edgeChange.getAfter());
        assertTrue(edgeChange.getAfter().get("user-can-disconnect").asBoolean());
        assertNotNull(edgeChange.getAfter().get("metadata"), "the edge record carries its metadata");
    }

    @Test
    void membershipMoveIsANodeChange() {
        Fixture f = fixtureWithTwoNodes();
        JIPipeProjectCompartment b = f.project.addCompartment("B");
        UUID contextB = b.getProjectCompartmentUUID();
        JIPipeGraphState before = JIPipeGraphState.capture(f.project.getGraph());
        f.project.getGraph().moveNodeToCompartment(f.a1Uuid, contextB);
        JIPipeGraphState after = JIPipeGraphState.capture(f.project.getGraph());

        JIPipeGraphDelta delta = JIPipeGraphDiffer.diff(before, after);
        assertEquals(1, delta.getNodeChanges().size(), "the move is a node change, not an edge change");
        assertEquals(0, delta.getEdgeChanges().size());
        JIPipeGraphElementChange change = delta.getNodeChanges().get(0);
        assertEquals(JIPipeGraphElementChange.Type.Changed, change.getType());
        assertEquals(f.a1Uuid.toString(), change.getKey());
        assertEquals(f.contextA.toString(), change.getBefore().get("jipipe:graph-compartment").asText());
        assertEquals(contextB.toString(), change.getAfter().get("jipipe:graph-compartment").asText());
        assertNotEquals(change.getBefore().get("jipipe:graph-compartment"),
                change.getAfter().get("jipipe:graph-compartment"),
                "the membership field differs between before and after");
    }

    @Test
    void deltaJsonRoundTrips() {
        Fixture f = fixtureWithTwoNodes();
        JIPipeGraphState before = JIPipeGraphState.capture(f.project.getGraph());
        JIPipeGraphNode added = findConnectableNodeInfos().get(0).newInstance();
        UUID addedUuid = f.project.getGraph().insertNode(added, f.contextA);
        connectAndReturnEdgeKey(f, f.a1, f.a1Uuid, added, addedUuid);
        f.a1.setCustomName("A1-renamed");
        f.project.getGraph().removeNode(f.a2, false);
        JIPipeGraphState after = JIPipeGraphState.capture(f.project.getGraph());

        JIPipeGraphDelta delta = JIPipeGraphDiffer.diff(before, after);
        assertEquals(3, delta.getNodeChanges().size(), "one Added, one Removed, and one Changed node");
        assertEquals(1, delta.getEdgeChanges().size(), "one Added edge");
        JIPipeGraphElementChange removedChange = null;
        long addedNodes = 0, changedNodes = 0, removedNodes = 0;
        for (JIPipeGraphElementChange change : delta.getNodeChanges()) {
            switch (change.getType()) {
                case Added:
                    addedNodes++;
                    break;
                case Changed:
                    changedNodes++;
                    break;
                case Removed:
                    removedNodes++;
                    removedChange = change;
                    break;
                default:
                    break;
            }
        }
        assertEquals(1, addedNodes, "exactly one Added node (the inserted node)");
        assertEquals(1, changedNodes, "exactly one Changed node (the renamed node)");
        assertEquals(1, removedNodes, "exactly one Removed node (the removed node)");
        assertNotNull(removedChange, "the delta holds one Removed node change");
        JIPipeGraphNode retained = f.a2;
        removedChange.setRetainedInstance(retained);
        assertNotNull(removedChange.getRetainedInstance(), "the change holds the retained instance in memory");

        JsonNode json = delta.toJson();
        assertEquals(JIPipeGraphDelta.FORMAT_ID, json.get("format").asText());
        assertEquals(JIPipeGraphDelta.FORMAT_VERSION, json.get("version").asInt());
        for (JsonNode entry : json.get("nodes")) {
            assertEquals(4, entry.size(), "each change entry holds change, key, before, after and nothing else");
        }

        JIPipeGraphDelta roundTripped = JIPipeGraphDelta.fromJson(json);
        assertEquals(delta.getNodeChanges().size(), roundTripped.getNodeChanges().size());
        assertEquals(delta.getEdgeChanges().size(), roundTripped.getEdgeChanges().size());
        for (int i = 0; i < delta.getNodeChanges().size(); i++) {
            JIPipeGraphElementChange original = delta.getNodeChanges().get(i);
            JIPipeGraphElementChange restored = roundTripped.getNodeChanges().get(i);
            assertEquals(original.getType(), restored.getType());
            assertEquals(original.getElementKind(), restored.getElementKind());
            assertEquals(original.getKey(), restored.getKey());
            assertEquals(original.getBefore(), restored.getBefore());
            assertEquals(original.getAfter(), restored.getAfter());
        }
        for (int i = 0; i < delta.getEdgeChanges().size(); i++) {
            JIPipeGraphElementChange original = delta.getEdgeChanges().get(i);
            JIPipeGraphElementChange restored = roundTripped.getEdgeChanges().get(i);
            assertEquals(original.getType(), restored.getType());
            assertEquals(original.getElementKind(), restored.getElementKind());
            assertEquals(original.getKey(), restored.getKey());
            assertEquals(original.getBefore(), restored.getBefore());
            assertEquals(original.getAfter(), restored.getAfter());
        }
        for (JIPipeGraphElementChange restored : roundTripped.getNodeChanges()) {
            assertNull(restored.getRetainedInstance(),
                    "the retained instance is memory-only and not part of the JSON envelope");
        }
        assertSame(retained, removedChange.getRetainedInstance(),
                "the in-memory delta keeps the retained instance after the round trip");
    }

    @Test
    void unchangedElementsCostNothing() {
        Fixture f = fixtureWithTwoNodes();
        JIPipeGraph graph = f.project.getGraph();
        List<JIPipeNodeInfo> infos = findConnectableNodeInfos();
        assumeTrue(!infos.isEmpty(), "no node type with input and output slots found in this environment");
        for (int i = 2; i < 200; i++) {
            graph.insertNode(infos.get(0).newInstance(), f.contextA);
        }
        assertEquals(200, graph.getGraphNodes().size(), "sanity: 200 nodes are in the graph");
        JIPipeGraphState before = JIPipeGraphState.capture(graph);
        f.a1.setCustomName("Renamed");
        JIPipeGraphState after = JIPipeGraphState.capture(graph);

        JIPipeGraphDelta delta = JIPipeGraphDiffer.diff(before, after);
        assertEquals(1, delta.getNodeChanges().size(), "exactly the one renamed node is changed");
        assertEquals(f.a1Uuid.toString(), delta.getNodeChanges().get(0).getKey());
        assertEquals(JIPipeGraphElementChange.Type.Changed, delta.getNodeChanges().get(0).getType());
        assertTrue(delta.getEdgeChanges().isEmpty(), "the 199 untouched nodes cost nothing");
    }
}
