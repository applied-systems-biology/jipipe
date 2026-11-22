package org.hkijena.jipipe.api.acp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class AcpDebugAgentTest {

    private static final long TIMEOUT_SECONDS = 30;

    @Test
    void launchConfigSpawnsThisJvmWithAgentMain(@TempDir Path userDir) throws Exception {
        AcpLaunchConfig config = AcpDebugAgent.launchConfig(userDir);
        String javaExecutable = System.getProperty("java.home") + java.io.File.separator
                + "bin" + java.io.File.separator + "java";
        assertEquals(javaExecutable, config.getCommand());
        assertEquals(1, config.getArgs().size());
        assertTrue(config.getArgs().get(0).startsWith("@"), "the args are one @argfile token");
        Path argFile = Path.of(config.getArgs().get(0).substring(1));
        assertTrue(Files.isRegularFile(argFile));
        String content = Files.readString(argFile);
        assertTrue(content.contains("AcpDebugAgentProcess"), "the argfile names the agent main class");
        assertEquals(userDir.toString(), config.getEnv().get("JIPIPE_USER_DIR"));
    }

    /**
     * The wire driver: spawns the agent as a real subprocess and speaks minimal
     * ACP over stdio (the same transport the production client uses).
     */
    @Test
    void debugAgentAnswersInitializeNewSessionAndPrompt(@TempDir Path userDir) throws Exception {
        AcpLaunchConfig config = AcpDebugAgent.launchConfig(userDir);
        List<String> command = new ArrayList<>();
        command.add(config.getCommand());
        command.addAll(config.getArgs());

        Process process = new ProcessBuilder(command)
                .redirectError(ProcessBuilder.Redirect.INHERIT)
                .start();
        ObjectMapper mapper = new ObjectMapper();
        BlockingQueue<String> lines = new LinkedBlockingQueue<>();
        Thread reader = new Thread(() -> {
            try (BufferedReader in = new BufferedReader(new InputStreamReader(process.getInputStream()))) {
                String line;
                while ((line = in.readLine()) != null) {
                    lines.put(line);
                }
            } catch (IOException | InterruptedException ignored) {
                // The process was destroyed; the queue drains no further.
            }
        }, "debug-agent-reader");
        reader.setDaemon(true);
        reader.start();
        try {
            BufferedWriter out = new BufferedWriter(new OutputStreamWriter(process.getOutputStream()));

            out.write("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{\"protocolVersion\":1}}");
            out.newLine();
            out.flush();
            JsonNode init = nextResult(lines, 1);
            assertTrue(init.path("agentCapabilities").path("loadSession").asBoolean(false),
                    "the agent advertises loadSession");

            out.write("{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"session/new\",\"params\":{\"cwd\":\""
                    + userDir + "\"}}");
            out.newLine();
            out.flush();
            JsonNode newSession = nextResult(lines, 2);
            String sessionId = newSession.path("sessionId").asText("");
            assertFalse(sessionId.isBlank(), "the agent assigns a session id");
            assertEquals("chat", newSession.path("modes").path("currentModeId").asText(""));
            assertEquals("model", newSession.path("configOptions").get(0).path("category").asText());

            out.write("{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"session/prompt\",\"params\":{\"sessionId\":\""
                    + sessionId + "\",\"prompt\":[{\"type\":\"text\",\"text\":\"hello\"}]}}");
            out.newLine();
            out.flush();
            List<JsonNode> updates = new ArrayList<>();
            JsonNode promptResult = nextResultDrainingUpdates(lines, 3, updates);
            assertEquals("end_turn", promptResult.path("stopReason").asText(""));
            assertTrue(updates.stream().anyMatch(u ->
                            "agent_message_chunk".equals(u.path("sessionUpdate").asText())),
                    "the default turn streams agent message chunks");
            assertTrue(updates.stream().anyMatch(u ->
                            u.path("sessionUpdate").asText().equals("agent_message_chunk")
                                    && u.path("content").path("text").asText().contains("Mode: chat")),
                    "the greeting names the current mode and model");
        } finally {
            process.destroy();
            assertTrue(process.waitFor(10, TimeUnit.SECONDS), "the agent process exits");
        }
    }

    private static JsonNode nextResult(BlockingQueue<String> lines, int id) throws InterruptedException, IOException {
        ObjectMapper mapper = new ObjectMapper();
        long deadline = System.currentTimeMillis() + TimeUnit.SECONDS.toMillis(TIMEOUT_SECONDS);
        while (System.currentTimeMillis() < deadline) {
            String line = lines.poll(1, TimeUnit.SECONDS);
            if (line == null) {
                continue;
            }
            JsonNode node = mapper.readTree(line);
            if (node.path("id").asInt(-1) == id && node.has("result")) {
                return node.get("result");
            }
            assertFalse(node.has("error"), "agent answered an error: " + line);
        }
        throw new AssertionError("timed out waiting for the result of request " + id);
    }

    private static JsonNode nextResultDrainingUpdates(BlockingQueue<String> lines, int id, List<JsonNode> updates)
            throws InterruptedException, IOException {
        ObjectMapper mapper = new ObjectMapper();
        long deadline = System.currentTimeMillis() + TimeUnit.SECONDS.toMillis(TIMEOUT_SECONDS);
        while (System.currentTimeMillis() < deadline) {
            String line = lines.poll(1, TimeUnit.SECONDS);
            if (line == null) {
                continue;
            }
            JsonNode node = mapper.readTree(line);
            if (node.path("id").asInt(-1) == id && node.has("result")) {
                return node.get("result");
            }
            if (node.has("method") && node.path("method").asText().equals("session/update")) {
                updates.add(node.path("params").path("update"));
            }
            assertFalse(node.has("error"), "agent answered an error: " + line);
        }
        throw new AssertionError("timed out waiting for the result of request " + id);
    }
}
