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

package org.hkijena.jipipe.api.automation.placement;

import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.JIPipeMutableDependency;
import org.hkijena.jipipe.api.JIPipeProgressInfo;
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
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.awt.Dimension;
import java.awt.Point;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests the placement validator, the geometry truth of the agent placement
 * protocol: an algorithm node occupies its cached footprint (a candidate
 * collides only when it shares at least one cell with an occupant - the
 * 1-empty-cell spacing between nodes is the layout convention, not a
 * validation rule), notes (text-box canvas notes and comment nodes) are
 * validated only against other notes with unexpanded rects, and occupants
 * carry the graph's alias ids.
 */
class PlacementValidatorTest {

    private static final String NARROW_NODE_ID = "test-placement-narrow-node";
    private static final String WIDE_NODE_ID = "test-placement-wide-node";
    private static final String COMMENT_NODE_ID = "jipipe:comment";
    private static final String TEXT_BOX_NODE_ID = "graph-annotation-text-box";

    private static final JIPipeMutableDependency TEST_DEPENDENCY =
            new JIPipeMutableDependency("placement-validator-test", "1.0.0", "placement-validator-test");

    private static boolean registeredNarrowNodeHere;
    private static boolean registeredWideNodeHere;
    private static boolean registeredCommentNodeHere;
    private static boolean registeredTextBoxNodeHere;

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

    @AddJIPipeInputSlot(value = JIPipeData.class, name = "abcdefghijklmnopqrstuvwxyz0123456789ABCDEFGHIJKLMNOPQRSTUVWX", create = true)
    @AddJIPipeOutputSlot(value = JIPipeData.class, name = "Out", create = true)
    public static class WideFootprintNode extends JIPipeSimpleIteratingAlgorithm {
        public WideFootprintNode(JIPipeNodeInfo info) {
            super(info);
        }

        public WideFootprintNode(WideFootprintNode other) {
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
        // The jipipe-core test JVM loads only the core plugins: the ids
        // jipipe:comment and graph-annotation-text-box are registered by the
        // UtilitiesPlugin and the CanvasNotesPlugin, which are not on this
        // module's test classpath. Register the nodes (the classes live in
        // jipipe-core) when absent, following ModificationOperationsTest.
        registeredNarrowNodeHere = registerIfAbsent(NARROW_NODE_ID, NarrowFootprintNode.class);
        registeredWideNodeHere = registerIfAbsent(WIDE_NODE_ID, WideFootprintNode.class);
        registeredCommentNodeHere = registerIfAbsent(COMMENT_NODE_ID, JIPipeCommentNode.class);
        registeredTextBoxNodeHere = registerIfAbsent(TEXT_BOX_NODE_ID, TextBoxGraphCanvasNote.class);
    }

    @AfterAll
    static void cleanup() {
        if (registeredNarrowNodeHere) {
            JIPipe.getNodes().unregister(NARROW_NODE_ID);
        }
        if (registeredWideNodeHere) {
            JIPipe.getNodes().unregister(WIDE_NODE_ID);
        }
        if (registeredCommentNodeHere) {
            JIPipe.getNodes().unregister(COMMENT_NODE_ID);
        }
        if (registeredTextBoxNodeHere) {
            JIPipe.getNodes().unregister(TEXT_BOX_NODE_ID);
        }
    }

    private static boolean registerIfAbsent(String id, Class<? extends JIPipeGraphNode> nodeClass) {
        if (!JIPipe.getNodes().hasNodeInfoWithId(id)) {
            JIPipe.getNodes().register(new JIPipeJavaNodeInfo(id, nodeClass), TEST_DEPENDENCY);
            return true;
        }
        return false;
    }

    private static JIPipeNodeInfo infoOf(String id) {
        return JIPipe.getNodes().getInfoById(id);
    }

    private static JIPipeProject newProject() {
        JIPipeProject project = new JIPipeProject();
        project.addCompartment("Placement");
        return project;
    }

    private static UUID onlyCompartmentUUID(JIPipeProject project) {
        return project.getCompartments().values().iterator().next().getProjectCompartmentUUID();
    }

    private static JIPipeGraphNode addNode(JIPipeProject project, UUID compartmentUUID, String nodeTypeId, int x, int y) {
        JIPipeGraphNode node = JIPipe.createNode(nodeTypeId);
        project.getGraph().insertNode(node, compartmentUUID);
        node.setNodeUILocationWithin(compartmentUUID, new Point(x, y));
        return node;
    }

    private static JIPipeGraphNode addTextBoxNote(JIPipeProject project, UUID compartmentUUID, int x, int y, int gridWidth, int gridHeight) {
        JIPipeGraphNode node = addNode(project, compartmentUUID, TEXT_BOX_NODE_ID, x, y);
        JIPipeGraphCanvasNote note = (JIPipeGraphCanvasNote) node;
        note.setGridWidth(gridWidth);
        note.setGridHeight(gridHeight);
        return node;
    }

    @Test
    void touchingWithoutSharingACellIsFree() {
        JIPipeProject project = newProject();
        UUID compartmentUUID = onlyCompartmentUUID(project);
        addNode(project, compartmentUUID, NARROW_NODE_ID, 0, 0);
        NodeFootprintCache cache = new NodeFootprintCache();
        int footprintWidth = cache.footprintOf(infoOf(NARROW_NODE_ID)).width;
        // The candidate's left edge sits exactly on the node's right edge: the
        // rects touch but share no cell. The validator is a pure overlap check
        // (the 1-empty-cell spacing is the layout convention, not a rule);
        // touching placements stay legal.
        GridRect candidate = new GridRect(footprintWidth, 0, footprintWidth, NodeFootprintCache.FOOTPRINT_GRID_HEIGHT);

        PlacementValidator.Verdict verdict = new PlacementValidator(cache)
                .validate(project.getGraph(), compartmentUUID, candidate, false);

        assertTrue(verdict.free(), "rects that share no cell must be free");
        assertTrue(verdict.occupants().isEmpty(), "a free verdict must carry no occupants");
    }

    @Test
    void oneClearCellBetweenIsFree() {
        JIPipeProject project = newProject();
        UUID compartmentUUID = onlyCompartmentUUID(project);
        addNode(project, compartmentUUID, NARROW_NODE_ID, 0, 0);
        NodeFootprintCache cache = new NodeFootprintCache();
        int footprintWidth = cache.footprintOf(infoOf(NARROW_NODE_ID)).width;
        // Cell x = footprintWidth is the single clear cell between the node
        // rect and the candidate.
        GridRect candidate = new GridRect(footprintWidth + 1, 0, footprintWidth, NodeFootprintCache.FOOTPRINT_GRID_HEIGHT);

        PlacementValidator.Verdict verdict = new PlacementValidator(cache)
                .validate(project.getGraph(), compartmentUUID, candidate, false);

        assertTrue(verdict.free(), "exactly one clear cell between must be free, got occupants " + verdict.occupants());
        assertTrue(verdict.occupants().isEmpty(), "a free verdict must carry no occupants");
    }

    @Test
    void verdictUsesTheCachedFootprint() {
        NodeFootprintCache cache = new NodeFootprintCache();
        PlacementValidator validator = new PlacementValidator(cache);
        int narrowWidth = cache.footprintOf(infoOf(NARROW_NODE_ID)).width;
        int wideWidth = cache.footprintOf(infoOf(WIDE_NODE_ID)).width;
        assertTrue(wideWidth > narrowWidth, "precondition: the wide node's footprint must be wider");

        // The occupant rect is the cached footprint at the stored location,
        // expanded by the 1-cell border, and the occupant id is the alias.
        JIPipeProject placedProject = newProject();
        UUID placedUUID = onlyCompartmentUUID(placedProject);
        JIPipeGraphNode narrow = addNode(placedProject, placedUUID, NARROW_NODE_ID, 5, 7);

        PlacementValidator.Verdict verdict = validator.validate(placedProject.getGraph(), placedUUID,
                new GridRect(5, 7, narrowWidth, NodeFootprintCache.FOOTPRINT_GRID_HEIGHT), false);

        assertFalse(verdict.free());
        assertEquals(1, verdict.occupants().size());
        PlacementValidator.Occupant occupant = verdict.occupants().get(0);
        assertEquals(placedProject.getGraph().getAliasIdOf(narrow), occupant.nodeId(),
                "the occupant id must be the graph's alias id");
        assertEquals(new GridRect(5, 7, narrowWidth, NodeFootprintCache.FOOTPRINT_GRID_HEIGHT),
                occupant.rect(), "the occupant rect must be the cached footprint at the stored location");

        // A wide-slot node blocks a spot a narrow node does not: the same
        // candidate one clear cell right of the node at the origin.
        GridRect aside = new GridRect(narrowWidth + 1, 0, narrowWidth, NodeFootprintCache.FOOTPRINT_GRID_HEIGHT);

        JIPipeProject narrowProject = newProject();
        UUID narrowUUID = onlyCompartmentUUID(narrowProject);
        addNode(narrowProject, narrowUUID, NARROW_NODE_ID, 0, 0);
        assertTrue(validator.validate(narrowProject.getGraph(), narrowUUID, aside, false).free(),
                "the spot must be free next to the narrow node");

        JIPipeProject wideProject = newProject();
        UUID wideUUID = onlyCompartmentUUID(wideProject);
        addNode(wideProject, wideUUID, WIDE_NODE_ID, 0, 0);
        assertFalse(validator.validate(wideProject.getGraph(), wideUUID, aside, false).free(),
                "the same spot must collide with the wide node's larger footprint");
    }

    @Test
    void noteMaySitUnderAlgorithmNode() {
        NodeFootprintCache cache = new NodeFootprintCache();
        PlacementValidator validator = new PlacementValidator(cache);
        int footprintWidth = cache.footprintOf(infoOf(NARROW_NODE_ID)).width;

        // A note candidate overlapping an algorithm node's whole rect is free:
        // algorithm nodes are ignored for note candidates.
        JIPipeProject noteProject = newProject();
        UUID noteUUID = onlyCompartmentUUID(noteProject);
        addNode(noteProject, noteUUID, NARROW_NODE_ID, 0, 0);
        GridRect noteCandidate = new GridRect(0, 0, footprintWidth + 4, 8);

        assertTrue(validator.validate(noteProject.getGraph(), noteUUID, noteCandidate, true).free(),
                "a note may sit under an algorithm node, got occupants "
                        + validator.validate(noteProject.getGraph(), noteUUID, noteCandidate, true).occupants());

        // Symmetrically, an algorithm candidate overlapping an existing note
        // (but clear of any algorithm node's border) is free.
        JIPipeProject algorithmProject = newProject();
        UUID algorithmUUID = onlyCompartmentUUID(algorithmProject);
        addTextBoxNote(algorithmProject, algorithmUUID, 0, 0, 10, 6);
        GridRect algorithmCandidate = new GridRect(2, 1, footprintWidth, NodeFootprintCache.FOOTPRINT_GRID_HEIGHT);

        assertTrue(validator.validate(algorithmProject.getGraph(), algorithmUUID, algorithmCandidate, false).free(),
                "notes never block algorithm candidates");
    }

    @Test
    void noteCollidesWithNote() {
        JIPipeProject project = newProject();
        UUID compartmentUUID = onlyCompartmentUUID(project);
        JIPipeGraphNode note = addTextBoxNote(project, compartmentUUID, 3, 2, 4, 3);
        NodeFootprintCache cache = new NodeFootprintCache();

        PlacementValidator.Verdict verdict = new PlacementValidator(cache)
                .validate(project.getGraph(), compartmentUUID, new GridRect(5, 4, 4, 3), true);

        assertFalse(verdict.free(), "two notes on the same cells must collide");
        assertEquals(1, verdict.occupants().size());
        PlacementValidator.Occupant occupant = verdict.occupants().get(0);
        assertEquals(project.getGraph().getAliasIdOf(note), occupant.nodeId(), "the occupant id must be the alias");
        assertEquals(new GridRect(3, 2, 4, 3), occupant.rect(),
                "note-vs-note uses the unexpanded declared rect");
    }

    @Test
    void commentNodesCountAsNotes() {
        JIPipeProject project = newProject();
        UUID compartmentUUID = onlyCompartmentUUID(project);
        JIPipeGraphNode comment = addNode(project, compartmentUUID, COMMENT_NODE_ID, 0, 0);
        NodeFootprintCache cache = new NodeFootprintCache();
        PlacementValidator validator = new PlacementValidator(cache);
        Dimension commentFootprint = cache.footprintOf(infoOf(COMMENT_NODE_ID));

        // A note candidate overlapping the comment collides with the comment's
        // cached footprint, unexpanded.
        PlacementValidator.Verdict verdict = validator.validate(project.getGraph(), compartmentUUID,
                new GridRect(0, 0, commentFootprint.width, commentFootprint.height), true);

        assertFalse(verdict.free(), "a comment node is a note: note candidates must collide with it");
        assertEquals(1, verdict.occupants().size());
        assertEquals(project.getGraph().getAliasIdOf(comment), verdict.occupants().get(0).nodeId());
        assertEquals(new GridRect(0, 0, commentFootprint.width, commentFootprint.height), verdict.occupants().get(0).rect(),
                "the comment rect must be its cached footprint, unexpanded");

        // An algorithm candidate at the same spot is free: the comment is a
        // note and never blocks algorithm nodes.
        assertTrue(validator.validate(project.getGraph(), compartmentUUID,
                new GridRect(0, 0, commentFootprint.width, commentFootprint.height), false).free(),
                "a comment node must not block an algorithm candidate");
    }

    @Test
    void nodesWithoutStoredLocationDoNotBlock() {
        JIPipeProject project = newProject();
        UUID compartmentUUID = onlyCompartmentUUID(project);
        // insertNode without a location write: the node has no placed rect,
        // so it cannot block anything
        JIPipeGraphNode unplaced = JIPipe.createNode(NARROW_NODE_ID);
        project.getGraph().insertNode(unplaced, compartmentUUID);
        NodeFootprintCache cache = new NodeFootprintCache();
        int footprintWidth = cache.footprintOf(infoOf(NARROW_NODE_ID)).width;

        PlacementValidator.Verdict verdict = new PlacementValidator(cache)
                .validate(project.getGraph(), compartmentUUID,
                        new GridRect(0, 0, footprintWidth, NodeFootprintCache.FOOTPRINT_GRID_HEIGHT), false);

        assertTrue(verdict.free(), "a node without a stored location has no rect and must not block");
    }
}
