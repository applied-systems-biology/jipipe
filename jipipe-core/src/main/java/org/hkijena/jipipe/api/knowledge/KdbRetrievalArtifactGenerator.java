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

import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * Builds the KDB retrieval artifact over a corpus and verifies what was
 * written (design spec 5.7).
 * <p>
 * The generator derives everything from the live corpus and the curated
 * queries: the two-lane service (lexical plus relation, no vector lane), the
 * per-document token streams the lexical index is built from, the declared
 * relation edges, and the behavior snapshot of every curated query. The
 * header's generator string summarizes the scoring constants from the live
 * values, so the artifact documents the exact search behavior it pins.
 * <p>
 * The binary check enforces the only hard contract (design spec 5.8): for
 * every curated query with a {@code find} key, that key must be within the
 * top results. Everything else (mustContain, mustNotContain, expectEmpty) is
 * an observation: evaluated and printed, never thrown.
 * <p>
 * The disk-side verification is the fail-closed seam: {@link
 * #verifyOnDisk(Path, List, List)} regenerates the expected artifact in
 * memory from the same inputs and compares it against the file loaded from
 * disk. A write-then-verify-against-self pattern could never fail, so the
 * comparison runs against the regenerated state, never against the artifact
 * that was just handed over. On any mismatch, or a missing or unloadable
 * file, the output is deleted and the failure is thrown: nothing partial
 * survives.
 * <p>
 * Corpus hash (ruling 3, 2026-12-10): the artifact's {@code corpusHash} is
 * the in-memory content hash of the parsed corpus, not a hash of the raw
 * files. {@link #corpusContentHash(List, List)} computes SHA-256 over a
 * canonical serialization of the parsed entries plus the parsed curated
 * queries; it is the single corpus-identity function. {@link #generate}
 * populates the header with it and {@link #verifyOnDisk} regenerates and
 * compares it, so the write and the read-back agree and the file round-trips
 * through {@code load}. The runtime serving check (design spec 5.7, Task 7)
 * recomputes it from the packaged entries plus the curated queries and
 * compares it against the shipped header.
 */
public final class KdbRetrievalArtifactGenerator {

    /**
     * The number of results the snapshot captures per curated query. A
     * stable value: it is the same limit the former golden test used, and it
     * is part of the generator header string.
     */
    public static final int SNAPSHOT_LIMIT = 10;

    private KdbRetrievalArtifactGenerator() {
    }

    /**
     * Builds the two-lane retrieval service over the given corpus: the
     * lexical and relation lanes, no vector lane. Exists so the generator
     * and its tests share one construction path.
     *
     * @param entries the loaded corpus entries
     * @return the service
     */
    public static KnowledgeService buildTwoLaneService(List<KdbEntry> entries) {
        return new KnowledgeService(entries);
    }

    /**
     * The canonical header generator string, built from the live scoring
     * constants so it can never drift from the search behavior it documents.
     * Public so the packaging step (a different module) and
     * {@link #verifyOnDisk} share one source of truth; the artifact written
     * by the generator must carry exactly this string for the disk-side
     * verification to accept it.
     *
     * @return the generator string
     */
    public static String generatorHeaderString() {
        return "bm25-k1=" + KdbLexicalIndex.K1
                + ", bm25-b=" + KdbLexicalIndex.B
                + ", rrf-k=" + KnowledgeService.RRF_K
                + ", limit=" + SNAPSHOT_LIMIT;
    }

    /**
     * Generates the retrieval artifact: the header, the per-document token
     * streams (the exact streams the lexical index is built from), the
     * declared relation edges, and the behavior snapshot of every curated
     * query.
     * <p>
     * The snapshot runs each curated query through the two-lane service at
     * {@link #SNAPSHOT_LIMIT} and records the results in order: the entry
     * key, the contributing lanes, and the fused score. The header's
     * {@code corpusHash} is the in-memory content hash of the parsed corpus
     * ({@link #corpusContentHash}).
     *
     * @param entries        the loaded corpus entries
     * @param curatedQueries the curated queries whose behavior is pinned
     * @param generator      the generator string to carry in the header;
     *                       pass {@link #generatorHeaderString()} for the
     *                       live constants
     * @return the generated artifact
     */
    public static KdbRetrievalArtifact.Artifact generate(List<KdbEntry> entries,
                                                         List<KdbCuratedQueries.KdbCuratedQuery> curatedQueries,
                                                         String generator) {
        Map<String, List<String>> documentTokens = new LinkedHashMap<>();
        for (KdbEntry entry : entries) {
            documentTokens.put(entry.getEntryKey(), KdbLexicalIndex.documentTokens(entry));
        }
        List<KdbEntryGraph.StoredEdge> edges = new KdbEntryGraph(entries).edges();
        List<KdbRetrievalArtifact.SnapshotRow> snapshot = snapshotRows(curatedQueries,
                buildTwoLaneService(entries));
        KdbRetrievalArtifact.Header header = new KdbRetrievalArtifact.Header(
                KdbRetrievalArtifact.FORMAT, generator, corpusContentHash(entries, curatedQueries));
        return new KdbRetrievalArtifact.Artifact(header, documentTokens, edges, snapshot);
    }

    /**
     * Runs every curated query through the service at {@link #SNAPSHOT_LIMIT}
     * and maps the results to snapshot rows, in query order and result order.
     */
    private static List<KdbRetrievalArtifact.SnapshotRow> snapshotRows(
            List<KdbCuratedQueries.KdbCuratedQuery> curatedQueries, KnowledgeService service) {
        List<KdbRetrievalArtifact.SnapshotRow> rows = new ArrayList<>();
        for (KdbCuratedQueries.KdbCuratedQuery query : curatedQueries) {
            List<KdbRetrievalArtifact.SnapshotEntry> results = new ArrayList<>();
            for (KnowledgeResult result : service.searchKnowledge(query.query(), null, null, SNAPSHOT_LIMIT)) {
                results.add(new KdbRetrievalArtifact.SnapshotEntry(result.entryKey(),
                        List.copyOf(result.lanes()), result.score()));
            }
            rows.add(new KdbRetrievalArtifact.SnapshotRow(query.id(), query.query(), results));
        }
        return rows;
    }

    /**
     * The binary findability check (design spec 5.8): for every curated
     * query with a {@code find} key, the key must be within the top results
     * at {@link #SNAPSHOT_LIMIT}. Queries without a {@code find} key are
     * observations and are not checked.
     *
     * @param curatedQueries the curated queries
     * @param service        the service to check against
     * @return one human-readable line per violation: the query id, the
     *         expected key, and the actual keys
     */
    public static List<String> binaryViolations(List<KdbCuratedQueries.KdbCuratedQuery> curatedQueries,
                                                KnowledgeService service) {
        List<String> violations = new ArrayList<>();
        for (KdbCuratedQueries.KdbCuratedQuery query : curatedQueries) {
            if (query.find() == null) {
                continue;
            }
            List<KnowledgeResult> results =
                    service.searchKnowledge(query.query(), null, null, SNAPSHOT_LIMIT);
            boolean found = results.stream().anyMatch(result -> query.find().equals(result.entryKey()));
            if (!found) {
                violations.add("Query '" + query.id() + "' must find '" + query.find()
                        + "' within the top " + SNAPSHOT_LIMIT + " results; got: "
                        + results.stream().map(KnowledgeResult::entryKey).collect(Collectors.joining(", ")));
            }
        }
        return violations;
    }

    /**
     * Verifies the artifact on disk against the state regenerated from the
     * same inputs: the expected artifact is rebuilt in memory from
     * {@code entries} and {@code curatedQueries} (the header from the live
     * generator string, the document tokens, the edges, the snapshot), the
     * file is loaded, and everything is compared: the header (format,
     * generator, corpus hash), the document token streams, the edge list, and
     * every snapshot row. The corpus is small, so no sampling.
     * <p>
     * On any mismatch, or a missing or unloadable file, the output file is
     * deleted and the failure is thrown: nothing partial survives.
     *
     * @param output         the artifact file to verify
     * @param entries        the loaded corpus entries the artifact was
     *                       generated from
     * @param curatedQueries the curated queries the snapshot was generated
     *                       from
     * @throws IllegalStateException if the file cannot be loaded or any part
     *                               of it disagrees with the regenerated
     *                               state
     */
    public static void verifyOnDisk(Path output,
                                    List<KdbEntry> entries,
                                    List<KdbCuratedQueries.KdbCuratedQuery> curatedQueries) {
        KdbRetrievalArtifact.Artifact expected = generate(entries, curatedQueries,
                generatorHeaderString());
        Optional<KdbRetrievalArtifact.Artifact> loaded = KdbRetrievalArtifact.load(output);
        if (loaded.isEmpty()) {
            removeOutput(output);
            throw new IllegalStateException("KDB retrieval artifact verification failed: the file "
                    + output + " is missing or could not be loaded");
        }
        String mismatch = describeMismatch(expected, loaded.get());
        if (mismatch != null) {
            removeOutput(output);
            throw new IllegalStateException("KDB retrieval artifact verification failed for "
                    + output + ": " + mismatch);
        }
    }

    /**
     * Writes the artifact and verifies it on disk against the state
     * regenerated from the same inputs.
     *
     * @param artifact       the artifact to write
     * @param output         the destination file
     * @param entries        the loaded corpus entries the artifact was
     *                       generated from
     * @param curatedQueries the curated queries the snapshot was generated
     *                       from
     * @throws IllegalStateException if the read-back verification fails (the
     *                               output is deleted in that case)
     * @throws IOException           if writing fails
     */
    public static void writeAndVerify(KdbRetrievalArtifact.Artifact artifact,
                                      Path output,
                                      List<KdbEntry> entries,
                                      List<KdbCuratedQueries.KdbCuratedQuery> curatedQueries)
            throws IOException {
        KdbRetrievalArtifact.write(artifact, output);
        verifyOnDisk(output, entries, curatedQueries);
    }

    /**
     * Prints the observations of every curated query: the full result list
     * plus, for queries with expectations, whether the mustContain,
     * mustNotContain, and expectEmpty pins held. Printed, never thrown: the
     * binary find is the only hard contract, the rest is best-effort
     * visibility (design spec 5.8).
     *
     * @param curatedQueries the curated queries
     * @param service        the service to evaluate against
     * @param out            the stream to print to
     */
    public static void printObservations(List<KdbCuratedQueries.KdbCuratedQuery> curatedQueries,
                                         KnowledgeService service,
                                         PrintStream out) {
        for (KdbCuratedQueries.KdbCuratedQuery query : curatedQueries) {
            List<KnowledgeResult> results =
                    service.searchKnowledge(query.query(), null, null, SNAPSHOT_LIMIT);
            List<String> resultKeys = results.stream().map(KnowledgeResult::entryKey)
                    .collect(Collectors.toList());
            out.println("[kdb-observation] " + query.id() + " '" + query.query() + "' -> " + resultKeys);
            if (!query.mustContain().isEmpty()) {
                boolean holds = query.mustContain().stream().allMatch(resultKeys::contains);
                out.println("[kdb-observation]   mustContain " + query.mustContain()
                        + ": " + (holds ? "held" : "BROKEN"));
            }
            if (!query.mustNotContain().isEmpty()) {
                boolean holds = query.mustNotContain().stream().noneMatch(resultKeys::contains);
                out.println("[kdb-observation]   mustNotContain " + query.mustNotContain()
                        + ": " + (holds ? "held" : "BROKEN"));
            }
            if (query.expectEmpty()) {
                boolean holds = results.isEmpty();
                out.println("[kdb-observation]   expectEmpty: " + (holds ? "held" : "BROKEN"));
            }
        }
    }

    /**
     * Describes the first disagreement between the expected and the loaded
     * artifact, or null when they match in every part.
     */
    private static String describeMismatch(KdbRetrievalArtifact.Artifact expected,
                                           KdbRetrievalArtifact.Artifact loaded) {
        if (!expected.header().equals(loaded.header())) {
            return "header mismatch: expected " + expected.header() + " but found " + loaded.header();
        }
        if (!expected.documentTokens().equals(loaded.documentTokens())) {
            return "document token streams mismatch: "
                    + describeDocumentMismatch(expected.documentTokens(), loaded.documentTokens());
        }
        if (!expected.edges().equals(loaded.edges())) {
            return "edge list mismatch: expected " + expected.edges() + " but found " + loaded.edges();
        }
        List<KdbRetrievalArtifact.SnapshotRow> expectedRows = expected.snapshot();
        List<KdbRetrievalArtifact.SnapshotRow> loadedRows = loaded.snapshot();
        if (expectedRows.size() != loadedRows.size()) {
            return "snapshot row count mismatch: expected " + expectedRows.size()
                    + " but found " + loadedRows.size();
        }
        for (int i = 0; i < expectedRows.size(); i++) {
            KdbRetrievalArtifact.SnapshotRow expectedRow = expectedRows.get(i);
            KdbRetrievalArtifact.SnapshotRow loadedRow = loadedRows.get(i);
            if (!expectedRow.id().equals(loadedRow.id())
                    || !expectedRow.query().equals(loadedRow.query())) {
                return "snapshot row " + i + " identity mismatch: expected " + expectedRow.id()
                        + " '" + expectedRow.query() + "' but found " + loadedRow.id()
                        + " '" + loadedRow.query() + "'";
            }
            if (!expectedRow.results().equals(loadedRow.results())) {
                return "snapshot row " + i + " (" + expectedRow.id() + ") results mismatch: expected "
                        + expectedRow.results() + " but found " + loadedRow.results();
            }
        }
        return null;
    }

    /**
     * Names the first differing document token stream, for the mismatch
     * message.
     */
    private static String describeDocumentMismatch(Map<String, List<String>> expected,
                                                   Map<String, List<String>> loaded) {
        for (String key : expected.keySet()) {
            if (!loaded.containsKey(key)) {
                return "the loaded artifact is missing the document " + key;
            }
            if (!expected.get(key).equals(loaded.get(key))) {
                return "the document " + key + " has different token streams";
            }
        }
        for (String key : loaded.keySet()) {
            if (!expected.containsKey(key)) {
                return "the loaded artifact has an unexpected document " + key;
            }
        }
        return "the document token streams differ";
    }

    /**
     * The record marker of an entry in the canonical corpus serialization.
     * A fixed, non-printable byte that delimits one parsed entry in the hash
     * stream so records cannot run together.
     */
    private static final byte ENTRY_RECORD_MARKER = 0x01;

    /**
     * The record marker of a curated query in the canonical corpus
     * serialization, distinct from the entry marker.
     */
    private static final byte QUERY_RECORD_MARKER = 0x02;

    /**
     * The corpus content hash: the single corpus-identity function of the
     * retrieval artifact (ruling 3, 2026-12-10).
     * <p>
     * This is a SHA-256 over a canonical serialization of the parsed corpus:
     * every {@link KdbEntry}, in list order, then every curated query, in
     * list order. Each entry contributes its entry key, kind id, domain id,
     * title, body, aliases, slot values (slot name then value, in order),
     * since/until version, source refs, and properties, in that fixed order.
     * Each query contributes its id, query text, rationale, find key,
     * mustContain list, mustNotContain list, and expectEmpty flag, in that
     * fixed order. A distinct marker byte opens each record, and every field
     * is NUL-terminated; a null field contributes an empty string, keeping
     * the serialization null-safe.
     * <p>
     * The hash detects every parsed-state change: editing any field the
     * loader narrows into an entry, or any field of a curated query, changes
     * it. It is intentionally insensitive to yaml comments and whitespace
     * that the loader discards: the hash is over the parsed state, never the
     * raw file bytes. The machine-generated {@link KdbEntry#getId()} UUID is
     * deliberately excluded, so two loads of the same corpus agree.
     * <p>
     * Package-private so the runtime serving check (Task 7, same package)
     * validates the shipped artifact's {@code corpusHash} against exactly
     * this function, instead of reinventing the digest and diverging from it.
     *
     * @param entries        the parsed corpus entries
     * @param curatedQueries the parsed curated queries (null treated as empty)
     * @return the lowercase hex SHA-256 digest
     * @throws IllegalStateException if the entry list is null or empty
     */
    static String corpusContentHash(List<KdbEntry> entries,
                                    List<KdbCuratedQueries.KdbCuratedQuery> curatedQueries) {
        if (entries == null || entries.isEmpty()) {
            throw new IllegalStateException(
                    "The corpus is empty; a retrieval artifact cannot be generated from no entries");
        }
        MessageDigest digest = sha256();
        for (KdbEntry entry : entries) {
            digest.update(ENTRY_RECORD_MARKER);
            update(digest, entry.getEntryKey());
            update(digest, entry.getKind().getId());
            update(digest, entry.getDomain().getId());
            update(digest, entry.getTitle());
            update(digest, entry.getBody());
            for (String alias : entry.getAliases()) {
                update(digest, alias);
            }
            for (Map.Entry<String, List<Object>> slot : entry.getSlotValues().entrySet()) {
                update(digest, slot.getKey());
                for (Object value : slot.getValue()) {
                    update(digest, value == null ? null : String.valueOf(value));
                }
            }
            update(digest, entry.getSinceVersion());
            update(digest, entry.getUntilVersion());
            for (String sourceRef : entry.getSourceRefs()) {
                update(digest, sourceRef);
            }
            for (Map.Entry<String, Object> property : entry.getProperties().entrySet()) {
                update(digest, property.getKey());
                update(digest, property.getValue() == null ? null : String.valueOf(property.getValue()));
            }
        }
        if (curatedQueries != null) {
            for (KdbCuratedQueries.KdbCuratedQuery query : curatedQueries) {
                digest.update(QUERY_RECORD_MARKER);
                update(digest, query.id());
                update(digest, query.query());
                update(digest, query.rationale());
                update(digest, query.find());
                for (String key : query.mustContain()) {
                    update(digest, key);
                }
                for (String key : query.mustNotContain()) {
                    update(digest, key);
                }
                digest.update(query.expectEmpty() ? (byte) 1 : (byte) 0);
            }
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    /**
     * Feeds one value into the digest with a NUL separator. A null value
     * contributes an empty field, keeping the hash null-safe and stable.
     */
    private static void update(MessageDigest digest, String value) {
        digest.update((value == null ? "" : value).getBytes(StandardCharsets.UTF_8));
        digest.update((byte) 0);
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is not available", e);
        }
    }

    /**
     * Deletes the output file after a failed verification, without hiding the
     * verification failure.
     */
    private static void removeOutput(Path output) {
        try {
            Files.deleteIfExists(output);
        } catch (IOException e) {
            throw new IllegalStateException("KDB retrieval artifact verification failed and the "
                    + "output file " + output + " could not be removed: " + e.getMessage(), e);
        }
    }
}
