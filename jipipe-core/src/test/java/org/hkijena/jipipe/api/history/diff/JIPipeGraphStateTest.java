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
import org.hkijena.jipipe.api.validation.JIPipeValidationReport;
import org.hkijena.jipipe.api.validation.JIPipeValidationReportContext;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Tests the state-capture layer of the diff journal: {@link JIPipeGraphState#capture(JIPipeGraph)}
 * must hold the serialized node JSON, the edge records, and the copied visibility sets of a
 * graph, and {@link JIPipeGraphState#deserializeNode(JsonNode, JIPipeValidationReportContext,
 * JIPipeValidationReport)} must round-trip a node out of the captured JSON without registering
 * it in a graph. Node infos are picked by capability (instantiable, at least one input and one
 * output slot, with a compatible slot pair), never by registry size or node ID.
 */
public class JIPipeGraphStateTest {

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
     * The fixture: a project with the nodes inserted into compartment A.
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

    /**
     * Creates a project with one compartment "A" holding two nodes of the same candidate type,
     * connected by one edge between compatible slots.
     */
    private static Fixture fixtureWithConnectedNodes() {
        List<JIPipeNodeInfo> infos = findConnectableNodeInfos();
        assumeTrue(!infos.isEmpty(), "no node type with input and output slots found in this environment");
        Fixture f = new Fixture();
        f.project = new JIPipeProject();
        JIPipeProjectCompartment a = f.project.addCompartment("A");
        f.contextA = a.getProjectCompartmentUUID();

        f.a1 = infos.get(0).newInstance();
        f.a2 = infos.get(0).newInstance();
        f.a1Uuid = f.project.getGraph().insertNode(f.a1, f.contextA);
        f.a2Uuid = f.project.getGraph().insertNode(f.a2, f.contextA);

        JIPipeGraph graph = f.project.getGraph();
        boolean connected = false;
        outer:
        for (JIPipeOutputDataSlot out : f.a1.getOutputSlots()) {
            for (JIPipeInputDataSlot in : f.a2.getInputSlots()) {
                if (graph.canConnectFast(out, in, true)) {
                    graph.connect(out, in);
                    connected = true;
                    break outer;
                }
            }
        }
        assumeTrue(connected, "no compatible slot pair for the candidate node type");
        return f;
    }

    /**
     * The fixture with a second, empty compartment "B", for the visibility-set tests.
     */
    private static Fixture fixtureWithTwoCompartmentsAndConnectedNodes() {
        Fixture f = fixtureWithConnectedNodes();
        JIPipeProjectCompartment b = f.project.addCompartment("B");
        f.contextB = b.getProjectCompartmentUUID();
        return f;
    }

    @Test
    void captureHoldsNodeAndEdgeState() {
        Fixture f = fixtureWithTwoCompartmentsAndConnectedNodes();
        JIPipeGraphState state = JIPipeGraphState.capture(f.project.getGraph());
        assertEquals(2, state.getNodeStates().size());
        assertEquals(f.contextA.toString(), state.getNodeStates()
                .get(f.a1Uuid.toString()).get("jipipe:graph-compartment").asText());
        assertEquals(1, state.getEdgeStates().size());
        // The edge record carries the identity and the metadata
        var entry = state.getEdgeStates().values().iterator().next();
        assertTrue(entry.get("user-can-disconnect").asBoolean());
        assertNotNull(entry.get("metadata").get("ui-shape"));
    }

    @Test
    void captureHoldsVisibilitySets() {
        Fixture f = fixtureWithTwoCompartmentsAndConnectedNodes();
        f.project.getGraph().getVisibleCompartmentUUIDsOf(f.a1).add(f.contextB);
        JIPipeGraphState state = JIPipeGraphState.capture(f.project.getGraph());
        assertTrue(state.getVisibilitySets().get(f.a1Uuid.toString()).contains(f.contextB));
    }

    @Test
    void deserializeNodeReproducesNameAndInfoId() {
        Fixture f = fixtureWithConnectedNodes();
        f.a1.setCustomName("Roundtrip");
        JIPipeGraphState state = JIPipeGraphState.capture(f.project.getGraph());
        JsonNode json = state.getNodeStates().get(f.a1Uuid.toString());
        JIPipeValidationReportContext context = JIPipeValidationReportContext.UNSPECIFIED;
        JIPipeValidationReport issues = new JIPipeValidationReport();
        JIPipeGraphNode copy = JIPipeGraphState.deserializeNode(json, context, issues);
        assertEquals("Roundtrip", copy.getName());
        assertEquals(json.get("jipipe:node-info-id").asText(), copy.getInfo().getId());
        assertTrue(issues.isEmpty(), "fromJson consumed the JSON without issues");
    }

    @Test
    void projectStatePairsBothGraphs() {
        Fixture f = fixtureWithConnectedNodes();
        JIPipeProjectState state = JIPipeProjectState.capture(f.project);
        assertEquals(2, state.getGraph().getNodeStates().size());
        assertEquals(1, state.getCompartmentGraph().getNodeStates().size(),
                "the compartment graph holds the one compartment node");
    }

    @Test
    void edgeKeyFormatAndCompartmentParsing() {
        UUID src = UUID.randomUUID();
        UUID tgt = UUID.randomUUID();
        assertEquals(src + "|Out->" + tgt + "|In",
                JIPipeGraphState.edgeKey(src, "Out", tgt, "In"));

        Fixture f = fixtureWithConnectedNodes();
        JIPipeGraphState state = JIPipeGraphState.capture(f.project.getGraph());
        // A node's compartment is read from the stored JSON, not from the graph
        assertEquals(f.contextA, state.getCompartmentOfNode(f.a1Uuid.toString()),
                "the compartment is parsed from the stored JSON");
        assertNull(state.getCompartmentOfNode(UUID.randomUUID().toString()),
                "an unknown node UUID has no compartment");
    }
}
