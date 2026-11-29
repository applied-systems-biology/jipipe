package org.hkijena.jipipe.desktop.commons.components.ai.statusbar;

import org.hkijena.jipipe.api.acp.AcpSessionActivity;
import org.hkijena.jipipe.api.acp.AcpSessionActivityState;
import org.hkijena.jipipe.api.microservice.MicroserviceState;
import org.hkijena.jipipe.desktop.app.automation.JIPipeDesktopMCPIntegration;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests for the AI status graph's latest-status-line selector. Headless:
 * the selector is static and Swing-free, so no component construction
 * (the painting itself is eyeball-verified in the app).
 */
class JIPipeDesktopAIStatusGraphTest {

    @Test
    void emptyCandidatesYieldIdle() {
        assertEquals("AI idle", JIPipeDesktopAIStatusGraph.latestStatusLine(List.of()));
    }

    @Test
    void inProgressBeatsFinishedRegardlessOfRecency() {
        // A finished candidate newer than an in-progress one must lose.
        JIPipeDesktopAIStatusGraph.StatusCandidate finishedNewer =
                new JIPipeDesktopAIStatusGraph.StatusCandidate(false, 9000, "ACP Claude: idle");
        JIPipeDesktopAIStatusGraph.StatusCandidate inProgressOlder =
                new JIPipeDesktopAIStatusGraph.StatusCandidate(true, 1000, "AI: T");
        assertEquals("AI: T", JIPipeDesktopAIStatusGraph.latestStatusLine(
                List.of(finishedNewer, inProgressOlder)));
    }

    @Test
    void latestInProgressWins() {
        // Two in-progress candidates: the larger recency timestamp wins.
        JIPipeDesktopAIStatusGraph.StatusCandidate older =
                new JIPipeDesktopAIStatusGraph.StatusCandidate(true, 1000, "AI: T");
        JIPipeDesktopAIStatusGraph.StatusCandidate newer =
                new JIPipeDesktopAIStatusGraph.StatusCandidate(true, 5000, "ACP Codex: working");
        assertEquals("ACP Codex: working", JIPipeDesktopAIStatusGraph.latestStatusLine(
                List.of(older, newer)));
    }

    @Test
    void latestFinishedWinsWhenNothingIsInProgress() {
        // Two finished candidates: the larger recency timestamp wins.
        JIPipeDesktopAIStatusGraph.StatusCandidate older =
                new JIPipeDesktopAIStatusGraph.StatusCandidate(false, 1000, "AI: R");
        JIPipeDesktopAIStatusGraph.StatusCandidate newer =
                new JIPipeDesktopAIStatusGraph.StatusCandidate(false, 5000, "ACP Claude: idle");
        assertEquals("ACP Claude: idle", JIPipeDesktopAIStatusGraph.latestStatusLine(
                List.of(older, newer)));
    }

    @Test
    void idleAcpSessionRendersIdleAndLosesToInProgress() {
        AcpSessionActivity idleActivity =
                new AcpSessionActivity("rec-1", "Claude", AcpSessionActivityState.IDLE, null, 1000);

        // An open-but-quiet session says idle, never working.
        assertEquals("ACP Claude: idle", JIPipeDesktopAIStatusGraph.acpText(idleActivity));

        // A candidate list with only the IDLE entry (a finished candidate)
        // yields the idle wording as the line.
        JIPipeDesktopAIStatusGraph.StatusCandidate idleCandidate =
                new JIPipeDesktopAIStatusGraph.StatusCandidate(false, idleActivity.lastActivityMs(),
                        JIPipeDesktopAIStatusGraph.acpText(idleActivity));
        assertEquals("ACP Claude: idle", JIPipeDesktopAIStatusGraph.latestStatusLine(
                List.of(idleCandidate)));

        // The same IDLE candidate loses to any in-progress candidate.
        JIPipeDesktopAIStatusGraph.StatusCandidate inProgress =
                new JIPipeDesktopAIStatusGraph.StatusCandidate(true, 2000, "AI: R");
        assertEquals("AI: R", JIPipeDesktopAIStatusGraph.latestStatusLine(
                List.of(idleCandidate, inProgress)));
    }

    // ==================== Badge assembly (shown + active per feature) ====================

    /**
     * Pins the bug case of the index-derived active flag: with the MCP chip
     * omitted (layer Off) and an ACP session working, the ACP chip is the
     * SECOND chip in the row but must carry its OWN active flag (active),
     * not the MCP flag. The LLM chip is absent (embedding model stopped).
     */
    @Test
    void mcpOffWithWorkingAcpSessionMakesAcpChipActive() {
        AcpSessionActivity working =
                new AcpSessionActivity("rec-1", "Claude", AcpSessionActivityState.WORKING, null, 1000);

        List<JIPipeDesktopAIStatusGraph.BadgeChip> chips = JIPipeDesktopAIStatusGraph.assembleBadges(
                MicroserviceState.Stopped,
                JIPipeDesktopMCPIntegration.LayerState.Off,
                true,
                false,
                false,
                List.of(working));

        // The row holds only LLM-absent + ACP: the ACP chip is second in the
        // row, and its active flag must be its own feature's (true).
        assertEquals(List.of("ACP"), chips.stream().map(JIPipeDesktopAIStatusGraph.BadgeChip::label).toList());
        assertTrue(chips.get(0).active(), "the ACP chip is active while a session works (not the MCP flag)");
    }

    /**
     * Pins the LLM-omitted index shift: the embedding model is stopped (the
     * LLM chip is NOT shown) but the LLM phase is still active, the MCP layer
     * is running, and the ACP snapshot is idle. The MCP chip now sits at row
     * index 0. With the old index-derived lookup it would read the LLM flag
     * (true) and wrongly highlight; with the per-feature flag it carries its
     * OWN mcpActive (false) and stays inactive. The idle ACP chip is inactive
     * too.
     */
    @Test
    void llmOmittedMcpChipCarriesOwnFlagNotTheLlmFlag() {
        AcpSessionActivity idle =
                new AcpSessionActivity("rec-1", "Claude", AcpSessionActivityState.IDLE, null, 1000);

        List<JIPipeDesktopAIStatusGraph.BadgeChip> chips = JIPipeDesktopAIStatusGraph.assembleBadges(
                MicroserviceState.Stopped,
                JIPipeDesktopMCPIntegration.LayerState.Running,
                true,
                true,
                false,
                List.of(idle));

        assertEquals(List.of("MCP", "ACP"), chips.stream().map(JIPipeDesktopAIStatusGraph.BadgeChip::label).toList());
        assertFalse(chips.get(0).active(), "the MCP chip at index 0 reads its own flag (mcpActive=false), not the LLM flag");
        assertFalse(chips.get(1).active(), "an idle ACP snapshot keeps the ACP chip inactive");
    }

    /**
     * Pins the full-order, all-available case: every feature shown in the
     * fixed LLM, MCP, ACP order, each with its own feature's active flag.
     */
    @Test
    void allAvailableFeaturesRenderInFixedOrderWithOwnFlags() {
        AcpSessionActivity working =
                new AcpSessionActivity("rec-1", "Claude", AcpSessionActivityState.WORKING, null, 1000);

        List<JIPipeDesktopAIStatusGraph.BadgeChip> chips = JIPipeDesktopAIStatusGraph.assembleBadges(
                MicroserviceState.Ready,
                JIPipeDesktopMCPIntegration.LayerState.Running,
                true,
                true,
                false,
                List.of(working));

        assertEquals(List.of("LLM", "MCP", "ACP"), chips.stream().map(JIPipeDesktopAIStatusGraph.BadgeChip::label).toList());
        assertTrue(chips.get(0).active(), "the LLM chip is active while embedding runs");
        assertFalse(chips.get(1).active(), "the MCP chip is inactive while no tool call runs");
        assertTrue(chips.get(2).active(), "the ACP chip is active while a session works");
    }
}
