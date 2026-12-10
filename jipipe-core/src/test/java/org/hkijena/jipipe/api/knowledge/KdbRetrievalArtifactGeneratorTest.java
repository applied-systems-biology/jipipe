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

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests for the KDB retrieval artifact generator: the binary findability
 * check, snapshot determinism, and the disk-side read-back verification that
 * must delete the output on any mismatch.
 */
class KdbRetrievalArtifactGeneratorTest {

    /**
     * The fixture corpus: three entries in a temporary corpus root, loaded
     * with the real loader. The entry keys are path-derived
     * ({@code <domain>/<kind-directory>/<name>}). The first path segment
     * must be a real {@link KdbDomain} id and the second a real kind
     * directory, so the layout is {@code tables/...}:
     * {@code tables/decision-trees/a} (the body mentions alpha twice),
     * {@code tables/patterns/b} (declares a crossRefs edge to
     * {@code tables/decision-trees/a}), and {@code tables/mistakes/c}
     * (unrelated vocabulary). The alpha doc and the cross-referencing doc
     * score identically for the alpha query, so the entry key ascending
     * tiebreak puts {@code tables/decision-trees/a} first (it sorts before
     * {@code tables/patterns/b}).
     */
    private static final class FixtureCorpus {

        private FixtureCorpus() {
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

    @Test
    void binaryViolationsReportMissingFindTargets(@TempDir Path tempDir) {
        List<KdbEntry> entries = FixtureCorpus.entries(tempDir);
        KnowledgeService service = KdbRetrievalArtifactGenerator.buildTwoLaneService(entries);
        List<KdbCuratedQueries.KdbCuratedQuery> curated = List.of(
                new KdbCuratedQueries.KdbCuratedQuery("ok", "alpha", "r",
                        "tables/decision-trees/a", List.of(), List.of(), false),
                new KdbCuratedQueries.KdbCuratedQuery("broken", "alpha", "r",
                        "tables/patterns/missing-entry", List.of(), List.of(), false));
        List<String> violations = KdbRetrievalArtifactGenerator.binaryViolations(curated, service);
        assertEquals(1, violations.size());
        assertTrue(violations.get(0).contains("broken"));
        assertTrue(violations.get(0).contains("tables/patterns/missing-entry"));
    }

    @Test
    void generateProducesSnapshotForEveryCuratedQueryAndIsDeterministic(@TempDir Path tempDir) {
        List<KdbEntry> entries = FixtureCorpus.entries(tempDir);
        List<KdbCuratedQueries.KdbCuratedQuery> curated = List.of(
                new KdbCuratedQueries.KdbCuratedQuery("q1", "alpha", "r",
                        "tables/decision-trees/a", List.of(), List.of(), false),
                new KdbCuratedQueries.KdbCuratedQuery("q2", "unrelated-xyz", "r",
                        null, List.of(), List.of(), true));
        KdbRetrievalArtifact.Artifact one = KdbRetrievalArtifactGenerator.generate(
                entries, curated, "test");
        KdbRetrievalArtifact.Artifact two = KdbRetrievalArtifactGenerator.generate(
                entries, curated, "test");
        assertEquals(one, two);
        // The corpus hash is deterministic content state, not a file hash.
        assertEquals(one.header().corpusHash(), two.header().corpusHash());
        assertEquals(KdbRetrievalArtifact.FORMAT, one.header().format());
        assertEquals(2, one.snapshot().size());
        assertEquals("tables/decision-trees/a", one.snapshot().get(0).results().get(0).entryKey());
        // q2 matches nothing: empty result row
        assertTrue(one.snapshot().get(1).results().isEmpty());
    }

    @Test
    void generatorHeaderStringPinsTheLiveScoringConstants() {
        // The header string is a documented contract (design spec 5.7) and
        // Task 8 builds the packaged artifact from it; pin the exact format.
        assertEquals("bm25-k1=1.2, bm25-b=0.75, rrf-k=60.0, limit=10",
                KdbRetrievalArtifactGenerator.generatorHeaderString());
    }

    @Test
    void verifyOnDiskRemovesOutputOnTamperedReadBack(@TempDir Path tempDir) throws Exception {
        List<KdbEntry> entries = FixtureCorpus.entries(tempDir);
        List<KdbCuratedQueries.KdbCuratedQuery> curated = List.of(
                new KdbCuratedQueries.KdbCuratedQuery("q1", "alpha", "r",
                        "tables/decision-trees/a", List.of(), List.of(), false));
        // The canonical generator string, so the regenerated state matches.
        KdbRetrievalArtifact.Artifact good = KdbRetrievalArtifactGenerator.generate(
                entries, curated, KdbRetrievalArtifactGenerator.generatorHeaderString());
        Path output = tempDir.resolve("kdb-index.json");
        // The unmodified output must verify cleanly.
        KdbRetrievalArtifact.write(good, output);
        KdbRetrievalArtifactGenerator.verifyOnDisk(output, entries, curated);
        assertTrue(Files.exists(output));
        // Place a different artifact at the output, then verify: the disk-side
        // check must detect the mismatch against the regenerated state, delete
        // the file, and throw.
        KdbRetrievalArtifact.Artifact tampered = new KdbRetrievalArtifact.Artifact(
                good.header(), good.documentTokens(), good.edges(),
                List.of(new KdbRetrievalArtifact.SnapshotRow("q1", "alpha",
                        List.of(new KdbRetrievalArtifact.SnapshotEntry("tables/mistakes/c",
                                List.of("lexical"), 0.5)))));
        KdbRetrievalArtifact.write(tampered, output);
        assertThrows(IllegalStateException.class,
                () -> KdbRetrievalArtifactGenerator.verifyOnDisk(output, entries, curated));
        assertTrue(Files.notExists(output), "a failed verification must remove the output");
    }

    @Test
    void writeAndVerifyDeletesOutputWhenTheArtifactIsWrong(@TempDir Path tempDir) throws Exception {
        List<KdbEntry> entries = FixtureCorpus.entries(tempDir);
        List<KdbCuratedQueries.KdbCuratedQuery> curated = List.of(
                new KdbCuratedQueries.KdbCuratedQuery("q1", "alpha", "r",
                        "tables/decision-trees/a", List.of(), List.of(), false));
        KdbRetrievalArtifact.Artifact good = KdbRetrievalArtifactGenerator.generate(
                entries, curated, KdbRetrievalArtifactGenerator.generatorHeaderString());
        // An artifact whose snapshot disagrees with the curated queries:
        // writeAndVerify must write it, detect the mismatch on read-back,
        // delete the file, and throw.
        KdbRetrievalArtifact.Artifact wrong = new KdbRetrievalArtifact.Artifact(
                good.header(), good.documentTokens(), good.edges(),
                List.of(new KdbRetrievalArtifact.SnapshotRow("q1", "alpha",
                        List.of(new KdbRetrievalArtifact.SnapshotEntry("tables/mistakes/c",
                                List.of("lexical"), 0.5)))));
        Path output = tempDir.resolve("kdb-index.json");
        assertThrows(IllegalStateException.class,
                () -> KdbRetrievalArtifactGenerator.writeAndVerify(wrong, output, entries, curated));
        assertTrue(Files.notExists(output), "a failed verification must remove the output");
        // The correct artifact must verify end to end and leave the file in
        // place.
        KdbRetrievalArtifactGenerator.writeAndVerify(good, output, entries, curated);
        assertTrue(Files.exists(output));
    }
}
