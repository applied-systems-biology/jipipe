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

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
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
    void snapshotLanesAreWrittenInCanonicalOrder(@TempDir Path tempDir) throws IOException {
        // The query "alpha beta" matches a lexically and b lexically, and
        // the declared crossRef puts each into the other's relation lane, so
        // both snapshot entries carry two lanes. The written JSON must name
        // them in the canonical order (lexical, vector, relation): a Set's
        // iteration order is not stable across JVMs, the canonical order is.
        List<KdbEntry> entries = FixtureCorpus.entries(tempDir);
        List<KdbCuratedQueries.KdbCuratedQuery> curated = List.of(
                new KdbCuratedQueries.KdbCuratedQuery("both-lanes", "alpha beta", "r",
                        null, List.of(), List.of(), false));
        KnowledgeService service = KdbRetrievalArtifactGenerator.buildTwoLaneService(entries);
        // In-memory guard: the lanes iterate lexically first, relation
        // second, for every result that carries both.
        for (KnowledgeResult result : service.searchKnowledge("alpha beta", null, null, 10)) {
            assertEquals(List.of("lexical", "relation"), List.copyOf(result.lanes()),
                    "result lanes must iterate in the canonical order");
        }
        KdbRetrievalArtifact.Artifact artifact = KdbRetrievalArtifactGenerator.generate(
                entries, curated, "test");
        assertFalse(artifact.snapshot().get(0).results().isEmpty());
        for (KdbRetrievalArtifact.SnapshotEntry entry : artifact.snapshot().get(0).results()) {
            assertEquals(List.of("lexical", "relation"), entry.lanes(),
                    "snapshot lanes must be the canonical order");
        }
        Path output = tempDir.resolve("kdb-index.json");
        KdbRetrievalArtifact.write(artifact, output);
        JsonNode root = new ObjectMapper().readTree(Files.readAllBytes(output));
        for (JsonNode row : root.get("snapshot")) {
            for (JsonNode result : row.get("results")) {
                List<String> lanes = new ArrayList<>();
                result.get("lanes").forEach(lane -> lanes.add(lane.asText()));
                assertEquals(List.of("lexical", "relation"), lanes,
                        "the written JSON lane order must be exactly the canonical order");
            }
        }
    }

    @Test
    void laneCapBinaryCheckPassesATargetBetweenSnapshotLimitAndLaneCap(@TempDir Path tempDir) {
        // Ruling R1: the binary rule is evaluated at the lane cap, not at the
        // snapshot size. The fixture: eleven decoy entries and the find
        // target share one body token, so all twelve tie on score and the
        // entry-key tiebreak ranks the target 12th: inside the lane cap
        // (50), outside the snapshot window (10).
        List<KdbEntry> entries = LaneCapFixture.entries(tempDir);
        KnowledgeService service = KdbRetrievalArtifactGenerator.buildTwoLaneService(entries);
        List<KdbCuratedQueries.KdbCuratedQuery> curated = List.of(
                new KdbCuratedQueries.KdbCuratedQuery("rank-twelve", "common", "r",
                        "tables/mistakes/z-target", List.of(), List.of(), false));
        // Pin the fixture's premise: the target sits in the window 11..50.
        List<KnowledgeResult> full = service.searchKnowledge("common", null, null,
                KnowledgeService.LANE_TOP_K);
        assertEquals(12, full.size(), "the fixture corpus must yield all twelve entries");
        int rank = 0;
        for (KnowledgeResult result : full) {
            ++rank;
            if (result.entryKey().equals("tables/mistakes/z-target")) {
                assertTrue(rank > 10 && rank <= KnowledgeService.LANE_TOP_K,
                        "the pinned target must rank between 11 and the lane cap, but ranks " + rank);
            }
        }
        // The snapshot-size check reports the target as a violation ...
        assertFalse(KdbRetrievalArtifactGenerator.binaryViolations(curated, service).isEmpty(),
                "the target is outside the snapshot window, so the snapshot-size check fails it");
        // ... while the lane-cap check passes it: membership in the full
        // returned list is the contract.
        assertTrue(KdbRetrievalArtifactGenerator.binaryViolationsAtLaneCap(curated, service).isEmpty(),
                "a target ranked between the snapshot limit and the lane cap passes the binary check");
    }

    private static final class LaneCapFixture {

        private LaneCapFixture() {
        }

        /**
         * Twelve mistake entries with byte-identical parsed content except
         * the entry key: identical BM25 scores, so the deterministic
         * entry-key tiebreak orders them, placing {@code z-target} after
         * the eleven {@code d} decoys.
         */
        static List<KdbEntry> entries(Path tempDir) {
            for (int i = 1; i <= 11; ++i) {
                write(tempDir, "tables/mistakes/d" + (i < 10 ? "0" + i : i) + ".yaml", """
                        kind: mistake
                        title: "Common mistake"
                        body: |
                          common.
                        """);
            }
            write(tempDir, "tables/mistakes/z-target.yaml", """
                    kind: mistake
                    title: "Common mistake"
                    body: |
                      common.
                    """);
            List<KdbEntry> entries = new KdbEntryLoader().loadAll(tempDir).getEntries();
            assertEquals(12, entries.size(), "all fixture entries must load");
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

    /**
     * The snapshot display record and the mustContain pins of the
     * observation report stay evaluated at the snapshot window, while the
     * binary check runs at the lane cap: the two sizes are separate
     * concerns (SNAPSHOT_LIMIT is display, LANE_TOP_K is the contract
     * window).
     */
    @Test
    void laneCapExceedsSnapshotLimit() {
        assertTrue(KnowledgeService.LANE_TOP_K > KdbRetrievalArtifactGenerator.SNAPSHOT_LIMIT);
    }

    @Test
    void printObservationsPrintsEachKeyWithItsLaneAttribution(@TempDir Path tempDir) {
        // The report is the packaging-log review surface: each printed key
        // must carry the lanes that contributed, so a relation-only reach
        // reads differently from a lexical hit.
        List<KdbEntry> entries = FixtureCorpus.entries(tempDir);
        List<KdbCuratedQueries.KdbCuratedQuery> curated = List.of(
                new KdbCuratedQueries.KdbCuratedQuery("both-lanes", "alpha beta", "r",
                        null, List.of(), List.of(), false));
        KnowledgeService service = KdbRetrievalArtifactGenerator.buildTwoLaneService(entries);
        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        KdbRetrievalArtifactGenerator.printObservations(curated, service,
                new PrintStream(captured, true, StandardCharsets.UTF_8));
        String output = captured.toString(StandardCharsets.UTF_8);
        assertTrue(output.contains("[kdb-observation] both-lanes"), "the query line must be printed");
        assertTrue(output.contains("tables/decision-trees/a [lexical, relation]"),
                "each key must print with its lane attribution, got: " + output);
        assertTrue(output.contains("tables/patterns/b [lexical, relation]"),
                "each key must print with its lane attribution, got: " + output);
    }

    /**
     * The observation report prints the full result list at the lane cap, not
     * the snapshot display window (spec: the packaging log shows every
     * result, so a spurious hit below rank 10 is visible). The lane-cap
     * fixture ranks the target 12th: the report must name it.
     */
    @Test
    void printObservationsPrintsTheFullLaneCapResultList(@TempDir Path tempDir) {
        List<KdbEntry> entries = LaneCapFixture.entries(tempDir);
        List<KdbCuratedQueries.KdbCuratedQuery> curated = List.of(
                new KdbCuratedQueries.KdbCuratedQuery("rank-twelve", "common", "r",
                        null, List.of(), List.of(), false));
        KnowledgeService service = KdbRetrievalArtifactGenerator.buildTwoLaneService(entries);
        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        KdbRetrievalArtifactGenerator.printObservations(curated, service,
                new PrintStream(captured, true, StandardCharsets.UTF_8));
        String output = captured.toString(StandardCharsets.UTF_8);
        assertTrue(output.contains("tables/mistakes/z-target"),
                "the observation log must print the full lane-cap list, including rank 12: " + output);
        for (int i = 1; i <= 11; ++i) {
            String key = "tables/mistakes/d" + (i < 10 ? "0" + i : i);
            assertTrue(output.contains(key),
                    "the observation log must print every result, missing " + key + ": " + output);
        }
    }

    @Test
    void verifyOnDiskOnATamperedFileThrowsAndNeverDeletesAnything(@TempDir Path tempDir) throws Exception {
        List<KdbEntry> entries = FixtureCorpus.entries(tempDir);
        List<KdbCuratedQueries.KdbCuratedQuery> curated = List.of(
                new KdbCuratedQueries.KdbCuratedQuery("q1", "alpha", "r",
                        "tables/decision-trees/a", List.of(), List.of(), false));
        // The canonical generator string, so the regenerated state matches.
        KdbRetrievalArtifact.Artifact good = KdbRetrievalArtifactGenerator.generate(
                entries, curated, KdbRetrievalArtifactGenerator.generatorHeaderString());
        Path output = tempDir.resolve("kdb-index.json");
        KdbRetrievalArtifact.write(good, output);
        // The unmodified output must verify cleanly.
        KdbRetrievalArtifactGenerator.verifyOnDisk(output, entries, curated);
        assertTrue(Files.exists(output));
        // Place a different artifact at the output, then verify: the disk-side
        // check must detect the mismatch against the regenerated state and
        // throw. Verification is read-only: the file stays, deletion is the
        // staged write's job.
        KdbRetrievalArtifact.Artifact tampered = new KdbRetrievalArtifact.Artifact(
                good.header(), good.documentTokens(), good.edges(),
                List.of(new KdbRetrievalArtifact.SnapshotRow("q1", "alpha",
                        List.of(new KdbRetrievalArtifact.SnapshotEntry("tables/mistakes/c",
                                List.of("lexical"), 0.5)))));
        KdbRetrievalArtifact.write(tampered, output);
        assertThrows(IllegalStateException.class,
                () -> KdbRetrievalArtifactGenerator.verifyOnDisk(output, entries, curated));
        assertTrue(Files.exists(output),
                "verification is read-only and never deletes the file it checked");
    }

    @Test
    void writeAndVerifyReplacesTheDestinationOnSuccess(@TempDir Path tempDir) throws Exception {
        // A pre-existing destination is replaced by verified bytes: the
        // staged write moves the verified staging file over it. The move
        // hook observes that the staging file sits in the destination's
        // directory: the same directory is what makes an atomic rename
        // possible.
        List<KdbEntry> entries = FixtureCorpus.entries(tempDir);
        List<KdbCuratedQueries.KdbCuratedQuery> curated = List.of(
                new KdbCuratedQueries.KdbCuratedQuery("q1", "alpha", "r",
                        "tables/decision-trees/a", List.of(), List.of(), false));
        KdbRetrievalArtifact.Artifact good = KdbRetrievalArtifactGenerator.generate(
                entries, curated, KdbRetrievalArtifactGenerator.generatorHeaderString());
        Path output = tempDir.resolve("kdb-index.json");
        Files.writeString(output, "stale content from an earlier run");
        List<Path> observedStaging = new ArrayList<>();
        KdbRetrievalArtifactGenerator.PublicationMove production =
                KdbRetrievalArtifactGenerator.publicationMove;
        KdbRetrievalArtifactGenerator.publicationMove = (staging, target) -> {
            observedStaging.add(staging);
            production.move(staging, target);
        };
        try {
            KdbRetrievalArtifactGenerator.writeAndVerify(good, output, entries, curated);
        } finally {
            KdbRetrievalArtifactGenerator.publicationMove = production;
        }
        assertEquals(1, observedStaging.size(), "the publication move must run exactly once");
        assertEquals(output.toAbsolutePath().getParent(), observedStaging.get(0).getParent(),
                "the staging file must be created in the destination's directory");
        assertTrue(Files.exists(output));
        KdbRetrievalArtifact.Artifact loaded =
                assertInstanceOf(KdbRetrievalArtifact.LoadOutcome.Loaded.class,
                        KdbRetrievalArtifact.load(output)).artifact();
        assertEquals(good, loaded, "the destination must now hold the verified artifact");
        assertFalse(Files.readString(output).equals("stale content from an earlier run"));
        assertNoStagingResidue(tempDir);
    }

    /**
     * The publication move is atomic and only atomic (ruling of 2026-12-10,
     * round 2): a file system that refuses ATOMIC_MOVE is a hard failure
     * with a message naming the directory, never a non-atomic fallback. The
     * refusal happens before anything is replaced, so the destination is
     * unchanged and only the staging file is removed. Simulated through the
     * publication-move seam (the production lambda performs exactly the
     * atomic move; the refused case is otherwise unreachable on a normal
     * test file system).
     */
    @Test
    void writeAndVerifyFailsHardWhenAtomicPublicationIsUnsupported(@TempDir Path tempDir) throws Exception {
        List<KdbEntry> entries = FixtureCorpus.entries(tempDir);
        List<KdbCuratedQueries.KdbCuratedQuery> curated = List.of(
                new KdbCuratedQueries.KdbCuratedQuery("q1", "alpha", "r",
                        "tables/decision-trees/a", List.of(), List.of(), false));
        KdbRetrievalArtifact.Artifact good = KdbRetrievalArtifactGenerator.generate(
                entries, curated, KdbRetrievalArtifactGenerator.generatorHeaderString());
        Path output = tempDir.resolve("kdb-index.json");
        // A pre-existing destination: the refused publication must leave it
        // byte-for-byte untouched.
        Files.writeString(output, "pre-existing bytes");
        byte[] before = Files.readAllBytes(output);
        KdbRetrievalArtifactGenerator.PublicationMove production =
                KdbRetrievalArtifactGenerator.publicationMove;
        KdbRetrievalArtifactGenerator.publicationMove = (staging, target) -> {
            throw new AtomicMoveNotSupportedException("staging", "output", "simulated: atomic moves refused");
        };
        try {
            IOException failure = assertThrows(IOException.class,
                    () -> KdbRetrievalArtifactGenerator.writeAndVerify(good, output, entries, curated));
            assertTrue(failure.getMessage()
                            .contains(KdbRetrievalArtifactGenerator.ATOMIC_PUBLICATION_UNSUPPORTED),
                    "the failure must name the unsupported atomic publication: " + failure.getMessage());
            assertTrue(failure.getMessage().contains(tempDir.toAbsolutePath().toString()),
                    "the failure must name the directory: " + failure.getMessage());
        } finally {
            KdbRetrievalArtifactGenerator.publicationMove = production;
        }
        assertArrayEquals(before, Files.readAllBytes(output),
                "a refused atomic publication must leave the destination untouched");
        assertNoStagingResidue(tempDir);
    }

    @Test
    void writeAndVerifyLeavesAPreExistingDestinationByteIdenticalOnFailure(
            @TempDir Path tempDir) throws Exception {
        // Ruling R2: on any failure, delete only the staging file. A
        // pre-existing destination is never written, so its bytes and its
        // modification time are untouched.
        List<KdbEntry> entries = FixtureCorpus.entries(tempDir);
        List<KdbCuratedQueries.KdbCuratedQuery> curated = List.of(
                new KdbCuratedQueries.KdbCuratedQuery("q1", "alpha", "r",
                        "tables/decision-trees/a", List.of(), List.of(), false));
        KdbRetrievalArtifact.Artifact good = KdbRetrievalArtifactGenerator.generate(
                entries, curated, KdbRetrievalArtifactGenerator.generatorHeaderString());
        // The wrong artifact disagrees with the curated queries on the
        // snapshot: the staging verification fails.
        KdbRetrievalArtifact.Artifact wrong = new KdbRetrievalArtifact.Artifact(
                good.header(), good.documentTokens(), good.edges(),
                List.of(new KdbRetrievalArtifact.SnapshotRow("q1", "alpha",
                        List.of(new KdbRetrievalArtifact.SnapshotEntry("tables/mistakes/c",
                                List.of("lexical"), 0.5)))));
        Path output = tempDir.resolve("kdb-index.json");
        KdbRetrievalArtifact.write(good, output);
        byte[] before = Files.readAllBytes(output);
        FileTime beforeModified = Files.getLastModifiedTime(output);
        assertThrows(IllegalStateException.class,
                () -> KdbRetrievalArtifactGenerator.writeAndVerify(wrong, output, entries, curated));
        assertArrayEquals(before, Files.readAllBytes(output),
                "a pre-existing destination must be byte-for-byte untouched on failure");
        assertEquals(beforeModified, Files.getLastModifiedTime(output),
                "a pre-existing destination must not be touched (mtime unchanged)");
        assertNoStagingResidue(tempDir);
    }

    @Test
    void writeAndVerifyWithNoPreExistingDestinationLeavesNothingOnFailure(
            @TempDir Path tempDir) throws Exception {
        // Ruling R2, no pre-existing destination: a failed verification
        // removes the staging file and nothing else, so neither the
        // destination nor any staging residue exists afterwards.
        List<KdbEntry> entries = FixtureCorpus.entries(tempDir);
        List<KdbCuratedQueries.KdbCuratedQuery> curated = List.of(
                new KdbCuratedQueries.KdbCuratedQuery("q1", "alpha", "r",
                        "tables/decision-trees/a", List.of(), List.of(), false));
        KdbRetrievalArtifact.Artifact good = KdbRetrievalArtifactGenerator.generate(
                entries, curated, KdbRetrievalArtifactGenerator.generatorHeaderString());
        KdbRetrievalArtifact.Artifact wrong = new KdbRetrievalArtifact.Artifact(
                good.header(), good.documentTokens(), good.edges(),
                List.of(new KdbRetrievalArtifact.SnapshotRow("q1", "alpha",
                        List.of(new KdbRetrievalArtifact.SnapshotEntry("tables/mistakes/c",
                                List.of("lexical"), 0.5)))));
        Path output = tempDir.resolve("kdb-index.json");
        assertThrows(IllegalStateException.class,
                () -> KdbRetrievalArtifactGenerator.writeAndVerify(wrong, output, entries, curated));
        assertTrue(Files.notExists(output), "a failed verification writes no destination");
        assertNoStagingResidue(tempDir);
        // The regeneration seam: a verification whose expected state cannot
        // be rebuilt (the empty entry list refuses the corpus hash) fails
        // the same way and leaves the same clean state.
        assertThrows(IllegalStateException.class,
                () -> KdbRetrievalArtifactGenerator.writeAndVerify(good, output, List.of(), curated));
        assertTrue(Files.notExists(output));
        assertNoStagingResidue(tempDir);
    }

    /**
     * No staging file may survive a completed {@code writeAndVerify}: every
     * failure path and the success path must have removed it.
     */
    private static void assertNoStagingResidue(Path tempDir) throws IOException {
        try (Stream<Path> files = Files.list(tempDir)) {
            List<String> residue = files.map(path -> path.getFileName().toString())
                    .filter(name -> name.startsWith(".kdb-index-") && name.endsWith(".tmp"))
                    .toList();
            assertTrue(residue.isEmpty(), "staging residue must not survive: " + residue);
        }
    }
}
