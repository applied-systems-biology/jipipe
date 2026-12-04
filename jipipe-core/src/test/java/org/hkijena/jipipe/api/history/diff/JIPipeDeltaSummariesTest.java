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

import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.api.compartments.algorithms.JIPipeProjectCompartment;
import org.hkijena.jipipe.api.data.JIPipeDataSlot;
import org.hkijena.jipipe.api.data.JIPipeInputDataSlot;
import org.hkijena.jipipe.api.data.JIPipeOutputDataSlot;
import org.hkijena.jipipe.api.history.JIPipeHistoryEntry;
import org.hkijena.jipipe.api.history.JIPipeProjectHistoryJournal;
import org.hkijena.jipipe.api.compartments.datatypes.JIPipeCompartmentOutputData;
import org.hkijena.jipipe.api.data.JIPipeDefaultMutableSlotConfiguration;
import org.hkijena.jipipe.api.nodes.JIPipeGraph;
import org.hkijena.jipipe.api.nodes.JIPipeGraphEdge;
import org.hkijena.jipipe.api.nodes.JIPipeGraphNode;
import org.hkijena.jipipe.api.nodes.JIPipeNodeInfo;
import org.hkijena.jipipe.api.project.JIPipeProject;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Tests the per-action delta summaries of {@link JIPipeDeltaSummaries}: every grammar line is
 * pinned exactly (the reworked history dock and the cross-context preview dialog render these
 * strings verbatim), and the context grouping covers every compartment a delta touches.
 * <p>
 * Deltas are built by performing real mutations on a real project and diffing captured states
 * with {@link JIPipeGraphDiffer} (the same path the journal uses), so the tests exercise the
 * summarizer over genuine journal deltas, not hand-built ones.
 * <p>
 * Node infos are picked by capability (instantiable, at least one input and one output slot,
 * with a compatible slot pair), never by registry size or node ID.
 */
public class JIPipeDeltaSummariesTest {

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
     * The fixture: a project with compartments "A" and "B", each holding two named nodes of the
     * same candidate type. The nodes are not connected, so tests start from an edge-free graph.
     */
    private static final class Fixture {
        JIPipeProject project;
        UUID contextA;
        UUID contextB;
        JIPipeGraphNode a1;
        JIPipeGraphNode a2;
        JIPipeGraphNode b1;
        JIPipeGraphNode b2;
        UUID a1Uuid;
        UUID a2Uuid;
        UUID b1Uuid;
        UUID b2Uuid;
    }

    private static Fixture fixture() {
        List<JIPipeNodeInfo> infos = findConnectableNodeInfos();
        assumeTrue(!infos.isEmpty(), "no node type with input and output slots found in this environment");
        Fixture f = new Fixture();
        f.project = new JIPipeProject();
        f.contextA = f.project.addCompartment("A").getProjectCompartmentUUID();
        f.contextB = f.project.addCompartment("B").getProjectCompartmentUUID();

        f.a1 = infos.get(0).newInstance();
        f.a1.setCustomName("A1");
        f.a2 = infos.get(0).newInstance();
        f.a2.setCustomName("A2");
        f.b1 = infos.get(0).newInstance();
        f.b1.setCustomName("B1");
        f.b2 = infos.get(0).newInstance();
        f.b2.setCustomName("B2");
        f.a1Uuid = f.project.getGraph().insertNode(f.a1, f.contextA);
        f.a2Uuid = f.project.getGraph().insertNode(f.a2, f.contextA);
        f.b1Uuid = f.project.getGraph().insertNode(f.b1, f.contextB);
        f.b2Uuid = f.project.getGraph().insertNode(f.b2, f.contextB);
        return f;
    }

    /**
     * The resolver of the tests: node names come from the live-graph lookup (the stored-JSON
     * name takes precedence in the summarizer, so this only matters for the fallback), and
     * compartment names come from the project's compartment registry (the stored-JSON name takes
     * precedence there too).
     */
    private static JIPipeDeltaSummaries.NameResolver resolver(Fixture f) {
        return new JIPipeDeltaSummaries.NameResolver() {
            @Override
            public String nodeName(String nodeUuid) {
                JIPipeGraphNode node = f.project.getGraph().getNodeByUUID(UUID.fromString(nodeUuid));
                return node == null ? null : node.getName();
            }

            @Override
            public String compartmentName(UUID compartmentUuid) {
                JIPipeProjectCompartment compartment = f.project.getCompartments().get(compartmentUuid);
                return compartment == null ? null : compartment.getName();
            }
        };
    }

    /**
     * Connects the first compatible slot pair of a source node to a target node and returns the
     * connected slot pair (the source output slot and the target input slot).
     */
    private static JIPipeDataSlot[] connectCompatibleSlots(Fixture f, JIPipeGraphNode source, JIPipeGraphNode target) {
        JIPipeGraph graph = f.project.getGraph();
        for (JIPipeOutputDataSlot out : source.getOutputSlots()) {
            for (JIPipeInputDataSlot in : target.getInputSlots()) {
                if (graph.canConnectFast(out, in, true)) {
                    graph.connect(out, in);
                    return new JIPipeDataSlot[]{out, in};
                }
            }
        }
        throw new AssertionError("no compatible slot pair for the candidate node type");
    }

    /**
     * Finds the slot pair that is ALREADY connected between a source node and a target node
     * (the edge exists), or null. Used to disconnect an edge created elsewhere in the test.
     */
    private static JIPipeDataSlot[] findConnectedSlots(Fixture f, JIPipeGraphNode source, JIPipeGraphNode target) {
        JIPipeGraph graph = f.project.getGraph();
        for (JIPipeOutputDataSlot out : source.getOutputSlots()) {
            for (JIPipeInputDataSlot in : target.getInputSlots()) {
                if (graph.getGraph().containsEdge(out, in)) {
                    return new JIPipeDataSlot[]{out, in};
                }
            }
        }
        return null;
    }

    /**
     * Adds an output slot to a compartment (a fresh compartment has only its sealed input slot,
     * and {@code connectCompartments} wires the first output slot to the target's input slot).
     */
    private static void addCompartmentOutputSlot(JIPipeProjectCompartment compartment, String name) {
        JIPipeDefaultMutableSlotConfiguration slotConfiguration =
                (JIPipeDefaultMutableSlotConfiguration) compartment.getSlotConfiguration();
        slotConfiguration.addOutputSlot(name, "Test output", JIPipeCompartmentOutputData.class, true);
    }

    /**
     * Captures the project state, mutates through the given action, and diffs: the project delta
     * of the mutation, exactly what the journal would record for one action.
     */
    private static JIPipeProjectDelta mutate(Fixture f, Runnable action) {
        JIPipeProjectState before = JIPipeProjectState.capture(f.project);
        action.run();
        JIPipeProjectState after = JIPipeProjectState.capture(f.project);
        return JIPipeGraphDiffer.diff(before, after);
    }

    /**
     * Asserts the exact summaries of the given delta (order included).
     */
    private static void assertSummaries(Fixture f, JIPipeProjectDelta delta, String... expected) {
        List<String> actual = JIPipeDeltaSummaries.summarize(delta, resolver(f));
        assertEquals(List.of(expected), actual, "the per-action summaries are exact, in the delta's order");
    }

    // ------------------------------------------------------------------
    // Grammar lines
    // ------------------------------------------------------------------

    /**
     * "Added node 'X'": a node inserted into the graph is summarized by its stored name.
     */
    @Test
    void addedNodeRendersAddedNode() {
        Fixture f = fixture();
        JIPipeNodeInfo info = findConnectableNodeInfos().get(0);
        JIPipeGraphNode added = info.newInstance();
        added.setCustomName("Fresh");
        JIPipeProjectDelta delta = mutate(f, () -> f.project.getGraph().insertNode(added, f.contextA));

        assertEquals(1, delta.getGraph().getNodeChanges().size(), "sanity: exactly one node change");
        assertSummaries(f, delta, "Added node 'Fresh'");
    }

    /**
     * "Removed node 'X'": a node removed from the graph is summarized by its stored name
     * (the before-tree, since the after-tree is absent).
     */
    @Test
    void removedNodeRendersRemovedNode() {
        Fixture f = fixture();
        JIPipeProjectDelta delta = mutate(f, () -> f.project.getGraph().removeNode(f.a1, false));

        assertEquals(1, delta.getGraph().getNodeChanges().size(), "sanity: exactly one node change");
        assertSummaries(f, delta, "Removed node 'A1'");
    }

    /**
     * "Changed parameter 'key' of node 'X'": a single-parameter rename is summarized by the
     * changed key and the node's name at the close (the after-state, as the coalescer titles its
     * entries).
     */
    @Test
    void singleParameterChangeNamesTheKey() {
        Fixture f = fixture();
        JIPipeProjectDelta delta = mutate(f, () -> f.a1.setCustomName("A1-renamed"));

        assertEquals(1, delta.getGraph().getNodeChanges().size(), "sanity: exactly one node change");
        assertSummaries(f, delta, "Changed parameter 'jipipe:node:name' of node 'A1-renamed'");
    }

    /**
     * "Changed 3 parameters of node 'X'": three parameter keys changed on one node (name,
     * lock, bookmark) summarize into the plural count of three.
     */
    @Test
    void multipleParameterChangesRenderTheCount() {
        Fixture f = fixture();
        JIPipeProjectDelta delta = mutate(f, () -> {
            f.a1.setCustomName("A1-renamed");
            f.a1.setUiLocked(true);
            f.a1.setBookmarked(true);
        });

        assertEquals(1, delta.getGraph().getNodeChanges().size(), "sanity: one node, three changed parameters");
        assertSummaries(f, delta, "Changed 3 parameters of node 'A1-renamed'");
    }

    /**
     * "Moved node 'X' to compartment 'B'": a membership-only move is summarized by destination
     * and node name, not as a parameter change.
     */
    @Test
    void movedNodeRendersMovedNode() {
        Fixture f = fixture();
        JIPipeProjectDelta delta = mutate(f, () -> f.project.getGraph().moveNodeToCompartment(f.a1Uuid, f.contextB));

        assertEquals(1, delta.getGraph().getNodeChanges().size(), "sanity: the move is a node change");
        assertSummaries(f, delta, "Moved node 'A1' to compartment 'B'");
    }

    /**
     * "Moved 3 nodes to compartment 'B'": a bulk move into one compartment sums to the plural
     * line (the three moves are consecutive in the delta's node order, one destination).
     */
    @Test
    void movedNodesRenderMovedCount() {
        Fixture f = fixture();
        JIPipeNodeInfo info = findConnectableNodeInfos().get(0);
        JIPipeGraphNode a3 = info.newInstance();
        a3.setCustomName("A3");
        UUID a3Uuid = f.project.getGraph().insertNode(a3, f.contextA);

        JIPipeProjectDelta delta = mutate(f, () -> {
            f.project.getGraph().moveNodeToCompartment(f.a1Uuid, f.contextB);
            f.project.getGraph().moveNodeToCompartment(f.a2Uuid, f.contextB);
            f.project.getGraph().moveNodeToCompartment(a3Uuid, f.contextB);
        });

        assertEquals(3, delta.getGraph().getNodeChanges().size(), "sanity: three moved nodes");
        assertSummaries(f, delta, "Moved 3 nodes to compartment 'B'");
    }

    /**
     * "Connected 'X' to 'Y'": an added edge is summarized by the endpoint names. The endpoints
     * are unchanged nodes (absent from the delta), so their names come from the resolver.
     */
    @Test
    void connectedEdgeRendersConnected() {
        Fixture f = fixture();
        JIPipeProjectDelta delta = mutate(f, () ->
                connectCompatibleSlots(f, f.a1, f.b1));

        assertEquals(1, delta.getGraph().getEdgeChanges().size(), "sanity: exactly one edge change");
        assertSummaries(f, delta, "Connected 'A1' to 'B1'");
    }

    /**
     * "Disconnected 'X' from 'Y'": a removed edge is summarized by the endpoint names. The
     * endpoints are unchanged nodes (absent from the delta), so their names come from the
     * resolver.
     */
    @Test
    void disconnectedEdgeRendersDisconnected() {
        Fixture f = fixture();
        connectCompatibleSlots(f, f.a1, f.b1);
        JIPipeDataSlot[] pair = findConnectedSlots(f, f.a1, f.b1);
        assertNotNull(pair, "sanity: the edge exists");

        JIPipeProjectDelta delta = mutate(f, () ->
                f.project.getGraph().disconnect(pair[0], pair[1], false));

        assertEquals(1, delta.getGraph().getEdgeChanges().size(), "sanity: exactly one edge change");
        assertSummaries(f, delta, "Disconnected 'A1' from 'B1'");
    }

    /**
     * "Changed connection between 'X' and 'Y'": a project-graph edge whose only change is its
     * metadata (the "draw edge as elbow/line" toggle: the journal snapshots, then the UI calls
     * {@code setUiShape} on the edge) is an edge Changed change and renders a line. The
     * endpoints are unchanged nodes (absent from the delta), so their names come from the
     * resolver.
     */
    @Test
    void changedEdgeRendersChangedConnection() {
        Fixture f = fixture();
        // A real journaled action: the slot context menu snapshots, then sets the edge shape
        JIPipeProjectHistoryJournal journal = (JIPipeProjectHistoryJournal) f.project.getHistoryJournal();
        JIPipeDataSlot[] pair = connectCompatibleSlots(f, f.a1, f.b1);
        JIPipeGraphEdge edge = f.project.getGraph().getGraph().getEdge(pair[0], pair[1]);
        assertNotNull(edge, "sanity: the edge exists");
        journal.snapshot("Set edge shape", "Set the shape of all output edges of A1", f.contextA, null);
        edge.setUiShape(JIPipeGraphEdge.Shape.Line);
        journal.snapshot("Close", "Closes the shape toggle entry", f.contextA, null);

        // The closed entry holds the real journal delta (before = pre-toggle, after = toggled)
        JIPipeHistoryEntry entry = (JIPipeHistoryEntry) journal.getSnapshots().get(0);
        assertFalse(entry.isPending(), "sanity: the entry was closed by the second snapshot");
        JIPipeProjectDelta delta = entry.getDelta();
        assertEquals(1, delta.getGraph().getEdgeChanges().size(), "sanity: exactly one edge change");
        assertEquals(JIPipeGraphElementChange.Type.Changed, delta.getGraph().getEdgeChanges().get(0).getType(),
                "sanity: the shape toggle is an edge Changed change");

        assertSummaries(f, delta, "Changed connection between 'A1' and 'B1'");
    }

    /**
     * "Changed connection between 'A' and 'B'": a compartment-graph edge whose only change is
     * its metadata (the wiring between two compartments, toggled the same way as a node edge)
     * renders a line with the compartment names (the edge key's endpoints are the compartment
     * UUIDs). The wiring is created without journaling (it only needs the edge to exist); the
     * journal entry is the shape toggle itself.
     */
    @Test
    void changedCompartmentEdgeRendersChangedConnection() {
        Fixture f = fixture();
        JIPipeProjectHistoryJournal journal = (JIPipeProjectHistoryJournal) f.project.getHistoryJournal();
        JIPipeProjectCompartment a = f.project.addCompartment("A");
        JIPipeProjectCompartment b = f.project.addCompartment("B");
        // A fresh compartment has only its sealed input slot; the wiring needs an output slot
        addCompartmentOutputSlot(a, "Out");
        f.project.connectCompartments(a, b);
        JIPipeGraphEdge edge = f.project.getCompartmentGraph().getGraph().getEdge(
                a.getFirstOutputSlot(), b.getFirstInputSlot());
        assertNotNull(edge, "sanity: the compartment wiring edge exists");

        // A real journaled action: snapshot, toggle the wiring's shape, snapshot
        journal.snapshot("Set edge shape", "Toggles the wiring shape", JIPipeProjectHistoryJournal.COMPARTMENTS_CONTEXT, null);
        edge.setUiShape(JIPipeGraphEdge.Shape.Line);
        journal.snapshot("Close", "Closes the shape toggle entry", JIPipeProjectHistoryJournal.COMPARTMENTS_CONTEXT, null);

        JIPipeHistoryEntry toggleEntry = (JIPipeHistoryEntry) journal.getSnapshots().get(0);
        assertFalse(toggleEntry.isPending(), "sanity: the entry was closed by the second snapshot");
        JIPipeProjectDelta delta = toggleEntry.getDelta();
        assertEquals(1, delta.getCompartmentGraph().getEdgeChanges().size(),
                "sanity: the toggle is one compartment-graph edge change");
        assertEquals(JIPipeGraphElementChange.Type.Changed,
                delta.getCompartmentGraph().getEdgeChanges().get(0).getType(),
                "sanity: the shape toggle is an edge Changed change");

        assertSummaries(f, delta, "Changed connection between 'A' and 'B'");
    }

    // ------------------------------------------------------------------
    // Compartment-graph lines
    // ------------------------------------------------------------------

    /**
     * "Added compartment 'B'": a compartment-graph node addition is summarized by the
     * compartment's stored name.
     */
    @Test
    void addedCompartmentRendersAddedCompartment() {
        Fixture f = fixture();
        JIPipeProjectDelta delta = mutate(f, () -> f.project.addCompartment("C"));

        assertEquals(1, delta.getCompartmentGraph().getNodeChanges().size(),
                "sanity: exactly one compartment-graph node change");
        assertSummaries(f, delta, "Added compartment 'C'");
    }

    /**
     * "Removed compartment 'B'": a compartment-graph node removal of an EMPTY compartment is
     * summarized by the compartment's stored name.
     */
    @Test
    void removedCompartmentRendersRemovedCompartment() {
        Fixture f = fixture();
        JIPipeProjectCompartment c = f.project.addCompartment("C");
        JIPipeProjectDelta delta = mutate(f, () -> f.project.removeCompartment(c));

        assertEquals(1, delta.getCompartmentGraph().getNodeChanges().size(),
                "sanity: the empty compartment removal is one compartment-graph node change");
        assertSummaries(f, delta, "Removed compartment 'C'");
    }

    // ------------------------------------------------------------------
    // Fallbacks and ordering
    // ------------------------------------------------------------------

    /**
     * A node change that is neither a move nor a parameter change (a visibility-set-only
     * change) renders the generic "Changed node 'X'".
     */
    @Test
    void uncoveredNodeChangeRendersChangedNode() {
        Fixture f = fixture();
        JIPipeProjectDelta delta = mutate(f, () ->
                f.project.getGraph().getVisibleCompartmentUUIDsOf(f.a1).add(f.contextB));

        assertEquals(1, delta.getGraph().getNodeChanges().size(), "sanity: exactly one node change");
        assertSummaries(f, delta, "Changed node 'A1'");
    }

    /**
     * An edge endpoint that is not a node change of the delta (an unchanged node) and whose
     * name the live resolver cannot supply (the node is no longer in the live graph when the
     * stale delta is summarized) falls back to the UUID string in the summary.
     */
    @Test
    void unresolvableEdgeEndpointRendersUuid() {
        Fixture f = fixture();
        // The disconnection delta: a1 and b1 are unchanged nodes, so neither is in the delta;
        // both endpoint names must come from the live resolver
        JIPipeDataSlot[] pair = connectCompatibleSlots(f, f.a1, f.b1);
        JIPipeProjectDelta delta = mutate(f, () ->
                f.project.getGraph().disconnect(pair[0], pair[1], false));

        assertEquals(1, delta.getGraph().getEdgeChanges().size(), "sanity: exactly one edge change");
        assertEquals(0, delta.getGraph().getNodeChanges().size(), "sanity: neither endpoint is in the delta");

        // The live b1 is removed after the delta was captured: the resolver can no longer name
        // it, so the stale delta's summary falls back to its UUID string
        f.project.getGraph().removeNode(f.b1, false);
        assertSummaries(f, delta, "Disconnected 'A1' from '" + f.b1Uuid + "'");
    }

    /**
     * The summaries follow the delta's own change order: nodes before edges within the project
     * graph, and the project graph before the compartment graph. A bulk move (three nodes) plus
     * a compartment rename (compartment graph) pins the order: the three "Moved" lines first,
     * the compartment change after.
     */
    @Test
    void summariesFollowTheDeltaOrder() {
        Fixture f = fixture();
        JIPipeNodeInfo info = findConnectableNodeInfos().get(0);
        JIPipeGraphNode a3 = info.newInstance();
        a3.setCustomName("A3");
        UUID a3Uuid = f.project.getGraph().insertNode(a3, f.contextA);
        JIPipeProjectCompartment c = f.project.addCompartment("C");
        JIPipeProjectDelta delta = mutate(f, () -> {
            f.project.getGraph().moveNodeToCompartment(f.a1Uuid, f.contextB);
            f.project.getGraph().moveNodeToCompartment(f.a2Uuid, f.contextB);
            f.project.getGraph().moveNodeToCompartment(a3Uuid, f.contextB);
            c.setCustomName("C-renamed");
        });

        assertEquals(3, delta.getGraph().getNodeChanges().size(), "sanity: three moved nodes");
        assertEquals(1, delta.getCompartmentGraph().getNodeChanges().size(), "sanity: one compartment change");
        assertSummaries(f, delta,
                "Moved 3 nodes to compartment 'B'",
                "Changed parameter 'jipipe:node:name' of node 'C-renamed'");
    }

    /**
     * The context grouping covers every context a delta touches: a delta touching A, B, and the
     * compartment graph groups under all three (A and B for the node changes, COMPARTMENTS_CONTEXT
     * and the changed compartment's UUID for the compartment-graph change), and each group holds
     * exactly its own summaries. A Changed edge (the shape toggle) lands in BOTH of its
     * endpoints' context groups, named by the endpoints' after-states (they are node changes of
     * the delta, so their stored trees name them).
     */
    @Test
    void groupingCoversAllTouchedContexts() {
        Fixture f = fixture();
        JIPipeProjectCompartment c = f.project.addCompartment("C");
        UUID cUuid = c.getProjectCompartmentUUID();
        // The wiring exists before the mutation window; only its shape toggle is journaled
        JIPipeDataSlot[] pair = connectCompatibleSlots(f, f.a1, f.b1);
        JIPipeGraphEdge edge = f.project.getGraph().getGraph().getEdge(pair[0], pair[1]);
        assertNotNull(edge, "sanity: the wiring edge exists");

        JIPipeProjectDelta delta = mutate(f, () -> {
            // Touch A: a node in A changes
            f.a1.setCustomName("A1-renamed");
            // Touch B: a node in B changes
            f.b1.setCustomName("B1-renamed");
            // Touch the compartment graph: C is renamed
            c.setCustomName("C-renamed");
            // Touch A and B through the edge: the wiring's shape is toggled
            edge.setUiShape(JIPipeGraphEdge.Shape.Line);
        });

        assertEquals(2, delta.getGraph().getNodeChanges().size(), "sanity: two node changes");
        assertEquals(1, delta.getGraph().getEdgeChanges().size(), "sanity: one edge change");
        assertEquals(JIPipeGraphElementChange.Type.Changed, delta.getGraph().getEdgeChanges().get(0).getType(),
                "sanity: the edge change is a Changed (shape toggle) edge");
        assertEquals(1, delta.getCompartmentGraph().getNodeChanges().size(), "sanity: one compartment change");

        Map<UUID, List<String>> byContext = JIPipeDeltaSummaries.summarizeByContext(delta, resolver(f));
        assertTrue(byContext.containsKey(f.contextA), "A is a grouping key (a node and an edge endpoint in A changed)");
        assertTrue(byContext.containsKey(f.contextB), "B is a grouping key (a node and an edge endpoint in B changed)");
        assertTrue(byContext.containsKey(JIPipeProjectHistoryJournal.COMPARTMENTS_CONTEXT),
                "COMPARTMENTS_CONTEXT is a grouping key (the compartment graph changed)");
        assertTrue(byContext.containsKey(cUuid), "the changed compartment C is a grouping key");
        assertEquals(4, byContext.size(), "exactly the four touched contexts are grouping keys");
        assertEquals(List.of(
                "Changed parameter 'jipipe:node:name' of node 'A1-renamed'",
                "Changed connection between 'A1-renamed' and 'B1-renamed'"), byContext.get(f.contextA),
                "A's group holds A's node summary and the edge summary (both endpoints' after-states)");
        assertEquals(List.of(
                "Changed parameter 'jipipe:node:name' of node 'B1-renamed'",
                "Changed connection between 'A1-renamed' and 'B1-renamed'"), byContext.get(f.contextB),
                "B's group holds B's node summary and the same edge summary");
        assertEquals(List.of("Changed parameter 'jipipe:node:name' of node 'C-renamed'"), byContext.get(cUuid),
                "C's group holds the compartment's summary");
    }
}
