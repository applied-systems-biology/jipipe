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
import org.hkijena.jipipe.api.automation.events.NodeAddedEvent;
import org.hkijena.jipipe.api.automation.events.ParameterChangedEvent;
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
import org.hkijena.jipipe.api.parameters.JIPipeParameter;
import org.hkijena.jipipe.api.project.JIPipeProject;
import org.hkijena.jipipe.plugins.canvasnotes.nodes.TextBoxGraphCanvasNote;
import org.hkijena.jipipe.plugins.core.nodes.JIPipeCommentNode;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.awt.Dimension;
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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests the create_note rewrite into the tested placement protocol: the
 * tester (commit omitted or false) creates NOTHING and returns the verdict at
 * the requested position plus a free-spot suggestion; notes are validated
 * only against OTHER notes (a note spot under an algorithm node is free); a
 * text-box footprint is its declared grid-width/grid-height (the create_note
 * defaults when absent), a comment footprint comes from the
 * {@link NodeFootprintCache}; the commit creates the note only at a
 * ledger-fresh tested spot and publishes the graph-changed invalidation; the
 * legacy flat integer x/y keep the old one-call creation for one release
 * cycle and are marked deprecated; set_parameter on a note's
 * grid-width/grid-height refuses (thrown) when the resized rect would overlap
 * another note.
 * Headless: the view access is a stub registered via the {@link PlacementViews}
 * seam (PlaceNoteOperationTest mirrors PlaceNodeOperationTest / MoveNodeOperationTest),
 * the note and algorithm node types are registered when absent
 * (PlacementValidatorTest pattern), the graph is built directly
 * (ModificationOperationsTest pattern).
 */
public class PlaceNoteOperationTest {

    private static final String NOTE_NODE_ID = "test-place-note-algorithm-node";
    private static final String GRID_WIDTH_NODE_ID = "test-place-note-grid-width-node";
    private static final String TEXT_BOX_NODE_ID = "graph-annotation-text-box";
    private static final String COMMENT_NODE_ID = "jipipe:comment";
    private static final JIPipeMutableDependency TEST_DEPENDENCY =
            new JIPipeMutableDependency("place-note-operation-test", "1.0.0", "place-note-operation-test");
    private static final ObjectMapper mapper = new ObjectMapper();

    /**
     * The default size of a text box when create_note carries no width/height
     * (the {@link JIPipeGraphCanvasNote} field initializers).
     */
    private static final int DEFAULT_TEXT_BOX_WIDTH = 4;
    private static final int DEFAULT_TEXT_BOX_HEIGHT = 3;

    private static boolean registeredNoteNodeHere;
    private static boolean registeredGridWidthNodeHere;
    private static boolean registeredTextBoxNodeHere;
    private static boolean registeredCommentNodeHere;

    private final List<Path> writtenCaptures = new ArrayList<>();

    @AddJIPipeInputSlot(value = JIPipeData.class, name = "abc", create = true)
    @AddJIPipeOutputSlot(value = JIPipeData.class, name = "Out", create = true)
    public static class AlgorithmNode extends JIPipeSimpleIteratingAlgorithm {
        public AlgorithmNode(JIPipeNodeInfo info) {
            super(info);
        }

        public AlgorithmNode(AlgorithmNode other) {
            super(other);
        }

        @Override
        protected void runIteration(JIPipeSingleIterationStep iterationStep, JIPipeIterationContext iterationContext,
                                    JIPipeGraphNodeRunContext runContext, JIPipeProgressInfo progressInfo) {
            iterationStep.addOutputData(getFirstOutputSlot(), iterationStep.getInputData(getFirstInputSlot(), JIPipeData.class, progressInfo), progressInfo);
        }
    }

    /**
     * A non-note algorithm node that happens to declare a grid-width integer
     * parameter: the note resize guard must not touch it (only canvas notes
     * are guarded).
     */
    @AddJIPipeInputSlot(value = JIPipeData.class, name = "abc", create = true)
    @AddJIPipeOutputSlot(value = JIPipeData.class, name = "Out", create = true)
    public static class GridWidthParameterNode extends JIPipeSimpleIteratingAlgorithm {
        private int gridWidth = 4;

        public GridWidthParameterNode(JIPipeNodeInfo info) {
            super(info);
        }

        public GridWidthParameterNode(GridWidthParameterNode other) {
            super(other);
            this.gridWidth = other.gridWidth;
        }

        @JIPipeParameter("grid-width")
        public int getGridWidth() {
            return gridWidth;
        }

        @JIPipeParameter("grid-width")
        public void setGridWidth(int gridWidth) {
            this.gridWidth = gridWidth;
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
        // test nodes and the two note types (the classes live in jipipe-core)
        // when absent, following PlacementValidatorTest. Where another test
        // class registered them, those registrations are kept.
        registeredNoteNodeHere = registerIfAbsent(NOTE_NODE_ID, AlgorithmNode.class);
        registeredGridWidthNodeHere = registerIfAbsent(GRID_WIDTH_NODE_ID, GridWidthParameterNode.class);
        registeredTextBoxNodeHere = registerIfAbsent(TEXT_BOX_NODE_ID, TextBoxGraphCanvasNote.class);
        registeredCommentNodeHere = registerIfAbsent(COMMENT_NODE_ID, JIPipeCommentNode.class);
    }

    @AfterAll
    static void cleanup() {
        if (registeredNoteNodeHere) {
            JIPipe.getNodes().unregister(NOTE_NODE_ID);
            registeredNoteNodeHere = false;
        }
        if (registeredGridWidthNodeHere) {
            JIPipe.getNodes().unregister(GRID_WIDTH_NODE_ID);
            registeredGridWidthNodeHere = false;
        }
        if (registeredTextBoxNodeHere) {
            JIPipe.getNodes().unregister(TEXT_BOX_NODE_ID);
            registeredTextBoxNodeHere = false;
        }
        if (registeredCommentNodeHere) {
            JIPipe.getNodes().unregister(COMMENT_NODE_ID);
            registeredCommentNodeHere = false;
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

    private static JIPipeGraphNode addNode(JIPipeProject project, UUID compartmentUUID, String nodeTypeId, int x, int y) {
        JIPipeGraphNode node = JIPipe.createNode(nodeTypeId);
        project.getGraph().insertNode(node, compartmentUUID);
        node.setNodeUILocationWithin(compartmentUUID, new Point(x, y));
        return node;
    }

    /**
     * Builds the create_note operation parameters: the tested protocol shape
     * (position + commit + capture), never the legacy flat x/y.
     */
    private static ObjectNode noteParams(String compartment, String kind, int x, int y,
                                         Integer width, Integer height) {
        ObjectNode params = mapper.createObjectNode();
        params.put("compartment", compartment);
        params.put("kind", kind);
        ObjectNode position = params.putObject("position");
        position.put("x", x);
        position.put("y", y);
        if (width != null) {
            params.put("width", width);
        }
        if (height != null) {
            params.put("height", height);
        }
        return params;
    }

    private static ObjectNode noteParams(String compartment, String kind, int x, int y) {
        return noteParams(compartment, kind, x, y, null, null);
    }

    private static JsonNode executeCreateNote(AutomationContext ctx, ObjectNode params) {
        return new ModificationOperations.CreateNote().execute(ctx, params);
    }

    private static long noteCount(JIPipeProject project, UUID compartmentUUID) {
        // Only notes count: the compartment may also hold algorithm nodes
        // (the validator's note convention)
        return project.getGraph().getNodesWithinCompartment(compartmentUUID).stream()
                .filter(node -> node instanceof JIPipeGraphCanvasNote || node instanceof JIPipeCommentNode)
                .count();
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
     * The tester (the operation default: commit omitted, capture omitted)
     * creates NOTHING and returns the free verdict with the text-box footprint
     * (the create_note defaults when width/height are absent), the
     * content-edge suggestion, and the capture whose outline is the proposed
     * rect only (a created note has no current rect).
     */
    @Test
    void noteTesterDoesNotWrite() {
        StubViewAccess access = new StubViewAccess(1.0);
        PlacementViews.set(access);
        JIPipeProject project = newProject();
        UUID compartmentUUID = compartmentUUID(project);
        AutomationContext ctx = createContext(project);
        ObjectNode params = noteParams(compartmentUUID.toString(), "text-box", 10, 10);

        JsonNode response = executeCreateNote(ctx, params);

        assertEquals("free", response.path("status").asText());
        assertEquals(10, response.path("position").path("requested").path("x").asInt());
        assertEquals(10, response.path("position").path("requested").path("y").asInt());
        assertEquals(10, response.path("position").path("final").path("x").asInt());
        assertEquals(10, response.path("position").path("final").path("y").asInt());
        assertFalse(response.path("position").path("rounded").asBoolean());
        assertEquals(DEFAULT_TEXT_BOX_WIDTH, response.path("footprint").path("width").asInt(),
                "a text box without width uses the create_note default");
        assertEquals(DEFAULT_TEXT_BOX_HEIGHT, response.path("footprint").path("height").asInt(),
                "a text box without height uses the create_note default");
        assertTrue(response.path("suggestion").path("reason").asText().contains("content edge"),
                "the suggestion is the content-edge fallback: " + response.path("suggestion"));
        assertFalse(response.has("placed"), "the tester must not report a placement");
        assertTrue(response.path("capture").path("uri").asText().contains("placement-capture"),
                "the tester response must carry the capture file path, got: " + response.path("capture"));
        assertEquals(25, response.path("capture").path("cell_px").asInt());
        writtenCaptures.add(Path.of(response.path("capture").path("uri").asText()));
        assertEquals(1, access.renderedOutlines.size(), "the capture render got exactly one outline list");
        List<PlacementOutline> outlines = access.renderedOutlines.get(0);
        assertEquals(1, outlines.size(),
                "a created note has no current rect: the capture carries the proposed outline only: " + outlines);
        assertEquals("proposed", outlines.get(0).kind());
        assertEquals(new GridRect(10, 10, DEFAULT_TEXT_BOX_WIDTH, DEFAULT_TEXT_BOX_HEIGHT), outlines.get(0).rect());
        assertEquals(0, noteCount(project, compartmentUUID), "the tester phase must create nothing");
        assertTrue(access.modifiedCompartments.isEmpty(), "the tester phase must not mark the project modified");
    }

    /**
     * A commit without a prior tester call is refused with the validate-first
     * message and creates nothing.
     */
    @Test
    void noteCommitRequiresTest() {
        JIPipeProject project = newProject();
        UUID compartmentUUID = compartmentUUID(project);
        AutomationContext ctx = createContext(project);
        ObjectNode params = noteParams(compartmentUUID.toString(), "text-box", 10, 10);
        params.put("capture", false);
        params.put("commit", true);

        IllegalArgumentException exception = assertThrows(IllegalArgumentException.class,
                () -> executeCreateNote(ctx, params));
        assertTrue(exception.getMessage().contains("validate the position first"),
                "the refusal must tell the agent to test first: " + exception.getMessage());
        assertEquals(0, noteCount(project, compartmentUUID), "the refused commit must create nothing");
    }

    /**
     * The tested spot commits: the note is created at the tested position with
     * its declared size, the commit response reports placed with the created
     * note's id, the project is marked modified through the view access, and
     * the commit publishes exactly one automation graph-changed invalidation
     * event (the tester phase none).
     */
    @Test
    void testThenCommitCreatesNote() {
        StubViewAccess access = new StubViewAccess(1.0);
        PlacementViews.set(access);
        JIPipeProject project = newProject();
        UUID compartmentUUID = compartmentUUID(project);
        AutomationContext ctx = createContext(project);
        AtomicInteger automationChanges = new AtomicInteger();
        ctx.getEventBus().subscribe(GraphChangedEvent.class, event -> automationChanges.incrementAndGet());
        List<NodeAddedEvent> addedEvents = new ArrayList<>();
        ctx.getEventBus().subscribe(NodeAddedEvent.class, addedEvents::add);
        ObjectNode params = noteParams(compartmentUUID.toString(), "text-box", 10, 10, 6, 4);
        params.put("capture", false);

        JsonNode testerResponse = executeCreateNote(ctx, params);
        assertEquals("free", testerResponse.path("status").asText());
        assertFalse(testerResponse.has("placed"));
        assertEquals(0, automationChanges.get(), "the tester phase must not publish the invalidation event");

        ObjectNode commitParams = params.deepCopy();
        commitParams.put("commit", true);
        JsonNode commitResponse = executeCreateNote(ctx, commitParams);

        assertTrue(commitResponse.path("placed").asBoolean(), "the commit response must report placed");
        assertFalse(commitResponse.path("nodeId").asText().isBlank(),
                "the commit response must carry the created note's id: " + commitResponse);
        assertEquals(10, commitResponse.path("position").path("final").path("x").asInt());
        assertEquals(6, commitResponse.path("footprint").path("width").asInt(),
                "the commit response carries the declared footprint");
        assertEquals(4, commitResponse.path("footprint").path("height").asInt());
        assertEquals(1, noteCount(project, compartmentUUID), "the commit must create exactly the note");
        JIPipeGraphNode created = project.getGraph()
                .findNode(commitResponse.path("nodeId").asText());
        JIPipeGraphCanvasNote createdNote = (JIPipeGraphCanvasNote) created;
        assertEquals(6, createdNote.getGridWidth(), "the created note declares the tested width");
        assertEquals(4, createdNote.getGridHeight(), "the created note declares the tested height");
        assertEquals(new Point(10, 10),
                created.getNodeUILocationWithin(compartmentUUID.toString()),
                "the note must be created at the tested position");
        assertTrue(access.modifiedCompartments.contains(compartmentUUID.toString()),
                "the commit must mark the project modified through the view access");
        assertEquals(1, automationChanges.get(),
                "the commit must publish exactly one automation invalidation event");
        assertEquals(1, addedEvents.size(), "the commit must publish exactly one NodeAddedEvent");
        assertEquals(((TextBoxGraphCanvasNote) created).getTextTitle(), addedEvents.get(0).getNodeName(),
                "the NodeAddedEvent must carry the note's final text title");
        assertEquals(TEXT_BOX_NODE_ID, addedEvents.get(0).getNodeTypeId(),
                "the NodeAddedEvent must name the note's type");
    }

    /**
     * Notes are validated only against OTHER notes: a note spot that overlaps
     * an algorithm node's occupied rect is free, while another note at the
     * same spot collides.
     */
    @Test
    void noteCollidesOnlyWithNotes() {
        JIPipeProject project = newProject();
        UUID compartmentUUID = compartmentUUID(project);
        addNode(project, compartmentUUID, NOTE_NODE_ID, 0, 0);
        AutomationContext ctx = createContext(project);
        ObjectNode params = noteParams(compartmentUUID.toString(), "text-box", 0, 0);
        params.put("capture", false);

        JsonNode overAlgorithm = executeCreateNote(ctx, params);
        assertEquals("free", overAlgorithm.path("status").asText(),
                "a note may sit under an algorithm node: " + overAlgorithm);

        // The commit of the free spot writes the note
        ObjectNode commitParams = params.deepCopy();
        commitParams.put("commit", true);
        JsonNode commit = executeCreateNote(ctx, commitParams);
        assertTrue(commit.path("placed").asBoolean(), "the commit response must report placed");
        assertEquals(1, noteCount(project, compartmentUUID), "the commit must create the note");

        // A second note at the same spot collides with the first note
        JsonNode again = executeCreateNote(ctx, params);
        assertEquals("collides", again.path("status").asText(),
                "a note spot occupied by another note must collide: " + again);
        assertEquals(1, again.path("occupants").size(), "exactly the other note must block: " + again);
    }

    /**
     * The comment kind's footprint comes from the {@link NodeFootprintCache},
     * not from declared grid parameters: the tester reports exactly the cached
     * footprint of the comment type.
     */
    @Test
    void commentKindFootprintComesFromTheCache() {
        JIPipeProject project = newProject();
        UUID compartmentUUID = compartmentUUID(project);
        AutomationContext ctx = createContext(project);
        Dimension cached = new NodeFootprintCache().footprintOf(JIPipe.getNodes().getInfoById(COMMENT_NODE_ID));
        ObjectNode params = noteParams(compartmentUUID.toString(), "comment", 20, 20);
        params.put("capture", false);

        JsonNode response = executeCreateNote(ctx, params);

        assertEquals("free", response.path("status").asText());
        assertEquals(cached.width, response.path("footprint").path("width").asInt(),
                "a comment footprint is its cached width");
        assertEquals(cached.height, response.path("footprint").path("height").asInt(),
                "a comment footprint is its cached height");

        // A note candidate at the comment's spot collides with the comment's
        // cached rect: the cache is the geometry truth for comments
        params.put("commit", true);
        assertTrue(executeCreateNote(ctx, params).path("placed").asBoolean(), "the comment commit writes");
        JsonNode textBoxHere = executeCreateNote(ctx,
                noteParams(compartmentUUID.toString(), "text-box", 20, 20, cached.width, 1));
        assertEquals("collides", textBoxHere.path("status").asText(),
                "a comment's spot must block other notes: " + textBoxHere);
    }

    /**
     * The text-box-only parameters are refused (thrown) on a comment in the
     * protocol path too: the fail-fast contract of the one-call creation
     * carried over (the legacy error envelope stays on the alias path).
     */
    @Test
    void textBoxOnlyParametersRefusedOnComment() {
        JIPipeProject project = newProject();
        UUID compartmentUUID = compartmentUUID(project);
        AutomationContext ctx = createContext(project);
        ObjectNode withContent = noteParams(compartmentUUID.toString(), "comment", 0, 0);
        withContent.put("content", "nope");
        IllegalArgumentException contentException = assertThrows(IllegalArgumentException.class,
                () -> executeCreateNote(ctx, withContent));
        assertTrue(contentException.getMessage().contains("content is only supported for kind text-box"),
                "content on a comment must be refused: " + contentException.getMessage());
        ObjectNode withWidth = noteParams(compartmentUUID.toString(), "comment", 0, 0);
        withWidth.put("width", 5);
        assertTrue(assertThrows(IllegalArgumentException.class, () -> executeCreateNote(ctx, withWidth))
                .getMessage().contains("width is only supported for kind text-box"));
        ObjectNode withHeight = noteParams(compartmentUUID.toString(), "comment", 0, 0);
        withHeight.put("height", 5);
        assertTrue(assertThrows(IllegalArgumentException.class, () -> executeCreateNote(ctx, withHeight))
                .getMessage().contains("height is only supported for kind text-box"));
        assertEquals(0, noteCount(project, compartmentUUID), "a refused call must create nothing");
    }

    /**
     * set_parameter on a note's grid-width/grid-height refuses (thrown) when
     * the resized rect would overlap ANOTHER note (algorithm nodes never
     * block), leaves the size unchanged and publishes no parameter event on
     * the refusal, and accepts sizes that stay clear of notes. A non-note
     * node's own grid-width parameter is unaffected by the guard.
     */
    @Test
    void resizingANoteIntoAnotherNoteIsRefused() {
        JIPipeProject project = newProject();
        UUID compartmentUUID = compartmentUUID(project);
        JIPipeGraphNode note = addNode(project, compartmentUUID, TEXT_BOX_NODE_ID, 0, 0);
        JIPipeGraphCanvasNote canvasNote = (JIPipeGraphCanvasNote) note;
        canvasNote.setGridWidth(4);
        canvasNote.setGridHeight(3);
        // The neighbor note occupies [10, 14) x [0, 3): growing the first note
        // from 4 to 11 columns reaches it (the resized rect covers [0, 11)),
        // while 10 columns only touch it (no shared cell, so free)
        JIPipeGraphNode neighbor = addNode(project, compartmentUUID, TEXT_BOX_NODE_ID, 10, 0);
        // The algorithm node sits in the rows the grid-height growth would
        // cover: algorithm nodes never block a note resize
        JIPipeGraphNode algorithm = addNode(project, compartmentUUID, GRID_WIDTH_NODE_ID, 0, 3);
        String noteId = project.getGraph().getAliasIdOf(note);
        AutomationContext ctx = createContext(project);
        AtomicInteger parameterChanges = new AtomicInteger();
        ctx.getEventBus().subscribe(ParameterChangedEvent.class, event -> parameterChanges.incrementAndGet());

        IllegalArgumentException exception = assertThrows(IllegalArgumentException.class,
                () -> JIPipeAutomationAPI.setParameter(ctx, noteId, "grid-width", "11"));
        assertTrue(exception.getMessage().contains(project.getGraph().getAliasIdOf(neighbor)),
                "the refusal must name the blocking note: " + exception.getMessage());
        assertEquals(4, canvasNote.getGridWidth(), "the refused resize must leave the width unchanged");
        assertEquals(0, parameterChanges.get(), "the refused resize must publish no parameter event");

        // A width that only touches the neighbor note (no shared cell) is applied
        JIPipeAutomationAPI.setParameter(ctx, noteId, "grid-width", "10");
        assertEquals(10, canvasNote.getGridWidth(), "a resize clear of the notes is applied");
        assertEquals(1, parameterChanges.get(), "the applied resize publishes exactly one parameter event");

        // Growing over the algorithm node's region is free: only notes block
        JIPipeAutomationAPI.setParameter(ctx, noteId, "grid-height", "6");
        assertEquals(6, canvasNote.getGridHeight(),
                "a note resize over algorithm nodes must be allowed (only notes block)");

        // A non-note node's own grid-width parameter is not the note guard's
        // business: it sets without any overlap check
        String algorithmId = project.getGraph().getAliasIdOf(algorithm);
        JIPipeAutomationAPI.setParameter(ctx, algorithmId, "grid-width", "7");
        assertEquals(7, ((GridWidthParameterNode) algorithm).getGridWidth(),
                "a non-note node's grid-width parameter is unaffected by the note guard");
    }

    /**
     * The legacy flat integer x/y are removed (see the add_node counterpart):
     * the schema no longer advertises them and a request carrying only them
     * is refused.
     */
    @Test
    void legacyCreateNoteAliasRemoved() {
        StubViewAccess access = new StubViewAccess(0.5);
        PlacementViews.set(access);
        JIPipeProject project = newProject();
        UUID compartmentUUID = compartmentUUID(project);
        AutomationContext ctx = createContext(project);

        Set<String> schemaKeys = new java.util.LinkedHashSet<>();
        new ModificationOperations.CreateNote().getSchemaSpec().getParameters()
                .forEach(parameter -> schemaKeys.add(parameter.getName()));
        assertFalse(schemaKeys.contains("x"), "create_note must not advertise the legacy x");
        assertFalse(schemaKeys.contains("y"), "create_note must not advertise the legacy y");

        ObjectNode params = mapper.createObjectNode();
        params.put("compartment", compartmentUUID.toString());
        params.put("kind", "text-box");
        params.put("x", 5);
        params.put("y", 7);

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> executeCreateNote(ctx, params));
        assertTrue(error.getMessage().contains("position"), "the refusal must name the position parameter");
        assertEquals(0, noteCount(project, compartmentUUID), "the refused request must not create a note");
        assertTrue(access.modifiedCompartments.isEmpty(), "nothing is written");
    }
}