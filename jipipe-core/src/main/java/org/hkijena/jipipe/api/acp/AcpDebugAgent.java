package org.hkijena.jipipe.api.acp;

import org.hkijena.jipipe.api.automation.endpoint.MCPBrokerClasspath;
import org.hkijena.jipipe.api.automation.endpoint.MCPBrokerClient;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/**
 * The launch-config side of the debug agent: it builds the
 * {@link AcpLaunchConfig} that spawns {@link AcpDebugAgentProcess} in a child
 * JVM, exactly like the MCP broker spawn (the {@code java.home} executable, the
 * curated runtime classpath, one {@code @argfile} token). The debug agent has no
 * external tooling: no PATH lookup, no script extraction, always resolvable.
 * <p>
 * The launch config id is a stable string literal (persisted in session
 * records) and the runtime resolves it without the catalog cache.
 */
public final class AcpDebugAgent {

    /**
     * The stable launch config id of the debug agent (persisted in session records).
     */
    public static final String LAUNCH_CONFIG_ID = "acp:debug-agent";

    /**
     * The display name of the debug agent.
     */
    public static final String AGENT_NAME = "Debug agent (mock)";

    private AcpDebugAgent() {
    }

    /**
     * Builds the launch config that spawns the debug agent process. The agent
     * receives the JIPipe user directory through the {@code JIPIPE_USER_DIR}
     * environment variable (its {@code /mcp} command reads the broker's
     * discovery and token files there).
     *
     * @param userDir the JIPipe user directory
     * @return the launch config
     * @throws IOException when the argfile cannot be written
     */
    public static AcpLaunchConfig launchConfig(Path userDir) throws IOException {
        String javaHome = System.getProperty("java.home");
        String javaExecutable = javaHome + java.io.File.separator + "bin" + java.io.File.separator + "java";

        String classpath = MCPBrokerClasspath.curate(System.getProperty("java.class.path"));
        StringBuilder argFileContent = new StringBuilder();
        for (String token : new String[]{"-cp", classpath, AcpDebugAgentProcess.class.getName()}) {
            if (argFileContent.length() > 0) {
                argFileContent.append(' ');
            }
            argFileContent.append(MCPBrokerClient.argFileToken(token));
        }
        Path argFile = Files.createTempFile("jipipe-debug-agent-args", ".txt");
        argFile.toFile().deleteOnExit();
        Files.writeString(argFile, argFileContent.toString(), StandardCharsets.UTF_8);

        AcpLaunchConfig config = new AcpLaunchConfig();
        config.setId(LAUNCH_CONFIG_ID);
        config.setName(AGENT_NAME);
        config.setCommand(javaExecutable);
        config.setArgs(java.util.List.of("@" + argFile));
        config.setEnv(Map.of("JIPIPE_USER_DIR", userDir.toString()));
        return config;
    }

    /**
     * Convenience for the runtime's resolution path: an
     * {@link java.io.UncheckedIOException} wrapper (a failed argfile write is a
     * hard environment error, but the caller logs and degrades instead of
     * crashing).
     *
     * @param userDir the JIPipe user directory
     * @return the launch config
     */
    public static AcpLaunchConfig launchConfigUnchecked(Path userDir) {
        try {
            return launchConfig(userDir);
        } catch (IOException e) {
            throw new java.io.UncheckedIOException("Cannot write the debug agent argfile", e);
        }
    }
}
