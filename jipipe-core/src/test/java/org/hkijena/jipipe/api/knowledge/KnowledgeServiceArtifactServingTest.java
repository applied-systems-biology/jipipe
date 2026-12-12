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

import org.hkijena.jipipe.api.ai.EmbeddingModelBundle;
import org.hkijena.jipipe.api.knowledge.KnowledgeService.ServingReason;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertIterableEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests for serving the retrieval artifact through {@link KnowledgeService}:
 * a service built from the artifact state (the lexical index from the
 * stored token streams, the graph from the entries) must behave exactly like
 * the live in-memory build, and the artifact state must govern the search
 * even when it differs from the corpus (design spec 5.7). The services under
 * test are constructed with the package-private four-argument constructor
 * directly; the process-wide singleton is never touched.
 */
class KnowledgeServiceArtifactServingTest {

    @Test
    void artifactServedStateEqualsLiveBuiltState(@TempDir Path tempDir) throws IOException {
        List<KdbEntry> entries = FixtureCorpus.entries(tempDir);
        List<KdbCuratedQueries.KdbCuratedQuery> curated = FixtureCorpus.curated();
        // The artifact is served through the file, exactly as the runtime
        // serving gate serves it: written once, loaded, and the lexical index
        // rebuilt from the loaded token streams.
        KdbRetrievalArtifact.Artifact generated = KdbRetrievalArtifactGenerator.generate(entries, curated, "test");
        Path file = tempDir.resolve("kdb-index.json");
        KdbRetrievalArtifact.write(generated, file);
        KdbRetrievalArtifact.Artifact artifact =
                assertInstanceOf(KdbRetrievalArtifact.LoadOutcome.Loaded.class,
                        KdbRetrievalArtifact.load(file)).artifact();

        KnowledgeService liveBuilt = new KnowledgeService(entries);
        KnowledgeService served = new KnowledgeService(entries,
                KdbLexicalIndex.fromTokenStreams(artifact.documentTokens()),
                new KdbEntryGraph(entries), null);
        for (String query : List.of("alpha", "alpha beta", "gamma delta", "unrelated-xyz")) {
            assertIterableEquals(liveBuilt.searchKnowledge(query, null, null, 10),
                    served.searchKnowledge(query, null, null, 10),
                    "The artifact-served service must answer '" + query
                            + "' identically to the live build");
        }
        // The curated binary contract holds on the artifact-served service.
        assertTrue(KdbRetrievalArtifactGenerator.binaryViolations(curated, served).isEmpty());
    }

    @Test
    void artifactStateGovernsWhenItDiffersFromTheCorpus(@TempDir Path tempDir) throws IOException {
        List<KdbEntry> entries = FixtureCorpus.entries(tempDir);
        // The header carries the true corpus content hash (set, not computed
        // from the token streams): the hash covers the parsed corpus, so a
        // stream drift inside the artifact is invisible to it. The serving
        // contract is that the artifact state still governs the search.
        String corpusHash = KdbRetrievalArtifactGenerator.corpusContentHash(entries, List.of());
        Map<String, List<String>> tampered = new LinkedHashMap<>();
        for (KdbEntry entry : entries) {
            List<String> tokens = new ArrayList<>(KdbLexicalIndex.documentTokens(entry));
            tokens.removeIf("alpha"::equals);
            tampered.put(entry.getEntryKey(), tokens);
        }
        KdbRetrievalArtifact.Artifact artifact = new KdbRetrievalArtifact.Artifact(
                new KdbRetrievalArtifact.Header(KdbRetrievalArtifact.FORMAT, "test", corpusHash),
                tampered, new KdbEntryGraph(entries).edges(), List.of());
        Path file = tempDir.resolve("kdb-index.json");
        KdbRetrievalArtifact.write(artifact, file);
        KdbRetrievalArtifact.Artifact loaded =
                assertInstanceOf(KdbRetrievalArtifact.LoadOutcome.Loaded.class,
                        KdbRetrievalArtifact.load(file)).artifact();

        KnowledgeService liveBuilt = new KnowledgeService(entries);
        KnowledgeService served = new KnowledgeService(entries,
                KdbLexicalIndex.fromTokenStreams(loaded.documentTokens()),
                new KdbEntryGraph(entries), null);
        // "alpha" survives only in the corpus entries, not in the artifact's
        // token streams: the served index must not answer it, while the
        // live-built service does.
        assertTrue(served.searchKnowledge("alpha", null, null, 10).isEmpty(),
                "The artifact's token streams govern the served search: no alpha, no hit");
        List<KnowledgeResult> live = liveBuilt.searchKnowledge("alpha", null, null, 10);
        assertFalse(live.isEmpty(), "The live build must still answer the alpha query");
        assertEquals("tables/decision-trees/a", live.get(0).entryKey());
        // The served index is a real index, not an empty one: a token the
        // artifact kept answers identically to the live build.
        assertIterableEquals(liveBuilt.searchKnowledge("beta", null, null, 10),
                served.searchKnowledge("beta", null, null, 10));
    }

    @Test
    void bundleArtifactPathIsEmptyWithoutABundle() {
        // Guard: on a machine with a configured embedding bundle the
        // no-bundle state does not hold, and the check is skipped instead of
        // failing. An unresolvable bundle is the same no-bundle state (the
        // assumption must sit outside the try: a triggered skip throws).
        boolean bundleConfigured;
        try {
            bundleConfigured = EmbeddingModelBundle.resolveBundleDir().isPresent();
        } catch (Throwable ignored) {
            bundleConfigured = false;
        }
        Assumptions.assumeTrue(!bundleConfigured);
        assertTrue(KnowledgeService.bundleArtifactPath().isEmpty(),
                "Without a configured bundle there is no artifact path, and the lookup never throws");
    }

    /**
     * The header hash cannot vouch for the payload: an artifact whose
     * document set does not equal the loaded corpus's entry key set exactly
     * (a missing document, an extra one, or an empty document list under a
     * matching header) must not be served, because the served index would
     * silently lack entries. The gate treats that as a corpus mismatch and
     * rebuilds live.
     */
    @Test
    void selectionRejectsAnArtifactWhoseDocumentSetDoesNotMatchTheCorpus(@TempDir Path tempDir) {
        List<KdbEntry> entries = FixtureCorpus.entries(tempDir);
        List<KdbCuratedQueries.KdbCuratedQuery> curated = FixtureCorpus.curated();
        KdbRetrievalArtifact.Artifact generated = KdbRetrievalArtifactGenerator.generate(entries, curated, "test");
        // A missing document, with the header (and its matching hash) intact.
        Map<String, List<String>> missing = new LinkedHashMap<>(generated.documentTokens());
        missing.remove("tables/decision-trees/a");
        assertFalse(missing.isEmpty(), "the fixture must keep at least one document");
        KnowledgeService.ServingDecision missingDecision = KnowledgeService.selectServing(entries, curated,
                new KdbRetrievalArtifact.Artifact(generated.header(), missing, generated.edges(),
                        generated.snapshot()));
        assertEquals(ServingReason.DOCUMENT_KEY_MISMATCH, missingDecision.reason(),
                "an artifact missing a corpus document must not be served");
        assertNull(missingDecision.documentTokens());
        // The decision carries the mismatched keys as its cause detail: the
        // warning must say what differs, not just that it does.
        assertTrue(missingDecision.detail().contains("tables/decision-trees/a"),
                "the detail must name the missing document: " + missingDecision.detail());
        // An extra document that names no corpus entry.
        Map<String, List<String>> extra = new LinkedHashMap<>(generated.documentTokens());
        extra.put("tables/decision-trees/ghost", List.of("alpha"));
        KnowledgeService.ServingDecision extraDecision = KnowledgeService.selectServing(entries, curated,
                new KdbRetrievalArtifact.Artifact(generated.header(), extra, generated.edges(),
                        generated.snapshot()));
        assertEquals(ServingReason.DOCUMENT_KEY_MISMATCH, extraDecision.reason(),
                "an artifact with a document outside the corpus must not be served");
        // An empty document list under a matching header: the hash matches,
        // the payload is gone.
        KnowledgeService.ServingDecision emptyDecision = KnowledgeService.selectServing(entries, curated,
                new KdbRetrievalArtifact.Artifact(generated.header(), Map.of(), generated.edges(),
                        generated.snapshot()));
        assertEquals(ServingReason.DOCUMENT_KEY_MISMATCH, emptyDecision.reason(),
                "a documents:[] artifact with a matching hash must not be served");
        assertNull(emptyDecision.documentTokens());
        // The untampered artifact still serves.
        assertEquals(ServingReason.MATCH,
                KnowledgeService.selectServing(entries, curated, generated).reason());
    }

    @Test
    void duplicateDocumentKeysFailTheLoad(@TempDir Path tempDir) throws IOException {
        // A duplicate document entry would silently overwrite its twin and
        // break the document set the serving gate compares: the load
        // rejects the artifact with its own reason (not the silent absent
        // path), so the serving warning can name the duplicate payload.
        Path file = tempDir.resolve("duplicate.json");
        Files.writeString(file, """
                {
                  "format" : "jipipe-kdb-index-1",
                  "generator" : "test",
                  "corpusHash" : "abc",
                  "documents" : [ {
                    "entryKey" : "test/a",
                    "tokens" : [ "alpha" ]
                  }, {
                    "entryKey" : "test/a",
                    "tokens" : [ "beta" ]
                  } ],
                  "edges" : [ ],
                  "snapshot" : [ ]
                }
                """);
        KdbRetrievalArtifact.LoadOutcome outcome = KdbRetrievalArtifact.load(file);
        KdbRetrievalArtifact.LoadOutcome.Rejected rejected = assertInstanceOf(
                KdbRetrievalArtifact.LoadOutcome.Rejected.class, outcome);
        assertEquals(KdbRetrievalArtifact.RejectReason.DUPLICATE_DOCUMENT_KEY, rejected.reason());
        assertTrue(rejected.detail().contains("test/a"));
        // The decision the composition draws from this outcome names the
        // same cause, and its warning differs from a malformed file's.
        KnowledgeService.ServingDecision decision =
                KnowledgeService.decideServing(List.of(), file);
        assertEquals(ServingReason.DUPLICATE_DOCUMENT_KEY, decision.reason());
        assertEquals(rejected.detail(), decision.detail());
        assertTrue(KnowledgeService.servingWarning(decision.reason(), decision.detail())
                .contains("DUPLICATE_DOCUMENT_KEY"));
        assertNotEquals(KnowledgeService.servingWarning(ServingReason.DUPLICATE_DOCUMENT_KEY, decision.detail()),
                KnowledgeService.servingWarning(ServingReason.MALFORMED_JSON, decision.detail()),
                "a duplicate payload and a malformed file must warn differently");
    }

    @Test
    void selectionServesTheArtifactTokenStreamsOnAMatch(@TempDir Path tempDir) {        List<KdbEntry> entries = FixtureCorpus.entries(tempDir);
        List<KdbCuratedQueries.KdbCuratedQuery> curated = FixtureCorpus.curated();
        KdbRetrievalArtifact.Artifact artifact = KdbRetrievalArtifactGenerator.generate(entries, curated, "test");
        KnowledgeService.ServingDecision decision = KnowledgeService.selectServing(entries, curated, artifact);
        assertEquals(ServingReason.MATCH, decision.reason());
        // The decision carries exactly the artifact's token streams, the
        // input of the served index.
        assertEquals(artifact.documentTokens(), decision.documentTokens());
        // And a service built from the decision's inputs answers exactly like
        // the live in-memory build.
        KnowledgeService served = new KnowledgeService(entries,
                KdbLexicalIndex.fromTokenStreams(decision.documentTokens()),
                new KdbEntryGraph(entries), null);
        KnowledgeService live = new KnowledgeService(entries);
        for (String query : List.of("alpha", "beta", "gamma delta")) {
            assertIterableEquals(live.searchKnowledge(query, null, null, 10),
                    served.searchKnowledge(query, null, null, 10),
                    "The matched artifact must answer '" + query + "' identically to the live build");
        }
    }

    @Test
    void selectionFallsBackToLiveOnAHashMismatch(@TempDir Path tempDir) {
        List<KdbEntry> entries = FixtureCorpus.entries(tempDir);
        List<KdbCuratedQueries.KdbCuratedQuery> curated = FixtureCorpus.curated();
        KdbRetrievalArtifact.Artifact generated = KdbRetrievalArtifactGenerator.generate(entries, curated, "test");
        // A tampered corpus hash: the same token streams and edges, but a
        // hash that names a different corpus.
        KdbRetrievalArtifact.Artifact tampered = new KdbRetrievalArtifact.Artifact(
                new KdbRetrievalArtifact.Header(generated.header().format(), generated.header().generator(),
                        "0000000000000000000000000000000000000000000000000000000000000000"),
                generated.documentTokens(), generated.edges(), generated.snapshot());
        KnowledgeService.ServingDecision decision = KnowledgeService.selectServing(entries, curated, tampered);
        assertEquals(ServingReason.HASH_MISMATCH, decision.reason());
        assertNull(decision.documentTokens(), "The live-build outcome carries no artifact streams");
    }

    @Test
    void selectionFallsBackToLiveOnAnEdgeMismatch(@TempDir Path tempDir) {
        List<KdbEntry> entries = FixtureCorpus.entries(tempDir);
        List<KdbCuratedQueries.KdbCuratedQuery> curated = FixtureCorpus.curated();
        KdbRetrievalArtifact.Artifact generated = KdbRetrievalArtifactGenerator.generate(entries, curated, "test");
        // The edges are tampered while the hash stays intact: the corpus
        // content hash covers the entries and the curated queries, not the
        // relation edges declared in the artifact, so an edge-only drift
        // must be caught by its own branch. The rebuilt graph disagrees.
        assertFalse(generated.edges().isEmpty(), "The fixture must declare a relation edge");
        KdbRetrievalArtifact.Artifact edgeTampered = new KdbRetrievalArtifact.Artifact(
                generated.header(), generated.documentTokens(), List.of(), generated.snapshot());
        KnowledgeService.ServingDecision decision = KnowledgeService.selectServing(entries, curated, edgeTampered);
        assertEquals(ServingReason.EDGE_MISMATCH, decision.reason());
        assertNull(decision.documentTokens(), "The live-build outcome carries no artifact streams");
    }

    @Test
    void selectionFallsBackToLiveSilentlyWhenNoArtifactIsLoaded(@TempDir Path tempDir) {
        List<KdbEntry> entries = FixtureCorpus.entries(tempDir);
        KnowledgeService.ServingDecision decision =
                KnowledgeService.selectServing(entries, FixtureCorpus.curated(), null);
        assertEquals(ServingReason.ABSENT, decision.reason(),
                "a genuinely absent artifact is its own reason, distinct from a rejected one");
        assertNull(decision.documentTokens());
        // The absence stays silent: it is the normal development path.
        assertNull(KnowledgeService.servingWarning(decision.reason(), decision.detail()),
                "a genuinely absent artifact must not warn");
    }

    /**
     * The reason set separates a found-but-rejected artifact from an absent
     * one, and every rejected reason carries a warning naming why, including
     * the specific cause detail, while MATCH and ABSENT stay silent. The
     * composition routes every decision through this mapping, so asserting
     * the mapping asserts the emission logic (SLF4J output capture is not
     * available in this suite).
     */
    @Test
    void everyRejectedServingReasonWarnsAndTheSilentOnesDoNot() {
        // The load-level causes (a present file that cannot be served) each
        // warn with their detail, and different causes read differently.
        for (ServingReason reason : List.of(ServingReason.UNSUPPORTED_FORMAT,
                ServingReason.MALFORMED_JSON, ServingReason.IO_ERROR,
                ServingReason.DUPLICATE_DOCUMENT_KEY, ServingReason.NOT_A_REGULAR_FILE,
                ServingReason.STRUCTURAL)) {
            String warning = KnowledgeService.servingWarning(reason, "cause detail");
            assertNotNull(warning, reason + " must warn");
            assertTrue(warning.contains("cannot be served"),
                    reason + " is a cannot-be-served warning: " + warning);
            assertTrue(warning.contains("cause detail"),
                    reason + " must include the cause detail: " + warning);
        }
        assertNotEquals(KnowledgeService.servingWarning(ServingReason.DUPLICATE_DOCUMENT_KEY, "d"),
                KnowledgeService.servingWarning(ServingReason.MALFORMED_JSON, "d"),
                "a duplicate payload and a malformed file must warn differently");
        // The selection-level rejections.
        for (ServingReason reason : List.of(ServingReason.HASH_MISMATCH,
                ServingReason.DOCUMENT_KEY_MISMATCH, ServingReason.EDGE_MISMATCH)) {
            String warning = KnowledgeService.servingWarning(reason, "cause detail");
            assertNotNull(warning, reason + " must warn");
            assertTrue(warning.contains("does not match the packaged corpus"),
                    reason + " is a corpus-mismatch warning: " + warning);
            assertTrue(warning.contains("cause detail"),
                    reason + " must include the cause detail: " + warning);
        }
        assertNull(KnowledgeService.servingWarning(ServingReason.MATCH, null));
        assertNull(KnowledgeService.servingWarning(ServingReason.ABSENT, null),
                "only a genuinely absent artifact stays silent");
    }

    /**
     * The composition-level mapping: a missing artifact file is ABSENT and
     * silent, a present-but-rejected file carries its load-level reason and
     * detail into the decision, and every rejected reason warns. This pins
     * decideServing, the seam between the file system and the pure
     * selection. A load that throws cannot be produced here (load never
     * throws by contract); the defensive catch is stated in the code and
     * in the report. An unreadable file state (readAttributes failing with
     * an IOException other than NoSuchFile) cannot be simulated portably
     * here either: a permission bit is bypassed by a root CI runner, so the
     * IO_ERROR classification of an indeterminate state is stated in the
     * code and the report instead.
     */
    @Test
    void decideServingClassifiesAbsentAndRejectedFiles(@TempDir Path tempDir) throws IOException {
        // A missing file: ABSENT, silent.
        KnowledgeService.ServingDecision absent = KnowledgeService.decideServing(
                List.of(), tempDir.resolve("missing.json"));
        assertEquals(ServingReason.ABSENT, absent.reason());
        assertNull(KnowledgeService.servingWarning(absent.reason(), absent.detail()));
        // A directory at the artifact path: found but rejected with its own
        // reason.
        Path directory = Files.createDirectories(tempDir.resolve("kdb-index.json"));
        KnowledgeService.ServingDecision nonRegular = KnowledgeService.decideServing(
                List.of(), directory);
        assertEquals(ServingReason.NOT_A_REGULAR_FILE, nonRegular.reason());
        assertTrue(nonRegular.detail().contains("not a regular file"));
        assertNotNull(KnowledgeService.servingWarning(nonRegular.reason(), nonRegular.detail()));
        // A wrong-format file: found but rejected with its own reason.
        Path badFormat = tempDir.resolve("bad-format.json");
        Files.writeString(badFormat, "{\"format\": \"jipipe-kdb-index-999\", \"corpusHash\": \"x\"}");
        KnowledgeService.ServingDecision unsupported = KnowledgeService.decideServing(
                List.of(), badFormat);
        assertEquals(ServingReason.UNSUPPORTED_FORMAT, unsupported.reason());
        assertTrue(unsupported.detail().contains("jipipe-kdb-index-999"));
        assertNotNull(KnowledgeService.servingWarning(unsupported.reason(), unsupported.detail()));
    }

    /**
     * The whole artifact path is fail-soft with a named cause: a curated
     * resource that cannot be read becomes a rejected decision with the
     * cause detail and a warning, never a silent ABSENT fallback (ruling of
     * 2026-12-10, round 4). The curated loader seam substitutes a throwing
     * loader; the production value is restored in a finally.
     */
    @Test
    void aCuratedResourceFailureIsARejectedDecisionNotASilentAbsent(@TempDir Path tempDir) {
        Supplier<List<KdbCuratedQueries.KdbCuratedQuery>> production =
                KnowledgeService.curatedLoader;
        KnowledgeService.curatedLoader = () -> {
            throw new IllegalStateException("the curated resource is broken");
        };
        try {
            KnowledgeService.ServingDecision decision = KnowledgeService.decideServing(
                    List.of(), tempDir.resolve("kdb-index.json"));
            assertEquals(ServingReason.IO_ERROR, decision.reason(),
                    "a curated load failure must be a rejected decision, not a silent absent one");
            assertTrue(decision.detail().contains("the curated resource is broken"),
                    "the decision must carry the cause detail: " + decision.detail());
            String warning = KnowledgeService.servingWarning(decision.reason(), decision.detail());
            assertNotNull(warning, "the rejected decision must warn");
            assertTrue(warning.contains("the curated resource is broken"),
                    "the warning must name the cause: " + warning);
            assertNull(decision.documentTokens(), "the failed decision serves no artifact streams");
        } finally {
            KnowledgeService.curatedLoader = production;
        }
        // The restored production loader serves the real resource again.
        assertFalse(KnowledgeService.curatedLoader.get().isEmpty(),
                "the restored loader must load the packaged curated queries");
    }

    /**
     * Three corpus entries in a temporary corpus root, loaded with the real
     * loader: {@code tables/decision-trees/a} (the body mentions alpha
     * twice), {@code tables/patterns/b} (declares a crossRefs edge to
     * {@code tables/decision-trees/a}), and {@code tables/mistakes/c}
     * (unrelated vocabulary). The token "alpha" occurs only in the first
     * entry's stream.
     */
    private static final class FixtureCorpus {

        private FixtureCorpus() {
        }

        /**
         * The curated queries of the fixture: a binary find (alpha resolves
         * to the alpha entry) and an expectEmpty observation.
         */
        static List<KdbCuratedQueries.KdbCuratedQuery> curated() {
            return List.of(
                    new KdbCuratedQueries.KdbCuratedQuery("binary-alpha", "alpha", "r",
                            "tables/decision-trees/a", List.of(), List.of(), false),
                    new KdbCuratedQueries.KdbCuratedQuery("empty-observation", "unrelated-xyz", "r",
                            null, List.of(), List.of(), true));
        }

        static List<KdbEntry> entries(Path tempDir) {
            write(tempDir, "tables/decision-trees/a.yaml", """
                    kind: decision-tree
                    title: "Alpha decision A"
                    aliases: [Alpha]
                    slots:
                      question: "How to handle alpha"
                    body: |
                      alpha alpha.
                    """);
            write(tempDir, "tables/patterns/b.yaml", """
                    kind: pattern
                    title: "Beta pattern B"
                    slots:
                      problem: "Beta problem"
                      crossRefs:
                        - "tables/decision-trees/a"
                    body: |
                      beta beta.
                    """);
            write(tempDir, "tables/mistakes/c.yaml", """
                    kind: mistake
                    title: "Gamma mistake C"
                    slots:
                      symptom: "Gamma symptom"
                      cause: "Gamma cause"
                      fix: "Gamma fix"
                    body: |
                      gamma delta unrelated vocabulary.
                    """);
            List<KdbEntry> entries = new KdbEntryLoader().loadAll(tempDir).getEntries();
            // Guard against a vacuous fixture: all three entries must have
            // loaded, in path order.
            assertEquals(List.of("tables/decision-trees/a", "tables/mistakes/c", "tables/patterns/b"),
                    entries.stream().map(KdbEntry::getEntryKey).toList());
            return entries;
        }

        private static void write(Path root, String relative, String content) {
            try {
                Path file = root.resolve(relative);
                Files.createDirectories(file.getParent());
                Files.writeString(file, content);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
    }
}
