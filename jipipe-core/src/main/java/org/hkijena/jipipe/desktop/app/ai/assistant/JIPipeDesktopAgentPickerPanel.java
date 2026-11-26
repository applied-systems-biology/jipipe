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
import org.hkijena.jipipe.api.acp.AcpAgentIconCache;
import org.hkijena.jipipe.api.acp.AcpAgentInstaller;
import org.hkijena.jipipe.api.acp.AcpAgentRuntime;
import org.hkijena.jipipe.api.acp.AcpDebugAgent;
import org.hkijena.jipipe.api.acp.AcpLaunchConfig;
import org.hkijena.jipipe.api.JIPipeProgressInfo;
import org.hkijena.jipipe.api.run.JIPipeRunnable;
import org.hkijena.jipipe.api.settings.SettingsScope;
import org.hkijena.jipipe.desktop.app.JIPipeDesktopProjectWorkbench;
import org.hkijena.jipipe.desktop.app.JIPipeDesktopProjectWorkbenchPanel;
import org.hkijena.jipipe.desktop.app.settings.ai.JIPipeDesktopAgentListItem;
import org.hkijena.jipipe.desktop.commons.components.search.JIPipeDesktopSearchTextField;
import org.hkijena.jipipe.utils.ThemeUtils;
import org.hkijena.jipipe.utils.UIUtils;

import javax.swing.*;
import java.awt.*;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * The agent picker of the AI assistant panel: a searchable chooser over the
 * ready agents, one row per agent (reusing the AI store's
 * {@link JIPipeDesktopAgentListItem} states), delivered to the
 * {@link #setConfigSelectedCallback} consumer as its {@link AcpLaunchConfig}.
 * The debug agent is listed last (it is a built-in mock: no external
 * tooling, always resolvable, but it should never outrank a real agent).
 * <p>
 * <b>Only installed agents:</b> the picker lists the built-in debug agent and
 * the catalog agents the user INSTALLED through the settings screen (files
 * under the install directory). Entries that are not installed are not listed
 * at all - a resolvable npx launcher does not make an agent startable. While
 * no catalog agent is installed, the picker shows a hint with a deep link
 * into the AI settings store.
 * <p>
 * <b>Threading:</b> the catalog is read from its cache on the EDT (a file
 * read) and REFRESHed on a background job (the network fetch never blocks the
 * EDT). All public entry points of this panel must be called on the EDT.
 */
public class JIPipeDesktopAgentPickerPanel extends JIPipeDesktopProjectWorkbenchPanel {

    private static final String CARD_EMPTY = "empty";
    private static final String CARD_LIST = "list";

    /**
     * One row of the picker: the catalog entry (null for the debug agent
     * pseudo-row), whether it is the debug agent, its display state, and the
     * start action (null for rows that cannot start).
     *
     * @param entry      the catalog entry, or null for the debug agent
     * @param debugAgent true for the built-in debug agent pseudo-row
     * @param state      the row's display state
     * @param action     the start action, or null for non-startable rows
     */
    public record PickerRow(AcpAgentCatalogEntry entry, boolean debugAgent,
                            JIPipeDesktopAgentListItem.State state, Runnable action) {
    }

    private final AcpAgentRuntime runtime;
    private final JPanel cardPanel = new JPanel(new CardLayout());
    private final JPanel listCard = new JPanel(new BorderLayout());
    private final JPanel rows = new JPanel();
    private final JToolBar toolBar = new JToolBar();
    private final JLabel statusLabel = new JLabel();
    private final JIPipeDesktopSearchTextField searchField = new JIPipeDesktopSearchTextField();
    private final JScrollPane listScroll = new JScrollPane(rows);
    /**
     * The "only the built-in debug agent" hint: a label + a deep link into the
     * AI settings store, shown when no catalog agent is installed.
     */
    private final JPanel installHint = UIUtils.boxHorizontal();

    private Consumer<AcpLaunchConfig> configSelectedCallback;
    /** The ready rows' action label: "Start" for new sessions, "Switch" for a hand-over. */
    private String actionLabel = "Start";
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
     * Sets the ready rows' action label: "Start" when the picker opens for a
     * new session, "Switch" when it opens for an agent hand-over.
     *
     * @param actionLabel the label (never null)
     */
    public void setActionLabel(String actionLabel) {
        this.actionLabel = actionLabel;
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

    /**
     * Whether one catalog entry matches the search query: blank queries match
     * everything; otherwise the query must occur (case-insensitive) in the
     * entry's name or id.
     *
     * @param entry the catalog entry
     * @param query the search query, may be null or blank (matches all)
     * @return true when the entry matches
     */
    public static boolean matchesFilter(AcpAgentCatalogEntry entry, String query) {
        return entry.matchesSearchQuery(query);
    }

    /**
     * Sorts the rows into picker order: ready rows (catalog order), then
     * installable ones, then the rest, then the debug agent pseudo-row
     * (a mock: last so it never outranks a real agent). Stable: rows of the
     * same tier keep their input order.
     *
     * @param rows the rows in build order
     * @return the sorted rows
     */
    public static List<PickerRow> sortedRows(List<PickerRow> rows) {
        List<PickerRow> sorted = new ArrayList<>(rows);
        sorted.sort(Comparator.comparingInt(JIPipeDesktopAgentPickerPanel::tierOf));
        return sorted;
    }

    /**
     * The sort tier of one row: 0 ready, 1 installable (a binary
     * distribution exists for this platform), 2 everything else, 3 the debug
     * agent (a mock: sorted last so it never outranks a real agent).
     */
    private static int tierOf(PickerRow row) {
        if (row.debugAgent()) {
            return 3;
        }
        if (row.state() == JIPipeDesktopAgentListItem.State.READY) {
            return 0;
        }
        AcpAgentCatalogEntry entry = row.entry();
        if (entry != null && entry.distribution("binary") != null
                && entry.distribution("binary").platforms()
                .get(AcpAgentInstaller.currentPlatformKey()) != null) {
            return 1;
        }
        return 2;
    }

    /**
     * Builds the row list from the current entries (filtered by the search
     * field) and re-renders.
     */
    private void renderRows() {
        AcpAgentIconCache iconCache = runtime.getIconCache();
        rows.removeAll();
        List<PickerRow> pickerRows = new ArrayList<>();
        // The debug agent pseudo-row: built-in, always offered first.
        AcpLaunchConfig debugConfig = runtime.resolveConfig(AcpDebugAgent.LAUNCH_CONFIG_ID);
        pickerRows.add(new PickerRow(null, true,
                debugConfig != null ? JIPipeDesktopAgentListItem.State.READY
                        : JIPipeDesktopAgentListItem.State.NOT_INSTALLED,
                debugConfig != null ? () -> choose(debugConfig) : null));
        for (AcpAgentCatalogEntry entry : currentEntries) {
            PickerRow row = catalogRow(entry);
            if (row != null) {
                pickerRows.add(row);
            }
        }
        String query = searchField.getTextField().getText();
        List<PickerRow> visible = sortedRows(pickerRows).stream()
                .filter(row -> row.debugAgent()
                        ? debugAgentMatches(query)
                        : matchesFilter(row.entry(), query))
                .toList();
        for (PickerRow pickerRow : visible) {
            if (!pickerRow.debugAgent()) {
                // The row's icon may still need fetching: the cache invokes
                // the callback on the EDT after a successful store, and the
                // re-render then picks the icon up (a fresh cache never
                // calls back, so this cannot loop).
                iconCache.ensureCached(pickerRow.entry(), this::renderRows);
            }
            rows.add(rowComponent(pickerRow));
        }
        statusLabel.setText(visible.isEmpty() ? "No agent matches '" + query + "'" : "");
        // The "nothing installed yet" hint: only the built-in debug agent is
        // offered, no search is narrowing the list, and the catalog HAS
        // entries (an empty catalog shows the offline card instead).
        boolean onlyDebugAgent = visible.stream().allMatch(PickerRow::debugAgent) && query.isBlank();
        installHint.setVisible(onlyDebugAgent && !currentEntries.isEmpty());
        rows.revalidate();
        rows.repaint();
    }

    /**
     * Whether the search query matches the debug agent pseudo-row (by its
     * name or its launch config id).
     */
    private static boolean debugAgentMatches(String query) {
        if (query == null || query.isBlank()) {
            return true;
        }
        String needle = query.strip().toLowerCase();
        return AcpDebugAgent.AGENT_NAME.toLowerCase().contains(needle)
                || AcpDebugAgent.LAUNCH_CONFIG_ID.contains(needle);
    }

    /**
     * Builds the row of one catalog entry. Only installed agents are listed
     * ({@link AcpAgentRuntime#launchConfigFor} gates on the install); this
     * method is the picker's own belt-and-suspenders check.
     *
     * @return the row, or null when the entry is not installed and startable
     */
    private PickerRow catalogRow(AcpAgentCatalogEntry entry) {
        AcpLaunchConfig config = runtime.launchConfigFor(entry);
        if (config == null || !runtime.isInstalled(entry)) {
            return null;
        }
        return new PickerRow(entry, false, JIPipeDesktopAgentListItem.State.READY, () -> choose(config));
    }

    /**
     * The Swing row of one picker row: clicking the row (or its Start button)
     * chooses the agent.
     */
    private JComponent rowComponent(PickerRow pickerRow) {
        String name;
        String meta;
        if (pickerRow.debugAgent()) {
            name = AcpDebugAgent.AGENT_NAME;
            meta = "built-in";
        } else {
            name = pickerRow.entry().name() != null ? pickerRow.entry().name() : pickerRow.entry().id();
            meta = pickerRow.entry().version() != null ? pickerRow.entry().version() : null;
        }
        JIPipeDesktopAgentListItem item = new JIPipeDesktopAgentListItem(
                name, meta, pickerRow.state(),
                pickerRow.action() != null ? actionLabel : null, pickerRow.action());
        // The agent's icon at 16 px, left of the name: the debug agent's
        // pseudo id is never cached, so its lookup always falls back to the
        // built-in icon.
        item.setIcon(runtime.getIconCache().getIcon16(pickerRow.debugAgent()
                ? AcpDebugAgent.LAUNCH_CONFIG_ID
                : pickerRow.entry().id()));
        if (pickerRow.action() != null) {
            item.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            item.addMouseListener(new MouseAdapter() {
                @Override
                public void mouseClicked(MouseEvent e) {
                    pickerRow.action().run();
                }
            });
        }
        return item;
    }

    /**
     * Chooses an agent: closes the host dialog first, then delivers the config.
     */
    private void choose(AcpLaunchConfig config) {
        if (hostDialog != null) {
            hostDialog.setVisible(false);
        }
        if (configSelectedCallback != null) {
            configSelectedCallback.accept(config);
        }
    }

    private void buildRows(List<AcpAgentCatalogEntry> entries) {
        currentEntries = entries == null ? List.of() : entries;
        statusLabel.setText("");
        if (currentEntries.isEmpty()) {
            rows.removeAll();
            rows.revalidate();
            rows.repaint();
            showCard(CARD_EMPTY);
            return;
        }
        renderRows();
        showCard(CARD_LIST);
    }

    /**
     * Shows one of the card panel's cards. The layout is read from the
     * panel: adding the cards and showing them must use the same
     * CardLayout instance, or Swing answers with "wrong parent for
     * CardLayout".
     */
    private void showCard(String name) {
        ((CardLayout) cardPanel.getLayout()).show(cardPanel, name);
    }

    private void initialize() {
        setLayout(new BorderLayout());

        toolBar.setFloatable(false);
        toolBar.setBorder(BorderFactory.createMatteBorder(0, 0, 1, 0,
                ThemeUtils.getCurrentStyle().getBorderColor()));
        searchField.setToolTipText("Search agents by name or id");
        searchField.getTextField().putClientProperty("JTextField.placeholderText", "Search agents");
        searchField.getTextField().getDocument().addDocumentListener(new javax.swing.event.DocumentListener() {
            @Override
            public void insertUpdate(javax.swing.event.DocumentEvent e) {
                renderRows();
            }

            @Override
            public void removeUpdate(javax.swing.event.DocumentEvent e) {
                renderRows();
            }

            @Override
            public void changedUpdate(javax.swing.event.DocumentEvent e) {
                renderRows();
            }
        });
        toolBar.add(searchField);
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
        listScroll.setBorder(BorderFactory.createEmptyBorder());
        listScroll.getVerticalScrollBar().setUnitIncrement(16);
        listCard.add(listScroll, BorderLayout.CENTER);

        // The "nothing installed yet" hint lives at the bottom of the list
        // card: the catalog is loaded (the offline card has its own deep
        // link), but no agent was installed through the settings screen.
        JLabel hintLabel = new JLabel("No agents configured");
        hintLabel.setForeground(UIManager.getColor("Label.disabledForeground"));
        installHint.setBorder(UIUtils.createEmptyBorder(4));
        installHint.setOpaque(false);
        installHint.add(hintLabel);
        installHint.add(Box.createHorizontalGlue());
        installHint.add(UIUtils.createButton("Configure now",
                JIPipe.RESOURCES.getIcon16("actions/configure.png"), () -> {
                    if (hostDialog != null) {
                        hostDialog.setVisible(false);
                    }
                    getDesktopProjectWorkbench().openSettingsSection(
                            SettingsScope.APPLICATION, "org.hkijena.jipipe:ai-store");
                }));
        installHint.setVisible(false);
        listCard.add(installHint, BorderLayout.SOUTH);
        cardPanel.add(listCard, CARD_LIST);

        add(cardPanel, BorderLayout.CENTER);
    }
}
