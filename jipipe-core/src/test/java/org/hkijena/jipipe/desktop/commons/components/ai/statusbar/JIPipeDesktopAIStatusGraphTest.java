package org.hkijena.jipipe.desktop.commons.components.ai.statusbar;

import org.hkijena.jipipe.api.acp.AcpSessionActivity;
import org.hkijena.jipipe.api.acp.AcpSessionActivityState;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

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
}
