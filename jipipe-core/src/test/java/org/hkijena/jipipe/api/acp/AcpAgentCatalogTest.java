package org.hkijena.jipipe.api.acp;

import org.junit.jupiter.api.Test;
import java.net.URI;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class AcpAgentCatalogTest {
    private static final String JSON = """
        {"version":"1","agents":[
          {"id":"amp-acp","name":"Amp","version":"0.13.0","description":"ACP wrapper for Amp",
           "distribution":{"binary":{"linux-x86_64":{"archive":"https://example.com/amp.tar.gz","cmd":"./amp-acp","sha256":"abc"}}}},
          {"id":"agoragentic-acp","name":"Agoragentic","version":"1.3.0","description":"x",
           "distribution":{"npx":{"package":"agoragentic-mcp@1.3.0","args":["--acp"]}}}
        ],"extensions":{}}
        """;

    @Test
    void parsesBinaryAndNpxAgents() {
        var list = AcpAgentCatalog.parse(JSON);
        assertEquals(2, list.size());
        assertEquals("binary", list.get(0).distributionKind());
        assertEquals("linux-x86_64", list.get(0).distribution("binary").platforms().keySet().iterator().next());
        assertEquals("npx", list.get(1).distributionKind());
        assertEquals("agoragentic-mcp@1.3.0", list.get(1).distribution("npx").packageName());
    }

    @Test
    void parsesTheBinaryPlatformArgs() {
        // The registry declares per-platform args for binary agents (opencode: ["acp"],
        // cursor: ["acp"], harn: ["serve", "acp"]); dropping them spawns the agent's
        // interactive UI instead of its ACP server, which never answers initialize.
        String json = """
            {"agents":[{"id":"opencode","name":"OpenCode","version":"2.3.2","description":"x",
             "distribution":{"binary":{"linux-x86_64":{"archive":"https://example.com/opencode.tar.gz",
               "cmd":"./opencode","args":["acp"],"sha256":"abc"}}}}]}
            """;
        var entry = AcpAgentCatalog.parse(json).get(0);
        assertEquals(List.of("acp"),
                entry.distribution("binary").platforms().get("linux-x86_64").args());
    }

    @Test
    void absentBinaryArgsParseAsEmpty() {
        var entry = AcpAgentCatalog.parse(JSON).get(0);
        assertEquals(List.of(),
                entry.distribution("binary").platforms().get("linux-x86_64").args(),
                "a platform without args must launch with none, not null");
    }

    @Test
    void fetchFollowsRedirects() throws Exception {
        String registryBody = """
            {"agents":[{"id":"test-agent","name":"Test Agent","version":"1.0",
              "distribution":{"binary":{"linux-x86_64":{"archive":"http://example.invalid/a.tar.gz","cmd":"agent","sha256":"x"}}}}]}
            """;
        com.sun.net.httpserver.HttpServer server = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress(0), 0);
        try {
            server.createContext("/registry", exchange -> {
                exchange.getResponseHeaders().add("Location", "/registry-final");
                exchange.sendResponseHeaders(302, -1);
                exchange.close();
            });
            server.createContext("/registry-final", exchange -> {
                byte[] body = registryBody.getBytes(java.nio.charset.StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
                exchange.close();
            });
            server.start();
            int port = server.getAddress().getPort();
            var entries = AcpAgentCatalog.fetch(URI.create("http://localhost:" + port + "/registry"),
                    null, java.time.Duration.ofSeconds(5), null);
            assertEquals(1, entries.size());
            assertEquals("test-agent", entries.get(0).id());
        } finally {
            server.stop(0);
        }
    }
}
