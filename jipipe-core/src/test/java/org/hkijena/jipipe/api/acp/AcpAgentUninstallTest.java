package org.hkijena.jipipe.api.acp;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class AcpAgentUninstallTest {

    @Test
    void uninstallSyncDeletesOnlyThatAgent(@TempDir Path tempUserDir) throws Exception {
        AcpAgentRuntime runtime = new AcpAgentRuntime(tempUserDir, () -> tempUserDir);
        Path agentA = tempUserDir.resolve("ai/acp-agents/agent-a/1.0/extracted/bin");
        Files.createDirectories(agentA);
        Files.writeString(agentA.resolve("agent"), "binary");
        Path agentB = tempUserDir.resolve("ai/acp-agents/agent-b/1.0");
        Files.createDirectories(agentB);
        Files.writeString(agentB.resolve("x"), "other agent");

        assertTrue(runtime.uninstallSync("agent-a"), "the first uninstall deletes the agent tree");
        assertFalse(Files.exists(tempUserDir.resolve("ai/acp-agents/agent-a")),
                "agent-a's tree is gone");
        assertTrue(Files.isRegularFile(tempUserDir.resolve("ai/acp-agents/agent-b/1.0/x")),
                "agent-b's tree is intact");
        assertFalse(runtime.uninstallSync("agent-a"), "a second uninstall has nothing to delete");
    }

    @Test
    void uninstallSyncRefusesPathEscapes(@TempDir Path tempUserDir) throws Exception {
        AcpAgentRuntime runtime = new AcpAgentRuntime(tempUserDir, () -> tempUserDir);
        Files.createDirectories(tempUserDir.resolve("ai/acp-agents"));
        // A registry id with a path separator must not delete outside the
        // install root (it simply matches nothing).
        assertFalse(runtime.uninstallSync("../../"));
        assertTrue(Files.isDirectory(tempUserDir.resolve("ai/acp-agents")));
    }
}
