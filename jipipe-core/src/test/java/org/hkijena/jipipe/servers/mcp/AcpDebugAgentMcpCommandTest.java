/*
 * Copyright by Zoltán Cseresnyés, Ruman Gerst
 *
 * Research Group Applied Systems Biology - Head: Prof. Dr. Marc Thilo Figge
 * https://www.leibniz-hki.de/en/applied-systems-biology.html
 * HKI-Center for Systems Biology of Infection
 * Leibniz Institute for Natural Product Research and Infection Biology - Hans Knöll Institute (HKI)
 * Adolf-Reichwein-Straße 23, 07745 Jena, Germany
 *
 * The project code is licensed under MIT.
 * See the LICENSE file provided with the code for the full license.
 */

package org.hkijena.jipipe.servers.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import org.hkijena.jipipe.api.JIPipeProgressInfo;
import org.hkijena.jipipe.api.automation.AutomationContext;
import org.hkijena.jipipe.api.automation.AutomationOperation;
import org.hkijena.jipipe.api.automation.AutomationOperationCategory;
import org.hkijena.jipipe.api.automation.AutomationOperationRegistry;
import org.hkijena.jipipe.api.automation.AutomationSchemaUtils;
import org.hkijena.jipipe.api.acp.AcpDebugAgent;
import org.hkijena.jipipe.api.acp.AcpLaunchConfig;
import org.hkijena.jipipe.utils.json.JsonUtils;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * End-to-end pin for the debug agent's {@code /mcp} command: the command must
 * run the streamable-HTTP handshake (initialize -> notifications/initialized
 * -> tools/list, carrying the session id) before asking for tools. A bare
 * tools/list is rejected by the MCP SDK's transport with HTTP 400, which the
 * command reported as "answered HTTP 400 but advertised no tools".
 */
class AcpDebugAgentMcpCommandTest {

    private static final String SECRET = "test-endpoint-secret";
    private static final String INSTANCE_ID = "33333333-3333-3333-3333-333333333333";

    @TempDir
    Path userDir;

    private com.sun.net.httpserver.HttpServer stub;
    private MCPBrokerServer broker;
    private Process agent;
    private BlockingQueue<String> lines;

    @BeforeEach
    void startBroker() throws Exception {
        stub = com.sun.net.httpserver.HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        stub.createContext("/op", exchange -> {
            byte[] request = exchange.getRequestBody().readAllBytes();
            String secret = exchange.getRequestHeaders().getFirst("X-JIPipe-Endpoint-Secret");
            String response;
            if (!SECRET.equals(secret)) {
                response = "{\"ok\":false,\"code\":\"unauthorized\",\"error\":\"no\"}";
            } else {
                JsonNode body = JsonUtils.getObjectMapper().readTree(request);
                String opId = exchange.getRequestURI().getPath().substring("/op/".length());
                response = "echo_test".equals(opId)
                        ? "{\"ok\":true,\"result\":" + body.path("arguments").get("message").asText("") + "}"
                        : "{\"ok\":false,\"code\":\"unknown\",\"error\":\"unknown\"}";
            }
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, response.length());
            exchange.getResponseBody().write(response.getBytes(StandardCharsets.UTF_8));
            exchange.close();
        });
        stub.start();

        AutomationOperationRegistry metadata = new AutomationOperationRegistry();
        metadata.register("echo_test", new EchoOperation());
        broker = new MCPBrokerServer(0, new MCPInstanceRegistry(), null, metadata);
        broker.start();

        // Register the stub instance (the same shape the desktop integration posts)
        String registration = JsonUtils.getObjectMapper().createObjectNode()
                .put("instance-id", INSTANCE_ID)
                .put("jipipe-pid", ProcessHandle.current().pid())
                .put("endpoint-port", stub.getAddress().getPort())
                .put("endpoint-secret", SECRET)
                .put("app-version", "test")
                .set("tool-ids", JsonUtils.getObjectMapper().createArrayNode().add("echo_test"))
                .toString();
        HttpRequest register = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + broker.getPort() + "/control/register"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(registration, StandardCharsets.UTF_8))
                .build();
        HttpResponse<String> registered = HttpClient.newHttpClient()
                .send(register, HttpResponse.BodyHandlers.ofString());
        if (registered.statusCode() != 200) {
            throw new IOException("Instance registration failed: " + registered.body());
        }

        // The discovery file the agent's /mcp command reads: pid must be a
        // LIVE process (this test JVM hosts the broker)
        Path mcpDir = userDir.resolve("mcp");
        Files.createDirectories(mcpDir);
        Files.writeString(mcpDir.resolve("discovery.json"), JsonUtils.getObjectMapper()
                .createObjectNode()
                .put("pid", ProcessHandle.current().pid())
                .put("port", broker.getPort())
                .toString());
    }

    @AfterEach
    void stop() {
        if (agent != null) {
            agent.destroy();
        }
        if (broker != null) {
            broker.stop();
        }
        if (stub != null) {
            stub.stop(0);
        }
    }

    @Test
    void mcpCommandListsTheBrokerTools() throws Exception {
        AcpLaunchConfig config = AcpDebugAgent.launchConfig(userDir);
        List<String> command = new ArrayList<>(List.of(config.getCommand()));
        command.addAll(config.getArgs());
        ProcessBuilder builder = new ProcessBuilder(command)
                .redirectError(ProcessBuilder.Redirect.INHERIT);
        builder.environment().putAll(config.getEnv());
        agent = builder.start();
        lines = new LinkedBlockingQueue<>();
        Thread reader = new Thread(() -> {
            try (BufferedReader in = new BufferedReader(new InputStreamReader(agent.getInputStream()))) {
                String line;
                while ((line = in.readLine()) != null) {
                    lines.put(line);
                }
            } catch (IOException | InterruptedException ignored) {
                // the process was destroyed
            }
        }, "debug-agent-reader");
        reader.setDaemon(true);
        reader.start();

        BufferedWriter out = new BufferedWriter(new OutputStreamWriter(agent.getOutputStream()));
        out.write("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{\"protocolVersion\":1}}");
        out.newLine();
        out.flush();
        nextResult(1);
        out.write("{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"session/new\",\"params\":{\"cwd\":\""
                + userDir + "\"}}");
        out.newLine();
        out.flush();
        JsonNode newSession = nextResult(2);
        String sessionId = newSession.path("sessionId").asText("");

        out.write("{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"session/prompt\",\"params\":{\"sessionId\":\""
                + sessionId + "\",\"prompt\":[{\"type\":\"text\",\"text\":\"/mcp\"}]}}");
        out.newLine();
        out.flush();
        StringBuilder answer = new StringBuilder();
        nextResultDrainingUpdates(3, answer);

        assertTrue(answer.toString().contains("echo_test"),
                "the /mcp answer must list the broker's tools, got: " + answer);
        assertFalse(answer.toString().contains("HTTP 400"),
                "the /mcp answer must not report the handshake failure, got: " + answer);
    }

    private JsonNode nextResult(int id) throws InterruptedException, IOException {
        long deadline = System.currentTimeMillis() + TimeUnit.SECONDS.toMillis(30);
        while (System.currentTimeMillis() < deadline) {
            String line = lines.poll(1, TimeUnit.SECONDS);
            if (line == null) {
                continue;
            }
            JsonNode node = JsonUtils.getObjectMapper().readTree(line);
            if (node.path("id").asInt(-1) == id && node.has("result")) {
                return node.get("result");
            }
        }
        throw new AssertionError("No result for id " + id + " within 30s");
    }

    private void nextResultDrainingUpdates(int id, StringBuilder chunks) throws InterruptedException, IOException {
        long deadline = System.currentTimeMillis() + TimeUnit.SECONDS.toMillis(30);
        while (System.currentTimeMillis() < deadline) {
            String line = lines.poll(1, TimeUnit.SECONDS);
            if (line == null) {
                continue;
            }
            JsonNode node = JsonUtils.getObjectMapper().readTree(line);
            if (node.path("id").asInt(-1) == id && node.has("result")) {
                return;
            }
            if (node.has("method") && "session/update".equals(node.path("method").asText())) {
                JsonNode update = node.path("params").path("update");
                if ("agent_message_chunk".equals(update.path("sessionUpdate").asText())) {
                    chunks.append(update.path("content").path("text").asText());
                }
            }
        }
        throw new AssertionError("No result for id " + id + " within 30s (chunks so far: " + chunks + ")");
    }

    /** The stub broker's single tool. */
    private static class EchoOperation implements AutomationOperation {
        @Override
        public String getId() {
            return "echo_test";
        }

        @Override
        public String getDescription() {
            return "Echoes the message back";
        }

        @Override
        public JsonNode getInputSchema() {
            return AutomationSchemaUtils.parseJson(
                    "{\"type\":\"object\",\"properties\":{\"message\":{\"type\":\"string\"}},\"additionalProperties\":false}");
        }

        @Override
        public AutomationOperationCategory getCategory() {
            return AutomationOperationCategory.Query;
        }

        @Override
        public boolean isReadOnly() {
            return true;
        }

        @Override
        public JsonNode execute(AutomationContext ctx, JsonNode params) {
            return params;
        }
    }
}