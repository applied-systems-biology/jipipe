package org.hkijena.jipipe.api.automation.endpoint;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.hkijena.jipipe.api.JIPipeProgressInfo;
import org.hkijena.jipipe.api.automation.AutomationAskAnswer;
import org.hkijena.jipipe.api.automation.AutomationContext;
import org.hkijena.jipipe.api.automation.AutomationOperation;
import org.hkijena.jipipe.api.automation.AutomationOperationRegistry;
import org.hkijena.jipipe.api.automation.AutomationSchemaUtils;
import org.hkijena.jipipe.api.automation.permissions.AutomationPermissionService;
import org.hkijena.jipipe.api.automation.permissions.AutomationPermissionState;
import org.hkijena.jipipe.desktop.app.automation.JIPipeDesktopMCPIntegration;
import org.hkijena.jipipe.servers.mcp.MCPBrokerServer;
import org.hkijena.jipipe.servers.mcp.MCPInstanceRegistry;
import org.hkijena.jipipe.utils.json.JsonUtils;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests the enriched ask flow (work item #1417, Task 7): the answer carrier
 * {@link AutomationAskAnswer} traveling back to the agent in the MCP response
 * envelope, the broker's mapping of the distinct {@code afk} code, and the
 * optional {@code user-note} field.
 * <p>
 * The endpoint mapping is driven through the {@link AutomationInstanceEndpoint.AskPromptHandler}
 * seam with a stub handler against a REAL {@link AutomationInstanceEndpoint}
 * (headless: a 127.0.0.1 {@code HttpServer}, no GUI). The broker mapping is driven
 * against a real {@link MCPBrokerServer} (headless Jetty) with a stub instance
 * endpoint that serves the afk / user-note envelopes.
 */
public class AutomationAskEnvelopeTest {

    private static final String SECRET_HEADER = "X-JIPipe-Endpoint-Secret";
    private static final String INSTANCE_ID = "11111111-1111-1111-1111-111111111111";
    private static final String INSTANCE_SECRET = "ask-envelope-secret";
    private static final JsonNode EMPTY_SCHEMA = AutomationSchemaUtils.parseJson(
            "{\"type\":\"object\",\"properties\":{},\"additionalProperties\":false}");

    private final HttpClient client = HttpClient.newHttpClient();

    private AutomationInstanceEndpoint endpoint;
    private RecordingListener listener;
    private RecordingAskHandler askHandler;

    private HttpServer stub;
    private MCPBrokerServer broker;
    private String currentSession;

    @AfterEach
    public void tearDown() throws Exception {
        if (endpoint != null) {
            endpoint.stop();
            endpoint = null;
        }
        if (stub != null) {
            stub.stop(0);
            stub = null;
        }
        if (broker != null) {
            broker.stop();
            broker = null;
        }
    }

    // ------------------------------------------------------------ endpoint mapping

    @Test
    public void denyProducesDeniedCode() throws Exception {
        startEndpoint();
        // A deny WITHOUT a note: the user-note field must be absent (the same
        // blank-omission rule as the approved case).
        askHandler.answer = AutomationAskAnswer.denied(null);
        HttpResponse<String> response = postOperation("ask_test", endpoint.getSecret(),
                "{\"project-key\":\"proj1\",\"params\":{}}");
        JsonNode body = json(response.body());
        assertEquals(200, response.statusCode());
        assertFalse(body.get("ok").asBoolean());
        assertEquals("denied", body.get("code").asText());
        assertEquals("Operation 'ask_test' was not approved", body.get("error").asText());
        assertTrue(body.get("user-note") == null,
                "a deny without a note must OMIT the user-note field");
        // The operation must NOT have run (denied before dispatch).
        assertEquals(1, listener.calls.size());
        assertEquals("denied", listener.calls.get(0).outcome());
    }

    @Test
    public void denyWithNoteCarriesUserNoteField() throws Exception {
        // Controller ruling: the design's example notes ("don't touch that",
        // "please verify") accompany a DENY, so a note typed with a Deny answer must
        // reach the agent in the error envelope (same field name and blank-omission
        // rule as the approved case).
        startEndpoint();
        askHandler.answer = AutomationAskAnswer.denied("don't touch that");
        HttpResponse<String> response = postOperation("ask_test", endpoint.getSecret(),
                "{\"project-key\":\"proj1\",\"params\":{}}");
        JsonNode body = json(response.body());
        assertEquals(200, response.statusCode());
        assertFalse(body.get("ok").asBoolean());
        assertEquals("denied", body.get("code").asText());
        assertEquals("Operation 'ask_test' was not approved", body.get("error").asText());
        assertEquals("don't touch that", body.get("user-note").asText(),
                "a deny answer with a note must carry it in the user-note field");
        assertEquals(1, listener.calls.size());
        assertEquals("denied", listener.calls.get(0).outcome());
    }

    @Test
    public void afkProducesAfkCodeWithDistinctMessage() throws Exception {
        startEndpoint();
        askHandler.answer = AutomationAskAnswer.afk();
        HttpResponse<String> response = postOperation("ask_test", endpoint.getSecret(),
                "{\"project-key\":\"proj1\",\"params\":{}}");
        JsonNode body = json(response.body());
        assertEquals(200, response.statusCode());
        assertFalse(body.get("ok").asBoolean());
        assertEquals("afk", body.get("code").asText(),
                "the timeout must surface the DISTINCT afk code, not a plain denied");
        // The afk text names the desktop ask bound: pinned to
        // JIPipeDesktopMCPIntegration.ASK_TIMEOUT_SECONDS so the hardcoded prose and the
        // constant cannot drift apart silently
        String afkError = body.get("error").asText();
        assertTrue(afkError.contains(String.valueOf(JIPipeDesktopMCPIntegration.ASK_TIMEOUT_SECONDS)),
                "the afk message must name the desktop ask bound ("
                        + JIPipeDesktopMCPIntegration.ASK_TIMEOUT_SECONDS + " s), got: " + afkError);
        assertTrue(afkError.startsWith("User is afk:"), "the afk message shape, got: " + afkError);
        // Distinct from denied in the call log too.
        assertEquals(1, listener.calls.size());
        assertEquals("afk", listener.calls.get(0).outcome());
    }

    @Test
    public void noteTravelsInUserNoteField() throws Exception {
        startEndpoint();
        askHandler.answer = AutomationAskAnswer.approved("please use the red channel");
        HttpResponse<String> response = postOperation("ask_test", endpoint.getSecret(),
                "{\"project-key\":\"proj1\",\"params\":{}}");
        JsonNode body = json(response.body());
        assertEquals(200, response.statusCode());
        assertTrue(body.get("ok").asBoolean());
        assertEquals("please use the red channel", body.get("user-note").asText(),
                "an approved note must travel in the user-note field");
        // The operation DID run.
        assertTrue(body.get("result").get("asked").asBoolean());
        assertEquals(1, listener.calls.size());
        assertEquals("ok", listener.calls.get(0).outcome());
    }

    @Test
    public void blankNoteOmitsTheField() throws Exception {
        startEndpoint();
        // A blank note is normalized to null by the carrier, so the field is omitted.
        askHandler.answer = AutomationAskAnswer.approved("   ");
        HttpResponse<String> response = postOperation("ask_test", endpoint.getSecret(),
                "{\"project-key\":\"proj1\",\"params\":{}}");
        JsonNode body = json(response.body());
        assertEquals(200, response.statusCode());
        assertTrue(body.get("ok").asBoolean());
        assertTrue(body.get("user-note") == null,
                "a blank note must OMIT the user-note field entirely (the field is absent, not empty)");
        assertTrue(body.get("result").get("asked").asBoolean());
    }

    @Test
    public void failedExecutionOfApprovedAskCarriesTheNote() throws Exception {
        // Task 9 sweep: the user approved WITH a note ("please verify"), the execution
        // then threw. The note must survive in the failed envelope (same field and
        // blank-omission rule as the success and denied cases): it is the user's
        // guidance for exactly this failure.
        startEndpoint((ctx, params) -> {
            throw new IllegalStateException("The node exploded");
        });
        askHandler.answer = AutomationAskAnswer.approved("please verify");
        HttpResponse<String> response = postOperation("ask_test", endpoint.getSecret(),
                "{\"project-key\":\"proj1\",\"params\":{}}");
        JsonNode body = json(response.body());
        assertEquals(200, response.statusCode());
        assertFalse(body.get("ok").asBoolean());
        assertEquals("failed", body.get("code").asText());
        assertEquals("The node exploded", body.get("error").asText());
        assertEquals("please verify", body.get("user-note").asText(),
                "a failed execution of an approved-with-note ask must keep the note");
        assertEquals(1, listener.calls.size());
        assertEquals("failed", listener.calls.get(0).outcome());
    }

    // ----------------------------------------------------------- broker-side mapping

    @Test
    public void brokerForwardsAfkTextAndNote() throws Exception {
        // Part A: the afk code is surfaced as the distinct retry-later message (NOT the
        // collapsed rejection text, and NOT a transport error).
        stubMode = STUB_AFK;
        startBroker();
        JsonNode afkResult = callBrokerTool();
        assertNotNull(afkResult);
        assertTrue(afkResult.get("isError").asBoolean(), "an afk outcome is an error result");
        String afkText = firstTextContent(afkResult);
        assertEquals(
                "User is afk: the request timed out without a decision. You may retry later.",
                afkText,
                "the broker must render the distinct afk message, got: " + afkText);

        // Part B: an approved result's user-note is appended to the result text.
        stubMode = STUB_NOTE;
        JsonNode noteResult = callBrokerTool();
        assertNotNull(noteResult);
        assertFalse(noteResult.get("isError").asBoolean(), "an approved result is not an error");
        String noteText = firstTextContent(noteResult);
        assertTrue(noteText.contains("\"asked\":true"), "the result body is present: " + noteText);
        assertTrue(noteText.contains("User note: thanks for the note"),
                "the user-note must be appended to the result text, got: " + noteText);

        // Part C: a deny WITH a note surfaces the note in the agent-visible error text
        // (same "User note: ..." suffix as the approved case); the rejection message
        // itself is kept.
        stubMode = STUB_DENY_NOTE;
        JsonNode denyResult = callBrokerTool();
        assertNotNull(denyResult);
        assertTrue(denyResult.get("isError").asBoolean(), "a denied outcome is an error result");
        String denyText = firstTextContent(denyResult);
        assertTrue(denyText.contains("rejected operation 'ask_test'"),
                "the descriptive rejection message is kept, got: " + denyText);
        assertTrue(denyText.contains("User note: don't touch that"),
                "the deny note must be appended to the error text, got: " + denyText);

        // Part D (Task 9 sweep): an image result with a note returns the image content
        // plus a SECOND text content carrying the note (the note cannot ride inside the
        // image payload).
        stubMode = STUB_IMAGE_NOTE;
        JsonNode imageResult = callBrokerTool();
        assertNotNull(imageResult);
        assertFalse(imageResult.get("isError").asBoolean(), "an approved image result is not an error");
        JsonNode content = imageResult.get("content");
        assertEquals(2, content.size(), "image content + note text content");
        assertEquals("image", content.get(0).path("type").asText());
        assertTrue(content.get(0).toString().contains("image/png"),
                "the image content carries the mime, got: " + content.get(0));
        assertEquals("text", content.get(1).path("type").asText());
        assertEquals("User note: image note", content.get(1).path("text").asText(),
                "the note must travel as a second text content after the image");
    }

    // ---------------------------------------------------------- endpoint harness

    private void startEndpoint() throws Exception {
        startEndpoint((ctx, params) -> JsonUtils.getObjectMapper().createObjectNode().put("asked", true));
    }

    private void startEndpoint(OpBody opBody) throws Exception {
        AutomationPermissionService permissionService = new AutomationPermissionService();
        permissionService.setUserState("ask_test", AutomationPermissionState.Ask);
        listener = new RecordingListener();
        askHandler = new RecordingAskHandler();
        AutomationOperationRegistry registry = new AutomationOperationRegistry();
        registry.register("ask_test", stubOperation("ask_test", EMPTY_SCHEMA, opBody));
        AutomationEndpointHandlers handlers = new EndpointStubHandlers(registry);
        endpoint = new AutomationInstanceEndpoint(registry, permissionService, handlers, askHandler, listener);
        endpoint.start();
    }

    private static AutomationOperation stubOperation(String id, JsonNode schema, OpBody body) {
        return new AutomationOperation() {
            @Override
            public String getId() {
                return id;
            }

            @Override
            public String getDescription() {
                return "stub operation " + id;
            }

            @Override
            public JsonNode getInputSchema() {
                return schema;
            }

            @Override
            public JsonNode execute(AutomationContext ctx, JsonNode params) throws Exception {
                return body.execute(ctx, params);
            }
        };
    }

    @FunctionalInterface
    private interface OpBody {
        JsonNode execute(AutomationContext ctx, JsonNode params) throws Exception;
    }

    /**
     * Emulates the GUI dispatch wiring: the registry's validating execute with a
     * null-project context (the key is unresolvable in the stub, the same null-project
     * shape the real handlers build for registry-global operations).
     */
    private static class EndpointStubHandlers implements AutomationEndpointHandlers {
        private final AutomationOperationRegistry registry;

        private EndpointStubHandlers(AutomationOperationRegistry registry) {
            this.registry = registry;
        }

        @Override
        public JsonNode execute(String operationId, String projectKey, JsonNode params) throws Exception {
            AutomationContext context = new AutomationContext(null, projectKey,
                    new JIPipeProgressInfo(), null, null);
            return registry.execute(operationId, context, params);
        }

        @Override
        public boolean isRegistered(String operationId) {
            return registry.has(operationId);
        }

        @Override
        public boolean isHidden(String operationId) {
            return false;
        }
    }

    private record Call(String operationId, String projectKey, String outcome, long durationMs,
                        String requestSummary) {
    }

    private static class RecordingListener implements AutomationInstanceEndpoint.OperationCallListener {
        private final List<Call> calls = new ArrayList<>();

        @Override
        public void onCall(String operationId, String projectKey, String outcome, long durationMs,
                           String requestSummary) {
            calls.add(new Call(operationId, projectKey, outcome, durationMs, requestSummary));
        }
    }

    private static class RecordingAskHandler implements AutomationInstanceEndpoint.AskPromptHandler {
        private final List<String> calls = new ArrayList<>();
        private AutomationAskAnswer answer = AutomationAskAnswer.approved(null);

        @Override
        public AutomationAskAnswer ask(String operationId, String projectKey) {
            calls.add(operationId + ":" + projectKey);
            return answer;
        }
    }

    private HttpResponse<String> postOperation(String operationId, String secret, String body) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(
                        URI.create("http://127.0.0.1:" + endpoint.getBoundPort() + "/op/" + operationId))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body));
        if (secret != null) {
            builder.header(SECRET_HEADER, secret);
        }
        return client.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    // ---------------------------------------------------------- broker harness

    /** The stub instance endpoint's response mode. */
    private static final int STUB_AFK = 0;
    private static final int STUB_NOTE = 1;
    private static final int STUB_DENY_NOTE = 2;
    private static final int STUB_IMAGE_NOTE = 3;
    private int stubMode = STUB_AFK;

    private void startBroker() throws Exception {
        // The stub instance endpoint serves the afk / user-note envelopes for ask_test.
        stub = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        stub.createContext("/op", this::handleStubOperation);
        stub.start();

        // Local metadata so the broker publishes ask_test as a tool.
        AutomationOperationRegistry metadata = new AutomationOperationRegistry();
        metadata.register("ask_test", stubOperation("ask_test", EMPTY_SCHEMA,
                (ctx, params) -> JsonUtils.getObjectMapper().createObjectNode().put("asked", true)));
        MCPInstanceRegistry instanceRegistry = new MCPInstanceRegistry();
        broker = new MCPBrokerServer(0, instanceRegistry, null, metadata);
        broker.start();

        // Register the stub instance (it carries ask_test).
        ObjectNode registration = JsonUtils.getObjectMapper().createObjectNode();
        registration.put("instance-id", INSTANCE_ID);
        registration.put("jipipe-pid", ProcessHandle.current().pid());
        registration.put("endpoint-port", stub.getAddress().getPort());
        registration.put("endpoint-secret", INSTANCE_SECRET);
        registration.put("app-version", "test");
        registration.set("tool-ids", JsonUtils.getObjectMapper().createArrayNode().add("ask_test"));
        registration.set("projects", JsonUtils.getObjectMapper().createArrayNode());
        postBrokerControl("/control/register", registration.toString());

        // MCP handshake.
        initializeBroker();
    }

    private void handleStubOperation(HttpExchange exchange) throws java.io.IOException {
        exchange.getRequestBody().readAllBytes(); // consume the body
        String response;
        if (stubMode == STUB_NOTE) {
            response = "{\"ok\":true,\"result\":{\"asked\":true},\"user-note\":\"thanks for the note\"}";
        } else if (stubMode == STUB_DENY_NOTE) {
            response = "{\"ok\":false,\"code\":\"denied\",\"error\":\"Operation 'ask_test' was not approved\","
                    + "\"user-note\":\"don't touch that\"}";
        } else if (stubMode == STUB_IMAGE_NOTE) {
            response = "{\"ok\":true,\"result\":{\"image-base64\":\"aGVsbG8=\",\"mime\":\"image/png\"},"
                    + "\"user-note\":\"image note\"}";
        } else {
            response = "{\"ok\":false,\"code\":\"afk\",\"error\":\"User is afk: no decision within 300 seconds\"}";
        }
        byte[] bytes = response.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(200, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    private void postBrokerControl(String path, String body) throws Exception {
        HttpResponse<String> response = client.send(HttpRequest.newBuilder(
                        URI.create("http://127.0.0.1:" + broker.getPort() + path))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                .build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, response.statusCode());
    }

    private void initializeBroker() throws Exception {
        String initBody = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":"
                + "{\"protocolVersion\":\"2025-06-18\",\"capabilities\":{},"
                + "\"clientInfo\":{\"name\":\"test\",\"version\":\"0\"}}}";
        HttpResponse<byte[]> init = client.send(postMcpRequest(initBody, null).build(),
                HttpResponse.BodyHandlers.ofByteArray());
        assertEquals(200, init.statusCode());
        currentSession = init.headers().firstValue("mcp-session-id").orElse(null);
        assertNotNull(currentSession);
        HttpResponse<byte[]> notified = client.send(
                postMcpRequest("{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}", currentSession).build(),
                HttpResponse.BodyHandlers.ofByteArray());
        assertEquals(202, notified.statusCode());
    }

    private HttpRequest.Builder postMcpRequest(String json, String session) {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + broker.getPort() + "/mcp"))
                .header("Content-Type", "application/json")
                .header("Accept", "application/json, text/event-stream")
                .POST(HttpRequest.BodyPublishers.ofString(json, StandardCharsets.UTF_8));
        if (session != null) {
            builder.header("mcp-session-id", session);
        }
        return builder;
    }

    /**
     * Calls the {@code ask_test} tool without a project argument (routes to the single
     * registered instance that carries the tool; the stub ignores the forwarded key).
     */
    private JsonNode callBrokerTool() throws Exception {
        ObjectNode params = JsonUtils.getObjectMapper().createObjectNode();
        params.put("name", "ask_test");
        params.set("arguments", JsonUtils.getObjectMapper().createObjectNode());
        String json = "{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"tools/call\",\"params\":"
                + JsonUtils.getObjectMapper().writeValueAsString(params) + "}";
        HttpResponse<byte[]> response = client.send(postMcpRequest(json, currentSession).build(),
                HttpResponse.BodyHandlers.ofByteArray());
        assertEquals(200, response.statusCode());
        JsonNode body = parseMcpBody(response.headers().firstValue("Content-Type").orElse(""), response.body());
        assertNotNull(body);
        assertTrue(body.get("error") == null, "no JSON-RPC error: " + body);
        return body.get("result");
    }

    private JsonNode parseMcpBody(String contentType, byte[] bytes) throws Exception {
        String text = new String(bytes, StandardCharsets.UTF_8).trim();
        if (text.isEmpty()) {
            return null;
        }
        boolean eventStream = contentType.contains("text/event-stream") || text.startsWith("event:")
                || text.startsWith("data:");
        if (!eventStream) {
            return JsonUtils.getObjectMapper().readTree(text);
        }
        JsonNode best = null;
        for (String line : text.split("\n")) {
            if (!line.startsWith("data:")) {
                continue;
            }
            String data = line.substring(5).stripLeading();
            if (data.isEmpty()) {
                continue;
            }
            JsonNode parsed = JsonUtils.getObjectMapper().readTree(data);
            if (best == null || parsed.has("result") || parsed.has("error")) {
                best = parsed;
            }
        }
        return best;
    }

    // ------------------------------------------------------------- helpers

    private static JsonNode json(String text) throws Exception {
        return JsonUtils.getObjectMapper().readTree(text);
    }

    /**
     * Extracts the first text content from a serialized CallToolResult (the MCP SDK renders
     * it as {@code {"content":[{"type":"text","text":...}],"isError":...}}, read directly so
     * the test does not couple to the SDK's record shape).
     */
    private static String firstTextContent(JsonNode result) {
        JsonNode content = result.get("content");
        if (content == null || !content.isArray()) {
            return null;
        }
        for (JsonNode c : content) {
            if ("text".equals(c.path("type").asText(null))) {
                return c.path("text").asText(null);
            }
        }
        return null;
    }
}
