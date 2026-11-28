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
import org.hkijena.jipipe.api.JIPipeProgressInfo;
import org.hkijena.jipipe.api.automation.AutomationContext;
import org.hkijena.jipipe.api.automation.InstrumentationEventBus;
import org.hkijena.jipipe.api.automation.InstrumentationJobManager;
import org.hkijena.jipipe.api.automation.JIPipeAutomationAPI;
import org.hkijena.jipipe.api.automation.placement.GridRect;
import org.hkijena.jipipe.api.automation.placement.NodeFootprintCache;
import org.hkijena.jipipe.api.automation.placement.PlacementValidator;
import org.hkijena.jipipe.api.compartments.algorithms.JIPipeProjectCompartment;
import org.hkijena.jipipe.api.nodes.AddJIPipeInputSlot;
import org.hkijena.jipipe.api.nodes.AddJIPipeOutputSlot;
import org.hkijena.jipipe.api.nodes.JIPipeGraphNode;
import org.hkijena.jipipe.api.nodes.JIPipeGraphNodeRunContext;
import org.hkijena.jipipe.api.nodes.JIPipeNodeInfo;
import org.hkijena.jipipe.api.nodes.algorithm.JIPipeSimpleIteratingAlgorithm;
import org.hkijena.jipipe.api.nodes.infos.JIPipeJavaNodeInfo;
import org.hkijena.jipipe.api.nodes.iterationstep.JIPipeIterationContext;
import org.hkijena.jipipe.api.nodes.iterationstep.JIPipeSingleIterationStep;
import org.hkijena.jipipe.api.project.JIPipeProject;
import org.hkijena.jipipe.plugins.canvasnotes.nodes.TextBoxGraphCanvasNote;
import org.hkijena.jipipe.plugins.core.nodes.JIPipeCommentNode;
import org.hkijena.jipipe.plugins.strings.StringData;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.awt.Dimension;
import java.awt.Point;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Tests the arrange_nodes guards: the preview default (apply absent or false
 * returns every computed position but writes no stored location), the apply
 * mode (the returned position of each algorithm node equals its stored
 * location), the exclusion of canvas notes and comments from the layout
 * (absent from the positions, stored location untouched), and the adaptive
 * spacing (the column and row strides are the compartment's widest and
 * tallest node footprint plus the 1-cell hard border and a base gap, so the
 * border-expanded footprints of the arranged nodes never overlap). The
 * compartment holds two connected algorithm nodes at hand positions plus a
 * text box note and a comment at their own positions.
 */
public class ArrangeOperationsTest {

    private static final String COMMENT_NODE_ID = "jipipe:comment";
    private static final String TEXT_BOX_NODE_ID = "graph-annotation-text-box";
    private static final String DUMMY_ALGORITHM_NODE_ID = "jipipe:graph-annotation-dummy-algorithm";
    private static final String WIDE_ALGORITHM_NODE_ID = "test-arrange-wide-algorithm";

    /** Exactly 60 characters: yields a distinctly wide measured footprint. */
    private static final String WIDE_SLOT_LABEL =
            "abcdefghijklmnopqrstuvwxyz0123456789ABCDEFGHIJKLMNOPQRSTUVWX";
    private static final JIPipeMutableDependency TEST_DEPENDENCY =
            new JIPipeMutableDependency("arrange-operations-test", "1.0.0", "arrange-operations-test");

    private static final ObjectMapper mapper = new ObjectMapper();

    private static boolean registeredCommentNodeHere;
    private static boolean registeredTextBoxNodeHere;
    private static boolean registeredDummyAlgorithmHere;
    private static boolean registeredWideAlgorithmHere;

    @BeforeAll
    static void ensureJIPipe() {
        JIPipe.ensureInstance();
        // The jipipe-core test JVM loads only the core plugins: the id
        // jipipe:comment is registered by the UtilitiesPlugin of the
        // jipipe-plugin-utils module, which is not on this module's test
        // classpath. Register the node (the class itself lives in jipipe-core)
        // when absent so the behavioral tests below run instead of skipping,
        // following the same approach as the UI controller tests. Where the
        // UtilitiesPlugin is loaded, its registration is kept.
        if (!JIPipe.getNodes().hasNodeInfoWithId(COMMENT_NODE_ID)) {
            JIPipe.getNodes().register(new JIPipeJavaNodeInfo(COMMENT_NODE_ID, JIPipeCommentNode.class), TEST_DEPENDENCY);
            registeredCommentNodeHere = true;
        }
        // Same wall as jipipe:comment: the id graph-annotation-text-box is
        // registered by the CanvasNotesPlugin, whose registration is not
        // active in this module's test JVM (the class itself lives in
        // jipipe-core). Where the plugin is loaded, its registration is kept.
        if (!JIPipe.getNodes().hasNodeInfoWithId(TEXT_BOX_NODE_ID)) {
            JIPipe.getNodes().register(new JIPipeJavaNodeInfo(TEXT_BOX_NODE_ID, TextBoxGraphCanvasNote.class), TEST_DEPENDENCY);
            registeredTextBoxNodeHere = true;
        }
        // Two algorithm nodes connected into a chain are the smallest layout
        // that exercises a two-row topological layering. No production node
        // type on this test classpath is guaranteed to have both an input and
        // an output slot, so the test registers a minimal concrete algorithm
        // for that purpose (the DummyAlgorithm nested class below, the same
        // test-tree pattern as ParameterIntrospectionOperationsTest).
        if (!JIPipe.getNodes().hasNodeInfoWithId(DUMMY_ALGORITHM_NODE_ID)) {
            JIPipe.getNodes().register(new JIPipeJavaNodeInfo(DUMMY_ALGORITHM_NODE_ID, DummyAlgorithm.class), TEST_DEPENDENCY);
            registeredDummyAlgorithmHere = true;
        }
        // The wide algorithm carries a 60-character slot label so its measured
        // footprint is distinctly wider than the dummy's: the adaptive-spacing
        // test needs a node whose footprint the layout must make room for.
        if (!JIPipe.getNodes().hasNodeInfoWithId(WIDE_ALGORITHM_NODE_ID)) {
            JIPipe.getNodes().register(new JIPipeJavaNodeInfo(WIDE_ALGORITHM_NODE_ID, WideAlgorithm.class), TEST_DEPENDENCY);
            registeredWideAlgorithmHere = true;
        }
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
        if (registeredDummyAlgorithmHere) {
            JIPipe.getNodes().unregister(DUMMY_ALGORITHM_NODE_ID);
            registeredDummyAlgorithmHere = false;
        }
        if (registeredWideAlgorithmHere) {
            JIPipe.getNodes().unregister(WIDE_ALGORITHM_NODE_ID);
            registeredWideAlgorithmHere = false;
        }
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
     * A compartment with two connected algorithm nodes placed at hand
     * positions, a text box note, and a comment, each at their own position.
     */
    private record Fixture(JIPipeProject project, AutomationContext ctx, JIPipeProjectCompartment compartment,
                           String firstAlias, String secondAlias, String noteAlias, String commentAlias) {
    }

    private static Fixture createFixture() {
        JIPipeProject project = new JIPipeProject();
        JIPipeProjectCompartment compartment = project.addCompartment("Arrange Guard Test");
        AutomationContext ctx = createContext(project);
        String compartmentId = compartment.getProjectCompartmentUUID().toString();
        String firstAlias = JIPipeAutomationAPI.addNode(ctx, compartmentId, DUMMY_ALGORITHM_NODE_ID, 0, 0);
        String secondAlias = JIPipeAutomationAPI.addNode(ctx, compartmentId, DUMMY_ALGORITHM_NODE_ID, 10, 0);
        String noteAlias = JIPipeAutomationAPI.addNode(ctx, compartmentId, TEXT_BOX_NODE_ID, 20, 20);
        String commentAlias = JIPipeAutomationAPI.addNode(ctx, compartmentId, COMMENT_NODE_ID, 30, 30);
        JIPipeGraphNode first = project.getGraph().findNode(firstAlias);
        JIPipeGraphNode second = project.getGraph().findNode(secondAlias);
        project.getGraph().connect(first.getOutputSlots().get(0), second.getInputSlots().get(0));
        return new Fixture(project, ctx, compartment, firstAlias, secondAlias, noteAlias, commentAlias);
    }

    private static ObjectNode arrangeParams(String compartment, Boolean apply) {
        ObjectNode params = mapper.createObjectNode();
        params.put("compartment", compartment);
        if (apply != null) {
            params.put("apply", apply);
        }
        return params;
    }

    private static String compartmentRef(Fixture fixture) {
        return fixture.compartment().getProjectCompartmentUUID().toString();
    }

    /**
     * The stored grid location of a node in the fixture compartment
     */
    private static Point storedLocation(Fixture fixture, String alias) {
        JIPipeGraphNode node = fixture.project().getGraph().findNode(alias);
        assertNotNull(node, "the node " + alias + " must stay in the graph");
        return node.getNodeUILocationWithin(compartmentRef(fixture));
    }

    /**
     * The position returned for a node alias, or null when the alias is not
     * part of the response
     */
    private static JsonNode returnedPosition(JsonNode result, String alias) {
        for (JsonNode position : result.get("positions")) {
            if (alias.equals(position.get("node").asText())) {
                return position;
            }
        }
        return null;
    }

    /**
     * Snapshot of the stored location of every node in the fixture
     */
    private static Map<String, Point> storedLocations(Fixture fixture) {
        Map<String, Point> locations = new HashMap<>();
        for (String alias : new String[]{fixture.firstAlias(), fixture.secondAlias(),
                fixture.noteAlias(), fixture.commentAlias()}) {
            locations.put(alias, storedLocation(fixture, alias));
        }
        return locations;
    }

    @Test
    void smoke_nodeTypesAreRegistered() {
        assertTrue(hasNodeType(COMMENT_NODE_ID),
                COMMENT_NODE_ID + " is not registered: the arrange guard tests would silently skip");
        assertTrue(hasNodeType(TEXT_BOX_NODE_ID),
                TEXT_BOX_NODE_ID + " is not registered: the arrange guard tests would silently skip");
        assertTrue(hasNodeType(DUMMY_ALGORITHM_NODE_ID),
                DUMMY_ALGORITHM_NODE_ID + " is not registered: the arrange guard tests would silently skip");
    }

    @Test
    void arrangePreviewWritesNothing() {
        assumeTrue(hasNodeType(COMMENT_NODE_ID) && hasNodeType(TEXT_BOX_NODE_ID)
                        && hasNodeType(DUMMY_ALGORITHM_NODE_ID),
                "node types not registered - skipping");

        Fixture fixture = createFixture();
        Map<String, Point> before = storedLocations(fixture);

        JsonNode result = new ArrangeOperations.ArrangeNodes().execute(fixture.ctx(),
                arrangeParams(compartmentRef(fixture), null));

        assertFalse(result.has("error"), () -> "a valid compartment must not produce an error: " + result);
        assertFalse(result.get("applied").asBoolean(), "a preview (apply absent) must report applied == false");
        JsonNode positions = result.get("positions");
        assertNotNull(positions, "a preview must still return the computed positions");
        assertEquals(2, positions.size(), "only the two algorithm nodes may appear in the positions");
        assertNotNull(returnedPosition(result, fixture.firstAlias()), "the first algorithm node must have a position");
        assertNotNull(returnedPosition(result, fixture.secondAlias()), "the second algorithm node must have a position");

        // No stored location may change: the preview is not allowed to write
        // a single location
        for (Map.Entry<String, Point> entry : storedLocations(fixture).entrySet()) {
            Point expected = before.get(entry.getKey());
            assertNotNull(entry.getValue(), "the preview must not remove a stored location of " + entry.getKey());
            assertEquals(expected.x, entry.getValue().x, "the preview must not move " + entry.getKey() + " in x");
            assertEquals(expected.y, entry.getValue().y, "the preview must not move " + entry.getKey() + " in y");
        }

        // The returned positions must be the computed layout, not a restatement
        // of the hand positions: at least one node must be proposed elsewhere
        boolean differs = false;
        for (Map.Entry<String, Point> entry : before.entrySet()) {
            JsonNode position = returnedPosition(result, entry.getKey());
            if (position != null && (position.get("x").asInt() != entry.getValue().x
                    || position.get("y").asInt() != entry.getValue().y)) {
                differs = true;
            }
        }
        assertTrue(differs, "the preview must propose positions different from the hand positions");
    }

    @Test
    void arrangePreviewApplyFalseWritesNothing() {
        assumeTrue(hasNodeType(COMMENT_NODE_ID) && hasNodeType(TEXT_BOX_NODE_ID)
                        && hasNodeType(DUMMY_ALGORITHM_NODE_ID),
                "node types not registered - skipping");

        Fixture fixture = createFixture();
        Map<String, Point> before = storedLocations(fixture);

        JsonNode result = new ArrangeOperations.ArrangeNodes().execute(fixture.ctx(),
                arrangeParams(compartmentRef(fixture), false));

        assertFalse(result.has("error"), () -> "a valid compartment must not produce an error: " + result);
        assertFalse(result.get("applied").asBoolean(), "apply == false must report applied == false");
        for (Map.Entry<String, Point> entry : storedLocations(fixture).entrySet()) {
            Point expected = before.get(entry.getKey());
            assertEquals(expected.x, entry.getValue().x, "apply == false must not move " + entry.getKey() + " in x");
            assertEquals(expected.y, entry.getValue().y, "apply == false must not move " + entry.getKey() + " in y");
        }
    }

    @Test
    void arrangeApplyWritesPositions() {
        assumeTrue(hasNodeType(COMMENT_NODE_ID) && hasNodeType(TEXT_BOX_NODE_ID)
                        && hasNodeType(DUMMY_ALGORITHM_NODE_ID),
                "node types not registered - skipping");

        Fixture fixture = createFixture();

        JsonNode result = new ArrangeOperations.ArrangeNodes().execute(fixture.ctx(),
                arrangeParams(compartmentRef(fixture), true));

        assertFalse(result.has("error"), () -> "a valid compartment must not produce an error: " + result);
        assertTrue(result.get("applied").asBoolean(), "apply == true must report applied == true");
        JsonNode positions = result.get("positions");
        assertNotNull(positions, "apply == true must return the positions");

        // Each algorithm node's stored location must equal its returned
        // position: two connected nodes must end up in two rows (JIPipe's
        // vertical layout convention - the chain flows downward)
        for (String alias : new String[]{fixture.firstAlias(), fixture.secondAlias()}) {
            JsonNode position = returnedPosition(result, alias);
            assertNotNull(position, "the algorithm node " + alias + " must have a returned position");
            Point stored = storedLocation(fixture, alias);
            assertNotNull(stored, "the apply must store a location of " + alias);
            assertEquals(position.get("x").asInt(), stored.x, "the stored location x of " + alias);
            assertEquals(position.get("y").asInt(), stored.y, "the stored location y of " + alias);
        }
        int xFirst = returnedPosition(result, fixture.firstAlias()).get("x").asInt();
        int xSecond = returnedPosition(result, fixture.secondAlias()).get("x").asInt();
        int yFirst = returnedPosition(result, fixture.firstAlias()).get("y").asInt();
        int ySecond = returnedPosition(result, fixture.secondAlias()).get("y").asInt();
        assertEquals(xFirst, xSecond, "the chain stays in one column");
        assertTrue(yFirst < ySecond, "the chain source must be above its successor");
    }

    @Test
    void arrangeApplyNotifiesGraphChangeListeners() {
        // Same contract as move_node's event: an open canvas applies the new
        // positions only in its graph-changed handler, so the apply must emit
        // the event exactly once. A preview writes nothing and must stay silent.
        assumeTrue(hasNodeType(COMMENT_NODE_ID) && hasNodeType(TEXT_BOX_NODE_ID)
                        && hasNodeType(DUMMY_ALGORITHM_NODE_ID),
                "node types not registered - skipping");

        Fixture fixture = createFixture();
        java.util.concurrent.atomic.AtomicInteger changes = new java.util.concurrent.atomic.AtomicInteger();
        // A strong subscription: a weak listener can be garbage collected
        // while the arrange allocates (the footprint measurement), which
        // would make the event count order-dependent
        fixture.project().getGraph().getGraphChangedEventEmitter().subscribe(
                event -> changes.incrementAndGet());

        new ArrangeOperations.ArrangeNodes().execute(fixture.ctx(),
                arrangeParams(compartmentRef(fixture), null));
        assertEquals(0, changes.get(), "a preview must not emit a graph change event");

        new ArrangeOperations.ArrangeNodes().execute(fixture.ctx(),
                arrangeParams(compartmentRef(fixture), true));
        assertEquals(1, changes.get(),
                "the apply must publish exactly one graph change event so open canvases refresh");
    }

    @Test
    void arrangeExcludesNotes() {
        assumeTrue(hasNodeType(COMMENT_NODE_ID) && hasNodeType(TEXT_BOX_NODE_ID)
                        && hasNodeType(DUMMY_ALGORITHM_NODE_ID),
                "node types not registered - skipping");

        Fixture fixture = createFixture();
        Point noteBefore = storedLocation(fixture, fixture.noteAlias());
        Point commentBefore = storedLocation(fixture, fixture.commentAlias());

        JsonNode result = new ArrangeOperations.ArrangeNodes().execute(fixture.ctx(),
                arrangeParams(compartmentRef(fixture), true));

        assertFalse(result.has("error"), () -> "a valid compartment must not produce an error: " + result);
        assertTrue(result.get("applied").asBoolean(), "apply == true must report applied == true");

        // The note and the comment are absent from the positions ...
        assertEquals(2, result.get("positions").size(),
                "only the two algorithm nodes may appear in the positions");
        assertNull(returnedPosition(result, fixture.noteAlias()),
                "the text box note must not appear in the positions");
        assertNull(returnedPosition(result, fixture.commentAlias()),
                "the comment must not appear in the positions");

        // ... and keep their stored locations even in apply mode
        Point noteAfter = storedLocation(fixture, fixture.noteAlias());
        Point commentAfter = storedLocation(fixture, fixture.commentAlias());
        assertNotNull(noteAfter, "the note must keep its stored location");
        assertEquals(noteBefore.x, noteAfter.x, "the text box note must keep its stored location x");
        assertEquals(noteBefore.y, noteAfter.y, "the text box note must keep its stored location y");
        assertNotNull(commentAfter, "the comment must keep its stored location");
        assertEquals(commentBefore.x, commentAfter.x, "the comment must keep its stored location x");
        assertEquals(commentBefore.y, commentAfter.y, "the comment must keep its stored location y");
    }

    @Test
    void arrangeUnknownCompartmentReturnsError() {
        Fixture fixture = createFixture();
        JsonNode result = new ArrangeOperations.ArrangeNodes().execute(fixture.ctx(),
                arrangeParams("No Such Compartment", true));
        assertTrue(result.has("error"), "an unknown compartment must return an error field");
    }

    /**
     * The adaptive spacing: a compartment whose widest node is a wide
     * slot-heavy algorithm gets column and row strides that make room for the
     * measured footprints plus the 1-cell hard border, so the border-expanded
     * footprints of the arranged nodes are pairwise non-overlapping. The
     * stride assertions pin the formula (max footprint cells + 1 border cell
     * + 3-cell base gap, all in grid cells, the stored-location unit); they
     * are what distinguishes the adaptive spacing from the previous fixed
     * 380/160 cell strides, under which the overlap check alone passes
     * vacuously.
     */
    @Test
    void arrangeRespectsTheBorderWithWideNodes() {
        assumeTrue(hasNodeType(DUMMY_ALGORITHM_NODE_ID) && hasNodeType(WIDE_ALGORITHM_NODE_ID),
                "node types not registered - skipping");

        JIPipeProject project = new JIPipeProject();
        JIPipeProjectCompartment compartment = project.addCompartment("Wide Arrange");
        AutomationContext ctx = createContext(project);
        String compartmentId = compartment.getProjectCompartmentUUID().toString();
        String wideAlias = JIPipeAutomationAPI.addNode(ctx, compartmentId, WIDE_ALGORITHM_NODE_ID, 0, 0);
        String firstAlias = JIPipeAutomationAPI.addNode(ctx, compartmentId, DUMMY_ALGORITHM_NODE_ID, 10, 0);
        String secondAlias = JIPipeAutomationAPI.addNode(ctx, compartmentId, DUMMY_ALGORITHM_NODE_ID, 20, 0);
        JIPipeGraphNode wide = project.getGraph().findNode(wideAlias);
        JIPipeGraphNode first = project.getGraph().findNode(firstAlias);
        JIPipeGraphNode second = project.getGraph().findNode(secondAlias);
        project.getGraph().connect(wide.getOutputSlots().get(0), first.getInputSlots().get(0));
        project.getGraph().connect(wide.getOutputSlots().get(0), second.getInputSlots().get(0));

        int wideWidth = new NodeFootprintCache().footprintOf(wide.getInfo()).width;
        assertTrue(wideWidth + 1 + 3 < 380,
                "fixture precondition: the wide node's footprint plus border and gap must be "
                        + "a different (smaller) stride than the previous fixed 380, otherwise the "
                        + "stride assertions cannot distinguish adaptive from fixed spacing (got "
                        + wideWidth + " cells)");

        JsonNode result = new ArrangeOperations.ArrangeNodes().execute(ctx, arrangeParams(compartmentId, null));

        assertFalse(result.has("error"), () -> "a valid compartment must not produce an error: " + result);
        JsonNode widePosition = returnedPosition(result, wideAlias);
        JsonNode firstPosition = returnedPosition(result, firstAlias);
        JsonNode secondPosition = returnedPosition(result, secondAlias);
        assertNotNull(widePosition, "the wide node must have a returned position");
        assertNotNull(firstPosition, "the first successor must have a returned position");
        assertNotNull(secondPosition, "the second successor must have a returned position");

        // The strides adapt to the widest and tallest arranged node footprint:
        // max footprint cells + 1 border cell + 3-cell base gap. The wide node
        // is the compartment's widest node; every node is 3 cells tall.
        // JIPipe's layout convention is vertical: topological depth maps to
        // rows (the depth stride makes room for the tallest footprint), and
        // same-depth nodes spread along the column axis (the sibling stride
        // makes room for the widest footprint).
        assertEquals(wideWidth + 1 + 3, secondPosition.get("x").asInt() - firstPosition.get("x").asInt(),
                "the sibling stride must make room for the widest footprint, the border, and the base gap");
        assertEquals(NodeFootprintCache.FOOTPRINT_GRID_HEIGHT + 1 + 3,
                Math.abs(firstPosition.get("y").asInt() - widePosition.get("y").asInt()),
                "the depth stride must make room for the tallest footprint, the border, and the base gap");

        // The border-expanded footprints of all arranged nodes are pairwise
        // non-overlapping (the invariant the adaptive spacing exists to keep)
        Map<String, GridRect> expandedRects = new HashMap<>();
        for (String alias : List.of(wideAlias, firstAlias, secondAlias)) {
            JsonNode position = returnedPosition(result, alias);
            JIPipeGraphNode node = project.getGraph().findNode(alias);
            Dimension footprint = new NodeFootprintCache().footprintOf(node.getInfo());
            expandedRects.put(alias, new GridRect(position.get("x").asInt(), position.get("y").asInt(),
                    footprint.width, footprint.height).expandedBy(PlacementValidator.HARD_BORDER_CELLS));
        }
        List<String> aliases = new ArrayList<>(expandedRects.keySet());
        for (int i = 0; i < aliases.size(); i++) {
            for (int j = i + 1; j < aliases.size(); j++) {
                assertFalse(expandedRects.get(aliases.get(i)).intersects(expandedRects.get(aliases.get(j))),
                        aliases.get(i) + " and " + aliases.get(j)
                                + " must not overlap after border expansion: "
                                + expandedRects.get(aliases.get(i)) + " vs " + expandedRects.get(aliases.get(j)));
            }
        }
    }

    /**
     * The I-d field repro: the dispatcher routes a requiresEdt operation
     * wholly onto the event dispatch thread, where the call queues behind a
     * busy UI (an active run) until the client times out - even the pure
     * preview, whose layout math is trivial. The operation must NOT require
     * the EDT; only the apply branch bridges its writes to the EDT.
     */
    @Test
    void arrangeNodesDoesNotRequireTheEdt() {
        assertFalse(new ArrangeOperations.ArrangeNodes().requiresEdt(),
                "arrange_nodes must be dispatchable off the EDT (the dispatcher consults requiresEdt)");
    }

    /**
     * The full operation (preview and apply) must run correctly on a plain
     * worker thread: the preview writes nothing, the apply stores the
     * positions and emits exactly one graph change event - emitted ON the
     * event dispatch thread (the apply's writes bridge to the EDT), while
     * the operation itself never needed to run there.
     */
    @Test
    void arrangeRunsOffEdtAndBridgesTheApplyWritesOntoTheEdt() throws Exception {
        assumeTrue(hasNodeType(COMMENT_NODE_ID) && hasNodeType(TEXT_BOX_NODE_ID)
                        && hasNodeType(DUMMY_ALGORITHM_NODE_ID),
                "node types not registered - skipping");

        Fixture fixture = createFixture();
        Map<String, Point> before = storedLocations(fixture);
        assertFalse(java.awt.EventQueue.isDispatchThread(), "the test thread must not be the EDT");

        // Phase 1: the preview on a worker thread
        java.util.concurrent.atomic.AtomicReference<JsonNode> previewResult = new java.util.concurrent.atomic.AtomicReference<>();
        runOnWorkerThread("arrange-preview-worker", () -> previewResult.set(
                new ArrangeOperations.ArrangeNodes().execute(fixture.ctx(),
                        arrangeParams(compartmentRef(fixture), null))));
        JsonNode preview = previewResult.get();
        assertFalse(preview.has("error"), () -> "the preview must not fail off the EDT: " + preview);
        assertFalse(preview.get("applied").asBoolean(), "the preview must report applied == false");
        assertEquals(2, preview.get("positions").size(), "the preview must return the two algorithm nodes");
        for (Map.Entry<String, Point> entry : storedLocations(fixture).entrySet()) {
            Point expected = before.get(entry.getKey());
            assertEquals(expected.x, entry.getValue().x, "the preview must not move " + entry.getKey() + " in x");
            assertEquals(expected.y, entry.getValue().y, "the preview must not move " + entry.getKey() + " in y");
        }

        // Phase 2: the apply on a worker thread
        java.util.concurrent.atomic.AtomicInteger changes = new java.util.concurrent.atomic.AtomicInteger();
        java.util.concurrent.atomic.AtomicBoolean eventOnEdt = new java.util.concurrent.atomic.AtomicBoolean();
        // A strong subscription: a weak listener can be garbage collected
        // while the arrange allocates (the footprint measurement), which
        // would make the event count order-dependent
        fixture.project().getGraph().getGraphChangedEventEmitter().subscribe(event -> {
            changes.incrementAndGet();
            eventOnEdt.set(java.awt.EventQueue.isDispatchThread());
        });
        java.util.concurrent.atomic.AtomicReference<JsonNode> applyResult = new java.util.concurrent.atomic.AtomicReference<>();
        runOnWorkerThread("arrange-apply-worker", () -> applyResult.set(
                new ArrangeOperations.ArrangeNodes().execute(fixture.ctx(),
                        arrangeParams(compartmentRef(fixture), true))));
        JsonNode apply = applyResult.get();
        assertFalse(apply.has("error"), () -> "the apply must not fail off the EDT: " + apply);
        assertTrue(apply.get("applied").asBoolean(), "the apply must report applied == true");
        for (String alias : new String[]{fixture.firstAlias(), fixture.secondAlias()}) {
            JsonNode position = returnedPosition(apply, alias);
            assertNotNull(position, "the algorithm node " + alias + " must have a returned position");
            Point stored = storedLocation(fixture, alias);
            assertNotNull(stored, "the apply must store a location of " + alias);
            assertEquals(position.get("x").asInt(), stored.x, "the stored location x of " + alias);
            assertEquals(position.get("y").asInt(), stored.y, "the stored location y of " + alias);
        }
        assertEquals(1, changes.get(), "the apply must emit exactly one graph change event");
        assertTrue(eventOnEdt.get(),
                "the apply's graph change event must be emitted on the event dispatch thread");
    }

    /**
     * Runs the runnable on a dedicated worker thread (explicitly not the EDT)
     * and propagates a failure to the caller.
     */
    private static void runOnWorkerThread(String name, Runnable runnable) throws InterruptedException {
        java.util.concurrent.atomic.AtomicReference<Throwable> failure = new java.util.concurrent.atomic.AtomicReference<>();
        Thread worker = new Thread(() -> {
            try {
                runnable.run();
            } catch (Throwable t) {
                failure.set(t);
            }
        }, name);
        worker.start();
        worker.join(30_000);
        assertFalse(worker.isAlive(), name + " must finish");
        if (failure.get() != null) {
            throw new AssertionError(name + " failed", failure.get());
        }
    }

    /**
     * A minimal algorithm with one input and one output slot, registered only
     * by this test: two connected instances are the smallest layout that
     * exercises a two-column topological layering of arrange_nodes. Lives in
     * the test tree (the same pattern as ParameterIntrospectionOperationsTest's
     * node classes); never registered by a production plugin.
     */
    @AddJIPipeInputSlot(value = StringData.class, name = "In", create = true)
    @AddJIPipeOutputSlot(value = StringData.class, name = "Out", create = true)
    public static class DummyAlgorithm extends JIPipeSimpleIteratingAlgorithm {

        public DummyAlgorithm(JIPipeNodeInfo info) {
            super(info);
        }

        public DummyAlgorithm(DummyAlgorithm other) {
            super(other);
        }

        @Override
        protected void runIteration(JIPipeSingleIterationStep iterationStep, JIPipeIterationContext iterationContext,
                                    JIPipeGraphNodeRunContext runContext, JIPipeProgressInfo progressInfo) {
            // Pass-through: only the graph structure matters for the layout tests
            runPassThrough(progressInfo, iterationStep);
        }
    }

    /**
     * An algorithm with a 60-character input slot label, registered only by
     * this test: its measured footprint is distinctly wider than the dummy's,
     * which is what the adaptive-spacing test's layout must make room for.
     * Lives in the test tree; never registered by a production plugin.
     */
    @AddJIPipeInputSlot(value = StringData.class, name = WIDE_SLOT_LABEL, create = true)
    @AddJIPipeOutputSlot(value = StringData.class, name = "Out", create = true)
    public static class WideAlgorithm extends JIPipeSimpleIteratingAlgorithm {

        public WideAlgorithm(JIPipeNodeInfo info) {
            super(info);
        }

        public WideAlgorithm(WideAlgorithm other) {
            super(other);
        }

        @Override
        protected void runIteration(JIPipeSingleIterationStep iterationStep, JIPipeIterationContext iterationContext,
                                    JIPipeGraphNodeRunContext runContext, JIPipeProgressInfo progressInfo) {
            // Pass-through: only the footprint matters for the layout tests
            runPassThrough(progressInfo, iterationStep);
        }
    }
}
