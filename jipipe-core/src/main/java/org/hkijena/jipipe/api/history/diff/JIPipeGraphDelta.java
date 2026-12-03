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
import java.util.List;

/**
 * The delta of one graph between two {@link JIPipeGraphState} snapshots: the
 * list of changed nodes and the list of changed edges, each a
 * {@link JIPipeGraphElementChange} holding the whole serialized element state
 * on each side. A delta that holds no changes is empty and, on the journal
 * side, means that no entry is written at all.
 * <p>
 * The delta is the unit the journal stores (steady-state memory is deltas
 * only) and applies (the forward delta on redo, the inverse on undo).
 * <p>
 * <b>JSON envelope.</b> {@link #toJson()} serializes the delta as
 * <pre>{@code
 * {
 *   "format": "jipipe-graph-delta",
 *   "version": 1,
 *   "nodes": [ { "change": "added|removed|changed", "key": "...", "before": {...}|null, "after": {...}|null } ],
 *   "edges": [ { "change": "added|removed|changed", "key": "...", "before": {...}|null, "after": {...}|null } ]
 * }
 * }</pre>
 * The node list holds the {@link JIPipeGraphElementChange.ElementKind#Node}
 * changes keyed by node UUID string, the edge list the
 * {@link JIPipeGraphElementChange.ElementKind#Edge} changes keyed by edge
 * identity key. The memory-only {@code retainedInstance} of a removed node is
 * not serialized; {@link #fromJson(JsonNode)} restores the change kind, key,
 * before, and after of every entry and leaves the retained instances null.
 *
 * @see JIPipeGraphElementChange
 */
public class JIPipeGraphDelta {

    /**
     * The identifier of the delta JSON envelope, as written to the
     * {@code "format"} field.
     */
    public static final String FORMAT_ID = "jipipe-graph-delta";

    /**
     * The version of the delta JSON envelope, as written to the {@code "version"} field.
     */
    public static final int FORMAT_VERSION = 1;

    private final List<JIPipeGraphElementChange> nodeChanges;
    private final List<JIPipeGraphElementChange> edgeChanges;

    /**
     * Creates a delta over one graph.
     *
     * @param nodeChanges the node changes, in the state's node order
     * @param edgeChanges the edge changes, in the state's edge order
     */
    public JIPipeGraphDelta(List<JIPipeGraphElementChange> nodeChanges, List<JIPipeGraphElementChange> edgeChanges) {
        this.nodeChanges = Collections.unmodifiableList(nodeChanges);
        this.edgeChanges = Collections.unmodifiableList(edgeChanges);
    }

    /**
     * @return the node changes, in the state's node order, unmodifiable
     */
    public List<JIPipeGraphElementChange> getNodeChanges() {
        return nodeChanges;
    }

    /**
     * @return the edge changes, in the state's edge order, unmodifiable
     */
    public List<JIPipeGraphElementChange> getEdgeChanges() {
        return edgeChanges;
    }

    /**
     * @return true if the delta holds no node or edge change
     */
    public boolean isEmpty() {
        return nodeChanges.isEmpty() && edgeChanges.isEmpty();
    }

    /**
     * Serializes the delta to its JSON envelope (see the class Javadoc).
     *
     * @return the envelope, an object node
     */
    public JsonNode toJson() {
        ObjectNode root = JsonUtils.getObjectMapper().createObjectNode();
        root.put("format", FORMAT_ID);
        root.put("version", FORMAT_VERSION);
        root.set("nodes", changesToJson(nodeChanges));
        root.set("edges", changesToJson(edgeChanges));
        return root;
    }

    /**
     * Restores a delta from its JSON envelope (see the class Javadoc). The
     * retained instances of removed nodes are memory-only and are restored as
     * null.
     *
     * @param json the envelope
     * @return the restored delta
     */
    public static JIPipeGraphDelta fromJson(JsonNode json) {
        return new JIPipeGraphDelta(
                changesFromJson(json.get("nodes"), JIPipeGraphElementChange.ElementKind.Node),
                changesFromJson(json.get("edges"), JIPipeGraphElementChange.ElementKind.Edge));
    }

    private static JsonNode changesToJson(List<JIPipeGraphElementChange> changes) {
        ArrayNode array = JsonUtils.getObjectMapper().createArrayNode();
        for (JIPipeGraphElementChange change : changes) {
            ObjectNode entry = array.addObject();
            entry.put("change", change.getType().name().toLowerCase());
            entry.put("key", change.getKey());
            entry.set("before", change.getBefore());
            entry.set("after", change.getAfter());
        }
        return array;
    }

    private static List<JIPipeGraphElementChange> changesFromJson(JsonNode array, JIPipeGraphElementChange.ElementKind kind) {
        List<JIPipeGraphElementChange> changes = new ArrayList<>();
        if (array != null && array.isArray()) {
            for (JsonNode entry : array) {
                changes.add(new JIPipeGraphElementChange(
                        typeFromJson(entry.get("change").asText()),
                        kind,
                        entry.get("key").asText(),
                        nodeOrNull(entry.get("before")),
                        nodeOrNull(entry.get("after"))));
            }
        }
        return changes;
    }

    /**
     * Maps a JSON envelope field to the held node: a JSON null or a missing
     * field means the element was absent on that side (null), matching what
     * the diff stores in memory.
     */
    private static JsonNode nodeOrNull(JsonNode node) {
        return node == null || node.isNull() || node.isMissingNode() ? null : node;
    }

    /**
     * Maps the lowercase {@code "change"} field of the envelope to the
     * {@link JIPipeGraphElementChange.Type}.
     */
    private static JIPipeGraphElementChange.Type typeFromJson(String change) {
        switch (change) {
            case "added":
                return JIPipeGraphElementChange.Type.Added;
            case "removed":
                return JIPipeGraphElementChange.Type.Removed;
            case "changed":
                return JIPipeGraphElementChange.Type.Changed;
            default:
                throw new IllegalArgumentException("Unknown change kind '" + change + "' in a graph delta envelope");
        }
    }
}
