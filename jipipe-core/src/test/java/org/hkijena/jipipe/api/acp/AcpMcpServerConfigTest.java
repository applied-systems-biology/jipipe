/* Copyright by Zoltán Cseresnyés, Ruman Gerst
 *
 * Research Group Applied Systems Biology - Head: Prof. Dr. Marc Thilo Figge
 * https://www.leibniz-hki.de/en/applied-systems-biology.html
 * HKI-Center for Systems Biology of Infection
 * Leibniz Institute for Natural Product Research and Infection Biology - Hans Knöll Institute (HKI)
 * Adolf-Reichwein-Straße 23, 07745 Jena, Germany
 *
 * The project code is licensed under MIT.
 * See the LICENSE file provided with the code for the full license.
 */
package org.hkijena.jipipe.api.acp;

import com.agentclientprotocol.sdk.spec.AcpSchema;
import org.hkijena.jipipe.api.servers.SharedServerDiscoveryFile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pins the fail-soft discovery of the JIPipe MCP broker for agent session
 * opens: a discoverable broker yields exactly one HTTP descriptor; every
 * absence (no files, dead PID, unreadable token) yields an empty list.
 */
class AcpMcpServerConfigTest {

    @Test
    void noDiscoveryFileYieldsNoServers(@TempDir Path userDir) {
        assertTrue(AcpMcpServerConfig.discoverSessionServers(userDir).isEmpty());
    }

    @Test
    void nullUserDirYieldsNoServers() {
        assertTrue(AcpMcpServerConfig.discoverSessionServers(null).isEmpty());
    }

    @Test
    void staleDiscoveryFileYieldsNoServers(@TempDir Path userDir) throws IOException {
        // A PID that cannot exist: the finder's own pid + 1 is not a JIPipe
        // process; isPidAlive is answered by the OS for any live pid, so use
        // a pid beyond the practical range instead.
        SharedServerDiscoveryFile.write(userDir.resolve("mcp").resolve("discovery.json"),
                Long.MAX_VALUE / 2, 4781, "2026-01-01T00:00:00Z");
        assertTrue(AcpMcpServerConfig.discoverSessionServers(userDir).isEmpty());
    }

    @Test
    void liveBrokerYieldsOneHttpServerWithTheToken(@TempDir Path userDir) throws IOException {
        long pid = ProcessHandle.current().pid();
        SharedServerDiscoveryFile.write(userDir.resolve("mcp").resolve("discovery.json"), pid, 4781, "x");
        Files.writeString(userDir.resolve("mcp").resolve("token"), "secret-token\n");

        List<AcpSchema.McpServer> servers = AcpMcpServerConfig.discoverSessionServers(userDir);

        assertEquals(1, servers.size());
        AcpSchema.McpServerHttp http = assertInstanceOf(AcpSchema.McpServerHttp.class, servers.get(0));
        assertEquals("jipipe", http.name());
        assertEquals("http://127.0.0.1:4781/mcp", http.url());
        assertEquals(1, http.headers().size());
        assertEquals("Authorization", http.headers().get(0).name());
        assertEquals("Bearer secret-token", http.headers().get(0).value());
    }

    @Test
    void liveBrokerWithoutTokenFileOmitsTheHeader(@TempDir Path userDir) throws IOException {
        long pid = ProcessHandle.current().pid();
        SharedServerDiscoveryFile.write(userDir.resolve("mcp").resolve("discovery.json"), pid, 4781, "x");

        List<AcpSchema.McpServer> servers = AcpMcpServerConfig.discoverSessionServers(userDir);

        assertEquals(1, servers.size());
        AcpSchema.McpServerHttp http = assertInstanceOf(AcpSchema.McpServerHttp.class, servers.get(0));
        assertTrue(http.headers().isEmpty());
    }
}
