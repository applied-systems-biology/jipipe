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

package org.hkijena.jipipe.api.history.persistent;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.NullNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.hkijena.jipipe.api.history.diff.JIPipeGraphDiffer;
import org.hkijena.jipipe.api.project.JIPipeProject;
import org.hkijena.jipipe.api.project.jipx.JIPipeAISessionsPart;
import org.hkijena.jipipe.api.project.jipx.JIPipeProjectParts;
import org.hkijena.jipipe.utils.json.JsonUtils;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;

/**
 * The snapshot materializer (wave D, #1419): turns a project's materialized state into a
 * {@link JIPipeSnapshotContent}, the content-addressed document state whose shape matches
 * the C1 diff engine's capture exactly.
 * <p>
 * <b>One implementation, two triggers</b> (plan Design decision 5): the save path hands
 * over the part documents the writer just materialized
 * ({@link #materialize(Map)}, no second project serialization); the manual and agent
 * snapshot paths serialize the project once via
 * {@link JIPipeProjectParts#sliceParts(JIPipeProject)} and delegate to the same slicing
 * ({@link #materialize(JIPipeProject)}). Both produce identical content for identical
 * state.
 * <p>
 * <b>Path scheme</b> (pinned): per graph element {@code graph/nodes/<node-uuid>},
 * {@code graph/edges/<edge-key>}, {@code compartment-graph/nodes/<uuid>},
 * {@code compartment-graph/edges/<edge-key>} sliced from the {@code graph} and
 * {@code compartments} part documents, plus one whole-document object per present
 * remaining part ({@code metadata}, {@code dependencies}, {@code runtime-partitions},
 * {@code run-sets}, {@code settings}, {@code additional-metadata},
 * {@code jipipe:doc:parameters}; a missing optional part is omitted from the tree, never
 * stored as null). {@code ai-sessions} is deliberately absent: session artifacts are not
 * document state. Edge keys use the C1 {@code JIPipeGraphState.edgeKey} format
 * ({@code <src>|<slot>-><tgt>|<slot>}); the sliced edge record stores
 * {@code {user-can-disconnect, metadata}} exactly as the engine's capture does.
 * <p>
 * <b>Object bytes are canonical compact JSON</b> (UTF-8, no pretty print, via the global
 * mapper); the hash is the SHA-256 hex of the bytes (backup-store precedent), so identical
 * content produces identical hashes (dedup). The tree maps paths to hashes and is kept in
 * sorted path order, so the tree document is a pure function of the (path, hash) set:
 * identical states produce identical tree hashes even where the save's own element order
 * may vary.
 * <p>
 * <b>Normalizations against the raw part documents</b> (the save carries strictly less
 * than a live session, and the snapshot is the document's state, so the sliced objects are
 * pinned to the form of the reloaded document, which is what snapshot-vs-live comparisons
 * after a save/load cycle see):
 * <ul>
 * <li><b>Edge records:</b> the {@code user-can-disconnect} value is derived from the
 * edge document's {@code metadata} (absent = {@code true}, the deserialization default
 * of the reconnect): {@code JIPipeGraphEdge} serializes the flag inside the {@code
 * metadata} object ONLY when false (omit-when-default convention; the other members
 * are {@code ui-shape}, {@code uuid}, and {@code control-points}), and {@code
 * JIPipeGraph.edgesFromJson} reconnects the edge with the stored flag, so the derived
 * value is the value a reloaded project has - the same value the engine's live capture
 * reads off the edge ({@code canUserDisconnect}).</li>
 * <li><b>Compartment-output visibility:</b> the {@code jipipe:visible-compartments} stamp
 * of the engine's comparison form ({@code JIPipeGraphDiffer}, the same convention the
 * coalescer's capture uses) is derived for the auto-created compartment-output nodes and
 * written into their stored node JSON: the project re-derives these sets from the
 * compartment-graph wiring at load time ({@code JIPipeProject.fromJson} runs
 * {@code updateCompartmentVisibility}), so they are document state that the snapshot must
 * carry. The derivation mirrors the project's rule: the output node of compartment X named
 * S is visible in every compartment T with a compartment-graph edge {@code X|S -> T}.
 * All other visibility sets are session state that the save does not serialize; their
 * stamp is absent, which the engine reads as the empty set of the reloaded document.</li>
 * <li><b>Dependencies order:</b> the {@code dependencies} part is the serialization of a
 * {@code HashSet} ({@code JIPipeDependency.simplifyAndMinimize}), so its element order is
 * not stable across serializations; the slicer sorts the array by canonical JSON so
 * identical content produces identical hashes. The order is irrelevant to the reader (the
 * project reads the dependencies as a set).</li>
 * </ul>
 */
public final class JIPipePersistentSnapshots {

    /**
     * The registered node type id of the auto-created compartment-output nodes
     * ({@code JIPipeProjectCompartmentOutput}), the only node kind whose visibility the
     * project derives from the compartment-graph wiring.
     */
    private static final String COMPARTMENT_OUTPUT_INFO_ID = "jipipe:compartment-output";

    private static final HexFormat HEX = HexFormat.of();

    private JIPipePersistentSnapshots() {
    }

    /**
     * Materializes the snapshot of a project's current state: slices the project into its
     * part documents (one explicit serialization, inherent to a mid-session snapshot) and
     * delegates to {@link #materialize(Map)}.
     *
     * @param project the project to snapshot
     * @return the content-addressed snapshot
     * @throws IOException thrown by the serialization
     */
    public static JIPipeSnapshotContent materialize(JIPipeProject project) throws IOException {
        return materialize(JIPipeProjectParts.sliceParts(project));
    }

    /**
     * Materializes the snapshot from already-materialized part documents (the save path:
     * the writer hands over the parts it just wrote, no second project serialization).
     * The two graph parts are sliced per element, every other present part becomes one
     * whole-document object.
     *
     * @param partDocuments part key to part document (as from
     *                      {@link JIPipeProjectParts#sliceParts(JIPipeProject)})
     * @return the content-addressed snapshot
     */
    public static JIPipeSnapshotContent materialize(Map<String, JsonNode> partDocuments) {
        Map<String, String> tree = new TreeMap<>();
        Map<String, byte[]> objects = new LinkedHashMap<>();

        JsonNode graph = partDocuments.get("graph");
        JsonNode compartments = partDocuments.get("compartments");
        Map<String, Set<UUID>> derivedVisibility =
                deriveCompartmentOutputVisibility(graph, compartments == null ? null : compartments.get("compartment-graph"));

        sliceGraph(tree, objects, "graph", graph, derivedVisibility);
        if (compartments != null) {
            sliceGraph(tree, objects, "compartment-graph", compartments.get("compartment-graph"), Map.of());
        }

        // Every remaining part of the parts table becomes one whole-document object.
        // The two graph parts are sliced per element above, and ai-sessions is never
        // document state, so the snapshot tree holds no such path.
        for (String partKey : JIPipeProjectParts.PART_KEYS) {
            if (partKey.equals("graph") || partKey.equals("compartments")
                    || partKey.equals(JIPipeAISessionsPart.PART_KEY)) {
                continue;
            }
            JsonNode part = partDocuments.get(partKey);
            if (part == null) {
                continue;
            }
            if (partKey.equals("dependencies")) {
                part = sortArrayByCanonicalJson(part);
            }
            putObject(tree, objects, partKey, part);
        }

        return new JIPipeSnapshotContent(tree, objects);
    }

    /**
     * Derives the visibility sets of the graph's compartment-output nodes from the
     * compartment-graph wiring, mirroring the project's {@code updateCompartmentVisibility}:
     * the output node of compartment X named S is visible in every compartment T with a
     * compartment-graph edge {@code X|S -> T}.
     *
     * <p>
     * A legacy compartment-output node whose serialized
     * {@code jipipe:compartment:output-slot-name} is empty is not indexed and therefore
     * not stamped: in the wave D flow this is unreachable, because snapshots attach to
     * .jipx saves, which serialize the project's fixed-up state (empty slot names are
     * filled in before serialization).
     *
     * @return graph node UUID string to derived visibility set (empty for nodes without a
     * derived set)
     */
    private static Map<String, Set<UUID>> deriveCompartmentOutputVisibility(JsonNode graphDocument,
                                                                            JsonNode compartmentGraphDocument) {
        Map<String, Set<UUID>> result = new HashMap<>();
        if (graphDocument == null || compartmentGraphDocument == null) {
            return result;
        }

        // Index the graph's compartment-output nodes: owning compartment UUID to
        // (output slot name to node UUID)
        Map<String, Map<String, String>> outputNodes = new HashMap<>();
        JsonNode nodes = graphDocument.path("nodes");
        if (nodes.isObject()) {
            for (Map.Entry<String, JsonNode> entry : nodes.properties()) {
                JsonNode node = entry.getValue();
                if (COMPARTMENT_OUTPUT_INFO_ID.equals(node.path("jipipe:node-info-id").asText())) {
                    String compartment = node.path("jipipe:graph-compartment").asText("");
                    String outputSlotName = node.path("jipipe:compartment:output-slot-name").asText("");
                    outputNodes.computeIfAbsent(compartment, k -> new HashMap<>()).put(outputSlotName, entry.getKey());
                }
            }
        }

        JsonNode edges = compartmentGraphDocument.path("edges");
        if (!edges.isArray()) {
            return result;
        }
        for (JsonNode edge : edges) {
            String sourceCompartment = edge.path("source-node").asText();
            String outputSlotName = edge.path("source-slot").asText();
            UUID targetCompartment = parseUuid(edge.path("target-node").asText());
            Map<String, String> bySlotName = outputNodes.get(sourceCompartment);
            if (bySlotName == null || targetCompartment == null) {
                continue;
            }
            String outputNodeUuid = bySlotName.get(outputSlotName);
            if (outputNodeUuid == null) {
                continue;
            }
            result.computeIfAbsent(outputNodeUuid, k -> new TreeSet<>()).add(targetCompartment);
        }
        return result;
    }

    private static UUID parseUuid(String value) {
        try {
            return UUID.fromString(value);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /**
     * Slices one serialized graph document (the {@code nodes} map and the {@code edges}
     * array of a monolith graph field) into per-element objects under the given tree path
     * prefix. Nodes with a derived visibility set are stored with the set stamped into
     * their JSON (the engine's comparison form).
     * <p>
     * The slicer slices {@code nodes} and {@code edges} only: the graph-level
     * {@code additional-metadata} field (currently always empty, no production writer)
     * is not carried into the snapshot.
     */
    private static void sliceGraph(Map<String, String> tree, Map<String, byte[]> objects, String prefix,
                                   JsonNode graphDocument, Map<String, Set<UUID>> derivedVisibility) {
        if (graphDocument == null) {
            return;
        }
        JsonNode nodes = graphDocument.path("nodes");
        if (nodes.isObject()) {
            for (Map.Entry<String, JsonNode> entry : nodes.properties()) {
                JsonNode nodeJson = entry.getValue();
                Set<UUID> visibility = derivedVisibility.get(entry.getKey());
                if (visibility != null && !visibility.isEmpty()) {
                    ObjectNode copy = nodeJson.deepCopy();
                    ArrayNode array = JsonUtils.getObjectMapper().createArrayNode();
                    for (UUID uuid : new TreeSet<>(visibility)) {
                        array.add(uuid.toString());
                    }
                    copy.set(JIPipeGraphDiffer.VISIBLE_COMPARTMENTS_FIELD, array);
                    nodeJson = copy;
                }
                putObject(tree, objects, prefix + "/nodes/" + entry.getKey(), nodeJson);
            }
        }
        JsonNode edges = graphDocument.path("edges");
        if (edges.isArray()) {
            for (JsonNode edge : edges) {
                String key = edge.path("source-node").asText() + "|" + edge.path("source-slot").asText()
                        + "->" + edge.path("target-node").asText() + "|" + edge.path("target-slot").asText();
                ObjectNode record = JsonUtils.getObjectMapper().createObjectNode();
                // The engine capture's record shape; the value is derived from the
                // edge document's metadata (absent = true, the deserialization
                // default of the reconnect; see the class Javadoc's normalization
                // notes)
                record.put("user-can-disconnect", edge.path("metadata").path("user-can-disconnect").asBoolean(true));
                // Defensive, unreachable for writer output: a serialized edge always
                // carries a metadata field (null when empty)
                record.set("metadata", edge.has("metadata") ? edge.get("metadata") : NullNode.getInstance());
                putObject(tree, objects, prefix + "/edges/" + key, record);
            }
        }
    }

    /**
     * Returns the array with its elements sorted by their canonical JSON (a pure function
     * of the content, for sources whose element order is not stable).
     */
    private static JsonNode sortArrayByCanonicalJson(JsonNode array) {
        if (!array.isArray()) {
            return array;
        }
        try {
            List<Map.Entry<String, JsonNode>> entries = new ArrayList<>();
            for (JsonNode element : array) {
                entries.add(Map.entry(new String(JsonUtils.getObjectMapper().writeValueAsBytes(element), StandardCharsets.UTF_8), element));
            }
            entries.sort(Map.Entry.comparingByKey());
            ArrayNode sorted = JsonUtils.getObjectMapper().createArrayNode();
            for (Map.Entry<String, JsonNode> entry : entries) {
                sorted.add(entry.getValue());
            }
            return sorted;
        } catch (IOException e) {
            throw new IllegalStateException("Unable to canonicalize the array", e);
        }
    }

    /**
     * Stores one object: the canonical compact JSON bytes, keyed by their SHA-256 hex
     * (identical content is stored once), referenced from the tree under the given path.
     */
    private static void putObject(Map<String, String> tree, Map<String, byte[]> objects,
                                  String path, JsonNode node) {
        try {
            byte[] bytes = JsonUtils.getObjectMapper().writeValueAsBytes(node);
            String hash = sha256Hex(bytes);
            objects.putIfAbsent(hash, bytes);
            tree.put(path, hash);
        } catch (IOException e) {
            throw new IllegalStateException("Unable to serialize the snapshot object of the path '" + path + "'", e);
        }
    }

    private static String sha256Hex(byte[] bytes) {
        try {
            return HEX.formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 is not available", e);
        }
    }
}
