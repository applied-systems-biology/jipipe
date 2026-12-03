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
 * <b>JSON.</b> {@link #toJson()} serializes the delta to the per-graph part of
 * the project-level envelope:
 * <pre>{@code
 * {
 *   "nodes": [ { "change": "added|removed|changed", "uuid": "...", "before": {...}|null, "after": {...}|null } ],
 *   "edges": [ { "change": "added|removed|changed", "key": "...", "before": {...}|null, "after": {...}|null } ]
 * }
 * }</pre>
 * The node list holds the {@link JIPipeGraphElementChange.ElementKind#Node}
 * changes, each identified by its node UUID string under the {@code "uuid"}
 * field; the edge list holds the
 * {@link JIPipeGraphElementChange.ElementKind#Edge} changes, each identified
 * by its edge identity key under the {@code "key"} field. The full
 * project-level envelope (the {@code format} and {@code version} header plus
 * the paired {@code "graph"} and {@code "compartment-graph"} sections) is
 * produced and read by {@link JIPipeProjectDelta#toJson()} and
 * {@link JIPipeProjectDelta#fromJson(JsonNode)}. The memory-only
 * {@code retainedInstance} of a removed node is not serialized;
 * {@link #fromJson(JsonNode)} restores the change kind, identifier, before,
 * and after of every entry and leaves the retained instances null.
 *
 * @see JIPipeGraphElementChange
 */
public class JIPipeGraphDelta {

    /**
     * The identifier of the delta JSON envelope, written to the {@code "format"}
     * field of the project-level envelope produced by
     * {@link JIPipeProjectDelta#toJson()}.
     */
    public static final String FORMAT_ID = "jipipe-graph-delta";

    /**
     * The version of the delta JSON envelope, written to the {@code "version"}
     * field of the project-level envelope produced by
     * {@link JIPipeProjectDelta#toJson()}.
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
     * Serializes the delta to the per-graph part of the project-level JSON
     * envelope (see the class Javadoc): the {@code "nodes"} and {@code
     * "edges"} arrays, without the {@code format}/{@code version} header.
     *
     * @return the per-graph section, an object node
     */
    public JsonNode toJson() {
        ObjectNode section = JsonUtils.getObjectMapper().createObjectNode();
        section.set("nodes", changesToJson(nodeChanges, JIPipeGraphElementChange.ElementKind.Node));
        section.set("edges", changesToJson(edgeChanges, JIPipeGraphElementChange.ElementKind.Edge));
        return section;
    }

    /**
     * Restores a delta from the per-graph part of the project-level JSON
     * envelope (see the class Javadoc). The retained instances of removed
     * nodes are memory-only and are restored as null.
     *
     * @param json the per-graph section
     * @return the restored delta
     */
    public static JIPipeGraphDelta fromJson(JsonNode json) {
        return new JIPipeGraphDelta(
                changesFromJson(json.get("nodes"), JIPipeGraphElementChange.ElementKind.Node),
                changesFromJson(json.get("edges"), JIPipeGraphElementChange.ElementKind.Edge));
    }

    /**
     * Serializes a list of changes to the envelope's change array. The
     * identifier of each entry is written under {@code "uuid"} for node
     * changes and {@code "key"} for edge changes, per the pinned envelope.
     */
    private static ArrayNode changesToJson(List<JIPipeGraphElementChange> changes, JIPipeGraphElementChange.ElementKind kind) {
        ArrayNode array = JsonUtils.getObjectMapper().createArrayNode();
        for (JIPipeGraphElementChange change : changes) {
            ObjectNode entry = array.addObject();
            entry.put("change", change.getType().name().toLowerCase());
            entry.put(kind == JIPipeGraphElementChange.ElementKind.Node ? "uuid" : "key", change.getKey());
            entry.set("before", change.getBefore());
            entry.set("after", change.getAfter());
        }
        return array;
    }

    private static List<JIPipeGraphElementChange> changesFromJson(JsonNode array, JIPipeGraphElementChange.ElementKind kind) {
        String idField = kind == JIPipeGraphElementChange.ElementKind.Node ? "uuid" : "key";
        List<JIPipeGraphElementChange> changes = new ArrayList<>();
        if (array != null && array.isArray()) {
            for (JsonNode entry : array) {
                changes.add(new JIPipeGraphElementChange(
                        typeFromJson(entry.get("change").asText()),
                        kind,
                        entry.get(idField).asText(),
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
