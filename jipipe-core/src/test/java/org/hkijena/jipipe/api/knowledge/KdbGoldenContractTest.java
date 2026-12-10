package org.hkijena.jipipe.api.knowledge;

import org.junit.jupiter.api.Test;
import java.util.*;
import java.util.UUID;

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

    /**
     * The curated binary leg at the lane cap (ruling R1, 2026-12-10): the
     * contract is membership in the full returned list at the lanes' own cap
     * ({@code KnowledgeService.LANE_TOP_K}), not in the snapshot display
     * window, so a target ranked between the snapshot limit and the lane cap
     * passes a binary check.
     */
    @Test
    void curatedBinaryFindabilityHolds() {
        List<KdbCuratedQueries.KdbCuratedQuery> curated = KdbCuratedQueries.loadResource(
                "/org/hkijena/jipipe/ai/kdb/curated-queries.json");
        KnowledgeService service = service();
        KdbRetrievalArtifactGenerator.printObservations(curated, service, System.out);
        List<String> violations = KdbRetrievalArtifactGenerator.binaryViolationsAtLaneCap(curated, service);
        assertTrue(violations.isEmpty(), String.join("\n", violations));
    }

    /**
     * The machinery leg of the golden contract (ruling 2026-12-10): every
     * version-visible entry must be yieldable by its exact title within the
     * full returned set at the lanes' own cap ({@code
     * KnowledgeService.LANE_TOP_K}). Membership in that set is the contract:
     * an entry that is not yielded at all signals an indexing or registration
     * regression. The rank inside the set is best effort and deliberately not
     * gated here; the curated observation report covers ranking quality.
     * <p>
     * Version-hidden entries are excluded with the same predicate the service
     * applies in its re-rank ({@code KnowledgeService.isVersionDropped}, by
     * construction the same method call): an entry the search never returns
     * cannot be expected from a search.
     */
    @Test
    void everyEntryIsFoundByItsExactTitle() {
        KnowledgeService service = service();
        List<String> failures = new ArrayList<>();
        int checked = 0;
        for (KdbEntry entry : entries()) {
            if (KnowledgeService.isVersionDropped(entry)) {
                continue;
            }
            ++checked;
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
        // Guard against a vacuous pass: the version-visibility filter must
        // not silently exclude the whole corpus.
        assertTrue(checked > 0, "the exact-title leg checked no entries");
    }

    /**
     * The version visibility predicate both gates share: an entry is hidden
     * when a version qualifier excludes the pinned corpus version, with
     * inclusive boundaries at the corpus version itself and a fail-open
     * stance for unparsable qualifiers.
     */
    @Test
    void versionVisibilityPredicateExcludesOnlyEntriesOutsideTheCorpusVersion() {
        assertFalse(KnowledgeService.isVersionDropped(entry(null, null)),
                "an unqualified entry is visible");
        assertFalse(KnowledgeService.isVersionDropped(entry("6.0.0", null)),
                "an entry in force since the corpus version is visible (inclusive boundary)");
        assertFalse(KnowledgeService.isVersionDropped(entry(null, "6.0.0")),
                "an entry expiring at the corpus version is visible (inclusive boundary)");
        assertFalse(KnowledgeService.isVersionDropped(entry("not-a-version", null)),
                "an unparsable qualifier fails open and stays visible");
        assertTrue(KnowledgeService.isVersionDropped(entry(null, "5.0.0")),
                "an entry expired below the corpus version is hidden");
        assertTrue(KnowledgeService.isVersionDropped(entry("6.1.0", null)),
                "an entry not yet in force above the corpus version is hidden");
    }

    /**
     * A synthetic mistake entry with the given version qualifiers, for
     * isolating the visibility predicate.
     */
    private static KdbEntry entry(String sinceVersion, String untilVersion) {
        return new KdbEntry("tables/mistakes/x", UUID.randomUUID(),
                KdbEntryKind.MISTAKE, KdbDomain.TABLES, "Version entry", new LinkedHashMap<>(),
                "body", List.of(), sinceVersion, untilVersion, List.of(), new LinkedHashMap<>());
    }
}
