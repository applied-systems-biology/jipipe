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
import org.hkijena.jipipe.api.data.JIPipeDataSlot;
import org.hkijena.jipipe.api.data.JIPipeInputDataSlot;
import org.hkijena.jipipe.api.data.JIPipeOutputDataSlot;
import org.hkijena.jipipe.api.nodes.JIPipeGraph;
import org.hkijena.jipipe.api.nodes.JIPipeGraphNode;
import org.hkijena.jipipe.api.nodes.JIPipeNodeInfo;
import org.hkijena.jipipe.api.project.JIPipeProject;
import org.hkijena.jipipe.api.validation.JIPipeValidationReport;
import org.hkijena.jipipe.api.validation.JIPipeValidationReportContext;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Tests the live apply of the state-diff journal: {@link JIPipeGraphDiffer#applyToProject(JIPipeProject,
 * JIPipeProjectDelta, boolean)} and {@link JIPipeGraphDiffer#applyToGraph(JIPipeGraph, JIPipeGraphDelta,
 * boolean)} mutate the live graphs through the graph's own primitives, so they fire the same events
 * user mutations fire, keep instance identity where the aspect of the change allows (membership-only
 * and visibility-only changes, and the inverse of a removal when the retained instance is held), and
 * restore alias and visibility overrides on every insertion. Node infos are picked by capability
 * (instantiable, at least one input and one output slot, with a compatible slot pair), never by
 * registry size or node ID.
 */
public class JIPipeGraphDifferApplyTest {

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
     * The fixture: a project with compartments "A" and "B" holding two nodes of the same
     * candidate type in A, named A1 and A2. The nodes are not connected, so every test
     * starts from an edge-free project graph.
     */
    private static final class Fixture {
        JIPipeProject project;
        UUID contextA;
        UUID contextB;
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
        JIPipeProjectCompartment b = f.project.addCompartment("B");
        f.contextB = b.getProjectCompartmentUUID();

        f.a1 = infos.get(0).newInstance();
        f.a2 = infos.get(0).newInstance();
        f.a1.setCustomName("A1");
        f.a2.setCustomName("A2");
        f.a1Uuid = f.project.getGraph().insertNode(f.a1, f.contextA);
        f.a2Uuid = f.project.getGraph().insertNode(f.a2, f.contextA);
        return f;
    }

    /**
     * Connects the first compatible slot pair of a source node to a target node and returns
     * the identity key of the created edge.
     */
    private static String connectAndReturnEdgeKey(JIPipeGraph graph, JIPipeGraphNode source, UUID sourceUuid,
                                                  JIPipeGraphNode target, UUID targetUuid) {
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

    /**
     * Returns a candidate node with the given custom name.
     */
    private static JIPipeGraphNode newNamedNode(String name) {
        JIPipeGraphNode node = findConnectableNodeInfos().get(0).newInstance();
        node.setCustomName(name);
        return node;
    }

    /**
     * A fresh, disjoint project whose live graphs are a deserialization of the given project
     * state: the compartment nodes and all project-graph nodes are re-inserted under their
     * original UUIDs (so the state's node trees, with their compartment memberships, apply to
     * the copy unchanged), and no node instance is shared with any live graph.
     */
    private static JIPipeProject freshCopy(JIPipeProjectState state) {
        JIPipeProject copy = new JIPipeProject();
        for (Map.Entry<String, JsonNode> entry : state.getCompartmentGraph().getNodeStates().entrySet()) {
            JIPipeGraphNode compartment = JIPipeGraphState.deserializeNode(entry.getValue(),
                    JIPipeValidationReportContext.UNSPECIFIED, new JIPipeValidationReport());
            assertNotNull(compartment, "the deserialized compartment " + entry.getKey() + " must not be null");
            copy.getCompartmentGraph().insertNode(UUID.fromString(entry.getKey()), compartment, (UUID) null);
        }
        for (Map.Entry<String, JsonNode> entry : state.getGraph().getNodeStates().entrySet()) {
            JIPipeGraphNode node = JIPipeGraphState.deserializeNode(entry.getValue(),
                    JIPipeValidationReportContext.UNSPECIFIED, new JIPipeValidationReport());
            assertNotNull(node, "the deserialized node " + entry.getKey() + " must not be null");
            UUID compartment = state.getGraph().getCompartmentOfNode(entry.getKey());
            copy.getGraph().insertNode(UUID.fromString(entry.getKey()), node, compartment);
        }
        copy.rebuildCompartmentsFromGraph();
        return copy;
    }

    /**
     * The round-trip assertions: the node UUID sets, the edge records, the visibility sets, and
     * the node names and types agree between the reference state and the applied state. The
     * full node trees are not compared, because the UI-location keys of a moved node are not
     * remapped by the move, so the location entries of a moved node legitimately differ in key.
     */
    private static void assertRoundTripMatches(JIPipeProjectState reference, JIPipeProjectState applied) {
        assertEquals(reference.getGraph().getNodeStates().keySet(), applied.getGraph().getNodeStates().keySet(),
                "both states hold the same node UUIDs");
        assertEquals(reference.getGraph().getEdgeStates(), applied.getGraph().getEdgeStates(),
                "both states hold the same edge records");
        assertEquals(reference.getGraph().getVisibilitySets(), applied.getGraph().getVisibilitySets(),
                "both states hold the same visibility sets");
        assertEquals(reference.getCompartmentGraph().getNodeStates().keySet().size(),
                applied.getCompartmentGraph().getNodeStates().keySet().size(),
                "both states hold the same number of compartments");
        for (Map.Entry<String, JsonNode> entry : reference.getGraph().getNodeStates().entrySet()) {
            JsonNode appliedTree = applied.getGraph().getNodeStates().get(entry.getKey());
            assertNotNull(appliedTree, "the applied state holds the node " + entry.getKey());
            assertEquals(entry.getValue().get("jipipe:node:name"), appliedTree.get("jipipe:node:name"),
                    "the node " + entry.getKey() + " keeps its name");
            assertEquals(entry.getValue().get("jipipe:node-info-id"), appliedTree.get("jipipe:node-info-id"),
                    "the node " + entry.getKey() + " keeps its type");
        }
    }

    /**
     * A live recorder of the graph events the apply is expected to fire, one per emitter of
     * the given graph. The tags: added/removed carry the node's name, connected/disconnected
     * carry the source slot's name, and changed is the bare graph-change event.
     */
    private static final class EventRecorder {
        final List<String> events = new ArrayList<>();

        EventRecorder(JIPipeGraph graph) {
            graph.getNodeAddedEventEmitter().subscribe(event -> events.add("added:" + event.getNode().getName()));
            graph.getNodeRemovedEventEmitter().subscribe(event -> events.add("removed:" + event.getNode().getName()));
            graph.getNodeConnectedEventEmitter().subscribe(event -> events.add("connected:" + event.getSource().getName()));
            graph.getNodeDisconnectedEventEmitter().subscribe(event -> events.add("disconnected:" + event.getSource().getName()));
            graph.getGraphChangedEventEmitter().subscribe(event -> events.add("changed"));
        }
    }

    /**
     * The source slot name of an edge key: {@code <src>|<slot>-><tgt>|<slot>}.
     */
    private static String sourceSlotNameOf(String edgeKey) {
        return edgeKey.substring(edgeKey.indexOf('|') + 1, edgeKey.indexOf("->"));
    }

    @Test
    void forwardThenInverseRoundTripsTheLiveGraph() {
        Fixture f = fixtureWithTwoNodes();
        JIPipeProjectState s0 = JIPipeProjectState.capture(f.project);

        // The mutation, on a fresh copy of S0: add a node, connect it, move a node into B.
        // The copy keeps S0's UUIDs, so the delta applies to any other copy of S0
        JIPipeProject p1 = freshCopy(s0);
        UUID cUuid = p1.getGraph().insertNode(newNamedNode("C"), f.contextA);
        connectAndReturnEdgeKey(p1.getGraph(), p1.getGraph().getNodeByUUID(f.a1Uuid), f.a1Uuid,
                p1.getGraph().getNodeByUUID(cUuid), cUuid);
        p1.getGraph().moveNodeToCompartment(f.a2Uuid, f.contextB);
        JIPipeProjectState s1 = JIPipeProjectState.capture(p1);

        JIPipeProjectDelta delta = JIPipeGraphDiffer.diff(s0, s1);
        assertFalse(delta.isEmpty(), "the mutation produced a non-empty delta");
        assertEquals(2, delta.getGraph().getNodeChanges().size(),
                "the added node and the moved node are the node changes");
        assertEquals(1, delta.getGraph().getEdgeChanges().size(), "the connect is the only edge change");

        // Forward: a fresh copy of S0 becomes S1
        JIPipeProject copy = freshCopy(s0);
        JIPipeGraphDiffer.applyToProject(copy, delta, true);
        assertRoundTripMatches(s1, JIPipeProjectState.capture(copy));

        // Inverse: back to S0
        JIPipeGraphDiffer.applyToProject(copy, delta, false);
        assertRoundTripMatches(s0, JIPipeProjectState.capture(copy));
    }

    @Test
    void removedNodeIsReRegisteredWithItsInstance() {
        Fixture f = fixtureWithTwoNodes();
        JIPipeGraph graph = f.project.getGraph();
        JIPipeGraphState before = JIPipeGraphState.capture(graph);
        graph.removeNode(f.a1, false);
        JIPipeGraphState after = JIPipeGraphState.capture(graph);

        JIPipeGraphDelta delta = JIPipeGraphDiffer.diff(before, after);
        JIPipeGraphElementChange removedChange = delta.getNodeChanges().get(0);
        assertEquals(JIPipeGraphElementChange.Type.Removed, removedChange.getType());
        // The journal sets the retained instance when it closes the entry; here the test
        // stands in for it (the apply must not require the journal).
        removedChange.setRetainedInstance(f.a1);

        JIPipeGraphDiffer.applyToGraph(graph, delta, false);
        assertSame(f.a1, graph.getNodeByUUID(f.a1Uuid),
                "the inverse of a removal re-registers the retained instance");
        assertNull(removedChange.getRetainedInstance(),
                "the retained reference is cleared once the instance is re-registered");
    }

    @Test
    void removedNodeWithoutRetainedInstanceDeserializes() {
        Fixture f = fixtureWithTwoNodes();
        JIPipeGraph graph = f.project.getGraph();
        String alias = "aliased-node";
        graph.setAliasIdOf(f.a1, alias);
        JIPipeGraphState before = JIPipeGraphState.capture(graph);
        graph.removeNode(f.a1, false);
        JIPipeGraphState after = JIPipeGraphState.capture(graph);

        JIPipeGraphDelta delta = JIPipeGraphDiffer.diff(before, after);
        JIPipeGraphElementChange removedChange = delta.getNodeChanges().get(0);
        assertNull(removedChange.getRetainedInstance(), "the differ leaves the retained instance null");

        JIPipeGraphDiffer.applyToGraph(graph, delta, false);
        JIPipeGraphNode restored = graph.getNodeByUUID(f.a1Uuid);
        assertNotNull(restored, "the inverse of a removal re-inserts the node");
        assertNotSame(f.a1, restored, "without a retained instance the node is deserialized");
        assertEquals("A1", restored.getName(), "the deserialized node carries the before state");
        assertEquals(alias, graph.getAliasIdOf(restored), "the alias is restored on re-insertion");
    }

    @Test
    void removedNodeKeepsAliasAndVisibility() {
        Fixture f = fixtureWithTwoNodes();
        JIPipeGraph graph = f.project.getGraph();
        String alias = "aliased-node";
        graph.setAliasIdOf(f.a1, alias);
        graph.getVisibleCompartmentUUIDsOf(f.a1).add(f.contextB);

        JIPipeGraphState before = JIPipeGraphState.capture(graph);
        graph.removeNode(f.a1, false);
        JIPipeGraphState after = JIPipeGraphState.capture(graph);

        JIPipeGraphDelta delta = JIPipeGraphDiffer.diff(before, after);
        delta.getNodeChanges().get(0).setRetainedInstance(f.a1);

        JIPipeGraphDiffer.applyToGraph(graph, delta, false);
        JIPipeGraphNode restored = graph.getNodeByUUID(f.a1Uuid);
        assertSame(f.a1, restored, "the retained instance is re-registered");
        assertEquals(alias, graph.getAliasIdOf(restored),
                "the alias override survives the removal and re-insertion");
        assertTrue(restored.isVisibleIn(f.contextB),
                "the visibility override survives the removal and re-insertion");
        assertEquals(f.contextA, graph.getCompartmentUUIDOf(restored),
                "the membership is restored from the before state");
    }

    @Test
    void everyNodeRemovalStoresTheDetachedInstanceAsRetained() {
        // The apply of a forward node removal must store the detached instance as the
        // change's retained instance, so a later inverse apply can re-register it
        // The delta is built against an empty state, so the forward apply of it on the
        // live graph is exactly "remove the node"
        JIPipeGraph graph = new JIPipeGraph();
        JIPipeGraphNode n = newNamedNode("Solo");
        UUID nUuid = graph.insertNode(n);
        JIPipeGraphState before = JIPipeGraphState.capture(graph);
        JIPipeGraphState after = JIPipeGraphState.capture(new JIPipeGraph());
        JIPipeGraphDelta delta = JIPipeGraphDiffer.diff(before, after);
        assertEquals(1, delta.getNodeChanges().size(), "the removal is the only change");
        assertEquals(JIPipeGraphElementChange.Type.Removed, delta.getNodeChanges().get(0).getType());
        assertNull(delta.getNodeChanges().get(0).getRetainedInstance(),
                "precondition: the differ does not set the retained instance");

        JIPipeGraphDiffer.applyToGraph(graph, delta, true);
        assertSame(n, delta.getNodeChanges().get(0).getRetainedInstance(),
                "an apply that removes a node stores the detached instance as the retained instance");
        assertNull(graph.getNodeByUUID(nUuid), "the node is gone after the forward apply");
    }

    @Test
    void membershipOnlyChangeKeepsTheInstance() {
        Fixture f = fixtureWithTwoNodes();
        JIPipeGraph graph = f.project.getGraph();
        JIPipeGraphState before = JIPipeGraphState.capture(graph);
        graph.moveNodeToCompartment(f.a1Uuid, f.contextB);
        JIPipeGraphState after = JIPipeGraphState.capture(graph);

        JIPipeGraphDelta delta = JIPipeGraphDiffer.diff(before, after);
        assertEquals(1, delta.getNodeChanges().size(), "the move is the only node change");
        assertEquals(0, delta.getEdgeChanges().size());
        assertEquals(JIPipeGraphElementChange.Type.Changed, delta.getNodeChanges().get(0).getType());

        JIPipeProject copy = freshCopy(JIPipeProjectState.capture(f.project));
        JIPipeProjectDelta projectDelta = new JIPipeProjectDelta(delta, new JIPipeGraphDelta(List.of(), List.of()));
        JIPipeGraph copyGraph = copy.getGraph();
        JIPipeGraphNode copyInstance = copyGraph.getNodeByUUID(f.a1Uuid);
        assertNotNull(copyInstance, "the fresh copy holds the node under the same UUID");
        JIPipeGraphDiffer.applyToProject(copy, projectDelta, true);
        assertSame(copyInstance, copyGraph.getNodeByUUID(f.a1Uuid),
                "a membership-only change is applied in place and keeps the instance");
        assertEquals(f.contextB, copyGraph.getCompartmentUUIDOf(copyInstance),
                "the node moved into B");
    }

    @Test
    void visibilityOnlyChangeIsInPlace() {
        Fixture f = fixtureWithTwoNodes();
        JIPipeGraph graph = f.project.getGraph();
        JIPipeGraphState before = JIPipeGraphState.capture(graph);
        graph.getVisibleCompartmentUUIDsOf(f.a1).add(f.contextB);
        JIPipeGraphState after = JIPipeGraphState.capture(graph);

        JIPipeGraphDelta delta = JIPipeGraphDiffer.diff(before, after);
        assertEquals(1, delta.getNodeChanges().size(),
                "the visibility-set change is a node change (the stamp makes it visible to the diff)");
        assertEquals(JIPipeGraphElementChange.Type.Changed, delta.getNodeChanges().get(0).getType());

        // The inverse: the node keeps its instance and the set is replaced in place
        JIPipeGraphNode instance = graph.getNodeByUUID(f.a1Uuid);
        JIPipeGraphDiffer.applyToGraph(graph, delta, false);
        assertSame(instance, graph.getNodeByUUID(f.a1Uuid),
                "a visibility-only change is applied in place and keeps the instance");
        assertTrue(graph.getVisibleCompartmentUUIDsOf(instance).isEmpty(),
                "the inverse replaced the set back to the before state");

        // And forward again: the set is replaced forward, still in place
        JIPipeGraphDiffer.applyToGraph(graph, delta, true);
        assertSame(instance, graph.getNodeByUUID(f.a1Uuid));
        assertEquals(Set.of(f.contextB), new HashSet<>(graph.getVisibleCompartmentUUIDsOf(instance)),
                "the forward apply replaced the set to the after state");
    }

    @Test
    void applyFiresTheSameEventsAsUserMutations() {
        Fixture f = fixtureWithTwoNodes();
        JIPipeGraph graph = f.project.getGraph();
        JIPipeGraphState before = JIPipeGraphState.capture(graph);

        // The mutation, on the fixture graph: add a node and connect a1 to it
        UUID zUuid = graph.insertNode(newNamedNode("Z"), f.contextA);
        String edgeKey = connectAndReturnEdgeKey(graph, f.a1, f.a1Uuid,
                graph.getNodeByUUID(zUuid), zUuid);
        JIPipeGraphState after = JIPipeGraphState.capture(graph);

        JIPipeGraphDelta delta = JIPipeGraphDiffer.diff(before, after);
        assertEquals(1, delta.getNodeChanges().size(), "one added node");
        assertEquals(1, delta.getEdgeChanges().size(), "one added edge");
        assertEquals(JIPipeGraphElementChange.Type.Added, delta.getNodeChanges().get(0).getType());
        assertEquals(JIPipeGraphElementChange.Type.Added, delta.getEdgeChanges().get(0).getType());

        // The inverse apply on the post state: edge removal first, then node removal.
        // The primitives fire NodeDisconnected and GraphChanged (disconnect) and
        // GraphChanged and NodeRemoved (removeNode), in that order: the user-mutation
        // event stream
        EventRecorder recorder = new EventRecorder(graph);
        JIPipeGraphDiffer.applyToGraph(graph, delta, false);
        assertEquals(List.of("disconnected:" + sourceSlotNameOf(edgeKey), "changed", "removed:Z"),
                recorder.events, "the inverse apply fires the disconnect and remove events");
        assertNull(graph.getNodeByUUID(zUuid), "the node is gone after the inverse apply");

        // The forward apply back: the insert fires GraphChanged and NodeAdded, the connect
        // fires GraphChanged and NodeConnected, not a bare GraphChanged
        recorder.events.clear();
        JIPipeGraphDiffer.applyToGraph(graph, delta, true);
        assertEquals(List.of("changed", "added:Z", "changed",
                "connected:" + sourceSlotNameOf(edgeKey)),
                recorder.events, "the forward apply fires the insert and connect events");
        assertNotNull(graph.getNodeByUUID(zUuid), "the node is back after the forward apply");
    }

    @Test
    void contentChangeKeepsTheUnchangedEdgesOfTheReplacedNode() {
        Fixture f = fixtureWithTwoNodes();
        JIPipeGraph graph = f.project.getGraph();
        // a1 has an edge to a2; renaming a1 is a content change, so the apply replaces the
        // a1 instance. The a1->a2 edge is unchanged (not in the delta), so it must survive
        // the replacement: it is disconnected by the removal and re-established afterwards
        String edgeKey = connectAndReturnEdgeKey(graph, f.a1, f.a1Uuid, f.a2, f.a2Uuid);
        JIPipeGraphState before = JIPipeGraphState.capture(graph);
        f.a1.setCustomName("A1-renamed");
        JIPipeGraphState after = JIPipeGraphState.capture(graph);

        JIPipeGraphDelta delta = JIPipeGraphDiffer.diff(before, after);
        assertEquals(1, delta.getNodeChanges().size(), "the rename is the only node change");
        assertEquals(JIPipeGraphElementChange.Type.Changed, delta.getNodeChanges().get(0).getType());
        assertTrue(delta.getEdgeChanges().isEmpty(),
                "the unchanged edge is not in the delta (it costs nothing)");

        JIPipeGraphDiffer.applyToGraph(graph, delta, true);
        JIPipeGraphNode renamed = graph.getNodeByUUID(f.a1Uuid);
        assertNotSame(f.a1, renamed, "a content change replaces the instance");
        assertEquals("A1-renamed", renamed.getName());
        assertEdgeSurvives(graph, edgeKey, "the forward apply");

        // The inverse direction replaces the node again (back to the before state), and the
        // unchanged edge must be re-established a second time. A content change is applied by
        // deserializing a fresh instance in both directions (the identity contract applies to
        // removals, not renames), so the inverse node is a new instance with the before name
        JIPipeGraphDiffer.applyToGraph(graph, delta, false);
        JIPipeGraphNode restored = graph.getNodeByUUID(f.a1Uuid);
        assertNotSame(f.a1, restored, "the inverse apply deserializes a fresh instance");
        assertEquals("A1", restored.getName());
        assertEdgeSurvives(graph, edgeKey, "the inverse apply");
    }

    /**
     * Asserts that the graph holds exactly one edge and that it is the edge with the given
     * identity key: the unchanged edge of a replaced node survived the apply.
     */
    private static void assertEdgeSurvives(JIPipeGraph graph, String edgeKey, String direction) {
        assertEquals(1, graph.getSlotEdges().size(),
                "the unchanged edge of the replaced node survives " + direction);
        JIPipeDataSlot survivingSource = graph.getSlotEdges().iterator().next().getKey();
        JIPipeDataSlot survivingTarget = graph.getSlotEdges().iterator().next().getValue();
        assertEquals(edgeKey, JIPipeGraphState.edgeKey(graph.getUUIDOf(survivingSource.getNode()),
                survivingSource.getName(), graph.getUUIDOf(survivingTarget.getNode()),
                survivingTarget.getName()),
                "the surviving edge is the same identity key as before " + direction);
    }

    @Test
    void applyRestoresAliasAndVisibilityOnContentChange() {
        Fixture f = fixtureWithTwoNodes();
        JIPipeGraph graph = f.project.getGraph();
        String alias = "aliased-node";
        graph.setAliasIdOf(f.a1, alias);
        graph.getVisibleCompartmentUUIDsOf(f.a1).add(f.contextB);
        JIPipeGraphState before = JIPipeGraphState.capture(graph);

        // A content change (rename) is not membership-only or visibility-only: the apply
        // removes the live node and inserts a deserialized one under the same UUID, and must
        // restore the alias and the visibility set
        f.a1.setCustomName("A1-renamed");
        JIPipeGraphState after = JIPipeGraphState.capture(graph);
        JIPipeGraphDelta delta = JIPipeGraphDiffer.diff(before, after);
        assertEquals(1, delta.getNodeChanges().size());
        assertEquals(JIPipeGraphElementChange.Type.Changed, delta.getNodeChanges().get(0).getType());

        JIPipeGraphDiffer.applyToGraph(graph, delta, true);
        JIPipeGraphNode restored = graph.getNodeByUUID(f.a1Uuid);
        assertNotNull(restored, "the changed node is re-inserted under the same UUID");
        assertNotSame(f.a1, restored, "a content change replaces the instance");
        assertEquals("A1-renamed", restored.getName());
        assertEquals(alias, graph.getAliasIdOf(restored), "the alias is restored after re-insertion");
        assertEquals(Set.of(f.contextB), new HashSet<>(graph.getVisibleCompartmentUUIDsOf(restored)),
                "the visibility set is restored after re-insertion");
    }

    /**
     * The project's compartment maintenance (the rebuild) runs on a membership-change apply but
     * NOT on a content-only apply. The out-of-sync map (a directly-inserted, maintenance-deferred
     * stray compartment) is the observable: a content-only delta leaves it alone, a
     * membership-change delta re-syncs it.
     */
    @Test
    void maintenanceRebuildRunsForMembershipChanges() {
        Fixture f = fixtureWithTwoNodes();
        JIPipeProject project = f.project;

        // A compartment node inserted directly, with maintenance deferred, so the compartment
        // graph holds it but the project's registered map does not (out of sync)
        JIPipeProjectCompartment stray = JIPipe.createNode("jipipe:project-compartment");
        stray.setCustomName("Stray");
        project.runWithDeferredCompartmentMaintenance(
                () -> project.getCompartmentGraph().insertNode(stray));
        UUID strayUuid = stray.getProjectCompartmentUUID();
        assertNotNull(project.getCompartmentGraph().getNodeByUUID(strayUuid),
                "precondition: the compartment graph holds the directly-inserted compartment");
        assertFalse(project.getCompartments().containsKey(strayUuid),
                "precondition: the directly-inserted compartment is not in the project's map");

        // A content-only project-graph delta (a rename) touches no compartment: no rebuild
        // runs, so the out-of-sync map is left alone
        JIPipeGraphState before = JIPipeGraphState.capture(project.getGraph());
        f.a1.setCustomName("A1-renamed");
        JIPipeGraphDelta contentDelta = JIPipeGraphDiffer.diff(before, JIPipeGraphState.capture(project.getGraph()));
        assertEquals(1, contentDelta.getNodeChanges().size(), "the rename is the only change");
        assertTrue(contentDelta.getEdgeChanges().isEmpty(), "the rename has no edge change");
        JIPipeGraphDiffer.applyToProject(project,
                new JIPipeProjectDelta(contentDelta, new JIPipeGraphDelta(List.of(), List.of())), true);
        assertFalse(project.getCompartments().containsKey(strayUuid),
                "a content-only apply does not run the rebuild: the stray stays unregistered");

        // A membership-change delta (move a1 from compartment A into B) DOES run the rebuild,
        // which re-syncs the map with the compartment graph and registers the stray
        JIPipeGraphState beforeMove = JIPipeGraphState.capture(project.getGraph());
        project.getGraph().moveNodeToCompartment(f.a1Uuid, f.contextB);
        JIPipeGraphDelta moveDelta = JIPipeGraphDiffer.diff(beforeMove, JIPipeGraphState.capture(project.getGraph()));
        assertEquals(1, moveDelta.getNodeChanges().size(), "the move is the only change");
        JIPipeGraphDiffer.applyToProject(project,
                new JIPipeProjectDelta(moveDelta, new JIPipeGraphDelta(List.of(), List.of())), true);
        assertTrue(project.getCompartments().containsKey(strayUuid),
                "the membership-change apply runs the rebuild: the stray is now registered in the map");
    }

    /**
     * A direct cross-compartment edge between two regular nodes survives an edge-only apply:
     * an edge-only delta does not run the compartment rebuild (which would disconnect the edge,
     * because its source node is not {@code isVisibleIn} the target's compartment), so the
     * restored cross edge is still present afterwards.
     */
    @Test
    void crossCompartmentEdgeSurvivesAnApply() {
        Fixture f = fixtureWithTwoNodes();
        JIPipeProject project = f.project;
        JIPipeGraph graph = project.getGraph();
        JIPipeNodeInfo info = findConnectableNodeInfos().get(0);

        JIPipeGraphNode b1 = info.newInstance();
        b1.setCustomName("B1");
        UUID b1Uuid = graph.insertNode(b1, f.contextB);

        // A direct cross-compartment edge between two regular nodes: a1 (in A) to b1 (in B)
        JIPipeDataSlot a1Out = null;
        JIPipeDataSlot b1In = null;
        for (JIPipeOutputDataSlot out : f.a1.getOutputSlots()) {
            for (JIPipeInputDataSlot in : b1.getInputSlots()) {
                if (graph.canConnectFast(out, in, true)) {
                    graph.connect(out, in);
                    a1Out = out;
                    b1In = in;
                    break;
                }
            }
            if (a1Out != null) {
                break;
            }
        }
        assertNotNull(a1Out, "a compatible slot pair was connected across the compartments");
        JIPipeProjectState withEdge = JIPipeProjectState.capture(project);
        assertEquals(1, withEdge.getGraph().getEdgeStates().size(), "the cross edge is the only edge captured");

        // Disconnect the edge and re-create it by applying the inverse of the edge-only delta
        graph.disconnect(a1Out, b1In, false);
        JIPipeProjectState withoutEdge = JIPipeProjectState.capture(project);
        JIPipeProjectDelta delta = JIPipeGraphDiffer.diff(withEdge, withoutEdge);
        assertTrue(delta.getGraph().getNodeChanges().isEmpty(), "an edge-only delta changes no node");
        assertEquals(1, delta.getGraph().getEdgeChanges().size(), "the disconnect is the only edge change");
        assertEquals(JIPipeGraphElementChange.Type.Removed, delta.getGraph().getEdgeChanges().get(0).getType());

        JIPipeGraphDiffer.applyToProject(project, delta, false);

        assertEquals(1, project.getGraph().getSlotEdges().stream()
                .filter(e -> e.getKey().getNode().getUUIDInParentGraph().equals(f.a1Uuid)
                        && e.getValue().getNode().getUUIDInParentGraph().equals(b1Uuid))
                .count(), "the cross-compartment edge survived the apply (no rebuild ran)");
    }
}
