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
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.hkijena.jipipe.utils.json.JsonUtils;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

/**
 * The diff computation of the state-diff journal: compares two captured
 * {@link JIPipeGraphState} (or {@link JIPipeProjectState}) snapshots and
 * reports the whole-element delta between them.
 * <p>
 * The diff is a per-key map difference with deep {@code equals} on the
 * serialized element states: a key only in the before state is Removed, a key
 * only in the after state is Added, a key in both whose serialized states
 * differ is Changed, and an unchanged element produces no entry (it costs
 * nothing, so the delta size is the size of the mutation, not of the graph).
 * Edge records include the {@code user-can-disconnect} flag, so a change of
 * that flag alone is an edge Changed.
 * <p>
 * <b>Visibility sets.</b> The per-node visibility sets are not part of the
 * serialized node JSON on disk, but a visibility-set-only mutation must not
 * diff to empty (the apply layer distinguishes a visibility-only node change
 * and handles it in place). The differ therefore stamps the set of the
 * captured {@link JIPipeGraphState#getVisibilitySets()} into a
 * {@code jipipe:visible-compartments} array field (compartment UUID strings,
 * sorted) of the node trees it stores in the delta, before comparing them.
 * The stamp is inert for the apply layer: {@code fromJson} of a node reads
 * only the fields it knows, so the extra field is ignored there.
 * <p>
 * The retained instance of a removed node is not part of the diff: the
 * journal captures it from the live graph when it closes an entry.
 * <p>
 * <b>Fold and validation.</b> {@link #fold(JIPipeProjectState, JIPipeProjectDelta, boolean)}
 * applies a delta to a serialized state (pure: new state, inputs untouched, no graph;
 * changed nodes take the stamped visibility set of their stored tree, unchanged nodes
 * carry the input state's set over, removed nodes drop theirs);
 * {@link #validate(JIPipeProjectState, JIPipeProjectDelta, boolean)} and
 * {@link #validateChain(JIPipeProjectState, List)} check a delta (or chain of them)
 * against a captured live state refusal-first: the presence expectations only (forward
 * Added / inverse Removed require the element absent, forward Removed / inverse Added
 * present, Changed present without a content comparison, because the apply force-sets
 * the stored state), then the compartment-orphan check (a live node that is still a
 * member of a compartment the delta removes refuses with the pinned "would hide
 * nodes" string), then the structural soundness of the folded state (compartment
 * existence per node, edge endpoints present). Everything else refuses with
 * {@link #GENERIC_REFUSAL}.
 */
public final class JIPipeGraphDiffer {

    /**
     * The field the visibility set is stamped into on the node trees stored in a delta.
     */
    public static final String VISIBLE_COMPARTMENTS_FIELD = "jipipe:visible-compartments";

    /**
     * The generic refusal string of the fold validation: a delta (or a step of a chain)
     * whose presence expectations or the structural soundness of its folded result are
     * not met.
     */
    public static final String GENERIC_REFUSAL = "the entry's changes do not match the current state anymore";

    private JIPipeGraphDiffer() {
    }

    /**
     * Computes the delta of one graph between two captured states.
     *
     * @param before the earlier state
     * @param after  the later state
     * @return the delta, empty if the states hold the same elements in the
     * same serialized form (including visibility sets)
     */
    public static JIPipeGraphDelta diff(JIPipeGraphState before, JIPipeGraphState after) {
        return new JIPipeGraphDelta(
                diffNodes(before.getNodeStates(), before.getVisibilitySets(), after.getNodeStates(), after.getVisibilitySets()),
                diffRecords(before.getEdgeStates(), after.getEdgeStates(), JIPipeGraphElementChange.ElementKind.Edge));
    }

    /**
     * Computes the delta of one project between two captured states: the
     * graph delta and the compartment-graph delta.
     *
     * @param before the earlier state
     * @param after  the later state
     * @return the project delta
     */
    public static JIPipeProjectDelta diff(JIPipeProjectState before, JIPipeProjectState after) {
        return new JIPipeProjectDelta(
                diff(before.getGraph(), after.getGraph()),
                diff(before.getCompartmentGraph(), after.getCompartmentGraph()));
    }

    /**
     * One step of a chain folded by {@link #validateChain(JIPipeProjectState, List)}: the
     * delta to apply and whether to apply it forward (the after-states) or inverse (the
     * before-states).
     */
    public static class ChainStep {
        /**
         * The delta of the step.
         */
        public final JIPipeProjectDelta delta;
        /**
         * True if the step applies the delta forward (the after-states), false if it
         * applies it inverse (the before-states).
         */
        public final boolean forward;

        /**
         * Creates a chain step.
         *
         * @param delta   the delta of the step
         * @param forward true to apply it forward, false to apply it inverse
         */
        public ChainStep(JIPipeProjectDelta delta, boolean forward) {
            this.delta = delta;
            this.forward = forward;
        }
    }

    /**
     * Folds a delta over a captured project state: returns a new state with the delta's
     * element states applied to the node and edge maps of both graphs (forward = the
     * after-states, inverse = the before-states), the visibility sets of the nodes the
     * delta changes taken from the folded node trees (the stamped
     * {@code jipipe:visible-compartments} field, field absence = empty set), unchanged
     * nodes carrying the input state's sets over, and removed nodes dropping theirs.
     * Pure: the input state and the input delta are never modified, no element tree is
     * shared between the result and either of them, and no graph is touched.
     *
     * @param state   the state to fold over
     * @param delta   the delta to apply
     * @param forward true to apply the delta forward (the after-states), false to apply it
     * inverse (the before-states)
     * @return the new state, the delta applied
     */
    public static JIPipeProjectState fold(JIPipeProjectState state, JIPipeProjectDelta delta, boolean forward) {
        return new JIPipeProjectState(
                foldGraph(state.getGraph(), delta.getGraph(), forward),
                foldGraph(state.getCompartmentGraph(), delta.getCompartmentGraph(), forward));
    }

    /**
     * Validates a delta against a captured project state, refusal-first, in the same
     * per-step order as {@link #validateChain(JIPipeProjectState, List)}: first the
     * PRESENCE expectations of every change (forward Added / inverse Removed require the
     * element absent from the live state; forward Removed / inverse Added require it
     * present; Changed requires it present, without comparing its content - the apply
     * force-sets the stored state, so an intervening edit of the same element is
     * deliberately not a refusal); then the compartment-orphan check on the folded state
     * (a live node that is still a member of a compartment the delta removes refuses
     * with the pinned "would hide nodes" string, named by the compartment's stored name);
     * then the structural soundness of the folded state (every node's compartment exists
     * in the folded compartment graph or is null, every edge's endpoints exist in the
     * folded node map).
     *
     * @param liveState the captured live state to validate against
     * @param delta     the delta to validate
     * @param forward   true to validate the forward application, false the inverse one
     * @return null if the delta is applicable, otherwise the refusal reason
     */
    public static String validate(JIPipeProjectState liveState, JIPipeProjectDelta delta, boolean forward) {
        return validateChain(liveState, List.of(new ChainStep(delta, forward)));
    }

    /**
     * Validates a chain of deltas against a captured project state: folds the steps in
     * order, each validated against the state the previous step folded to, and returns the
     * first violation (the first failing step wins).
     *
     * @param liveState the captured live state to validate against
     * @param chain     the steps to fold in order
     * @return null if the whole chain is applicable, otherwise the refusal reason of the
     * first failing step
     */
    public static String validateChain(JIPipeProjectState liveState, List<ChainStep> chain) {
        JIPipeProjectState current = liveState;
        for (ChainStep step : chain) {
            if (!presenceExpectationsMet(current, step.delta, step.forward)) {
                return GENERIC_REFUSAL;
            }
            JIPipeProjectState folded = fold(current, step.delta, step.forward);
            String orphanRefusal = compartmentOrphanRefusal(step.delta, step.forward, folded);
            if (orphanRefusal != null) {
                return orphanRefusal;
            }
            if (!structurallySound(folded)) {
                return GENERIC_REFUSAL;
            }
            current = folded;
        }
        return null;
    }

    /**
     * Compares the node maps of two states. Each node tree stored in the
     * delta is stamped with the {@code jipipe:visible-compartments} field of
     * its captured visibility set before it is compared (see the class
     * Javadoc), so a visibility-set-only mutation is a node Changed.
     */
    private static List<JIPipeGraphElementChange> diffNodes(Map<String, JsonNode> beforeNodes,
                                                            Map<String, Set<UUID>> beforeVisibility,
                                                            Map<String, JsonNode> afterNodes,
                                                            Map<String, Set<UUID>> afterVisibility) {
        List<JIPipeGraphElementChange> changes = new ArrayList<>();
        for (Map.Entry<String, JsonNode> beforeEntry : beforeNodes.entrySet()) {
            String key = beforeEntry.getKey();
            JsonNode afterNode = afterNodes.get(key);
            JsonNode beforeNode = withVisibility(beforeEntry.getValue(), beforeVisibility.get(key));
            if (afterNode == null) {
                changes.add(new JIPipeGraphElementChange(JIPipeGraphElementChange.Type.Removed,
                        JIPipeGraphElementChange.ElementKind.Node, key, beforeNode, null));
            } else if (!beforeNode.equals(withVisibility(afterNode, afterVisibility.get(key)))) {
                changes.add(new JIPipeGraphElementChange(JIPipeGraphElementChange.Type.Changed,
                        JIPipeGraphElementChange.ElementKind.Node, key,
                        beforeNode, withVisibility(afterNode, afterVisibility.get(key))));
            }
        }
        for (Map.Entry<String, JsonNode> afterEntry : afterNodes.entrySet()) {
            if (!beforeNodes.containsKey(afterEntry.getKey())) {
                changes.add(new JIPipeGraphElementChange(JIPipeGraphElementChange.Type.Added,
                        JIPipeGraphElementChange.ElementKind.Node, afterEntry.getKey(), null,
                        withVisibility(afterEntry.getValue(), afterVisibility.get(afterEntry.getKey()))));
            }
        }
        return changes;
    }

    /**
     * Compares two element record maps (edges) with deep equality.
     */
    private static List<JIPipeGraphElementChange> diffRecords(Map<String, JsonNode> beforeRecords,
                                                              Map<String, JsonNode> afterRecords,
                                                              JIPipeGraphElementChange.ElementKind kind) {
        List<JIPipeGraphElementChange> changes = new ArrayList<>();
        for (Map.Entry<String, JsonNode> beforeEntry : beforeRecords.entrySet()) {
            String key = beforeEntry.getKey();
            JsonNode afterRecord = afterRecords.get(key);
            if (afterRecord == null) {
                changes.add(new JIPipeGraphElementChange(JIPipeGraphElementChange.Type.Removed, kind, key,
                        beforeEntry.getValue(), null));
            } else if (!beforeEntry.getValue().equals(afterRecord)) {
                changes.add(new JIPipeGraphElementChange(JIPipeGraphElementChange.Type.Changed, kind, key,
                        beforeEntry.getValue(), afterRecord));
            }
        }
        for (Map.Entry<String, JsonNode> afterEntry : afterRecords.entrySet()) {
            if (!beforeRecords.containsKey(afterEntry.getKey())) {
                changes.add(new JIPipeGraphElementChange(JIPipeGraphElementChange.Type.Added, kind,
                        afterEntry.getKey(), null, afterEntry.getValue()));
            }
        }
        return changes;
    }

    /**
     * Stamps the visibility set of one node into a copy of its node tree:
     * the {@code jipipe:visible-compartments} array field holding the
     * compartment UUID strings sorted by their canonical form. The input tree
     * is never modified, and a null or empty set produces no field.
     */
    private static JsonNode withVisibility(JsonNode nodeTree, Set<UUID> visibilitySet) {
        if (nodeTree == null || visibilitySet == null || visibilitySet.isEmpty()) {
            return nodeTree;
        }
        ObjectNode copy = (ObjectNode) nodeTree.deepCopy();
        TreeSet<UUID> sorted = new TreeSet<>(visibilitySet);
        ArrayNode array = JsonUtils.getObjectMapper().createArrayNode();
        for (UUID uuid : sorted) {
            array.add(uuid.toString());
        }
        copy.set(VISIBLE_COMPARTMENTS_FIELD, array);
        return copy;
    }

    /**
     * Folds one graph delta over a captured graph state: the node and edge maps of the
     * result hold the folded element states (deep copies, so the result shares no tree
     * with the delta or the input state). The visibility sets of the result carry over
     * the input state's sets, except for the nodes the delta changes: those take the
     * stamped set of their folded tree (field absence = empty set), and removed nodes
     * drop theirs.
     */
    private static JIPipeGraphState foldGraph(JIPipeGraphState state, JIPipeGraphDelta delta, boolean forward) {
        Map<String, JsonNode> nodeStates = new LinkedHashMap<>(state.getNodeStates());
        Map<String, JsonNode> edgeStates = new LinkedHashMap<>(state.getEdgeStates());
        Map<String, Set<UUID>> visibilitySets = new LinkedHashMap<>(state.getVisibilitySets());
        for (JIPipeGraphElementChange change : delta.getNodeChanges()) {
            JsonNode folded = forward ? change.getAfter() : change.getBefore();
            if (folded == null) {
                nodeStates.remove(change.getKey());
                visibilitySets.remove(change.getKey());
            } else {
                nodeStates.put(change.getKey(), folded.deepCopy());
                visibilitySets.put(change.getKey(), foldVisibilitySet(folded));
            }
        }
        for (JIPipeGraphElementChange change : delta.getEdgeChanges()) {
            JsonNode folded = forward ? change.getAfter() : change.getBefore();
            if (folded == null) {
                edgeStates.remove(change.getKey());
            } else {
                edgeStates.put(change.getKey(), folded.deepCopy());
            }
        }
        return new JIPipeGraphState(nodeStates, edgeStates, visibilitySets);
    }

    /**
     * Reads the stamped visibility set of one folded node tree: the
     * {@code jipipe:visible-compartments} array field (compartment UUID strings), or the
     * empty set when the field is absent.
     */
    private static Set<UUID> foldVisibilitySet(JsonNode nodeTree) {
        JsonNode stamped = nodeTree.get(VISIBLE_COMPARTMENTS_FIELD);
        if (stamped == null || !stamped.isArray()) {
            return Collections.emptySet();
        }
        Set<UUID> set = new HashSet<>();
        for (JsonNode entry : stamped) {
            if (entry.isTextual() && !entry.asText().isEmpty()) {
                set.add(UUID.fromString(entry.asText()));
            }
        }
        return Collections.unmodifiableSet(set);
    }

    /**
     * The presence expectations of one delta over one live state: forward Added and
     * inverse Removed require the element absent, forward Removed and inverse Added
     * require it present, Changed requires it present (its content is deliberately not
     * compared: the apply force-sets the stored state).
     */
    private static boolean presenceExpectationsMet(JIPipeProjectState state, JIPipeProjectDelta delta, boolean forward) {
        return presenceMet(state.getGraph().getNodeStates(), state.getGraph().getEdgeStates(),
                delta.getGraph(), forward)
                && presenceMet(state.getCompartmentGraph().getNodeStates(), state.getCompartmentGraph().getEdgeStates(),
                delta.getCompartmentGraph(), forward);
    }

    private static boolean presenceMet(Map<String, JsonNode> nodeStates, Map<String, JsonNode> edgeStates,
                                       JIPipeGraphDelta delta, boolean forward) {
        for (JIPipeGraphElementChange change : delta.getNodeChanges()) {
            if (!presenceMet(nodeStates.containsKey(change.getKey()), change, forward)) {
                return false;
            }
        }
        for (JIPipeGraphElementChange change : delta.getEdgeChanges()) {
            if (!presenceMet(edgeStates.containsKey(change.getKey()), change, forward)) {
                return false;
            }
        }
        return true;
    }

    private static boolean presenceMet(boolean present, JIPipeGraphElementChange change, boolean forward) {
        switch (change.getType()) {
            case Added:
                return forward ? !present : present;
            case Removed:
                return forward ? present : !present;
            default:
                return present;
        }
    }

    /**
     * The compartment-orphan check on a folded state: if the delta removes a compartment
     * (forward Removed, inverse Added) and a node of the folded project graph is still a
     * member of it, applying the delta would hide that node. The pinned refusal string is
     * formatted with the name of the first such compartment, read from the delta's stored
     * JSON of the compartment node.
     *
     * @return the pinned refusal string, or null if no compartment the delta removes still
     * holds a node of the folded state
     */
    private static String compartmentOrphanRefusal(JIPipeProjectDelta delta, boolean forward, JIPipeProjectState folded) {
        Map<UUID, JsonNode> removedCompartments = new HashMap<>();
        for (JIPipeGraphElementChange change : delta.getCompartmentGraph().getNodeChanges()) {
            boolean removesCompartment = forward
                    ? change.getType() == JIPipeGraphElementChange.Type.Removed
                    : change.getType() == JIPipeGraphElementChange.Type.Added;
            if (removesCompartment) {
                JsonNode storedTree = forward ? change.getBefore() : change.getAfter();
                if (storedTree != null) {
                    removedCompartments.put(UUID.fromString(change.getKey()), storedTree);
                }
            }
        }
        if (removedCompartments.isEmpty()) {
            return null;
        }
        for (JsonNode nodeTree : folded.getGraph().getNodeStates().values()) {
            JsonNode compartment = nodeTree.get(JIPipeGraphState.COMPARTMENT_FIELD);
            if (compartment == null || !compartment.isTextual() || compartment.asText().isEmpty()) {
                continue;
            }
            UUID compartmentUuid;
            try {
                compartmentUuid = UUID.fromString(compartment.asText());
            } catch (IllegalArgumentException ignored) {
                // Not a compartment UUID; this is not the orphan case (a node member
                // of a removed compartment always names it by UUID). A membership the
                // state map should never hold is reported by the structural pass
                continue;
            }
            JsonNode storedTree = removedCompartments.get(compartmentUuid);
            if (storedTree != null) {
                return "undoing this would hide nodes that were added into compartment '"
                        + compartmentName(storedTree, compartmentUuid)
                        + "' afterwards; undo those changes first";
            }
        }
        return null;
    }

    /**
     * The display name of a removed compartment from its stored node JSON: the
     * {@code jipipe:node:name} parameter, falling back to the node's {@code name} field,
     * and to the compartment UUID string if both are absent.
     */
    private static String compartmentName(JsonNode compartmentTree, UUID compartmentUuid) {
        JsonNode name = compartmentTree.get("jipipe:node:name");
        if (name != null && name.isTextual() && !name.asText().isEmpty()) {
            return name.asText();
        }
        JsonNode node = compartmentTree.get("name");
        if (node != null && node.isTextual() && !node.asText().isEmpty()) {
            return node.asText();
        }
        return compartmentUuid.toString();
    }

    /**
     * The structural soundness of a folded state: every node's compartment (the
     * {@code jipipe:graph-compartment} field, empty or missing = none) exists in the
     * folded compartment graph, and every edge's endpoints (parsed from the edge key)
     * exist in the folded node map of the graph the edge belongs to.
     */
    private static boolean structurallySound(JIPipeProjectState state) {
        Set<String> compartments = state.getCompartmentGraph().getNodeStates().keySet();
        for (JsonNode nodeTree : state.getGraph().getNodeStates().values()) {
            if (!compartmentExists(nodeTree, compartments)) {
                return false;
            }
        }
        return edgeEndpointsPresent(state.getGraph())
                && edgeEndpointsPresent(state.getCompartmentGraph());
    }

    private static boolean compartmentExists(JsonNode nodeTree, Set<String> compartments) {
        JsonNode compartment = nodeTree.get(JIPipeGraphState.COMPARTMENT_FIELD);
        if (compartment == null || !compartment.isTextual() || compartment.asText().isEmpty()) {
            return true;
        }
        return compartments.contains(compartment.asText());
    }

    private static boolean edgeEndpointsPresent(JIPipeGraphState graphState) {
        Set<String> nodes = graphState.getNodeStates().keySet();
        for (String key : graphState.getEdgeStates().keySet()) {
            if (!edgeEndpointsIn(key, nodes)) {
                return false;
            }
        }
        return true;
    }

    /**
     * Checks the two endpoint node UUIDs of an edge key against a set of node UUID
     * strings. The key format is {@code <srcNodeUuid>|<srcSlot>-><tgtNodeUuid>|<tgtSlot>};
     * a malformed key is not sound.
     */
    private static boolean edgeEndpointsIn(String edgeKey, Set<String> nodeKeys) {
        int arrow = edgeKey.indexOf("->");
        int sourcePipe = edgeKey.indexOf('|');
        int targetPipe = arrow >= 0 ? edgeKey.indexOf('|', arrow + 2) : -1;
        if (arrow < 0 || sourcePipe < 0 || targetPipe < arrow + 1) {
            return false;
        }
        return nodeKeys.contains(edgeKey.substring(0, sourcePipe))
                && nodeKeys.contains(edgeKey.substring(arrow + 2, targetPipe));
    }
}
