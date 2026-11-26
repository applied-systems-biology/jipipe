package org.hkijena.jipipe.api.acp;

import com.agentclientprotocol.sdk.spec.AcpSchema;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The regression gate for the app-only debug-agent hang: drives the REAL SDK
 * client chain (AcpTransportFactory + AcpConnection.start) against the real
 * debug agent subprocess, then sends a prompt.
 */
class AcpDebugAgentSdkChainTest {

    @Test
    void realAgentOpensAndAnswersPrompt(@TempDir Path tempUserDir) throws Exception {
        AcpLaunchConfig config = possiblyWrappedLaunchConfig(tempUserDir);
        AcpConnection connection = new AcpConnection("acp:debug-agent", AcpTransportFactory.create(config));
        long start = System.currentTimeMillis();
        connection.start();
        System.out.println("SDK-CHAIN: start() took " + (System.currentTimeMillis() - start) + " ms, state="
                + connection.getState() + ", error=" + connection.getLastError());
        assertEquals(AcpConnection.State.READY, connection.getState(), "connection must reach READY");

        AcpSessionManager manager = new AcpSessionManager(new AcpConnectionManager(),
                id -> config, id -> tempUserDir, List::of);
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

        // The agent's slash commands arrive through the protocol's
        // available_commands_update (the chat's commands popup reads them
        // from the handle - NOT from a hardcoded per-agent map). The update
        // is asynchronous: it can land after open() returns, so await it
        // instead of racing it.
        awaitAdvertisedCommands(handle);
        assertFalse(handle.getCommands().isEmpty(), "the agent advertises its slash commands");
        assertTrue(handle.getCommands().stream().anyMatch(c -> "help".equals(c.name())),
                "the command names arrive without the leading slash: " + handle.getCommands());
        assertTrue(handle.getCommands().stream().allMatch(c -> c.description() != null),
                "every advertised command carries a description");

        // A mode switch round-trip through the REAL SDK
        handle.setMode("plan");
        assertEquals("plan", handle.getModes().currentModeId(), "set_mode updates the local state");

        // An attached file travels as a protocol-native resource_link block
        // (not a text preamble); the debug agent acknowledges it. The sink
        // is registered BEFORE the turn so the answer is captured.
        Path attached = Path.of(tempUserDir.toString(), "attached-data.csv");
        java.nio.file.Files.writeString(attached, "col\n1\n");
        List<AcpSchema.ContentBlock> submissionBlocks = AcpPromptComposer.toBlocks("Analyze this",
                List.of(AcpAttachment.file(attached)));
        assertTrue(submissionBlocks.stream().anyMatch(b -> b instanceof AcpSchema.ResourceLink),
                "the file attachment becomes a resource_link block");
        StringBuilder attachmentAnswer = new StringBuilder();
        manager.onUpdate(entry -> attachmentAnswer.append(entry.type()).append(":").append(entry.text()));
        handle.sendPrompt(new AcpPromptSubmission(submissionBlocks,
                AcpPromptComposer.transcriptText("Analyze this", List.of(AcpAttachment.file(attached)))));
        assertTrue(attachmentAnswer.toString().contains("[resource: attached-data.csv"),
                "the agent acknowledges the resource link: " + attachmentAnswer);
        manager.onUpdate(entry -> {
        });

        // A prompt turn with /help
        StringBuilder received = new StringBuilder();
        manager.onUpdate(entry -> received.append(entry.type()).append(":").append(entry.text()));
        handle.sendPrompt("/help");
        System.out.println("SDK-CHAIN: prompt turn done, received=" + received);
        assertTrue(received.toString().contains("Available commands"), "the /help answer must arrive");
        handle.close();
        connection.close();
    }

    /**
     * Bounded await for the agent's asynchronous available_commands_update:
     * the advertisement can land after open() returns (it raced the
     * assertion here once). Polls every 50 ms up to 5 seconds; a
     * still-empty command list fails with the reason named. The assertions
     * after the await are unchanged - only the wait is new.
     */
    private static void awaitAdvertisedCommands(AcpSessionManager.AcpSession handle) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 5_000;
        while (handle.getCommands().isEmpty() && System.currentTimeMillis() < deadline) {
            Thread.sleep(50);
        }
        assertFalse(handle.getCommands().isEmpty(),
                "the agent's available_commands_update did not arrive within 5 seconds");
    }

    /**
     * The launch config, routed through the tee wrapper when debugging:
     * {@code sdkChain.wrap=true} (system property) or {@code
     * JIPIPE_SDK_CHAIN_WRAP=true} (environment; reaches surefire forks
     * reliably). The wrapper receives the original command and its arguments
     * and tees both wire directions under {@code /tmp/agent-wire}.
     */
    private static AcpLaunchConfig possiblyWrappedLaunchConfig(Path tempUserDir) throws IOException {
        AcpLaunchConfig config = AcpDebugAgent.launchConfig(tempUserDir);
        boolean wrap = Boolean.getBoolean("sdkChain.wrap")
                || Boolean.parseBoolean(System.getenv("JIPIPE_SDK_CHAIN_WRAP"));
        if (wrap) {
            config.setCommand("/bin/bash");
            config.setArgs(java.util.List.of("/tmp/agent-wrapper.sh",
                    AcpDebugAgent.launchConfig(tempUserDir).getCommand(),
                    config.getArgs().get(0)));
        }
        return config;
    }

    /**
     * The permission round-trip gate: the client's {@code session/request_permission}
     * answer must reach the agent as the selected option (the debug agent's
     * flows read the NESTED outcome object; a flat read made every answer
     * look like a cancellation). Drives the real SDK chain with a headless
     * presenter that always selects option B.
     */
    @Test
    void permissionAnswerReachesAgentAsSelection(@TempDir Path tempUserDir) throws Exception {
        AcpLaunchConfig config = possiblyWrappedLaunchConfig(tempUserDir);
        AcpConnectionManager connectionManager = new AcpConnectionManager();
        AcpSessionManager manager = new AcpSessionManager(connectionManager, id -> config, id -> tempUserDir, List::of);
        // The headless presenter: select the second option of every ask (the
        // bridge wraps this into the SDK's synchronous handler).
        connectionManager.setPermissionPresenter(new AcpPermissionPresenter() {
            @Override
            public void askPermission(String sessionId, AcpSchema.ToolCallUpdate toolCall,
                                      List<AcpSchema.PermissionOption> options,
                                      java.util.Map<String, Object> meta,
                                      java.util.function.Consumer<AcpSchema.RequestPermissionResponse> answer) {
                answer.accept(AcpPermissionBridge.selected("opt-b"));
            }

            @Override
            public void cancelAll(String sessionId) {
            }
        });

        AcpSessionRecord record = AcpSessionRecord.create("probe-permission", "New session", config.getId(),
                tempUserDir.toString());
        AcpSessionManager.AcpSession handle = manager.open(record);
        assertNotNull(handle);

        StringBuilder received = new StringBuilder();
        manager.onUpdate(entry -> received.append(entry.type()).append(":").append(entry.text()));

        handle.sendPrompt("/choice");
        assertTrue(received.toString().contains("You selected: opt-b"),
                "the choice answer must arrive as the selection: " + received);

        received.setLength(0);
        handle.sendPrompt("/permission");
        assertTrue(received.toString().contains("Permission ended: selected (opt-b)"),
                "the permission answer must arrive as the selection: " + received);

        handle.close();
    }
}
