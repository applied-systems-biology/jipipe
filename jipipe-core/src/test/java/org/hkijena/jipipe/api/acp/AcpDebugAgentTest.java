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
        Process process = spawnAgent(userDir);
        BlockingQueue<String> lines = readLines(process);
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
            assertEquals("build", newSession.path("modes").path("currentModeId").asText(""));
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
                                    && u.path("content").path("text").asText().contains("Mode: build")),
                    "the greeting names the current mode and model");
        } finally {
            process.destroy();
            assertTrue(process.waitFor(10, TimeUnit.SECONDS), "the agent process exits");
        }
    }

    /**
     * The SDK regression pin: the SDK sends STRING request ids
     * ({@code "27ae020b-0"}); the agent must echo every id VERBATIM. Collapsing
     * a string id through {@code asInt()} answered {@code id: 0}, which the SDK
     * cannot correlate - every session hung for its full 60 second request
     * timeout (the "debug agent does nothing" defect).
     */
    @Test
    void debugAgentEchoesStringRequestIdsVerbatim(@TempDir Path userDir) throws Exception {
        Process process = spawnAgent(userDir);
        BlockingQueue<String> lines = readLines(process);
        try {
            BufferedWriter out = new BufferedWriter(new OutputStreamWriter(process.getOutputStream()));

            out.write("{\"jsonrpc\":\"2.0\",\"id\":\"sdk-init-1\",\"method\":\"initialize\","
                    + "\"params\":{\"protocolVersion\":1}}");
            out.newLine();
            out.flush();
            JsonNode init = nextStringResult(lines, "sdk-init-1");
            assertTrue(init.path("agentCapabilities").path("loadSession").asBoolean(false),
                    "the agent advertises loadSession");

            out.write("{\"jsonrpc\":\"2.0\",\"id\":\"sdk-new-2\",\"method\":\"session/new\","
                    + "\"params\":{\"cwd\":\"" + userDir + "\"}}");
            out.newLine();
            out.flush();
            JsonNode newSession = nextStringResult(lines, "sdk-new-2");
            String sessionId = newSession.path("sessionId").asText("");

            out.write("{\"jsonrpc\":\"2.0\",\"id\":\"sdk-prompt-3\",\"method\":\"session/prompt\","
                    + "\"params\":{\"sessionId\":\"" + sessionId
                    + "\",\"prompt\":[{\"type\":\"text\",\"text\":\"/help\"}]}}");
            out.newLine();
            out.flush();
            List<JsonNode> updates = new ArrayList<>();
            JsonNode promptResult = nextStringResultDrainingUpdates(lines, "sdk-prompt-3", updates);
            assertEquals("end_turn", promptResult.path("stopReason").asText(""));
            assertTrue(updates.stream().anyMatch(u ->
                            u.path("content").path("text").asText().contains("Available commands")),
                    "the /help answer arrives");
        } finally {
            process.destroy();
            assertTrue(process.waitFor(10, TimeUnit.SECONDS), "the agent process exits");
        }
    }

    /**
     * The {@code /think} command streams thought chunks (the wire shape the
     * chat's collapsible "Thinking ..." block consumes): every chunk is an
     * {@code agent_thought_chunk} update sharing one message id, followed by
     * the normal answer chunks.
     */
    @Test
    void debugAgentThinkStreamsThoughtChunks(@TempDir Path userDir) throws Exception {
        Process process = spawnAgent(userDir);
        BlockingQueue<String> lines = readLines(process);
        try {
            BufferedWriter out = new BufferedWriter(new OutputStreamWriter(process.getOutputStream()));

            out.write("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{\"protocolVersion\":1}}");
            out.newLine();
            out.flush();
            nextResult(lines, 1);

            out.write("{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"session/new\",\"params\":{\"cwd\":\""
                    + userDir + "\"}}");
            out.newLine();
            out.flush();
            String sessionId = nextResult(lines, 2).path("sessionId").asText("");

            out.write("{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"session/prompt\",\"params\":{\"sessionId\":\""
                    + sessionId + "\",\"prompt\":[{\"type\":\"text\",\"text\":\"/think\"}]}}");
            out.newLine();
            out.flush();
            List<JsonNode> updates = new ArrayList<>();
            JsonNode promptResult = nextResultDrainingUpdates(lines, 3, updates);
            assertEquals("end_turn", promptResult.path("stopReason").asText(""));

            List<String> thoughtMessageIds = updates.stream()
                    .filter(u -> "agent_thought_chunk".equals(u.path("sessionUpdate").asText()))
                    .map(u -> u.path("messageId").asText())
                    .toList();
            assertFalse(thoughtMessageIds.isEmpty(), "the /think turn streams thought chunks");
            assertEquals(1, thoughtMessageIds.stream().distinct().count(),
                    "the thought chunks share one message id (one thinking phase)");
            assertTrue(updates.stream().anyMatch(u ->
                            "agent_message_chunk".equals(u.path("sessionUpdate").asText())),
                    "the /think turn ends with the answer");
        } finally {
            process.destroy();
            assertTrue(process.waitFor(10, TimeUnit.SECONDS), "the agent process exits");
        }
    }

    /**
     * Spawns the agent process the way the launch config describes it.
     */
    private static Process spawnAgent(Path userDir) throws IOException {
        AcpLaunchConfig config = AcpDebugAgent.launchConfig(userDir);
        List<String> command = new ArrayList<>();
        command.add(config.getCommand());
        command.addAll(config.getArgs());
        return new ProcessBuilder(command)
                .redirectError(ProcessBuilder.Redirect.INHERIT)
                .start();
    }

    /**
     * Starts the daemon reader that funnels the agent's stdout lines into the
     * queue.
     */
    private static BlockingQueue<String> readLines(Process process) {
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
        return lines;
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

    private static JsonNode nextStringResult(BlockingQueue<String> lines, String id)
            throws InterruptedException, IOException {
        ObjectMapper mapper = new ObjectMapper();
        long deadline = System.currentTimeMillis() + TimeUnit.SECONDS.toMillis(TIMEOUT_SECONDS);
        while (System.currentTimeMillis() < deadline) {
            String line = lines.poll(1, TimeUnit.SECONDS);
            if (line == null) {
                continue;
            }
            JsonNode node = mapper.readTree(line);
            JsonNode nodeId = node.get("id");
            // The pin: the id must come back as the SAME JSON node (a string
            // here), not as a coerced number.
            if (nodeId != null && nodeId.isTextual() && nodeId.asText().equals(id) && node.has("result")) {
                return node.get("result");
            }
            assertFalse(node.has("error"), "agent answered an error: " + line);
            if (nodeId != null && !nodeId.isTextual()) {
                fail("the agent answered a string id as " + nodeId + " (ids must be echoed verbatim): " + line);
            }
        }
        throw new AssertionError("timed out waiting for the result of request '" + id + "'");
    }

    private static JsonNode nextStringResultDrainingUpdates(BlockingQueue<String> lines, String id,
                                                           List<JsonNode> updates)
            throws InterruptedException, IOException {
        ObjectMapper mapper = new ObjectMapper();
        long deadline = System.currentTimeMillis() + TimeUnit.SECONDS.toMillis(TIMEOUT_SECONDS);
        while (System.currentTimeMillis() < deadline) {
            String line = lines.poll(1, TimeUnit.SECONDS);
            if (line == null) {
                continue;
            }
            JsonNode node = mapper.readTree(line);
            JsonNode nodeId = node.get("id");
            if (nodeId != null && nodeId.isTextual() && nodeId.asText().equals(id) && node.has("result")) {
                return node.get("result");
            }
            if (node.has("method") && node.path("method").asText().equals("session/update")) {
                updates.add(node.path("params").path("update"));
            }
            assertFalse(node.has("error"), "agent answered an error: " + line);
        }
        throw new AssertionError("timed out waiting for the result of request '" + id + "'");
    }
}
