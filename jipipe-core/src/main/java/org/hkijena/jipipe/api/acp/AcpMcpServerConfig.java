package org.hkijena.jipipe.api.acp;

import com.agentclientprotocol.sdk.spec.AcpSchema;
import org.hkijena.jipipe.api.servers.SharedServerDiscoveryFile;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Factories for the MCP server descriptors JIPipe passes to an agent in
 * {@code session/new}: an HTTP server (the local JIPipe MCP endpoint) and a
 * stdio server (the bundled proxy fallback). The session manager (task 7)
 * collects these into the request's {@code mcpServers} list.
 * <p>
 * The factories return the SDK's {@link AcpSchema.McpServer} values directly
 * so callers keep them as the schema type. The SDK requires {@code args},
 * {@code env} and {@code headers} to be present on the wire: null inputs are
 * normalized to empty lists here, never left null.
 */
public final class AcpMcpServerConfig {
    private AcpMcpServerConfig() {
        // Utility class - no instantiation.
    }

    /**
     * Builds an HTTP MCP server descriptor. A null or blank bearer token is
     * omitted: no {@code Authorization} header is sent, rather than an empty
     * one.
     *
     * @param name        a name for the server, shown to people
     * @param url         the server's URL
     * @param bearerToken the bearer token to send, or null/blank for none
     * @return the HTTP server descriptor
     */
    public static AcpSchema.McpServer http(String name, String url, String bearerToken) {
        List<AcpSchema.HttpHeader> headers = new ArrayList<>();
        if (bearerToken != null && !bearerToken.isBlank()) {
            headers.add(new AcpSchema.HttpHeader("Authorization", "Bearer " + bearerToken));
        }
        return new AcpSchema.McpServerHttp(name, url, headers);
    }

    /**
     * Builds a stdio MCP server descriptor: the agent starts {@code command}
     * as a child process with {@code args} and talks to it over stdin/stdout.
     * No environment variables are set; the server inherits the agent's
     * environment.
     *
     * @param name    a name for the server, shown to people
     * @param command the absolute path of the server's executable
     * @param args    the command-line arguments, or null for none
     * @return the stdio server descriptor
     */
    public static AcpSchema.McpServer stdio(String name, String command, List<String> args) {
        List<String> safeArgs = args == null ? List.of() : args;
        return new AcpSchema.McpServerStdio(name, command, safeArgs, List.of());
    }

    /**
     * Discovers the running JIPipe MCP broker and returns its HTTP descriptor
     * for an agent's {@code session/new} / {@code session/load} request: the
     * broker URL and port come from the shared discovery file, the bearer
     * token (when the token file exists) from {@code <user dir>/mcp/token}.
     * <p>
     * Fail-soft by design: a missing or stale discovery file (the layer
     * disabled, the broker never started or dead) yields an empty list, so a
     * session opens without MCP tools rather than failing. A PID liveness
     * check filters the stale-discovery case; a broker that dies between
     * this check and the agent's first tool call degrades to failed tool
     * calls, never a failed session.
     *
     * @param userDir the JIPipe user directory (home of {@code mcp/discovery.json})
     * @return the descriptor list: exactly one HTTP server when the broker
     *         is discoverable, otherwise empty
     */
    public static List<AcpSchema.McpServer> discoverSessionServers(Path userDir) {
        if (userDir == null) {
            return List.of();
        }
        try {
            Path discoveryFile = userDir.resolve("mcp").resolve("discovery.json");
            SharedServerDiscoveryFile.DiscoveryData data = SharedServerDiscoveryFile.read(discoveryFile);
            if (data == null || !SharedServerDiscoveryFile.isPidAlive(data.getPid())) {
                return List.of();
            }
            Path tokenFile = userDir.resolve("mcp").resolve("token");
            String token = null;
            // The token is optional (the require-token setting decides
            // whether the endpoint demands it): a missing or unreadable
            // token file only drops the header, never the descriptor.
            try {
                String read = Files.readString(tokenFile).strip();
                token = read.isEmpty() ? null : read;
            } catch (IOException ignored) {
                // No token file: the descriptor is offered without auth.
            }
            return List.of(http("jipipe",
                    "http://127.0.0.1:" + data.getPort() + "/mcp",
                    token));
        } catch (Exception e) {
            // Any failure (unreadable files, malformed discovery) degrades to
            // "no MCP server offered", never a failed session open.
            return List.of();
        }
    }
}
