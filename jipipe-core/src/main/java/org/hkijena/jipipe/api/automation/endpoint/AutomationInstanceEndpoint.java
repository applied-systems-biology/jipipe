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

package org.hkijena.jipipe.api.automation.endpoint;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.hkijena.jipipe.api.automation.AutomationAskAnswer;
import org.hkijena.jipipe.api.automation.AutomationOperation;
import org.hkijena.jipipe.api.automation.AutomationOperationRegistry;
import org.hkijena.jipipe.api.automation.permissions.AutomationPermissionService;
import org.hkijena.jipipe.api.automation.permissions.AutomationPermissionState;
import org.hkijena.jipipe.utils.json.JsonUtils;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * HTTP endpoint that exposes the automation operations of one JIPipe instance on 127.0.0.1.
 * <p>
 * Requests are authenticated with a per-endpoint secret sent as the {@code X-JIPipe-Endpoint-Secret}
 * header (constant-time comparison); the secret check runs before any request body byte is read
 * or parsed, so unauthorized requests are rejected without buffering their payload.
 * Responses always use HTTP 200: errors are carried by the JSON envelope
 * ({@code ok:false} plus a code of
 * {@code unauthorized|hidden|denied|afk|unknown|invalid|failed}).
 * {@code afk} is the distinct outcome of an Ask prompt that timed out without a
 * decision: the user was away, the operation did not run, and the agent may
 * retry later.
 * <p>
 * An approved Ask answer may carry an optional user note (the bubble's free-text
 * field), which travels in the SUCCESS envelope as {@code "user-note"}
 * ({@code ok:true} + {@code result} + {@code user-note}). A DENIED answer may carry
 * the note too (the design's example notes, "don't touch that" and "please verify",
 * accompany a deny): it then rides the error envelope
 * ({@code ok:false} + {@code code} + {@code error} + {@code user-note}). When an
 * approved operation then FAILS at execution, the note rides the {@code failed}
 * envelope the same way (the user's guidance for the failure is lost if it is
 * dropped here). The field is OMITTED when the note is blank or null in all
 * cases, so note-less answers keep the plain shape.
 * <p>
 * Fail-closed schemas: an operation whose input schema is null or not a JSON object is refused
 * with code {@code invalid} instead of being dispatched without validation.
 * <p>
 * Handling order: secret check, operation existence (registry lookup), project-key
 * resolution ({@link AutomationEndpointHandlers#resolveProjectKey}, ONCE per dispatch,
 * before the permission gate so Ask prompts and Allow-always grants attribute to the
 * resolved window), permission resolution (Hide, then Deny, then Ask), body and parameter
 * validation, dispatch. A missing or blank
 * {@code project-key} is NOT rejected: the request is dispatched with a null project key,
 * so the registry-global operations run project-less while project-bound operations fail with
 * their own "No project loaded" style error results (E2E ruling 2026-11-16). Parameter validation is
 * done once, by the registry's validating execute invoked from
 * {@link AutomationEndpointHandlers#execute}; its {@link IllegalArgumentException} maps to
 * {@code invalid}, and an {@link IllegalArgumentException} thrown by the handler implementation
 * itself is indistinguishable from a validation failure and also maps to {@code invalid}
 * (single-validator path, by design). The same mapping wraps the project-key resolution: a
 * failed resolution (the candidates error of the default-window chain) becomes a failed
 * dispatch result whose message the agent receives as the error envelope. Dispatch runs on
 * the HTTP executor thread; EDT
 * marshalling belongs to the {@link AutomationEndpointHandlers} implementation.
 * <p>
 * {@link AutomationEndpointHandlers#isRegistered(String)} and
 * {@link AutomationEndpointHandlers#isHidden(String)} are NOT consulted by the endpoint:
 * operation existence comes from the {@link AutomationOperationRegistry} lookup and hidden
 * state from the {@link AutomationPermissionService}; the two handler methods exist for
 * GUI-side wiring only.
 */
public class AutomationInstanceEndpoint {

    /**
     * The origin metadata this endpoint reports for its asks: every ask that reaches the
     * {@link AskPromptHandler} through this endpoint was requested by an MCP client, and
     * the endpoint has no richer origin information (session, agent id) today. A future
     * ask source (the ACP integration, #1376) passes its own origin through the
     * three-argument {@link AskPromptHandler#ask(String, String, String)}.
     */
    public static final String ASK_ORIGIN_MCP = "mcp";

    /**
     * Decides one "ask before running" prompt. The handler returns the user's
     * {@link AutomationAskAnswer} (approved, denied, or afk). The endpoint maps
     * it to the envelope: approved runs the operation (an optional note becomes
     * the success envelope's {@code user-note} field), denied produces the
     * {@code denied} code, and afk produces the distinct {@code afk} code.
     */
    public interface AskPromptHandler {

        AutomationAskAnswer ask(String operationId, String projectKey);

        /**
         * Same as {@link #ask(String, String)}, with origin metadata naming who asked
         * (free-form; see {@link #ASK_ORIGIN_MCP}). The endpoint always passes
         * {@link #ASK_ORIGIN_MCP}: it has no richer origin information today. Handlers
         * that do not care about the origin only implement the two-argument form; this
         * default delegates to it.
         */
        default AutomationAskAnswer ask(String operationId, String projectKey, String origin) {
            return ask(operationId, projectKey);
        }

        /**
         * Same as {@link #ask(String, String, String)}, additionally carrying the
         * operation's raw input {@code params} (the request's {@code params} object, or
         * null when the request carried none) so a presentation can preview them. The
         * endpoint always calls this form; handlers that do not preview params only
         * implement the three-argument form; this default delegates to it.
         */
        default AutomationAskAnswer ask(String operationId, String projectKey, String origin, JsonNode params) {
            return ask(operationId, projectKey, origin);
        }
    }

    /**
     * Notified once after every dispatch attempt, including unauthorized ones.
     * <p>
     * {@link #onCall} fires on the HTTP executor thread, not the EDT: GUI listeners must
     * marshal to the EDT themselves.
     */
    public interface OperationCallListener {
        void onCall(String operationId, String projectKey, String outcome, long durationMs,
                    String requestSummary);
    }

    /**
     * One dispatch outcome: the envelope code and the prebuilt response body.
     */
    private record DispatchResult(String code, ObjectNode body) {

        private static DispatchResult of(String code, String error) {
            return of(code, error, null);
        }

        /**
         * The error envelope with the optional user note of a denied Ask answer:
         * {@code "user-note"} is set only when the note is non-null and non-blank
         * (the same field name and blank-omission rule as the success envelope), so a
         * note-less denial keeps the plain shape ({@code ok} + {@code code} +
         * {@code error}).
         */
        private static DispatchResult of(String code, String error, String userNote) {
            ObjectNode body = JsonUtils.getObjectMapper().createObjectNode();
            body.put("ok", false);
            body.put("code", code);
            body.put("error", error);
            if (userNote != null && !userNote.isBlank()) {
                body.put("user-note", userNote);
            }
            return new DispatchResult(code, body);
        }

        private static DispatchResult success(JsonNode result) {
            return success(result, null);
        }

        /**
         * The success envelope with the optional user note of an approved Ask
         * answer: {@code "user-note"} is set only when the note is non-null and
         * non-blank, so note-less approvals keep the plain shape
         * ({@code ok} + {@code result}).
         */
        private static DispatchResult success(JsonNode result, String userNote) {
            ObjectNode body = JsonUtils.getObjectMapper().createObjectNode();
            body.put("ok", true);
            body.set("result", result);
            if (userNote != null && !userNote.isBlank()) {
                body.put("user-note", userNote);
            }
            return new DispatchResult("ok", body);
        }
    }

    /**
     * One dispatched request: the envelope result plus the EFFECTIVE project key the
     * dispatch ran with (the handlers resolve the raw forwarded key before the permission
     * gate), reported to the {@link OperationCallListener}. When the resolution itself
     * fails, the raw key is reported (there is no effective key).
     */
    private record DispatchOutcome(DispatchResult result, String projectKey) {
    }

    private static final String SECRET_HEADER = "X-JIPipe-Endpoint-Secret";
    private static final String OP_PREFIX = "/op/";

    /**
     * The maximum length of the call listener's request summary (the params
     * JSON plus the ellipsis): long enough to identify an add_node's node
     * type and position, short enough for a transcript row.
     */
    private static final int REQUEST_SUMMARY_MAX_LENGTH = 120;

    private final AutomationOperationRegistry registry;
    private final AutomationPermissionService permissions;
    private final AutomationEndpointHandlers handlers;
    private final AskPromptHandler askHandler;
    private final OperationCallListener callListener;
    private final String secret;
    private final HttpServer server;
    private final ExecutorService executor;
    private final AtomicBoolean running = new AtomicBoolean();

    public AutomationInstanceEndpoint(AutomationOperationRegistry registry,
                                      AutomationPermissionService permissions,
                                      AutomationEndpointHandlers handlers,
                                      AskPromptHandler askHandler,
                                      OperationCallListener callListener) throws IOException {
        this.registry = registry;
        this.permissions = permissions;
        this.handlers = handlers;
        this.askHandler = askHandler;
        this.callListener = callListener;
        this.secret = generateSecret();
        this.executor = Executors.newCachedThreadPool(this::createWorkerThread);
        this.server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/health", this::handleHealth);
        server.createContext(OP_PREFIX, this::handleOperation);
        server.setExecutor(executor);
    }

    public void start() {
        if (running.compareAndSet(false, true)) {
            server.start();
        }
    }

    public void stop() {
        if (running.compareAndSet(true, false)) {
            server.stop(0);
            executor.shutdownNow();
        }
    }

    public int getBoundPort() {
        return server.getAddress().getPort();
    }

    public String getSecret() {
        return secret;
    }

    private void handleHealth(HttpExchange exchange) throws IOException {
        if (!exchange.getRequestMethod().equalsIgnoreCase("GET")) {
            exchange.sendResponseHeaders(405, -1);
            exchange.close();
            return;
        }
        byte[] body = "ok".getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "text/plain; charset=utf-8");
        exchange.sendResponseHeaders(200, body.length);
        exchange.getResponseBody().write(body);
        exchange.close();
    }

    private void handleOperation(HttpExchange exchange) throws IOException {
        long startNanos = System.nanoTime();
        if (!exchange.getRequestMethod().equalsIgnoreCase("POST")) {
            exchange.sendResponseHeaders(405, -1);
            exchange.close();
            return;
        }
        String operationId = extractOperationId(exchange.getRequestURI().getPath());
        String providedSecret = exchange.getRequestHeaders().getFirst(SECRET_HEADER);
        if (providedSecret == null || !constantTimeEquals(secret, providedSecret)) {
            // The secret check runs before any request body byte is read or parsed: an
            // unauthorized request is rejected without buffering its payload, so the
            // listener reports no project key. Closing the exchange discards the unread body.
            complete(exchange, startNanos, operationId, null, null,
                    DispatchResult.of("unauthorized", "Missing or invalid endpoint secret"));
            return;
        }
        byte[] request = exchange.getRequestBody().readAllBytes();
        JsonNode lenientBody = tryParse(request);
        String projectKey = extractProjectKey(lenientBody);
        String requestSummary = summarizeParams(lenientBody == null ? null : lenientBody.get("params"));
        DispatchOutcome outcome;
        try {
            outcome = dispatch(operationId, lenientBody, projectKey);
        } catch (Exception e) {
            outcome = new DispatchOutcome(DispatchResult.of("failed", describe(e)), projectKey);
        }
        complete(exchange, startNanos, operationId, outcome.projectKey(), requestSummary, outcome.result());
    }

    private DispatchOutcome dispatch(String operationId, JsonNode body, String projectKey) throws Exception {
        AutomationOperation operation = registry.get(operationId);
        if (operation == null) {
            return new DispatchOutcome(DispatchResult.of("unknown", "Unknown operation: " + operationId), projectKey);
        }
        // The project key is resolved ONCE, before the permission gate: Ask prompts and
        // Allow-always grants must attribute to the same window the dispatch executes
        // against (review 2026-11-20: a null key under default routing used to reach the
        // permission gate unresolved, so the grant was stored under null where
        // AutomationPermissionService.resolve can never consult it). The same exception
        // mapping as the execute call below applies: a failed resolution (for example the
        // candidates error of the default-window chain) becomes a dispatch result whose
        // message the agent receives as the error envelope.
        String effectiveKey;
        try {
            effectiveKey = handlers.resolveProjectKey(projectKey);
        } catch (IllegalArgumentException e) {
            return new DispatchOutcome(DispatchResult.of("invalid", describe(e)), projectKey);
        } catch (Exception e) {
            return new DispatchOutcome(DispatchResult.of("failed", describe(e)), projectKey);
        }
        // The initialization gate runs BEFORE the permission gate: a redirect must not
        // cost the user an Ask approval for an operation that then never runs. The gate
        // decides by tool scope (registry-global operations are never gated) and by the
        // per-instance initialized set; a null result dispatches normally.
        JsonNode gateRedirect = handlers.initializationGate(operationId, effectiveKey);
        if (gateRedirect != null) {
            return new DispatchOutcome(DispatchResult.success(gateRedirect), effectiveKey);
        }
        AutomationPermissionState state = permissions.resolve(operation, effectiveKey);
        if (state == AutomationPermissionState.Hide) {
            return new DispatchOutcome(DispatchResult.of("hidden", "Operation '" + operationId + "' is hidden"), effectiveKey);
        }
        if (state == AutomationPermissionState.Deny) {
            return new DispatchOutcome(DispatchResult.of("denied", "Operation '" + operationId + "' is denied"), effectiveKey);
        }
        AutomationAskAnswer askAnswer = null;
        if (state == AutomationPermissionState.Ask) {
            // A null handler (non-GUI wiring, tests without a presenter) cannot ask the
            // user: fail closed with a plain denial, exactly as before the answer carrier.
            JsonNode rawParams = body != null && body.isObject() ? body.get("params") : null;
            askAnswer = askHandler == null ? AutomationAskAnswer.denied(null)
                    : askHandler.ask(operationId, effectiveKey, ASK_ORIGIN_MCP, rawParams);
            if (!askAnswer.isApproved()) {
                if (askAnswer.isAfk()) {
                    // Distinct from a denial: the user was away, the operation did not
                    // run, and the agent may retry later. The message names the bound the
                    // desktop integration waits (300 s, see
                    // JIPipeDesktopMCPIntegration.ASK_TIMEOUT_SECONDS); the endpoint
                    // deliberately does not reference that desktop constant.
                    return new DispatchOutcome(DispatchResult.of("afk",
                            "User is afk: no decision within 300 seconds"), effectiveKey);
                }
                return new DispatchOutcome(DispatchResult.of("denied",
                        "Operation '" + operationId + "' was not approved",
                        askAnswer.getNote()), effectiveKey);
            }
        }
        if (body == null || !body.isObject()) {
            return new DispatchOutcome(DispatchResult.of("invalid", "Request body must be a JSON object"), effectiveKey);
        }
        // A null effective key is forwarded to the handler: when no default window could be
        // resolved (no project window open), the registry-global operations (list_projects,
        // list_algorithms, get_node_docs) are dispatched with a null-project context, while
        // project-bound operations fail with their own "No project loaded" style error
        // results (E2E ruling 2026-11-16 - the broker routes global tools without a
        // project). No blanket rejection here.
        JsonNode schema = operation.getInputSchema();
        if (schema == null || schema.isNull() || !schema.isObject()) {
            // Fail-closed: never dispatch an operation whose schema cannot be validated.
            return new DispatchOutcome(DispatchResult.of("invalid", "Operation '" + operationId + "' does not declare a valid input schema"), effectiveKey);
        }
        try {
            JsonNode result = handlers.execute(operationId, effectiveKey, body.get("params"));
            // The approved answer's optional user note travels back in the success
            // envelope as "user-note" (omitted when the note is blank or null).
            return new DispatchOutcome(DispatchResult.success(result,
                    askAnswer != null ? askAnswer.getNote() : null), effectiveKey);
        } catch (IllegalArgumentException e) {
            // The registry's validating execute is the single validator; its violations map to
            // invalid, and an IllegalArgumentException from the handler implementation itself
            // is indistinguishable and also maps to invalid (see class Javadoc).
            return new DispatchOutcome(DispatchResult.of("invalid", describe(e)), effectiveKey);
        } catch (Exception e) {
            // The approved answer's note rides the FAILED envelope too (same field and
            // blank-omission rule as the success and denied cases): the user approved with
            // a note, the execution then threw, and the note is the user's guidance for
            // that failure ("don't touch that") - dropping it here would lose it in exactly
            // the case it was written for.
            return new DispatchOutcome(DispatchResult.of("failed", describe(e),
                    askAnswer != null ? askAnswer.getNote() : null), effectiveKey);
        }
    }

    private void complete(HttpExchange exchange, long startNanos, String operationId,
                          String projectKey, String requestSummary, DispatchResult result) throws IOException {
        if (callListener != null) {
            try {
                callListener.onCall(operationId, projectKey, result.code(), (System.nanoTime() - startNanos) / 1_000_000,
                        requestSummary);
            } catch (Exception e) {
                // A misbehaving listener must never prevent the HTTP response.
            }
        }
        respondJson(exchange, 200, result.body());
    }

    /**
     * The compact one-line request summary the call listener receives: the
     * params JSON with whitespace collapsed, truncated so a transcript row
     * stays readable. Null when the request carries no params object (the
     * row keeps its bare outcome). The summary is informational: it records
     * what the agent called with, it is not a log of the payload (no
     * truncation marker beyond the ellipsis, no escaping changes).
     */
    private static String summarizeParams(JsonNode params) {
        if (params == null || params.isNull()) {
            return null;
        }
        String json = params.toString();
        if (json.length() > REQUEST_SUMMARY_MAX_LENGTH) {
            json = json.substring(0, REQUEST_SUMMARY_MAX_LENGTH) + "...";
        }
        return json;
    }

    private static void respondJson(HttpExchange exchange, int status, JsonNode body) throws IOException {
        byte[] bytes = JsonUtils.getObjectMapper().writeValueAsBytes(body);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream outputStream = exchange.getResponseBody()) {
            outputStream.write(bytes);
        }
    }

    private static String extractOperationId(String path) {
        return path.length() > OP_PREFIX.length() ? path.substring(OP_PREFIX.length()) : "";
    }

    private static String extractProjectKey(JsonNode body) {
        if (body == null || !body.isObject()) {
            return null;
        }
        JsonNode key = body.get("project-key");
        if (key == null || !key.isTextual()) {
            return null;
        }
        String value = key.asText();
        return value.isBlank() ? null : value;
    }

    private static JsonNode tryParse(byte[] request) {
        if (request.length == 0) {
            return null;
        }
        try {
            return JsonUtils.getObjectMapper().readTree(request);
        } catch (IOException e) {
            return null;
        }
    }

    private static boolean constantTimeEquals(String expected, String provided) {
        return MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8), provided.getBytes(StandardCharsets.UTF_8));
    }

    private static String describe(Throwable throwable) {
        return throwable.getMessage() != null ? throwable.getMessage() : throwable.getClass().getName();
    }

    private static String generateSecret() {
        byte[] bytes = new byte[32];
        new SecureRandom().nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private Thread createWorkerThread(Runnable runnable) {
        Thread thread = new Thread(runnable, "jipipe-automation-endpoint");
        thread.setDaemon(true);
        return thread;
    }
}
