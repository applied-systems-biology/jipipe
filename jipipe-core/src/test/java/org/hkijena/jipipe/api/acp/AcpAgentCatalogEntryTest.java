package org.hkijena.jipipe.api.acp;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pins the {@link AcpAgentCatalogEntry#matchesSearchQuery(String)} contract:
 * a blank (null, empty, or whitespace-only) query matches every entry,
 * otherwise the query must occur case-insensitively in the entry's name
 * (falling back to the id when the name is null) or in its id. Plain JUnit:
 * no Swing, no registry.
 */
class AcpAgentCatalogEntryTest {

    private static AcpAgentCatalogEntry entry(String id, String name) {
        return new AcpAgentCatalogEntry(id, name, "1.0", null, null, null, Map.of());
    }

    @Test
    void matchesSearchQueryIgnoresBlankQueries() {
        AcpAgentCatalogEntry agent = entry("some-agent", "Some Agent");
        assertTrue(agent.matchesSearchQuery(null));
        assertTrue(agent.matchesSearchQuery(""));
        assertTrue(agent.matchesSearchQuery("   "));
    }

    @Test
    void matchesSearchQueryMatchesNameAndId() {
        AcpAgentCatalogEntry agent = entry("claude-code-acp", "Claude Code");
        assertTrue(agent.matchesSearchQuery("claude"), "name match must be case-insensitive");
        assertTrue(agent.matchesSearchQuery("CODE"), "name match must be case-insensitive");
        assertTrue(agent.matchesSearchQuery("AcP"), "id match must be case-insensitive");
        assertTrue(agent.matchesSearchQuery("  code  "), "the query is stripped before matching");
        assertFalse(agent.matchesSearchQuery("gemini"));

        // No name: the id takes over as the searchable name.
        AcpAgentCatalogEntry unnamed = entry("codex-acp", null);
        assertTrue(unnamed.matchesSearchQuery("codex"));
        assertFalse(unnamed.matchesSearchQuery("claude"));
    }
}
