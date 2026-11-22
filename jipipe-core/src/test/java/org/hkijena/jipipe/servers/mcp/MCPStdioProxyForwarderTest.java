package org.hkijena.jipipe.servers.mcp;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.PrintStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Pins the non-trivial logic of {@link MCPStdioProxyMain}'s forwarder: SSE
 * {@code data:} frame extraction (a streamable-HTTP response can be an SSE
 * stream instead of a plain JSON body) and the {@code Mcp-Session-Id} header
 * echo (the session id learned from the initialize response must be sent on
 * every subsequent request). The endpoint is the JDK's built-in
 * {@link HttpServer}, so no network, no SDK, no Swing.
 */
class MCPStdioProxyForwarderTest {

    private HttpServer server;
    private String url;
    private final List<String> seenRequestHeaders = new CopyOnWriteArrayList<>();
    private ByteArrayOutputStream capturedStdout;

    @BeforeEach
    void setUp() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        capturedStdout = new ByteArrayOutputStream();
        // First request (no session header yet): respond as an SSE stream
        // carrying one JSON-RPC response, and mint a session id.
        server.createContext("/mcp", exchange -> {
            seenRequestHeaders.add(exchange.getRequestHeaders().getFirst("Mcp-Session-Id"));
            String sessionId = exchange.getRequestHeaders().getFirst("Mcp-Session-Id");
            if (sessionId == null) {
                exchange.getResponseHeaders().add("Mcp-Session-Id", "sess-1");
                exchange.getResponseHeaders().add("Content-Type", "text/event-stream");
                String sse = "event: message\n"
                        + "data: {\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{\"ok\":true}}\n"
                        + "\n";
                byte[] body = sse.getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, body.length);
                try (var out = exchange.getResponseBody()) {
                    out.write(body);
                }
            } else {
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                byte[] body = "{\"jsonrpc\":\"2.0\",\"id\":2,\"result\":{\"ok\":true}}"
                        .getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, body.length);
                try (var out = exchange.getResponseBody()) {
                    out.write(body);
                }
            }
            exchange.close();
        });
        server.start();
        url = "http://127.0.0.1:" + server.getAddress().getPort() + "/mcp";
    }

    @AfterEach
    void tearDown() {
        server.stop(0);
    }

    @Test
    void sseResponseIsUnwrappedAndSessionIdEchoedOnNextRequest() {
        // The package-visible forward loop: stdin lines -> endpoint -> stdout.
        String stdin = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\"}\n"
                + "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/list\"}\n";
        MCPStdioProxyMain.runForwarder(
                url, null,
                new ByteArrayInputStream(stdin.getBytes(StandardCharsets.UTF_8)),
                new PrintStream(capturedStdout, true, StandardCharsets.UTF_8));

        String stdout = capturedStdout.toString(StandardCharsets.UTF_8);
        List<String> lines = new ArrayList<>();
        for (String line : stdout.split("\\R")) {
            if (!line.isBlank()) {
                lines.add(line);
            }
        }
        // The SSE data payload is unwrapped to one stdout line (no "event:" or
        // "data:" framing), and the plain JSON body passes through as one line.
        assertEquals(2, lines.size(), "stdout was: " + stdout);
        assertEquals("{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{\"ok\":true}}", lines.get(0));
        assertEquals("{\"jsonrpc\":\"2.0\",\"id\":2,\"result\":{\"ok\":true}}", lines.get(1));
        // The first request carried no session header; the second echoed the
        // id learned from the first response.
        assertEquals(2, seenRequestHeaders.size());
        assertNull(seenRequestHeaders.get(0));
        assertEquals("sess-1", seenRequestHeaders.get(1));
    }
}
