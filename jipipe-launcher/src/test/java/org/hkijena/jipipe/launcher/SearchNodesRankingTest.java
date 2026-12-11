package org.hkijena.jipipe.launcher;

import com.fasterxml.jackson.databind.JsonNode;
import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.api.automation.JIPipeAutomationAPI;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Full-registry gate for the MCP {@code search_nodes} operation: it must run
 * the same calibrated node search the node browser UI runs, not a plain
 * substring scan. The field repro (session of 2026-11-27) had an agent whose
 * "merge tables" query found nothing and whose "threshold" query never
 * surfaced "Auto threshold 2D (8-bit)" because the unranked scan served an
 * arbitrary registry-order page of 20.
 * <p>
 * <b>Scope: the entire node registry.</b> Like
 * {@code TaxonomyFullValidationTest}, this test lives in <b>jipipe-launcher</b>,
 * the only module that aggregates all {@code jipipe-plugin-*} modules plus
 * {@code jipipe-core} on its classpath; the calibrated search and the fallback
 * guards are exercised over the live catalog.
 */
class SearchNodesRankingTest {

    @BeforeAll
    static void init() {
        JIPipe.ensureInstance();
    }

    /** @return the 0-based rank of the first result with the given id, or 1000 */
    private static int rankOf(JsonNode results, String id) {
        for (int i = 0; i < results.size(); i++) {
            if (id.equals(results.get(i).get("id").asText())) {
                return i;
            }
        }
        return 1000;
    }

    @Test
    void fuzzyQueryFindsTheMergeNode() {
        // The field repro: the plain substring scan returned NOTHING for
        // "merge tables" (a space-separated phrase is not a substring of
        // "Merge table rows"). The calibrated search's token/fuzzy matching
        // must find it.
        JsonNode result = JIPipeAutomationAPI.searchNodes(null, "merge tables", 200);
        JsonNode results = result.get("results");
        assertFalse(results.isEmpty(), "'merge tables' must find results (the field repro found none)");
        assertNotEquals(1000, rankOf(results, "table-merge-tables"),
                "'Merge table rows' must be among the results; results: " + results);
    }

    @Test
    void returnedIdsAreConsumableByAddNode() {
        JsonNode result = JIPipeAutomationAPI.searchNodes(null, "auto threshold", 200);
        JsonNode results = result.get("results");
        assertFalse(results.isEmpty());
        // Every returned id must be a registered node type id (add_node's
        // node-type-id input): alias ids such as create-node-by-info:* must
        // be mapped back to their origin registry id.
        for (int i = 0; i < results.size(); i++) {
            JsonNode entry = results.get(i);
            if (!entry.has("kind")) {
                assertNotNull(JIPipe.getNodes().getInfoById(entry.get("id").asText()),
                        "a result without a kind marker must be a registered node type id: " + entry);
            }
        }
        assertNotEquals(1000, rankOf(results, "ij1-threshold-auto2d"),
                "'Auto threshold 2D (8-bit)' must be among the results (the field repro could not find it)");
    }

    @Test
    void limitIsApplied() {
        JsonNode result = JIPipeAutomationAPI.searchNodes(null, "threshold", 5);
        assertEquals(5, result.get("results").size());
    }

    @Test
    void inpaintQueryFindsTheNativeNodes() {
        // The OpenCV plugin (#1477) is retired and replaced by the native
        // inpainting nodes: the query must return them
        JsonNode result = JIPipeAutomationAPI.searchNodes(null, "inpaint", 200);
        JsonNode results = result.get("results");
        assertFalse(results.isEmpty(), "'inpaint' must find results");
        assertNotEquals(1000, rankOf(results, "ij1-inpaint-telea2d"),
                "the native Telea inpainting node must be among the results; results: " + results);
        assertNotEquals(1000, rankOf(results, "ij1-inpaint-ns2d"),
                "the native Navier-Stokes inpainting node must be among the results; results: " + results);
    }

    @Test
    void retiredOpencvIdsDoNotResurfaceInSearch() {
        // Review Focus guard against an accidental reintroduction of the
        // retired opencv ids (e.g. via stub nodes): with the module removed,
        // search cannot return them anymore. While the retired module is
        // still on this test JVM's classpath (it is removed in #1477), the
        // REAL opencv nodes are registered and search legitimately returns
        // them, so the guard is skipped until then.
        boolean retiredModulePresent;
        try {
            Class.forName("org.hkijena.jipipe.plugins.opencv.OpenCvPlugin");
            retiredModulePresent = true;
        } catch (ClassNotFoundException e) {
            retiredModulePresent = false;
        }
        Assumptions.assumeTrue(!retiredModulePresent,
                "the retired opencv module is still on the test classpath: its real nodes are registered");

        JsonNode result = JIPipeAutomationAPI.searchNodes(null, "inpaint", 200);
        JsonNode results = result.get("results");
        for (int i = 0; i < results.size(); i++) {
            assertFalse(results.get(i).get("id").asText().startsWith("opencv-"),
                    "no retired opencv id may resurface in search: " + results.get(i));
        }
    }
}
