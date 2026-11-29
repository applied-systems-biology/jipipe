package org.hkijena.jipipe.servers.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import org.hkijena.jipipe.api.automation.endpoint.MCPBrokerClasspath;
import org.hkijena.jipipe.utils.json.JsonUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * The stdio MCP proxy: a minimal JSON-RPC line forwarder for ACP agents that
 * can only attach MCP servers as stdio child processes. The agent speaks
 * newline-delimited JSON-RPC on the proxy's stdin/stdout; the proxy POSTs
 * each line to JIPipe's local streamable-HTTP MCP endpoint
 * ({@code 127.0.0.1:<port>/mcp}) and writes the endpoint's reply back to
 * stdout as one line per JSON-RPC message.
 * <p>
 * The forwarder is hand-rolled (not the MCP SDK's HTTP client transport):
 * bridging the SDK's session semantics to raw stdio is more complex than the
 * raw forwarder, and the only semantics that matter here are the two that
 * differ from plain HTTP POST - the {@code Accept} header (the endpoint
 * answers either a JSON body or an SSE stream) and the
 * {@code Mcp-Session-Id} header (learned from the initialize response,
 * echoed on every subsequent request).
 * <p>
 * <b>Streamable-HTTP response handling.</b> A 200 reply is either a plain
 * JSON body (written to stdout as one line) or an SSE stream (every
 * {@code data:} line's payload written as one line each; {@code event:} and
 * comment lines are ignored). A 202 (notification accepted) and an empty
 * body write nothing.
 * <p>
 * <b>Resilience.</b> An endpoint failure (down, refused, timeout) writes a
 * JSON-RPC error object to stdout carrying the request's id when the line
 * parses, so the agent's request fails cleanly instead of hanging; any other
 * diagnostic goes to stderr. The proxy keeps running after a failure and
 * recovers when the endpoint returns. EOF on stdin exits cleanly.
 * <p>
 * <b>Stdout purity.</b> stdout carries EXCLUSIVELY protocol lines; every log
 * line goes to stderr, so an agent piping the proxy never sees a corrupted
 * JSON-RPC stream.
 * <p>
 * CLI: {@code --url <endpoint>} (required), {@code --token-file <path>}
 * (optional; the trimmed file content is the bearer token), {@code --token
 * <value>} (optional fallback; the file wins).
 */
public final class MCPStdioProxyMain {

    private static final Logger logger = LoggerFactory.getLogger(MCPStdioProxyMain.class);

    /** The streamable-HTTP Accept header: the endpoint may answer JSON or SSE. */
    private static final String ACCEPT = "application/json, text/event-stream";

    /**
     * Connect/read timeout for one forwarded request, so a wedged endpoint cannot hang the agent.
     * Must exceed the ask bound (JIPipeDesktopMCPIntegration.ASK_TIMEOUT_SECONDS, 300 s) and stay
     * below the broker's forward timeout (MCPBrokerServer.FORWARD_TIMEOUT, 360 s): an Ask-class
     * operation legitimately holds the request open for up to the ask bound while the user decides,
     * and a shorter proxy timeout would fail every such call no matter what the user answers.
     */
    private static final int TIMEOUT_MILLIS = 360_000;

    private MCPStdioProxyMain() {
        // Entry point - no instantiation.
    }

    /**
     * Builds the self-contained launch command of one proxy for an endpoint:
     * the java binary of the running JVM, a curated classpath (the
     * {@link MCPBrokerClasspath} curation resolves the Fiji jars-directory
     * shadowing problem), this main class, and {@code --url <endpoint>}. The
     * same array is what the AI store's stdio prompt presents as a JSON
     * command/args object, so the prompt always describes a runnable command.
     *
     * @param url the local MCP endpoint, e.g. {@code http://127.0.0.1:8781/mcp}
     * @return the command array (never null, non-empty)
     */
    public static List<String> buildLaunchCommand(String url) {
        String javaHome = System.getProperty("java.home");
        String javaExecutable = javaHome + java.io.File.separator + "bin" + java.io.File.separator + "java";
        List<String> command = new ArrayList<>();
        command.add(javaExecutable);
        command.add("-cp");
        command.add(MCPBrokerClasspath.curate(System.getProperty("java.class.path")));
        command.add(MCPStdioProxyMain.class.getName());
        command.add("--url");
        command.add(url);
        return command;
    }

    public static void main(String[] args) throws Exception {
        String url = null;
        Path tokenFile = null;
        String token = null;
        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--url" -> url = args[++i];
                case "--token-file" -> tokenFile = Path.of(args[++i]);
                case "--token" -> token = args[++i];
                default -> throw new IllegalArgumentException("Unknown argument: " + args[i]);
            }
        }
        if (url == null || url.isBlank()) {
            System.err.println("[jipipe-mcp-proxy] --url is required");
            System.exit(2);
        }
        String bearer = token;
        if (tokenFile != null) {
            // The file wins over the inline value; a missing file degrades to
            // the inline value (or no token) rather than crashing.
            try {
                String fromFile = Files.readString(tokenFile).trim();
                if (!fromFile.isEmpty()) {
                    bearer = fromFile;
                }
            } catch (IOException e) {
                System.err.println("[jipipe-mcp-proxy] Token file " + tokenFile
                        + " unreadable, falling back to the inline token: " + e.getMessage());
            }
        }
        // Stdout purity: the protocol stream is the ORIGINAL System.out; the
        // console is re-pointed to stderr so any logging backend that writes
        // to the console (e.g. SLF4J's console appender) can never corrupt
        // the JSON-RPC lines the agent reads.
        PrintStream protocolOut = System.out;
        System.setOut(System.err);
        runForwarder(url, bearer, System.in, protocolOut);
    }

    /**
     * The core forward loop, extracted so tests can drive it with in-memory
     * streams (the CLI {@link #main} passes the original stdin and stdout;
     * the console is re-pointed to stderr in main first, so logging can never
     * reach the protocol stream). Reads stdin line by line; each non-blank
     * line is POSTed to the endpoint and its reply written to stdout (one
     * line per JSON-RPC message). EOF exits cleanly; a failed request writes
     * a JSON-RPC error for its id (when parseable) and the loop continues.
     *
     * @param url       the endpoint to forward to
     * @param bearer    the bearer token to send, or null for none
     * @param in        the stdin to read protocol lines from
     * @param out       the stdout to write protocol lines to (diagnostics go
     *                  to stderr, never here)
     */
    static void runForwarder(String url, String bearer, InputStream in, PrintStream out) {
        String sessionId = null;
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.isBlank()) {
                    continue;
                }
                String reply;
                try {
                    ForwardResult result = post(url, bearer, sessionId, line);
                    // The broker sends Mcp-Session-Id ONLY on the initialize
                    // response (verified against the MCP SDK's streamable
                    // transport: post-init 200/202 responses and all 4xx/5xx
                    // omit it). Update the learned id only when the header is
                    // present, so a header-less response cannot null out the
                    // session (which would make every later request go
                    // header-less and be rejected by the broker with 400).
                    if (result.sessionId() != null) {
                        sessionId = result.sessionId();
                    }
                    reply = result.body();
                } catch (Exception e) {
                    logger.warn("Proxy request failed: {}", e.toString(), e);
                    reply = errorReply(line);
                }
                if (reply != null) {
                    out.println(reply);
                }
            }
        } catch (IOException e) {
            // EOF and read failures are both clean exits: the agent closed
            // its side of the pipe.
            logger.info("Proxy stdin closed: {}", e.getMessage());
        }
        out.flush();
    }

    /**
     * POSTs one JSON-RPC line to the endpoint and unwraps the reply.
     *
     * @param url       the endpoint
     * @param bearer    the bearer token, or null
     * @param sessionId the learned {@code Mcp-Session-Id}, or null (the first request)
     * @param line      the JSON-RPC line to POST
     * @return the reply body (one JSON line or unwrapped SSE payloads), or
     *         null when the endpoint accepted a notification (202 / empty body)
     */
    private static ForwardResult post(String url, String bearer, String sessionId, String line)
            throws IOException {
        HttpURLConnection connection = (HttpURLConnection) URI.create(url).toURL().openConnection();
        try {
            connection.setRequestMethod("POST");
            connection.setConnectTimeout(TIMEOUT_MILLIS);
            connection.setReadTimeout(TIMEOUT_MILLIS);
            connection.setDoOutput(true);
            connection.setRequestProperty("Content-Type", "application/json");
            connection.setRequestProperty("Accept", ACCEPT);
            if (bearer != null && !bearer.isBlank()) {
                connection.setRequestProperty("Authorization", "Bearer " + bearer);
            }
            if (sessionId != null && !sessionId.isBlank()) {
                connection.setRequestProperty("Mcp-Session-Id", sessionId);
            }
            try (var outBody = connection.getOutputStream()) {
                outBody.write(line.getBytes(StandardCharsets.UTF_8));
            }
            int status = connection.getResponseCode();
            // Capture the session id from ANY response header (200, 202, even
            // some errors), so the next request echoes it.
            String newSession = connection.getHeaderField("Mcp-Session-Id");
            String body;
            if (status >= 200 && status < 300) {
                body = readBody(connection);
            } else {
                // An error status: forward the broker's own JSON-RPC error
                // body (it carries the precise code and message, e.g. an
                // unknown-method error) when it parses as a JSON-RPC error
                // object (id + error present); otherwise substitute a generic
                // error for the request's id.
                String errorBody = null;
                try {
                    if (connection.getErrorStream() != null) {
                        errorBody = new String(
                                connection.getErrorStream().readAllBytes(), StandardCharsets.UTF_8).strip();
                    }
                } catch (IOException e) {
                    // A half-read error body is not fatal: fall back to the
                    // generic substitution.
                    errorBody = null;
                }
                body = brokerJsonRpcError(errorBody, line, status);
            }
            return new ForwardResult(newSession, body);
        } finally {
            connection.disconnect();
        }
    }

    private record ForwardResult(String sessionId, String body) {
    }

    /**
     * Reads the response body: for a JSON content type the whole body is one
     * protocol line; for an SSE stream every {@code data:} line's payload is
     * one protocol line (the {@code data:} payloads are joined into the
     * returned string as newline-separated lines; a single-message stream is
     * the common case and reads as one line).
     */
    private static String readBody(HttpURLConnection connection) throws IOException {
        String contentType = connection.getContentType();
        boolean sse = contentType != null && contentType.contains("text/event-stream");
        InputStream stream = connection.getInputStream();
        if (stream == null) {
            // A 2xx with no body (e.g. an empty response): nothing to write.
            return null;
        }
        String body;
        if (sse) {
            body = readSse(stream);
        } else {
            body = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        }
        return body == null || body.isBlank() ? null : body.strip();
    }

    /**
     * Extracts the JSON-RPC messages from an SSE stream: every {@code data:}
     * line's payload (leading whitespace after the colon removed) is one
     * message; {@code event:} lines, comments ({@code :}), and blank lines
     * are framing and are ignored. Multiple messages (a rare multi-frame
     * reply) are returned newline-joined; the caller writes each line to
     * stdout.
     */
    static String readSse(InputStream sse) throws IOException {
        List<String> messages = new ArrayList<>();
        BufferedReader reader = new BufferedReader(new InputStreamReader(sse, StandardCharsets.UTF_8));
        String line;
        while ((line = reader.readLine()) != null) {
            if (line.startsWith("data:")) {
                String payload = line.substring("data:".length()).stripLeading();
                if (!payload.isEmpty()) {
                    messages.add(payload);
                }
            }
        }
        return messages.isEmpty() ? null : String.join("\n", messages);
    }

    /**
     * Builds a JSON-RPC error reply carrying the request's id when the line
     * parses, so the agent's request fails cleanly. A line that does not
     * parse (not JSON-RPC) cannot have its id recovered: nothing is written
     * (the caller continues; the diagnostic is on stderr).
     */
    private static String errorReply(String line) {
        return errorReply(line, null);
    }

    /**
     * Chooses the reply for a non-2xx endpoint response: the broker's OWN
     * JSON-RPC error body when it parses as a JSON-RPC error object (both
     * {@code id} and {@code error} fields present - the shape the broker's
     * streamable transport emits for errors such as unknown method or
     * invalid params), so its precise code and message survive end-to-end.
     * Any other body (non-JSON, JSON without the error shape) falls back to
     * the generic substitution.
     *
     * @param errorBody the broker's error body, or null/blank when it had none
     * @param line      the JSON-RPC line that was sent (for the id in the fallback)
     * @param httpStatus the HTTP status (for the fallback's message)
     * @return the reply line, or null (the fallback already decided there is
     *         nothing to write)
     */
    private static String brokerJsonRpcError(String errorBody, String line, Integer httpStatus) {
        if (errorBody != null && !errorBody.isBlank()) {
            try {
                JsonNode parsed = JsonUtils.getObjectMapper().readTree(errorBody);
                // The forwarded body must stay ONE stdout line: a pretty-printed
                // multi-line JSON-RPC error would break the agent's line protocol.
                // (JIPipe's own broker writes compact single-line errors; this
                // also guards a foreign endpoint.)
                if (parsed != null && parsed.isObject()
                        && parsed.has("id") && parsed.has("error")
                        && errorBody.indexOf('\n') < 0 && errorBody.indexOf('\r') < 0) {
                    return errorBody.trim();
                }
            } catch (Exception e) {
                // Not parseable JSON: fall through to the generic substitution.
            }
        }
        return errorReply(line, httpStatus);
    }

    private static String errorReply(String line, Integer httpStatus) {
        try {
            JsonNode request = JsonUtils.getObjectMapper().readTree(line);
            JsonNode id = request.get("id");
            String message = "JIPipe MCP endpoint request failed"
                    + (httpStatus != null ? " (HTTP " + httpStatus + ")" : "");
            java.util.LinkedHashMap<String, Object> error = new java.util.LinkedHashMap<>();
            error.put("code", -32000);
            error.put("message", message);
            java.util.LinkedHashMap<String, Object> reply = new java.util.LinkedHashMap<>();
            reply.put("jsonrpc", "2.0");
            reply.put("error", error);
            // Notifications (no id) keep a JSON null id, per the JSON-RPC spec.
            reply.put("id", (id == null || id.isNull()) ? null : id);
            return JsonUtils.getObjectMapper().writeValueAsString(reply);
        } catch (Exception e) {
            // Not parseable JSON-RPC: no id to report with, nothing to write.
            return null;
        }
    }
}
