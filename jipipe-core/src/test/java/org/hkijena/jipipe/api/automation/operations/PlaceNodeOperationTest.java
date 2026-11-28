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
import org.hkijena.jipipe.api.nodes.annotation.JIPipeGraphCanvasNote;
import org.hkijena.jipipe.api.nodes.infos.JIPipeJavaNodeInfo;
import org.hkijena.jipipe.api.nodes.iterationstep.JIPipeIterationContext;
import org.hkijena.jipipe.api.nodes.iterationstep.JIPipeSingleIterationStep;
import org.hkijena.jipipe.api.project.JIPipeProject;
import org.hkijena.jipipe.plugins.canvasnotes.nodes.TextBoxGraphCanvasNote;
import org.hkijena.jipipe.plugins.core.nodes.JIPipeCommentNode;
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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests the add_node rewrite into the tested placement protocol: the tester
 * (commit omitted or false) creates NOTHING and returns the verdict at the
 * requested position plus a free-spot suggestion and (with a registered view
 * access) the placement capture; the commit writes only at a ledger-fresh
 * tested spot, re-validates immediately before the write, consumes the
 * ledger entry, marks the project modified, wires the optional
 * connect-from / connect-to connections after the write, and publishes the
 * graph-changed invalidation; the legacy flat integer x/y keep the old
 * unvalidated path for one release cycle and are marked deprecated; the
 * zoom gate refuses both phases while an open view is not at 100 percent.
 * Headless: the view access is a stub registered via the {@link PlacementViews}
 * seam (PlacementGateTest / PlacementCaptureTest pattern), the node type is
 * registered when absent (PlacementValidatorTest pattern), the graph is built
 * directly (ModificationOperationsTest pattern).
 */
public class PlaceNodeOperationTest {

    private static final String NARROW_NODE_ID = "test-placement-narrow-node";
    private static final String COMMENT_NODE_ID = "jipipe:comment";
    private static final String TEXT_BOX_NODE_ID = "graph-annotation-text-box";
    private static final JIPipeMutableDependency TEST_DEPENDENCY =
            new JIPipeMutableDependency("place-node-operation-test", "1.0.0", "place-node-operation-test");
    private static final ObjectMapper mapper = new ObjectMapper();

    private static boolean registeredNarrowNodeHere;
    private static boolean registeredCommentNodeHere;
    private static boolean registeredTextBoxNodeHere;

    private final List<Path> writtenCaptures = new ArrayList<>();

    @AddJIPipeInputSlot(value = JIPipeData.class, name = "abc", create = true)
    @AddJIPipeOutputSlot(value = JIPipeData.class, name = "Out", create = true)
    public static class NarrowFootprintNode extends JIPipeSimpleIteratingAlgorithm {
        public NarrowFootprintNode(JIPipeNodeInfo info) {
            super(info);
        }

        public NarrowFootprintNode(NarrowFootprintNode other) {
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
        registeredNarrowNodeHere = registerIfAbsent(NARROW_NODE_ID, NarrowFootprintNode.class);
        // The jipipe-core test JVM loads only the core plugins: register the
        // note kinds add_node can create (PlacementValidatorTest pattern)
        registeredCommentNodeHere = registerIfAbsent(COMMENT_NODE_ID, JIPipeCommentNode.class);
        registeredTextBoxNodeHere = registerIfAbsent(TEXT_BOX_NODE_ID, TextBoxGraphCanvasNote.class);
    }

    @AfterAll
    static void cleanup() {
        if (registeredNarrowNodeHere) {
            JIPipe.getNodes().unregister(NARROW_NODE_ID);
            registeredNarrowNodeHere = false;
        }
        if (registeredCommentNodeHere) {
            JIPipe.getNodes().unregister(COMMENT_NODE_ID);
            registeredCommentNodeHere = false;
        }
        if (registeredTextBoxNodeHere) {
            JIPipe.getNodes().unregister(TEXT_BOX_NODE_ID);
            registeredTextBoxNodeHere = false;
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

    private static ObjectNode testPlace(AutomationContext ctx, String compartmentKey, JsonNode position,
                                        boolean commit, boolean capture, List<String> connectFrom,
                                        List<String> connectTo) {
        return (ObjectNode) JIPipeAutomationAPI.placeNode(ctx, compartmentKey, NARROW_NODE_ID,
                position, commit, capture, connectFrom, connectTo);
    }

    private static ObjectNode placeOfType(AutomationContext ctx, String compartmentKey, String nodeTypeId,
                                          JsonNode position, boolean commit) {
        return (ObjectNode) JIPipeAutomationAPI.placeNode(ctx, compartmentKey, nodeTypeId,
                position, commit, false, null, null);
    }

    private static JIPipeGraphNode addNarrowNode(JIPipeProject project, UUID compartmentUUID, int x, int y) {
        JIPipeGraphNode node = JIPipe.createNode(NARROW_NODE_ID);
        project.getGraph().insertNode(node, compartmentUUID);
        node.setNodeUILocationWithin(compartmentUUID, new Point(x, y));
        return node;
    }

    private static JIPipeGraphNode addTextBoxNote(JIPipeProject project, UUID compartmentUUID, int x, int y,
                                                  int gridWidth, int gridHeight) {
        JIPipeGraphNode node = JIPipe.createNode(TEXT_BOX_NODE_ID);
        project.getGraph().insertNode(node, compartmentUUID);
        node.setNodeUILocationWithin(compartmentUUID, new Point(x, y));
        JIPipeGraphCanvasNote note = (JIPipeGraphCanvasNote) node;
        note.setGridWidth(gridWidth);
        note.setGridHeight(gridHeight);
        return node;
    }

    private static Set<JIPipeGraphNode> compartmentNodes(JIPipeProject project, UUID compartmentUUID) {
        return project.getGraph().getNodesWithinCompartment(compartmentUUID);
    }

    private static int narrowFootprintWidth() {
        return new NodeFootprintCache().footprintOf(JIPipe.getNodes().getInfoById(NARROW_NODE_ID)).width;
    }

    /**
     * A stub access with the fixed zoom for every compartment (null = no
     * open view), a fixed small render for captures, and a record of the
     * markProjectModified calls. Headless: no Swing, no canvas.
     */
    private static final class StubViewAccess implements PlacementViewAccess {

        private final Double zoom;
        private final PlacementRender render = new PlacementRender(
                new BufferedImage(12, 10, BufferedImage.TYPE_INT_RGB), new GridPos(0, 0), 1.0);
        private final List<String> modifiedCompartments = new ArrayList<>();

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
            return render;
        }

        @Override
        public void markProjectModified(String compartmentKey) {
            modifiedCompartments.add(compartmentKey);
        }
    }

    /**
     * The tester (the operation default: commit omitted) returns the free
     * verdict at the requested position, the footprint, the content-edge
     * suggestion of the empty compartment, and the capture (the default
     * capture flag), and writes NOTHING: the compartment stays empty.
     */
    @Test
    void testerReturnsVerdictSuggestionAndCaptureWithoutWriting() {
        StubViewAccess access = new StubViewAccess(1.0);
        PlacementViews.set(access);
        JIPipeProject project = newProject();
        AutomationContext ctx = createContext(project);
        String compartmentKey = compartmentUUID(project).toString();

        ObjectNode params = mapper.createObjectNode();
        params.put("compartment-id", compartmentKey);
        params.put("node-type-id", NARROW_NODE_ID);
        ObjectNode position = params.putObject("position");
        position.put("x", 1);
        position.put("y", 1);
        // capture omitted: the default true must attach the capture
        ObjectNode response = (ObjectNode) new ModificationOperations.AddNode().execute(ctx, params);

        assertEquals("free", response.path("status").asText());
        assertEquals(1, response.path("position").path("requested").path("x").asInt());
        assertEquals(1, response.path("position").path("requested").path("y").asInt());
        assertEquals(1, response.path("position").path("final").path("x").asInt());
        assertEquals(1, response.path("position").path("final").path("y").asInt());
        assertFalse(response.path("position").path("rounded").asBoolean(),
                "a whole-cell add position is never rounded");
        assertEquals(narrowFootprintWidth(), response.path("footprint").path("width").asInt());
        assertEquals(NodeFootprintCache.FOOTPRINT_GRID_HEIGHT, response.path("footprint").path("height").asInt());
        // The empty compartment's content edge is (1, 1)
        assertEquals(1, response.path("suggestion").path("x").asInt());
        assertEquals(1, response.path("suggestion").path("y").asInt());
        assertFalse(response.path("suggestion").path("reason").asText().isBlank(),
                "the suggestion must carry a reason");
        assertFalse(response.has("placed"), "the tester must not report a placement");
        assertTrue(response.path("capture").path("uri").asText().contains("placement-capture"),
                "the tester response must carry the capture file path, got: " + response.path("capture"));
        assertEquals(25, response.path("capture").path("cell_px").asInt());
        writtenCaptures.add(Path.of(response.path("capture").path("uri").asText()));
        assertTrue(compartmentNodes(project, UUID.fromString(compartmentKey)).isEmpty(),
                "the tester phase must not write the node");
    }

    /**
     * A colliding tester call returns status collides with the occupant
     * list: the neighbor's alias id and its exact occupied rect (the
     * footprint at the stored location).
     */
    @Test
    void collidesReturnsOccupants() {
        JIPipeProject project = newProject();
        UUID compartmentUUID = compartmentUUID(project);
        JIPipeGraphNode neighbor = addNarrowNode(project, compartmentUUID, 0, 0);
        AutomationContext ctx = createContext(project);

        ObjectNode response = testPlace(ctx, compartmentUUID.toString(), xyPosition(1, 1), false, false, null, null);

        assertEquals("collides", response.path("status").asText());
        JsonNode occupants = response.path("occupants");
        assertTrue(occupants.isArray() && occupants.size() == 1,
                "exactly the neighbor must block, got: " + occupants);
        assertEquals(project.getGraph().getAliasIdOf(neighbor), occupants.get(0).path("nodeId").asText(),
                "the occupant id must be the graph's alias id");
        int width = narrowFootprintWidth();
        assertEquals(new GridRect(0, 0, width, NodeFootprintCache.FOOTPRINT_GRID_HEIGHT),
                new GridRect(occupants.get(0).path("rect").path("x").asInt(),
                        occupants.get(0).path("rect").path("y").asInt(),
                        occupants.get(0).path("rect").path("width").asInt(),
                        occupants.get(0).path("rect").path("height").asInt()),
                "the occupant rect must be the footprint at the stored location");
        assertEquals(1, compartmentNodes(project, compartmentUUID).size(),
                "the tester phase must not write anything");
    }

    /**
     * A comment-kind add_node (add_node can create note-kind types: comment
     * nodes and text-box canvas notes) validates like a note: the candidate
     * is blocked only by OTHER notes, so a spot under an algorithm node is
     * free, and a spot overlapping an existing note collides with that note
     * as occupant (the ground placeNote refuses note-on-note overlaps on, so
     * add_node must not write them either).
     */
    @Test
    void addNodeOfCommentKindValidatesLikeANote() {
        JIPipeProject project = newProject();
        UUID compartmentUUID = compartmentUUID(project);
        addNarrowNode(project, compartmentUUID, 0, 0);
        JIPipeGraphNode note = addTextBoxNote(project, compartmentUUID, 60, 20, 4, 3);
        AutomationContext ctx = createContext(project);
        String compartmentKey = compartmentUUID.toString();

        // Under the algorithm node: notes are validated only against other
        // notes (a note may sit under an algorithm node)
        ObjectNode underAlgorithm = placeOfType(ctx, compartmentKey, COMMENT_NODE_ID, xyPosition(1, 1), false);
        assertEquals("free", underAlgorithm.path("status").asText(),
                "a comment-kind add_node under an algorithm node must be free, got: " + underAlgorithm);

        // Overlapping the existing note: the note blocks as occupant (its
        // unexpanded declared rect)
        ObjectNode overlappingNote = placeOfType(ctx, compartmentKey, COMMENT_NODE_ID, xyPosition(61, 21), false);
        assertEquals("collides", overlappingNote.path("status").asText(),
                "a comment-kind add_node on an existing note must collide with it, got: " + overlappingNote);
        JsonNode occupants = overlappingNote.path("occupants");
        assertEquals(1, occupants.size(), "exactly the note must block, got: " + occupants);
        assertEquals(project.getGraph().getAliasIdOf(note), occupants.get(0).path("nodeId").asText(),
                "the occupant must be the existing note");
        assertEquals(new GridRect(60, 20, 4, 3),
                new GridRect(occupants.get(0).path("rect").path("x").asInt(),
                        occupants.get(0).path("rect").path("y").asInt(),
                        occupants.get(0).path("rect").path("width").asInt(),
                        occupants.get(0).path("rect").path("height").asInt()),
                "the note's unexpanded declared rect must be the occupant rect");
        assertEquals(2, compartmentNodes(project, compartmentUUID).size(),
                "the tester phase must not write anything");
    }

    /**
     * Huge requested positions are kept verbatim: requested equals final, no
     * clamping, no rounding. Without a registered view access the tester
     * response carries no capture key (the field is omitted, not null).
     */
    @Test
    void placeNodeKeepsHugeRequestedPositionsVerbatim() {
        JIPipeProject project = newProject();
        AutomationContext ctx = createContext(project);
        String compartmentKey = compartmentUUID(project).toString();

        ObjectNode response = testPlace(ctx, compartmentKey, xyPosition(1720, 2160), false, false, null, null);

        assertEquals("free", response.path("status").asText());
        assertEquals(1720, response.path("position").path("requested").path("x").asInt());
        assertEquals(2160, response.path("position").path("requested").path("y").asInt());
        assertEquals(1720, response.path("position").path("final").path("x").asInt(),
                "huge positions must not be clamped");
        assertEquals(2160, response.path("position").path("final").path("y").asInt(),
                "huge positions must not be clamped");
        assertFalse(response.path("position").path("rounded").asBoolean());
        assertFalse(response.has("capture"),
                "without a registered view access the tester response omits the capture");
    }

    /**
     * Negative requested coordinates are hard-rejected with the expand
     * canvas hint: never clipped, never auto-expanded, nothing written.
     */
    @Test
    void negativeCoordinatesAreRejectedWithExpandHint() {
        JIPipeProject project = newProject();
        AutomationContext ctx = createContext(project);
        UUID compartmentUUID = compartmentUUID(project);

        IllegalArgumentException negativeX = assertThrows(IllegalArgumentException.class,
                () -> testPlace(ctx, compartmentUUID.toString(), xyPosition(-3, 0), false, false, null, null));
        assertTrue(negativeX.getMessage().contains("expand_canvas"),
                "the refusal must tell the agent how to make room: " + negativeX.getMessage());
        IllegalArgumentException negativeY = assertThrows(IllegalArgumentException.class,
                () -> testPlace(ctx, compartmentUUID.toString(), xyPosition(0, -1), false, false, null, null));
        assertTrue(negativeY.getMessage().contains("expand_canvas"));
        assertTrue(compartmentNodes(project, compartmentUUID).isEmpty(),
                "a refused placement must not write anything");
    }

    /**
     * A commit without a prior tester call for the spot is refused with the
     * validate-first message and writes nothing.
     */
    @Test
    void commitWithoutTestIsRefused() {
        JIPipeProject project = newProject();
        AutomationContext ctx = createContext(project);
        UUID compartmentUUID = compartmentUUID(project);

        IllegalArgumentException exception = assertThrows(IllegalArgumentException.class,
                () -> testPlace(ctx, compartmentUUID.toString(), xyPosition(1, 1), true, false, null, null));
        assertTrue(exception.getMessage().contains("validate the position first"),
                "the refusal must tell the agent to test first: " + exception.getMessage());
        assertTrue(compartmentNodes(project, compartmentUUID).isEmpty());
    }

    /**
     * The tested spot commits: the node is created at the tested position
     * (via the operation, so the commit flag dispatch is pinned), the
     * response reports placed with the new node's id, and the project is
     * marked modified through the view access.
     */
    @Test
    void testThenCommitPlacesTheNode() {
        StubViewAccess access = new StubViewAccess(1.0);
        PlacementViews.set(access);
        JIPipeProject project = newProject();
        AutomationContext ctx = createContext(project);
        String compartmentKey = compartmentUUID(project).toString();

        ObjectNode testerParams = mapper.createObjectNode();
        testerParams.put("compartment-id", compartmentKey);
        testerParams.put("node-type-id", NARROW_NODE_ID);
        ObjectNode position = testerParams.putObject("position");
        position.put("x", 2);
        position.put("y", 2);
        ObjectNode testerResponse = (ObjectNode) new ModificationOperations.AddNode().execute(ctx, testerParams);
        assertEquals("free", testerResponse.path("status").asText());
        assertFalse(testerResponse.has("placed"));

        ObjectNode commitParams = testerParams.deepCopy();
        commitParams.put("commit", true);
        ObjectNode commitResponse = (ObjectNode) new ModificationOperations.AddNode().execute(ctx, commitParams);

        assertEquals("free", commitResponse.path("status").asText());
        assertTrue(commitResponse.path("placed").asBoolean(), "the commit response must report placed");
        String alias = commitResponse.path("nodeId").asText();
        assertFalse(alias.isBlank(), "the commit response must carry the placed node's id");
        assertFalse(commitResponse.path("suggestion").path("reason").asText().isBlank(),
                "the commit response carries the next free-spot suggestion");
        // JIPipe's layout convention is vertical: the next suggestion is the
        // next free ROW below the placed node - the same column, never the
        // just-written spot (a different y).
        assertNotEquals(2, commitResponse.path("suggestion").path("y").asInt(),
                "the commit's suggestion is computed after the write: the next row below, never the just-written spot");
        assertEquals(2, commitResponse.path("suggestion").path("x").asInt(),
                "the suggestion stays in the placed node's column (the vertical chain convention)");
        JIPipeGraphNode placed = project.getGraph().findNode(alias);
        assertTrue(compartmentNodes(project, UUID.fromString(compartmentKey)).contains(placed));
        assertEquals(NARROW_NODE_ID, placed.getInfo().getId());
        assertEquals(new Point(2, 2), placed.getNodeUILocationWithin(compartmentKey),
                "the node must be written at the tested position");
        assertTrue(access.modifiedCompartments.contains(compartmentKey),
                "the commit must mark the project modified through the view access");
    }

    /**
     * The commit consumes the ledger entry AFTER the write: a second commit
     * at the same spot is refused with the validate-first message (the entry
     * is gone), and nothing is written twice.
     */
    @Test
    void secondCommitAtTheSameSpotRefusesAfterTheFirstWrote() {
        JIPipeProject project = newProject();
        AutomationContext ctx = createContext(project);
        String compartmentKey = compartmentUUID(project).toString();

        testPlace(ctx, compartmentKey, xyPosition(2, 2), false, false, null, null);
        testPlace(ctx, compartmentKey, xyPosition(2, 2), true, false, null, null);
        assertEquals(1, compartmentNodes(project, UUID.fromString(compartmentKey)).size());

        IllegalArgumentException exception = assertThrows(IllegalArgumentException.class,
                () -> testPlace(ctx, compartmentKey, xyPosition(2, 2), true, false, null, null));
        assertTrue(exception.getMessage().contains("validate the position first"),
                "the consumed entry must refuse a second commit: " + exception.getMessage());
        assertEquals(1, compartmentNodes(project, UUID.fromString(compartmentKey)).size(),
                "the refused second commit must not write another node");
    }

    /**
     * The near / side position resolves through the suggester: the requested
     * and final position are the suggester's spot for the requested side and
     * the suggestion names the anchor node.
     */
    @Test
    void nearSideResolvesThroughTheSuggester() {
        JIPipeProject project = newProject();
        UUID compartmentUUID = compartmentUUID(project);
        JIPipeGraphNode reference = addNarrowNode(project, compartmentUUID, 0, 0);
        String referenceId = project.getGraph().getAliasIdOf(reference);
        AutomationContext ctx = createContext(project);

        ObjectNode response = testPlace(ctx, compartmentUUID.toString(),
                nearPosition(referenceId, "right"), false, false, null, null);

        assertEquals("free", response.path("status").asText());
        int expectedX = narrowFootprintWidth() + 1;
        assertEquals(expectedX, response.path("position").path("requested").path("x").asInt(),
                "the requested position is the suggester's spot right of the anchor (1 empty cell)");
        assertEquals(0, response.path("position").path("requested").path("y").asInt());
        assertEquals(expectedX, response.path("position").path("final").path("x").asInt());
        assertEquals(expectedX, response.path("suggestion").path("x").asInt(),
                "the near shape's suggestion is the resolved spot");
        assertTrue(response.path("suggestion").path("reason").asText().contains(referenceId),
                "the suggestion reason must name the anchor, got: " + response.path("suggestion").path("reason").asText());
        assertEquals(1, compartmentNodes(project, compartmentUUID).size(),
                "the tester phase must not write anything");

        // An unknown side value is ignored: the suggester's default order
        // applies (a lone reference has no neighbors, so the spot goes below;
        // the reference sits at (0, 0): 0 + 3 rows + the 1-empty-cell gap)
        ObjectNode unknownSide = testPlace(ctx, compartmentUUID.toString(),
                nearPosition(referenceId, "diagonal"), false, false, null, null);
        assertEquals(0, unknownSide.path("position").path("final").path("x").asInt());
        assertEquals(4, unknownSide.path("position").path("final").path("y").asInt(),
                "the unknown side falls back to the default walk below the reference");
    }

    /**
     * connect-from wires the source's first output slot into the new node's
     * first input slot AFTER the write; connect-to is symmetric (the new
     * node's first output slot into the target's first input slot). The
     * response lists the wired slot names of the new node.
     */
    @Test
    void connectFromWiresAfterTheWrite() {
        JIPipeProject project = newProject();
        UUID compartmentUUID = compartmentUUID(project);
        JIPipeGraphNode source = addNarrowNode(project, compartmentUUID, 0, 0);
        String sourceId = project.getGraph().getAliasIdOf(source);
        JIPipeGraphNode drain = addNarrowNode(project, compartmentUUID, 40, 0);
        String drainId = project.getGraph().getAliasIdOf(drain);
        AutomationContext ctx = createContext(project);

        // The commit only writes tested spots: test (20, 10) first
        testPlace(ctx, compartmentUUID.toString(), xyPosition(20, 10), false, false, null, null);
        ObjectNode response = testPlace(ctx, compartmentUUID.toString(), xyPosition(20, 10), true, false,
                List.of(sourceId), List.of(drainId));

        assertTrue(response.path("placed").asBoolean());
        String alias = response.path("nodeId").asText();
        JIPipeGraphNode placed = project.getGraph().findNode(alias);
        assertEquals(new Point(20, 10), placed.getNodeUILocationWithin(compartmentUUID.toString()));

        JsonNode connected = response.path("connected");
        assertTrue(connected.isArray() && connected.size() == 2, "both wirings must be reported: " + connected);
        List<String> connectedNames = new ArrayList<>();
        connected.forEach(entry -> connectedNames.add(entry.asText()));
        assertTrue(connectedNames.contains("abc"), "the new node's input slot name must be listed: " + connectedNames);
        assertTrue(connectedNames.contains("Out"), "the new node's output slot name must be listed: " + connectedNames);

        assertTrue(project.getGraph().getInputIncomingSourceSlots(placed.getInputSlots().get(0))
                        .contains(source.getOutputSlots().get(0)),
                "connect-from must wire source Out into the placed node's input");
        assertTrue(project.getGraph().getOutputOutgoingTargetSlots(placed.getOutputSlots().get(0))
                        .contains(drain.getInputSlots().get(0)),
                "connect-to must wire the placed node's Out into the drain's input");
    }

    /**
     * The legacy flat integer x/y are removed: the unvalidated one-call path
     * let an agent batch place overlapping nodes straight around the tested
     * placement protocol (the 2026-11-27 field repro: 11 parallel add_node
     * calls on the legacy branch covered each other's ports). The schema no
     * longer advertises x/y, and a request carrying only them is refused
     * with the position instruction.
     */
    @Test
    void legacyFlatIntegerXYAreRemoved() {
        StubViewAccess access = new StubViewAccess(0.5);
        PlacementViews.set(access);
        JIPipeProject project = newProject();
        AutomationContext ctx = createContext(project);
        String compartmentKey = compartmentUUID(project).toString();

        // the schema no longer offers the flat aliases
        Set<String> schemaKeys = new java.util.LinkedHashSet<>();
        new ModificationOperations.AddNode().getSchemaSpec().getParameters()
                .forEach(parameter -> schemaKeys.add(parameter.getName()));
        assertFalse(schemaKeys.contains("x"), "add_node must not advertise the legacy x");
        assertFalse(schemaKeys.contains("y"), "add_node must not advertise the legacy y");

        ObjectNode params = mapper.createObjectNode();
        params.put("compartment-id", compartmentKey);
        params.put("node-type-id", NARROW_NODE_ID);
        params.put("x", 5);
        params.put("y", 7);
        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> new ModificationOperations.AddNode().execute(ctx, params));
        assertTrue(error.getMessage().contains("position"), "the refusal must name the position parameter");
        assertEquals(0, compartmentNodes(project, UUID.fromString(compartmentKey)).size(),
                "the refused request must not place a node");
        assertTrue(access.modifiedCompartments.isEmpty(), "nothing is written");
    }

    /**
     * The canvas race contract (the field bug behind "the node rendered at
     * the canvas origin"): the graph change event of an automation add fires
     * SYNCHRONOUSLY while the node is inserted, and the open compartment
     * canvas reacts inside that event by creating the node UI. When the UI
     * is created, the stored location must already be set - otherwise the
     * canvas finds no location and auto-places the node at the graph editor
     * cursor (the canvas top left for an untouched canvas). The location
     * write after the event fires nothing, so the UI would stay at the
     * cursor until the next graph change re-snaps it; the last node added
     * never gets that re-sync.
     */
    @Test
    void theAddEventSeesTheStoredLocation() {
        JIPipeProject project = newProject();
        AutomationContext ctx = createContext(project);
        String compartmentKey = compartmentUUID(project).toString();
        List<Point> locationsAtEvent = new ArrayList<>();
        project.getGraph().getGraphChangedEventEmitter().subscribe(event -> {
            for (JIPipeGraphNode node : event.getGraph().getGraphNodes()) {
                locationsAtEvent.add(node.getNodeUILocationWithin(compartmentKey));
            }
        });

        JIPipeAutomationAPI.addNode(ctx, compartmentKey, NARROW_NODE_ID, 5, 7);

        assertEquals(1, locationsAtEvent.size(), "exactly one graph change event must have fired");
        assertEquals(new Point(5, 7), locationsAtEvent.get(0),
                "the stored location must already be set when the graph change event fires:"
                        + " the canvas creates the node UI inside that event");
    }

    /**
     * The same canvas race contract for the note creation path: the note's
     * stored location must be set before the graph change event fires.
     */
    @Test
    void theNoteCreationEventSeesTheStoredLocation() {
        JIPipeProject project = newProject();
        AutomationContext ctx = createContext(project);
        String compartmentKey = compartmentUUID(project).toString();
        List<Point> locationsAtEvent = new ArrayList<>();
        project.getGraph().getGraphChangedEventEmitter().subscribe(event -> {
            for (JIPipeGraphNode node : event.getGraph().getGraphNodes()) {
                locationsAtEvent.add(node.getNodeUILocationWithin(compartmentKey));
            }
        });

        ObjectNode result = JIPipeAutomationAPI.createNote(ctx, compartmentKey, "comment",
                "Note", null, 2, 3, null, null);
        assertFalse(result.has("error"), () -> "the note must be created: " + result);

        assertEquals(1, locationsAtEvent.size(), "exactly one graph change event must have fired");
        assertEquals(new Point(2, 3), locationsAtEvent.get(0),
                "the stored location must already be set when the graph change event fires");
    }

    /**
     * The zoom gate refuses the placement while the compartment's open view
     * is not at 100 percent: the error carries the current zoom and the zoom
     * fire-action instruction, nothing is written, and the gated tester
     * marks no ledger entry (a commit afterwards is still refused).
     */
    @Test
    void zoomGateRefusesWhenTheViewIsNotAt100Percent() {
        StubViewAccess access = new StubViewAccess(0.5);
        PlacementViews.set(access);
        JIPipeProject project = newProject();
        AutomationContext ctx = createContext(project);
        String compartmentKey = compartmentUUID(project).toString();

        IllegalArgumentException exception = assertThrows(IllegalArgumentException.class,
                () -> testPlace(ctx, compartmentKey, xyPosition(1, 1), false, false, null, null));
        String message = exception.getMessage();
        assertTrue(message.contains("current_zoom"), "the refusal must carry the zoom: " + message);
        assertTrue(message.contains("zoom-reset"),
                "the refusal must instruct the zoom fire action: " + message);
        assertTrue(message.contains("100"), "the refusal must name the target zoom: " + message);
        assertTrue(compartmentNodes(project, UUID.fromString(compartmentKey)).isEmpty());

        // The gated tester marked no ledger entry: with the view access
        // removed, the commit at the same spot is refused as untested
        PlacementViews.clear();
        IllegalArgumentException commitException = assertThrows(IllegalArgumentException.class,
                () -> testPlace(ctx, compartmentKey, xyPosition(1, 1), true, false, null, null));
        assertTrue(commitException.getMessage().contains("validate the position first"),
                "the gated tester must not have marked the spot tested: " + commitException.getMessage());
    }
}
