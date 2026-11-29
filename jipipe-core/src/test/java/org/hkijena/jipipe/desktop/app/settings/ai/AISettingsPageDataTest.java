package org.hkijena.jipipe.desktop.app.settings.ai;

import org.hkijena.jipipe.JIPipe;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AISettingsPageDataTest {
    @Test
    void capabilityGraphIsRegistered() {
        JIPipe.ensureInstance();
        // The AI settings page's install dialog renders the capability
        // registry's requirement plan, so the graph the plan walks must be
        // registered. Asserted as presence plus dependency edges (plugin-
        // aware: extra registrations are legitimate, and a machine's locally
        // installed artifacts or enabled settings change the PLAN, not the
        // graph; the install-order contract is pinned hermetically by
        // JIPipeCapabilityRequirementPlanTest).
        var capabilities = JIPipe.getCapabilities();
        assertTrue(capabilities.find("ai:embedding").isPresent());
        assertTrue(capabilities.find("ai:mcp").isPresent());
        assertTrue(capabilities.find("ai:acp-client").isPresent());
        assertEquals(List.of(), capabilities.find("ai:embedding").orElseThrow().getRequires());
        assertEquals(List.of("ai:embedding"), capabilities.find("ai:mcp").orElseThrow().getRequires());
        assertEquals(List.of("ai:mcp"), capabilities.find("ai:acp-client").orElseThrow().getRequires());
    }
}
