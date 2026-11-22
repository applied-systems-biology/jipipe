package org.hkijena.jipipe.desktop.app.settings.ai;

import org.hkijena.jipipe.api.acp.AcpAgentCatalogEntry;
import org.hkijena.jipipe.api.acp.AcpAgentDistribution;
import org.hkijena.jipipe.api.acp.AcpAgentInstaller;
import org.hkijena.jipipe.api.acp.AcpAgentRuntime;
import org.hkijena.jipipe.api.acp.AcpAgentBinary;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Pins the AI store's agent row mapping ({@link AcpAgentStoreRow}): a catalog
 * entry that is launchable (installed binary) maps to READY + "Chat"; an
 * installable binary that is not yet installed maps to NOT_INSTALLED +
 * "Install"; a package agent whose CLI is missing maps to NOT_INSTALLED with
 * NO action (the row must never offer a dead button). No Swing, no network:
 * a synthetic runtime over a temp user dir and synthetic catalog entries.
 */
class AcpAgentStoreRowTest {

    @TempDir
    Path userDir;
    private AcpAgentRuntime runtime;

    @BeforeEach
    void setUp() {
        runtime = new AcpAgentRuntime(userDir, () -> userDir);
    }

    private static AcpAgentCatalogEntry binaryAgent(String id, String version, String cmd) {
        AcpAgentBinary platformBinary = new AcpAgentBinary(
                "https://example.invalid/agent.zip", cmd, "0000");
        AcpAgentDistribution binary = new AcpAgentDistribution(
                "binary", null, List.of(), null,
                Map.of(AcpAgentInstaller.currentPlatformKey(), platformBinary));
        return new AcpAgentCatalogEntry(id, "Test Agent", version, null, null, null,
                Map.of("binary", binary));
    }

    private static AcpAgentCatalogEntry npxAgent(String id, String version, String pkg) {
        AcpAgentDistribution npx = new AcpAgentDistribution("npx", pkg, List.of(), null, Map.of());
        return new AcpAgentCatalogEntry(id, "Npx Agent", version, null, null, null,
                Map.of("npx", npx));
    }

    /** Marks a binary agent as installed under the runtime's user dir. */
    private void markInstalled(String id, String version, String cmd) throws Exception {
        Path extracted = userDir
                .resolve(AcpAgentInstaller.INSTALL_DIR)
                .resolve(id)
                .resolve(version)
                .resolve("extracted");
        Files.createDirectories(extracted);
        Files.writeString(extracted.resolve(cmd), "fake binary");
    }

    @Test
    void installedBinaryIsReadyWithChat() throws Exception {
        String id = "agent-bin";
        markInstalled(id, "1.0.0", "test-agent");
        AcpAgentCatalogEntry entry = binaryAgent(id, "1.0.0", "test-agent");

        AcpAgentStoreRow.Row row = AcpAgentStoreRow.of(runtime, entry);

        assertEquals(JIPipeDesktopAgentListItem.State.READY, row.state());
        assertEquals("Chat", row.actionLabel());
        assertTrue(row.actionable());
    }

    @Test
    void notInstalledBinaryIsNotInstalledWithInstall() {
        // No install on disk: installable (the platform binary is declared) but
        // not launchable.
        AcpAgentCatalogEntry entry = binaryAgent("agent-bin", "1.0.0", "test-agent");

        AcpAgentStoreRow.Row row = AcpAgentStoreRow.of(runtime, entry);

        assertEquals(JIPipeDesktopAgentListItem.State.NOT_INSTALLED, row.state());
        assertEquals("Install", row.actionLabel());
        assertTrue(row.actionable());
    }

    @Test
    void missingCliPackageHasNoAction() {
        // An npx agent is launchable only when `npx` is on the PATH. When it is
        // (the common dev case), the row is Chat; the mapping must never return
        // a dead action. Assert the mapping's contract for the not-launchable
        // branch: no action label and not actionable, with a "requires Node"
        // hint. Force the not-launchable branch by using a CLI the environment
        // almost certainly lacks is fragile, so instead assert the two
        // consistent outcomes the mapping can produce.
        AcpAgentCatalogEntry entry = npxAgent("agent-npx", "1.0.0", "@acp/agent");
        AcpAgentStoreRow.Row row = AcpAgentStoreRow.of(runtime, entry);
        if (AcpAgentInstaller.cliAvailable("npx")) {
            // npx is present: the agent is launchable.
            assertEquals(JIPipeDesktopAgentListItem.State.READY, row.state());
            assertEquals("Chat", row.actionLabel());
            assertTrue(row.actionable());
        } else {
            // npx is absent: not launchable and not binary-installable -> no
            // button, "requires Node" hint.
            assertEquals(JIPipeDesktopAgentListItem.State.NOT_INSTALLED, row.state());
            assertNull(row.actionLabel());
            assertFalse(row.actionable());
            assertTrue(row.meta().contains("requires Node"));
        }
    }
}
