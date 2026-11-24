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

import org.hkijena.jipipe.api.nodes.JIPipeGraph;
import org.hkijena.jipipe.api.nodes.JIPipeGraphNode;
import org.hkijena.jipipe.api.nodes.annotation.JIPipeGraphCanvasNote;
import org.hkijena.jipipe.plugins.core.nodes.JIPipeCommentNode;
import org.hkijena.jipipe.utils.StringUtils;

import java.awt.Dimension;
import java.awt.Point;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * The geometry truth of the agent placement protocol: decides whether a
 * tested grid spot is free.
 * An algorithm node occupies its {@link NodeFootprintCache} footprint at its
 * stored location, expanded by the hard {@link #HARD_BORDER_CELLS}-cell
 * border (the expansion is inclusive: touching the border already collides).
 * Notes (text-box canvas notes and comment nodes, the same set
 * <code>ArrangeOperations</code> excludes from the layout) are validated only
 * against other notes: a note candidate ignores algorithm nodes and vice
 * versa, and note-vs-note uses the unexpanded rects. A text-box note's rect
 * is its declared grid-width/grid-height; a comment node's rect comes from
 * the footprint cache. Nodes without a stored location in the target
 * compartment have no placed rect and never block.
 * This class is thread-safe as long as the underlying footprint cache is
 * (which it is: {@link NodeFootprintCache} synchronizes measurements); the
 * verdict path itself is stateless and needs no EDT.
 */
public class PlacementValidator {

    /**
     * The hard border around every algorithm node, in grid cells.
     * The occupied rect is the footprint expanded by this many cells, and the
     * expansion is inclusive: a candidate that only touches the border already
     * collides.
     */
    public static final int HARD_BORDER_CELLS = 1;

    private final NodeFootprintCache footprintCache;

    /**
     * Creates a validator with its own footprint cache.
     */
    public PlacementValidator() {
        this(new NodeFootprintCache());
    }

    /**
     * Creates a validator backed by the given footprint cache.
     *
     * @param footprintCache the cache providing node footprints
     */
    public PlacementValidator(NodeFootprintCache footprintCache) {
        this.footprintCache = footprintCache;
    }

    /**
     * Validates the candidate rect against the occupants of the compartment.
     *
     * @param graph           the graph containing the compartment
     * @param compartmentUUID the compartment to validate within
     * @param candidate       the tested rect in grid cells
     * @param candidateIsNote if the candidate is a note (then only other notes
     *                        block); if false, only algorithm nodes block
     * @return the verdict: free, or colliding with the list of occupants
     */
    public Verdict validate(JIPipeGraph graph, UUID compartmentUUID, GridRect candidate, boolean candidateIsNote) {
        List<Occupant> occupants = new ArrayList<>();
        for (JIPipeGraphNode node : graph.getNodesWithinCompartment(compartmentUUID)) {
            boolean nodeIsNote = isNote(node);
            if (nodeIsNote != candidateIsNote) {
                continue;
            }
            Point location = node.getNodeUILocationWithin(StringUtils.nullToEmpty(compartmentUUID));
            if (location == null) {
                continue;
            }
            GridRect rect = nodeIsNote ? noteRect(node, location) : algorithmRect(node, location);
            if (candidate.intersects(rect)) {
                occupants.add(new Occupant(nodeIdOf(graph, node), rect));
            }
        }
        return new Verdict(occupants.isEmpty(), occupants);
    }

    /**
     * Returns if the node counts as a note for the validation. This is the
     * same exclusion <code>ArrangeOperations</code> applies: canvas notes and
     * comment nodes are notes, everything else is an algorithm node.
     * Package-visible so the suggester reuses the same classification for the
     * compartment content bounds.
     *
     * @param node the node
     * @return if the node is a note
     */
    static boolean isNote(JIPipeGraphNode node) {
        return node instanceof JIPipeGraphCanvasNote || node instanceof JIPipeCommentNode;
    }

    /**
     * Returns the unexpanded occupied rect of a note.
     *
     * @param node     the note node
     * @param location the stored grid location
     * @return the occupied rect
     */
    private GridRect noteRect(JIPipeGraphNode node, Point location) {
        if (node instanceof JIPipeGraphCanvasNote canvasNote) {
            // Text-box notes declare their footprint themselves
            return new GridRect(location.x, location.y, canvasNote.getGridWidth(), canvasNote.getGridHeight());
        }
        Dimension footprint = footprintCache.footprintOf(node.getInfo());
        return new GridRect(location.x, location.y, footprint.width, footprint.height);
    }

    /**
     * Returns the occupied rect of an algorithm node: the cached footprint
     * expanded by the hard border.
     *
     * @param node     the algorithm node
     * @param location the stored grid location
     * @return the occupied rect
     */
    private GridRect algorithmRect(JIPipeGraphNode node, Point location) {
        Dimension footprint = footprintCache.footprintOf(node.getInfo());
        return new GridRect(location.x, location.y, footprint.width, footprint.height).expandedBy(HARD_BORDER_CELLS);
    }

    /**
     * Returns the display id of a node: the graph's alias id, falling back to
     * the UUID string (the same convention <code>ArrangeOperations</code> uses).
     * Package-visible so the suggester names anchors the same way.
     *
     * @param graph the graph owning the node
     * @param node  the node
     * @return the node id
     */
    static String nodeIdOf(JIPipeGraph graph, JIPipeGraphNode node) {
        String alias = graph.getAliasIdOf(node);
        return alias != null ? alias : String.valueOf(graph.getUUIDOf(node));
    }

    /**
     * The result of a validation.
     *
     * @param free      if the tested spot is free
     * @param occupants the blocking occupants (empty if free)
     */
    public record Verdict(boolean free, List<Occupant> occupants) {
        public Verdict {
            occupants = List.copyOf(occupants);
        }
    }

    /**
     * A node blocking the tested spot.
     *
     * @param nodeId the node's alias id (or UUID string as a fallback)
     * @param rect   the occupied rect that intersects the candidate
     */
    public record Occupant(String nodeId, GridRect rect) {
    }
}
