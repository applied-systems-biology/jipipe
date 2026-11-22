package org.hkijena.jipipe.desktop.app.settings.ai;

import org.hkijena.jipipe.api.JIPipeProgressInfo;
import org.hkijena.jipipe.api.acp.AcpAgentCatalogEntry;
import org.hkijena.jipipe.api.acp.AcpAgentInstaller;
import org.hkijena.jipipe.api.acp.AcpAgentRuntime;
import org.hkijena.jipipe.api.run.JIPipeRunnable;
import org.hkijena.jipipe.desktop.app.JIPipeDesktopWorkbench;
import org.hkijena.jipipe.desktop.commons.dialogs.JIPipeDesktopDialogs;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * The one shared implementation of "install one ACP binary agent on a
 * background job" (ACP client panel plan, whole-branch fix). Both the agent
 * picker (the "New session" dialog) and the AI store's agent list call this, so
 * the install flow (download + extract, then the config-cache invalidation) is
 * written exactly once.
 * <p>
 * The job runs on the workbench runtime's dedicated "ACP client" executor, NOT
 * the global single-worker runnable queue: an install is a large download and
 * must not starve pipeline runs (and vice versa). It ends with
 * {@link AcpAgentRuntime#invalidateConfig} for the agent's launch config id, so
 * the just-installed binary is picked up as "Start"/"Chat"able without a
 * restart. That invalidation happens on the executor thread, exactly once per
 * install, so the picker and the store can never double-invalidate it.
 */
public final class AcpAgentInstallRunner {

    private AcpAgentInstallRunner() {
        // Utility class - no instantiation.
    }

    /**
     * Uninstalls one agent in the background: deletes its installed files
     * (all versions) and invalidates its cached launch config.
     *
     * @param runtime     the workbench ACP runtime
     * @param registryId  the agent's registry id (a bare id, no path separators)
     * @param displayName the agent's display name (for the error dialog)
     * @param parent      the component to parent the error dialog to, or null
     * @param onSuccess   the EDT callback run after the uninstall succeeded; not null
     */
    public static void uninstallAsync(AcpAgentRuntime runtime, String registryId, String displayName,
                                      Component parent, Runnable onSuccess) {
        JIPipeRunnable runnable = new JIPipeRunnable() {
            private final UUID uuid = UUID.randomUUID();
            private JIPipeProgressInfo progressInfo = new JIPipeProgressInfo();

            @Override
            public UUID getRunUUID() {
                return uuid;
            }

            @Override
            public JIPipeProgressInfo getProgressInfo() {
                return progressInfo;
            }

            @Override
            public String getTaskLabel() {
                return "Uninstalling ACP agent " + registryId;
            }

            @Override
            public void setProgressInfo(JIPipeProgressInfo progressInfo) {
                this.progressInfo = progressInfo;
            }

            @Override
            public void run() {
                try {
                    runtime.uninstallSync(registryId);
                    SwingUtilities.invokeLater(onSuccess);
                } catch (Exception e) {
                    final Exception error = e;
                    SwingUtilities.invokeLater(() -> JIPipeDesktopDialogs.error(parent,
                            "Agent uninstallation failed",
                            "Uninstalling the agent '" + displayName + "' failed: " + error.getMessage(), error));
                }
            }
        };
        runtime.getExecutor().enqueue(runnable);
    }

    /**
     * Installs one binary agent in the background.
     *
     * @param runtime   the workbench ACP runtime (the executor + user dir + config cache)
     * @param entry     the catalog entry to install
     * @param workbench the owning workbench, or null (kept for signature stability; the
     *                  error dialog is parented to {@code parent})
     * @param parent    the component to parent the error dialog to, or null
     * @param onSuccess the EDT callback run AFTER the install succeeded and the
     *                  config cache was invalidated (refresh the rows); not null
     * @param onError   the EDT callback run when the install failed (before the
     *                  shared error dialog), or null
     */
    public static void installAsync(AcpAgentRuntime runtime, AcpAgentCatalogEntry entry,
                                    JIPipeDesktopWorkbench workbench, Component parent,
                                    Runnable onSuccess, Consumer<Exception> onError) {
        JIPipeRunnable runnable = new JIPipeRunnable() {
            private final UUID uuid = UUID.randomUUID();
            private JIPipeProgressInfo progressInfo = new JIPipeProgressInfo();

            @Override
            public UUID getRunUUID() {
                return uuid;
            }

            @Override
            public JIPipeProgressInfo getProgressInfo() {
                return progressInfo;
            }

            @Override
            public String getTaskLabel() {
                return "Installing ACP agent " + entry.id();
            }

            @Override
            public void setProgressInfo(JIPipeProgressInfo progressInfo) {
                this.progressInfo = progressInfo;
            }

            @Override
            public void run() {
                try {
                    AcpAgentInstaller.install(entry, runtime.getUserDir(), progressInfo);
                    // The installed state changed: drop any cached launch config
                    // for this agent (a re-install may move the binary), exactly
                    // once, on this executor thread.
                    runtime.invalidateConfig(AcpAgentInstaller.LAUNCH_CONFIG_ID_PREFIX + entry.id());
                    SwingUtilities.invokeLater(onSuccess);
                } catch (Exception e) {
                    final Exception error = e;
                    SwingUtilities.invokeLater(() -> {
                        if (onError != null) {
                            onError.accept(error);
                        }
                        // A parented modal dialog, not the old ownerless modeless
                        // one: it cannot linger behind a modal picker or the
                        // settings dialog and reappear on every open.
                        JIPipeDesktopDialogs.error(parent, "Agent installation failed",
                                "Installing the agent '" + entry.id() + "' failed: " + error.getMessage(), error);
                    });
                }
            }
        };
        runtime.getExecutor().enqueue(runnable);
    }
}
