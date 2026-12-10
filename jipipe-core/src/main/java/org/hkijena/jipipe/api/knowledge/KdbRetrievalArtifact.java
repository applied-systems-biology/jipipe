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
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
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
 * Loading is fail-closed and reports why: a missing file is an absent
 * outcome (the silent development case), and a present file that cannot
 * be served is a rejected outcome carrying the reason and a detail
 * naming the cause.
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
     * Why a present artifact file was rejected. The reason travels into the
     * serving warning, so a broken package names what is wrong with it.
     */
    public enum RejectReason {
        /**
         * The format marker differs from {@link #FORMAT}.
         */
        UNSUPPORTED_FORMAT,
        /**
         * The file does not parse as JSON (or does not contain a JSON
         * object).
         */
        MALFORMED_JSON,
        /**
         * The file could not be read (an I/O failure).
         */
        IO_ERROR,
        /**
         * Two document entries carry the same entry key.
         */
        DUPLICATE_DOCUMENT_KEY,
        /**
         * The path exists but is not a regular file (a directory or special
         * file placed at the artifact name).
         */
        NOT_A_REGULAR_FILE,
        /**
         * Any other structural surprise: a missing or wrong-typed header
         * field or body section.
         */
        STRUCTURAL
    }

    /**
     * The outcome of loading a retrieval artifact: absent (the silent
     * development case), loaded, or rejected with a cause. The rejected
     * shape is what keeps a present-but-broken package from disappearing
     * silently: it carries the reason and a human-readable detail that the
     * serving warning includes.
     */
    public sealed interface LoadOutcome permits LoadOutcome.Absent, LoadOutcome.Loaded,
            LoadOutcome.Rejected {

        /**
         * The artifact file does not exist (the bundle carries no artifact,
         * the normal development path).
         */
        record Absent() implements LoadOutcome {
        }

        /**
         * The artifact loaded successfully.
         *
         * @param artifact the loaded artifact
         */
        record Loaded(Artifact artifact) implements LoadOutcome {
        }

        /**
         * The file exists but was rejected.
         *
         * @param reason the rejection reason
         * @param detail the human-readable cause, included in the serving
         *               warning
         */
        record Rejected(RejectReason reason, String detail) implements LoadOutcome {
        }
    }

    /**
     * Loads the artifact from the given file.
     * <p>
     * This never throws: every outcome is a {@link LoadOutcome}. A missing
     * file yields {@link LoadOutcome.Absent} (the silent case); a present
     * file that cannot be served yields {@link LoadOutcome.Rejected} with
     * the reason and a detail naming the cause: malformed JSON, a format
     * marker different from {@link #FORMAT}, a duplicate document key, a
     * read failure, a path that is not a regular file, or any structural
     * surprise in the body sections. An existence that cannot be determined
     * is a rejection too, not an absent outcome.
     *
     * @param file the artifact file
     * @return the load outcome: absent, loaded, or rejected with a cause
     */
    public static LoadOutcome load(Path file) {
        try {
            // The file state is determined with readAttributes, not an
            // exists() probe: an exists() that returns false can mean
            // "absent" or "existence cannot be determined", and only the
            // former is the silent development case (ruling of 2026-12-10,
            // round 4).
            BasicFileAttributes attributes;
            try {
                attributes = Files.readAttributes(file, BasicFileAttributes.class);
            } catch (NoSuchFileException e) {
                return new LoadOutcome.Absent();
            } catch (IOException | SecurityException e) {
                return new LoadOutcome.Rejected(RejectReason.IO_ERROR,
                        "the file state could not be determined: " + describe(e));
            }
            if (!attributes.isRegularFile()) {
                return new LoadOutcome.Rejected(RejectReason.NOT_A_REGULAR_FILE,
                        "the path exists but is not a regular file");
            }
            JsonNode root;
            try {
                byte[] bytes = Files.readAllBytes(file);
                try {
                    root = new ObjectMapper().readTree(bytes);
                } catch (JsonProcessingException e) {
                    return new LoadOutcome.Rejected(RejectReason.MALFORMED_JSON,
                            "the file does not parse as JSON: " + e.getMessage());
                }
            } catch (IOException e) {
                return new LoadOutcome.Rejected(RejectReason.IO_ERROR,
                        "the file could not be read: " + e.getMessage());
            }
            if (root == null || !root.isObject()) {
                return new LoadOutcome.Rejected(RejectReason.MALFORMED_JSON,
                        "the file does not contain a JSON object");
            }
            if (!FORMAT.equals(root.path("format").asText())) {
                return new LoadOutcome.Rejected(RejectReason.UNSUPPORTED_FORMAT,
                        "the format marker is '" + root.path("format").asText()
                                + "' but '" + FORMAT + "' was expected");
            }
            JsonNode generatorNode = root.get("generator");
            JsonNode corpusHashNode = root.get("corpusHash");
            JsonNode documentsNode = root.get("documents");
            JsonNode edgesNode = root.get("edges");
            JsonNode snapshotNode = root.get("snapshot");
            if (!isTextual(generatorNode) || !isTextual(corpusHashNode)
                    || !isArray(documentsNode) || !isArray(edgesNode) || !isArray(snapshotNode)) {
                throw new StructuralException("the file is missing the generator or corpusHash header"
                        + " fields, or the documents, edges, or snapshot body array");
            }
            Map<String, List<String>> documentTokens = new LinkedHashMap<>();
            for (JsonNode document : documentsNode) {
                if (!isObject(document)) {
                    throw new StructuralException("a document entry is not a JSON object");
                }
                JsonNode keyNode = document.get("entryKey");
                JsonNode tokensNode = document.get("tokens");
                if (!isTextual(keyNode) || !isArray(tokensNode)) {
                    throw new StructuralException("a document entry is missing its entryKey string"
                            + " or its tokens array");
                }
                List<String> tokens = new ArrayList<>();
                for (JsonNode token : tokensNode) {
                    if (!isTextual(token)) {
                        throw new StructuralException("a document token is not a string");
                    }
                    tokens.add(token.asText());
                }
                // Duplicate document keys are a malformed artifact: a later
                // entry would silently overwrite an earlier one and the
                // document key set would no longer describe the payload.
                // Fail closed instead of guessing which one wins.
                if (documentTokens.containsKey(keyNode.asText())) {
                    return new LoadOutcome.Rejected(RejectReason.DUPLICATE_DOCUMENT_KEY,
                            "the document key '" + keyNode.asText() + "' appears twice");
                }
                documentTokens.put(keyNode.asText(), tokens);
            }
            List<KdbEntryGraph.StoredEdge> edges = new ArrayList<>();
            for (JsonNode edge : edgesNode) {
                if (!isObject(edge)) {
                    throw new StructuralException("an edge entry is not a JSON object");
                }
                JsonNode sourceNode = edge.get("source");
                JsonNode targetNode = edge.get("target");
                JsonNode slotNode = edge.get("slot");
                if (!isTextual(sourceNode) || !isTextual(targetNode) || !isTextual(slotNode)) {
                    throw new StructuralException("an edge entry is missing its source, target,"
                            + " or slot string");
                }
                edges.add(new KdbEntryGraph.StoredEdge(sourceNode.asText(), targetNode.asText(), slotNode.asText()));
            }
            List<SnapshotRow> snapshot = new ArrayList<>();
            for (JsonNode row : snapshotNode) {
                if (!isObject(row)) {
                    throw new StructuralException("a snapshot row is not a JSON object");
                }
                JsonNode idNode = row.get("id");
                JsonNode queryNode = row.get("query");
                JsonNode resultsNode = row.get("results");
                if (!isTextual(idNode) || !isTextual(queryNode) || !isArray(resultsNode)) {
                    throw new StructuralException("a snapshot row is missing its id, query, or"
                            + " results array");
                }
                List<SnapshotEntry> results = new ArrayList<>();
                for (JsonNode entry : resultsNode) {
                    if (!isObject(entry)) {
                        throw new StructuralException("a snapshot result is not a JSON object");
                    }
                    JsonNode keyNode = entry.get("entryKey");
                    JsonNode lanesNode = entry.get("lanes");
                    JsonNode scoreNode = entry.get("score");
                    if (!isTextual(keyNode) || !isArray(lanesNode) || !isNumber(scoreNode)) {
                        throw new StructuralException("a snapshot result is missing its entryKey"
                                + " string, lanes array, or numeric score");
                    }
                    List<String> lanes = new ArrayList<>();
                    for (JsonNode lane : lanesNode) {
                        if (!isTextual(lane)) {
                            throw new StructuralException("a snapshot lane is not a string");
                        }
                        lanes.add(lane.asText());
                    }
                    results.add(new SnapshotEntry(keyNode.asText(), lanes, scoreNode.asDouble()));
                }
                snapshot.add(new SnapshotRow(idNode.asText(), queryNode.asText(), results));
            }
            Header header = new Header(FORMAT, generatorNode.asText(), corpusHashNode.asText());
            return new LoadOutcome.Loaded(new Artifact(header, documentTokens, edges, snapshot));
        } catch (StructuralException e) {
            return new LoadOutcome.Rejected(RejectReason.STRUCTURAL, e.getMessage());
        } catch (Exception e) {
            // Nothing is silently dropped: any unexpected problem is a
            // rejection with its message in the detail.
            return new LoadOutcome.Rejected(RejectReason.MALFORMED_JSON, describe(e));
        }
    }

    /**
     * The human-readable cause of a failure for a rejection detail.
     */
    private static String describe(Throwable failure) {
        return failure.getMessage() != null ? failure.getMessage() : failure.toString();
    }

    /**
     * The internal marker for a structural surprise in the body sections:
     * caught at the edge of {@link #load} and turned into a rejected
     * outcome with its detail.
     */
    private static final class StructuralException extends RuntimeException {

        private StructuralException(String detail) {
            super(detail);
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
