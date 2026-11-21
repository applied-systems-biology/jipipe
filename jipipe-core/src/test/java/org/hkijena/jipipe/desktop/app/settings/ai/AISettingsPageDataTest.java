package org.hkijena.jipipe.desktop.app.settings.ai;

import org.hkijena.jipipe.JIPipe;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class AISettingsPageDataTest {
    @Test
    void installDialogRowsComeFromTheRequirementPlan() {
        JIPipe.ensureInstance();
        var plan = JIPipe.getCapabilities().planInstall("ai:acp-client");
        // The pinned capability graph is ai:acp-client -> ai:mcp -> ai:embedding, and MCP is
        // settings-gated off in the test environment, so both requirements are missing and
        // installable-order lists them dependency-first. The brief's [ai:embedding] assumed
        // a graph that contradicts the pinned one; the pinned graph wins (controller ruling,
        // Task 9 fix round).
        assertEquals(java.util.List.of("ai:embedding", "ai:mcp"), plan.installOrder());
        // The requested capability gets its own row when missing (phase-1 plan semantics).
        assertTrue(plan.rows().stream().anyMatch(row -> row.capabilityId().equals("ai:acp-client")));
    }
}
