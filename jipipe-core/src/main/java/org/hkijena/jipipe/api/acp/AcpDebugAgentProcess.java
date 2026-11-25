package org.hkijena.jipipe.api.acp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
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
import java.util.concurrent.atomic.AtomicInteger;

/**
 * The debug agent process: a wire-level ACP agent over stdio (one NDJSON
 * JSON-RPC message per line) that exists to exercise the AI panel's client
 * implementation without any external tooling. Started as a child JVM through
 * the launch config of {@link AcpDebugAgent} (the same JVM spawn pattern as the
 * MCP broker).
 * <p>
 * <b>Wire discipline:</b> every outgoing message is written under the write
 * lock and flushed immediately, so updates and responses never interleave
 * mid-line. Requests are dispatched to worker threads (a turn can block on a
 * permission answer while the reader keeps consuming stdin); responses and
 * notifications are handled inline on the reader thread.
 * <p>
 * <b>Slash commands</b> (the first token of the prompt decides, case
 * insensitive): {@code /help}, {@code /permission}, {@code /choice},
 * {@code /multi}, {@code /slow}, {@code /long}, {@code /usage}, and
 * {@code /mcp} (a real call against the JIPipe MCP broker discovered under
 * {@code JIPIPE_USER_DIR}). Plain text gets the mode/model-prefixed greeting.
 * <p>
 * <b>Auth modes</b> (environment driven, off by default so the existing tests
 * keep the no-login behavior): with {@code JIPIPE_DEBUG_AGENT_AUTH_METHOD=<id>}
 * the {@code initialize} answer advertises one agent-type auth method with
 * that id, and {@code session/new} and {@code session/load} answer the
 * JSON-RPC error {@code -32000} with {@code data.authRequired = true} until an
 * {@code authenticate} request with that id arrived. With
 * {@code JIPIPE_DEBUG_AGENT_LOGIN=1} the process prints its program arguments
 * (plus the value of {@code JIPIPE_DEBUG_AGENT_LOGIN_MARK}, when set) and
 * exits 0 immediately: the terminal-login leg a client runs interactively.
 * With {@code JIPIPE_DEBUG_AGENT_LOGIN_STDIN=1} that leg additionally reads
 * one line from stdin and prints it back ({@code login-stdin: ...}): the
 * stdin-write path a client's {@code writeLine} feeds.
 */
public class AcpDebugAgentProcess {

    private static final long PERMISSION_TIMEOUT_SECONDS = 280;

    /** The JSON-RPC error code for "authentication required" (ACP). */
    private static final int AUTH_REQUIRED_CODE = -32000;

    private final ObjectMapper mapper = new ObjectMapper();
    private final Object writeLock = new Object();
    private final AtomicInteger nextRequestId = new AtomicInteger(9000);
    private final AtomicInteger nextSessionNumber = new AtomicInteger(0);

    private volatile String sessionId = "";
    private volatile String currentMode = "build";
    private volatile String currentModel = "mock-small";
    /**
     * The simulated context usage of the session (the usage_update feed):
     * grows per turn so the chat toolbar's context ring is testable without
     * a real agent.
     */
    private volatile long usedTokens = 12_345;
    private volatile boolean cancelled = false;
    /**
     * The auth method id this agent simulates ({@code JIPIPE_DEBUG_AGENT_AUTH_METHOD}),
     * or null when no login is required (the default).
     */
    private final String authMethodId = System.getenv("JIPIPE_DEBUG_AGENT_AUTH_METHOD");
    /** Whether an {@code authenticate} request with the configured method id arrived. */
    private volatile boolean authenticated = false;
    /** The id of the outstanding {@code session/request_permission} request, or 0. */
    private volatile int outstandingPermissionRequestId = 0;
    /** Completes when the outstanding permission ask is answered or cancelled. */
    private final BlockingQueue<JsonNode> permissionAnswers = new LinkedBlockingQueue<>();

    /**
     * Runs the agent loop on the process's stdio.
     *
     * @param args the program arguments (printed by the terminal-login leg)
     * @throws IOException on a stdio failure
     */
    public static void main(String[] args) throws IOException {
        new AcpDebugAgentProcess().run(args);
    }

    private void run(String[] args) throws IOException {
        // The terminal-login leg: the client re-runs the agent binary
        // interactively for the login. The simulation prints what reached the
        // process and exits 0 (the success the protocol expects).
        if ("1".equals(System.getenv("JIPIPE_DEBUG_AGENT_LOGIN"))) {
            for (String arg : args) {
                System.out.println("login-arg: " + arg);
            }
            String mark = System.getenv("JIPIPE_DEBUG_AGENT_LOGIN_MARK");
            if (mark != null) {
                System.out.println("login-env: " + mark);
            }
            // The stdin leg: read one line and print it back, so a client's
            // stdin-write path is testable headlessly (no platform coupling).
            if ("1".equals(System.getenv("JIPIPE_DEBUG_AGENT_LOGIN_STDIN"))) {
                BufferedReader stdin = new BufferedReader(
                        new InputStreamReader(System.in, StandardCharsets.UTF_8));
                String written = stdin.readLine();
                if (written != null) {
                    System.out.println("login-stdin: " + written);
                }
            }
            System.out.println("login-ok");
            System.out.flush();
            return;
        }
        BufferedReader in = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
        String line;
        while ((line = in.readLine()) != null) {
            line = line.strip();
            if (line.isEmpty()) {
                continue;
            }
            JsonNode message;
            try {
                message = mapper.readTree(line);
            } catch (IOException e) {
                continue; // A malformed line is skipped, not fatal.
            }
            if (message.has("method") && message.has("id")) {
                dispatchRequest(message);
            } else if (message.has("method")) {
                handleNotification(message);
            } else if (message.has("id") && (message.has("result") || message.has("error"))) {
                // A response to one of OUR requests: currently the permission ask.
                // An error response (the client refused the request) ends the ask
                // as a cancellation instead of hanging out the full bound.
                if (outstandingPermissionRequestId != 0
                        && message.get("id").asInt() == outstandingPermissionRequestId) {
                    outstandingPermissionRequestId = 0;
                    permissionAnswers.offer(message.has("error")
                            ? cancelledOutcome()
                            : message.path("result"));
                }
            }
        }
    }

    private void dispatchRequest(JsonNode message) {
        String method = message.path("method").asText();
        // The id is echoed VERBATIM (number or string): the SDK correlates
        // responses by exact id, and a string id collapsed through asInt()
        // made every answer unmatchable (the agent looked dead).
        JsonNode id = message.get("id");
        JsonNode params = message.path("params");
        // Requests that may block (prompt, load) run on workers so the reader
        // stays free; the rest answer inline.
        if ("session/prompt".equals(method) || "session/load".equals(method)) {
            Thread worker = new Thread(() -> {
                try {
                    handleRequest(method, id, params);
                } catch (RuntimeException e) {
                    sendError(id, -32603, "Internal error: " + e.getMessage());
                }
            }, "debug-agent-request");
            worker.setDaemon(true);
            worker.start();
        } else {
            try {
                handleRequest(method, id, params);
            } catch (RuntimeException e) {
                sendError(id, -32603, "Internal error: " + e.getMessage());
            }
        }
    }

    private void handleRequest(String method, JsonNode id, JsonNode params) {
        switch (method) {
            case "initialize" -> sendResult(id, initializeResult(params));
            case "authenticate" -> handleAuthenticate(id, params);
            case "session/new" -> {
                if (requiresAuthentication()) {
                    sendAuthRequiredError(id);
                    return;
                }
                sendResult(id, newSessionResult());
                sendCommandsUpdate();
            }
            case "session/load" -> {
                if (requiresAuthentication()) {
                    sendAuthRequiredError(id);
                    return;
                }
                sessionId = params.path("sessionId").asText(sessionId);
                // Same body shape as session/new: the client rebuilds its
                // mode and model controls from the load response, so an
                // empty body hides them on a restored session.
                sendResult(id, sessionStateResult());
                sendCommandsUpdate();
            }
            case "session/prompt" -> handlePrompt(id, params);
            case "session/set_mode" -> {
                String modeId = params.path("modeId").asText(currentMode);
                if ("build".equals(modeId) || "plan".equals(modeId)) {
                    currentMode = modeId;
                }
                sendResult(id, mapper.createObjectNode());
            }
            case "session/set_config_option" -> {
                String configId = params.path("configId").asText();
                String value = params.path("value").asText();
                if ("model".equals(configId) && ("mock-small".equals(value) || "mock-large".equals(value))) {
                    currentModel = value;
                }
                sendResult(id, configOptionsResult());
            }
            case "session/request_permission" ->
                    // We are the agent; a client asking us for permission is out of contract.
                    sendResult(id, permissionResult("cancelled", null));
            case "fs/read_text_file", "fs/write_text_file", "terminal/create" ->
                    sendError(id, -32602, "The debug agent does not use client file access");
            default -> sendError(id, -32601, "Method not found: " + method);
        }
    }

    private void handleNotification(JsonNode message) {
        String method = message.path("method").asText();
        if ("session/cancel".equals(method)) {
            cancelled = true;
            permissionAnswers.clear();
            permissionAnswers.offer(cancelledOutcome());
        }
    }

    /**
     * Whether the auth mode is active and the client has not logged in yet:
     * {@code session/new} and {@code session/load} answer the auth-required
     * error until an {@code authenticate} request with the configured id
     * arrived.
     */
    private boolean requiresAuthentication() {
        return authMethodId != null && !authenticated;
    }

    /**
     * Answers {@code authenticate}: the configured method id marks the client
     * as logged in (an empty result); anything else is refused with the
     * auth-required error, the way the protocol refuses a failed login.
     */
    private void handleAuthenticate(JsonNode id, JsonNode params) {
        String methodId = params.path("methodId").asText("");
        if (authMethodId != null && authMethodId.equals(methodId)) {
            authenticated = true;
            sendResult(id, mapper.createObjectNode());
            return;
        }
        sendError(id, AUTH_REQUIRED_CODE, "Authentication failed: the method id is not the advertised one",
                authRequiredData());
    }

    private JsonNode authRequiredData() {
        ObjectNode data = mapper.createObjectNode();
        data.put("authRequired", true);
        return data;
    }

    private void sendAuthRequiredError(JsonNode id) {
        sendError(id, AUTH_REQUIRED_CODE,
                "Authentication required: authenticate with method " + authMethodId, authRequiredData());
    }

    private JsonNode initializeResult(JsonNode params) {
        ObjectNode result = mapper.createObjectNode();
        result.put("protocolVersion", params.path("protocolVersion").asInt(1));
        ObjectNode capabilities = result.putObject("agentCapabilities");
        capabilities.put("loadSession", true);
        ArrayNode authMethods = result.putArray("authMethods");
        if (authMethodId != null) {
            ObjectNode method = authMethods.addObject();
            method.put("id", authMethodId);
            method.put("name", "Debug login");
            method.put("description", "The simulated login of the debug agent");
        }
        return result;
    }

    private JsonNode newSessionResult() {
        sessionId = "debug-agent-session-" + nextSessionNumber.incrementAndGet();
        return sessionStateResult();
    }

    /**
     * The session state that both {@code session/new} and {@code
     * session/load} answer with: the session id, the modes, and the config
     * options. The load variant keeps the loaded session's id.
     */
    private JsonNode sessionStateResult() {
        ObjectNode result = mapper.createObjectNode();
        result.put("sessionId", sessionId);

        ObjectNode modes = result.putObject("modes");
        modes.put("currentModeId", currentMode);
        ArrayNode availableModes = modes.putArray("availableModes");
        availableModes.add(modeEntry("build", "Build"));
        availableModes.add(modeEntry("plan", "Plan"));

        result.set("configOptions", configOptionsArray());
        return result;
    }

    private JsonNode modeEntry(String id, String name) {
        ObjectNode mode = mapper.createObjectNode();
        mode.put("id", id);
        mode.put("name", name);
        return mode;
    }

    private ArrayNode configOptionsArray() {
        ArrayNode configOptions = mapper.createArrayNode();
        ObjectNode model = configOptions.addObject();
        model.put("type", "select");
        model.put("id", "model");
        model.put("name", "Model");
        model.put("category", "model");
        model.put("currentValue", currentModel);
        ArrayNode options = model.putArray("options");
        options.add(optionEntry("mock-small", "Mock Small"));
        options.add(optionEntry("mock-large", "Mock Large"));
        return configOptions;
    }

    private JsonNode configOptionsResult() {
        ObjectNode result = mapper.createObjectNode();
        result.set("configOptions", configOptionsArray());
        return result;
    }

    private JsonNode optionEntry(String value, String name) {
        ObjectNode option = mapper.createObjectNode();
        option.put("value", value);
        option.put("name", name);
        return option;
    }

    private void handlePrompt(JsonNode id, JsonNode params) {
        cancelled = false;
        StringBuilder text = new StringBuilder();
        for (JsonNode block : params.path("prompt")) {
            if (block.has("text")) {
                text.append(block.get("text").asText());
            } else if ("resource_link".equals(block.path("type").asText())) {
                // The protocol-native attachment: acknowledge it so the
                // chat's resource-link path is observable end to end.
                if (!text.isEmpty()) {
                    text.append('\n');
                }
                text.append("[resource: ").append(block.path("name").asText())
                        .append(" -> ").append(block.path("uri").asText()).append(']');
            }
        }
        String prompt = text.toString().strip();
        String command = prompt.isEmpty() ? "" : prompt.split("\\s+", 2)[0].toLowerCase();
        try {
            switch (command) {
                case "/help" -> runHelp();
                case "/permission" -> runPermissionFlow();
                case "/choice" -> runChoiceFlow();
                case "/multi" -> runMulti();
                case "/think" -> runThink();
                case "/slow" -> runStreaming(List.of("slow ", "chunk ", "one ", "by ", "one."), 1000);
                case "/long" -> {
                    List<String> chunks = new ArrayList<>();
                    for (int i = 1; i <= 30; i++) {
                        chunks.add("chunk " + i + " ");
                    }
                    runStreaming(chunks, 0);
                }
                case "/usage" -> runUsage();
                case "/mcp" -> runMcp();
                default -> runGreeting(prompt);
            }
            reportUsage();
            sendResult(id, stopReasonResult(cancelled ? "cancelled" : "end_turn"));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            sendResult(id, stopReasonResult("cancelled"));
        }
    }

    private void runHelp() {
        streamChunks(new String[]{
                "Available commands:\n"
                        + "- /permission: runs a tool that asks for your approval (allow once/always, reject).\n"
                        + "- /choice: asks you to pick one of three options (or cancel). Note: ACP permission "
                        + "answers can only select an offered option or cancel; free-text answers are not representable "
                        + "in the protocol.\n"
                        + "- /multi: three consecutive tool calls (renders as one collapsed group).\n"
                        + "- /slow: streams one chunk per second (watch the busy state and cancel).\n"
                        + "- /long: streams 30 chunks (streaming merge stress).\n"
                        + "- /usage: sends a context usage update (shows in the toolbar).\n"
                        + "- /mcp: calls the JIPipe MCP broker (tools/list) and lists its tools.\n"
                        + "- /think: streams thought chunks (renders as a collapsible \"Thinking ...\" block).\n"
                        + "- Plain text is echoed back.\n"
                        + "Modes and the model selector in the input toolbar are live: switch them and ask again "
                        + "to see the change."
        });
    }

    /**
     * Streams thought chunks ({@code agent_thought_chunk}, one message id)
     * followed by a short answer: exercises the chat's collapsible
     * "Thinking ..." block end to end.
     */
    private void runThink() {
        String messageId = "t-" + System.nanoTime();
        streamThoughtChunks(new String[]{
                "The user wants to see the thinking block. ",
                "I will reason step by step: first recall the request, ",
                "then check which UI element renders it, ",
                "then confirm the answer."
        }, messageId);
        streamChunks(new String[]{
                "I thought about it: the collapsible block above holds this reasoning."
        });
    }

    private void runPermissionFlow() throws InterruptedException {
        sendUpdate(toolCallUpdate("tc-permission", "write_file (test.txt)", "edit", "pending"));
        sleepUnchecked(400);
        JsonNode outcome = askPermission("tc-permission", "write_file (test.txt)", null, List.of(
                optionEntryLike("optionId", "allow-once", "name", "Allow once", "kind", "allow_once"),
                optionEntryLike("optionId", "allow-always", "name", "Allow always", "kind", "allow_always"),
                optionEntryLike("optionId", "reject-once", "name", "Reject once", "kind", "reject_once")));
        // The client's response nests the decision: {"outcome": {"outcome":
        // "...", "optionId": "..."}}. Reading the top level yields an object
        // node whose asText() falls back to the default - which made every
        // answer look like a cancellation.
        JsonNode decision = outcome.path("outcome");
        String kind = decision.path("outcome").asText("cancelled");
        String optionId = decision.path("optionId").asText(null);
        streamChunks(new String[]{"Permission ended: " + kind + (optionId != null ? " (" + optionId + ")" : "")});
        sendUpdate(toolCallUpdate("tc-permission", null, null,
                "cancelled".equals(kind) ? "failed" : "completed"));
    }

    private void runChoiceFlow() throws InterruptedException {
        // The ask is marked as a question through the request's _meta (the
        // client may render it differently from a tool permission); the
        // options still carry kinds, which the schema requires.
        JsonNode outcome = askPermission("tc-choice", "Pick an option",
                mapper.createObjectNode().put("jipipe:ask", "question"), List.of(
                        choiceOption("opt-a", "Option A", "The first choice", "allow_once"),
                        choiceOption("opt-b", "Option B", "The second choice", "allow_always"),
                        choiceOption("opt-c", "Option C", "The third choice", "reject_once")));
        // Same nested shape as runPermissionFlow (see the note there).
        JsonNode decision = outcome.path("outcome");
        String kind = decision.path("outcome").asText("cancelled");
        String optionId = decision.path("optionId").asText(null);
        if ("cancelled".equals(kind) || optionId == null) {
            streamChunks(new String[]{"You cancelled the choice."});
        } else {
            streamChunks(new String[]{"You selected: " + optionId});
        }
    }

    private void runMulti() throws InterruptedException {
        for (int i = 1; i <= 3; i++) {
            sendUpdate(toolCallUpdate("tc-multi-" + i, "step " + i, "read", "pending"));
            sleepUnchecked(300);
            sendUpdate(toolCallUpdate("tc-multi-" + i, null, null, "completed"));
            sleepUnchecked(150);
        }
        streamChunks(new String[]{"All three steps ran."});
    }

    private void runStreaming(List<String> chunks, long millisPerChunk) throws InterruptedException {
        String messageId = "m-" + System.nanoTime();
        for (String part : chunks) {
            if (cancelled) {
                return;
            }
            if (millisPerChunk > 0) {
                sleepUnchecked(millisPerChunk);
            }
            if (cancelled) {
                return;
            }
            sendUpdate(messageChunk(part, messageId));
        }
    }

    private void runUsage() {
        sendUpdate(usageUpdate());
        streamChunks(new String[]{"Usage update sent: 12,345 of 200,000 tokens."});
    }

    /**
     * Reports the session's simulated context usage (one usage_update per
     * turn, like a real agent): the used tokens grow by a fixed step per
     * turn, the context window is constant.
     */
    private void reportUsage() {
        if (cancelled) {
            return;
        }
        usedTokens = Math.min(200_000, usedTokens + 1_500);
        sendUpdate(usageUpdate());
    }

    private ObjectNode usageUpdate() {
        ObjectNode update = mapper.createObjectNode();
        update.put("sessionUpdate", "usage_update");
        update.put("used", usedTokens);
        update.put("size", 200_000);
        return update;
    }

    private void runMcp() {
        String userDir = System.getenv("JIPIPE_USER_DIR");
        if (userDir == null || userDir.isBlank()) {
            streamChunks(new String[]{"JIPIPE_USER_DIR is not set; the debug agent cannot locate the MCP layer."});
            return;
        }
        Path discoveryFile = Path.of(userDir, "mcp", "discovery.json");
        if (!Files.isRegularFile(discoveryFile)) {
            streamChunks(new String[]{"The MCP layer is not running. Start it in Settings > AI > Setup "
                    + "(MCP section) and try again."});
            return;
        }
        JsonNode discovery;
        try {
            discovery = mapper.readTree(Files.readString(discoveryFile, StandardCharsets.UTF_8));
        } catch (Exception e) {
            streamChunks(new String[]{"The MCP discovery file is unreadable: " + e.getMessage()});
            return;
        }
        long pid = discovery.path("pid").asLong(0);
        int port = discovery.path("port").asInt(0);
        if (port <= 0 || pid <= 0 || ProcessHandle.of(pid).isEmpty()) {
            streamChunks(new String[]{"The MCP layer is not running. Start it in Settings > AI > Setup "
                    + "(MCP section) and try again."});
            return;
        }
        try {
            HttpClient client = HttpClient.newBuilder()
                    .connectTimeout(java.time.Duration.ofSeconds(5))
                    .build();
            // The bearer token (when require-token is on) goes on EVERY request
            String bearerToken = readBearerToken(userDir);

            // Streamable HTTP requires the initialize handshake BEFORE any
            // tools/list: the broker answers initialize with a session id,
            // every later request must carry it. A bare tools/list is rejected
            // with HTTP 400 ("no session") - the bug the /mcp command showed.
            HttpResponse<String> initResponse = postRpc(client, port, bearerToken, null,
                    "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":"
                            + "{\"protocolVersion\":\"2025-06-18\",\"capabilities\":{},"
                            + "\"clientInfo\":{\"name\":\"jipipe-debug-agent\",\"version\":\"1.0\"}}}");
            if (initResponse.statusCode() != 200) {
                streamChunks(new String[]{"The MCP broker rejected the initialize handshake (HTTP "
                        + initResponse.statusCode() + "): " + bodyExcerpt(initResponse.body())});
                return;
            }
            String session = initResponse.headers().firstValue("mcp-session-id").orElse(null);
            if (session == null || session.isBlank()) {
                streamChunks(new String[]{"The MCP broker answered the initialize handshake "
                        + "without a session id (HTTP 200): " + bodyExcerpt(initResponse.body())});
                return;
            }
            HttpResponse<String> notified = postRpc(client, port, bearerToken, session,
                    "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}");
            if (notified.statusCode() != 202 && notified.statusCode() != 200) {
                streamChunks(new String[]{"The MCP broker rejected the initialized notification (HTTP "
                        + notified.statusCode() + "): " + bodyExcerpt(notified.body())});
                return;
            }

            HttpResponse<String> response = postRpc(client, port, bearerToken, session,
                    "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/list\",\"params\":{}}");
            String body = response.body() == null ? "" : response.body();
            List<String> toolNames = extractToolNames(body);
            if (toolNames.isEmpty()) {
                streamChunks(new String[]{"The MCP broker answered HTTP " + response.statusCode()
                        + " but advertised no tools: " + bodyExcerpt(body)});
            } else {
                int count = Math.min(10, toolNames.size());
                StringBuilder text = new StringBuilder("MCP broker on port " + port + " advertises "
                        + toolNames.size() + " tools:\n");
                for (int i = 0; i < count; i++) {
                    text.append("- ").append(toolNames.get(i)).append('\n');
                }
                if (toolNames.size() > count) {
                    text.append("- ... and ").append(toolNames.size() - count).append(" more");
                }
                streamChunks(new String[]{text.toString()});
            }
        } catch (Exception e) {
            streamChunks(new String[]{"Calling the MCP broker failed: " + e.getMessage()});
        }
    }

    /**
     * Posts one JSON-RPC message to the broker's /mcp endpoint.
     *
     * @param client   the HTTP client
     * @param port     the broker port
     * @param token    the bearer token, or null when require-token is off
     * @param session  the session id from initialize, or null for initialize itself
     * @param json     the JSON-RPC message
     * @return the response
     */
    private HttpResponse<String> postRpc(HttpClient client, int port, String token, String session,
                                         String json) throws IOException, InterruptedException {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/mcp"))
                .header("Accept", "application/json, text/event-stream")
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json, StandardCharsets.UTF_8));
        if (token != null && !token.isBlank()) {
            request.header("Authorization", "Bearer " + token);
        }
        if (session != null) {
            request.header("mcp-session-id", session);
        }
        return client.send(request.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    /**
     * Reads the MCP shared token file ({@code <userDir>/mcp/token}), or null
     * when require-token is off (the file is absent or empty).
     */
    private String readBearerToken(String userDir) throws IOException {
        Path tokenFile = Path.of(userDir, "mcp", "token");
        if (!Files.isRegularFile(tokenFile)) {
            return null;
        }
        String token = Files.readString(tokenFile, StandardCharsets.UTF_8).trim();
        return token.isEmpty() ? null : token;
    }

    /**
     * A one-line excerpt of a response body for error messages (the whole body
     * would flood the chat).
     */
    private String bodyExcerpt(String body) {
        if (body == null || body.isBlank()) {
            return "(empty body)";
        }
        String oneLine = body.replaceAll("\\s+", " ").strip();
        return oneLine.length() <= 200 ? oneLine : oneLine.substring(0, 200) + "...";
    }

    /**
     * Extracts the tool names from a tools/list answer: a plain JSON body, or an
     * SSE stream whose {@code data:} lines carry the JSON.
     */
    private List<String> extractToolNames(String body) {
        List<String> names = new ArrayList<>();
        JsonNode root = null;
        try {
            root = mapper.readTree(body);
        } catch (IOException ignored) {
            // Not a plain JSON body: try the SSE shape below.
        }
        if (root == null) {
            for (String line : body.split("\n")) {
                line = line.strip();
                if (!line.startsWith("data:")) {
                    continue;
                }
                try {
                    root = mapper.readTree(line.substring(5).strip());
                    if (root.has("result")) {
                        break;
                    }
                } catch (IOException ignored) {
                    // The next data line may carry it.
                }
            }
        }
        if (root != null) {
            for (JsonNode tool : root.path("result").path("tools")) {
                String name = tool.path("name").asText("");
                if (!name.isEmpty()) {
                    names.add(name);
                }
            }
        }
        return names;
    }

    private void runGreeting(String prompt) {
        if (!prompt.isEmpty()) {
            sendUpdate(messageChunk("You said: " + prompt + "\n", "m-" + System.nanoTime()));
        }
        streamChunks(new String[]{"Mode: " + currentMode + ", model: " + currentModel
                + ". Hello from the debug agent! Send /help for commands."});
    }

    /**
     * The command registry: command id -> one-line description. The chat
     * input's completion is fed from here; the agent's /help documents the
     * same commands in prose.
     */
    public static final Map<String, String> COMMANDS = Map.ofEntries(
            Map.entry("/help", "Show available commands"),
            Map.entry("/permission", "Run a tool that asks for your approval"),
            Map.entry("/choice", "Ask you to pick one of three options"),
            Map.entry("/multi", "Three consecutive tool calls (one collapsed group)"),
            Map.entry("/slow", "Stream one chunk per second (watch busy state and cancel)"),
            Map.entry("/long", "Stream 30 chunks (streaming merge stress)"),
            Map.entry("/usage", "Send a context usage update (shows in the toolbar)"),
            Map.entry("/mcp", "Call the JIPipe MCP broker (tools/list)"),
            Map.entry("/think", "Stream thought chunks (collapsible Thinking block)"));

    /**
     * Sends {@code session/request_permission} and blocks until the client
     * answers or the ask is cancelled (the prompt's cancel flag, or the bound).
     * An error response to the request (for example the client SDK rejecting
     * the params) also ends the ask at once, as a cancellation - the agent
     * must not hang out its whole bound on a request the client refused.
     *
     * @param toolCallId the tool call the ask belongs to
     * @param title      the tool call title
     * @param meta       the request's {@code _meta} extension map, or null
     * @param options    the option objects (optionId, name, kind)
     * @return the outcome object ({@code outcome}, optional {@code optionId})
     */
    private JsonNode askPermission(String toolCallId, String title, JsonNode meta, List<JsonNode> options)
            throws InterruptedException {
        int requestId = nextRequestId.incrementAndGet();
        outstandingPermissionRequestId = requestId;
        ObjectNode request = mapper.createObjectNode();
        request.put("jsonrpc", "2.0");
        request.put("id", requestId);
        request.put("method", "session/request_permission");
        ObjectNode params = request.putObject("params");
        params.put("sessionId", sessionId);
        ObjectNode toolCall = params.putObject("toolCall");
        toolCall.put("toolCallId", toolCallId);
        toolCall.put("title", title);
        toolCall.put("kind", "edit");
        toolCall.put("status", "pending");
        params.set("options", mapper.createArrayNode().addAll(options));
        if (meta != null && meta.size() > 0) {
            params.set("_meta", meta);
        }
        send(request);

        long deadline = System.currentTimeMillis() + TimeUnit.SECONDS.toMillis(PERMISSION_TIMEOUT_SECONDS);
        while (System.currentTimeMillis() < deadline) {
            if (cancelled) {
                return cancelledOutcome();
            }
            JsonNode answer = permissionAnswers.poll(100, TimeUnit.MILLISECONDS);
            if (answer != null) {
                outstandingPermissionRequestId = 0;
                return answer;
            }
        }
        outstandingPermissionRequestId = 0;
        return cancelledOutcome();
    }

    private JsonNode cancelledOutcome() {
        return permissionResult("cancelled", null);
    }

    private JsonNode permissionResult(String outcome, String optionId) {
        ObjectNode result = mapper.createObjectNode();
        ObjectNode outcomeNode = result.putObject("outcome");
        outcomeNode.put("outcome", outcome);
        if (optionId != null) {
            outcomeNode.put("optionId", optionId);
        }
        return result;
    }

    private JsonNode toolCallUpdate(String toolCallId, String title, String kind, String status) {
        ObjectNode update = mapper.createObjectNode();
        update.put("sessionUpdate", title != null ? "tool_call" : "tool_call_update");
        update.put("toolCallId", toolCallId);
        if (title != null) {
            update.put("title", title);
        }
        if (kind != null) {
            update.put("kind", kind);
        }
        update.put("status", status);
        return update;
    }

    /**
     * One {@code agent_thought_chunk} update: the same shape as a message
     * chunk with the thought discriminator, sharing the message id of its
     * thinking phase.
     */
    private JsonNode thoughtChunk(String text, String messageId) {
        ObjectNode update = mapper.createObjectNode();
        update.put("sessionUpdate", "agent_thought_chunk");
        ObjectNode content = update.putObject("content");
        content.put("type", "text");
        content.put("text", text);
        update.put("messageId", messageId);
        return update;
    }

    /**
     * Streams thought chunks (one message id): the thinking phase of a turn.
     */
    private void streamThoughtChunks(String[] parts, String messageId) {
        for (String part : parts) {
            sendUpdate(thoughtChunk(part, messageId));
        }
    }

    private JsonNode messageChunk(String text, String messageId) {
        ObjectNode update = mapper.createObjectNode();
        update.put("sessionUpdate", "agent_message_chunk");
        ObjectNode content = update.putObject("content");
        content.put("type", "text");
        content.put("text", text);
        update.put("messageId", messageId);
        return update;
    }

    private JsonNode optionEntryLike(String key1, String value1, String key2, String value2,
                                     String key3, String value3) {
        ObjectNode option = mapper.createObjectNode();
        option.put(key1, value1);
        option.put(key2, value2);
        option.put(key3, value3);
        return option;
    }

    /**
     * One option of a choice question ({@code /choice}): the schema requires
     * a kind on every option, and the description rides as a {@code _meta}
     * display hint the client may show under the option's name.
     */
    private JsonNode choiceOption(String id, String name, String description, String kind) {
        ObjectNode option = mapper.createObjectNode();
        option.put("optionId", id);
        option.put("name", name);
        option.put("kind", kind);
        option.putObject("_meta").put("jipipe:description", description);
        return option;
    }

    private void streamChunks(String[] parts) {
        String messageId = "m-" + System.nanoTime();
        for (String part : parts) {
            sendUpdate(messageChunk(part, messageId));
        }
    }

    private JsonNode stopReasonResult(String stopReason) {
        ObjectNode result = mapper.createObjectNode();
        result.put("stopReason", stopReason);
        return result;
    }

    /**
     * Advertises the agent's slash commands through the protocol's
     * {@code available_commands_update} (sent after session/new and
     * session/load; each update is the full list and replaces the previous
     * one). The command names travel WITHOUT the leading slash - the client
     * adds it. The chat's commands popup reads this list from the session
     * handle; the registry below is the agent's own source of truth, never
     * the GUI's.
     */
    private void sendCommandsUpdate() {
        ObjectNode update = mapper.createObjectNode();
        update.put("sessionUpdate", "available_commands_update");
        ArrayNode commands = update.putArray("availableCommands");
        for (var entry : COMMANDS.entrySet()) {
            ObjectNode command = commands.addObject();
            command.put("name", entry.getKey().substring(1));
            command.put("description", entry.getValue());
        }
        sendUpdate(update);
    }

    private void sendUpdate(JsonNode update) {
        ObjectNode notification = mapper.createObjectNode();
        notification.put("jsonrpc", "2.0");
        notification.put("method", "session/update");
        ObjectNode params = notification.putObject("params");
        params.put("sessionId", sessionId);
        params.set("update", update);
        send(notification);
    }

    private void sendResult(JsonNode id, JsonNode result) {
        ObjectNode response = mapper.createObjectNode();
        response.put("jsonrpc", "2.0");
        response.set("id", id);
        response.set("result", result);
        send(response);
    }

    private void sendError(JsonNode id, int code, String message) {
        sendError(id, code, message, null);
    }

    private void sendError(JsonNode id, int code, String message, JsonNode data) {
        ObjectNode response = mapper.createObjectNode();
        response.put("jsonrpc", "2.0");
        response.set("id", id);
        ObjectNode error = response.putObject("error");
        error.put("code", code);
        error.put("message", message);
        if (data != null) {
            error.set("data", data);
        }
        send(response);
    }

    private void send(JsonNode message) {
        synchronized (writeLock) {
            System.out.println(message.toString());
            System.out.flush();
        }
    }

    private void sleepUnchecked(long millis) throws InterruptedException {
        Thread.sleep(millis);
    }
}
