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
}
