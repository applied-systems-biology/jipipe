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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertIterableEquals;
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
        KdbRetrievalArtifact.Artifact artifact = KdbRetrievalArtifact.load(file).orElseThrow();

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
        KdbRetrievalArtifact.Artifact loaded = KdbRetrievalArtifact.load(file).orElseThrow();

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
        // break the document set the serving gate compares: the load refuses
        // the whole artifact instead.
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
        assertTrue(KdbRetrievalArtifact.load(file).isEmpty(),
                "duplicate document keys are a load failure");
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
        assertNull(KnowledgeService.servingWarning(decision.reason()),
                "a genuinely absent artifact must not warn");
    }

    /**
     * The reason set separates a found-but-rejected artifact from an absent
     * one, and every rejected reason carries a warning naming why, while
     * MATCH and ABSENT stay silent. The composition routes its load failure
     * to UNREADABLE and every decision through this mapping, so asserting
     * the mapping asserts the emission logic.
     */
    @Test
    void everyRejectedServingReasonWarnsAndTheSilentOnesDoNot() {
        assertNotNull(KnowledgeService.servingWarning(ServingReason.UNREADABLE),
                "a present artifact that does not load (malformed, unknown format, duplicate"
                        + " payload) must warn");
        assertTrue(KnowledgeService.servingWarning(ServingReason.UNREADABLE).contains("cannot be served"));
        assertNotNull(KnowledgeService.servingWarning(ServingReason.HASH_MISMATCH),
                "a hash-mismatching artifact must warn");
        assertTrue(KnowledgeService.servingWarning(ServingReason.HASH_MISMATCH)
                .contains("does not match the packaged corpus"));
        assertNotNull(KnowledgeService.servingWarning(ServingReason.DOCUMENT_KEY_MISMATCH),
                "a document-key mismatching artifact must warn");
        assertTrue(KnowledgeService.servingWarning(ServingReason.DOCUMENT_KEY_MISMATCH)
                .contains("does not match the packaged corpus"));
        assertNotNull(KnowledgeService.servingWarning(ServingReason.EDGE_MISMATCH),
                "an edge-mismatching artifact must warn");
        assertTrue(KnowledgeService.servingWarning(ServingReason.EDGE_MISMATCH)
                .contains("does not match the packaged corpus"));
        assertNull(KnowledgeService.servingWarning(ServingReason.MATCH));
        assertNull(KnowledgeService.servingWarning(ServingReason.ABSENT),
                "only a genuinely absent artifact stays silent");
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
