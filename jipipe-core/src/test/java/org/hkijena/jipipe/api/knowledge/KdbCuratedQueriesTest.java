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
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
class KdbCuratedQueriesTest {

    @Test
    void loadsRecordsWithAllFields(@TempDir Path dir) throws Exception {
        Path file = Files.writeString(dir.resolve("q.json"), """
            [
              {"id": "exact-lookup", "query": "test/some-entry", "rationale": "r",
               "find": "test/some-entry"},
              {"id": "concept", "query": "alpha beta", "rationale": "r",
               "mustContain": ["test/a"], "mustNotContain": ["test/b"]},
              {"id": "empty-case", "query": "xyzzy", "rationale": "r", "expectEmpty": true}
            ]
            """);
        List<KdbCuratedQueries.KdbCuratedQuery> queries = KdbCuratedQueries.load(file);
        assertEquals(3, queries.size());
        assertEquals("test/some-entry", queries.get(0).find());
        assertTrue(queries.get(1).mustNotContain().contains("test/b"));
        assertTrue(queries.get(0).mustContain().isEmpty());
        assertTrue(queries.get(2).expectEmpty());
    }

    @Test
    void structuralProblemsDetectDuplicatesAndUnknownKeys() {
        List<KdbCuratedQueries.KdbCuratedQuery> queries = List.of(
                new KdbCuratedQueries.KdbCuratedQuery("dup", "a", "r", null, List.of(), List.of(), false),
                new KdbCuratedQueries.KdbCuratedQuery("dup", "b", "r", "test/missing", List.of(), List.of(), false));
        List<String> problems = KdbCuratedQueries.structuralProblems(
                queries, Set.of("test/a", "test/b"));
        assertFalse(problems.isEmpty());
        assertTrue(problems.stream().anyMatch(p -> p.contains("dup")));
        assertTrue(problems.stream().anyMatch(p -> p.contains("test/missing")));
    }

    /**
     * An empty curated list is itself a structural problem: without records
     * there is no behavior to verify.
     */
    @Test
    void structuralProblemsReportsAnEmptyCuratedList() {
        List<String> problems = KdbCuratedQueries.structuralProblems(
                List.of(), Set.of("test/a"));
        assertFalse(problems.isEmpty());
        assertTrue(problems.get(0).contains("empty"));
    }

    /**
     * A known field present with the wrong type is rejected at load, naming
     * the record id and the field: a silently null {@code find} would
     * silently switch the binary findability contract off for the record.
     */
    @Test
    void wronglyTypedFindIsRejectedAtLoad(@TempDir Path dir) throws Exception {
        Path file = Files.writeString(dir.resolve("q.json"), """
            [
              {"id": "exact-lookup", "query": "alpha", "rationale": "r",
               "find": 42}
            ]
            """);
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> KdbCuratedQueries.load(file));
        assertTrue(e.getMessage().contains("exact-lookup"), "the message must name the record id");
        assertTrue(e.getMessage().contains("find"), "the message must name the field");
    }

    /**
     * A list field holding a non-string element is rejected, naming the
     * record id and the field: a silently dropped element would weaken the
     * observation the record pins.
     */
    @Test
    void nonStringListItemIsRejectedAtLoad(@TempDir Path dir) throws Exception {
        Path file = Files.writeString(dir.resolve("q.json"), """
            [
              {"id": "concept", "query": "alpha beta", "rationale": "r",
               "mustContain": ["test/a", 3]}
            ]
            """);
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> KdbCuratedQueries.load(file));
        assertTrue(e.getMessage().contains("concept"), "the message must name the record id");
        assertTrue(e.getMessage().contains("mustContain"), "the message must name the field");
    }

    /**
     * A list field that is not an array at all is rejected (a string value
     * used to be silently read as an empty list).
     */
    @Test
    void wronglyTypedListFieldIsRejectedAtLoad(@TempDir Path dir) throws Exception {
        Path file = Files.writeString(dir.resolve("q.json"), """
            [
              {"id": "concept", "query": "alpha beta", "rationale": "r",
               "mustNotContain": "test/a"}
            ]
            """);
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> KdbCuratedQueries.load(file));
        assertTrue(e.getMessage().contains("concept"));
        assertTrue(e.getMessage().contains("mustNotContain"));
    }

    /**
     * A non-boolean expectEmpty is rejected (a string "true" silently parsed
     * as false would disable an expected-empty pin).
     */
    @Test
    void wronglyTypedExpectEmptyIsRejectedAtLoad(@TempDir Path dir) throws Exception {
        Path file = Files.writeString(dir.resolve("q.json"), """
            [
              {"id": "empty-case", "query": "xyzzy", "rationale": "r",
               "expectEmpty": "true"}
            ]
            """);
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> KdbCuratedQueries.load(file));
        assertTrue(e.getMessage().contains("empty-case"));
        assertTrue(e.getMessage().contains("expectEmpty"));
    }

    /**
     * An explicit JSON null for a known field is a structural error, not an
     * omitted field: a null {@code find} would silently switch the binary
     * findability contract off for the record.
     */
    @Test
    void explicitNullFindIsRejectedAtLoad(@TempDir Path dir) throws Exception {
        Path file = Files.writeString(dir.resolve("q.json"), """
            [
              {"id": "exact-lookup", "query": "alpha", "rationale": "r",
               "find": null}
            ]
            """);
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> KdbCuratedQueries.load(file));
        assertTrue(e.getMessage().contains("exact-lookup"), "the message must name the record id");
        assertTrue(e.getMessage().contains("find"), "the message must name the field");
    }

    /**
     * An explicit null for a list field is a structural error, distinct from
     * the absent field (which defaults to an empty list).
     */
    @Test
    void explicitNullMustContainIsRejectedAtLoad(@TempDir Path dir) throws Exception {
        Path file = Files.writeString(dir.resolve("q.json"), """
            [
              {"id": "concept", "query": "alpha beta", "rationale": "r",
               "mustContain": null}
            ]
            """);
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> KdbCuratedQueries.load(file));
        assertTrue(e.getMessage().contains("concept"));
        assertTrue(e.getMessage().contains("mustContain"));
    }

    /**
     * An explicit null for a boolean field is a structural error, distinct
     * from the absent field (which defaults to false).
     */
    @Test
    void explicitNullExpectEmptyIsRejectedAtLoad(@TempDir Path dir) throws Exception {
        Path file = Files.writeString(dir.resolve("q.json"), """
            [
              {"id": "empty-case", "query": "xyzzy", "rationale": "r",
               "expectEmpty": null}
            ]
            """);
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> KdbCuratedQueries.load(file));
        assertTrue(e.getMessage().contains("empty-case"));
        assertTrue(e.getMessage().contains("expectEmpty"));
    }

    /**
     * The absent fields keep their documented defaults: an absent find, empty
     * lists, and a false expectEmpty load fine.
     */
    @Test
    void absentFieldsKeepTheirDefaults(@TempDir Path dir) throws Exception {
        Path file = Files.writeString(dir.resolve("q.json"), """
            [
              {"id": "minimal", "query": "alpha", "rationale": "r"}
            ]
            """);
        List<KdbCuratedQueries.KdbCuratedQuery> queries = KdbCuratedQueries.load(file);
        assertEquals(1, queries.size());
        assertNull(queries.get(0).find());
        assertTrue(queries.get(0).mustContain().isEmpty());
        assertTrue(queries.get(0).mustNotContain().isEmpty());
        assertFalse(queries.get(0).expectEmpty());
    }

    /**
     * A record whose id is itself malformed is still rejected with a usable
     * message (the fallback names the field, not a null id).
     */
    @Test
    void wronglyTypedIdIsRejectedWithAFallbackName(@TempDir Path dir) throws Exception {
        Path file = Files.writeString(dir.resolve("q.json"), """
            [
              {"id": 7, "query": "alpha", "rationale": "r"}
            ]
            """);
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> KdbCuratedQueries.load(file));
        assertTrue(e.getMessage().contains("id"));
    }

    @Test
    void packagedResourceLoadsAndValidatesAgainstPackagedCorpus() {
        List<KdbCuratedQueries.KdbCuratedQuery> queries = KdbCuratedQueries.loadResource(
                "/org/hkijena/jipipe/ai/kdb/curated-queries.json");
        assertEquals(15, queries.size());
        Set<String> keys = new HashSet<>();
        new KdbEntryLoader().loadAll(KnowledgeService.packagedCorpusRoot())
                .getEntries().forEach(e -> keys.add(e.getEntryKey()));
        assertTrue(KdbCuratedQueries.structuralProblems(queries, keys).isEmpty(),
                "the committed curated file must be structurally valid against the packaged corpus");
    }

    /**
     * The migration keeps the six binary records' former neighbor
     * expectations as report-only {@code mustContain} observations (ruling
     * 2026-12-10): the binary {@code find} is the only hard gate, and the
     * pins the retired exact-set test enforced stay visible in the
     * observation report and the packaging log.
     */
    @Test
    void binaryRecordsKeepTheirFormerNeighborPinsAsReportOnlyMustContain() {
        Map<String, List<String>> expected = Map.of(
                "node-id-iterative-threshold",
                List.of("bioimage-analysis/patterns/novel-algorithm-patterns",
                        "bioimage-analysis/patterns/measurement"),
                "node-id-trackmate-measure",
                List.of("bioimage-analysis/patterns/trackmate-tracking",
                        "bioimage-analysis/patterns/cellpose-segmentation"),
                "alias-trackmate",
                List.of("bioimage-analysis/patterns/trackmate-tracking",
                        "bioimage-analysis/patterns/cellpose-segmentation"),
                "alias-z-stack",
                List.of("bioimage-analysis/patterns/z-stack-and-3d",
                        "bioimage-analysis/patterns/segmentation"),
                "error-rename-annotation",
                List.of("bioimage-analysis/patterns/import-split-annotate",
                        "bioimage-analysis/patterns/common-workflow-outline"),
                "error-trackmate",
                List.of("bioimage-analysis/patterns/trackmate-tracking",
                        "bioimage-analysis/patterns/cellpose-segmentation"));
        Map<String, List<String>> actual = new HashMap<>();
        for (KdbCuratedQueries.KdbCuratedQuery query : KdbCuratedQueries.loadResource(
                "/org/hkijena/jipipe/ai/kdb/curated-queries.json")) {
            if (expected.containsKey(query.id())) {
                actual.put(query.id(), query.mustContain());
            }
        }
        assertEquals(expected, actual,
                "the six binary curated records must keep their former neighbor pins as mustContain");
    }
}
