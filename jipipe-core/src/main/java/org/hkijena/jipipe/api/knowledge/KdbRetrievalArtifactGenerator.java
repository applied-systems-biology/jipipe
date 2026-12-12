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
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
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
 * memory from the same inputs and compares it against a file on disk. A
 * write-then-verify-against-self pattern could never fail, so the
 * comparison runs against the regenerated state, never against the artifact
 * that was just handed over. The check is read-only; the staged write
 * ({@link #writeAndVerify}) owns the cleanup: it writes a unique staging
 * file in the destination's directory, verifies that staging file on disk,
 * and only then moves it into place, so a failure removes nothing but the
 * staging file and leaves any pre-existing destination byte-for-byte
 * untouched (ruling R2, 2026-12-10). The publication move is atomic only:
 * a file system that refuses atomic moves is a hard failure that names the
 * directory, never a non-atomic fallback (ruling of 2026-12-10, round 2).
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
                // The result's lane set iterates in the canonical lane order
                // (KnowledgeService), so this copy is byte-stable across
                // JVMs: the written snapshot lane order never depends on a
                // set's iteration order.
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
        return binaryViolations(curatedQueries, service, SNAPSHOT_LIMIT);
    }

    /**
     * The binary findability check at the lane cap (ruling R1, 2026-12-10):
     * the contract is membership in the search's full returned list at the
     * lanes' own cap ({@code KnowledgeService.LANE_TOP_K}), not in the
     * snapshot display window. A relevant entry ranked between the snapshot
     * limit and the lane cap passes this check while staying out of the
     * frozen top-10 display record; a genuine search failure (the target is
     * not yielded at all, or beyond the lane cap) still fails.
     *
     * @param curatedQueries the curated queries
     * @param service        the service to check against
     * @return one human-readable line per violation: the query id, the
     *         expected key, and the actual keys
     */
    public static List<String> binaryViolationsAtLaneCap(List<KdbCuratedQueries.KdbCuratedQuery> curatedQueries,
                                                         KnowledgeService service) {
        return binaryViolations(curatedQueries, service, KnowledgeService.LANE_TOP_K);
    }

    /**
     * The binary findability check at an explicit result limit.
     */
    private static List<String> binaryViolations(List<KdbCuratedQueries.KdbCuratedQuery> curatedQueries,
                                                 KnowledgeService service,
                                                 int limit) {
        List<String> violations = new ArrayList<>();
        for (KdbCuratedQueries.KdbCuratedQuery query : curatedQueries) {
            if (query.find() == null) {
                continue;
            }
            List<KnowledgeResult> results =
                    service.searchKnowledge(query.query(), null, null, limit);
            boolean found = results.stream().anyMatch(result -> query.find().equals(result.entryKey()));
            if (!found) {
                violations.add("Query '" + query.id() + "' must find '" + query.find()
                        + "' within the top " + limit + " results; got: "
                        + results.stream().map(KnowledgeResult::entryKey).collect(Collectors.joining(", ")));
            }
        }
        return violations;
    }

    /**
     * Verifies the artifact file on disk against the state regenerated from
     * the same inputs: the expected artifact is rebuilt in memory from
     * {@code entries} and {@code curatedQueries} (the header from the live
     * generator string, the document tokens, the edges, the snapshot), the
     * file is loaded, and everything is compared: the header (format,
     * generator, corpus hash), the document token streams, the edge list, and
     * every snapshot row. The corpus is small, so no sampling.
     * <p>
     * The check is read-only: a failure throws, and this method never
     * deletes anything. Deleting is the staged write's job ({@link
     * #writeAndVerify} removes only its own staging file), so a verification
     * of any pre-existing file can never destroy it.
     *
     * @param output         the artifact file to verify
     * @param entries        the loaded corpus entries the artifact was
     *                       generated from
     * @param curatedQueries the curated queries the snapshot was generated
     *                       from
     * @throws IllegalStateException if the file cannot be loaded, any part
     *                               of it disagrees with the regenerated
     *                               state, or the comparison fails
     *                               unexpectedly
     */
    public static void verifyOnDisk(Path output,
                                    List<KdbEntry> entries,
                                    List<KdbCuratedQueries.KdbCuratedQuery> curatedQueries) {
        try {
            KdbRetrievalArtifact.LoadOutcome outcome = KdbRetrievalArtifact.load(output);
            if (!(outcome instanceof KdbRetrievalArtifact.LoadOutcome.Loaded(
                    KdbRetrievalArtifact.Artifact loaded))) {
                String detail = outcome instanceof KdbRetrievalArtifact.LoadOutcome.Rejected rejected
                        ? rejected.reason() + ": " + rejected.detail()
                        : "the file is absent";
                throw new IllegalStateException("the file " + output + " could not be loaded (" + detail + ")");
            }
            KdbRetrievalArtifact.Artifact expected = generate(entries, curatedQueries,
                    generatorHeaderString());
            String mismatch = describeMismatch(expected, loaded);
            if (mismatch != null) {
                throw new IllegalStateException(mismatch);
            }
        } catch (Throwable t) {
            String detail = t.getMessage() != null ? t.getMessage() : t.toString();
            throw new IllegalStateException("KDB retrieval artifact verification failed for "
                    + output + ": " + detail, t);
        }
    }

    /**
     * Writes the artifact through staged verification (ruling R2,
     * 2026-12-10): the artifact is rendered to a unique staging file in the
     * destination's directory, the staging file is verified on disk against
     * the state regenerated from the same inputs, and only a fully verified
     * staging file is moved into place. The publication move is atomic:
     * {@code Files.move} with {@code ATOMIC_MOVE} and {@code
     * REPLACE_EXISTING}. A file system that refuses atomic moves is a hard
     * failure, never a non-atomic fallback (ruling of 2026-12-10, round 2):
     * a plain replace could leave a torn destination if it failed midway,
     * which is exactly what staged verification exists to prevent. The
     * refusal throws with a message naming the directory; the failure path
     * deletes only the staging file, and the destination is unchanged (the
     * atomic move was refused before anything was replaced).
     * <p>
     * On any other failure (a write failure, a verification mismatch, an
     * unloadable staging file, or a failed move) only the staging file is
     * deleted. A pre-existing destination is left byte-for-byte untouched:
     * it is never written to before the verification has passed. No
     * ownership proxy ({@code Files.exists} at entry) exists any more,
     * because nothing this run writes ever sits at the destination path
     * before the final move.
     *
     * @param artifact       the artifact to write
     * @param output         the destination file
     * @param entries        the loaded corpus entries the artifact was
     *                       generated from
     * @param curatedQueries the curated queries the snapshot was generated
     *                       from
     * @throws IllegalStateException if the verification of the staging file
     *                               fails for any reason (mismatch,
     *                               unloadable file, or an unexpected
     *                               comparison failure); the destination is
     *                               unchanged
     * @throws IOException           if writing, staging, or moving fails, or
     *                               if the file system does not support
     *                               atomic publication (the message names
     *                               the directory); the destination is
     *                               unchanged in every case
     */
    public static void writeAndVerify(KdbRetrievalArtifact.Artifact artifact,
                                      Path output,
                                      List<KdbEntry> entries,
                                      List<KdbCuratedQueries.KdbCuratedQuery> curatedQueries)
            throws IOException {
        Path parent = output.toAbsolutePath().getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        // Unique staging file in the destination's directory: the same
        // directory is required for an atomic rename (a cross-volume move is
        // never atomic), and a unique name cannot collide with another
        // writer.
        Path staging = parent != null
                ? Files.createTempFile(parent, ".kdb-index-", ".tmp")
                : Files.createTempFile(".kdb-index-", ".tmp");
        try {
            KdbRetrievalArtifact.writeRendered(artifact, staging);
            // The verification reads the staging file: what is checked on
            // disk is exactly the bytes that will be moved into place.
            verifyOnDisk(staging, entries, curatedQueries);
            moveStagingIntoPlace(staging, output);
        } catch (IOException e) {
            deleteStaging(staging, e);
            throw e;
        } catch (RuntimeException e) {
            deleteStaging(staging, e);
            throw e;
        } catch (Error e) {
            deleteStaging(staging, e);
            throw e;
        }
    }

    /**
     * The publication move of the staged write, an injectable seam for
     * tests: the production value is the atomic move with {@code
     * REPLACE_EXISTING}. Tests substitute it to simulate a file system that
     * refuses atomic moves, and to observe the staging file's location.
     * Package-private: only the generator's tests touch this.
     */
    interface PublicationMove {
        void move(Path staging, Path output) throws IOException;
    }

    static PublicationMove publicationMove = (staging, output) ->
            Files.move(staging, output, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);

    /**
     * The message thrown when the file system refuses atomic publication.
     * Package-private and test-visible: the command's exit path and the
     * tests pin it.
     */
    static final String ATOMIC_PUBLICATION_UNSUPPORTED =
            "Atomic publication of the verified KDB retrieval artifact is unsupported on this file system";

    /**
     * Moves the verified staging file onto the destination: atomically, and
     * only atomically. An {@link AtomicMoveNotSupportedException} is a hard
     * failure naming the directory; there is no non-atomic fallback (a
     * plain replace cannot guarantee an untouched destination if it fails
     * midway). Replaces any pre-existing destination with verified bytes.
     */
    private static void moveStagingIntoPlace(Path staging, Path output) throws IOException {
        try {
            publicationMove.move(staging, output);
        } catch (AtomicMoveNotSupportedException e) {
            Path parent = output.toAbsolutePath().getParent();
            throw new IOException(ATOMIC_PUBLICATION_UNSUPPORTED
                    + " (directory " + parent + "): a non-atomic replace is refused,"
                    + " the destination is unchanged", e);
        }
    }

    /**
     * Removes the staging file on a failure path, attaching the removal
     * failure to the original failure as suppressed (the original failure is
     * the one to report).
     */
    private static void deleteStaging(Path staging, Throwable failure) {
        try {
            Files.deleteIfExists(staging);
        } catch (IOException removalFailure) {
            failure.addSuppressed(removalFailure);
        }
    }

    /**
     * Prints the observations of every curated query: the full result list
     * at the lanes' own cap ({@code KnowledgeService.LANE_TOP_K}, the
     * contract window of the binary rule), each key with the lanes that
     * contributed to it, plus, for queries with expectations, whether the
     * mustContain, mustNotContain, and expectEmpty pins held. The full list
     * is what makes a new spurious hit visible in the packaging log; the
     * snapshot display window ({@link #SNAPSHOT_LIMIT}) would hide it.
     * Printed, never thrown: the binary find is the only hard contract, the
     * rest is best-effort visibility (design spec 5.8).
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
                    service.searchKnowledge(query.query(), null, null, KnowledgeService.LANE_TOP_K);
            List<String> resultKeys = results.stream().map(KnowledgeResult::entryKey)
                    .collect(Collectors.toList());
            // Every printed key carries its lane attribution, so the report
            // shows which lane reached the entry (a key reached only through
            // the relation lane reads differently from a lexical hit).
            List<String> printedKeys = results.stream()
                    .map(result -> result.entryKey() + " " + result.lanes())
                    .collect(Collectors.toList());
            out.println("[kdb-observation] " + query.id() + " '" + query.query() + "' -> " + printedKeys);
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

    // Canonical serialization tags. Every field of the parsed corpus state is
    // written as a tag byte followed by a fixed-shape payload (a tag plus a
    // big-endian int for a count or length, the string bytes for a string, a
    // single byte for a boolean), so the stream is self-describing: the tag
    // set is closed and each tag's payload shape is known, which is what makes
    // the serialization unambiguous and the hash injective.
    private static final byte ENTRY_COUNT_TAG = 1;
    private static final byte QUERY_COUNT_TAG = 2;
    private static final byte ENTRY_RECORD_TAG = 3;
    private static final byte QUERY_RECORD_TAG = 4;
    private static final byte STRING_TAG = 5;
    private static final byte NULL_TAG = 6;
    private static final byte BOOL_TAG = 7;
    private static final byte STRING_LIST_TAG = 8;
    private static final byte SLOT_MAP_TAG = 9;
    private static final byte SLOT_VALUES_TAG = 10;
    private static final byte PROPERTY_MAP_TAG = 11;
    private static final byte TYPED_VALUE_TAG = 12;
    private static final byte GENERIC_MAP_TAG = 13;
    private static final byte GENERIC_LIST_TAG = 14;

    /**
     * The corpus content hash: the single corpus-identity function of the
     * retrieval artifact (ruling 3, 2026-12-10).
     * <p>
     * This is a SHA-256 over an injective canonical serialization of the
     * parsed corpus: the entry count, then every {@link KdbEntry} in list
     * order, then the curated query count and every curated query in list
     * order. The encoding is unambiguous and therefore injective: every
     * string field is a tag plus its byte length (big-endian int) plus UTF-8
     * bytes, so {@code ["ab","c"]} and {@code ["a","bc"]} serialize
     * differently; null is a tag distinct from the empty string; every
     * collection is preceded by its element count; and maps carry a size
     * before their entries. Slot and property values are written through a
     * type-discriminated writer: each value carries its runtime type name,
     * so values of different types never serialize identically (a NUMBER
     * {@code 1} and a TEXT {@code "1"} differ), and nested property maps and
     * lists are recursed into with their sizes. Two different parsed states
     * therefore always produce different hashes.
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
        writeInt(digest, ENTRY_COUNT_TAG, entries.size());
        for (KdbEntry entry : entries) {
            digest.update(ENTRY_RECORD_TAG);
            writeString(digest, entry.getEntryKey());
            writeString(digest, entry.getKind().getId());
            writeString(digest, entry.getDomain().getId());
            writeString(digest, entry.getTitle());
            writeString(digest, entry.getBody());
            writeStringList(digest, entry.getAliases());
            writeSlotMap(digest, entry.getSlotValues());
            writeString(digest, entry.getSinceVersion());
            writeString(digest, entry.getUntilVersion());
            writeStringList(digest, entry.getSourceRefs());
            writePropertyMap(digest, entry.getProperties());
        }
        int queryCount = curatedQueries == null ? 0 : curatedQueries.size();
        writeInt(digest, QUERY_COUNT_TAG, queryCount);
        if (curatedQueries != null) {
            for (KdbCuratedQueries.KdbCuratedQuery query : curatedQueries) {
                digest.update(QUERY_RECORD_TAG);
                writeString(digest, query.id());
                writeString(digest, query.query());
                writeString(digest, query.rationale());
                writeString(digest, query.find());
                writeStringList(digest, query.mustContain());
                writeStringList(digest, query.mustNotContain());
                writeBool(digest, query.expectEmpty());
            }
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    /**
     * Writes a tag byte and a big-endian int value.
     */
    private static void writeInt(MessageDigest digest, byte tag, int value) {
        digest.update(tag);
        byte[] bytes = {
                (byte) (value >>> 24),
                (byte) (value >>> 16),
                (byte) (value >>> 8),
                (byte) value
        };
        digest.update(bytes);
    }

    /**
     * Writes one string field: the string tag plus its byte length plus its
     * UTF-8 bytes. Length-prefixing makes the stream injective across
     * variable-length strings (no delimiter ambiguity).
     */
    private static void writeString(MessageDigest digest, String value) {
        if (value == null) {
            digest.update(NULL_TAG);
            return;
        }
        byte[] utf8 = value.getBytes(StandardCharsets.UTF_8);
        digest.update(STRING_TAG);
        writeIntBytes(digest, utf8.length);
        digest.update(utf8);
    }

    /**
     * Writes a count-prefixed list of string fields: the list tag, the
     * element count, then each element. The count is what makes a collection
     * boundary unambiguous.
     */
    private static void writeStringList(MessageDigest digest, List<String> values) {
        digest.update(STRING_LIST_TAG);
        writeIntBytes(digest, values.size());
        for (String value : values) {
            writeString(digest, value);
        }
    }

    /**
     * Writes the entry's slot map: the map tag, the slot count, then each
     * slot name and its count-prefixed value list in iteration order. Each
     * value is written through the type-discriminated writer, so a NUMBER
     * {@code 1} and a TEXT {@code "1"} never serialize identically.
     */
    private static void writeSlotMap(MessageDigest digest, Map<String, List<Object>> slotValues) {
        digest.update(SLOT_MAP_TAG);
        writeIntBytes(digest, slotValues.size());
        for (Map.Entry<String, List<Object>> slot : slotValues.entrySet()) {
            writeString(digest, slot.getKey());
            digest.update(SLOT_VALUES_TAG);
            writeIntBytes(digest, slot.getValue().size());
            for (Object value : slot.getValue()) {
                writeTypedValue(digest, value);
            }
        }
    }

    /**
     * Writes the entry's property map: the map tag, the property count, then
     * each key and its value in iteration order. Property values are an
     * untyped escape hatch, so each is written through the type-discriminated
     * writer, which recurses into nested maps and lists.
     */
    private static void writePropertyMap(MessageDigest digest, Map<String, Object> properties) {
        digest.update(PROPERTY_MAP_TAG);
        writeIntBytes(digest, properties.size());
        for (Map.Entry<String, Object> property : properties.entrySet()) {
            writeString(digest, property.getKey());
            writeTypedValue(digest, property.getValue());
        }
    }

    /**
     * Writes one typed value injectively: a tag, the value's runtime type
     * name (so values of different types never collide, e.g. NUMBER {@code 1}
     * vs TEXT {@code "1"}), then the type-specific payload. Strings and
     * numbers carry their normalized text; null is a marker; nested {@link
     * Map} and {@link List} structures (reachable through untyped properties)
     * are recursed into, each size-prefixed, so the tree shape is preserved.
     */
    private static void writeTypedValue(MessageDigest digest, Object value) {
        digest.update(TYPED_VALUE_TAG);
        if (value == null) {
            digest.update(NULL_TAG);
            return;
        }
        writeString(digest, value.getClass().getName());
        if (value instanceof Map<?, ?> map) {
            digest.update(GENERIC_MAP_TAG);
            writeIntBytes(digest, map.size());
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                writeTypedValue(digest, entry.getKey());
                writeTypedValue(digest, entry.getValue());
            }
            return;
        }
        if (value instanceof List<?> list) {
            digest.update(GENERIC_LIST_TAG);
            writeIntBytes(digest, list.size());
            for (Object element : list) {
                writeTypedValue(digest, element);
            }
            return;
        }
        // String, Number, Boolean, and any other scalar: the normalized text
        // plus the type tag above fully determine the value.
        writeString(digest, String.valueOf(value));
    }

    /**
     * Writes one boolean field: the bool tag plus 1 or 0.
     */
    private static void writeBool(MessageDigest digest, boolean value) {
        digest.update(BOOL_TAG);
        digest.update(value ? (byte) 1 : (byte) 0);
    }

    private static void writeIntBytes(MessageDigest digest, int value) {
        byte[] bytes = {
                (byte) (value >>> 24),
                (byte) (value >>> 16),
                (byte) (value >>> 8),
                (byte) value
        };
        digest.update(bytes);
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is not available", e);
        }
    }
}
