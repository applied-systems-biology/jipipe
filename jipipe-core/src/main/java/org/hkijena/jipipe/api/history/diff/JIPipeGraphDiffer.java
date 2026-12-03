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
 */
public final class JIPipeGraphDiffer {

    /**
     * The field the visibility set is stamped into on the node trees stored in a delta.
     */
    public static final String VISIBLE_COMPARTMENTS_FIELD = "jipipe:visible-compartments";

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
}
