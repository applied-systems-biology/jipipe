package org.hkijena.jipipe.api.acp;

import com.agentclientprotocol.sdk.spec.AcpSchema;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The regression gate for the app-only debug-agent hang: drives the REAL SDK
 * client chain (AcpTransportFactory + AcpConnection.start) against the real
 * debug agent subprocess, then sends a prompt.
 */
class AcpDebugAgentSdkChainTest {

    @Test
    void realAgentOpensAndAnswersPrompt(@TempDir Path tempUserDir) throws Exception {
        AcpLaunchConfig config = AcpDebugAgent.launchConfig(tempUserDir);
        if (Boolean.getBoolean("sdkChain.wrap")) {
            // Route the child through a tee wrapper so the wire is visible.
            String argFile = config.getArgs().get(0);
            config.setCommand("/bin/bash");
            config.setArgs(java.util.List.of("/tmp/agent-wrapper.sh", argFile));
        }
        AcpConnection connection = new AcpConnection("acp:debug-agent", AcpTransportFactory.create(config));
        long start = System.currentTimeMillis();
        connection.start();
        System.out.println("SDK-CHAIN: start() took " + (System.currentTimeMillis() - start) + " ms, state="
                + connection.getState() + ", error=" + connection.getLastError());
        assertEquals(AcpConnection.State.READY, connection.getState(), "connection must reach READY");

        AcpSessionManager manager = new AcpSessionManager(new AcpConnectionManager(),
                id -> config, id -> tempUserDir);
        // Open through the manager (the app's path)
        AcpSessionRecord record = AcpSessionRecord.create("probe-1", "New session", config.getId(),
                tempUserDir.toString());
        long openStart = System.currentTimeMillis();
        AcpSessionManager.AcpSession handle = manager.open(record);
        System.out.println("SDK-CHAIN: open() took " + (System.currentTimeMillis() - openStart) + " ms");
        assertNotNull(handle);

        // The controls contract: the session's advertised modes and model
        // option must survive the REAL SDK's parsing - these feed the chat's
        // mode and model switches (a parse failure silently hid the model
        // switch).
        assertNotNull(handle.getModes(), "the session advertises modes");
        assertEquals("build", handle.getModes().currentModeId(), "the default mode follows the Build/Plan convention");
        AcpSchema.SessionConfigOption modelOption = AcpSessionManager.modelOptionOf(handle.getConfigOptions());
        assertTrue(modelOption instanceof AcpSchema.SessionConfigSelect,
                "the model config option parses as a select: " + handle.getConfigOptions());
        assertEquals("mock-small", ((AcpSchema.SessionConfigSelect) modelOption).currentValue(),
                "the model select carries the current value");

        // A mode switch round-trip through the REAL SDK
        handle.setMode("plan");
        assertEquals("plan", handle.getModes().currentModeId(), "set_mode updates the local state");

        // A prompt turn with /help
        StringBuilder received = new StringBuilder();
        manager.onUpdate(entry -> received.append(entry.type()).append(":").append(entry.text()));
        handle.sendPrompt("/help");
        System.out.println("SDK-CHAIN: prompt turn done, received=" + received);
        assertTrue(received.toString().contains("Available commands"), "the /help answer must arrive");
        handle.close();
        connection.close();
    }
}
