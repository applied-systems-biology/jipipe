package org.hkijena.jipipe.api.acp;

import com.agentclientprotocol.sdk.client.transport.AgentParameters;
import com.agentclientprotocol.sdk.client.transport.StdioAcpClientTransport;
import com.agentclientprotocol.sdk.spec.AcpClientTransport;

/**
 * Creates ACP client transports from {@link AcpLaunchConfig}s.
 * <p>
 * The stdio transport spawns the agent as a child process and speaks
 * newline-delimited JSON-RPC over its stdin/stdout. Constructing it resolves
 * the SDK's default JSON mapper immediately (ServiceLoader over the
 * {@code acp-json-jackson3} module), so a missing JSON module fails fast here
 * rather than on first message.
 */
public final class AcpTransportFactory {
    private AcpTransportFactory() {
    }

    /**
     * Creates a stdio transport for the agent described by the config.
     *
     * @param config the launch config, must have a non-null command
     * @return the new transport, not yet connected
     */
    public static AcpClientTransport create(AcpLaunchConfig config) {
        if (config == null) {
            throw new IllegalArgumentException("Config must not be null");
        }
        if (config.getCommand() == null || config.getCommand().isBlank()) {
            throw new IllegalArgumentException("Config must have a command");
        }
        return new StdioAcpClientTransport(AgentParameters.builder(config.getCommand())
                .args(config.getArgs().toArray(new String[0]))
                .env(config.getEnv())
                .inheritEnvironment(config.isInheritEnvironment())
                .build());
    }
}
