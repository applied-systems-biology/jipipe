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
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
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
    void corpusContentHashIsDeterministicAndSensitiveToParsedState(@TempDir Path tempDir) {
        List<KdbEntry> entries = FixtureCorpus.entries(tempDir);
        List<KdbCuratedQueries.KdbCuratedQuery> curated = List.of(
                new KdbCuratedQueries.KdbCuratedQuery("q1", "alpha", "r",
                        "tables/decision-trees/a", List.of(), List.of(), false));
        // Deterministic: two loads of the same parsed state (with different
        // machine ids) agree.
        String hash = KdbRetrievalArtifactGenerator.corpusContentHash(entries, curated);
        String reloaded = KdbRetrievalArtifactGenerator.corpusContentHash(
                FixtureCorpus.entries(tempDir), curated);
        assertEquals(hash, reloaded);
        // A curated-query edit changes the hash.
        List<KdbCuratedQueries.KdbCuratedQuery> curatedEdited = List.of(
                new KdbCuratedQueries.KdbCuratedQuery("q1", "alpha", "r",
                        "tables/decision-trees/a", List.of("tables/mistakes/c"), List.of(), false));
        assertNotEquals(hash, KdbRetrievalArtifactGenerator.corpusContentHash(entries, curatedEdited));
        // A parsed entry change changes the hash.
        KdbEntry edited = new KdbEntry(entries.get(0).getEntryKey(), UUID.randomUUID(),
                entries.get(0).getKind(), entries.get(0).getDomain(), "Edited title",
                entries.get(0).getSlotValues(), entries.get(0).getBody(),
                entries.get(0).getAliases(), entries.get(0).getSinceVersion(),
                entries.get(0).getUntilVersion(), entries.get(0).getSourceRefs(),
                entries.get(0).getProperties());
        List<KdbEntry> editedEntries = new ArrayList<>(entries);
        editedEntries.set(0, edited);
        assertNotEquals(hash, KdbRetrievalArtifactGenerator.corpusContentHash(editedEntries, curated));
    }

    @Test
    void corpusContentHashIsInsensitiveToRawYamlFormatting(@TempDir Path tempDir) {
        // A yaml comment and whitespace edit leave the parsed state
        // unchanged, so the hash must not change: the hash is over the
        // parsed state, never the raw file bytes.
        Path dir1 = tempDir.resolve("one");
        Path dir2 = tempDir.resolve("two");
        writeYaml(dir1, "tables/mistakes/c.yaml", """
                kind: mistake
                title: "Gamma mistake C"
                body: |
                  gamma delta.
                """);
        writeYaml(dir2, "tables/mistakes/c.yaml", """
                # a comment the loader discards
                kind:   mistake
                title: "Gamma mistake C"
                body: |
                  gamma delta.
                """);
        List<KdbEntry> entries1 = new KdbEntryLoader().loadAll(dir1).getEntries();
        List<KdbEntry> entries2 = new KdbEntryLoader().loadAll(dir2).getEntries();
        assertEquals(entries1.stream().map(KdbEntry::getEntryKey).toList(),
                entries2.stream().map(KdbEntry::getEntryKey).toList());
        assertEquals(KdbRetrievalArtifactGenerator.corpusContentHash(entries1, List.of()),
                KdbRetrievalArtifactGenerator.corpusContentHash(entries2, List.of()));
    }

    @Test
    void corpusContentHashFailsClosedOnEmptyEntryList() {
        // No entries: no artifact can be generated, so the hash is refused.
        assertThrows(IllegalStateException.class,
                () -> KdbRetrievalArtifactGenerator.corpusContentHash(List.of(), List.of()));
    }

    @Test
    void corpusContentHashDistinguishesCollectionBoundaries() {
        // The canonical serialization is injective: a different split of the
        // same bytes across two elements must hash differently, because each
        // string is length-prefixed and each collection carries a count.
        KdbEntry boundaryOne = entry(List.of("ab", "c"), "title", slotMap());
        KdbEntry boundaryTwo = entry(List.of("a", "bc"), "title", slotMap());
        assertNotEquals(hash(List.of(boundaryOne)), hash(List.of(boundaryTwo)),
                "a collection boundary change must alter the hash");
        // A null and an empty-string title are both parseable states and must
        // hash differently.
        KdbEntry nullTitle = entry(List.of(), null, slotMap());
        KdbEntry emptyTitle = entry(List.of(), "", slotMap());
        assertNotEquals(hash(List.of(nullTitle)), hash(List.of(emptyTitle)),
                "null and empty string must be distinct in the hash");
        // A slot that holds one empty value is a different parsed state than
        // a slot that holds no value; the value list count distinguishes them.
        Map<String, List<Object>> emptyValue = slotMap();
        emptyValue.put("question", List.of(""));
        KdbEntry withEmptyValue = entry(List.of(), "title", emptyValue);
        KdbEntry noValue = entry(List.of(), "title", new LinkedHashMap<>());
        assertNotEquals(hash(List.of(withEmptyValue)), hash(List.of(noValue)),
                "a value-less slot and a slot with one empty value must differ");
    }

    @Test
    void corpusContentHashDistinguishesTypedValues() {
        // The core regression: a NUMBER value (narrowed to Long) and a TEXT
        // value carry the same text but different runtime types. The old
        // String.valueOf encoding collapsed them into one serialization; the
        // type-discriminated writer must keep them apart.
        Map<String, List<Object>> numberSlot = new LinkedHashMap<>();
        numberSlot.put("problem", List.of(1L));
        Map<String, List<Object>> textSlot = new LinkedHashMap<>();
        textSlot.put("problem", List.of("1"));
        assertNotEquals(hash(List.of(entry(List.of(), "title", numberSlot))),
                hash(List.of(entry(List.of(), "title", textSlot))),
                "a NUMBER value and a TEXT value of the same text must differ");
        // A second collision case: a floating NUMBER and a TEXT value of the
        // same text differ by runtime type.
        Map<String, List<Object>> doubleSlot = new LinkedHashMap<>();
        doubleSlot.put("problem", List.of(1.5d));
        Map<String, List<Object>> doubleTextSlot = new LinkedHashMap<>();
        doubleTextSlot.put("problem", List.of("1.5"));
        assertNotEquals(hash(List.of(entry(List.of(), "title", doubleSlot))),
                hash(List.of(entry(List.of(), "title", doubleTextSlot))),
                "a floating NUMBER and a TEXT value of the same text must differ");
        // An integral NUMBER and a floating NUMBER are different runtime types
        // and must not collide.
        Map<String, List<Object>> integral = new LinkedHashMap<>();
        integral.put("problem", List.of(1L));
        Map<String, List<Object>> fractional = new LinkedHashMap<>();
        fractional.put("problem", List.of(1.0d));
        assertNotEquals(hash(List.of(entry(List.of(), "title", integral))),
                hash(List.of(entry(List.of(), "title", fractional))),
                "an integral NUMBER and a floating NUMBER must differ");
    }

    @Test
    void corpusContentHashDistinguishesPropertyTypes() {
        // Properties are an untyped escape hatch; two properties whose values
        // render to the same text but differ in runtime type must collide
        // only when both text and type agree. A Long 1 and a String "1"
        // under the same key must hash differently.
        Map<String, Object> longProperty = new LinkedHashMap<>();
        longProperty.put("n", 1L);
        Map<String, Object> stringProperty = new LinkedHashMap<>();
        stringProperty.put("n", "1");
        assertNotEquals(hash(List.of(entryWithProperties(longProperty))),
                hash(List.of(entryWithProperties(stringProperty))),
                "a Long property and a String property of the same text must differ");
        // Same text, same type, must be equal (guards against over-detection).
        Map<String, Object> stringPropertyTwo = new LinkedHashMap<>();
        stringPropertyTwo.put("n", "1");
        assertEquals(hash(List.of(entryWithProperties(stringProperty))),
                hash(List.of(entryWithProperties(stringPropertyTwo))),
                "two String properties of the same text must hash equally");
    }

    private static String hash(List<KdbEntry> entries) {
        return KdbRetrievalArtifactGenerator.corpusContentHash(entries, List.of());
    }

    private static Map<String, List<Object>> slotMap() {
        Map<String, List<Object>> slots = new LinkedHashMap<>();
        slots.put("question", List.of("how to handle alpha"));
        return slots;
    }

    /**
     * A synthetic decision-tree entry with a controllable title, alias list,
     * and slot map. The title may be null (a MISSING_TITLE state the loader
     * still keeps), isolating the field under test.
     */
    private static KdbEntry entry(List<String> aliases, String title,
                                  Map<String, List<Object>> slots) {
        return new KdbEntry("tables/decision-trees/x", UUID.randomUUID(),
                KdbEntryKind.DECISION_TREE, KdbDomain.TABLES, title, slots, "body", aliases,
                null, null, List.of(), new LinkedHashMap<>());
    }

    /**
     * A synthetic decision-tree entry with a controllable property map, empty
     * slots, and no aliases or title, for isolating property typing.
     */
    private static KdbEntry entryWithProperties(Map<String, Object> properties) {
        return new KdbEntry("tables/decision-trees/x", UUID.randomUUID(),
                KdbEntryKind.DECISION_TREE, KdbDomain.TABLES, null, new LinkedHashMap<>(), "body",
                List.of(), null, null, List.of(), properties);
    }

    private static void writeYaml(Path root, String relative, String content) {
        try {
            Path file = root.resolve(relative);
            Files.createDirectories(file.getParent());
            Files.writeString(file, content);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Test
    void verifyOnDiskOnATamperedPreExistingOutputThrowsAndKeepsTheFile(@TempDir Path tempDir) throws Exception {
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
        // check must detect the mismatch against the regenerated state and
        // throw. The file pre-existed this verification, so the ownership rule
        // keeps it: a file of a previous run is never deleted (the packaging
        // step removes stale files at the shell level).
        KdbRetrievalArtifact.Artifact tampered = new KdbRetrievalArtifact.Artifact(
                good.header(), good.documentTokens(), good.edges(),
                List.of(new KdbRetrievalArtifact.SnapshotRow("q1", "alpha",
                        List.of(new KdbRetrievalArtifact.SnapshotEntry("tables/mistakes/c",
                                List.of("lexical"), 0.5)))));
        KdbRetrievalArtifact.write(tampered, output);
        assertThrows(IllegalStateException.class,
                () -> KdbRetrievalArtifactGenerator.verifyOnDisk(output, entries, curated));
        assertTrue(Files.exists(output),
                "a pre-existing output belongs to a previous run and is never deleted");
    }

    @Test
    void writeAndVerifyRemovesTheOutputWhenTheComparisonPhaseFails(
            @TempDir Path tempDir) throws Exception {
        // The verification-side regeneration is a failure seam that needs no
        // subclass: handing the verification an empty entry list makes the
        // regeneration throw (the corpus hash refuses an empty corpus) after
        // the artifact was written. Such an unexpected comparison-phase
        // failure must also remove the file this run wrote: no unverified
        // artifact of this run survives any failure path.
        List<KdbEntry> entries = FixtureCorpus.entries(tempDir);
        List<KdbCuratedQueries.KdbCuratedQuery> curated = List.of(
                new KdbCuratedQueries.KdbCuratedQuery("q1", "alpha", "r",
                        "tables/decision-trees/a", List.of(), List.of(), false));
        KdbRetrievalArtifact.Artifact good = KdbRetrievalArtifactGenerator.generate(
                entries, curated, KdbRetrievalArtifactGenerator.generatorHeaderString());
        Path output = tempDir.resolve("kdb-index.json");
        assertThrows(IllegalStateException.class,
                () -> KdbRetrievalArtifactGenerator.writeAndVerify(good, output, List.of(), curated));
        assertTrue(Files.notExists(output),
                "a comparison-phase failure after the write must remove the file this run wrote");
    }

    @Test
    void verifyOnDiskKeepsAPreExistingOutputOnComparisonFailure(@TempDir Path tempDir) throws Exception {
        // The ruled construction: a valid artifact A sits at the path (it
        // pre-existed the verification), and the in-memory state is
        // regenerated from DIFFERENT curated queries, so the comparison
        // fails on the header's corpus hash. The failure must throw, and the
        // pre-existing file must survive: only a file this run wrote is ever
        // deleted.
        List<KdbEntry> entries = FixtureCorpus.entries(tempDir);
        List<KdbCuratedQueries.KdbCuratedQuery> curatedOne = List.of(
                new KdbCuratedQueries.KdbCuratedQuery("q1", "alpha", "r",
                        "tables/decision-trees/a", List.of(), List.of(), false));
        List<KdbCuratedQueries.KdbCuratedQuery> curatedTwo = List.of(
                new KdbCuratedQueries.KdbCuratedQuery("q1", "beta", "r",
                        "tables/patterns/b", List.of(), List.of(), false));
        Path output = tempDir.resolve("kdb-index.json");
        KdbRetrievalArtifact.Artifact artifactA = KdbRetrievalArtifactGenerator.generate(
                entries, curatedOne, KdbRetrievalArtifactGenerator.generatorHeaderString());
        KdbRetrievalArtifact.write(artifactA, output);
        assertTrue(Files.exists(output));
        assertThrows(IllegalStateException.class,
                () -> KdbRetrievalArtifactGenerator.verifyOnDisk(output, entries, curatedTwo));
        assertTrue(Files.exists(output),
                "a pre-existing output belongs to a previous run and survives a failed verification");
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
