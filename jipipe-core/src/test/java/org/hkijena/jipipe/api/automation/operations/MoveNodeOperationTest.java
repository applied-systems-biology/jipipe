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
import org.hkijena.jipipe.api.automation.events.GraphChangedEvent;
import org.hkijena.jipipe.api.automation.placement.GridPos;
import org.hkijena.jipipe.api.automation.placement.GridRect;
import org.hkijena.jipipe.api.automation.placement.NodeFootprintCache;
import org.hkijena.jipipe.api.automation.placement.PlacementOutline;
import org.hkijena.jipipe.api.automation.placement.PlacementRender;
import org.hkijena.jipipe.api.automation.placement.PlacementViewAccess;
import org.hkijena.jipipe.api.automation.placement.PlacementViews;
import org.hkijena.jipipe.api.data.JIPipeData;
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
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.awt.Point;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Tests the move_node rewrite into the tested placement protocol: the tester
 * (commit omitted or false) moves NOTHING and returns the verdict at the
 * requested position, the node's current position, a free-spot suggestion,
 * and (with a registered view access) the placement capture whose outlines
 * carry the proposed rect AND the node's current rect; the commit moves the
 * node only at a ledger-fresh tested spot (the ledger target is the node
 * id), re-validates immediately before the write, consumes the ledger entry,
 * marks the project modified, emits exactly ONE canvas graph-changed event
 * after the write (the a2bd56ab3b contract: the canvas applies stored
 * positions only in its graph-changed handler), and publishes the
 * graph-changed invalidation; the legacy flat integer x/y keep the old
 * unvalidated move for one release cycle and are marked deprecated; the
 * moved node does not block itself (its current rect is vacated by the
 * move); the zoom gate refuses both phases while an open view is not at
 * 100 percent. Headless: the view access is a stub registered via the
 * {@link PlacementViews} seam (PlaceNodeOperationTest pattern), the node
 * type is registered when absent (PlacementValidatorTest pattern), the
 * graph is built directly (ModificationOperationsTest pattern).
 */
public class MoveNodeOperationTest {

    private static final String MOVABLE_NODE_ID = "test-move-node-movable-node";
    private static final JIPipeMutableDependency TEST_DEPENDENCY =
            new JIPipeMutableDependency("move-node-operation-test", "1.0.0", "move-node-operation-test");
    private static final ObjectMapper mapper = new ObjectMapper();

    private static boolean registeredMovableNodeHere;

    private final List<Path> writtenCaptures = new ArrayList<>();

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
        // The jipipe-core test JVM loads only the core plugins: register the
        // test node (the class lives in jipipe-core) when absent, following
        // PlacementValidatorTest. Where another test class registered it, its
        // registration is kept.
        registeredMovableNodeHere = registerIfAbsent(MOVABLE_NODE_ID, MovableFootprintNode.class);
    }

    @AfterAll
    static void cleanup() {
        if (registeredMovableNodeHere) {
            JIPipe.getNodes().unregister(MOVABLE_NODE_ID);
            registeredMovableNodeHere = false;
        }
    }

    @AfterEach
    void clearViewAccessAndDeleteCaptures() {
        // The seam is a global holder: never leak a stub into other tests
        PlacementViews.clear();
        for (Path path : writtenCaptures) {
            try {
                Files.deleteIfExists(path);
            } catch (Exception e) {
                // Best effort: the capture files are temp directory artifacts
            }
        }
        writtenCaptures.clear();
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
        project.addCompartment("Placement");
        return project;
    }

    private static UUID compartmentUUID(JIPipeProject project) {
        return project.getCompartments().values().iterator().next().getProjectCompartmentUUID();
    }

    private static AutomationContext createContext(JIPipeProject project) {
        InstrumentationEventBus eventBus = new InstrumentationEventBus();
        InstrumentationJobManager jobManager = new InstrumentationJobManager(eventBus, "test");
        return new AutomationContext(project, "test", new JIPipeProgressInfo(), eventBus, jobManager);
    }

    private static ObjectNode xyPosition(int x, int y) {
        ObjectNode position = mapper.createObjectNode();
        position.put("x", x);
        position.put("y", y);
        return position;
    }

    private static ObjectNode nearPosition(String near, String side) {
        ObjectNode position = mapper.createObjectNode();
        position.put("near", near);
        if (side != null) {
            position.put("side", side);
        }
        return position;
    }

    private static ObjectNode relocate(AutomationContext ctx, String nodeId, JsonNode position,
                                       boolean commit, boolean capture) {
        return (ObjectNode) JIPipeAutomationAPI.relocateNode(ctx, nodeId, position, commit, capture);
    }

    private static JIPipeGraphNode addMovableNode(JIPipeProject project, UUID compartmentUUID, int x, int y) {
        JIPipeGraphNode node = JIPipe.createNode(MOVABLE_NODE_ID);
        project.getGraph().insertNode(node, compartmentUUID);
        node.setNodeUILocationWithin(compartmentUUID, new Point(x, y));
        return node;
    }

    private static int movableFootprintWidth() {
        return new NodeFootprintCache().footprintOf(JIPipe.getNodes().getInfoById(MOVABLE_NODE_ID)).width;
    }

    /**
     * A stub access with the fixed zoom for every compartment (null = no
     * open view), a fixed small render for captures, a record of the
     * outlines every render was given, and a record of the
     * markProjectModified calls. Headless: no Swing, no canvas.
     */
    private static final class StubViewAccess implements PlacementViewAccess {

        private final Double zoom;
        private final PlacementRender render = new PlacementRender(
                new BufferedImage(12, 10, BufferedImage.TYPE_INT_RGB), new GridPos(0, 0), 1.0);
        private final List<String> modifiedCompartments = new ArrayList<>();
        private final List<List<PlacementOutline>> renderedOutlines = new ArrayList<>();

        private StubViewAccess(Double zoom) {
            this.zoom = zoom;
        }

        @Override
        public Double compartmentZoom(String compartmentKey) {
            return zoom;
        }

        @Override
        public PlacementRender renderPlacementRegion(String compartmentKey, GridRect region,
                                                     List<PlacementOutline> outlines) {
            renderedOutlines.add(outlines);
            return render;
        }

        @Override
        public void markProjectModified(String compartmentKey) {
            modifiedCompartments.add(compartmentKey);
        }
    }

    /**
     * The tester (the operation default: commit omitted) returns the free
     * verdict at the requested position, the footprint of the moved node's
     * type, the node's current stored position, the content-edge suggestion,
     * and the capture (the default capture flag), and moves NOTHING.
     */
    @Test
    void testerDoesNotMove() {
        StubViewAccess access = new StubViewAccess(1.0);
        PlacementViews.set(access);
        JIPipeProject project = newProject();
        UUID compartmentUUID = compartmentUUID(project);
        JIPipeGraphNode node = addMovableNode(project, compartmentUUID, 0, 0);
        String nodeId = project.getGraph().getAliasIdOf(node);
        AutomationContext ctx = createContext(project);

        ObjectNode params = mapper.createObjectNode();
        params.put("node", nodeId);
        ObjectNode position = params.putObject("position");
        position.put("x", 20);
        position.put("y", 20);
        // capture omitted: the default true must attach the capture
        ObjectNode response = (ObjectNode) new ModificationOperations.MoveNode().execute(ctx, params);

        assertEquals("free", response.path("status").asText());
        assertEquals(20, response.path("position").path("requested").path("x").asInt());
        assertEquals(20, response.path("position").path("requested").path("y").asInt());
        assertEquals(20, response.path("position").path("final").path("x").asInt());
        assertEquals(20, response.path("position").path("final").path("y").asInt());
        assertFalse(response.path("position").path("rounded").asBoolean(),
                "a whole-cell move position is never rounded");
        assertEquals(movableFootprintWidth(), response.path("footprint").path("width").asInt());
        assertEquals(NodeFootprintCache.FOOTPRINT_GRID_HEIGHT, response.path("footprint").path("height").asInt());
        assertEquals(0, response.path("current").path("x").asInt(),
                "the response carries the node's current stored position");
        assertEquals(0, response.path("current").path("y").asInt());
        assertFalse(response.path("suggestion").path("reason").asText().isBlank(),
                "the suggestion must carry a reason");
        assertFalse(response.has("placed"), "the tester must not report a placement");
        assertTrue(response.path("capture").path("uri").asText().contains("placement-capture"),
                "the tester response must carry the capture file path, got: " + response.path("capture"));
        assertEquals(25, response.path("capture").path("cell_px").asInt());
        writtenCaptures.add(Path.of(response.path("capture").path("uri").asText()));
        assertEquals(new Point(0, 0), node.getNodeUILocationWithin(compartmentUUID.toString()),
                "the tester phase must not move the node");
    }

    /**
     * A commit without a prior tester call for the spot is refused with the
     * validate-first message and moves nothing.
     */
    @Test
    void commitRequiresTest() {
        JIPipeProject project = newProject();
        UUID compartmentUUID = compartmentUUID(project);
        JIPipeGraphNode node = addMovableNode(project, compartmentUUID, 0, 0);
        AutomationContext ctx = createContext(project);

        IllegalArgumentException exception = assertThrows(IllegalArgumentException.class,
                () -> relocate(ctx, project.getGraph().getAliasIdOf(node), xyPosition(20, 20), true, false));
        assertTrue(exception.getMessage().contains("validate the position first"),
                "the refusal must tell the agent to test first: " + exception.getMessage());
        assertEquals(new Point(0, 0), node.getNodeUILocationWithin(compartmentUUID.toString()),
                "the refused commit must not move the node");
    }

    /**
     * The tested spot commits: the node is moved to the tested position (via
     * the operation, so the commit flag dispatch is pinned), the response
     * reports placed with the moved node's id and the pre-move current
     * position, the project is marked modified through the view access, the
     * tester phase emits no canvas event, and the commit emits exactly ONE
     * canvas graph-changed event plus the automation invalidation event.
     */
    @Test
    void testThenCommitMoves() {
        StubViewAccess access = new StubViewAccess(1.0);
        PlacementViews.set(access);
        JIPipeProject project = newProject();
        UUID compartmentUUID = compartmentUUID(project);
        JIPipeGraphNode node = addMovableNode(project, compartmentUUID, 0, 0);
        String nodeId = project.getGraph().getAliasIdOf(node);
        AutomationContext ctx = createContext(project);
        AtomicInteger canvasChanges = new AtomicInteger();
        // A strong subscription: a weak listener can be garbage collected
        // while the tester phase allocates (footprint measurement), which
        // would make the event count order-dependent
        project.getGraph().getGraphChangedEventEmitter().subscribe(
                event -> canvasChanges.incrementAndGet());
        AtomicInteger automationChanges = new AtomicInteger();
        ctx.getEventBus().subscribe(GraphChangedEvent.class, event -> automationChanges.incrementAndGet());

        ObjectNode testerParams = mapper.createObjectNode();
        testerParams.put("node", nodeId);
        ObjectNode position = testerParams.putObject("position");
        position.put("x", 30);
        position.put("y", 30);
        ObjectNode testerResponse = (ObjectNode) new ModificationOperations.MoveNode().execute(ctx, testerParams);
        assertEquals("free", testerResponse.path("status").asText());
        assertFalse(testerResponse.has("placed"));
        assertEquals(0, canvasChanges.get(), "the tester phase must not emit a canvas graph change event");
        assertEquals(0, automationChanges.get(), "the tester phase must not publish the invalidation event");

        ObjectNode commitParams = testerParams.deepCopy();
        commitParams.put("commit", true);
        ObjectNode commitResponse = (ObjectNode) new ModificationOperations.MoveNode().execute(ctx, commitParams);

        assertTrue(commitResponse.path("placed").asBoolean(), "the commit response must report placed");
        assertEquals(nodeId, commitResponse.path("nodeId").asText(),
                "the commit response must carry the moved node's id");
        assertEquals(30, commitResponse.path("position").path("final").path("x").asInt());
        assertEquals(30, commitResponse.path("position").path("final").path("y").asInt());
        assertEquals(0, commitResponse.path("current").path("x").asInt(),
                "current reports the pre-move stored position");
        assertEquals(0, commitResponse.path("current").path("y").asInt());
        assertFalse(commitResponse.path("suggestion").path("reason").asText().isBlank(),
                "the commit response carries the next free-spot suggestion");
        assertEquals(new Point(30, 30), node.getNodeUILocationWithin(compartmentUUID.toString()),
                "the node must be moved to the tested position");
        assertTrue(access.modifiedCompartments.contains(compartmentUUID.toString()),
                "the commit must mark the project modified through the view access");
        assertEquals(1, canvasChanges.get(),
                "the commit must emit exactly one canvas graph change event so open canvases refresh");
        assertEquals(1, automationChanges.get(),
                "the commit must publish exactly one automation invalidation event");
    }

    /**
     * The move capture carries BOTH outlines: the proposed rect at the tested
     * spot and the node's current rect (always included for moves). When the
     * tested spot equals the current position, the current outline is
     * omitted: the capture of a move-in-place is a single proposed outline.
     */
    @Test
    void captureCarriesCurrentOutlineRect() {
        StubViewAccess access = new StubViewAccess(1.0);
        PlacementViews.set(access);
        JIPipeProject project = newProject();
        UUID compartmentUUID = compartmentUUID(project);
        JIPipeGraphNode node = addMovableNode(project, compartmentUUID, 0, 0);
        String nodeId = project.getGraph().getAliasIdOf(node);
        AutomationContext ctx = createContext(project);
        int width = movableFootprintWidth();

        ObjectNode response = relocate(ctx, nodeId, xyPosition(30, 30), false, true);

        assertEquals("free", response.path("status").asText());
        writtenCaptures.add(Path.of(response.path("capture").path("uri").asText()));
        assertEquals(1, access.renderedOutlines.size(), "the capture render got exactly one outline list");
        List<PlacementOutline> outlines = access.renderedOutlines.get(0);
        assertEquals(2, outlines.size(), "a move capture carries the proposed and the current outline: " + outlines);
        assertTrue(outlines.contains(new PlacementOutline(
                        new GridRect(30, 30, width, NodeFootprintCache.FOOTPRINT_GRID_HEIGHT), "proposed")),
                "the proposed outline is the tested rect: " + outlines);
        assertTrue(outlines.contains(new PlacementOutline(
                        new GridRect(0, 0, width, NodeFootprintCache.FOOTPRINT_GRID_HEIGHT), "current")),
                "the current outline is the node's current rect: " + outlines);

        // Moving the node to its own position: the tested spot equals the
        // current rect, so the capture carries the proposed outline only
        ObjectNode inPlace = relocate(ctx, nodeId, xyPosition(0, 0), false, true);
        assertEquals("free", inPlace.path("status").asText());
        writtenCaptures.add(Path.of(inPlace.path("capture").path("uri").asText()));
        List<PlacementOutline> inPlaceOutlines = access.renderedOutlines.get(1);
        assertEquals(1, inPlaceOutlines.size(),
                "the current outline is omitted when the tested spot equals the current position: " + inPlaceOutlines);
        assertEquals("proposed", inPlaceOutlines.get(0).kind());
    }

    /**
     * The legacy flat integer x/y keep the old unvalidated move for one
     * release cycle: the old response shape plus the deprecated marker, the
     * node moved to the flat coordinates even with a zoomed-out view (the
     * legacy path runs no gate and no validation), and no modified mark.
     */
    @Test
    void legacyAliasDeprecated() {
        StubViewAccess access = new StubViewAccess(0.5);
        PlacementViews.set(access);
        JIPipeProject project = newProject();
        UUID compartmentUUID = compartmentUUID(project);
        JIPipeGraphNode node = addMovableNode(project, compartmentUUID, 0, 0);
        String nodeId = project.getGraph().getAliasIdOf(node);
        AutomationContext ctx = createContext(project);

        ObjectNode params = mapper.createObjectNode();
        params.put("node", nodeId);
        params.put("x", 5);
        params.put("y", 7);
        ObjectNode response = (ObjectNode) new ModificationOperations.MoveNode().execute(ctx, params);

        assertTrue(response.path("deprecated").asBoolean(), "the legacy response must be marked deprecated");
        assertEquals(nodeId, response.path("node").asText(), "the legacy response keeps its old shape");
        assertEquals(5, response.path("x").asInt());
        assertEquals(7, response.path("y").asInt());
        assertFalse(response.has("status"), "the legacy response keeps its old shape");
        assertEquals(new Point(5, 7), node.getNodeUILocationWithin(compartmentUUID.toString()),
                "the legacy path writes the flat coordinates even with a zoomed-out view");
        assertTrue(access.modifiedCompartments.isEmpty(),
                "the legacy path keeps the old behavior: no modified mark");
    }

    /**
     * Negative requested coordinates are hard-rejected with the expand
     * canvas hint: never clipped, never auto-expanded, nothing moved.
     */
    @Test
    void negativeRejected() {
        JIPipeProject project = newProject();
        UUID compartmentUUID = compartmentUUID(project);
        JIPipeGraphNode node = addMovableNode(project, compartmentUUID, 0, 0);
        AutomationContext ctx = createContext(project);

        IllegalArgumentException negativeX = assertThrows(IllegalArgumentException.class,
                () -> relocate(ctx, project.getGraph().getAliasIdOf(node), xyPosition(-3, 0), false, false));
        assertTrue(negativeX.getMessage().contains("expand_canvas"),
                "the refusal must tell the agent how to make room: " + negativeX.getMessage());
        IllegalArgumentException negativeY = assertThrows(IllegalArgumentException.class,
                () -> relocate(ctx, project.getGraph().getAliasIdOf(node), xyPosition(0, -1), false, false));
        assertTrue(negativeY.getMessage().contains("expand_canvas"));
        assertEquals(new Point(0, 0), node.getNodeUILocationWithin(compartmentUUID.toString()),
                "a refused move must not move anything");
    }

    /**
     * The zoom gate refuses the move while the compartment's open view is
     * not at 100 percent: the error carries the current zoom and the zoom
     * fire-action instruction, nothing moves, and the gated tester marks no
     * ledger entry (a commit afterwards is still refused).
     */
    @Test
    void zoomGateRefuses() {
        StubViewAccess access = new StubViewAccess(0.5);
        PlacementViews.set(access);
        JIPipeProject project = newProject();
        UUID compartmentUUID = compartmentUUID(project);
        JIPipeGraphNode node = addMovableNode(project, compartmentUUID, 0, 0);
        String nodeId = project.getGraph().getAliasIdOf(node);
        AutomationContext ctx = createContext(project);

        IllegalArgumentException exception = assertThrows(IllegalArgumentException.class,
                () -> relocate(ctx, nodeId, xyPosition(1, 1), false, false));
        String message = exception.getMessage();
        assertTrue(message.contains("current_zoom"), "the refusal must carry the zoom: " + message);
        assertTrue(message.contains("zoom-reset"),
                "the refusal must instruct the zoom fire action: " + message);
        assertTrue(message.contains("100"), "the refusal must name the target zoom: " + message);
        assertEquals(new Point(0, 0), node.getNodeUILocationWithin(compartmentUUID.toString()));

        // The gated tester marked no ledger entry: with the view access
        // removed, the commit at the same spot is refused as untested
        PlacementViews.clear();
        IllegalArgumentException commitException = assertThrows(IllegalArgumentException.class,
                () -> relocate(ctx, nodeId, xyPosition(1, 1), true, false));
        assertTrue(commitException.getMessage().contains("validate the position first"),
                "the gated tester must not have marked the spot tested: " + commitException.getMessage());
    }

    /**
     * A colliding tester call returns status collides with the occupant
     * list: the neighbor's alias id and its exact occupied rect (the
     * footprint expanded by the hard border).
     */
    @Test
    void collidesReturnsOccupants() {
        JIPipeProject project = newProject();
        UUID compartmentUUID = compartmentUUID(project);
        JIPipeGraphNode mover = addMovableNode(project, compartmentUUID, 0, 0);
        JIPipeGraphNode neighbor = addMovableNode(project, compartmentUUID, 40, 0);
        AutomationContext ctx = createContext(project);

        ObjectNode response = relocate(ctx, project.getGraph().getAliasIdOf(mover),
                xyPosition(40, 0), false, false);

        assertEquals("collides", response.path("status").asText());
        JsonNode occupants = response.path("occupants");
        assertTrue(occupants.isArray() && occupants.size() == 1,
                "exactly the neighbor must block, got: " + occupants);
        assertEquals(project.getGraph().getAliasIdOf(neighbor), occupants.get(0).path("nodeId").asText(),
                "the occupant id must be the graph's alias id");
        int width = movableFootprintWidth();
        assertEquals(new GridRect(40, 0, width, NodeFootprintCache.FOOTPRINT_GRID_HEIGHT).expandedBy(1),
                new GridRect(occupants.get(0).path("rect").path("x").asInt(),
                        occupants.get(0).path("rect").path("y").asInt(),
                        occupants.get(0).path("rect").path("width").asInt(),
                        occupants.get(0).path("rect").path("height").asInt()),
                "the occupant rect must be the footprint expanded by the border");
        assertEquals(new Point(0, 0), mover.getNodeUILocationWithin(compartmentUUID.toString()),
                "the tester phase must not move anything");
    }

    /**
     * The moved node does not block itself: its current rect is vacated by
     * the move, so a move that only overlaps the node's own present
     * footprint is free, the occupant list never names the node itself, and
     * the commit-time re-validation (the node is still at its old position)
     * applies the same rule.
     */
    @Test
    void selfOverlapMoveIsFree() {
        JIPipeProject project = newProject();
        UUID compartmentUUID = compartmentUUID(project);
        JIPipeGraphNode node = addMovableNode(project, compartmentUUID, 0, 0);
        String nodeId = project.getGraph().getAliasIdOf(node);
        AutomationContext ctx = createContext(project);

        // (1, 0) overlaps the node's own current rect
        ObjectNode response = relocate(ctx, nodeId, xyPosition(1, 0), false, false);

        assertEquals("free", response.path("status").asText(),
                "the node must not be its own occupant: " + response);
        assertFalse(response.has("occupants"), "the occupant list must not name the moved node itself");

        // The spot commits: the commit-time re-validation also ignores the
        // node's own rect (the node is still at (0, 0) when it runs)
        ObjectNode commitResponse = relocate(ctx, nodeId, xyPosition(1, 0), true, false);
        assertTrue(commitResponse.path("placed").asBoolean(), "the self-overlapping tested move commits");
        assertEquals(new Point(1, 0), node.getNodeUILocationWithin(compartmentUUID.toString()));
    }

    /**
     * The near / side position resolves through the suggester: the requested
     * and final position are the suggester's spot for the requested side,
     * the suggestion names the anchor node, and an unknown side value falls
     * back to the default walk order.
     */
    @Test
    void nearSideResolvesThroughTheSuggester() {
        JIPipeProject project = newProject();
        UUID compartmentUUID = compartmentUUID(project);
        JIPipeGraphNode anchor = addMovableNode(project, compartmentUUID, 0, 0);
        String anchorId = project.getGraph().getAliasIdOf(anchor);
        JIPipeGraphNode mover = addMovableNode(project, compartmentUUID, 40, 40);
        String moverId = project.getGraph().getAliasIdOf(mover);
        AutomationContext ctx = createContext(project);

        ObjectNode response = relocate(ctx, moverId, nearPosition(anchorId, "right"), false, false);

        assertEquals("free", response.path("status").asText());
        int expectedX = movableFootprintWidth() + 2;
        assertEquals(expectedX, response.path("position").path("requested").path("x").asInt(),
                "the requested position is the suggester's spot right of the anchor");
        assertEquals(0, response.path("position").path("requested").path("y").asInt());
        assertEquals(expectedX, response.path("position").path("final").path("x").asInt());
        assertEquals(expectedX, response.path("suggestion").path("x").asInt(),
                "the near shape's suggestion is the resolved spot");
        assertTrue(response.path("suggestion").path("reason").asText().contains(anchorId),
                "the suggestion reason must name the anchor, got: " + response.path("suggestion").path("reason").asText());
        assertEquals(new Point(40, 40), mover.getNodeUILocationWithin(compartmentUUID.toString()),
                "the tester phase must not move the node");

        // An unknown side value is ignored: the suggester's default order
        // applies (a lone anchor with no connections: the spot goes below;
        // the anchor sits at (0, 0): 0 + 3 rows + border + 1 clear cell)
        ObjectNode unknownSide = relocate(ctx, moverId, nearPosition(anchorId, "diagonal"), false, false);
        assertEquals(0, unknownSide.path("position").path("final").path("x").asInt());
        assertEquals(5, unknownSide.path("position").path("final").path("y").asInt(),
                "the unknown side falls back to the default walk below the anchor");
    }

    /**
     * The tester refuses a missing node with the moveNode error style: the
     * protocol's error contract throws (never an error payload).
     */
    @Test
    void unknownNodeRefused() {
        JIPipeProject project = newProject();
        AutomationContext ctx = createContext(project);

        IllegalArgumentException exception = assertThrows(IllegalArgumentException.class,
                () -> relocate(ctx, "missing", xyPosition(1, 1), false, false));
        assertTrue(exception.getMessage().contains("Node not found: missing"),
                "the tester must refuse a missing node: " + exception.getMessage());
    }
}
