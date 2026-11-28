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
import org.hkijena.jipipe.api.nodes.infos.JIPipeJavaNodeInfo;
import org.hkijena.jipipe.api.nodes.iterationstep.JIPipeIterationContext;
import org.hkijena.jipipe.api.nodes.iterationstep.JIPipeSingleIterationStep;
import org.hkijena.jipipe.api.project.JIPipeProject;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.awt.Dimension;
import java.awt.Point;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests the placement suggester, the agent placement protocol's answer to
 * "where should the node go": a fixed deterministic walk from the reference
 * node that only ever returns validator-free spots.
 * JIPipe's layout convention is vertical (the UI's own "add next step" flow
 * drops below the output, and the auto-layout arranges layers as rows): the
 * default walk continues the chain DOWNWARD - below the reference, skipping
 * occupied rows - regardless of connected neighbors. An explicit preferred
 * side takes the first candidate. Without a usable reference the spot goes
 * to the compartment content's free edge, the first free row below the
 * placed nodes.
 */
class PlacementSuggesterTest {

    private static final String NARROW_NODE_ID = "test-placement-suggester-narrow-node";

    private static final JIPipeMutableDependency TEST_DEPENDENCY =
            new JIPipeMutableDependency("placement-suggester-test", "1.0.0", "placement-suggester-test");

    private static boolean registeredNarrowNodeHere;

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
        registeredNarrowNodeHere = registerIfAbsent(NARROW_NODE_ID, NarrowFootprintNode.class);
    }

    @AfterAll
    static void cleanup() {
        if (registeredNarrowNodeHere) {
            JIPipe.getNodes().unregister(NARROW_NODE_ID);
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
        project.addCompartment("Suggester");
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

    /**
     * The footprint of the node the agent wants to place, derived from the
     * cache at runtime (never hardcoded: the width is name-dependent).
     */
    private static GridRect newFootprint() {
        NodeFootprintCache cache = new NodeFootprintCache();
        Dimension footprint = cache.footprintOf(infoOf(NARROW_NODE_ID));
        return new GridRect(0, 0, footprint.width, footprint.height);
    }

    private static int footprintWidth() {
        return new NodeFootprintCache().footprintOf(infoOf(NARROW_NODE_ID)).width;
    }

    @Test
    void suggestsBelowTheReferenceEvenWithAPredecessor() {
        // JIPipe's layout convention is vertical: the next chain step goes
        // below the reference, even when the reference has a predecessor
        // (the predecessor sits above in a vertical chain; the old
        // "right of the predecessor" spot would sit beside it, breaking the
        // downward flow).
        JIPipeProject project = newProject();
        UUID compartmentUUID = onlyCompartmentUUID(project);
        JIPipeGraphNode predecessor = addNode(project, compartmentUUID, NARROW_NODE_ID, 0, 0);
        int referenceY = 10;
        JIPipeGraphNode reference = addNode(project, compartmentUUID, NARROW_NODE_ID, 0, referenceY);
        project.getGraph().connect(predecessor.getOutputSlots().get(0), reference.getInputSlots().get(0));

        PlacementSuggester.Suggestion suggestion = new PlacementSuggester()
                .suggest(project.getGraph(), compartmentUUID, newFootprint(),
                        project.getGraph().getAliasIdOf(reference), null);

        assertEquals(new GridPos(0, referenceY + NodeFootprintCache.FOOTPRINT_GRID_HEIGHT
                + PlacementValidator.HARD_BORDER_CELLS + 1), suggestion.pos(),
                "the suggestion must continue the chain below the reference");
        assertTrue(suggestion.reason().contains(project.getGraph().getAliasIdOf(reference)),
                "the reason must name the reference, got: " + suggestion.reason());
    }

    @Test
    void suggestsBelowTheReferenceEvenWithASuccessor() {
        // A successor right of the reference does not steer the default walk
        // sideways: the chain continues below the reference (an insertion
        // spot is the agent's explicit side choice).
        JIPipeProject project = newProject();
        UUID compartmentUUID = onlyCompartmentUUID(project);
        JIPipeGraphNode reference = addNode(project, compartmentUUID, NARROW_NODE_ID, 0, 0);
        // Placed safely right of the reference regardless of the measured
        // footprint width.
        JIPipeGraphNode successor = addNode(project, compartmentUUID, NARROW_NODE_ID, 3 * footprintWidth() + 4, 0);
        project.getGraph().connect(reference.getOutputSlots().get(0), successor.getInputSlots().get(0));

        PlacementSuggester.Suggestion suggestion = new PlacementSuggester()
                .suggest(project.getGraph(), compartmentUUID, newFootprint(),
                        project.getGraph().getAliasIdOf(reference), null);

        assertEquals(new GridPos(0, NodeFootprintCache.FOOTPRINT_GRID_HEIGHT
                + PlacementValidator.HARD_BORDER_CELLS + 1), suggestion.pos(),
                "the suggestion must continue the chain below the reference");
        assertTrue(suggestion.reason().contains(project.getGraph().getAliasIdOf(reference)),
                "the reason must name the reference, got: " + suggestion.reason());
    }

    @Test
    void fallsBackToBelowTheReference() {
        JIPipeProject project = newProject();
        UUID compartmentUUID = onlyCompartmentUUID(project);
        // No connections: the reference has no neighbor to anchor to.
        JIPipeGraphNode reference = addNode(project, compartmentUUID, NARROW_NODE_ID, 0, 0);

        PlacementSuggester.Suggestion suggestion = new PlacementSuggester()
                .suggest(project.getGraph(), compartmentUUID, newFootprint(),
                        project.getGraph().getAliasIdOf(reference), null);

        assertEquals(new GridPos(0, NodeFootprintCache.FOOTPRINT_GRID_HEIGHT + PlacementValidator.HARD_BORDER_CELLS + 1),
                suggestion.pos(), "without a connected neighbor the suggestion must go below the reference");
        assertTrue(suggestion.reason().contains(project.getGraph().getAliasIdOf(reference)),
                "the reason must name the reference, got: " + suggestion.reason());
    }

    @Test
    void skipsOccupiedRowsOutward() {
        JIPipeProject project = newProject();
        UUID compartmentUUID = onlyCompartmentUUID(project);
        JIPipeGraphNode reference = addNode(project, compartmentUUID, NARROW_NODE_ID, 0, 0);
        // Occupy the spot below the reference and the next free row after it:
        // the walk must step past both blockers row by row.
        int firstBlockerY = NodeFootprintCache.FOOTPRINT_GRID_HEIGHT + PlacementValidator.HARD_BORDER_CELLS + 1;
        addNode(project, compartmentUUID, NARROW_NODE_ID, 0, firstBlockerY);
        int secondBlockerY = firstBlockerY + NodeFootprintCache.FOOTPRINT_GRID_HEIGHT + PlacementValidator.HARD_BORDER_CELLS;
        addNode(project, compartmentUUID, NARROW_NODE_ID, 0, secondBlockerY);

        PlacementSuggester.Suggestion suggestion = new PlacementSuggester()
                .suggest(project.getGraph(), compartmentUUID, newFootprint(),
                        project.getGraph().getAliasIdOf(reference), null);

        int expectedY = secondBlockerY + NodeFootprintCache.FOOTPRINT_GRID_HEIGHT + PlacementValidator.HARD_BORDER_CELLS;
        assertEquals(new GridPos(0, expectedY), suggestion.pos(),
                "the walk must skip the occupied rows below the reference and land on the first free row");
        assertTrue(suggestion.reason().contains(project.getGraph().getAliasIdOf(reference)),
                "the reason must still name the reference, got: " + suggestion.reason());
        assertTrue(suggestion.reason().contains("free row"),
                "the reason must say that rows were skipped, got: " + suggestion.reason());
    }

    @Test
    void suggestFromContentEdgeInAnEmptyCompartment() {
        JIPipeProject project = newProject();
        UUID compartmentUUID = onlyCompartmentUUID(project);

        // No reference at all.
        PlacementSuggester.Suggestion withoutReference = new PlacementSuggester()
                .suggest(project.getGraph(), compartmentUUID, newFootprint(), null, null);
        assertEquals(new GridPos(1, 1), withoutReference.pos(),
                "an empty compartment must suggest the top left content spot");
        assertTrue(withoutReference.reason().contains("content edge"),
                "the reason must say it is the content edge, got: " + withoutReference.reason());

        // An unknown node id behaves like no reference.
        PlacementSuggester.Suggestion unknownReference = new PlacementSuggester()
                .suggest(project.getGraph(), compartmentUUID, newFootprint(), "no-such-node", null);
        assertEquals(new GridPos(1, 1), unknownReference.pos(),
                "an unknown reference must fall back to the content edge");
        assertTrue(unknownReference.reason().contains("content edge"),
                "the reason must say it is the content edge, got: " + unknownReference.reason());

        // A node without a stored location occupies nothing, so the content
        // bounds stay empty.
        JIPipeGraphNode unplaced = JIPipe.createNode(NARROW_NODE_ID);
        project.getGraph().insertNode(unplaced, compartmentUUID);
        PlacementSuggester.Suggestion withUnplacedNode = new PlacementSuggester()
                .suggest(project.getGraph(), compartmentUUID, newFootprint(), null, null);
        assertEquals(new GridPos(1, 1), withUnplacedNode.pos(),
                "an unplaced node must not move the content edge");
        assertTrue(withUnplacedNode.reason().contains("content edge"),
                "the reason must say it is the content edge, got: " + withUnplacedNode.reason());
    }

    @Test
    void suggestionIsAlwaysFree() {
        int width = footprintWidth();
        int border = PlacementValidator.HARD_BORDER_CELLS;

        // A -> reference -> successor, with every default candidate blocked:
        // right of the predecessor, left of the successor, and the row below
        // the reference all carry blockers, so the walk must land on the first
        // free row further down.
        JIPipeProject project = newProject();
        UUID compartmentUUID = onlyCompartmentUUID(project);
        JIPipeGraphNode predecessor = addNode(project, compartmentUUID, NARROW_NODE_ID, 0, 0);
        int referenceY = 20;
        JIPipeGraphNode reference = addNode(project, compartmentUUID, NARROW_NODE_ID, 0, referenceY);
        int successorX = 4 * width + 8;
        JIPipeGraphNode successor = addNode(project, compartmentUUID, NARROW_NODE_ID, successorX, 0);
        project.getGraph().connect(predecessor.getOutputSlots().get(0), reference.getInputSlots().get(0));
        project.getGraph().connect(reference.getOutputSlots().get(0), successor.getInputSlots().get(0));
        addNode(project, compartmentUUID, NARROW_NODE_ID, width + border + 1, 0);
        addNode(project, compartmentUUID, NARROW_NODE_ID, successorX - (width + border + 1), 0);
        int belowY = referenceY + NodeFootprintCache.FOOTPRINT_GRID_HEIGHT + border + 1;
        addNode(project, compartmentUUID, NARROW_NODE_ID, 0, belowY);

        PlacementValidator validator = new PlacementValidator(new NodeFootprintCache());
        PlacementSuggester.Suggestion suggestion = new PlacementSuggester()
                .suggest(project.getGraph(), compartmentUUID, newFootprint(),
                        project.getGraph().getAliasIdOf(reference), null);

        int expectedY = belowY + NodeFootprintCache.FOOTPRINT_GRID_HEIGHT + border;
        assertEquals(new GridPos(0, expectedY), suggestion.pos(),
                "with all default candidates blocked the walk must step down to the first free row");
        GridRect suggestedRect = new GridRect(suggestion.pos().x(), suggestion.pos().y(),
                newFootprint().width(), newFootprint().height());
        assertTrue(validator.validate(project.getGraph(), compartmentUUID, suggestedRect, false).free(),
                "the returned spot must be validator-free");

        // A preferred side takes the first candidate (here above the
        // reference) and the spot must still be free.
        PlacementSuggester.Suggestion above = new PlacementSuggester()
                .suggest(project.getGraph(), compartmentUUID, newFootprint(),
                        project.getGraph().getAliasIdOf(reference), "above");
        assertEquals(new GridPos(0, referenceY - (NodeFootprintCache.FOOTPRINT_GRID_HEIGHT + border + 1)), above.pos(),
                "the preferred side above must anchor at the reference");
        GridRect aboveRect = new GridRect(above.pos().x(), above.pos().y(),
                newFootprint().width(), newFootprint().height());
        assertTrue(validator.validate(project.getGraph(), compartmentUUID, aboveRect, false).free(),
                "the preferred-side spot must be validator-free");

        // The content edge of a non-empty compartment is free as well: the
        // first free ROW BELOW the placed nodes (JIPipe's vertical layout
        // convention - the UI's own auto-layout arranges layers as rows),
        // left-aligned with the content.
        JIPipeProject edgeProject = newProject();
        UUID edgeUUID = onlyCompartmentUUID(edgeProject);
        addNode(edgeProject, edgeUUID, NARROW_NODE_ID, 0, 0);
        PlacementSuggester.Suggestion contentEdge = new PlacementSuggester()
                .suggest(edgeProject.getGraph(), edgeUUID, newFootprint(), null, null);
        assertEquals(new GridPos(0,
                NodeFootprintCache.FOOTPRINT_GRID_HEIGHT + 2 * PlacementValidator.HARD_BORDER_CELLS), contentEdge.pos(),
                "the content edge must sit below the placed nodes, left-aligned with the content");
        assertTrue(contentEdge.reason().contains("below the placed nodes"),
                "the reason must say it continues below the content, got: " + contentEdge.reason());
        GridRect edgeRect = new GridRect(contentEdge.pos().x(), contentEdge.pos().y(),
                newFootprint().width(), newFootprint().height());
        assertTrue(validator.validate(edgeProject.getGraph(), edgeUUID, edgeRect, false).free(),
                "the content edge spot must be validator-free");
    }
}
