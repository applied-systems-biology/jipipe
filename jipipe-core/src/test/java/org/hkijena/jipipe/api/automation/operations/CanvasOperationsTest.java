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

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.JIPipeMutableDependency;
import org.hkijena.jipipe.api.JIPipeProgressInfo;
import org.hkijena.jipipe.api.automation.AutomationContext;
import org.hkijena.jipipe.api.automation.AutomationOperation;
import org.hkijena.jipipe.api.automation.AutomationOperationCategory;
import org.hkijena.jipipe.api.automation.InstrumentationEventBus;
import org.hkijena.jipipe.api.automation.InstrumentationJobManager;
import org.hkijena.jipipe.api.automation.JIPipeAutomationAPI;
import org.hkijena.jipipe.api.automation.events.GraphChangedEvent;
import org.hkijena.jipipe.api.automation.placement.PlacementLedgers;
import org.hkijena.jipipe.api.automation.placement.PlacementViewAccess;
import org.hkijena.jipipe.api.automation.placement.PlacementViews;
import org.hkijena.jipipe.api.data.JIPipeData;
import org.hkijena.jipipe.api.nodes.AddJIPipeInputSlot;
import org.hkijena.jipipe.api.nodes.AddJIPipeOutputSlot;
import org.hkijena.jipipe.api.nodes.JIPipeGraphEdge;
import org.hkijena.jipipe.api.nodes.JIPipeGraphNode;
import org.hkijena.jipipe.api.nodes.JIPipeGraphNodeRunContext;
import org.hkijena.jipipe.api.nodes.JIPipeNodeInfo;
import org.hkijena.jipipe.api.nodes.algorithm.JIPipeSimpleIteratingAlgorithm;
import org.hkijena.jipipe.api.nodes.infos.JIPipeJavaNodeInfo;
import org.hkijena.jipipe.api.nodes.iterationstep.JIPipeIterationContext;
import org.hkijena.jipipe.api.nodes.iterationstep.JIPipeSingleIterationStep;
import org.hkijena.jipipe.api.compartments.algorithms.JIPipeProjectCompartment;
import org.hkijena.jipipe.api.project.JIPipeProject;
import org.hkijena.jipipe.plugins.core.nodes.JIPipeCommentNode;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.awt.Point;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests the canvas-space operations of the agent placement protocol: expand_canvas makes
 * room by shifting EVERYTHING of the target compartment (every node, note, and edge control
 * point) by the requested delta, the same shift the canvas drag path performs when a move
 * crosses the origin; crop_canvas normalizes the stored locations back to the one-cell
 * margin. Both report their delta in grid cells so the agent converts its own cached
 * coordinates (positions_after = positions_before + delta), emit exactly ONE canvas
 * graph-changed event after the whole shift plus the automation staleness event, and
 * invalidate the compartment's tested spots in the placement ledger. expand marks the
 * project modified (parity with the drag path), crop preserves the modified flag (a
 * coordinate normalization, not a content change). expand on an empty compartment still
 * reports the requested delta but moves nothing and emits nothing; crop of an empty
 * compartment (or one already at the margin) is a full no-op. Refusals (negative or zero
 * cells, unknown side) throw. Headless: the view access is a stub registered via the
 * {@link PlacementViews} seam (MoveNodeOperationTest pattern), the node types are
 * registered when absent, the graph is built directly (ModificationOperationsTest pattern).
 */
public class CanvasOperationsTest {

    private static final String MOVABLE_NODE_ID = "test-canvas-movable-node";
    private static final String COMMENT_NODE_ID = "jipipe:comment";
    /**
     * A dedicated ledger project id whose ledger is created with an event bus the test
     * contexts never publish to: the only path that can stale its entries is the direct
     * {@code invalidateCompartment} call, so the tests prove the direct call happens
     * (the automation GraphChangedEvent cannot reach the ledger).
     */
    private static final String LEDGER_PROJECT_ID = "canvas-operations-ledger-test";
    private static final JIPipeMutableDependency TEST_DEPENDENCY =
            new JIPipeMutableDependency("canvas-operations-test", "1.0.0", "canvas-operations-test");
    private static final ObjectMapper mapper = new ObjectMapper();

    private static boolean registeredMovableNodeHere;
    private static boolean registeredCommentNodeHere;

    @AddJIPipeInputSlot(value = JIPipeData.class, name = "abc", create = true)
    @AddJIPipeOutputSlot(value = JIPipeData.class, name = "Out", create = true)
    public static class MovableFootprintNode extends JIPipeSimpleIteratingAlgorithm {
        public MovableFootprintNode(JIPipeNodeInfo info) {
            super(info);
        }

        public MovableFootprintNode(MovableFootprintNode other) {
            super(other);
        }

        @Override
        protected void runIteration(JIPipeSingleIterationStep iterationStep, JIPipeIterationContext iterationContext,
                                    JIPipeGraphNodeRunContext runContext, JIPipeProgressInfo progressInfo) {
            iterationStep.addOutputData(getFirstOutputSlot(), iterationStep.getInputData(getFirstInputSlot(), JIPipeData.class, progressInfo), progressInfo);
        }
    }

    @BeforeAll
    static void ensureJIPipe() {
        JIPipe.ensureInstance();
        // The jipipe-core test JVM loads only the core plugins: register the test node
        // and the comment node (the classes live in jipipe-core) when absent, following
        // ModificationOperationsTest. Where another test class registered them, their
        // registration is kept.
        registeredMovableNodeHere = registerIfAbsent(MOVABLE_NODE_ID, MovableFootprintNode.class);
        registeredCommentNodeHere = registerIfAbsent(COMMENT_NODE_ID, JIPipeCommentNode.class);
    }

    @AfterAll
    static void cleanup() {
        if (registeredMovableNodeHere) {
            JIPipe.getNodes().unregister(MOVABLE_NODE_ID);
            registeredMovableNodeHere = false;
        }
        if (registeredCommentNodeHere) {
            JIPipe.getNodes().unregister(COMMENT_NODE_ID);
            registeredCommentNodeHere = false;
        }
    }

    @AfterEach
    void clearViewAccess() {
        // The seam is a global holder: never leak a stub into other tests
        PlacementViews.clear();
    }

    private static boolean registerIfAbsent(String id, Class<? extends JIPipeGraphNode> nodeClass) {
        if (!JIPipe.getNodes().hasNodeInfoWithId(id)) {
            JIPipe.getNodes().register(new JIPipeJavaNodeInfo(id, nodeClass), TEST_DEPENDENCY);
            return true;
        }
        return false;
    }

    private static JIPipeProject newProject() {
        JIPipeProject project = new JIPipeProject();
        project.addCompartment("Canvas");
        return project;
    }

    private static UUID compartmentUUID(JIPipeProject project) {
        return project.getCompartments().values().iterator().next().getProjectCompartmentUUID();
    }

    private static AutomationContext createContext(JIPipeProject project, String projectId) {
        InstrumentationEventBus eventBus = new InstrumentationEventBus();
        InstrumentationJobManager jobManager = new InstrumentationJobManager(eventBus, projectId);
        return new AutomationContext(project, projectId, new JIPipeProgressInfo(), eventBus, jobManager);
    }

    private static AutomationContext createContext(JIPipeProject project) {
        return createContext(project, "test");
    }

    private static JIPipeGraphNode addNode(JIPipeProject project, UUID compartmentUUID, String nodeTypeId, int x, int y) {
        JIPipeGraphNode node = JIPipe.createNode(nodeTypeId);
        project.getGraph().insertNode(node, compartmentUUID);
        node.setNodeUILocationWithin(compartmentUUID, new Point(x, y));
        return node;
    }

    private static JIPipeGraphEdge connect(JIPipeProject project, JIPipeGraphNode source, JIPipeGraphNode target,
                                           String compartmentKey, int controlPointX, int controlPointY) {
        project.getGraph().connect(source.getFirstOutputSlot(), target.getFirstInputSlot());
        JIPipeGraphEdge edge = project.getGraph().getGraph()
                .getEdge(source.getFirstOutputSlot(), target.getFirstInputSlot());
        edge.addControlPoint(0, compartmentKey, controlPointX, controlPointY);
        return edge;
    }

    private static AtomicInteger subscribeCanvasChanges(JIPipeProject project) {
        AtomicInteger counter = new AtomicInteger();
        // A strong subscription: a weak listener can be garbage collected while the
        // operation allocates, which would make the event count order-dependent
        project.getGraph().getGraphChangedEventEmitter().subscribe(event -> counter.incrementAndGet());
        return counter;
    }

    private static AtomicInteger subscribeAutomationChanges(AutomationContext ctx) {
        AtomicInteger counter = new AtomicInteger();
        ctx.getEventBus().subscribe(GraphChangedEvent.class, event -> counter.incrementAndGet());
        return counter;
    }

    /**
     * A stub access with a fixed 100 percent zoom (the gate passes) and a record of the
     * markProjectModified calls. Headless: no Swing, no canvas.
     */
    private static final class StubViewAccess implements PlacementViewAccess {

        private final List<String> modifiedCompartments = new ArrayList<>();

        @Override
        public Double compartmentZoom(String compartmentKey) {
            return 1.0;
        }

        @Override
        public org.hkijena.jipipe.api.automation.placement.PlacementRender renderPlacementRegion(
                String compartmentKey, org.hkijena.jipipe.api.automation.placement.GridRect region,
                List<org.hkijena.jipipe.api.automation.placement.PlacementOutline> outlines) {
            return null;
        }

        @Override
        public void markProjectModified(String compartmentKey) {
            modifiedCompartments.add(compartmentKey);
        }
    }

    /**
     * expand side left shifts every node, note, and edge control point of the TARGET
     * compartment right by the requested cells (content at (5,5) goes to (5+N,5)),
     * reports delta {dx: N, dy: 0}, leaves other compartments untouched, and marks the
     * project modified through the view access (parity with the drag path).
     */
    @Test
    void expandLeftShiftsEverythingAndReportsDelta() {
        StubViewAccess access = new StubViewAccess();
        PlacementViews.set(access);
        JIPipeProject project = newProject();
        UUID compartmentUUID = compartmentUUID(project);
        String compartmentKey = compartmentUUID.toString();
        JIPipeGraphNode nodeA = addNode(project, compartmentUUID, MOVABLE_NODE_ID, 5, 5);
        JIPipeGraphNode nodeB = addNode(project, compartmentUUID, MOVABLE_NODE_ID, 20, 5);
        JIPipeGraphNode note = addNode(project, compartmentUUID, COMMENT_NODE_ID, 3, 7);
        JIPipeGraphEdge edge = connect(project, nodeA, nodeB, compartmentKey, 12, 3);
        JIPipeProjectCompartment other = project.addCompartment("Other");
        JIPipeGraphNode otherNode = addNode(project, other.getProjectCompartmentUUID(), MOVABLE_NODE_ID, 5, 5);
        AutomationContext ctx = createContext(project);

        ObjectNode params = mapper.createObjectNode();
        params.put("compartment", compartmentKey);
        params.put("side", "left");
        params.put("cells", 4);
        ObjectNode response = (ObjectNode) new CanvasOperations.ExpandCanvas().execute(ctx, params);

        assertEquals(4, response.path("delta").path("dx").asInt(), "delta dx is the requested shift");
        assertEquals(0, response.path("delta").path("dy").asInt(), "a left expansion shifts nothing vertically");
        assertEquals(new Point(9, 5), nodeA.getNodeUILocationWithin(compartmentKey),
                "the node at (5,5) moves to (5+N,5)");
        assertEquals(new Point(24, 5), nodeB.getNodeUILocationWithin(compartmentKey));
        assertEquals(new Point(7, 7), note.getNodeUILocationWithin(compartmentKey),
                "notes shift like any other node");
        assertEquals(new Point(16, 3), edge.getControlPoints(compartmentKey).get(0).toPoint(),
                "the compartment's edge control points shift identically");
        assertEquals(new Point(5, 5), otherNode.getNodeUILocationWithin(other.getProjectCompartmentUUID().toString()),
                "only the target compartment's content shifts");
        assertTrue(access.modifiedCompartments.contains(compartmentKey),
                "the expand must mark the project modified through the view access");
    }

    /**
     * expand side top shifts the compartment's content straight down: delta {dx: 0, dy: N}.
     */
    @Test
    void expandTopShiftsVertically() {
        JIPipeProject project = newProject();
        UUID compartmentUUID = compartmentUUID(project);
        String compartmentKey = compartmentUUID.toString();
        JIPipeGraphNode node = addNode(project, compartmentUUID, MOVABLE_NODE_ID, 5, 5);
        JIPipeGraphNode nodeB = addNode(project, compartmentUUID, MOVABLE_NODE_ID, 20, 5);
        JIPipeGraphEdge edge = connect(project, node, nodeB, compartmentKey, 2, 2);
        AutomationContext ctx = createContext(project);

        ObjectNode response = JIPipeAutomationAPI.expandCanvas(ctx, compartmentKey, "top", 3);

        assertEquals(0, response.path("delta").path("dx").asInt());
        assertEquals(3, response.path("delta").path("dy").asInt());
        assertEquals(new Point(5, 8), node.getNodeUILocationWithin(compartmentKey));
        assertEquals(new Point(2, 5), edge.getControlPoints(compartmentKey).get(0).toPoint());
    }

    /**
     * The expand emits exactly ONE canvas graph-changed event after the whole shift (the
     * open canvas applies stored positions only in its graph-changed handler) and exactly
     * one automation staleness event.
     */
    @Test
    void expandEmitsExactlyOneGraphChangedEvent() {
        JIPipeProject project = newProject();
        UUID compartmentUUID = compartmentUUID(project);
        String compartmentKey = compartmentUUID.toString();
        JIPipeGraphNode nodeA = addNode(project, compartmentUUID, MOVABLE_NODE_ID, 5, 5);
        JIPipeGraphNode nodeB = addNode(project, compartmentUUID, MOVABLE_NODE_ID, 20, 5);
        connect(project, nodeA, nodeB, compartmentKey, 12, 3);
        AutomationContext ctx = createContext(project);
        AtomicInteger canvasChanges = subscribeCanvasChanges(project);
        AtomicInteger automationChanges = subscribeAutomationChanges(ctx);

        JIPipeAutomationAPI.expandCanvas(ctx, compartmentKey, "left", 2);

        assertEquals(1, canvasChanges.get(),
                "exactly one canvas graph-changed event after the whole shift");
        assertEquals(1, automationChanges.get(), "exactly one automation staleness event");
    }

    /**
     * The expand invalidates the compartment's tested spots in the placement ledger. The
     * ledger is pre-created with an event bus the context never publishes to, so the only
     * path that can stale the entry is the direct invalidateCompartment call. A different
     * compartment's entries survive the compartment-scoped invalidation.
     */
    @Test
    void expandInvalidatesTheLedger() {
        JIPipeProject project = newProject();
        UUID compartmentUUID = compartmentUUID(project);
        String compartmentKey = compartmentUUID.toString();
        addNode(project, compartmentUUID, MOVABLE_NODE_ID, 5, 5);
        PlacementLedgers.PlacementValidationLedger ledger =
                PlacementLedgers.forProject(LEDGER_PROJECT_ID, new InstrumentationEventBus());
        AutomationContext ctx = createContext(project, LEDGER_PROJECT_ID);
        ledger.markTested(compartmentKey, MOVABLE_NODE_ID, 5, 5);
        assertTrue(ledger.isFresh(compartmentKey, MOVABLE_NODE_ID, 5, 5), "precondition: the spot is tested");

        JIPipeAutomationAPI.expandCanvas(ctx, compartmentKey, "left", 2);

        assertFalse(ledger.isFresh(compartmentKey, MOVABLE_NODE_ID, 5, 5),
                "the expand must invalidate the compartment's tested spots");

        // The invalidation is compartment-scoped: another compartment's entries survive
        JIPipeProjectCompartment other = project.addCompartment("Other");
        ledger.markTested(other.getProjectCompartmentUUID().toString(), MOVABLE_NODE_ID, 1, 1);
        JIPipeAutomationAPI.expandCanvas(ctx, compartmentKey, "top", 1);
        assertTrue(ledger.isFresh(other.getProjectCompartmentUUID().toString(), MOVABLE_NODE_ID, 1, 1),
                "only the expanded compartment's entries go stale");
    }

    /**
     * crop normalizes the compartment's stored locations to the one-cell margin: the
     * top-leftmost content (minimum over the node and note locations) lands at (1, 1),
     * everything (control points included) shifts by the same delta, the response reports
     * it, exactly one canvas event and one automation event fire, and the compartment's
     * tested spots go stale. The control point left of every node follows the shift but is
     * not part of the minimum (the crop() math: the minimum is over the node locations).
     */
    @Test
    void cropNormalizesToTheOneCellMarginAndReportsDelta() {
        JIPipeProject project = newProject();
        UUID compartmentUUID = compartmentUUID(project);
        String compartmentKey = compartmentUUID.toString();
        JIPipeGraphNode nodeA = addNode(project, compartmentUUID, MOVABLE_NODE_ID, 5, 5);
        JIPipeGraphNode nodeB = addNode(project, compartmentUUID, MOVABLE_NODE_ID, 20, 3);
        JIPipeGraphNode note = addNode(project, compartmentUUID, COMMENT_NODE_ID, 7, 9);
        JIPipeGraphEdge edge = connect(project, nodeA, nodeB, compartmentKey, 2, 2);
        AutomationContext ctx = createContext(project, LEDGER_PROJECT_ID);
        PlacementLedgers.PlacementValidationLedger ledger =
                PlacementLedgers.forProject(LEDGER_PROJECT_ID, new InstrumentationEventBus());
        ledger.markTested(compartmentKey, MOVABLE_NODE_ID, 5, 5);
        AtomicInteger canvasChanges = subscribeCanvasChanges(project);
        AtomicInteger automationChanges = subscribeAutomationChanges(ctx);

        ObjectNode params = mapper.createObjectNode();
        params.put("compartment", compartmentKey);
        ObjectNode response = (ObjectNode) new CanvasOperations.CropCanvas().execute(ctx, params);

        // The minimum over the stored node/note locations is (5, 3): the shift moves it
        // to the one-cell margin (1, 1)
        assertEquals(-4, response.path("delta").path("dx").asInt());
        assertEquals(-2, response.path("delta").path("dy").asInt());
        assertEquals(new Point(1, 3), nodeA.getNodeUILocationWithin(compartmentKey));
        assertEquals(new Point(16, 1), nodeB.getNodeUILocationWithin(compartmentKey));
        assertEquals(new Point(3, 7), note.getNodeUILocationWithin(compartmentKey));
        assertEquals(new Point(-2, 0), edge.getControlPoints(compartmentKey).get(0).toPoint(),
                "the control point follows the same shift");
        assertEquals(1, canvasChanges.get(), "exactly one canvas graph-changed event after the whole shift");
        assertEquals(1, automationChanges.get(), "exactly one automation staleness event");
        assertFalse(ledger.isFresh(compartmentKey, MOVABLE_NODE_ID, 5, 5),
                "crop must invalidate the compartment's tested spots");
    }

    /**
     * crop preserves the modified flag (the crop() semantics): the coordinates normalize,
     * but the crop is a coordinate normalization, not a content change, so no
     * markProjectModified call happens.
     */
    @Test
    void cropPreservesTheModifiedFlag() {
        StubViewAccess access = new StubViewAccess();
        PlacementViews.set(access);
        JIPipeProject project = newProject();
        UUID compartmentUUID = compartmentUUID(project);
        String compartmentKey = compartmentUUID.toString();
        JIPipeGraphNode node = addNode(project, compartmentUUID, MOVABLE_NODE_ID, 5, 5);
        AutomationContext ctx = createContext(project);

        ObjectNode response = JIPipeAutomationAPI.cropCanvas(ctx, compartmentKey);

        assertEquals(-4, response.path("delta").path("dx").asInt());
        assertEquals(-4, response.path("delta").path("dy").asInt());
        assertEquals(new Point(1, 1), node.getNodeUILocationWithin(compartmentKey),
                "the normalization still happens");
        assertTrue(access.modifiedCompartments.isEmpty(),
                "crop must preserve the modified flag: no markProjectModified call");
    }

    /**
     * Zero cells, negative cells, and an unknown side are refused (thrown) before
     * anything moves or any event fires.
     */
    @Test
    void negativeCellsOrUnknownSideThrow() {
        JIPipeProject project = newProject();
        UUID compartmentUUID = compartmentUUID(project);
        String compartmentKey = compartmentUUID.toString();
        JIPipeGraphNode node = addNode(project, compartmentUUID, MOVABLE_NODE_ID, 5, 5);
        AutomationContext ctx = createContext(project);
        AtomicInteger canvasChanges = subscribeCanvasChanges(project);

        IllegalArgumentException zeroCells = assertThrows(IllegalArgumentException.class,
                () -> JIPipeAutomationAPI.expandCanvas(ctx, compartmentKey, "left", 0));
        assertTrue(zeroCells.getMessage().contains("cells"),
                "the refusal must name the cells parameter: " + zeroCells.getMessage());
        assertThrows(IllegalArgumentException.class,
                () -> JIPipeAutomationAPI.expandCanvas(ctx, compartmentKey, "top", -3));
        IllegalArgumentException unknownSide = assertThrows(IllegalArgumentException.class,
                () -> JIPipeAutomationAPI.expandCanvas(ctx, compartmentKey, "right", 2));
        assertTrue(unknownSide.getMessage().contains("right"),
                "the refusal must name the side: " + unknownSide.getMessage());
        assertThrows(IllegalArgumentException.class,
                () -> JIPipeAutomationAPI.expandCanvas(ctx, compartmentKey, null, 2));
        // The operation dispatch carries the same refusal for a zero cells value
        ObjectNode params = mapper.createObjectNode();
        params.put("compartment", compartmentKey);
        params.put("side", "left");
        params.put("cells", 0);
        assertThrows(IllegalArgumentException.class,
                () -> new CanvasOperations.ExpandCanvas().execute(ctx, params));

        assertEquals(new Point(5, 5), node.getNodeUILocationWithin(compartmentKey),
                "a refused expand must not move anything");
        assertEquals(0, canvasChanges.get(), "a refused expand must not emit a graph event");
    }

    /**
     * An expand on an empty compartment still reports the requested delta (nothing moved,
     * but the agent's coordinate bookkeeping shifts: convert your cached coordinates
     * anyway), moves nothing, emits no event, and marks nothing modified.
     */
    @Test
    void expandEmptyCompartmentReturnsTheRequestedDeltaWithoutEvents() {
        StubViewAccess access = new StubViewAccess();
        PlacementViews.set(access);
        JIPipeProject project = newProject();
        JIPipeProjectCompartment empty = project.addCompartment("Empty");
        String emptyKey = empty.getProjectCompartmentUUID().toString();
        AutomationContext ctx = createContext(project);
        AtomicInteger canvasChanges = subscribeCanvasChanges(project);
        AtomicInteger automationChanges = subscribeAutomationChanges(ctx);

        ObjectNode response = JIPipeAutomationAPI.expandCanvas(ctx, emptyKey, "both", 5);

        assertEquals(5, response.path("delta").path("dx").asInt(),
                "the empty compartment's expand still reports the requested delta");
        assertEquals(5, response.path("delta").path("dy").asInt());
        assertEquals(0, canvasChanges.get(), "nothing changed: no canvas event");
        assertEquals(0, automationChanges.get(), "nothing changed: no automation event");
        assertTrue(access.modifiedCompartments.isEmpty(), "nothing moved: no modified mark");
    }

    /**
     * A crop of an empty compartment is a full no-op: delta {0, 0}, no events, and the
     * tested spots stay fresh (nothing changed).
     */
    @Test
    void cropEmptyCompartmentReturnsZeroDeltaWithoutEvents() {
        JIPipeProject project = newProject();
        JIPipeProjectCompartment empty = project.addCompartment("Empty");
        String emptyKey = empty.getProjectCompartmentUUID().toString();
        AutomationContext ctx = createContext(project, LEDGER_PROJECT_ID);
        PlacementLedgers.PlacementValidationLedger ledger =
                PlacementLedgers.forProject(LEDGER_PROJECT_ID, new InstrumentationEventBus());
        ledger.markTested(emptyKey, MOVABLE_NODE_ID, 2, 2);
        AtomicInteger canvasChanges = subscribeCanvasChanges(project);
        AtomicInteger automationChanges = subscribeAutomationChanges(ctx);

        ObjectNode response = JIPipeAutomationAPI.cropCanvas(ctx, emptyKey);

        assertEquals(0, response.path("delta").path("dx").asInt(), "an empty compartment's crop is a no-op");
        assertEquals(0, response.path("delta").path("dy").asInt());
        assertEquals(0, canvasChanges.get(), "nothing changed: no canvas event");
        assertEquals(0, automationChanges.get(), "nothing changed: no automation event");
        assertTrue(ledger.isFresh(emptyKey, MOVABLE_NODE_ID, 2, 2),
                "nothing changed: the tested spots stay fresh");
    }

    /**
     * Both operations are registered with the Modify category and are not read-only.
     */
    @Test
    void smoke_canvasOperationsAreRegistered() {
        AutomationOperation expand = JIPipe.getAutomation().getOperationRegistry().get("expand_canvas");
        assertNotNull(expand, "expand_canvas must be registered");
        assertEquals(AutomationOperationCategory.Modify, expand.getCategory());
        assertFalse(expand.isReadOnly());
        AutomationOperation crop = JIPipe.getAutomation().getOperationRegistry().get("crop_canvas");
        assertNotNull(crop, "crop_canvas must be registered");
        assertEquals(AutomationOperationCategory.Modify, crop.getCategory());
        assertFalse(crop.isReadOnly());
    }
}
