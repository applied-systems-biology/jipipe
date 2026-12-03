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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Tests the fold and the refusal-first validation of the state-diff journal:
 * {@link JIPipeGraphDiffer#fold(JIPipeProjectState, JIPipeProjectDelta, boolean)} must apply a
 * delta to a serialized state without touching any graph (pure, inputs untouched), and
 * {@link JIPipeGraphDiffer#validate(JIPipeProjectState, JIPipeProjectDelta, boolean)} and
 * {@link JIPipeGraphDiffer#validateChain(JIPipeProjectState, List)} must return null for an
 * applicable delta or chain and a refusal reason otherwise - the generic mismatch string for
 * any presence or structural violation, and the pinned "would hide nodes" string when a
 * compartment removal would orphan a node that is still a member of that compartment.
 * Node infos are picked by capability, never by registry size or node ID.
 */
public class JIPipeGraphDifferFoldTest {

    /**
     * The generic refusal string of the fold validation.
     */
    private static final String GENERIC_REFUSAL = "the entry's changes do not match the current state anymore";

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
     * Connects the first compatible slot pair of a source node to a target node and returns
     * the identity key of the created edge.
     */
    private static String connectAndReturnEdgeKey(JIPipeProject project, JIPipeGraphNode source, UUID sourceUuid,
                                                  JIPipeGraphNode target, UUID targetUuid) {
        JIPipeGraph graph = project.getGraph();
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
     * An entry delta that is applicable to the live state validates to null: the inverse of a
     * node add against the state captured after the add holds the node, so the presence
     * expectation (inverse Removed requires it present) is met and the folded state is
     * structurally sound. The fold is pure over the maps: it reproduces the pre-state node
     * map, drops the removed node's visibility set, and carries over the visibility sets of
     * the untouched nodes.
     */
    @Test
    void applicableDeltaValidatesToNull() {
        List<JIPipeNodeInfo> infos = findConnectableNodeInfos();
        assumeTrue(!infos.isEmpty(), "no node type with input and output slots found in this environment");
        JIPipeProject project = new JIPipeProject();
        UUID contextA = project.addCompartment("A").getProjectCompartmentUUID();
        UUID contextB = project.addCompartment("B").getProjectCompartmentUUID();

        JIPipeGraphNode base = infos.get(0).newInstance();
        project.getGraph().insertNode(base, contextA);
        project.getGraph().getVisibleCompartmentUUIDsOf(base).add(contextB);
        JIPipeProjectState before = JIPipeProjectState.capture(project);

        JIPipeGraphNode added = infos.get(0).newInstance();
        added.setCustomName("Added");
        UUID addedUuid = project.getGraph().insertNode(added, contextA);
        project.getGraph().getVisibleCompartmentUUIDsOf(added).add(contextB);
        JIPipeProjectState after = JIPipeProjectState.capture(project);

        JIPipeProjectDelta delta = JIPipeGraphDiffer.diff(before, after);
        assertEquals(1, delta.getGraph().getNodeChanges().size(),
                "sanity: the add produced a delta with exactly the node change");
        assertEquals(addedUuid.toString(), delta.getGraph().getNodeChanges().get(0).getKey(),
                "sanity: the delta is the add of the node");

        assertNull(JIPipeGraphDiffer.validate(after, delta, false),
                "the inverse of the add is applicable against the post state");

        // The fold of that inverse reproduces the pre-state on the maps.
        JIPipeProjectState folded = JIPipeGraphDiffer.fold(after, delta, false);
        assertEquals(before.getGraph().getNodeStates(), folded.getGraph().getNodeStates(),
                "folding the inverse over the post state reproduces the pre-state node map");
        assertFalse(folded.getGraph().getNodeStates().containsKey(addedUuid.toString()),
                "the folded state no longer holds the added node");
        assertEquals(before.getGraph().getVisibilitySets(), folded.getGraph().getVisibilitySets(),
                "the folded state carries over the visibility sets of the pre-state: the removed "
                        + "node drops its set, the untouched node keeps its override");

        // Folding forward over the pre-state reproduces the post state's sets: the changed
        // node takes the stamped set of its stored tree.
        JIPipeProjectState foldedForward = JIPipeGraphDiffer.fold(before, delta, true);
        assertEquals(after.getGraph().getVisibilitySets(), foldedForward.getGraph().getVisibilitySets(),
                "the folded state of the forward fold holds the stamped sets of the stored trees");
    }

    /**
     * The inverse of a node add against a state that does not hold the node refuses with the
     * generic mismatch string: inverse Removed requires the element present.
     */
    @Test
    void missingElementRefuses() {
        List<JIPipeNodeInfo> infos = findConnectableNodeInfos();
        assumeTrue(!infos.isEmpty(), "no node type with input and output slots found in this environment");
        JIPipeProject project = new JIPipeProject();

        JIPipeProjectState before = JIPipeProjectState.capture(project);
        JIPipeGraphNode added = infos.get(0).newInstance();
        UUID addedUuid = project.getGraph().insertNode(added);
        JIPipeProjectState after = JIPipeProjectState.capture(project);

        JIPipeProjectDelta delta = JIPipeGraphDiffer.diff(before, after);
        project.getGraph().removeNode(added, false);
        JIPipeProjectState withoutNode = JIPipeProjectState.capture(project);

        assertEquals(GENERIC_REFUSAL, JIPipeGraphDiffer.validate(withoutNode, delta, false),
                "the inverse of the add refuses when the node is gone from the live state");
        assertEquals(addedUuid.toString(),
                delta.getGraph().getNodeChanges().get(0).getKey(),
                "sanity: the delta is still the node add");
    }

    /**
     * The forward of a node add against a state that already holds the node refuses with the
     * generic mismatch string: forward Added requires the element absent.
     */
    @Test
    void presentButUnexpectedElementRefuses() {
        List<JIPipeNodeInfo> infos = findConnectableNodeInfos();
        assumeTrue(!infos.isEmpty(), "no node type with input and output slots found in this environment");
        JIPipeProject project = new JIPipeProject();

        JIPipeProjectState before = JIPipeProjectState.capture(project);
        JIPipeGraphNode added = infos.get(0).newInstance();
        project.getGraph().insertNode(added);
        JIPipeProjectState after = JIPipeProjectState.capture(project);

        JIPipeProjectDelta delta = JIPipeGraphDiffer.diff(before, after);

        assertEquals(GENERIC_REFUSAL, JIPipeGraphDiffer.validate(after, delta, true),
                "the forward of the add refuses when the node already exists in the live state");
    }

    /**
     * The pinned compartment-orphan refusal: the delta is the entry that created compartment
     * "C" (built by diffing a state without C against one with it; the node maps are absent
     * from the project graph on both sides), and the live state still holds a node that is a
     * member of C. Applying the delta's inverse would remove C and thereby hide that node,
     * so the refusal must carry the pinned string with the compartment's name taken from the
     * stored compartment node JSON.
     */
    @Test
    void compartmentOrphanRefusesWithPinnedString() {
        JIPipeProject project = new JIPipeProject();

        JIPipeProjectState withoutC = JIPipeProjectState.capture(project);
        JIPipeProjectCompartment compartmentC = project.addCompartment("C");
        UUID contextC = compartmentC.getProjectCompartmentUUID();
        JIPipeProjectState withC = JIPipeProjectState.capture(project);

        JIPipeProjectDelta addCompartmentDelta = JIPipeGraphDiffer.diff(withoutC, withC);
        assertFalse(addCompartmentDelta.getCompartmentGraph().getNodeChanges().isEmpty(),
                "sanity: the add of C is in the compartment-graph delta");
        assertTrue(addCompartmentDelta.getGraph().isEmpty(),
                "sanity: the project graph delta of a compartment-only entry is empty");

        // After the entry, a node n was added into C.
        List<JIPipeNodeInfo> infos = findConnectableNodeInfos();
        assumeTrue(!infos.isEmpty(), "no node type with input and output slots found in this environment");
        JIPipeGraphNode n = infos.get(0).newInstance();
        n.setCustomName("N");
        project.getGraph().insertNode(n, contextC);
        JIPipeProjectState live = JIPipeProjectState.capture(project);
        assertEquals(contextC.toString(),
                live.getGraph().getNodeStates().values().stream()
                        .filter(nodeJson -> "N".equals(nodeJson.get("jipipe:node:name").asText()))
                        .findFirst().orElseThrow().get("jipipe:graph-compartment").asText(),
                "sanity: the node is a member of C in the live state");

        String refusal = JIPipeGraphDiffer.validate(live, addCompartmentDelta, false);
        assertEquals("undoing this would hide nodes that were added into compartment 'C' afterwards; undo those changes first",
                refusal,
                "the refusal carries the pinned string with the compartment name from the stored compartment node JSON");

        // The same delta is applicable when no node still belongs to C: the pre-node state.
        assertNull(JIPipeGraphDiffer.validate(withC, addCompartmentDelta, false),
                "without a member of C in the live state, the inverse of the add applies");
    }

    /**
     * Chain validation folds the steps in order: reverting the entries newest-first (undo
     * the connect into b, then the add of b) is applicable, while the reversed order
     * refuses with the generic string: reverting the add of b first leaves its edge into a
     * behind in the folded state, so that fold is not structurally sound and the first
     * violation wins.
     */
    @Test
    void chainValidationFoldsInOrder() {
        List<JIPipeNodeInfo> infos = findConnectableNodeInfos();
        assumeTrue(!infos.isEmpty(), "no node type with input and output slots found in this environment");
        JIPipeProject project = new JIPipeProject();

        JIPipeGraphNode a = infos.get(0).newInstance();
        UUID aUuid = project.getGraph().insertNode(a);
        JIPipeProjectState s0 = JIPipeProjectState.capture(project);
        JIPipeGraphNode b = infos.get(0).newInstance();
        UUID bUuid = project.getGraph().insertNode(b);
        JIPipeProjectState s1 = JIPipeProjectState.capture(project);
        connectAndReturnEdgeKey(project, a, aUuid, b, bUuid);
        JIPipeProjectState s2 = JIPipeProjectState.capture(project);

        // Entry 1: the add of b (s0 -> s1). Entry 2: the connect a -> b (s1 -> s2).
        JIPipeProjectDelta addBDelta = JIPipeGraphDiffer.diff(s0, s1);
        JIPipeProjectDelta connectDelta = JIPipeGraphDiffer.diff(s1, s2);
        assertEquals(1, addBDelta.getGraph().getNodeChanges().size(), "sanity: entry 1 holds the add of b");
        assertEquals(1, connectDelta.getGraph().getEdgeChanges().size(), "sanity: entry 2 holds the connect");

        // Newest-first: the inverse of entry 2 is applicable to s2 (the edge is present),
        // folds to s1, and the inverse of entry 1 is applicable to s1 (b is present) and
        // folds to s0, which is structurally sound.
        assertNull(JIPipeGraphDiffer.validateChain(s2,
                        List.of(
                                new JIPipeGraphDiffer.ChainStep(connectDelta, false),
                                new JIPipeGraphDiffer.ChainStep(addBDelta, false))),
                "a chain that reverts the connect and then the add is applicable");

        // Reversed: the inverse of entry 1 (removing b) is applicable to s2, but its fold
        // holds the edge into b while b is gone, so the chain refuses on the first step
        // and the second one is never reached.
        assertEquals(GENERIC_REFUSAL, JIPipeGraphDiffer.validateChain(s2,
                        List.of(
                                new JIPipeGraphDiffer.ChainStep(addBDelta, false),
                                new JIPipeGraphDiffer.ChainStep(connectDelta, false))),
                "swapping the order fails: the fold of the first step is not structurally sound");
    }
}
