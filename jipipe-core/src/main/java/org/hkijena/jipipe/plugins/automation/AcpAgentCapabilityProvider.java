package org.hkijena.jipipe.plugins.automation;

import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.api.acp.AcpAgentBinary;
import org.hkijena.jipipe.api.acp.AcpAgentCatalog;
import org.hkijena.jipipe.api.acp.AcpAgentCatalogEntry;
import org.hkijena.jipipe.api.acp.AcpAgentDistribution;
import org.hkijena.jipipe.api.acp.AcpAgentInstaller;
import org.hkijena.jipipe.api.capabilities.JIPipeCapabilityStatus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * The presence probe of the {@code acp:agent} capability: at least one
 * launchable agent makes the capability available.
 * <p>
 * The probe is consulted on EVERY status query (potentially on the event
 * dispatch thread), so it must be cheap and OFFLINE:
 * <ul>
 * <li>the agent catalog is read from its CACHE FILE ONLY (a missing, empty,
 *     or corrupt cache means "no catalog agents known" - the probe never
 *     fetches; the agent picker's background refresh fills the cache);</li>
 * <li>for each cached entry the distribution kind is checked: a binary agent
 *     is launchable when its installed command exists on disk (the installer's
 *     {@code <userDir>/ai/acp-agents/<id>/<version>/extracted/<cmd>} layout,
 *     iterating the versions when the entry's version is unknown); an npx or
 *     uvx agent is launchable when the required CLI is on the PATH;</li>
 * <li>any hit is {@link JIPipeCapabilityStatus.State#AVAILABLE}; otherwise
 *     UNAVAILABLE.</li>
 * </ul>
 * The probe is exception-proof: any failure (a missing user dir, an unreadable
 * cache, an unexpected catalog shape) degrades to UNAVAILABLE with a single
 * logged warning, never a thrown exception (a throwing probe would break the
 * whole capability query).
 * <p>
 * Engine-level (no Swing): the probe reads only the file system and the
 * PATH, so it runs on any thread.
 */
final class AcpAgentCapabilityProvider {

    private static final Logger logger = LoggerFactory.getLogger(AcpAgentCapabilityProvider.class);

    private AcpAgentCapabilityProvider() {
        // Utility class - no instantiation.
    }

    /**
     * The presence probe of the {@code acp:agent} capability.
     *
     * @return the probe, never null
     */
    static java.util.function.Supplier<JIPipeCapabilityStatus.State> probe() {
        return AcpAgentCapabilityProvider::probeState;
    }

    private static JIPipeCapabilityStatus.State probeState() {
        try {
            Path userDir = JIPipe.getJIPipeUserDir(false);
            if (userDir == null) {
                return JIPipeCapabilityStatus.State.UNAVAILABLE;
            }
            List<AcpAgentCatalogEntry> entries = AcpAgentCatalog.loadCached(
                    userDir.resolve("ai/acp-registry.json"));
            for (AcpAgentCatalogEntry entry : entries) {
                if (isLaunchable(entry, userDir)) {
                    return JIPipeCapabilityStatus.State.AVAILABLE;
                }
            }
            return JIPipeCapabilityStatus.State.UNAVAILABLE;
        } catch (RuntimeException e) {
            // A probe must never throw (it runs on every status query,
            // potentially on the EDT): log once and report unavailable.
            logger.warn("The acp:agent presence probe failed; reporting unavailable: {}",
                    e.toString(), e);
            return JIPipeCapabilityStatus.State.UNAVAILABLE;
        }
    }

    /**
     * Whether one cached catalog entry is launchable right now: its preferred
     * distribution kind is checked (binary: installed command on disk; npx/uvx:
     * the CLI on the PATH). An entry with no distribution is not launchable.
     */
    private static boolean isLaunchable(AcpAgentCatalogEntry entry, Path userDir) {
        if (entry == null) {
            return false;
        }
        String kind = entry.distributionKind();
        if (kind == null) {
            return false;
        }
        switch (kind) {
            case "binary":
                return installedCommandExists(entry, userDir);
            case "npx":
                return AcpAgentInstaller.cliAvailable("npx");
            case "uvx":
                return AcpAgentInstaller.cliAvailable("uvx");
            default:
                // An unknown distribution kind: not launchable by this probe.
                return false;
        }
    }

    /**
     * Whether a binary catalog entry has its command installed on disk. The
     * install layout is the installer's
     * {@code <userDir>/ai/acp-agents/<id>/<version>/extracted/<cmd>} (with the
     * single top-level directory fallback, mirroring
     * {@link AcpAgentInstaller}'s locate logic). When the entry carries no
     * version, the versions directory is iterated (any installed version
     * counts).
     */
    private static boolean installedCommandExists(AcpAgentCatalogEntry entry, Path userDir) {
        AcpAgentDistribution binary = entry.distribution("binary");
        if (binary == null) {
            return false;
        }
        String platformKey = AcpAgentInstaller.currentPlatformKey();
        AcpAgentBinary platformBinary = binary.platforms().get(platformKey);
        if (platformBinary == null || platformBinary.cmd() == null) {
            return false;
        }
        String cmd = stripLeadingDotSlash(platformBinary.cmd());
        if (cmd == null) {
            return false;
        }
        Path agentDir = userDir.resolve(AcpAgentInstaller.INSTALL_DIR).resolve(entry.id());
        if (!Files.isDirectory(agentDir)) {
            return false;
        }
        List<String> versions = new java.util.ArrayList<>();
        if (entry.version() != null && !entry.version().isBlank()) {
            versions.add(entry.version());
        } else {
            try (var children = Files.list(agentDir)) {
                for (Path dir : children.filter(Files::isDirectory).toList()) {
                    versions.add(dir.getFileName().toString());
                }
            } catch (IOException e) {
                return false;
            }
        }
        for (String version : versions) {
            Path extracted = agentDir.resolve(version).resolve("extracted");
            if (commandInExtracted(extracted, cmd)) {
                return true;
            }
        }
        return false;
    }

    /**
     * The installer's {@code ./} strip, inlined because the installer's
     * {@code stripDotSlash} is package-private to the engine. Returns the bare
     * file name, or null when the cmd is blank or not a bare file name (a path
     * separator or an absolute path is refused, mirroring the installer: a
     * registry cmd that escapes the extraction root is not a real install).
     */
    private static String stripLeadingDotSlash(String cmd) {
        if (cmd == null || cmd.isBlank()) {
            return null;
        }
        String name = cmd.startsWith("./") ? cmd.substring(2) : cmd;
        if (name.isEmpty() || name.contains("/") || name.contains("\\") || Path.of(name).isAbsolute()) {
            return null;
        }
        return name;
    }

    /**
     * The installer's command location, as a pure existence check: the cmd
     * file directly under the extracted root, or under a single top-level
     * directory (many tarballs wrap the binary in a folder).
     */
    private static boolean commandInExtracted(Path extracted, String cmd) {
        if (!Files.isDirectory(extracted)) {
            return false;
        }
        if (Files.isRegularFile(extracted.resolve(cmd))) {
            return true;
        }
        try (var children = Files.list(extracted)) {
            for (Path dir : children.filter(Files::isDirectory).toList()) {
                if (Files.isRegularFile(dir.resolve(cmd))) {
                    return true;
                }
            }
        } catch (IOException e) {
            return false;
        }
        return false;
    }
}
