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

package org.hkijena.jipipe.api.history.diff;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.hkijena.jipipe.api.history.JIPipeProjectHistoryJournal;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * The headless renderer of a {@link JIPipeProjectDelta} into the per-action summary strings the
 * reworked history dock and the cross-context preview dialog show. One line per changed aspect of
 * the delta, following the delta's own change order: the project graph's node changes, then its
 * edge changes, then the compartment graph's node and edge changes (within each list, the order
 * the differ produced; membership-only node moves are summed per destination, see below).
 * <p>
 * <b>Grammar (pinned by {@code JIPipeDeltaSummariesTest}).</b>
 * <ul>
 * <li>"Added node 'X'" / "Removed node 'X'" for a project-graph node addition / removal</li>
 * <li>"Changed parameter 'key' of node 'X'" for a node whose single changed field is a parameter</li>
 * <li>"Changed N parameters of node 'X'" for a node with two or more changed parameters</li>
 * <li>"Moved node 'X' to compartment 'B'" / "Moved N nodes to compartment 'B'" for membership-only
 * moves, the consecutive moves to one destination summed into a single line</li>
 * <li>"Connected 'X' to 'Y'" / "Disconnected 'X' from 'Y'" / "Changed connection between 'X' and
 * 'Y'" for edge additions, removals, and in-place changes (a metadata-only or flag-only change,
 * for example the "draw edge as elbow/line" toggle), in both the project graph (node names) and
 * the compartment graph (compartment names)</li>
 * <li>"Added compartment 'B'" / "Removed compartment 'B'" for compartment-graph node changes</li>
 * </ul>
 * Any other project-graph node change (a visibility-set-only change, a slot relabel, a metadata
 * edit) renders "Changed node 'X'". A changed compartment is classified the same way as a
 * changed node (a compartment is a node).
 * <p>
 * <b>Names.</b> A node's display name comes from its stored JSON when present
 * ({@code jipipe:node:name}, falling back to {@code jipipe:node-info-id}), else from the
 * {@link NameResolver}, else its UUID string. A compartment name comes from its stored JSON
 * ({@code jipipe:node:name}) or the resolver, else its UUID string. An edge endpoint that is not
 * a node change of the delta and whose name the resolver cannot supply renders its UUID string.
 * <p>
 * <b>Context grouping.</b> {@link #summarizeByContext} assigns every line to the compartment
 * contexts its change touches: a project-graph node change to its before- AND after-compartment
 * (via {@link JIPipeGraphState#compartmentOf(JsonNode)}), a project-graph edge change to the
 * compartments of both endpoints as readable from the delta (an endpoint that is not a node
 * change of the delta has no compartment in the delta, and the pinned resolver exposes no
 * compartments, so it is omitted), and a compartment-graph change (a node or an edge) to
 * {@link JIPipeProjectHistoryJournal#COMPARTMENTS_CONTEXT} plus the changed compartment UUIDs.
 * A compartment-less location (the default location) is not a context and is omitted. A line
 * that touches no context is grouped nowhere (it still appears in {@link #summarize}).
 * <p>
 * Pure and UI-free: the input delta is never modified, and the stored-JSON names are read without
 * a JIPipe instance (the resolver supplies the live names).
 *
 * @see JIPipeProjectDelta
 * @see JIPipeTreeDiff
 */
public final class JIPipeDeltaSummaries {

    /**
     * The structural top-level fields of a serialized node tree: everything the journal's
     * {@link JIPipeGraphDiffer} treats as a node structural field rather than a user parameter.
     * A changed parameter is a changed top-level field that is NOT in this set. The stamped
     * visibility field is structural: a visibility-set-only change is not a parameter change, so
     * it renders the generic "Changed node" line.
     */
    private static final Set<String> STRUCTURAL_FIELDS = Set.of(
            "jipipe:graph-compartment",
            "jipipe:alias-id",
            "jipipe:slot-configuration",
            "jipipe:metadata-v1",
            "jipipe:node-info-id",
            JIPipeGraphDiffer.VISIBLE_COMPARTMENTS_FIELD);

    /**
     * True if the given top-level field of a serialized node tree is a structural
     * field (everything the journal's {@link JIPipeGraphDiffer} treats as a node
     * structural field rather than a user parameter): a changed top-level field
     * outside this set is a parameter. The single source of this classification -
     * the time-machine dialog's aspect rendering asks this instead of keeping its
     * own copy.
     */
    public static boolean isStructuralField(String topLevel) {
        return topLevel != null && STRUCTURAL_FIELDS.contains(topLevel);
    }

    private JIPipeDeltaSummaries() {
    }

    /**
     * Resolves the display names of nodes and compartments the stored JSONs do not carry.
     * Implementations must never throw for an unknown id: they return null and the summarizer
     * falls back to the stored JSON, then to the id's string form.
     */
    public interface NameResolver {

        /**
         * @param nodeUuid the node UUID string
         * @return the display name of the node, or null when unknown
         */
        String nodeName(String nodeUuid);

        /**
         * @param compartmentUuid the compartment UUID
         * @return the name of the compartment, or null when unknown
         */
        String compartmentName(UUID compartmentUuid);
    }

    // ------------------------------------------------------------------
    // Public API
    // ------------------------------------------------------------------

    /**
     * Renders every summary line of the delta, in the delta's own change order.
     *
     * @param delta    the delta to summarize
     * @param resolver the name resolver for elements the stored JSONs do not name (may be null,
     *                 in which case the stored JSON and the id's string form are the only names)
     * @return the summary lines, unmodifiable, in change order
     */
    public static List<String> summarize(JIPipeProjectDelta delta, NameResolver resolver) {
        List<String> result = new ArrayList<>();
        for (Line line : allLines(delta, resolver)) {
            result.add(line.text);
        }
        return Collections.unmodifiableList(result);
    }

    /**
     * Renders every summary line of the delta and assigns each line to the compartment contexts
     * its change touches (see the class Javadoc for the per-change rules): a line touching
     * several contexts appears in every one of their groups.
     *
     * @param delta    the delta to summarize
     * @param resolver the name resolver for elements the stored JSONs do not name (may be null)
     * @return the groups, an unmodifiable map from context UUID to the unmodifiable list of that
     * context's summary lines (a line is repeated in every group it belongs to)
     */
    public static Map<UUID, List<String>> summarizeByContext(JIPipeProjectDelta delta, NameResolver resolver) {
        Map<UUID, List<String>> groups = new LinkedHashMap<>();
        for (Line line : allLines(delta, resolver)) {
            for (UUID context : line.contexts) {
                groups.computeIfAbsent(context, c -> new ArrayList<>()).add(line.text);
            }
        }
        Map<UUID, List<String>> result = new LinkedHashMap<>();
        for (Map.Entry<UUID, List<String>> entry : groups.entrySet()) {
            result.put(entry.getKey(), Collections.unmodifiableList(entry.getValue()));
        }
        return Collections.unmodifiableMap(result);
    }

    // ------------------------------------------------------------------
    // Line building
    // ------------------------------------------------------------------

    /**
     * One summary line with the (non-null) compartment contexts its change touches.
     */
    private record Line(String text, Set<UUID> contexts) {
    }

    /**
     * A membership-only node move, carried into the move buffer until the destination changes or
     * the node list ends.
     */
    private record MovedNode(String name, UUID destination, Set<UUID> contexts) {
    }

    /**
     * Builds every line of the delta in change order. The project graph's node changes are
     * rendered first, with consecutive membership-only moves to one destination summed into a
     * single line (the "Moved N nodes" grammar), then the project graph's edge changes, then the
     * compartment graph's node changes, then the compartment graph's edge changes.
     */
    private static List<Line> allLines(JIPipeProjectDelta delta, NameResolver resolver) {
        List<Line> lines = new ArrayList<>();
        JIPipeGraphDelta graph = delta.getGraph();
        Map<String, JsonNode> projectNodeTrees = nodeTreesOf(graph.getNodeChanges());

        MoveBuffer moveBuffer = null;
        for (JIPipeGraphElementChange change : graph.getNodeChanges()) {
            MovedNode move = asMove(change, resolver);
            if (move != null && (moveBuffer == null || moveBuffer.destination.equals(move.destination()))) {
                moveBuffer = moveBuffer == null ? new MoveBuffer(move, resolver) : moveBuffer.add(move);
            } else {
                if (moveBuffer != null) {
                    lines.add(moveBuffer.flush());
                    moveBuffer = null;
                }
                if (move != null) {
                    moveBuffer = new MoveBuffer(move, resolver);
                } else {
                    lines.addAll(plainNodeLines(change, resolver));
                }
            }
        }
        if (moveBuffer != null) {
            lines.add(moveBuffer.flush());
        }

        for (JIPipeGraphElementChange change : graph.getEdgeChanges()) {
            lines.addAll(projectEdgeLines(change, projectNodeTrees, resolver));
        }

        JIPipeGraphDelta compartmentGraph = delta.getCompartmentGraph();
        Map<String, JsonNode> compartmentNodeTrees = nodeTreesOf(compartmentGraph.getNodeChanges());
        for (JIPipeGraphElementChange change : compartmentGraph.getNodeChanges()) {
            lines.addAll(compartmentNodeLines(change, resolver));
        }
        for (JIPipeGraphElementChange change : compartmentGraph.getEdgeChanges()) {
            lines.addAll(compartmentEdgeLines(change, compartmentNodeTrees, resolver));
        }
        return lines;
    }

    /**
     * The stored node trees of a delta's node changes: the after-tree for an Added change, the
     * before-tree for a Removed change, either for a Changed one. Unchanged nodes are absent, so
     * the resolver supplies their names.
     */
    private static Map<String, JsonNode> nodeTreesOf(List<JIPipeGraphElementChange> changes) {
        Map<String, JsonNode> trees = new LinkedHashMap<>();
        for (JIPipeGraphElementChange change : changes) {
            JsonNode tree = storedSide(change);
            if (tree != null) {
                trees.put(change.getKey(), tree);
            }
        }
        return trees;
    }

    /**
     * The side of a change that holds the element's serialized tree: the after-tree for an Added
     * change, the before-tree for a Removed change, either (after first) for a Changed one.
     */
    private static JsonNode storedSide(JIPipeGraphElementChange change) {
        switch (change.getType()) {
            case Added:
                return change.getAfter();
            case Removed:
                return change.getBefore();
            default:
                return change.getAfter() != null ? change.getAfter() : change.getBefore();
        }
    }

    /**
     * The membership-only move of one node change, or null: a Changed node whose before and after
     * trees differ ONLY in the compartment field (every other field, structural and parameter,
     * is equal). The move's name comes from the after-tree, and its contexts are the before- and
     * after-compartments.
     */
    private static MovedNode asMove(JIPipeGraphElementChange change, NameResolver resolver) {
        if (change.getType() != JIPipeGraphElementChange.Type.Changed) {
            return null;
        }
        JsonNode before = change.getBefore();
        JsonNode after = change.getAfter();
        UUID beforeCompartment = JIPipeGraphState.compartmentOf(before);
        UUID afterCompartment = JIPipeGraphState.compartmentOf(after);
        if (Objects.equals(beforeCompartment, afterCompartment) || !isMembershipOnly(before, after)) {
            return null;
        }
        String name = nameOfNode(after, change.getKey(), resolver);
        Set<UUID> contexts = nonNull(beforeCompartment, afterCompartment);
        return new MovedNode(name, afterCompartment, contexts);
    }

    /**
     * The lines of one project-graph node change that is NOT a membership-only move: Added /
     * Removed render one line each; a Changed node is classified by the tree diff of its stored
     * trees (a parameter change or the generic fallback).
     */
    private static List<Line> plainNodeLines(JIPipeGraphElementChange change, NameResolver resolver) {
        JsonNode tree = storedSide(change);
        String name = nameOfNode(tree, change.getKey(), resolver);
        switch (change.getType()) {
            case Added:
                return List.of(new Line("Added node '" + name + "'", nonNull(JIPipeGraphState.compartmentOf(tree))));
            case Removed:
                return List.of(new Line("Removed node '" + name + "'", nonNull(JIPipeGraphState.compartmentOf(tree))));
            default:
                Set<UUID> contexts = nonNull(
                        JIPipeGraphState.compartmentOf(change.getBefore()),
                        JIPipeGraphState.compartmentOf(tree));
                return List.of(new Line(changedNodeText(change, name), contexts));
        }
    }

    /**
     * The text of one Changed node that is not a move, from the tree diff of its stored trees:
     * exactly one changed parameter renders "Changed parameter 'key' of node 'X'", two or more
     * changed parameters render "Changed N parameters of node 'X'", and no changed parameter
     * (a visibility-set-only change, a slot relabel, a metadata edit) renders the generic
     * "Changed node 'X'".
     */
    private static String changedNodeText(JIPipeGraphElementChange change, String name) {
        List<String> parameterKeys = changedParameterKeys(
                JIPipeTreeDiff.diffTrees(change.getBefore(), change.getAfter()));
        if (parameterKeys.size() == 1) {
            return "Changed parameter '" + parameterKeys.get(0) + "' of node '" + name + "'";
        }
        if (parameterKeys.size() >= 2) {
            return "Changed " + parameterKeys.size() + " parameters of node '" + name + "'";
        }
        return "Changed node '" + name + "'";
    }

    /**
     * The lines of one project-graph edge change: an Added edge renders "Connected 'X' to 'Y'",
     * a Removed edge renders "Disconnected 'X' from 'Y'", and a Changed edge (a metadata-only or
     * flag-only change, for example the "draw edge as elbow/line" toggle) renders "Changed
     * connection between 'X' and 'Y'". The endpoints' names come from the delta's stored trees
     * when the endpoint is a node change of the delta, else from the resolver, else from the
     * UUID string; the contexts are the compartments readable from the delta for the endpoints.
     */
    private static List<Line> projectEdgeLines(JIPipeGraphElementChange change, Map<String, JsonNode> nodeTrees,
                                               NameResolver resolver) {
        String[] endpoints = parseEdgeKey(change.getKey());
        if (endpoints == null) {
            return List.of();
        }
        String sourceName = nameOfNode(nodeTrees.get(endpoints[0]), endpoints[0], resolver);
        String targetName = nameOfNode(nodeTrees.get(endpoints[1]), endpoints[1], resolver);
        Set<UUID> contexts = nonNull(
                JIPipeGraphState.compartmentOf(nodeTrees.get(endpoints[0])),
                JIPipeGraphState.compartmentOf(nodeTrees.get(endpoints[1])));
        String text;
        switch (change.getType()) {
            case Added:
                text = "Connected '" + sourceName + "' to '" + targetName + "'";
                break;
            case Removed:
                text = "Disconnected '" + sourceName + "' from '" + targetName + "'";
                break;
            default:
                text = "Changed connection between '" + sourceName + "' and '" + targetName + "'";
                break;
        }
        return List.of(new Line(text, contexts));
    }

    /**
     * The lines of one compartment-graph node change: Added renders "Added compartment 'B'",
     * Removed renders "Removed compartment 'B'", and Changed is classified exactly like a
     * project-graph node change (a compartment is a node, so a compartment rename renders
     * "Changed parameter 'jipipe:node:name' of node 'B'" and an otherwise-changed compartment
     * renders "Changed node 'B'"). The change key IS the compartment UUID; the contexts are
     * COMPARTMENTS_CONTEXT plus that UUID.
     */
    private static List<Line> compartmentNodeLines(JIPipeGraphElementChange change, NameResolver resolver) {
        UUID compartmentUuid;
        try {
            compartmentUuid = UUID.fromString(change.getKey());
        } catch (IllegalArgumentException e) {
            return List.of();
        }
        String name = nameOfCompartment(storedSide(change), compartmentUuid, resolver);
        Set<UUID> contexts = nonNull(JIPipeProjectHistoryJournal.COMPARTMENTS_CONTEXT, compartmentUuid);
        String text;
        switch (change.getType()) {
            case Added:
                text = "Added compartment '" + name + "'";
                break;
            case Removed:
                text = "Removed compartment '" + name + "'";
                break;
            default:
                text = changedNodeText(change, name);
                break;
        }
        return List.of(new Line(text, contexts));
    }

    /**
     * The lines of one compartment-graph edge change: an Added edge renders "Connected 'A' to
     * 'B'", a Removed edge renders "Disconnected 'A' from 'B'", and a Changed edge renders
     * "Changed connection between 'A' and 'B'" (the endpoints are the two compartments; the
     * change key IS the edge key, so its endpoints are compartment UUIDs). The names come from
     * the delta's stored trees when the compartment is a node change of the delta, else from the
     * resolver, else from the UUID string; the contexts are COMPARTMENTS_CONTEXT plus both
     * endpoint compartment UUIDs.
     */
    private static List<Line> compartmentEdgeLines(JIPipeGraphElementChange change, Map<String, JsonNode> compartmentNodeTrees,
                                                   NameResolver resolver) {
        String[] endpoints = parseEdgeKey(change.getKey());
        if (endpoints == null) {
            return List.of();
        }
        UUID sourceUuid = parseUuidOrNull(endpoints[0]);
        UUID targetUuid = parseUuidOrNull(endpoints[1]);
        String sourceName = nameOfCompartment(compartmentNodeTrees.get(endpoints[0]), sourceUuid, resolver);
        String targetName = nameOfCompartment(compartmentNodeTrees.get(endpoints[1]), targetUuid, resolver);
        Set<UUID> contexts = nonNull(
                JIPipeProjectHistoryJournal.COMPARTMENTS_CONTEXT,
                sourceUuid,
                targetUuid);
        String text;
        switch (change.getType()) {
            case Added:
                text = "Connected '" + sourceName + "' to '" + targetName + "'";
                break;
            case Removed:
                text = "Disconnected '" + sourceName + "' from '" + targetName + "'";
                break;
            default:
                text = "Changed connection between '" + sourceName + "' and '" + targetName + "'";
                break;
        }
        return List.of(new Line(text, contexts));
    }

    // ------------------------------------------------------------------
    // Move buffer
    // ------------------------------------------------------------------

    /**
     * The accumulator of consecutive membership-only moves to one destination: the buffered
     * moves render as a single line, "Moved node 'X' to compartment 'B'" for one node or
     * "Moved N nodes to compartment 'B'" for several, grouped under the union of the buffered
     * moves' contexts.
     */
    private static final class MoveBuffer {

        private final UUID destination;
        private final NameResolver resolver;
        private final List<MovedNode> moves = new ArrayList<>();

        private MoveBuffer(MovedNode move, NameResolver resolver) {
            this.destination = move.destination();
            this.resolver = resolver;
            moves.add(move);
        }

        private MoveBuffer add(MovedNode move) {
            moves.add(move);
            return this;
        }

        private Line flush() {
            String destinationName = nameOfCompartment(null, destination, resolver);
            String text;
            if (moves.size() == 1) {
                text = "Moved node '" + moves.get(0).name() + "' to compartment '" + destinationName + "'";
            } else {
                text = "Moved " + moves.size() + " nodes to compartment '" + destinationName + "'";
            }
            Set<UUID> contexts = new LinkedHashSet<>();
            for (MovedNode move : moves) {
                contexts.addAll(move.contexts());
            }
            return new Line(text, contexts);
        }
    }

    // ------------------------------------------------------------------
    // Name, key, and field helpers
    // ------------------------------------------------------------------

    /**
     * The top-level parameter keys of one node tree that differ between the before and after
     * trees, in the tree diff's field order: every changed top-level field that is not a
     * structural field (the {@link #STRUCTURAL_FIELDS} set), de-duplicated (a
     * {@link LinkedHashSet} preserves the first-seen order without a repeated membership scan).
     */
    private static List<String> changedParameterKeys(List<JIPipeTreeDiff.Entry> entries) {
        Set<String> keys = new LinkedHashSet<>();
        for (JIPipeTreeDiff.Entry entry : entries) {
            String path = entry.getPath();
            if (path.isEmpty()) {
                continue;
            }
            int dot = path.indexOf('.');
            String topLevel = dot < 0 ? path : path.substring(0, dot);
            if (!isStructuralField(topLevel)) {
                keys.add(topLevel);
            }
        }
        return new ArrayList<>(keys);
    }

    /**
     * True if two node trees differ ONLY in the compartment field (a membership-only move; every
     * other field, structural and parameter, is equal, and the stamped visibility set is part of
     * the trees, so a move that also changed visibility is not membership-only).
     */
    private static boolean isMembershipOnly(JsonNode before, JsonNode after) {
        return withoutField(before, JIPipeGraphState.COMPARTMENT_FIELD)
                .equals(withoutField(after, JIPipeGraphState.COMPARTMENT_FIELD));
    }

    /**
     * Returns a copy of the node tree without the given field, or the tree itself if it does not
     * carry the field (a null tree is returned as null).
     */
    private static JsonNode withoutField(JsonNode tree, String field) {
        if (tree == null || !tree.has(field)) {
            return tree;
        }
        ObjectNode copy = (ObjectNode) tree.deepCopy();
        copy.remove(field);
        return copy;
    }

    /**
     * The display name of a node from its stored tree, falling back to the resolver, then to the
     * UUID string: the {@code jipipe:node:name} parameter when present and non-empty, else the
     * {@code jipipe:node-info-id}, else the resolver's name, else the UUID string.
     */
    private static String nameOfNode(JsonNode tree, String uuid, NameResolver resolver) {
        if (tree != null) {
            JsonNode name = tree.get("jipipe:node:name");
            if (name != null && name.isTextual() && !name.asText().isEmpty()) {
                return name.asText();
            }
            JsonNode infoId = tree.get("jipipe:node-info-id");
            if (infoId != null && infoId.isTextual() && !infoId.asText().isEmpty()) {
                return infoId.asText();
            }
        }
        if (resolver != null) {
            String resolved = resolver.nodeName(uuid);
            if (resolved != null) {
                return resolved;
            }
        }
        return uuid;
    }

    /**
     * The display name of a compartment from its stored tree (the {@code jipipe:node:name}
     * parameter of the compartment node), falling back to the resolver, then to the UUID string.
     */
    private static String nameOfCompartment(JsonNode tree, UUID compartmentUuid, NameResolver resolver) {
        if (tree != null) {
            JsonNode name = tree.get("jipipe:node:name");
            if (name != null && name.isTextual() && !name.asText().isEmpty()) {
                return name.asText();
            }
        }
        if (resolver != null && compartmentUuid != null) {
            String resolved = resolver.compartmentName(compartmentUuid);
            if (resolved != null) {
                return resolved;
            }
        }
        return compartmentUuid == null ? "" : compartmentUuid.toString();
    }

    /**
     * Parses a UUID string, returning null instead of throwing for a malformed value (an edge
     * endpoint that is not a UUID renders the UUID string via the name helpers' fallback).
     */
    private static UUID parseUuidOrNull(String value) {
        try {
            return UUID.fromString(value);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /**
     * The two endpoint node UUID strings of an edge key
     * ({@code <srcNodeUuid>|<srcSlot>-><tgtNodeUuid>|<tgtSlot>}) as a 2-element array
     * ({@code [0] = source, [1] = target}), or null for a malformed key (an unparseable edge
     * renders no line).
     */
    private static String[] parseEdgeKey(String edgeKey) {
        int arrow = edgeKey.indexOf("->");
        int sourcePipe = edgeKey.indexOf('|');
        int targetPipe = arrow >= 0 ? edgeKey.indexOf('|', arrow + 2) : -1;
        if (arrow < 0 || sourcePipe < 0 || targetPipe < arrow + 1) {
            return null;
        }
        return new String[]{
                edgeKey.substring(0, sourcePipe),
                edgeKey.substring(arrow + 2, targetPipe)
        };
    }

    /**
     * The set of the given compartment UUIDs with nulls dropped (the default location is not a
     * context), in argument order.
     */
    private static Set<UUID> nonNull(UUID... contexts) {
        Set<UUID> result = new LinkedHashSet<>();
        for (UUID context : contexts) {
            if (context != null) {
                result.add(context);
            }
        }
        return result;
    }
}
