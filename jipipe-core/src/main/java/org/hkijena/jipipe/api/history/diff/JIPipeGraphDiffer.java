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
import org.hkijena.jipipe.api.data.JIPipeDataSlot;
import org.hkijena.jipipe.api.nodes.JIPipeGraph;
import org.hkijena.jipipe.api.nodes.JIPipeGraphNode;
import org.hkijena.jipipe.api.project.JIPipeProject;
import org.hkijena.jipipe.api.validation.JIPipeValidationReport;
import org.hkijena.jipipe.api.validation.JIPipeValidationReportContext;
import org.hkijena.jipipe.utils.json.JsonUtils;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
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
     * Validates a single-graph delta against a captured graph state. Delegates to the
     * project-level {@link #validate(JIPipeProjectState, JIPipeProjectDelta, boolean)} with
     * an empty compartment graph and an empty-compartment-graph state: the project
     * validation's compartment-orphan and structural passes are no-ops when the compartment
     * graph holds no elements AND every node's serialized {@code jipipe:graph-compartment}
     * is empty (the standalone-graph case), so the result is exactly the presence
     * expectations and the edge-endpoint soundness of the single graph. This keeps the
     * single-graph journal on the SAME validation code path as the project journal (no
     * second validation engine).
     * <p>
     * <b>Project-less contract.</b> If the graph state was captured from a graph that
     * BELONGS TO A PROJECT, its nodes carry a non-empty {@code jipipe:graph-compartment}
     * pointing at a compartment the empty lifted compartment graph does not hold, so the
     * structural check REFUSES (fail-safe over-refusal). This overload is therefore valid
     * only for standalone graphs (the dedicated journal's construction sites); a
     * project-backed graph must be validated through the project-level entry point.
     *
     * @param liveState the captured live graph state to validate against
     * @param delta     the single-graph delta to validate
     * @param forward   true to validate the forward application, false the inverse one
     * @return null if the delta is applicable, otherwise the refusal reason
     */
    public static String validate(JIPipeGraphState liveState, JIPipeGraphDelta delta, boolean forward) {
        return validate(
                new JIPipeProjectState(liveState, emptyGraphState()),
                new JIPipeProjectDelta(delta, emptyGraphDelta()),
                forward);
    }

    /**
     * Validates a chain of single-graph deltas against a captured graph state: the
     * single-graph mirror of {@link #validateChain(JIPipeProjectState, List)}, each step
     * lifted to the project level with an empty compartment graph (same rationale and same
     * project-less contract as {@link #validate(JIPipeGraphState, JIPipeGraphDelta,
     * boolean)}: valid only for standalone graphs; a project-backed graph state over-refuses
     * fail-safe against the empty lifted compartment graph).
     *
     * @param liveState the captured live graph state to validate against
     * @param chain     the single-graph steps to fold in order
     * @return null if the whole chain is applicable, otherwise the refusal reason of the
     * first failing step
     */
    public static String validateChain(JIPipeGraphState liveState, List<JIPipeGraphDelta> chain, boolean forward) {
        JIPipeProjectState lifted = new JIPipeProjectState(liveState, emptyGraphState());
        List<ChainStep> liftedSteps = new ArrayList<>(chain.size());
        for (JIPipeGraphDelta step : chain) {
            liftedSteps.add(new ChainStep(new JIPipeProjectDelta(step, emptyGraphDelta()), forward));
        }
        return validateChain(lifted, liftedSteps);
    }

    private static JIPipeGraphState emptyGraphState() {
        return new JIPipeGraphState(new LinkedHashMap<>(), new LinkedHashMap<>(), new LinkedHashMap<>());
    }

    private static JIPipeGraphDelta emptyGraphDelta() {
        return new JIPipeGraphDelta(new ArrayList<>(), new ArrayList<>());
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

    // ---------------------------------------------------------------------
    // Live apply
    // ---------------------------------------------------------------------

    /**
     * Applies a project delta to a live project: the compartment-graph delta first, then the
     * project-graph delta, so compartment memberships of the project-graph changes always
     * reference a compartment the live compartment graph holds. A delta that holds no change
     * in either graph is a no-op and touches nothing.
     * <p>
     * The apply is wrapped in {@link JIPipeProject#runWithDeferredCompartmentMaintenance(Runnable)}
     * and followed by {@link JIPipeProject#rebuildCompartmentsFromGraph()} ONLY when the
     * compartment-graph delta is non-empty OR a node's membership changed (see
     * {@link #nodeCompartmentChanges(JIPipeGraphDelta)}). Deferring means the compartment
     * visibility reaction never evaluates the intermediate state where one graph is already
     * applied and the other is not, and the rebuild re-syncs the project's compartment caches
     * (the registered compartment list and each compartment's output-node map) with the
     * compartment graph.
     * <p>
     * A content-only or edge-only project-graph change does NOT trigger the rebuild. The
     * rebuild runs the full compartment maintenance ({@code updateCompartmentVisibility}),
     * which disconnects every edge whose source node is not {@code isVisibleIn} the target's
     * compartment. A graph state may legitimately hold such an edge: a direct cross-compartment
     * edge between two regular nodes has an empty visibility set on its source, so the rebuild
     * would destroy the very cross edge the apply just restored. Rebuilding on every apply
     * therefore must be avoided; the accepted cost is that a compartment output node's
     * exported-slot parameter change reaches {@code updateCompartmentOutputs} only at the next
     * maintenance trigger (the wave-A pattern).
     *
     * @param project the project to apply the delta to
     * @param delta   the delta to apply
     * @param forward true to apply the delta forward (the after-states), false to apply it
     *                inverse (the before-states)
     */
    public static void applyToProject(JIPipeProject project, JIPipeProjectDelta delta, boolean forward) {
        if (delta.isEmpty()) {
            return;
        }
        boolean compartmentChanges = !delta.getCompartmentGraph().isEmpty();
        boolean nodeCompartmentChanges = nodeCompartmentChanges(delta.getGraph());
        if (compartmentChanges || nodeCompartmentChanges) {
            project.runWithDeferredCompartmentMaintenance(() -> {
                applyToGraph(project.getCompartmentGraph(), delta.getCompartmentGraph(), forward);
                applyToGraph(project.getGraph(), delta.getGraph(), forward);
            });
            project.rebuildCompartmentsFromGraph();
        } else {
            applyToGraph(project.getGraph(), delta.getGraph(), forward);
        }
    }

    /**
     * True if the project-graph delta changes the COMPARTMENT MEMBERSHIP of a node: a
     * {@code Changed} node whose stored trees differ in the {@code jipipe:graph-compartment}
     * field (a move between compartments). An {@code Added} or {@code Removed} node is NOT a
     * membership change here: it appears or disappears (its stored compartment field is
     * constant on the side that exists), and its insert/remove does not alter the
     * compartment-graph structure the project's caches describe. This distinction is
     * load-bearing: classifying a node add/remove as a membership change would make
     * {@link #applyToProject} run the compartment rebuild, whose visibility pass disconnects
     * the cross-compartment edge the apply just restored. Used by {@link #applyToProject} to
     * decide whether the project's compartment maintenance must run after the apply.
     */
    private static boolean nodeCompartmentChanges(JIPipeGraphDelta delta) {
        for (JIPipeGraphElementChange change : delta.getNodeChanges()) {
            if (change.getType() == JIPipeGraphElementChange.Type.Changed
                    && !Objects.equals(storedCompartmentOf(change.getBefore()), storedCompartmentOf(change.getAfter()))) {
                return true;
            }
        }
        return false;
    }

    /**
     * Applies a graph delta to a live graph, mutating it through the graph's own primitives so
     * the same events fire that user mutations fire (insertNode, removeNode, connect,
     * disconnect, moveNodeToCompartment). No project-level compartment maintenance runs: the
     * single-graph journal has no project, and the project-level entry point
     * ({@link #applyToProject(JIPipeProject, JIPipeProjectDelta, boolean)}) wraps the
     * two-graph apply in it.
     * <p>
     * The ordering is dependency-safe for both directions: Added and Changed nodes first
     * (a Changed node is removed and re-inserted under the same UUID, so any edge it holds is
     * re-established by the edge pass that follows), then edges, then Removed nodes. A
     * Changed node is applied in place when the stored trees differ only in the
     * {@code jipipe:graph-compartment} field (a membership-only change keeps the instance) or
     * only in the stamped visibility set (a visibility-only change replaces the set in place);
     * any other change removes the live node and inserts a deserialized one under the same
     * UUID, restoring the stored alias and visibility set. A Removed node re-registered by an
     * inverse apply uses the retained live instance when the change holds one (the identity
     * contract) and clears the reference, else it deserializes from the before-JSON. Every
     * apply that removes a live node stores the detached instance as the change's
     * {@link JIPipeGraphElementChange#setRetainedInstance(JIPipeGraphNode) retained instance}.
     *
     * @param graph   the graph to apply the delta to
     * @param delta   the delta to apply
     * @param forward true to apply the delta forward (the after-states), false to apply it
     *                inverse (the before-states)
     */
    public static void applyToGraph(JIPipeGraph graph, JIPipeGraphDelta delta, boolean forward) {
        JIPipeValidationReportContext context = JIPipeValidationReportContext.UNSPECIFIED;
        JIPipeValidationReport issues = new JIPipeValidationReport();

        // Pass 1: the nodes that appear (forward Added, inverse Removed) and the Changed
        // nodes (removed and re-inserted under the same UUID), so every edge applied later
        // has both endpoints present
        for (JIPipeGraphElementChange change : delta.getNodeChanges()) {
            if (isReinserted(change, forward)) {
                applyNodeReinserted(graph, change, forward, context, issues);
            } else if (change.getType() == JIPipeGraphElementChange.Type.Changed) {
                applyNodeChanged(graph, change, forward, context, issues);
            }
        }

        // Pass 2: the edges. An edge whose endpoint is a node this direction removes in
        // pass 3 is skipped: the endpoint's removal disconnects the edge through the graph
        // primitives (removeNode fires the same NodeDisconnected events), so applying the
        // edge here would disconnect it twice (an extra NodeDisconnected event).
        Set<String> removedNodeKeys = new HashSet<>();
        for (JIPipeGraphElementChange change : delta.getNodeChanges()) {
            if (isRemoved(change, forward)) {
                removedNodeKeys.add(change.getKey());
            }
        }
        for (JIPipeGraphElementChange change : delta.getEdgeChanges()) {
            if (endpointIn(removedNodeKeys, change.getKey())) {
                continue;
            }
            applyEdge(graph, change, forward, context, issues);
        }

        // Pass 3: the node removals (forward Removed, inverse Added)
        for (JIPipeGraphElementChange change : delta.getNodeChanges()) {
            if (isRemoved(change, forward)) {
                applyNodeRemoved(graph, change, forward, context, issues);
            }
        }
    }

    /**
     * True if this direction of the apply re-inserts the node of the change: forward
     * Added, inverse Removed. These re-insertions happen in the first pass, before the
     * edges, so the edges of the re-inserted node resolve in the edge pass.
     */
    private static boolean isReinserted(JIPipeGraphElementChange change, boolean forward) {
        return forward
                ? change.getType() == JIPipeGraphElementChange.Type.Added
                : change.getType() == JIPipeGraphElementChange.Type.Removed;
    }

    /**
     * True if this direction of the apply removes the node of the change: forward Removed,
     * inverse Added. These removals happen in the last pass, after the edges, so the edges
     * of the removed node are dropped by the removal itself (skipped by the edge pass).
     */
    private static boolean isRemoved(JIPipeGraphElementChange change, boolean forward) {
        return forward
                ? change.getType() == JIPipeGraphElementChange.Type.Removed
                : change.getType() == JIPipeGraphElementChange.Type.Added;
    }

    /**
     * Re-inserts the node that a re-inserted change (forward Added, inverse Removed)
     * introduces: the after-JSON in the forward direction, the before-JSON in the inverse
     * one. When the change holds the retained live instance (a previous apply removed
     * this node and stored it), that instance is re-registered instead of a deserialized
     * copy (the identity contract) and the reference is cleared; otherwise the node is
     * deserialized from the stored tree. The stored alias and visibility set are restored
     * afterwards.
     */
    private static void applyNodeReinserted(JIPipeGraph graph, JIPipeGraphElementChange change, boolean forward,
                                            JIPipeValidationReportContext context, JIPipeValidationReport issues) {
        JsonNode storedTree = forward ? change.getAfter() : change.getBefore();
        UUID uuid = UUID.fromString(change.getKey());
        JIPipeGraphNode retained = change.getRetainedInstance();
        if (retained != null) {
            change.setRetainedInstance(null);
            graph.insertNode(uuid, retained, storedCompartmentOf(storedTree));
            // removeNode drops the alias entry, so re-insertion regenerates one: restore
            // the stored alias and force the stored visibility set
            restoreAliasAndVisibility(graph, retained, storedTree);
            return;
        }
        JIPipeGraphNode node = deserializeStoredNode(storedTree, context, issues);
        graph.insertNode(uuid, node, storedCompartmentOf(storedTree));
        restoreAliasAndVisibility(graph, node, storedTree);
    }

    /**
     * Applies a node Changed change by aspect, derived from the stored trees: only the
     * {@code jipipe:graph-compartment} field differs -> the node is moved in place (the
     * instance is kept); only the stamped visibility set differs -> the set is replaced in
     * place; anything else -> the live node is removed and a deserialized one is inserted
     * under the same UUID, with the stored alias and visibility set restored.
     */
    private static void applyNodeChanged(JIPipeGraph graph, JIPipeGraphElementChange change, boolean forward,
                                         JIPipeValidationReportContext context, JIPipeValidationReport issues) {
        JsonNode before = change.getBefore();
        JsonNode after = change.getAfter();
        JsonNode storedTree = forward ? after : before;
        UUID uuid = UUID.fromString(change.getKey());
        JIPipeGraphNode liveNode = graph.getNodeByUUID(uuid);
        // Membership-only: the compartment field differs and nothing else in the raw trees
        // does. (The stamped visibility field is stripped before comparison: the diff does
        // not compare the stamp, so a membership-only change never differs in it either.)
        boolean membershipOnly = !Objects.equals(storedCompartmentOf(before), storedCompartmentOf(after))
                && equalExceptField(before, after, JIPipeGraphState.COMPARTMENT_FIELD);
        if (membershipOnly) {
            graph.moveNodeToCompartment(uuid, storedCompartmentOf(storedTree));
            return;
        }
        // Visibility-only: the membership agrees, nothing else in the trees differs (the
        // diff compares the stamped trees, so the only difference is the stamped visibility
        // set itself), and the stamped sets differ.
        boolean visibilityOnly = Objects.equals(storedCompartmentOf(before), storedCompartmentOf(after))
                && equalExceptField(before, after, VISIBLE_COMPARTMENTS_FIELD)
                && !readStampedVisibility(before).equals(readStampedVisibility(after));
        if (visibilityOnly) {
            Set<UUID> stored = readStampedVisibility(storedTree);
            Set<UUID> live = graph.getVisibleCompartmentUUIDsOf(liveNode);
            live.clear();
            live.addAll(stored);
            return;
        }
        // The replacement disconnects the node's live edges (removeNode), so the edges of
        // the stored state that the delta does not carry as changes are recorded first and
        // re-established after the re-insertion: an unchanged edge of a renamed node is not
        // in the delta, but it must survive the apply
        List<TouchingEdge> touchingEdges = captureTouchingEdges(graph, liveNode);
        graph.removeNode(liveNode, false);
        JIPipeGraphNode node = deserializeStoredNode(storedTree, context, issues);
        graph.insertNode(uuid, node, storedCompartmentOf(storedTree));
        restoreAliasAndVisibility(graph, node, storedTree);
        reconnectTouchingEdges(graph, touchingEdges, issues);
    }

    /**
     * Removes the node that a removed change (forward Removed, inverse Added) drops: the
     * detached instance is stored as the change's retained instance, so a later inverse
     * apply can re-register it (the identity contract).
     */
    private static void applyNodeRemoved(JIPipeGraph graph, JIPipeGraphElementChange change, boolean forward,
                                         JIPipeValidationReportContext context, JIPipeValidationReport issues) {
        UUID uuid = UUID.fromString(change.getKey());
        JIPipeGraphNode liveNode = graph.getNodeByUUID(uuid);
        graph.removeNode(liveNode, false);
        change.setRetainedInstance(liveNode);
    }

    /**
     * Applies an edge change symmetrically in both directions: the record of the target
     * state (after forward, before inverse) decides. A non-null record means the edge is
     * present in the target state: the connection is established with the stored
     * user-can-disconnect flag if it is not there yet, and the stored metadata is restored
     * in place (so an edge whose only change is its metadata is brought to the target
     * state). The stored flag applies ONLY when {@code connect} creates the edge: an edge
     * that already exists keeps its live flag. The edge record DOES carry
     * user-can-disconnect and {@code diffRecords} deep-compares it, so a flag-only
     * {@code Changed} edge is a real delta; it is applied as the metadata-only in-place
     * update above and the live flag is deliberately preserved (an accepted wave-A parity
     * limitation: the flag is not force-set on an existing edge). A null record means the
     * edge is absent in the target state: it is disconnected (a no-op if it is not there).
     * The slots are resolved by name through the endpoint nodes' slot maps (the
     * edgesFromJson precedent).
     */
    private static void applyEdge(JIPipeGraph graph, JIPipeGraphElementChange change, boolean forward,
                                  JIPipeValidationReportContext context, JIPipeValidationReport issues) {
        JsonNode record = forward ? change.getAfter() : change.getBefore();
        String[] endpoints = parseEdgeKey(change.getKey());
        JIPipeGraphNode sourceNode = graph.getNodeByUUID(UUID.fromString(endpoints[0]));
        JIPipeGraphNode targetNode = graph.getNodeByUUID(UUID.fromString(endpoints[2]));
        if (sourceNode == null || targetNode == null) {
            context.warning()
                    .title("Unable to resolve the endpoint nodes of edge '" + change.getKey() + "'. Skipping it.")
                    .report(issues);
            return;
        }
        JIPipeDataSlot source = sourceNode.getOutputSlotMap().get(endpoints[1]);
        JIPipeDataSlot target = targetNode.getInputSlotMap().get(endpoints[3]);
        if (source == null || target == null) {
            context.warning()
                    .title("Unable to resolve the slots of edge '" + change.getKey() + "'. Skipping it.")
                    .report(issues);
            return;
        }
        if (record == null) {
            graph.disconnect(source, target, false);
            return;
        }
        if (!graph.getGraph().containsEdge(source, target)) {
            graph.connect(source, target, record.get("user-can-disconnect").asBoolean());
        }
        restoreEdgeMetadata(graph, source, target, record, issues);
    }

    /**
     * Restores the alias and the visibility set stored in a node tree: the alias from the
     * {@code jipipe:alias-id} field (empty or absent = leave the generated one), the
     * visibility set from the stamped {@link #VISIBLE_COMPARTMENTS_FIELD} field (absent =
     * empty). The visibility set is always force-set (clear + addAll), so a re-inserted
     * node whose lingering or regenerated set disagrees with the stored state is brought
     * back to it.
     */
    private static void restoreAliasAndVisibility(JIPipeGraph graph, JIPipeGraphNode node, JsonNode storedTree) {
        if (storedTree == null) {
            return;
        }
        JsonNode alias = storedTree.get("jipipe:alias-id");
        if (alias != null && alias.isTextual() && !alias.asText().isEmpty()) {
            graph.setAliasIdOf(node, alias.asText());
        }
        Set<UUID> stored = readStampedVisibility(storedTree);
        Set<UUID> live = graph.getVisibleCompartmentUUIDsOf(node);
        live.clear();
        live.addAll(stored);
    }

    /**
     * One live edge that touches a replaced node, recorded for re-establishment: the
     * identity key of the edge and its state-format record (so the re-apply goes through
     * the same path as a delta edge).
     */
    private record TouchingEdge(String key, JsonNode record) {
    }

    /**
     * Records the identity key and the state-format edge record of every live edge that
     * touches the given node: the edges the node's replacement disconnects and that no
     * delta change re-establishes.
     */
    private static List<TouchingEdge> captureTouchingEdges(JIPipeGraph graph, JIPipeGraphNode node) {
        List<TouchingEdge> edges = new ArrayList<>();
        for (Map.Entry<JIPipeDataSlot, JIPipeDataSlot> edge : graph.getSlotEdges()) {
            JIPipeDataSlot source = edge.getKey();
            JIPipeDataSlot target = edge.getValue();
            if (source.getNode() != node && target.getNode() != node) {
                continue;
            }
            String key = JIPipeGraphState.edgeKey(graph.getUUIDOf(source.getNode()), source.getName(),
                    graph.getUUIDOf(target.getNode()), target.getName());
            ObjectNode record = JsonUtils.getObjectMapper().createObjectNode();
            record.put("user-can-disconnect", graph.canUserDisconnect(source, target));
            record.set("metadata", JsonUtils.toJsonNode(graph.getGraph().getEdge(source, target)));
            edges.add(new TouchingEdge(key, record));
        }
        return edges;
    }

    /**
     * Re-establishes the recorded touching edges of a replaced node: each edge is applied
     * as an Added edge change, so the same primitives (and events) fire as for a delta
     * edge. An edge whose endpoint is not (or no longer) resolvable, or that the graph
     * rejects, is skipped with a warning.
     */
    private static void reconnectTouchingEdges(JIPipeGraph graph, List<TouchingEdge> edges,
                                               JIPipeValidationReport issues) {
        for (TouchingEdge edge : edges) {
            JIPipeGraphElementChange change = new JIPipeGraphElementChange(
                    JIPipeGraphElementChange.Type.Added, JIPipeGraphElementChange.ElementKind.Edge,
                    edge.key(), null, edge.record());
            try {
                applyEdge(graph, change, true, JIPipeValidationReportContext.UNSPECIFIED, issues);
            } catch (RuntimeException e) {
                JIPipeValidationReportContext.UNSPECIFIED.warning()
                        .title("Unable to re-establish an edge of a replaced node: " + edge.key())
                        .explanation(e.getMessage())
                        .report(issues);
            }
        }
    }

    /**
     * Deserializes a stored node tree, reporting and returning a fresh node for the issue:
     * the tree never materializes a node on its own, the graph registration does.
     */
    private static JIPipeGraphNode deserializeStoredNode(JsonNode storedTree, JIPipeValidationReportContext context,
                                                         JIPipeValidationReport issues) {
        JIPipeGraphNode node = JIPipeGraphState.deserializeNode(storedTree, context, issues);
        if (node == null) {
            throw new IllegalStateException("the stored node JSON does not deserialize to a known node type: "
                    + storedTree.path("jipipe:node-info-id").asText());
        }
        return node;
    }

    /**
     * Restores the stored metadata of a connected edge (the ui-shape and control points):
     * the readerForUpdating pattern of edgesFromJson.
     */
    private static void restoreEdgeMetadata(JIPipeGraph graph, JIPipeDataSlot source, JIPipeDataSlot target,
                                            JsonNode record, JIPipeValidationReport issues) {
        JsonNode metadata = record.get("metadata");
        if (metadata == null || metadata.isMissingNode()) {
            return;
        }
        try {
            JsonUtils.getObjectMapper().readerForUpdating(graph.getGraph().getEdge(source, target))
                    .readValue(metadata);
        } catch (IOException e) {
            JIPipeValidationReportContext.UNSPECIFIED.warning()
                    .title("Unable to deserialize the metadata of edge '"
                            + JIPipeGraphState.edgeKey(graph.getUUIDOf(source.getNode()), source.getName(),
                            graph.getUUIDOf(target.getNode()), target.getName()) + "'")
                    .explanation("Metadata does not contain critical information. You can ignore this message.")
                    .report(issues);
        }
    }

    /**
     * True if one of the edge's endpoint node UUIDs is in the given set of removed node
     * keys: the edge is then dropped by the endpoint's removal (which fires the same
     * NodeDisconnected events) and is not applied by the edge pass.
     */
    private static boolean endpointIn(Set<String> nodeKeys, String edgeKey) {
        String[] endpoints = parseEdgeKey(edgeKey);
        return nodeKeys.contains(endpoints[0]) || nodeKeys.contains(endpoints[2]);
    }

    /**
     * Parses an edge key into its four parts: the source node UUID string, the source slot
     * name, the target node UUID string, and the target slot name. The key format is
     * {@code <srcNodeUuid>|<srcSlot>-><tgtNodeUuid>|<tgtSlot>}; a malformed key fails.
     */
    private static String[] parseEdgeKey(String edgeKey) {
        int arrow = edgeKey.indexOf("->");
        int sourcePipe = edgeKey.indexOf('|');
        int targetPipe = arrow >= 0 ? edgeKey.indexOf('|', arrow + 2) : -1;
        if (arrow < 0 || sourcePipe < 0 || targetPipe < arrow + 1) {
            throw new IllegalArgumentException("Malformed edge key: " + edgeKey);
        }
        return new String[]{
                edgeKey.substring(0, sourcePipe),
                edgeKey.substring(sourcePipe + 1, arrow),
                edgeKey.substring(arrow + 2, targetPipe),
                edgeKey.substring(targetPipe + 1)
        };
    }

    /**
     * Reads the stamped visibility set of a stored node tree: the
     * {@link #VISIBLE_COMPARTMENTS_FIELD} array field (compartment UUID strings), or the
     * empty set when the field is absent.
     */
    private static Set<UUID> readStampedVisibility(JsonNode storedTree) {
        return foldVisibilitySet(storedTree);
    }

    /**
     * The compartment UUID a stored node tree assigns to its node, or null for the default
     * location (empty or missing field).
     */
    private static UUID storedCompartmentOf(JsonNode storedTree) {
        if (storedTree == null) {
            return null;
        }
        JsonNode compartment = storedTree.get(JIPipeGraphState.COMPARTMENT_FIELD);
        if (compartment == null || !compartment.isTextual() || compartment.asText().isEmpty()) {
            return null;
        }
        return UUID.fromString(compartment.asText());
    }

    /**
     * True if two node trees are equal except for the given field.
     */
    private static boolean equalExceptField(JsonNode a, JsonNode b, String field) {
        return withoutField(a, field).equals(withoutField(b, field));
    }

    /**
     * Returns a copy of the node tree without the given field, or the tree itself if it does
     * not carry the field.
     */
    private static JsonNode withoutField(JsonNode tree, String field) {
        if (tree == null || !tree.has(field)) {
            return tree;
        }
        ObjectNode copy = (ObjectNode) tree.deepCopy();
        copy.remove(field);
        return copy;
    }
}
