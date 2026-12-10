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

package org.hkijena.jipipe.api.knowledge;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * The KDB retrieval artifact: the JSON file that a package-time generator
 * writes from the shipped corpus and that {@code KnowledgeService} loads at
 * runtime.
 * <p>
 * The artifact carries a format marker, a generator string, a content hash
 * of the corpus, the per-document token streams of the lexical index, the
 * declared relation edges, and a behavior snapshot of the live retrieval
 * lanes over a set of curated queries.
 * <p>
 * The JSON is built and read through Jackson tree nodes only, with the
 * fields in a fixed order: writes are byte-deterministic for a given
 * artifact, and the double values of the snapshot round-trip exactly.
 * Snapshot lanes are stored in the canonical lane order (see {@link
 * SnapshotEntry}), so the bytes do not depend on set iteration order.
 * Loading is fail-closed: an unknown format marker, malformed JSON, a
 * duplicate document key, or a missing file all yield an empty result,
 * never an exception.
 */
public final class KdbRetrievalArtifact {

    /**
     * The format marker of the artifact. This value is persisted in shipped
     * files and must stay stable; load refuses any other marker.
     */
    public static final String FORMAT = "jipipe-kdb-index-1";

    private KdbRetrievalArtifact() {
    }

    /**
     * The artifact header: the format marker, the generator string that
     * documents the scoring parameters, and the corpus content hash.
     */
    public record Header(String format, String generator, String corpusHash) {
    }

    /**
     * One snapshot result: an entry with the lanes that contributed to its
     * score and the combined score. The lanes are stored and written in the
     * canonical lane order (lexical, vector, relation, the order {@link
     * KnowledgeService} puts into {@link KnowledgeResult}), so the JSON
     * bytes are stable across JVMs.
     */
    public record SnapshotEntry(String entryKey, List<String> lanes, double score) {
    }

    /**
     * One snapshot row: a curated query and its ordered results.
     */
    public record SnapshotRow(String id, String query, List<SnapshotEntry> results) {
    }

    /**
     * The complete artifact: header, per-document token streams, relation
     * edges, and behavior snapshot.
     */
    public record Artifact(Header header,
                           Map<String, List<String>> documentTokens,
                           List<KdbEntryGraph.StoredEdge> edges,
                           List<SnapshotRow> snapshot) {
    }

    /**
     * Writes the artifact to the given path, pretty-printed with a trailing
     * newline. The write is atomic: the file is rendered to a temp file in
     * the same directory and moved into place.
     *
     * @param artifact the artifact to write
     * @param output   the destination file
     * @throws IOException if writing or moving fails
     */
    public static void write(Artifact artifact, Path output) throws IOException {
        String json = render(artifact);
        Path parent = output.toAbsolutePath().getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Path temp = Files.createTempFile(parent, ".kdb-index-", ".tmp");
        try {
            Files.writeString(temp, json, StandardCharsets.UTF_8);
            try {
                Files.move(temp, output, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temp, output, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    /**
     * Renders the artifact to a file directly, without a temp-file side step:
     * the generator's staged write targets a unique staging file that only
     * this run knows, and the staging-to-destination move is where the
     * atomicity and the REPLACE_EXISTING semantics live.
     * <p>
     * Package-private: the generator's staged write is the only caller.
     *
     * @param artifact the artifact to write
     * @param target   the file to write to (created or truncated)
     * @throws IOException if writing fails
     */
    static void writeRendered(Artifact artifact, Path target) throws IOException {
        Files.writeString(target, render(artifact), StandardCharsets.UTF_8);
    }

    /**
     * Renders the artifact as the exact JSON text the {@code write} methods
     * persist: fields in the documented order, pretty-printed, with a
     * trailing newline. Serialization failures (a value Jackson cannot
     * write) are rethrown as an {@link IllegalStateException}: the artifact
     * model is a plain-data record, so a serialization failure is a defect,
     * not a runtime condition.
     */
    private static String render(Artifact artifact) {
        ObjectMapper mapper = new ObjectMapper();
        ObjectNode root = mapper.createObjectNode();
        root.put("format", artifact.header().format());
        root.put("generator", artifact.header().generator());
        root.put("corpusHash", artifact.header().corpusHash());
        ArrayNode documents = root.putArray("documents");
        for (Map.Entry<String, List<String>> document : artifact.documentTokens().entrySet()) {
            ObjectNode node = documents.addObject();
            node.put("entryKey", document.getKey());
            ArrayNode tokens = node.putArray("tokens");
            for (String token : document.getValue()) {
                tokens.add(token);
            }
        }
        ArrayNode edges = root.putArray("edges");
        for (KdbEntryGraph.StoredEdge edge : artifact.edges()) {
            ObjectNode node = edges.addObject();
            node.put("source", edge.source());
            node.put("target", edge.target());
            node.put("slot", edge.slot());
        }
        ArrayNode snapshot = root.putArray("snapshot");
        for (SnapshotRow row : artifact.snapshot()) {
            ObjectNode node = snapshot.addObject();
            node.put("id", row.id());
            node.put("query", row.query());
            ArrayNode results = node.putArray("results");
            for (SnapshotEntry entry : row.results()) {
                ObjectNode entryNode = results.addObject();
                entryNode.put("entryKey", entry.entryKey());
                ArrayNode lanes = entryNode.putArray("lanes");
                // The written lane order is always the canonical lane order
                // (lexical, vector, relation), independent of the order the
                // caller's set iterates in: the persisted bytes must not
                // depend on JDK set iteration order, which varies across
                // JVMs.
                for (String lane : KnowledgeService.canonicalLanes(entry.lanes())) {
                    lanes.add(lane);
                }
                entryNode.put("score", entry.score());
            }
        }
        try {
            return mapper.writerWithDefaultPrettyPrinter().writeValueAsString(root) + "\n";
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("The KDB retrieval artifact could not be serialized", e);
        }
    }

    /**
     * Loads the artifact from the given file.
     * <p>
     * This never throws: a missing file, malformed JSON, a root that is not
     * a JSON object, a format marker different from {@link #FORMAT}, or any
     * structural surprise in the body sections all yield an empty result.
     *
     * @param file the artifact file
     * @return the artifact, or empty if it cannot be loaded
     */
    public static Optional<Artifact> load(Path file) {
        try {
            if (!Files.isRegularFile(file)) {
                return Optional.empty();
            }
            JsonNode root = new ObjectMapper().readTree(Files.readAllBytes(file));
            if (root == null || !root.isObject()) {
                return Optional.empty();
            }
            if (!FORMAT.equals(root.path("format").asText())) {
                return Optional.empty();
            }
            JsonNode generatorNode = root.get("generator");
            JsonNode corpusHashNode = root.get("corpusHash");
            JsonNode documentsNode = root.get("documents");
            JsonNode edgesNode = root.get("edges");
            JsonNode snapshotNode = root.get("snapshot");
            if (!isTextual(generatorNode) || !isTextual(corpusHashNode)
                    || !isArray(documentsNode) || !isArray(edgesNode) || !isArray(snapshotNode)) {
                return Optional.empty();
            }
            Map<String, List<String>> documentTokens = new LinkedHashMap<>();
            for (JsonNode document : documentsNode) {
                if (!isObject(document)) {
                    return Optional.empty();
                }
                JsonNode keyNode = document.get("entryKey");
                JsonNode tokensNode = document.get("tokens");
                if (!isTextual(keyNode) || !isArray(tokensNode)) {
                    return Optional.empty();
                }
                List<String> tokens = new ArrayList<>();
                for (JsonNode token : tokensNode) {
                    if (!isTextual(token)) {
                        return Optional.empty();
                    }
                    tokens.add(token.asText());
                }
                // Duplicate document keys are a malformed artifact: a later
                // entry would silently overwrite an earlier one and the
                // document key set would no longer describe the payload.
                // Fail closed instead of guessing which one wins.
                if (documentTokens.containsKey(keyNode.asText())) {
                    return Optional.empty();
                }
                documentTokens.put(keyNode.asText(), tokens);
            }
            List<KdbEntryGraph.StoredEdge> edges = new ArrayList<>();
            for (JsonNode edge : edgesNode) {
                if (!isObject(edge)) {
                    return Optional.empty();
                }
                JsonNode sourceNode = edge.get("source");
                JsonNode targetNode = edge.get("target");
                JsonNode slotNode = edge.get("slot");
                if (!isTextual(sourceNode) || !isTextual(targetNode) || !isTextual(slotNode)) {
                    return Optional.empty();
                }
                edges.add(new KdbEntryGraph.StoredEdge(sourceNode.asText(), targetNode.asText(), slotNode.asText()));
            }
            List<SnapshotRow> snapshot = new ArrayList<>();
            for (JsonNode row : snapshotNode) {
                if (!isObject(row)) {
                    return Optional.empty();
                }
                JsonNode idNode = row.get("id");
                JsonNode queryNode = row.get("query");
                JsonNode resultsNode = row.get("results");
                if (!isTextual(idNode) || !isTextual(queryNode) || !isArray(resultsNode)) {
                    return Optional.empty();
                }
                List<SnapshotEntry> results = new ArrayList<>();
                for (JsonNode entry : resultsNode) {
                    if (!isObject(entry)) {
                        return Optional.empty();
                    }
                    JsonNode keyNode = entry.get("entryKey");
                    JsonNode lanesNode = entry.get("lanes");
                    JsonNode scoreNode = entry.get("score");
                    if (!isTextual(keyNode) || !isArray(lanesNode) || !isNumber(scoreNode)) {
                        return Optional.empty();
                    }
                    List<String> lanes = new ArrayList<>();
                    for (JsonNode lane : lanesNode) {
                        if (!isTextual(lane)) {
                            return Optional.empty();
                        }
                        lanes.add(lane.asText());
                    }
                    results.add(new SnapshotEntry(keyNode.asText(), lanes, scoreNode.asDouble()));
                }
                snapshot.add(new SnapshotRow(idNode.asText(), queryNode.asText(), results));
            }
            Header header = new Header(FORMAT, generatorNode.asText(), corpusHashNode.asText());
            return Optional.of(new Artifact(header, documentTokens, edges, snapshot));
        } catch (Exception e) {
            return Optional.empty();
        }
    }

    private static boolean isObject(JsonNode node) {
        return node != null && node.isObject();
    }

    private static boolean isArray(JsonNode node) {
        return node != null && node.isArray();
    }

    private static boolean isTextual(JsonNode node) {
        return node != null && node.isTextual();
    }

    private static boolean isNumber(JsonNode node) {
        return node != null && node.isNumber();
    }
}
