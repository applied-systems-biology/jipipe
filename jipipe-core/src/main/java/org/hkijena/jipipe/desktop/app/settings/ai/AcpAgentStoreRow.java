package org.hkijena.jipipe.desktop.app.settings.ai;

import org.hkijena.jipipe.api.acp.AcpAgentCatalogEntry;
import org.hkijena.jipipe.api.acp.AcpAgentRuntime;
import org.hkijena.jipipe.api.acp.AcpLaunchConfig;

/**
 * The pure mapping from one catalog entry (+ the workbench ACP runtime) to the
 * AI store's agent row data (ACP client panel plan, whole-branch fix). Extracted
 * so it is testable without Swing: it decides the row's display state, meta line,
 * and action label from the runtime's two queries -
 * {@link AcpAgentRuntime#launchConfigFor} (is this agent launchable right now?)
 * and {@link AcpAgentRuntime#isInstallable} (can it be installed from here?).
 * <p>
 * The mapping mirrors the agent picker's row lifecycle exactly:
 * <ul>
 * <li>launchable (a launch config resolves): READY + "Chat";</li>
 * <li>otherwise, installable binary: NOT_INSTALLED + "Install";</li>
 * <li>otherwise: NOT_INSTALLED, no action (a package agent whose CLI is missing
 *     or an entry with no distribution) - the row shows the state chip and a
 *     "requires ..." hint, never a dead button.</li>
 * </ul>
 * The action is a plain label + the row's data; the caller wires the actual
 * {@link Runnable} (Chat -> start a session, Install -> the shared install
 * runner), so a row whose action cannot be offered (e.g. no project workbench
 * to host a session) is rendered with a null action (absent button), not a
 * silent no-op.
 */
public final class AcpAgentStoreRow {

    private AcpAgentStoreRow() {
        // Utility class - no instantiation.
    }

    /**
     * One agent row's display data.
     *
     * @param state      the chip state
     * @param meta       the meta line (version, plus a CLI-requirement hint when
     *                   the agent is a package distribution whose CLI is missing)
     * @param actionLabel the action button's text, or null for no button
     * @param actionable true when the row's actionLabel is a real, mappable action
     *                   (Chat or Install); false means the button is intentionally
     *                   absent (never a silent no-op)
     */
    public record Row(JIPipeDesktopAgentListItem.State state,
                      String meta,
                      String actionLabel,
                      boolean actionable) {
    }

    /**
     * Maps one catalog entry to its row data.
     *
     * @param runtime the workbench ACP runtime (launchConfigFor + isInstallable)
     * @param entry   the catalog entry
     * @return the row data, never null
     */
    public static Row of(AcpAgentRuntime runtime, AcpAgentCatalogEntry entry) {
        AcpLaunchConfig config = runtime.launchConfigFor(entry);
        boolean launchable = config != null;
        boolean installable = runtime.isInstallable(entry);
        String version = entry.version();
        if (launchable) {
            return new Row(JIPipeDesktopAgentListItem.State.READY, version, "Chat", true);
        }
        if (installable) {
            return new Row(JIPipeDesktopAgentListItem.State.NOT_INSTALLED, version, "Install", true);
        }
        // Not launchable and not installable: a package agent whose CLI (Node/uv)
        // is missing, or an entry with no usable distribution. No button; the meta
        // says what is needed (when known).
        String kind = entry.distributionKind();
        String meta = version;
        if ("npx".equals(kind)) {
            meta = append(meta, "requires Node");
        } else if ("uvx".equals(kind)) {
            meta = append(meta, "requires uv");
        }
        return new Row(JIPipeDesktopAgentListItem.State.NOT_INSTALLED, meta, null, false);
    }

    private static String append(String base, String suffix) {
        if (base == null || base.isBlank()) {
            return suffix;
        }
        return base + " - " + suffix;
    }
}
