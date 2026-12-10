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

/**
 * Tests for the declared relation edge list of the relation lane: the
 * deterministic, dangling-reference-free view over the ENTRY_REF edges that
 * a package-time generated retrieval artifact can store and later verify
 * against the graph rebuilt from the entries.
 */
class KdbEntryGraphEdgesTest {

    @Test
    void edgesListsDeclaredRefsInDeterministicOrder(@TempDir Path tempDir) {
        // Fixture: entries a, b, c; a declares crossRefs [b, c]
        List<KdbEntry> entries = FixtureCorpusWithRefs.entries(tempDir);
        KdbEntryGraph graph = new KdbEntryGraph(entries);
        List<KdbEntryGraph.StoredEdge> edges = graph.edges();
        assertEquals(2, edges.size());
        assertEquals(new KdbEntryGraph.StoredEdge("tables/patterns/a", "tables/patterns/b", "crossRefs"),
                edges.get(0));
        assertEquals(new KdbEntryGraph.StoredEdge("tables/patterns/a", "tables/patterns/c", "crossRefs"),
                edges.get(1));
    }

    @Test
    void edgesExcludeDanglingReferences(@TempDir Path tempDir) {
        // a declares crossRefs [b, missing]; every target resolves to no
        // corpus entry, so all of them are excluded and the graph has no
        // edges at all (same rule as the constructor's neighbor building).
        List<KdbEntry> entries = FixtureCorpusWithRefs.entriesWithDanglingRef(tempDir);
        assertEquals(0, new KdbEntryGraph(entries).edges().size());
    }

    /**
     * Tiny corpus entries with crossRefs declarations, written into a
     * temporary corpus root and loaded with the real loader, in the style of
     * {@code KdbLexicalIndexReconstructionTest.FixtureCorpus}.
     */
    private static final class FixtureCorpusWithRefs {

        private FixtureCorpusWithRefs() {
        }

        static List<KdbEntry> entries(Path tempDir) {
            write(tempDir, "tables/patterns/a.yaml", """
                    kind: pattern
                    title: "Pattern A"
                    slots:
                      crossRefs: [tables/patterns/b, tables/patterns/c]
                    body: |
                      A declares crossRefs toward b and c.
                    """);
            write(tempDir, "tables/patterns/b.yaml", """
                    kind: pattern
                    title: "Pattern B"
                    body: |
                      B declares no relations.
                    """);
            write(tempDir, "tables/patterns/c.yaml", """
                    kind: pattern
                    title: "Pattern C"
                    body: |
                      C declares no relations.
                    """);
            return loadedEntries(tempDir, 3);
        }

        static List<KdbEntry> entriesWithDanglingRef(Path tempDir) {
            // Both referenced keys are absent from the corpus, so every
            // declaration is dangling.
            write(tempDir, "tables/patterns/a.yaml", """
                    kind: pattern
                    title: "Pattern A"
                    slots:
                      crossRefs: [tables/patterns/b, tables/patterns/missing]
                    body: |
                      A declares crossRefs toward entries that are not in
                      the corpus.
                    """);
            return loadedEntries(tempDir, 1);
        }

        private static List<KdbEntry> loadedEntries(Path tempDir, int expectedCount) {
            KdbLoadResult result = new KdbEntryLoader().loadAll(tempDir);
            // Guard against a vacuous fixture: a loader defect (unknown
            // domain, bad slot) would silently drop entries and make the
            // edge assertions pass over an empty graph.
            assertEquals(0, result.getFindings().size());
            assertEquals(expectedCount, result.getEntries().size());
            return result.getEntries();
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
