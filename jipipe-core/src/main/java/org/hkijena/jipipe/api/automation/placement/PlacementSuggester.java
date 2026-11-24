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

import org.hkijena.jipipe.api.data.JIPipeDataSlot;
import org.hkijena.jipipe.api.nodes.JIPipeGraph;
import org.hkijena.jipipe.api.nodes.JIPipeGraphNode;
import org.hkijena.jipipe.utils.StringUtils;

import java.awt.Dimension;
import java.awt.Point;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * The agent placement protocol's answer to "where should the node go": a
 * fixed deterministic walk from a reference node that returns the first FREE
 * spot (validator-confirmed) plus a human-readable reason.
 * <p>
 * The walk from the reference node (the <code>near</code> node of the
 * add/move operations): if the reference is fed by a predecessor, the spot
 * goes right of that predecessor (into the gap toward the reference, so the
 * agent can wire predecessor to the new node); else if the reference feeds a
 * successor, the spot goes left of that successor; else the spot goes below
 * the reference, stepping one row down past any occupied row (the walk never
 * gives up). A preferred side ("left", "right", "above", "below", the
 * operations' <code>{near, side}</code> parameter) takes the first candidate,
 * anchored at the reference itself; the rest of the order continues when that
 * candidate is occupied. Without a usable reference (none given, unknown id,
 * or no stored location) the spot goes to the compartment content's free
 * edge: right of the content bounds plus the border, top aligned with the
 * content start; (1, 1) when the content is empty.
 * <p>
 * The suggester suggests for ALGORITHM nodes: the tested rect is the given
 * footprint and only algorithm nodes can block it (a note may sit under an
 * algorithm node by convention). All spots are confirmed free by
 * {@link PlacementValidator} before they are returned. Ties (several
 * connected neighbors) break by alias sort, the
 * <code>ArrangeOperations</code> convention. The class is stateless apart
 * from the footprint cache and needs no EDT.
 */
public class PlacementSuggester {

    private final NodeFootprintCache footprintCache;
    private final PlacementValidator validator;

    /**
     * Creates a suggester with its own footprint cache and validator.
     */
    public PlacementSuggester() {
        this(new NodeFootprintCache());
    }

    /**
     * Creates a suggester backed by the given footprint cache. The internal
     * validator shares the cache, so callers can keep one cache per project
     * for both validation and suggestion.
     *
     * @param footprintCache the cache providing node footprints
     */
    public PlacementSuggester(NodeFootprintCache footprintCache) {
        this.footprintCache = footprintCache;
        this.validator = new PlacementValidator(footprintCache);
    }

    /**
     * Suggests the next free spot for a node with the given footprint.
     *
     * @param graph           the graph containing the compartment
     * @param compartmentUUID the compartment to suggest within
     * @param footprint       the footprint of the node to place in grid cells
     *                        (only the size is used)
     * @param nearNodeId      the reference node (alias id or UUID string), or
     *                        null for the content edge fallback
     * @param preferredSide   one of "left", "right", "above", "below", or
     *                        null for the default walk order
     * @return the free spot and a reason naming the anchor
     */
    public Suggestion suggest(JIPipeGraph graph, UUID compartmentUUID, GridRect footprint, String nearNodeId,
                              String preferredSide) {
        JIPipeGraphNode reference = resolveReference(graph, compartmentUUID, nearNodeId);
        if (reference != null) {
            Suggestion suggestion = walkFromReference(graph, compartmentUUID, footprint, reference, preferredSide);
            if (suggestion != null) {
                return suggestion;
            }
        }
        return suggestFromContentEdge(graph, compartmentUUID);
    }

    /**
     * Walks the fixed candidate order from the reference node and returns the
     * first free spot, or null if the reference cannot anchor a walk (no
     * stored location).
     */
    private Suggestion walkFromReference(JIPipeGraph graph, UUID compartmentUUID, GridRect footprint,
                                         JIPipeGraphNode reference, String preferredSide) {
        String compartmentKey = StringUtils.nullToEmpty(compartmentUUID);
        Point referenceLocation = reference.getNodeUILocationWithin(compartmentKey);
        if (referenceLocation == null) {
            // An unplaced reference has no rect to anchor to
            return null;
        }
        String referenceId = PlacementValidator.nodeIdOf(graph, reference);

        // The preferred side takes the first candidate, anchored at the
        // reference itself; an unknown side value is ignored.
        if (preferredSide != null) {
            GridPos pos = displace(reference, referenceLocation, preferredSide, footprint);
            if (pos != null && isFree(graph, compartmentUUID, pos, footprint)) {
                return new Suggestion(pos, sidePhrase(preferredSide) + " " + referenceId + " (requested side)");
            }
        }

        Set<JIPipeGraphNode> compartmentNodes = graph.getNodesWithinCompartment(compartmentUUID);

        // Right of the first predecessor: the predecessor feeds the reference,
        // so the new node goes into the gap toward the reference.
        List<JIPipeGraphNode> predecessors = sortedPlacedNeighbors(graph, compartmentUUID,
                predecessorsOf(graph, reference, compartmentNodes));
        if (!predecessors.isEmpty()) {
            JIPipeGraphNode predecessor = predecessors.get(0);
            Point location = predecessor.getNodeUILocationWithin(compartmentKey);
            int width = footprintCache.footprintOf(predecessor.getInfo()).width;
            GridPos pos = new GridPos(location.x + width + PlacementValidator.HARD_BORDER_CELLS + 1, location.y);
            if (isFree(graph, compartmentUUID, pos, footprint)) {
                return new Suggestion(pos, "right of " + PlacementValidator.nodeIdOf(graph, predecessor)
                        + ", which feeds " + referenceId);
            }
        }

        // Left of the first successor: the successor takes the reference's
        // output, so the new node goes into the gap toward the successor.
        List<JIPipeGraphNode> successors = sortedPlacedNeighbors(graph, compartmentUUID,
                successorsOf(graph, reference, compartmentNodes));
        if (!successors.isEmpty()) {
            JIPipeGraphNode successor = successors.get(0);
            Point location = successor.getNodeUILocationWithin(compartmentKey);
            GridPos pos = new GridPos(location.x - (footprint.width() + PlacementValidator.HARD_BORDER_CELLS + 1),
                    location.y);
            if (isFree(graph, compartmentUUID, pos, footprint)) {
                return new Suggestion(pos, "left of " + PlacementValidator.nodeIdOf(graph, successor)
                        + ", which takes " + referenceId + "'s output");
            }
        }

        // Below the reference, stepping one row down past every occupied row:
        // the compartment holds finitely many nodes, so a free row always exists.
        int y = referenceLocation.y + footprintCache.footprintOf(reference.getInfo()).height
                + PlacementValidator.HARD_BORDER_CELLS + 1;
        boolean skipped = false;
        while (true) {
            GridPos pos = new GridPos(referenceLocation.x, y);
            if (isFree(graph, compartmentUUID, pos, footprint)) {
                return new Suggestion(pos, skipped ? "below " + referenceId + ", first free row"
                        : "below " + referenceId);
            }
            skipped = true;
            y++;
        }
    }

    /**
     * Suggests the compartment content's free edge: right of the content
     * bounds (all algorithm nodes' occupied rects) plus the border, top
     * aligned with the content start; (1, 1) when no placed algorithm node
     * exists. The spot is free by construction: every occupied rect ends at
     * or before the bounds' right edge, so nothing can reach the candidate.
     */
    private Suggestion suggestFromContentEdge(JIPipeGraph graph, UUID compartmentUUID) {
        GridRect bounds = contentBounds(graph, compartmentUUID);
        if (bounds == null) {
            return new Suggestion(new GridPos(1, 1), "content edge of the compartment: no placed nodes yet");
        }
        GridPos pos = new GridPos(bounds.x() + bounds.width() + PlacementValidator.HARD_BORDER_CELLS,
                bounds.y() + PlacementValidator.HARD_BORDER_CELLS);
        return new Suggestion(pos, "content edge of the compartment: first free spot right of the placed nodes");
    }

    /**
     * Returns the union rect of all algorithm nodes' occupied rects (cached
     * footprint expanded by the hard border) within the compartment, or null
     * if no placed algorithm node exists. Notes never bound the content: the
     * suggester places algorithm nodes, and notes may sit under them.
     */
    private GridRect contentBounds(JIPipeGraph graph, UUID compartmentUUID) {
        String compartmentKey = StringUtils.nullToEmpty(compartmentUUID);
        boolean any = false;
        int left = 0;
        int top = 0;
        int right = 0;
        int bottom = 0;
        for (JIPipeGraphNode node : graph.getNodesWithinCompartment(compartmentUUID)) {
            if (PlacementValidator.isNote(node)) {
                continue;
            }
            Point location = node.getNodeUILocationWithin(compartmentKey);
            if (location == null) {
                continue;
            }
            Dimension footprint = footprintCache.footprintOf(node.getInfo());
            GridRect rect = new GridRect(location.x, location.y, footprint.width, footprint.height)
                    .expandedBy(PlacementValidator.HARD_BORDER_CELLS);
            if (!any) {
                left = rect.x();
                top = rect.y();
                right = rect.x() + rect.width();
                bottom = rect.y() + rect.height();
                any = true;
            } else {
                left = Math.min(left, rect.x());
                top = Math.min(top, rect.y());
                right = Math.max(right, rect.x() + rect.width());
                bottom = Math.max(bottom, rect.y() + rect.height());
            }
        }
        return any ? new GridRect(left, top, right - left, bottom - top) : null;
    }

    /**
     * Resolves the reference node: the node with the given alias id or UUID
     * string, provided it sits within the target compartment. Any other
     * input resolves to null (the content edge fallback).
     */
    private JIPipeGraphNode resolveReference(JIPipeGraph graph, UUID compartmentUUID, String nearNodeId) {
        JIPipeGraphNode node = graph.findNode(nearNodeId);
        if (node == null) {
            return null;
        }
        if (!graph.getNodesWithinCompartment(compartmentUUID).contains(node)) {
            return null;
        }
        return node;
    }

    /**
     * Returns the connected predecessors of the reference within the
     * compartment: the sources of its incoming slot connections. The same
     * edge traversal <code>ArrangeOperations.computeDepths</code> uses: self
     * loops and connections that leave the compartment are skipped.
     */
    private Set<JIPipeGraphNode> predecessorsOf(JIPipeGraph graph, JIPipeGraphNode reference,
                                                Set<JIPipeGraphNode> compartmentNodes) {
        Set<JIPipeGraphNode> predecessors = new HashSet<>();
        for (JIPipeDataSlot inputSlot : reference.getInputSlots()) {
            for (JIPipeDataSlot incomingSlot : graph.getInputIncomingSourceSlots(inputSlot)) {
                JIPipeGraphNode source = incomingSlot.getNode();
                if (source == reference || !compartmentNodes.contains(source)) {
                    continue;
                }
                predecessors.add(source);
            }
        }
        return predecessors;
    }

    /**
     * Returns the connected successors of the reference within the
     * compartment: the targets of its outgoing slot connections. The same
     * edge traversal <code>ArrangeOperations.computeDepths</code> uses: self
     * loops and connections that leave the compartment are skipped.
     */
    private Set<JIPipeGraphNode> successorsOf(JIPipeGraph graph, JIPipeGraphNode reference,
                                              Set<JIPipeGraphNode> compartmentNodes) {
        Set<JIPipeGraphNode> successors = new HashSet<>();
        for (JIPipeDataSlot outputSlot : reference.getOutputSlots()) {
            for (JIPipeDataSlot outgoingSlot : graph.getOutputOutgoingTargetSlots(outputSlot)) {
                JIPipeGraphNode target = outgoingSlot.getNode();
                if (target == reference || !compartmentNodes.contains(target)) {
                    continue;
                }
                successors.add(target);
            }
        }
        return successors;
    }

    /**
     * Filters the neighbors to those with a stored location (an unplaced
     * neighbor cannot anchor a spot) and sorts them deterministically: alias
     * id first, UUID string as tiebreaker (the
     * <code>ArrangeOperations</code> convention).
     */
    private List<JIPipeGraphNode> sortedPlacedNeighbors(JIPipeGraph graph, UUID compartmentUUID,
                                                        Set<JIPipeGraphNode> neighbors) {
        String compartmentKey = StringUtils.nullToEmpty(compartmentUUID);
        List<JIPipeGraphNode> sorted = new ArrayList<>();
        for (JIPipeGraphNode neighbor : neighbors) {
            if (neighbor.getNodeUILocationWithin(compartmentKey) != null) {
                sorted.add(neighbor);
            }
        }
        sorted.sort(Comparator.comparing((JIPipeGraphNode node) -> {
            String alias = graph.getAliasIdOf(node);
            return alias != null ? alias : String.valueOf(graph.getUUIDOf(node));
        }).thenComparing(node -> String.valueOf(graph.getUUIDOf(node))));
        return sorted;
    }

    /**
     * Returns the candidate spot for one of the four sides of the anchor
     * node, or null for an unknown side. "right" and "below" offset by the
     * anchor's extent plus the border and one clear cell; "left" and "above"
     * offset by the new node's extent (the candidate itself must fit between
     * the anchor and the spot) plus the border and one clear cell.
     */
    private GridPos displace(JIPipeGraphNode anchor, Point anchorLocation, String side, GridRect footprint) {
        Dimension anchorFootprint = footprintCache.footprintOf(anchor.getInfo());
        int border = PlacementValidator.HARD_BORDER_CELLS;
        return switch (side) {
            case "right" -> new GridPos(anchorLocation.x + anchorFootprint.width + border + 1, anchorLocation.y);
            case "left" -> new GridPos(anchorLocation.x - (footprint.width() + border + 1), anchorLocation.y);
            case "below" -> new GridPos(anchorLocation.x, anchorLocation.y + anchorFootprint.height + border + 1);
            case "above" -> new GridPos(anchorLocation.x, anchorLocation.y - (footprint.height() + border + 1));
            default -> null;
        };
    }

    /**
     * Returns the human-readable phrase for a side (only the four known
     * sides reach this method).
     */
    private static String sidePhrase(String side) {
        return switch (side) {
            case "left" -> "left of";
            case "right" -> "right of";
            case "above" -> "above";
            case "below" -> "below";
            default -> side;
        };
    }

    /**
     * Validates the candidate rect at the given spot for an algorithm node.
     */
    private boolean isFree(JIPipeGraph graph, UUID compartmentUUID, GridPos pos, GridRect footprint) {
        return validator.validate(graph, compartmentUUID,
                new GridRect(pos.x(), pos.y(), footprint.width(), footprint.height()), false).free();
    }

    /**
     * A placement suggestion: the free spot and a reason that names the
     * anchor ("right of cellpose-4x, which feeds node-12", "content edge of
     * the compartment: ...").
     *
     * @param pos    the top left grid cell for the node
     * @param reason why this spot was chosen
     */
    public record Suggestion(GridPos pos, String reason) {
    }
}
