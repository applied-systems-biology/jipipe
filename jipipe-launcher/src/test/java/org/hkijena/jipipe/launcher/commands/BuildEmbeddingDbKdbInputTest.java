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

package org.hkijena.jipipe.launcher.commands;

import org.hkijena.jipipe.api.knowledge.KdbCuratedQueries;
import org.hkijena.jipipe.api.knowledge.KdbEntry;
import org.hkijena.jipipe.api.knowledge.KdbEntryKind;
import org.hkijena.jipipe.api.knowledge.KdbDomain;
import org.hkijena.jipipe.api.knowledge.KdbFinding;
import org.hkijena.jipipe.api.knowledge.KdbFindingCode;
import org.hkijena.jipipe.api.knowledge.KdbLoadResult;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests the input gate of the {@code build-embedding-db} KDB branch: a
 * malformed packaged input must fail the run before anything is built or
 * written. Error-severity corpus load findings, an empty corpus, an empty
 * curated list, and a curated structural problem are each a failure;
 * warnings stay non-fatal and valid inputs pass.
 */
class BuildEmbeddingDbKdbInputTest {

    @Test
    void anErrorSeverityLoadFindingIsAProblem() {
        KdbLoadResult corpus = result(
                List.of(new KdbFinding(KdbFindingCode.TYPE_MISMATCH, "tables/mistakes/a",
                        "tables/mistakes/a: could not parse YAML: boom")),
                entry());
        List<String> problems = BuildEmbeddingDbCommand.kdbInputProblems(corpus, List.of(curatedQuery()));
        assertFalse(problems.isEmpty(), "an error finding must fail the gate");
        assertTrue(problems.stream().anyMatch(p -> p.contains("TYPE_MISMATCH")),
                "the problem must name the finding: " + problems);
    }

    @Test
    void anEmptyCorpusIsAProblem() {
        KdbLoadResult corpus = result(List.of(new KdbFinding(KdbFindingCode.EMPTY_CORPUS, null,
                "Corpus root does not exist or is not a directory")));
        List<String> problems = BuildEmbeddingDbCommand.kdbInputProblems(corpus, List.of(curatedQuery()));
        assertTrue(problems.stream().anyMatch(p -> p.contains("corpus is empty")));
    }

    @Test
    void anEmptyCuratedListIsAProblem() {
        KdbLoadResult corpus = result(List.of(), entry());
        List<String> problems = BuildEmbeddingDbCommand.kdbInputProblems(corpus, List.of());
        assertTrue(problems.stream().anyMatch(p -> p.contains("curated query list is empty")));
    }

    @Test
    void aCuratedStructuralProblemIsAProblem() {
        KdbLoadResult corpus = result(List.of(), entry());
        // The find key names no corpus entry: a structural problem.
        List<KdbCuratedQueries.KdbCuratedQuery> curated = List.of(
                new KdbCuratedQueries.KdbCuratedQuery("broken", "alpha", "r",
                        "tables/mistakes/missing", List.of(), List.of(), false));
        List<String> problems = BuildEmbeddingDbCommand.kdbInputProblems(corpus, curated);
        assertTrue(problems.stream().anyMatch(p -> p.contains("tables/mistakes/missing")),
                "the structural problem must surface: " + problems);
    }

    @Test
    void warningFindingsStayNonFatal() {
        // A warning-only load result with a valid curated record passes:
        // only error-severity findings gate the run.
        KdbLoadResult corpus = result(
                List.of(new KdbFinding(KdbFindingCode.EMPTY_CORPUS, null, "warning only")),
                entry());
        List<String> problems = BuildEmbeddingDbCommand.kdbInputProblems(corpus, List.of(curatedQuery()));
        assertTrue(problems.isEmpty(), "valid inputs must pass, got: " + problems);
    }

    private static KdbLoadResult result(List<KdbFinding> findings, KdbEntry... entries) {
        return new KdbLoadResult(List.of(entries), findings);
    }

    private static KdbEntry entry() {
        return new KdbEntry("tables/mistakes/a", UUID.randomUUID(),
                KdbEntryKind.MISTAKE, KdbDomain.TABLES, "Alpha mistake", new LinkedHashMap<>(),
                "body", List.of(), null, null, List.of(), new LinkedHashMap<>());
    }

    private static KdbCuratedQueries.KdbCuratedQuery curatedQuery() {
        return new KdbCuratedQueries.KdbCuratedQuery("exact-lookup", "alpha", "r",
                "tables/mistakes/a", List.of(), List.of(), false);
    }
}
