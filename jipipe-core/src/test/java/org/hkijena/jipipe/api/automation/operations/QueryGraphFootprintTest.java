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
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.JIPipeMutableDependency;
import org.hkijena.jipipe.api.JIPipeProgressInfo;
import org.hkijena.jipipe.api.automation.AutomationContext;
import org.hkijena.jipipe.api.automation.InstrumentationEventBus;
import org.hkijena.jipipe.api.automation.InstrumentationJobManager;
import org.hkijena.jipipe.api.automation.JIPipeAutomationAPI;
import org.hkijena.jipipe.api.automation.placement.NodeFootprintCache;
import org.hkijena.jipipe.api.compartments.algorithms.JIPipeProjectCompartment;
import org.hkijena.jipipe.api.nodes.AddJIPipeInputSlot;
import org.hkijena.jipipe.api.nodes.AddJIPipeOutputSlot;
import org.hkijena.jipipe.api.nodes.JIPipeGraphNode;
import org.hkijena.jipipe.api.nodes.JIPipeGraphNodeRunContext;
import org.hkijena.jipipe.api.nodes.JIPipeNodeInfo;
import org.hkijena.jipipe.api.nodes.annotation.JIPipeGraphCanvasNote;
import org.hkijena.jipipe.api.nodes.algorithm.JIPipeSimpleIteratingAlgorithm;
import org.hkijena.jipipe.api.nodes.infos.JIPipeJavaNodeInfo;
import org.hkijena.jipipe.api.nodes.iterationstep.JIPipeIterationContext;
import org.hkijena.jipipe.api.nodes.iterationstep.JIPipeSingleIterationStep;
import org.hkijena.jipipe.api.project.JIPipeProject;
import org.hkijena.jipipe.desktop.app.JIPipeDesktopWorkbench;
import org.hkijena.jipipe.desktop.app.grapheditor.commons.JIPipeDesktopGraphCanvasUI;
import org.hkijena.jipipe.desktop.app.grapheditor.commons.nodeui.JIPipeDesktopGraphNodeUI;
import org.hkijena.jipipe.plugins.canvasnotes.nodes.TextBoxGraphCanvasNote;
import org.hkijena.jipipe.plugins.core.nodes.JIPipeCommentNode;
import org.hkijena.jipipe.plugins.strings.StringData;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.awt.Dimension;
import java.util.ArrayList;
import java.util.List;
import java.util.LinkedHashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Tests the query_graph footprint fields: every node object reports
 * gridWidth/gridHeight in grid cells, additive to the pre-existing fields.
 * The source follows the placement validator's split: algorithm nodes and
 * comment nodes report the {@link NodeFootprintCache} measurement, text-box
 * canvas notes report their declared grid-width/grid-height parameters (the
 * same units query_notes already uses). When a footprint cannot be
 * determined (the cache measurement fails) the fields are omitted instead of
 * invented. omit-positions drops x and y only, never the footprint fields,
 * and the fields whitelist accepts the new names. find_nodes shares the node
 * object builder, so its matches carry the same fields.
 */
public class QueryGraphFootprintTest {

    private static final String COMMENT_NODE_ID = "jipipe:comment";
    private static final String TEXT_BOX_NODE_ID = "graph-annotation-text-box";
    private static final String ALGORITHM_NODE_ID = "test-query-footprint-algorithm";
    private static final String UNMEASURABLE_NODE_ID = "test-query-footprint-unmeasurable";
    private static final JIPipeMutableDependency TEST_DEPENDENCY =
            new JIPipeMutableDependency("query-graph-footprint-test", "1.0.0", "query-graph-footprint-test");

    private static final ObjectMapper mapper = new ObjectMapper();

    private static boolean registeredCommentNodeHere;
    private static boolean registeredTextBoxNodeHere;
    private static boolean registeredAlgorithmNodeHere;
    private static boolean registeredUnmeasurableNodeHere;

    @BeforeAll
    static void ensureJIPipe() {
        JIPipe.ensureInstance();
        // The jipipe-core test JVM loads only the core plugins: the ids
        // jipipe:comment and graph-annotation-text-box are registered by
        // plugins that are not on this module's test classpath. Register the
        // node classes (they live in jipipe-core) when absent so the
        // behavioral tests below run instead of skipping, following the same
        // approach as QueryOperationsTest. Where the plugins are loaded,
        // their registration is kept.
        registeredCommentNodeHere = registerIfAbsent(COMMENT_NODE_ID, JIPipeCommentNode.class);
        registeredTextBoxNodeHere = registerIfAbsent(TEXT_BOX_NODE_ID, TextBoxGraphCanvasNote.class);
        registeredAlgorithmNodeHere = registerIfAbsent(ALGORITHM_NODE_ID, FootprintAlgorithm.class);
        registeredUnmeasurableNodeHere = registerIfAbsent(UNMEASURABLE_NODE_ID, UnmeasurableAlgorithm.class);
    }

    @AfterAll
    static void cleanup() {
        if (registeredCommentNodeHere) {
            JIPipe.getNodes().unregister(COMMENT_NODE_ID);
            registeredCommentNodeHere = false;
        }
        if (registeredTextBoxNodeHere) {
            JIPipe.getNodes().unregister(TEXT_BOX_NODE_ID);
            registeredTextBoxNodeHere = false;
        }
        if (registeredAlgorithmNodeHere) {
            JIPipe.getNodes().unregister(ALGORITHM_NODE_ID);
            registeredAlgorithmNodeHere = false;
        }
        if (registeredUnmeasurableNodeHere) {
            JIPipe.getNodes().unregister(UNMEASURABLE_NODE_ID);
            registeredUnmeasurableNodeHere = false;
        }
    }

    private static boolean registerIfAbsent(String id, Class<? extends JIPipeGraphNode> nodeClass) {
        if (JIPipe.getNodes().hasNodeInfoWithId(id)) {
            return false;
        }
        JIPipe.getNodes().register(new JIPipeJavaNodeInfo(id, nodeClass), TEST_DEPENDENCY);
        return true;
    }

    private static boolean hasNodeType(String id) {
        try {
            JIPipe.getNodes().getInfoById(id);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private static AutomationContext createContext(JIPipeProject project) {
        InstrumentationEventBus eventBus = new InstrumentationEventBus();
        InstrumentationJobManager jobManager = new InstrumentationJobManager(eventBus, "test");
        return new AutomationContext(project, "test", new JIPipeProgressInfo(), eventBus, jobManager);
    }

    /**
     * A project with one compartment holding an algorithm node, a text box
     * canvas note with a declared 3x2 grid size, and a comment node.
     */
    private record Fixture(JIPipeProject project, AutomationContext ctx, JIPipeProjectCompartment compartment,
                           JIPipeGraphNode algorithm, JIPipeGraphNode textBox, JIPipeGraphNode comment) {
    }

    private static Fixture createFixture() {
        var algorithmInfo = JIPipe.getNodes().getInfoById(ALGORITHM_NODE_ID);
        var textBoxInfo = JIPipe.getNodes().getInfoById(TEXT_BOX_NODE_ID);
        var commentInfo = JIPipe.getNodes().getInfoById(COMMENT_NODE_ID);
        JIPipeProject project = new JIPipeProject();
        JIPipeProjectCompartment compartment = project.addCompartment("Footprints");
        JIPipeGraphNode algorithm = algorithmInfo.newInstance();
        project.getGraph().insertNode(algorithm, compartment.getProjectCompartmentUUID());
        JIPipeGraphNode textBox = textBoxInfo.newInstance();
        JIPipeGraphCanvasNote note = (JIPipeGraphCanvasNote) textBox;
        note.setGridWidth(3);
        note.setGridHeight(2);
        project.getGraph().insertNode(textBox, compartment.getProjectCompartmentUUID());
        JIPipeGraphNode comment = commentInfo.newInstance();
        project.getGraph().insertNode(comment, compartment.getProjectCompartmentUUID());
        return new Fixture(project, createContext(project), compartment, algorithm, textBox, comment);
    }

    private static JsonNode findEntryByUuid(JsonNode result, String arrayName, String uuid) {
        JsonNode array = result.get(arrayName);
        if (array == null) {
            return null;
        }
        for (JsonNode node : array) {
            if (node.get("uuid").asText().equals(uuid)) {
                return node;
            }
        }
        return null;
    }

    private static String uuidOf(Fixture fixture, JIPipeGraphNode node) {
        return fixture.project().getGraph().getUUIDOf(node).toString();
    }

    private static Set<String> fieldNames(JsonNode node) {
        Set<String> names = new LinkedHashSet<>();
        node.fieldNames().forEachRemaining(names::add);
        return names;
    }

    @Test
    void smoke_nodeTypesAreRegistered() {
        assertTrue(hasNodeType(COMMENT_NODE_ID),
                COMMENT_NODE_ID + " is not registered: the footprint tests would silently skip");
        assertTrue(hasNodeType(TEXT_BOX_NODE_ID),
                TEXT_BOX_NODE_ID + " is not registered: the footprint tests would silently skip");
        assertTrue(hasNodeType(ALGORITHM_NODE_ID),
                ALGORITHM_NODE_ID + " is not registered: the footprint tests would silently skip");
        assertTrue(hasNodeType(UNMEASURABLE_NODE_ID),
                UNMEASURABLE_NODE_ID + " is not registered: the footprint tests would silently skip");
    }

    @Test
    void queryGraphReportsFootprints() {
        assumeTrue(hasNodeType(COMMENT_NODE_ID) && hasNodeType(TEXT_BOX_NODE_ID)
                        && hasNodeType(ALGORITHM_NODE_ID),
                "node types not registered - skipping");
        Fixture fixture = createFixture();

        JsonNode result = new QueryOperations.QueryGraph().execute(fixture.ctx(), mapper.createObjectNode());

        JsonNode algorithmNode = findEntryByUuid(result, "nodes", uuidOf(fixture, fixture.algorithm()));
        assertNotNull(algorithmNode, "the algorithm node is missing: " + result);
        JsonNode textBoxNode = findEntryByUuid(result, "nodes", uuidOf(fixture, fixture.textBox()));
        assertNotNull(textBoxNode, "the text box node is missing: " + result);
        JsonNode commentNode = findEntryByUuid(result, "nodes", uuidOf(fixture, fixture.comment()));
        assertNotNull(commentNode, "the comment node is missing: " + result);

        // Algorithm and comment nodes report the footprint cache measurement
        // (height is the fixed 3-cell node UI height)
        Dimension expectedAlgorithm = new NodeFootprintCache().footprintOf(fixture.algorithm().getInfo());
        assertTrue(algorithmNode.has("gridWidth") && algorithmNode.has("gridHeight"),
                "the algorithm node must report its footprint: " + algorithmNode);
        assertEquals(expectedAlgorithm.width, algorithmNode.get("gridWidth").asInt(),
                "the algorithm node gridWidth must match the footprint cache");
        assertEquals(NodeFootprintCache.FOOTPRINT_GRID_HEIGHT, algorithmNode.get("gridHeight").asInt(),
                "the algorithm node gridHeight must match the footprint cache");
        Dimension expectedComment = new NodeFootprintCache().footprintOf(fixture.comment().getInfo());
        assertTrue(commentNode.has("gridWidth") && commentNode.has("gridHeight"),
                "the comment node must report its footprint: " + commentNode);
        assertEquals(expectedComment.width, commentNode.get("gridWidth").asInt(),
                "the comment node gridWidth must match the footprint cache");
        assertEquals(NodeFootprintCache.FOOTPRINT_GRID_HEIGHT, commentNode.get("gridHeight").asInt(),
                "the comment node gridHeight must match the footprint cache");

        // The text box reports its declared grid size (the same values
        // query_notes reports), not a measurement
        assertTrue(textBoxNode.has("gridWidth") && textBoxNode.has("gridHeight"),
                "the text box node must report its declared footprint: " + textBoxNode);
        assertEquals(3, textBoxNode.get("gridWidth").asInt(),
                "the text box gridWidth must mirror the grid-width parameter");
        assertEquals(2, textBoxNode.get("gridHeight").asInt(),
                "the text box gridHeight must mirror the grid-height parameter");

        // Additive growth: the pre-existing fields are unchanged, the new
        // fields are appended at the canonical order's end
        assertEquals(List.copyOf(JIPipeAutomationAPI.QUERY_GRAPH_NODE_FIELDS),
                new ArrayList<>(fieldNames(algorithmNode)),
                "the node object must carry the canonical fields in the canonical order");
    }

    @Test
    void queryGraphOmitPositionsKeepsFootprints() {
        assumeTrue(hasNodeType(COMMENT_NODE_ID) && hasNodeType(TEXT_BOX_NODE_ID)
                        && hasNodeType(ALGORITHM_NODE_ID),
                "node types not registered - skipping");
        Fixture fixture = createFixture();
        ObjectNode params = mapper.createObjectNode();
        params.put("omit-positions", true);

        JsonNode result = new QueryOperations.QueryGraph().execute(fixture.ctx(), params);

        assertEquals(3, result.get("nodes").size());
        for (JsonNode node : result.get("nodes")) {
            assertFalse(node.has("x"), "omit-positions must drop x: " + node);
            assertFalse(node.has("y"), "omit-positions must drop y: " + node);
            assertTrue(node.has("gridWidth") && node.has("gridHeight"),
                    "omit-positions must keep the footprint fields: " + node);
        }
        JsonNode textBoxNode = findEntryByUuid(result, "nodes", uuidOf(fixture, fixture.textBox()));
        assertNotNull(textBoxNode, "the text box node is missing: " + result);
        assertEquals(3, textBoxNode.get("gridWidth").asInt(), "the text box gridWidth with omit-positions");
        assertEquals(2, textBoxNode.get("gridHeight").asInt(), "the text box gridHeight with omit-positions");
    }

    @Test
    void queryGraphFootprintFieldsWhitelist() {
        assumeTrue(hasNodeType(TEXT_BOX_NODE_ID) && hasNodeType(ALGORITHM_NODE_ID),
                "node types not registered - skipping");
        Fixture fixture = createFixture();
        ObjectNode params = mapper.createObjectNode();
        com.fasterxml.jackson.databind.node.ArrayNode fields = params.putArray("fields");
        fields.add("gridWidth");
        fields.add("gridHeight");

        JsonNode result = new QueryOperations.QueryGraph().execute(fixture.ctx(), params);

        assertFalse(result.has("error"), () -> "the fields whitelist must accept the footprint fields: " + result);
        assertEquals(3, result.get("nodes").size());
        for (JsonNode node : result.get("nodes")) {
            assertEquals(Set.of("gridWidth", "gridHeight"), fieldNames(node),
                    "the whitelist must accept the footprint fields and emit exactly them: " + node);
        }
    }

    @Test
    void queryGraphOmitsFootprintsWhenNotMeasurable() {
        assumeTrue(hasNodeType(UNMEASURABLE_NODE_ID) && hasNodeType(ALGORITHM_NODE_ID),
                "node types not registered - skipping");
        // The unmeasurable node's UI class is abstract: the footprint cache
        // cannot measure it. The node object must omit both footprint fields
        // instead of inventing values, while measurable nodes in the same
        // response are unaffected.
        var unmeasurableInfo = JIPipe.getNodes().getInfoById(UNMEASURABLE_NODE_ID);
        var algorithmInfo = JIPipe.getNodes().getInfoById(ALGORITHM_NODE_ID);
        JIPipeProject project = new JIPipeProject();
        JIPipeProjectCompartment compartment = project.addCompartment("Unmeasurable");
        JIPipeGraphNode unmeasurable = unmeasurableInfo.newInstance();
        project.getGraph().insertNode(unmeasurable, compartment.getProjectCompartmentUUID());
        JIPipeGraphNode algorithm = algorithmInfo.newInstance();
        project.getGraph().insertNode(algorithm, compartment.getProjectCompartmentUUID());
        AutomationContext ctx = createContext(project);

        JsonNode result = new QueryOperations.QueryGraph().execute(ctx, mapper.createObjectNode());

        JsonNode unmeasurableNode = findEntryByUuid(result, "nodes",
                project.getGraph().getUUIDOf(unmeasurable).toString());
        assertNotNull(unmeasurableNode, "the unmeasurable node is missing: " + result);
        assertFalse(unmeasurableNode.has("gridWidth"),
                "an unmeasurable node must not carry an invented gridWidth: " + unmeasurableNode);
        assertFalse(unmeasurableNode.has("gridHeight"),
                "an unmeasurable node must not carry an invented gridHeight: " + unmeasurableNode);
        JsonNode algorithmNode = findEntryByUuid(result, "nodes",
                project.getGraph().getUUIDOf(algorithm).toString());
        assertNotNull(algorithmNode, "the algorithm node is missing: " + result);
        assertTrue(algorithmNode.has("gridWidth") && algorithmNode.has("gridHeight"),
                "a measurable node in the same response must still report its footprint: " + algorithmNode);
    }

    @Test
    void findNodesMatchesCarryFootprints() {
        assumeTrue(hasNodeType(COMMENT_NODE_ID) && hasNodeType(TEXT_BOX_NODE_ID)
                        && hasNodeType(ALGORITHM_NODE_ID),
                "node types not registered - skipping");
        // find_nodes shares the query_graph node object builder: its matches
        // carry the same fields, footprints included
        Fixture fixture = createFixture();
        ObjectNode params = mapper.createObjectNode();

        JsonNode result = new QueryOperations.FindNodes().execute(fixture.ctx(), params);

        JsonNode textBoxMatch = findEntryByUuid(result, "matches", uuidOf(fixture, fixture.textBox()));
        assertNotNull(textBoxMatch, "the text box match is missing: " + result);
        assertEquals(3, textBoxMatch.get("gridWidth").asInt(), "the match gridWidth");
        assertEquals(2, textBoxMatch.get("gridHeight").asInt(), "the match gridHeight");
    }

    @AddJIPipeInputSlot(value = StringData.class, name = "In", create = true)
    @AddJIPipeOutputSlot(value = StringData.class, name = "Out", create = true)
    public static class FootprintAlgorithm extends JIPipeSimpleIteratingAlgorithm {

        public FootprintAlgorithm(JIPipeNodeInfo info) {
            super(info);
        }

        public FootprintAlgorithm(FootprintAlgorithm other) {
            super(other);
        }

        @Override
        protected void runIteration(JIPipeSingleIterationStep iterationStep, JIPipeIterationContext iterationContext,
                                    JIPipeGraphNodeRunContext runContext, JIPipeProgressInfo progressInfo) {
            // Pass-through: only the graph presence matters for the query tests
            runPassThrough(progressInfo, iterationStep);
        }
    }

    /**
     * An algorithm whose node UI class is abstract: the footprint cache's
     * off-view layout pass cannot instantiate it, which is the failure the
     * omit-rather-than-invent contract covers. Never registered by a
     * production plugin.
     */
    public static class UnmeasurableAlgorithm extends JIPipeSimpleIteratingAlgorithm {

        public UnmeasurableAlgorithm(JIPipeNodeInfo info) {
            super(info);
        }

        public UnmeasurableAlgorithm(UnmeasurableAlgorithm other) {
            super(other);
        }

        @Override
        public Class<? extends JIPipeDesktopGraphNodeUI> getNodeUiClass() {
            return UnmeasurableNodeUI.class;
        }

        @Override
        protected void runIteration(JIPipeSingleIterationStep iterationStep, JIPipeIterationContext iterationContext,
                                    JIPipeGraphNodeRunContext runContext, JIPipeProgressInfo progressInfo) {
            // Never run: only the (failing) footprint measurement matters
        }
    }

    /**
     * An abstract node UI: {@link NodeFootprintCache} finds its constructor
     * but cannot instantiate the class, so the measurement fails.
     */
    public abstract static class UnmeasurableNodeUI extends JIPipeDesktopGraphNodeUI {

        public UnmeasurableNodeUI(JIPipeDesktopWorkbench workbench, JIPipeDesktopGraphCanvasUI canvasUI,
                                  JIPipeGraphNode node) {
            super(workbench, canvasUI, node);
        }
    }
}
