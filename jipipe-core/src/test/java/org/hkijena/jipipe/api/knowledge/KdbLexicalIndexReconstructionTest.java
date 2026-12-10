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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertIterableEquals;

/**
 * Tests for reconstructing the lexical index from stored per-document token
 * streams: the seam that lets a package-time generated artifact replace
 * {@code build(List)}. A reconstructed index must score bit-identically to
 * one built from the entries, on a synthetic corpus and on the packaged one.
 */
class KdbLexicalIndexReconstructionTest {

    @Test
    void fromTokenStreamsScoresIdenticallyToBuild(@TempDir Path tempDir) {
        // Synthetic fixture with known token overlap and differing lengths
        List<KdbEntry> entries = FixtureCorpus.entries(tempDir);
        KdbLexicalIndex built = KdbLexicalIndex.build(entries);
        Map<String, List<String>> streams = tokenStreams(entries);
        KdbLexicalIndex reconstructed = KdbLexicalIndex.fromTokenStreams(streams);
        for (String query : List.of("alpha beta", "gamma", "alpha gamma delta", "nothing-matches-xyz")) {
            assertIterableEquals(built.search(query, 50), reconstructed.search(query, 50),
                    "ScoredEntry records (entryKey, exact double score) must be equal for: " + query);
        }
    }

    @Test
    void fromTokenStreamsMatchesBuildOnThePackagedCorpus() {
        List<KdbEntry> entries = new KdbEntryLoader()
                .loadAll(KnowledgeService.packagedCorpusRoot()).getEntries();
        Map<String, List<String>> streams = tokenStreams(entries);
        KdbLexicalIndex built = KdbLexicalIndex.build(entries);
        KdbLexicalIndex reconstructed = KdbLexicalIndex.fromTokenStreams(streams);
        for (String query : List.of("threshold", "measurement", "annotations folder",
                "error:rename-annotation", "trackmate")) {
            assertIterableEquals(built.search(query, 50), reconstructed.search(query, 50));
        }
    }

    private static Map<String, List<String>> tokenStreams(List<KdbEntry> entries) {
        Map<String, List<String>> streams = new LinkedHashMap<>();
        for (KdbEntry entry : entries) {
            streams.put(entry.getEntryKey(), KdbLexicalIndex.documentTokens(entry));
        }
        return streams;
    }

    /**
     * Three tiny corpus entries with overlapping but distinct vocabularies
     * and clearly different body lengths, written into a temporary corpus
     * root and loaded with the real loader.
     */
    private static final class FixtureCorpus {

        private FixtureCorpus() {
        }

        static List<KdbEntry> entries(Path tempDir) {
            write(tempDir, "tables/patterns/a.yaml", """
                    kind: pattern
                    title: "Alpha pattern A"
                    aliases: [Alpha]
                    slots:
                      problem: "Alpha beta alpha"
                      parameterEvidence:
                        - "beta beta"
                    body: |
                      alpha alpha beta.
                    """);
            write(tempDir, "tables/patterns/b.yaml", """
                    kind: pattern
                    title: "Beta study B"
                    slots:
                      problem: "Beta gamma"
                      parameterEvidence:
                        - "beta"
                    body: |
                      gamma beta.
                    """);
            write(tempDir, "tables/patterns/c.yaml", """
                    kind: pattern
                    title: "Gamma pipeline C"
                    aliases: [Gamma, Pipeline]
                    slots:
                      problem: "Gamma delta gamma"
                      nodeChain: [ij3-gamma-node, ij3-delta-node]
                      parameterEvidence:
                        - "delta"
                        - "gamma gamma"
                    body: |
                      gamma delta and a long filler sentence
                      with many extra tokens that do not overlap with
                      the other documents of this corpus at all.
                    """);
            List<KdbEntry> entries = new KdbEntryLoader().loadAll(tempDir).getEntries();
            // Guard against a vacuous fixture: all three entries must have
            // loaded, in path order.
            assertEquals(List.of("tables/patterns/a", "tables/patterns/b", "tables/patterns/c"),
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
