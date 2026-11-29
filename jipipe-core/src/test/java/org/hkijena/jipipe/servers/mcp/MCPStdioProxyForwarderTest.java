package org.hkijena.jipipe.servers.mcp;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Pins the non-trivial logic of {@link MCPStdioProxyMain}'s forwarder: SSE
 * {@code data:} frame extraction (a streamable-HTTP response can be an SSE
 * stream instead of a plain JSON body) and the {@code Mcp-Session-Id} header
 * echo. The mock is faithful to the real broker: it sends the session id ONLY
 * on the first (initialize) response; every later 200 response omits the
 * header. The test therefore asserts the id is still echoed on the THIRD
 * request - the regression where a header-less response nulls the learned id
 * (and request 3+ then goes header-less and is rejected by the broker with
 * 400). The endpoint is the JDK's built-in {@link HttpServer}, so no network,
 * no SDK, no Swing.
 */
class MCPStdioProxyForwarderTest {

    private HttpServer server;
    private String url;
    private final List<String> seenRequestHeaders = new CopyOnWriteArrayList<>();
    private final AtomicInteger requestCount = new AtomicInteger();
    private ByteArrayOutputStream capturedStdout;

    @BeforeEach
    void setUp() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        capturedStdout = new ByteArrayOutputStream();
        server.createContext("/mcp", exchange -> {
            seenRequestHeaders.add(exchange.getRequestHeaders().getFirst("Mcp-Session-Id"));
            int call = requestCount.incrementAndGet();
            if (call == 1) {
                // The initialize response: the only one that mints/echoes the
                // session header (faithful to the broker's streamable
                // transport), delivered as an SSE stream.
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
                // Post-initialize: a plain JSON body and NO session header.
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                byte[] body = ("{\"jsonrpc\":\"2.0\",\"id\":" + call
                        + ",\"result\":{\"ok\":true}}").getBytes(StandardCharsets.UTF_8);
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
    void sseResponseIsUnwrappedAndSessionIdSurvivesHeaderlessResponses() {
        // The package-visible forward loop: stdin lines -> endpoint -> stdout.
        // Three requests: initialize (SSE + session header), then two
        // post-initialize (plain JSON, no header).
        String stdin = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\"}\n"
                + "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/list\"}\n"
                + "{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"tools/list\"}\n";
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
        // "data:" framing); the two plain JSON bodies pass through as lines.
        assertEquals(3, lines.size(), "stdout was: " + stdout);
        assertEquals("{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{\"ok\":true}}", lines.get(0));
        assertEquals("{\"jsonrpc\":\"2.0\",\"id\":2,\"result\":{\"ok\":true}}", lines.get(1));
        assertEquals("{\"jsonrpc\":\"2.0\",\"id\":3,\"result\":{\"ok\":true}}", lines.get(2));
        // The session id learned from the FIRST (initialize) response is still
        // echoed on the SECOND and THIRD requests, even though both responses
        // omitted the header. This is the regression: a naive
        // sessionId = result.sessionId() overwrite would null it after the
        // second response, sending the third header-less (broker 400).
        assertEquals(3, seenRequestHeaders.size());
        assertNull(seenRequestHeaders.get(0));
        assertEquals("sess-1", seenRequestHeaders.get(1));
        assertEquals("sess-1", seenRequestHeaders.get(2));
    }
}
