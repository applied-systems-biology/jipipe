/*
 * Copyright by Zoltán Cseresnyés, Ruman Gerst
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

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * Pins the launch-config gate: an agent is startable only when its files
 * exist under the install directory (the user installed it through the
 * settings screen). Without the gate, an npx config resolved whenever the
 * npx launcher existed, which offered every catalog agent although nothing
 * was installed.
 */
class AcpAgentRuntimeLaunchConfigTest {

    @TempDir
    Path userDir;

    private static AcpAgentCatalogEntry npxAgent(String id) {
        AcpAgentDistribution npx = new AcpAgentDistribution("npx", "test-pkg", List.of(), null, Map.of());
        return new AcpAgentCatalogEntry(id, "Npx Agent", "1.0.0", null, null, null,
                Map.of("npx", npx));
    }

    private static AcpAgentCatalogEntry binaryAgent(String id, String cmd) {
        AcpAgentBinary platformBinary = new AcpAgentBinary(
                "https://example.invalid/agent.zip", cmd, List.of(), "0000");
        AcpAgentDistribution binary = new AcpAgentDistribution(
                "binary", null, List.of(), null,
                Map.of(AcpAgentInstaller.currentPlatformKey(), platformBinary));
        return new AcpAgentCatalogEntry(id, "Bin Agent", "1.0.0", null, null, null,
                Map.of("binary", binary));
    }

    @Test
    void npxConfigResolvesOnlyWhenInstalled() {
        AcpAgentRuntime runtime = new AcpAgentRuntime(userDir, () -> userDir);
        AcpAgentCatalogEntry entry = npxAgent("agent-npx");

        // Not installed: no config - the installed gate fires BEFORE the
        // launcher is consulted, so this assertion is unconditional (with the
        // old code an existing npx launcher made every catalog agent
        // startable although the user installed none).
        assertNull(runtime.launchConfigFor(entry),
                "an un-installed catalog agent must not be startable");
    }

    @Test
    void binaryConfigResolvesOnlyWhenInstalled() throws Exception {
        AcpAgentRuntime runtime = new AcpAgentRuntime(userDir, () -> userDir);
        AcpAgentCatalogEntry entry = binaryAgent("agent-bin", "test-agent");

        assertNull(runtime.launchConfigFor(entry), "an un-installed binary agent must not be startable");

        // Simulate the settings screen's install: extract the command file
        Path extracted = userDir.resolve(AcpAgentInstaller.INSTALL_DIR).resolve("agent-bin")
                .resolve("1.0.0").resolve("extracted");
        Files.createDirectories(extracted);
        Files.writeString(extracted.resolve("test-agent"), "fake binary");

        AcpLaunchConfig config = runtime.launchConfigFor(entry);
        assertNotNull(config, "an installed binary agent is startable");
        assertEquals(extracted.resolve("test-agent").toString(), config.getCommand());
    }

    @Test
    void resolveConfigHonorsTheInstalledGate() {
        AcpAgentRuntime runtime = new AcpAgentRuntime(userDir, () -> userDir);
        // resolveConfig goes through the catalog cache; without an install
        // directory the config must not resolve (the "New session (last
        // agent)" shortcut and session restore use this path).
        assertNull(runtime.resolveConfig(AcpAgentInstaller.LAUNCH_CONFIG_ID_PREFIX + "missing-agent"),
                "an agent without an install directory must not resolve a config");
    }
}