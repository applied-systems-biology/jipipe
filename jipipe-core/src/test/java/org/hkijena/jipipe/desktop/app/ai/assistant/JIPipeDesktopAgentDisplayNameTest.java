package org.hkijena.jipipe.desktop.app.ai.assistant;

import org.hkijena.jipipe.api.acp.AcpAgentCatalog;
import org.hkijena.jipipe.api.acp.AcpDebugAgent;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class JIPipeDesktopAgentDisplayNameTest {

    private static final String JSON = """
        {"agents":[{"id":"gemini-cli","name":"Gemini CLI","version":"1.0"}]}
        """;

    @Test
    void debugAgentMapsToItsDisplayName() {
        assertEquals(AcpDebugAgent.AGENT_NAME,
                JIPipeDesktopAcpSessionListPanel.agentDisplayName(List.of(), AcpDebugAgent.LAUNCH_CONFIG_ID));
    }

    @Test
    void catalogEntryNameWins() {
        assertEquals("Gemini CLI",
                JIPipeDesktopAcpSessionListPanel.agentDisplayName(
                        AcpAgentCatalog.parse(JSON), "acp:agent:gemini-cli"));
    }

    @Test
    void missingEntryFallsBackToStrippedId() {
        assertEquals("unknown-agent",
                JIPipeDesktopAcpSessionListPanel.agentDisplayName(
                        AcpAgentCatalog.parse(JSON), "acp:agent:unknown-agent"));
    }

    @Test
    void nonPrefixedIdPassesThroughUnchanged() {
        assertEquals("some-config",
                JIPipeDesktopAcpSessionListPanel.agentDisplayName(List.of(), "some-config"));
    }

    @Test
    void neverReturnsNull() {
        assertNotNull(JIPipeDesktopAcpSessionListPanel.agentDisplayName(List.of(), null));
        assertNotNull(JIPipeDesktopAcpSessionListPanel.agentDisplayName(null, "acp:agent:x"));
    }
}
