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
import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.api.data.JIPipeDataSlot;
import org.hkijena.jipipe.api.nodes.JIPipeGraph;
import org.hkijena.jipipe.api.nodes.JIPipeGraphNode;
import org.hkijena.jipipe.api.nodes.JIPipeNodeInfo;
import org.hkijena.jipipe.api.notifications.JIPipeNotificationInbox;
import org.hkijena.jipipe.api.validation.JIPipeValidationReport;
import org.hkijena.jipipe.api.validation.JIPipeValidationReportContext;
import org.hkijena.jipipe.utils.json.JsonUtils;

import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * A point-in-time snapshot of a {@link JIPipeGraph}: every node serialized to its
 * on-disk JSON, every edge as a record of its user-can-disconnect flag and metadata,
 * and the per-node visibility sets. The state holds no references to the graph or
 * its nodes, so it remains valid after the graph changes.
 * <p>
 * This is the unit of the diff journal: two states are compared to derive the delta
 * of a mutation, and the delta is applied to the graph on undo/redo.
 */
public class JIPipeGraphState {

    /**
     * The field of the serialized node JSON holding the UUID of the compartment the node
     * is a member of (empty string = no compartment). Package-private: the only readers
     * are the state and the differ of this package.
     */
    static final String COMPARTMENT_FIELD = "jipipe:graph-compartment";

    private final Map<String, JsonNode> nodeStates;
    private final Map<String, JsonNode> edgeStates;
    private final Map<String, Set<UUID>> visibilitySets;

    /**
     * Creates a graph state from the given element maps. The maps are wrapped in
     * unmodifiable views, so the caller may keep the originals. Package-private:
     * states are created by {@link #capture(JIPipeGraph)} and by the fold of the
     * differ, and never by callers outside the package.
     *
     * @param nodeStates     node UUID string to serialized node JSON
     * @param edgeStates     edge key to edge record
     * @param visibilitySets node UUID string to visibility set
     */
    JIPipeGraphState(Map<String, JsonNode> nodeStates, Map<String, JsonNode> edgeStates, Map<String, Set<UUID>> visibilitySets) {
        this.nodeStates = Collections.unmodifiableMap(nodeStates);
        this.edgeStates = Collections.unmodifiableMap(edgeStates);
        this.visibilitySets = Collections.unmodifiableMap(visibilitySets);
    }

    /**
     * Builds a graph state from pre-existing element maps: the reconstruction seam for
     * states that were not captured from a live graph. The primary consumer is the
     * persistent document history (wave D): a snapshot's per-element objects (the
     * materialized form of the engine's capture, see the {@code
     * org.hkijena.jipipe.api.history.persistent} package) assemble into a state that
     * diffs against captures ({@link org.hkijena.jipipe.api.history.diff.JIPipeGraphDiffer#diff
     * JIPipeGraphDiffer.diff}) like any captured state.
     * <p>
     * The maps are shallow-copied into the state (the element trees are shared, never
     * modified: the same read-only contract the differ applies to captured states).
     * The visibility sets are given per node as compartment UUID STRINGS - the form
     * the {@code jipipe:visible-compartments} stamp of a snapshot's node objects
     * holds - and are parsed to UUIDs; a node without an entry gets the empty set.
     * This parse is MORE LENIENT than the fold's stamp reader ({@code
     * JIPipeGraphDiffer.foldVisibilitySet}, which throws on a malformed UUID value):
     * the assembler skips malformed and empty strings, so a corrupted stamp degrades
     * to a visibility difference the diff surfaces instead of an assembly failure.
     *
     * @param nodeStates     node UUID string to serialized node JSON
     * @param edgeStates     edge key to edge record ({@code user-can-disconnect} +
     *                       {@code metadata}, the capture's record shape)
     * @param visibilitySets node UUID string to the set of compartment UUID strings
     *                       the node was visible in
     * @return the graph state over the given elements
     */
    public static JIPipeGraphState assemble(Map<String, JsonNode> nodeStates, Map<String, JsonNode> edgeStates,
                                            Map<String, Set<String>> visibilitySets) {
        Objects.requireNonNull(nodeStates, "nodeStates");
        Objects.requireNonNull(edgeStates, "edgeStates");
        Objects.requireNonNull(visibilitySets, "visibilitySets");
        Map<String, Set<UUID>> visibility = new LinkedHashMap<>();
        for (Map.Entry<String, Set<String>> entry : visibilitySets.entrySet()) {
            Set<UUID> set = new HashSet<>();
            if (entry.getValue() != null) {
                for (String value : entry.getValue()) {
                    UUID uuid = parseCompartmentUuid(value);
                    if (uuid != null) {
                        set.add(uuid);
                    }
                }
            }
            visibility.put(entry.getKey(), Collections.unmodifiableSet(set));
        }
        return new JIPipeGraphState(new LinkedHashMap<>(nodeStates), new LinkedHashMap<>(edgeStates), visibility);
    }

    /**
     * Parses one compartment UUID string of an assembled visibility set, or null for
     * a malformed or empty value (tolerance, see {@link #assemble}).
     */
    private static UUID parseCompartmentUuid(String value) {
        if (value == null || value.isEmpty()) {
            return null;
        }
        try {
            return UUID.fromString(value);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /**
     * Captures the current state of a graph. Nodes are serialized through the same
     * JSON the graph itself writes (so {@link #deserializeNode(JsonNode,
     * JIPipeValidationReportContext, JIPipeValidationReport)} is the exact inverse),
     * edges are recorded under their {@link #edgeKey(UUID, String, UUID, String)},
     * and visibility sets are copied so later mutations of the graph do not leak
     * into the snapshot.
     *
     * @param graph the graph to capture
     * @return the snapshot of the graph
     */
    public static JIPipeGraphState capture(JIPipeGraph graph) {
        Map<String, JsonNode> nodeStates = new LinkedHashMap<>();
        Map<String, Set<UUID>> visibilitySets = new LinkedHashMap<>();
        for (JIPipeGraphNode node : graph.getGraphNodes()) {
            UUID uuid = graph.getUUIDOf(node);
            nodeStates.put(uuid.toString(), JsonUtils.toJsonNode(node));
            visibilitySets.put(uuid.toString(), Collections.unmodifiableSet(
                    new HashSet<>(graph.getVisibleCompartmentUUIDsOf(node))));
        }

        Map<String, JsonNode> edgeStates = new LinkedHashMap<>();
        for (Map.Entry<JIPipeDataSlot, JIPipeDataSlot> edge : graph.getSlotEdges()) {
            JIPipeDataSlot source = edge.getKey();
            JIPipeDataSlot target = edge.getValue();
            String key = edgeKey(graph.getUUIDOf(source.getNode()), source.getName(),
                    graph.getUUIDOf(target.getNode()), target.getName());
            ObjectNode record = JsonUtils.getObjectMapper().createObjectNode();
            record.put("user-can-disconnect", graph.canUserDisconnect(source, target));
            record.set("metadata", JsonUtils.toJsonNode(graph.getGraph().getEdge(source, target)));
            edgeStates.put(key, record);
        }

        return new JIPipeGraphState(nodeStates, edgeStates, visibilitySets);
    }

    /**
     * Returns the serialized node JSON of every node of the captured graph.
     *
     * @return unmodifiable map from node UUID string to node JSON, in the order
     * the graph returned its nodes
     */
    public Map<String, JsonNode> getNodeStates() {
        return nodeStates;
    }

    /**
     * Returns the edge records of the captured graph.
     *
     * @return unmodifiable map from {@link #edgeKey(UUID, String, UUID, String)} to
     * a record with the {@code "user-can-disconnect"} boolean and the serialized
     * {@code "metadata"} of the edge
     */
    public Map<String, JsonNode> getEdgeStates() {
        return edgeStates;
    }

    /**
     * Returns the visibility sets of the captured graph: the extra compartments in
     * which each node was visible.
     *
     * @return unmodifiable map from node UUID string to an unmodifiable copy of the
     * compartment UUID set
     */
    public Map<String, Set<UUID>> getVisibilitySets() {
        return visibilitySets;
    }

    /**
     * Returns the compartment the given node was in at capture time, read from the
     * serialized node JSON.
     *
     * @param nodeUuid the UUID string of a node in this state
     * @return the compartment UUID, or null if the node is not in this state, has no
     * compartment (empty string, i.e. the default location), or the field is missing
     */
    public UUID getCompartmentOfNode(String nodeUuid) {
        return compartmentOf(nodeStates.get(nodeUuid));
    }

    /**
     * The single reader of the {@link #COMPARTMENT_FIELD} on a serialized node tree: the
     * compartment the node is a member of, or null for the default location (missing or empty
     * field) and for a malformed value (a compartment reference is always a well-formed UUID in
     * practice; returning null on a malformed one keeps the readers of the field - the journal's
     * member computation and the delta summarizer - from taking down a user interaction over a
     * corrupt value). Shared by the state's {@link #getCompartmentOfNode(String)}, the journal's
     * {@code computeMembers} (a different package, hence public), and the delta summarizer, so
     * the field is parsed in exactly one place.
     *
     * @param nodeJson a serialized node tree, or null
     * @return the compartment UUID, or null when the node is absent, has no compartment (missing
     * or empty field), or carries a malformed value
     */
    public static UUID compartmentOf(JsonNode nodeJson) {
        if (nodeJson == null) {
            return null;
        }
        JsonNode compartment = nodeJson.get(COMPARTMENT_FIELD);
        if (compartment == null || !compartment.isTextual()) {
            return null;
        }
        String value = compartment.asText();
        if (value.isEmpty()) {
            return null;
        }
        try {
            return UUID.fromString(value);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /**
     * Builds the key of an edge in the state maps: the source node UUID, the source
     * slot name in the source node's output slot key space, the target node UUID,
     * and the target slot name in the target node's input slot key space.
     * <p>
     * The definition lives here rather than in the differ so that state and delta
     * share exactly one key format.
     *
     * @param sourceNode UUID of the source node
     * @param sourceSlot name of the output slot in the source node
     * @param targetNode UUID of the target node
     * @param targetSlot name of the input slot in the target node
     * @return the key, formatted as {@code <src>|<slot>-><tgt>|<slot>}
     */
    public static String edgeKey(UUID sourceNode, String sourceSlot, UUID targetNode, String targetSlot) {
        return sourceNode + "|" + sourceSlot + "->" + targetNode + "|" + targetSlot;
    }

    /**
     * Deserializes a node from a captured node JSON, the per-node part of
     * {@link JIPipeGraph#nodesFromJson(JsonNode, JIPipeValidationReportContext,
     * JIPipeValidationReport, org.hkijena.jipipe.api.notifications.JIPipeNotificationInbox)}
     * without graph registration: the lookup of the node info by
     * {@code jipipe:node-info-id}, the instantiation, and the {@code fromJson} call.
     * The node's UUID only materializes when the caller registers it in a graph.
     *
     * @param nodeJson  the serialized node JSON
     * @param context   the context for the issue reporting
     * @param issues    issues reported during deserializing
     * @return the deserialized node, or null if the node type is unknown (an error
     * is then reported to {@code issues})
     */
    public static JIPipeGraphNode deserializeNode(JsonNode nodeJson, JIPipeValidationReportContext context, JIPipeValidationReport issues) {
        String id = nodeJson.get("jipipe:node-info-id").asText();
        if (!JIPipe.getNodes().hasNodeInfoWithId(id)) {
            context.error()
                    .title("Unable to find node type '" + id + "'!")
                    .explanation("The JSON data requested to load a node of type '" + id + "', but it is not known to JIPipe.")
                    .solution("Please check if all extensions are are correctly loaded.")
                    .details(JsonUtils.toPrettyJsonString(nodeJson))
                    .report(issues);
            return null;
        }

        JIPipeNodeInfo info = JIPipe.getNodes().getInfoById(id);
        JIPipeGraphNode node = info.newInstance();
        node.fromJson(nodeJson, context, issues, new JIPipeNotificationInbox());
        return node;
    }
}
