package org.hkijena.jipipe.api.acp;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.List;

/**
 * Ready-to-use prompts that tell an ACP agent how to attach JIPipe's MCP
 * server. The AI store's MCP card copies these to the clipboard so the user
 * can paste them straight into the agent.
 * <p>
 * <b>Secrets discipline.</b> The bearer token is NEVER embedded in a URL. The
 * HTTP prompt names the {@code Authorization: Bearer <token>} header; the stdio
 * prompt references the token by its FILE path (the proxy reads it from the
 * file at startup) so the raw token does not even appear in the prompt text.
 * <p>
 * Engine-level (no Swing): pure string building, unit-testable.
 */
public final class AcpMcpPromptGenerator {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private AcpMcpPromptGenerator() {
        // Utility class - no instantiation.
    }

    /**
     * The prompt for an agent that attaches MCP servers over streamable HTTP
     * (the preferred transport): add a JIPipe MCP server at the endpoint and
     * confirm by calling {@code list_operations}. A null or blank token omits
     * the Authorization sentence entirely (no empty header is named).
     *
     * @param url   the endpoint, e.g. {@code http://127.0.0.1:8781/mcp}
     * @param token the bearer token, or null/blank for no authentication
     * @return the prompt text
     */
    public static String http(String url, String token) {
        StringBuilder sb = new StringBuilder();
        sb.append("Add a JIPipe MCP server over streamable HTTP at ")
                .append(url)
                .append(". When you send requests to it");
        if (token != null && !token.isBlank()) {
            sb.append(", authenticate with the header \"Authorization: Bearer ")
                    .append(token)
                    .append("\"");
        }
        sb.append(". After adding it, confirm the connection by calling the ")
                .append("list_operations tool - you should see JIPipe's automation ")
                .append("operations in the result.");
        return sb.toString();
    }

    /**
     * The prompt for an agent that can only attach MCP servers as stdio
     * child processes (the fallback transport): the proxy
     * ({@code org.hkijena.jipipe.servers.mcp.MCPStdioProxyMain}) bridges the
     * agent's stdin/stdout to JIPipe's local HTTP endpoint. The launch command
     * is presented as a JSON {@code {"command": ..., "args": [...]}} object
     * (config files take arrays; this also sidesteps shell-quoting a huge
     * classpath). When a token file path is given, it is appended to the
     * presented args as {@code --token-file <path>} (so the agent runs the
     * command exactly as shown) and the prompt explains that the proxy reads
     * the bearer token from that file - the raw token never appears in the
     * prompt. A null token file path omits both the argument and the sentence
     * (the proxy then sends no Authorization header).
     *
     * @param command       the base launch command array (java binary, -cp,
     *                      curated classpath, the proxy main class,
     *                      {@code --url}, the endpoint)
     * @param tokenFilePath the token file the proxy reads its bearer token
     *                      from, or null for no authentication
     * @return the prompt text
     */
    public static String stdio(List<String> command, String tokenFilePath) {
        List<String> presented = new java.util.ArrayList<>(command);
        boolean hasTokenFile = tokenFilePath != null && !tokenFilePath.isBlank();
        if (hasTokenFile) {
            presented.add("--token-file");
            presented.add(tokenFilePath);
        }
        StringBuilder sb = new StringBuilder();
        sb.append("Add a JIPipe MCP server as a stdio child process. Configure it with: ")
                .append(commandJson(presented));
        if (hasTokenFile) {
            sb.append(" The --token-file argument points the proxy at the bearer token file, ")
                    .append("which it reads at startup, so the token itself never appears in the ")
                    .append("configuration.");
        }
        sb.append(" After adding it, confirm the connection by calling the ")
                .append("list_operations tool - you should see JIPipe's automation ")
                .append("operations in the result.");
        return sb.toString();
    }

    /**
     * The prompt that asks an agent to emit its ACP launch JSON: the command
     * and args a client would use to start the agent as an ACP agent, so the
     * user can add it as a custom agent in JIPipe.
     *
     * @param agentName the agent's display name (so the request is clear which
     *                  agent is being asked)
     * @return the prompt text
     */
    public static String acpLaunchJson(String agentName) {
        return "Please emit your ACP launch configuration as JSON: the exact command and "
                + "arguments a client would use to start " + (agentName != null ? agentName : "the agent")
                + " as an ACP agent (stdio transport). Reply with only the JSON object, "
                + "for example {\"command\": \"...\", \"args\": [...]}, so I can add it "
                + "as a custom agent in JIPipe.";
    }

    /**
     * Renders the launch command as a JSON object of the form
     * {@code {"command": <first element>, "args": [<remaining elements>]}}.
     * The JSON escaping is Jackson's, so a classpath with backslashes (Windows)
     * or quotes survives.
     *
     * @param command the launch command array, never null and non-empty
     * @return the JSON text
     */
    private static String commandJson(List<String> command) {
        try {
            String first = command.isEmpty() ? "" : command.get(0);
            List<String> args = command.size() > 1 ? command.subList(1, command.size()) : List.of();
            java.util.LinkedHashMap<String, Object> object = new java.util.LinkedHashMap<>();
            object.put("command", first);
            object.put("args", args);
            return MAPPER.writeValueAsString(object);
        } catch (JsonProcessingException e) {
            // Cannot happen for a String/list payload; degrade to a readable
            // plain rendering rather than throwing from a prompt generator.
            return "command: " + String.join(" ", command);
        }
    }
}
