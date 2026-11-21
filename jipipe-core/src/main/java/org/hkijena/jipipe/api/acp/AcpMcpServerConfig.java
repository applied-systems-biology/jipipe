package org.hkijena.jipipe.api.acp;

import com.agentclientprotocol.sdk.spec.AcpSchema;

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
}
