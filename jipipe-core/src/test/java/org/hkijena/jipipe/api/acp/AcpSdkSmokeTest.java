package org.hkijena.jipipe.api.acp;

import com.agentclientprotocol.sdk.client.AcpClient;
import com.agentclientprotocol.sdk.client.AcpSyncClient;
import com.agentclientprotocol.sdk.client.transport.AgentParameters;
import com.agentclientprotocol.sdk.client.transport.StdioAcpClientTransport;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Smoke test: the ACP SDK classes wire up around a real stdio transport.
 * The client is constructed and closed WITHOUT connecting or initializing,
 * so no agent process ever needs to respond to the protocol. Constructing the
 * transport already resolves the default JSON mapper, so this also proves the
 * acp-json-jackson3 service registration is found on the classpath.
 */
class AcpSdkSmokeTest {

    @Test
    void constructsAndClosesClientWithoutConnecting() {
        AcpSyncClient client = AcpClient.sync(
                new StdioAcpClientTransport(AgentParameters.builder("/bin/echo").build()))
                .build();
        assertNotNull(client);
        client.close();
    }
}
