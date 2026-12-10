package org.hkijena.jipipe.api.knowledge;

import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * The golden contract (design 2026-12-10): binary findability only. For an
 * entity with a name, a check fails only when the exact name or exact id does
 * not yield that entity within the result set. Everything else is a
 * best-effort observation: evaluated and printed, never failing.
 */
class KdbGoldenContractTest {

    private static List<KdbEntry> entries() {
        return new KdbEntryLoader().loadAll(KnowledgeService.packagedCorpusRoot()).getEntries();
    }

    private static KnowledgeService service() {
        return KdbRetrievalArtifactGenerator.buildTwoLaneService(entries());
    }

    @Test
    void curatedBinaryFindabilityHolds() {
        List<KdbCuratedQueries.KdbCuratedQuery> curated = KdbCuratedQueries.loadResource(
                "/org/hkijena/jipipe/ai/kdb/curated-queries.json");
        KnowledgeService service = service();
        KdbRetrievalArtifactGenerator.printObservations(curated, service, System.out);
        List<String> violations = KdbRetrievalArtifactGenerator.binaryViolations(curated, service);
        assertTrue(violations.isEmpty(), String.join("\n", violations));
    }

    /**
     * The machinery leg of the golden contract (ruling 2026-12-10): every
     * entry must be yieldable by its exact title within the full returned
     * set at the lanes' own cap ({@code KnowledgeService.LANE_TOP_K}).
     * Membership in that set is the contract: an entry that is not yielded
     * at all signals an indexing or registration regression. The rank
     * inside the set is best effort and deliberately not gated here; the
     * curated observation report covers ranking quality.
     */
    @Test
    void everyEntryIsFoundByItsExactTitle() {
        KnowledgeService service = service();
        List<String> failures = new ArrayList<>();
        for (KdbEntry entry : entries()) {
            List<KnowledgeResult> results = service.searchKnowledge(
                    entry.getTitle(), null, null, KnowledgeService.LANE_TOP_K);
            boolean found = results.stream().anyMatch(r -> r.entryKey().equals(entry.getEntryKey()));
            if (!found) {
                failures.add(entry.getEntryKey() + " (title \"" + entry.getTitle()
                        + "\") not yielded by its exact title within the result set at the lane cap ("
                        + KnowledgeService.LANE_TOP_K + "); got: "
                        + results.stream().map(KnowledgeResult::entryKey).toList());
            }
        }
        assertTrue(failures.isEmpty(), String.join("\n", failures));
    }
}
