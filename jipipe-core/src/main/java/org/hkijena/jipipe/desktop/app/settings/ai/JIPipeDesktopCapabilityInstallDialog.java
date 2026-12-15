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

package org.hkijena.jipipe.desktop.app.settings.ai;

import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.api.artifacts.JIPipeArtifact;
import org.hkijena.jipipe.api.artifacts.JIPipeArtifactRepositoryApplyInstallUninstallRun;
import org.hkijena.jipipe.api.artifacts.JIPipeLocalArtifact;
import org.hkijena.jipipe.api.artifacts.JIPipeRemoteArtifact;
import org.hkijena.jipipe.api.capabilities.JIPipeArtifactCapabilityProvider;
import org.hkijena.jipipe.api.capabilities.JIPipeCapability;
import org.hkijena.jipipe.api.capabilities.JIPipeCapabilityCandidate;
import org.hkijena.jipipe.api.capabilities.JIPipeCapabilityProvider;
import org.hkijena.jipipe.api.capabilities.JIPipeCapabilityRequirementPlan;
import org.hkijena.jipipe.api.capabilities.JIPipeInstallHint;
import org.hkijena.jipipe.api.capabilities.JIPipeProviderKind;
import org.hkijena.jipipe.api.run.JIPipeQueuedRunnableExecutor;
import org.hkijena.jipipe.api.run.JIPipeRunnable;
import org.hkijena.jipipe.api.service.components.JIPipeArtifactsServiceComponent;
import org.hkijena.jipipe.desktop.app.JIPipeDesktopWorkbench;
import org.hkijena.jipipe.desktop.app.automation.JIPipeDesktopMCPIntegration;
import org.hkijena.jipipe.desktop.app.running.JIPipeDesktopRunExecuteUI;
import org.hkijena.jipipe.desktop.commons.components.ai.JIPipeDesktopAgentTermsDialog;
import org.hkijena.jipipe.desktop.commons.dialogs.JIPipeDesktopDialogs;
import org.hkijena.jipipe.plugins.automation.settings.MCPApplicationSettings;
import org.hkijena.jipipe.utils.ThemeUtils;
import org.hkijena.jipipe.utils.UIUtils;

import javax.swing.*;
import java.awt.*;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;

/**
 * The AI store's dependency prompt: a modal dialog that shows one row per
 * {@link JIPipeCapabilityRequirementPlan.JIPipeRequirementRow} of
 * {@code planInstall(requestedCapability)} - the capability that is not
 * available yet and the missing requirements it pulls in. Each row offers the
 * ranked provider equivalents in a {@link JComboBox} (an empty model when the
 * row has no alternative), an Install button that installs that row's chosen
 * artifact, and a per-row Cancel that skips the row.
 * <p>
 * The dialog's default action, "Install &amp; Re-enable", installs the
 * remaining rows' chosen artifacts (dependency-first, per the plan's
 * {@code installOrder}), re-enables the feature the chain unlocks (the MCP
 * application setting, which carries no artifact of its own), and closes.
 * The transport is the same as the AI setup dialog: resolve the preferred
 * cached artifact for the chosen candidate and enqueue a
 * {@link JIPipeArtifactRepositoryApplyInstallUninstallRun} - the desktop UI
 * calls the install path directly, not through the automation operation layer.
 */
public class JIPipeDesktopCapabilityInstallDialog extends JDialog {

    /**
     * The capability id whose enabling re-enables the MCP layer (the
     * requested capability, or a requirement row of the plan).
     */
    private static final String MCP_CAPABILITY_ID = "ai:mcp";

    private final JIPipeDesktopWorkbench workbench;
    private final String requestedId;
    private final JPanel rowsPanel;
    private final Runnable afterInstall;
    private final List<RowController> rowControllers = new ArrayList<>();
    private final JIPipeArtifactsServiceComponent.UpdatedEventListener artifactsUpdateListener;

    private JIPipeDesktopCapabilityInstallDialog(Window owner, JIPipeDesktopWorkbench workbench,
                                                 String requestedId, Runnable afterInstall,
                                                 JIPipeCapabilityRequirementPlan plan) {
        super(owner);
        this.workbench = workbench;
        this.requestedId = requestedId;
        this.afterInstall = afterInstall;
        // Deferred dispose on close (#1399): the JDialog default
        // (DISPOSE_ON_CLOSE) would dispose re-entrantly from the dialog's own
        // modal pump and corrupt the parent modal dialog's stacking.
        UIUtils.installDeferredDisposeOnClose(this);
        this.rowsPanel = new JPanel();
        this.rowsPanel.setLayout(new BoxLayout(rowsPanel, BoxLayout.Y_AXIS));
        this.rowsPanel.setOpaque(false);
        initialize(plan);
        this.artifactsUpdateListener = event -> SwingUtilities.invokeLater(this::updateRowInstallButtons);
        JIPipe.getArtifacts().getUpdatedEventEmitter().subscribe(this.artifactsUpdateListener);
        JIPipe.getArtifacts().enqueueUpdateCachedArtifacts();
    }

    /**
     * Unsubscribes from the artifact cache update events when the dialog goes
     * away.
     */
    @Override
    public void dispose() {
        JIPipe.getArtifacts().getUpdatedEventEmitter().unsubscribe(this.artifactsUpdateListener);
        super.dispose();
    }

    private void updateRowInstallButtons() {
        for (RowController controller : rowControllers) {
            controller.updateInstallButtonState();
        }
    }

    /**
     * Builds and shows the dialog for one requested capability. When the
     * plan has no missing capability (the requested one is already available),
     * nothing is shown.
     *
     * @param workbench     the hosting workbench (must be on the EDT)
     * @param capabilityId  the capability the user asked to set up
     * @param afterInstall  a callback run after the installs complete (the
     *                      store page refreshes its live status through it),
     *                      or null
     */
    public static void show(JIPipeDesktopWorkbench workbench, String capabilityId, Runnable afterInstall) {
        JIPipeCapabilityRequirementPlan plan = JIPipe.getCapabilities().planInstall(capabilityId);
        if (plan.rows().isEmpty()) {
            JIPipeDesktopDialogs.message(workbench.getWindow(), "AI",
                    "Nothing to install: the capability is already available.");
            return;
        }
        JIPipeDesktopCapabilityInstallDialog dialog =
                new JIPipeDesktopCapabilityInstallDialog(workbench.getWindow(), workbench, capabilityId, afterInstall, plan);
        dialog.pack();
        dialog.setLocationRelativeTo(workbench.getWindow());
        dialog.setModal(true);
        dialog.setVisible(true);
    }

    /**
     * The ordered capability ids an install covers: the plan's install order
     * (the missing requirements, requirements first) followed by every
     * remaining row, which is the requested capability itself (excluded from
     * the install order by the registry's contract, but still installed by
     * this dialog). Deduplicated, insertion order kept.
     *
     * @param plan the requirement plan of the requested capability
     * @return the ordered capability ids to install
     */
    static List<String> installTargetIds(JIPipeCapabilityRequirementPlan plan) {
        LinkedHashSet<String> ids = new LinkedHashSet<>(plan.installOrder());
        for (JIPipeCapabilityRequirementPlan.JIPipeRequirementRow row : plan.rows()) {
            ids.add(row.capabilityId());
        }
        return new ArrayList<>(ids);
    }

    private void initialize(JIPipeCapabilityRequirementPlan plan) {
        setTitle(UIUtils.getWindowTitle("Install capabilities"));
        setIconImage(UIUtils.getJIPipeIcon128());

        JPanel content = new JPanel(new BorderLayout(8, 8));
        content.setBorder(UIUtils.createEmptyBorder(12));
        content.setBackground(ThemeUtils.getCurrentStyle().getWindowBackground());
        setContentPane(content);

        // Header: title + the owner-approved wording.
        JLabel title = new JLabel("Set up " + displayName(requestedId));
        title.setFont(title.getFont().deriveFont(Font.BOLD));
        title.setForeground(UIManager.getColor("Label.foreground"));
        JLabel prompt = new JLabel("This will require the following additional capabilities. Install them?");
        prompt.setForeground(UIManager.getColor("Label.disabledForeground"));
        content.add(UIUtils.boxVertical(title, prompt), BorderLayout.NORTH);

        // Rows, one per missing capability, in the plan's discovery order.
        for (JIPipeCapabilityRequirementPlan.JIPipeRequirementRow planRow : plan.rows()) {
            RowController controller = new RowController(planRow);
            rowControllers.add(controller);
            rowsPanel.add(controller.panel);
        }
        JScrollPane scroll = new JScrollPane(rowsPanel);
        scroll.setBorder(BorderFactory.createEmptyBorder());
        scroll.getVerticalScrollBar().setUnitIncrement(16);
        content.add(scroll, BorderLayout.CENTER);

        // Footer: the install-order summary, Cancel, and the default action.
        JLabel summaryLabel = new JLabel(summaryText(plan));
        summaryLabel.setForeground(UIManager.getColor("Label.disabledForeground"));
        JButton cancel = UIUtils.createButton("Cancel", JIPipe.RESOURCES.getIcon16("actions/dialog-cancel.png"),
                this::closeDialog);
        JButton install = UIUtils.createButton("Install & Re-enable",
                JIPipe.RESOURCES.getIcon16("actions/check.png"), () -> installRemaining(plan));
        JPanel footer = new JPanel(new BorderLayout(8, 0));
        footer.setOpaque(false);
        footer.add(summaryLabel, BorderLayout.CENTER);
        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        buttons.setOpaque(false);
        buttons.add(cancel);
        buttons.add(install);
        footer.add(buttons, BorderLayout.EAST);
        content.add(footer, BorderLayout.SOUTH);

        // The default (Enter) action is "Install & Re-enable".
        getRootPane().setDefaultButton(install);
    }

    private String displayName(String capabilityId) {
        JIPipeCapability capability = JIPipe.getCapabilities().find(capabilityId).orElse(null);
        return capability != null ? capability.getName() : capabilityId;
    }

    private String summaryText(JIPipeCapabilityRequirementPlan plan) {
        if (installTargetIds(plan).size() > 1) {
            return "Install order: " + String.join(", ", plan.installOrder());
        }
        if (plan.rows().stream().anyMatch(row -> row.options().stream()
                .anyMatch(option -> option.hint() != null && option.hint().isInstallable()))) {
            return "Will download the required model files.";
        }
        return "Nothing to download: this only re-enables the feature.";
    }

    /**
     * Installs the still-present rows' chosen artifacts in the plan's install
     * order, re-enables the feature the chain unlocks, and closes. Rows whose
     * chosen candidate is not an artifact (e.g. the MCP service row) carry
     * nothing to download and are skipped by the artifact install; the
     * re-enable step covers them.
     */
    private void installRemaining(JIPipeCapabilityRequirementPlan plan) {
        List<JIPipeRemoteArtifact> toInstall = new ArrayList<>();
        for (String capabilityId : installTargetIds(plan)) {
            RowController row = byCapabilityId(capabilityId);
            if (row == null) {
                continue; // cancelled, or not in the plan's rows
            }
            JIPipeRemoteArtifact artifact = row.remoteArtifact();
            if (artifact != null) {
                toInstall.add(artifact);
            }
        }
        if (toInstall.isEmpty()) {
            // Nothing to download (e.g. the MCP service row alone): the
            // re-enable step covers it.
            afterInstallSteps(plan, Collections.emptyList());
            return;
        }
        JIPipeArtifactRepositoryApplyInstallUninstallRun run =
                new JIPipeArtifactRepositoryApplyInstallUninstallRun(toInstall, Collections.emptyList());
        // runInDialog is non-blocking: its dialog closes on the finished event, and
        // the after-install steps (re-enable, store refresh) must wait for the same
        // event, otherwise the store refresh would show the artifacts as not yet
        // installed. Subscribe first (the executor starts a queued run
        // synchronously when the queue is empty).
        JIPipeRunnable.FinishedEventListener finishedListener = new JIPipeRunnable.FinishedEventListener() {
            @Override
            public void onRunnableFinished(JIPipeRunnable.FinishedEvent event) {
                if (event.getRun() == run) {
                    // The listener survives foreign runs' finished events; it
                    // unsubscribes only on its own run. The hop keeps the steps
                    // on the EDT regardless of which thread the executor emits
                    // from.
                    JIPipeQueuedRunnableExecutor.getInstance().getFinishedEventEmitter().unsubscribe(this);
                    SwingUtilities.invokeLater(() -> afterInstallSteps(plan, toInstall));
                }
            }
        };
        JIPipeQueuedRunnableExecutor.getInstance().getFinishedEventEmitter().subscribe(finishedListener);
        JIPipeDesktopRunExecuteUI.runInDialog(workbench, this, run);
    }

    /**
     * The after-install steps, run once the install run has finished (or
     * immediately when nothing had to be downloaded): the MCP re-enable when
     * this dialog unlocks it, the dialog close, and the store refresh.
     *
     * @param plan      the requirement plan of the requested capability
     * @param toInstall the artifacts the install run actually submitted (or
     *                  empty when nothing had to be downloaded)
     */
    private void afterInstallSteps(JIPipeCapabilityRequirementPlan plan, List<JIPipeRemoteArtifact> toInstall) {
        if (needsMcpReenable(plan)) {
            // A cancelled or failed download must not unlock MCP: the re-enable
            // only when every artifact the run submitted is local now. Service
            // rows (MCP itself) carry no artifact, so the gate is on what the
            // run DELIVERED - not on the capability status, which the re-enable
            // itself would create.
            boolean allLocal = toInstall.stream().allMatch(artifact ->
                    JIPipe.getArtifacts().queryPreferredCachedArtifact(artifact.getFullId()) instanceof JIPipeLocalArtifact);
            if (allLocal
                    && JIPipeDesktopAgentTermsDialog.ensureAccepted(this)) {
                // The write goes through the parameter access (not the setter), so
                // the setting is persisted and the parameter change events fire
                // (#1490: the direct setter configured MCP but never started it).
                MCPApplicationSettings.getInstance().setParameter("enable", true);
                JIPipe.getSettings().saveLater();
                // The start is triggered directly through the lifecycle hooks, not
                // through the parameter change event: the GUI launcher's subscriber
                // is installed at launcher start, before the JIPipe service exists,
                // so the event could reach nobody and the layer would stay off
                // after a successful setup. The hooks are installed before the GUI
                // starts and route through the same lifecycle owner as the AI
                // monitor (AI feature gate, pause/resume semantics, idempotent).
                JIPipeDesktopMCPIntegration.LifecycleHooks hooks = JIPipeDesktopMCPIntegration.getLifecycleHooks();
                if (hooks != null) {
                    hooks.startMcpAsync();
                }
            }
        }
        closeDialog();
        refreshAfterInstall();
    }

    /**
     * Hides the dialog and defers its disposal to the next EDT event (which
     * unsubscribes from the artifact cache update events). The dispose must
     * not run re-entrantly from the dialog's own modal pump: it would corrupt
     * the parent modal dialog's stacking (#1399). Hiding first still keeps any
     * in-flight update callback from seeing a visible window.
     */
    private void closeDialog() {
        UIUtils.hideAndDisposeDeferred(this);
    }

    /**
     * Runs the post-install callback (the store page re-queries the live
     * capability registry), guarded against a null callback.
     */
    private void refreshAfterInstall() {
        if (afterInstall != null) {
            afterInstall.run();
        }
    }

    /**
     * @return whether the MCP application setting must be re-enabled: the
     *         requested capability is the MCP one, or the plan contains an
     *         MCP row (it is a requirement of the requested capability)
     */
    private boolean needsMcpReenable(JIPipeCapabilityRequirementPlan plan) {
        if (MCP_CAPABILITY_ID.equals(requestedId)) {
            return true;
        }
        return plan.rows().stream().anyMatch(row -> MCP_CAPABILITY_ID.equals(row.capabilityId()));
    }

    private RowController byCapabilityId(String capabilityId) {
        for (RowController row : rowControllers) {
            if (row.row.capabilityId().equals(capabilityId) && row.present()) {
                return row;
            }
        }
        return null;
    }

    /**
     * One row of the dialog: the capability's name and why it is needed, a
     * combobox over the ranked provider equivalents (empty model = no
     * alternative), an Install button for that row's chosen artifact, and a
     * per-row Cancel that removes the row.
     */
    private final class RowController {
        private final JIPipeCapabilityRequirementPlan.JIPipeRequirementRow row;
        private final JPanel panel;
        private final JComboBox<JIPipeCapabilityCandidate> combo;
        private final JButton rowInstall;
        /** Whether this row is still present (not cancelled). */
        private boolean present = true;

        private RowController(JIPipeCapabilityRequirementPlan.JIPipeRequirementRow row) {
            this.row = row;
            this.combo = new JComboBox<>();

            panel = new JPanel(new BorderLayout(8, 0));
            panel.setOpaque(false);
            panel.setBorder(BorderFactory.createCompoundBorder(
                    BorderFactory.createLineBorder(ThemeUtils.getCurrentStyle().getBorderColor(), 1),
                    UIUtils.createEmptyBorder(8)));

            JLabel name = new JLabel(displayName(row.capabilityId()));
            name.setFont(name.getFont().deriveFont(Font.BOLD));
            name.setForeground(UIManager.getColor("Label.foreground"));
            JLabel reason = new JLabel("required by " + row.reason());
            reason.setForeground(UIManager.getColor("Label.disabledForeground"));
            panel.add(UIUtils.boxVertical(name, reason), BorderLayout.WEST);

            for (JIPipeCapabilityCandidate candidate : row.options()) {
                combo.addItem(candidate);
            }
            combo.setRenderer(new CandidateRenderer());
            combo.setEnabled(row.options().size() > 1);
            int preselected = indexOfPreselected(row);
            if (preselected >= 0) {
                combo.setSelectedIndex(preselected);
            }

            JPanel actions = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
            actions.setOpaque(false);
            rowInstall = UIUtils.createButton("Install",
                    JIPipe.RESOURCES.getIcon16("actions/download.png"), () -> installRow());
            updateInstallButtonState();
            // The chosen candidate decides whether an artifact install is even
            // possible: keep the button honest when the selection changes.
            combo.addActionListener(e -> updateInstallButtonState());
            JButton rowCancel = UIUtils.createButton("Cancel",
                    JIPipe.RESOURCES.getIcon16("actions/dialog-cancel.png"), () -> removeRow());
            actions.add(rowInstall);
            actions.add(rowCancel);
            panel.add(actions, BorderLayout.EAST);
        }

        /**
         * @return whether this row is still in the dialog (not cancelled)
         */
        boolean present() {
            return present;
        }

        private void removeRow() {
            present = false;
            rowsPanel.remove(panel);
            rowsPanel.revalidate();
            rowsPanel.repaint();
            if (rowsPanel.getComponentCount() == 0) {
                // Every row cancelled: nothing left to install.
                closeDialog();
            }
        }

        /**
         * Installs this row's chosen artifact alone (the dialog stays open, so
         * the remaining rows can still be installed or cancelled).
         */
        private void installRow() {
            JIPipeRemoteArtifact artifact = remoteArtifact();
            if (artifact == null) {
                return;
            }
            JIPipeArtifactRepositoryApplyInstallUninstallRun run =
                    new JIPipeArtifactRepositoryApplyInstallUninstallRun(List.of(artifact), Collections.emptyList());
            // Subscribe first (the executor starts a queued run synchronously
            // when the queue is empty). The listener survives foreign runs'
            // finished events; it unsubscribes only on its own run.
            JIPipeRunnable.FinishedEventListener finishedListener = new JIPipeRunnable.FinishedEventListener() {
                @Override
                public void onRunnableFinished(JIPipeRunnable.FinishedEvent event) {
                    if (event.getRun() == run) {
                        JIPipeQueuedRunnableExecutor.getInstance().getFinishedEventEmitter().unsubscribe(this);
                        // The artifact may now be local: re-resolve this row's
                        // button (it flips to "Already installed.") and refresh
                        // the store. The hop keeps the Swing work on the EDT
                        // regardless of which thread the executor emits from.
                        SwingUtilities.invokeLater(() -> {
                            updateInstallButtonState();
                            refreshAfterInstall();
                        });
                    }
                }
            };
            JIPipeQueuedRunnableExecutor.getInstance().getFinishedEventEmitter().subscribe(finishedListener);
            JIPipeDesktopRunExecuteUI.runInDialog(workbench, JIPipeDesktopCapabilityInstallDialog.this, run);
        }

        /**
         * @return the artifact provider of the row's chosen candidate, or null
         *         when the choice is not an artifact provider (e.g. the MCP
         *         service row, which the re-enable step enables)
         */
        JIPipeArtifactCapabilityProvider artifactProviderOrNull() {
            JIPipeCapabilityCandidate candidate = (JIPipeCapabilityCandidate) combo.getSelectedItem();
            if (candidate == null) {
                return null;
            }
            JIPipeCapabilityProvider provider =
                    JIPipe.getCapabilities().findProvider(candidate.providerId()).orElse(null);
            return provider instanceof JIPipeArtifactCapabilityProvider artifactProvider
                    ? artifactProvider : null;
        }

        /**
         * Re-resolves this row's Install button from the current artifact cache.
         * Three states: a remote artifact resolved (enabled), a local artifact
         * resolved (disabled, "Already installed."), or nothing in the cache
         * (disabled, reason in the tooltip: the startup repository fetch may
         * have failed; reopening the dialog refreshes). A non-artifact choice
         * is disabled with a reason by provider kind: the re-enable step for
         * a service row (MCP), a plain no-install note otherwise: the button
         * never dies silently.
         */
        void updateInstallButtonState() {
            JIPipeCapabilityCandidate candidate = (JIPipeCapabilityCandidate) combo.getSelectedItem();
            JIPipeCapabilityProvider provider = candidate == null
                    ? null
                    : JIPipe.getCapabilities().findProvider(candidate.providerId()).orElse(null);
            if (provider == null || provider.getKind() != JIPipeProviderKind.ARTIFACT) {
                rowInstall.setEnabled(false);
                rowInstall.setToolTipText(provider != null && provider.getKind() == JIPipeProviderKind.SERVICE
                        ? "No download needed: this row is enabled by the re-enable step."
                        : "No download needed: this provider is satisfied without an artifact install.");
                return;
            }
            JIPipeArtifactCapabilityProvider artifactProvider =
                    (JIPipeArtifactCapabilityProvider) provider;
            JIPipeArtifact artifact = JIPipe.getArtifacts()
                    .queryPreferredCachedArtifact(artifactProvider.getArtifactQueryPrefix() + ":*");
            if (artifact instanceof JIPipeRemoteArtifact) {
                rowInstall.setEnabled(true);
                rowInstall.setToolTipText(null);
            } else if (artifact instanceof JIPipeLocalArtifact) {
                rowInstall.setEnabled(false);
                rowInstall.setToolTipText("Already installed.");
            } else {
                rowInstall.setEnabled(false);
                rowInstall.setToolTipText("The artifact information is not available. Check your internet connection and reopen this dialog.");
            }
        }

        /**
         * Resolves the preferred cached artifact for this row's chosen
         * candidate, mirroring the install operation's resolution: the chosen
         * candidate's provider must be an artifact provider, and the artifact
         * is queried by its coordinate prefix. Null when the row's choice is
         * not an installable artifact (e.g. the MCP service row).
         */
        JIPipeRemoteArtifact remoteArtifact() {
            JIPipeArtifactCapabilityProvider artifactProvider = artifactProviderOrNull();
            if (artifactProvider == null) {
                return null;
            }
            JIPipeArtifact artifact = JIPipe.getArtifacts()
                    .queryPreferredCachedArtifact(artifactProvider.getArtifactQueryPrefix() + ":*");
            return artifact instanceof JIPipeRemoteArtifact remote ? remote : null;
        }

        private int indexOfPreselected(JIPipeCapabilityRequirementPlan.JIPipeRequirementRow row) {
            if (row.preselectedProviderId() == null) {
                return -1;
            }
            for (int i = 0; i < combo.getItemCount(); i++) {
                if (row.preselectedProviderId().equals(combo.getItemAt(i).providerId())) {
                    return i;
                }
            }
            return -1;
        }
    }

    /**
     * The combobox's cell renderer: the candidate's display name, with its
     * install hint (method, size) as a muted suffix.
     */
    private static final class CandidateRenderer implements ListCellRenderer<JIPipeCapabilityCandidate> {
        private final JLabel label = new JLabel();

        @Override
        public Component getListCellRendererComponent(JList<? extends JIPipeCapabilityCandidate> list,
                                                      JIPipeCapabilityCandidate value, int index,
                                                      boolean isSelected, boolean cellHasFocus) {
            String text = value.displayName() != null ? value.displayName() : value.providerId();
            if (value.hint() != null && !JIPipeInstallHint.METHOD_NONE.equals(value.hint().method())
                    && value.hint().size() != null
                    && !JIPipeInstallHint.UNKNOWN_SIZE.equals(value.hint().size())) {
                text = text + " (" + value.hint().size() + ")";
            }
            label.setText(text);
            if (isSelected) {
                label.setBackground(list.getBackground() == null
                        ? UIManager.getColor("List.selectionBackground") : list.getBackground());
                label.setForeground(list.getSelectionForeground());
            } else {
                label.setBackground(list.getBackground());
                label.setForeground(list.getForeground());
            }
            label.setOpaque(true);
            return label;
        }
    }
}
