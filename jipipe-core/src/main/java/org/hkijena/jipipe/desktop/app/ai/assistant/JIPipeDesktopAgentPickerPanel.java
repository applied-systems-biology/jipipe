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

package org.hkijena.jipipe.desktop.app.ai.assistant;

import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.api.acp.AcpAgentCatalog;
import org.hkijena.jipipe.api.acp.AcpAgentCatalogEntry;
import org.hkijena.jipipe.api.acp.AcpAgentInstaller;
import org.hkijena.jipipe.api.acp.AcpAgentRuntime;
import org.hkijena.jipipe.api.acp.AcpLaunchConfig;
import org.hkijena.jipipe.api.JIPipeProgressInfo;
import org.hkijena.jipipe.api.run.JIPipeRunnable;
import org.hkijena.jipipe.api.settings.SettingsScope;
import org.hkijena.jipipe.desktop.app.JIPipeDesktopProjectWorkbench;
import org.hkijena.jipipe.desktop.app.JIPipeDesktopProjectWorkbenchPanel;
import org.hkijena.jipipe.desktop.app.settings.ai.JIPipeDesktopAgentListItem;
import org.hkijena.jipipe.utils.ThemeUtils;
import org.hkijena.jipipe.utils.UIUtils;

import javax.swing.*;
import java.awt.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * The agent picker of the AI assistant panel: a chooser over the ACP agent
 * catalog, one row per agent (reusing the AI store's
 * {@link JIPipeDesktopAgentListItem} states), delivered to the
 * {@link #setConfigSelectedCallback} consumer as its
 * {@link AcpLaunchConfig} (a null config = "install the agent" signal).
 * <p>
 * <b>Threading:</b> the catalog is read from its cache on the EDT (a file
 * read) and REFRESHed on a background job (the network fetch never blocks the
 * EDT). All public entry points of this panel must be called on the EDT.
 * <p>
 * The empty state (no catalog entries) offers the "Install agents in AI
 * settings" deep link to the AI store page.
 */
public class JIPipeDesktopAgentPickerPanel extends JIPipeDesktopProjectWorkbenchPanel {

    private static final String CARD_EMPTY = "empty";
    private static final String CARD_LIST = "list";

    private final AcpAgentRuntime runtime;
    private final JPanel cardPanel = new JPanel(new CardLayout());
    private final CardLayout cards = new CardLayout();
    private final JPanel listCard = new JPanel(new BorderLayout());
    private final JPanel rows = new JPanel();
    private final JToolBar toolBar = new JToolBar();
    private final JLabel statusLabel = new JLabel();
    /** The maximum number of rows the hosting dialog shows before it scrolls. */
    private static final int MAX_VISIBLE_ROWS = 8;

    private Consumer<AcpLaunchConfig> configSelectedCallback;
    /**
     * The dialog hosting this picker, set by the owner before showing it;
     * closed (and disposed) when the user picks an agent, so the new session
     * is revealed immediately instead of sitting behind a modal dialog.
     */
    private JDialog hostDialog;
    /** True while a background catalog fetch is running (guards the refresh button). */
    private final AtomicBoolean fetching = new AtomicBoolean(false);
    /** The catalog entries the rows are currently built from (the last successful read). */
    private List<AcpAgentCatalogEntry> currentEntries = List.of();

    /**
     * @param workbench the hosting workbench
     * @param runtime   the ACP runtime (catalog + installs), never null
     */
    public JIPipeDesktopAgentPickerPanel(JIPipeDesktopProjectWorkbench workbench, AcpAgentRuntime runtime) {
        super(workbench);
        this.runtime = runtime;
        initialize();
        refreshFromCache();
    }

    /**
     * Sets the callback that receives the chosen agent's launch config.
     *
     * @param callback the callback, may be null
     */
    public void setConfigSelectedCallback(Consumer<AcpLaunchConfig> callback) {
        this.configSelectedCallback = callback;
    }

    /**
     * Sets the dialog that hosts this picker, so selecting an agent closes it
     * first.
     *
     * @param hostDialog the host dialog, may be null (the picker is then
     *                   embedded, not dialog-hosted)
     */
    public void setHostDialog(JDialog hostDialog) {
        this.hostDialog = hostDialog;
    }

    /**
     * Re-reads the catalog from its cache and rebuilds the rows. This is a
     * pure FILE READ on the EDT (no network): when the cache does not exist
     * yet (first start) the rows stay empty and a background refresh is
     * kicked off, so the picker never blocks the EDT on the network.
     */
    public void refreshFromCache() {
        Path cache = cacheFile();
        List<AcpAgentCatalogEntry> entries = List.of();
        if (Files.isRegularFile(cache)) {
            try {
                entries = AcpAgentCatalog.parse(Files.readString(cache, StandardCharsets.UTF_8));
            } catch (Exception e) {
                // A corrupt cache is not fatal: the rows stay empty and the
                // background refresh re-fetches.
                entries = List.of();
            }
        }
        buildRows(entries);
        if (entries.isEmpty()) {
            // No usable cache: fetch the catalog on a background job (the
            // network never touches the EDT).
            refreshFromNetwork();
        }
    }

    /**
     * Refreshes the catalog from the network on a background job (the fetch
     * never blocks the EDT); the rows are rebuilt on the EDT once the fetch
     * finishes. Guarded against concurrent fetches (the refresh button and
     * the first-start auto-fetch share this path).
     */
    public void refreshFromNetwork() {
        if (!fetching.compareAndSet(false, true)) {
            return;
        }
        statusLabel.setText("Fetching agent catalog ...");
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
                return "Fetching ACP agent catalog";
            }

            @Override
            public void setProgressInfo(JIPipeProgressInfo progressInfo) {
                this.progressInfo = progressInfo;
            }

            @Override
            public void run() {
                try {
                    // loadOrFetch re-checks the cache (another job may have
                    // filled it since) before going to the network; the result
                    // is cached atomically by the fetch.
                    List<AcpAgentCatalogEntry> entries = AcpAgentCatalog.loadOrFetch(
                            cacheFile(), AcpAgentCatalog.REGISTRY_URI, AcpAgentCatalog.DEFAULT_TIMEOUT,
                            progressInfo);
                    SwingUtilities.invokeLater(() -> {
                        fetching.set(false);
                        buildRows(entries);
                    });
                } catch (Exception e) {
                    SwingUtilities.invokeLater(() -> {
                        fetching.set(false);
                        statusLabel.setText("Catalog refresh failed: " + e.getMessage());
                    });
                }
            }
        };
        // The fetch goes to the workbench runtime's dedicated "ACP client"
        // executor, NOT the global single-worker JIPipeQueuedRunnableExecutor:
        // the catalog fetch can take up to 15 s of network time, and pipeline
        // runs must not be starved by it (and vice versa).
        runtime.getExecutor().enqueue(runnable);
    }

    private Path cacheFile() {
        return runtime.getUserDir().resolve("ai/acp-registry.json");
    }

    private void buildRows(List<AcpAgentCatalogEntry> entries) {
        currentEntries = entries == null ? List.of() : entries;
        rows.removeAll();
        statusLabel.setText("");
        if (currentEntries.isEmpty()) {
            cards.show(this, CARD_EMPTY);
            return;
        }
        for (AcpAgentCatalogEntry entry : currentEntries) {
            rows.add(agentRow(entry));
        }
        rows.revalidate();
        rows.repaint();
        cards.show(this, CARD_LIST);
    }

    /**
     * Rebuilds the rows from the last successfully read catalog entries (no
     * file read, no network): used after an install, when the catalog content
     * is unchanged but the installed state (and thus the row's action) is.
     */
    private void rebuildRows() {
        buildRows(currentEntries);
    }

    /**
     * One row of the picker. The action column drives the lifecycle:
     * <ul>
     * <li>ready (a launch config exists): "Start" opens a session with the
     *     config;</li>
     * <li>installable binary: "Install" downloads the agent on a background
     *     job and rebuilds the rows;</li>
     * <li>otherwise (a package agent whose CLI is missing, or no
     *     distribution): no button, the row shows the state chip only.</li>
     * </ul>
     */
    private JComponent agentRow(AcpAgentCatalogEntry entry) {
        AcpLaunchConfig config = runtime.launchConfigFor(entry);
        JIPipeDesktopAgentListItem.State state;
        String actionLabel = null;
        Runnable action = null;
        if (config != null) {
            state = JIPipeDesktopAgentListItem.State.READY;
            actionLabel = "Start";
            action = () -> {
                // Close the modal picker first so the new session's chat is
                // revealed, not hidden behind the dialog.
                if (hostDialog != null) {
                    hostDialog.setVisible(false);
                }
                if (configSelectedCallback != null) {
                    configSelectedCallback.accept(config);
                }
            };
        } else if (runtime.isInstallable(entry)) {
            state = JIPipeDesktopAgentListItem.State.NOT_INSTALLED;
            actionLabel = "Install";
            action = () -> installAgent(entry);
        } else if (entry.distributionKind() == null) {
            // A catalog entry with no distribution kind: nothing to launch or
            // install from the picker (no chip action), the chip stays
            // "Not installed" (it is not a user-defined "Custom" agent).
            state = JIPipeDesktopAgentListItem.State.NOT_INSTALLED;
        } else {
            // A package distribution (npx/uvx) whose CLI is missing: the
            // state chip says "Not installed" but there is no action to
            // offer from the picker (Node/uv are system tools).
            state = JIPipeDesktopAgentListItem.State.NOT_INSTALLED;
        }
        String meta = entry.version() != null ? entry.version() : null;
        return new JIPipeDesktopAgentListItem(
                entry.name() != null ? entry.name() : entry.id(),
                meta,
                state,
                actionLabel,
                action);
    }

    /**
     * Installs one binary agent on a background job (download + extract),
     * then rebuilds the rows on the EDT (the agent is "Start"able now).
     */
    private void installAgent(AcpAgentCatalogEntry entry) {
        statusLabel.setText("Installing " + (entry.name() != null ? entry.name() : entry.id()) + " ...");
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
                    // The installed state changed: drop any cached launch
                    // config for this agent (a re-install may move the
                    // binary), then rebuild from the current entries (the
                    // catalog content is unchanged by an install, so no file
                    // read, no network) on the EDT.
                    runtime.invalidateConfig(AcpAgentInstaller.LAUNCH_CONFIG_ID_PREFIX + entry.id());
                    SwingUtilities.invokeLater(JIPipeDesktopAgentPickerPanel.this::rebuildRows);
                } catch (Exception e) {
                    SwingUtilities.invokeLater(() -> {
                        statusLabel.setText("Install failed: " + e.getMessage());
                        UIUtils.showErrorDialog(getDesktopProjectWorkbench(),
                                getDesktopProjectWorkbench().getWindow(), e);
                    });
                }
            }
        };
        // The install (download + extract, potentially hundreds of MB) goes to
        // the workbench runtime's dedicated "ACP client" executor, NOT the
        // global single-worker JIPipeQueuedRunnableExecutor: a long install
        // must not starve the pipeline runs (and vice versa).
        runtime.getExecutor().enqueue(runnable);
    }

    /**
     * The hosting dialog's preferred size, derived entirely from measurement
     * (no fixed text dimensions): the width is the measured toolbar/content
     * preferred width (the rows' labels measure themselves to the text), and
     * the height caps the list at {@link #MAX_VISIBLE_ROWS} measured rows -
     * a longer catalog scrolls inside the list, it does not grow the dialog
     * (and in the empty state the dialog sizes to the empty card's content).
     *
     * @return the dialog content's preferred (and maximum) size
     */
    public Dimension getMeasuredDialogSize() {
        Dimension toolbar = toolBar.getPreferredSize();
        Dimension content = cardPanel.getPreferredSize();
        int rowHeight = rows.getComponentCount() > 0
                ? rows.getComponent(0).getPreferredSize().height
                : 0;
        int contentHeight = content.height;
        if (rowHeight > 0 && contentHeight > rowHeight * MAX_VISIBLE_ROWS) {
            contentHeight = rowHeight * MAX_VISIBLE_ROWS;
        }
        return new Dimension(
                Math.max(toolbar.width, content.width),
                toolbar.height + contentHeight);
    }

    private void initialize() {
        setLayout(new BorderLayout());

        toolBar.setFloatable(false);
        toolBar.setBorder(BorderFactory.createMatteBorder(0, 0, 1, 0,
                ThemeUtils.getCurrentStyle().getBorderColor()));
        toolBar.add(statusLabel);
        toolBar.add(Box.createHorizontalGlue());
        JButton refreshButton = UIUtils.createIconOnlyButton("Refresh agent catalog",
                JIPipe.RESOURCES.getIcon16("actions/cm_refresh.png"), this::refreshFromNetwork);
        toolBar.add(refreshButton);
        add(toolBar, BorderLayout.NORTH);

        // Empty card: the offline / first-start state.
        JPanel emptyCard = new JPanel(new GridBagLayout());
        emptyCard.setOpaque(false);
        JLabel emptyLabel = new JLabel(
                "No agents available. Install agents in AI settings (or refresh the catalog).",
                SwingConstants.CENTER);
        emptyLabel.setForeground(UIManager.getColor("Label.disabledForeground"));
        GridBagConstraints gbc = new GridBagConstraints();
        gbc.gridx = 0;
        gbc.gridy = 0;
        gbc.anchor = GridBagConstraints.CENTER;
        emptyCard.add(emptyLabel, gbc);
        JButton settingsButton = UIUtils.createButton("Open AI settings",
                JIPipe.RESOURCES.getIcon16("actions/configure.png"), () ->
                        getDesktopProjectWorkbench().openSettingsSection(
                                SettingsScope.APPLICATION, "org.hkijena.jipipe:ai-store"));
        gbc.gridy = 1;
        gbc.insets = new Insets(8, 0, 0, 0);
        emptyCard.add(settingsButton, gbc);
        cardPanel.add(emptyCard, CARD_EMPTY);

        // List card
        rows.setLayout(new BoxLayout(rows, BoxLayout.Y_AXIS));
        rows.setOpaque(false);
        JScrollPane listScroll = new JScrollPane(rows);
        listScroll.setBorder(BorderFactory.createEmptyBorder());
        listCard.add(listScroll, BorderLayout.CENTER);
        cardPanel.add(listCard, CARD_LIST);
        cardPanel.setLayout(cards);

        add(cardPanel, BorderLayout.CENTER);
    }
}
