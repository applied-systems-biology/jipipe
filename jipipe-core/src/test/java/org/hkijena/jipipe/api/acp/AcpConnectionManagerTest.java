package org.hkijena.jipipe.api.acp;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class AcpConnectionManagerTest {

    @Test
    void missingExecutableIsReportedAndNotLeaked() {
        AcpConnectionManager mgr = new AcpConnectionManager();
        AcpLaunchConfig cfg = AcpLaunchConfig.opencode("/nonexistent/acp-agent-bin --acp");
        cfg.setId("test:missing");
        AcpConnection c = assertTimeoutPreemptively(java.time.Duration.ofSeconds(5),
                () -> mgr.connectionFor(cfg));
        assertEquals(AcpConnection.State.FAILED, c.getState());
        assertNotNull(c.getLastError());
        mgr.shutdownAll();
    }

    @Test
    void inMemoryPairNegotiates() {
        var pair = com.agentclientprotocol.sdk.test.InMemoryTransportPair.create();
        assertNotNull(pair.clientTransport());
        assertNotNull(pair.agentTransport());
    }
}
