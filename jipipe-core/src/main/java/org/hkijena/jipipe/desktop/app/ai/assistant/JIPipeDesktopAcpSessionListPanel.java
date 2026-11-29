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
import org.hkijena.jipipe.api.acp.AcpAgentRuntime;
import org.hkijena.jipipe.api.acp.AcpDebugAgent;
import org.hkijena.jipipe.api.acp.AcpSessionRecord;
import org.hkijena.jipipe.desktop.app.JIPipeDesktopProjectWorkbench;
import org.hkijena.jipipe.desktop.app.JIPipeDesktopProjectWorkbenchPanel;
import org.hkijena.jipipe.desktop.commons.dialogs.JIPipeDesktopDialogs;
import org.hkijena.jipipe.utils.UIUtils;

import javax.swing.*;
import java.awt.*;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Optional;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/**
 * The session list card of the AI assistant panel: one row per
 * {@link AcpSessionRecord} of the project, newest first. A row is opened by
 * a double-click, the Enter key, or the context menu's Continue (the row
 * is then delivered to the {@link #setSessionSelectedCallback consumer});
 * a single click only selects. Right-click opens the row's context menu
 * (Continue, Rename, Export transcript, Delete - the export and delete
 * actions are handed to the owning panel through
 * {@link #setExportHandler} / {@link #setDeleteHandler}). The "New session"
 * button fires the {@link #setNewSessionCallback} callback (the panel then
 * opens the agent picker).
 * <p>
 * <b>Threading:</b> every public entry point of this panel must be called on
 * the EDT (it mutates Swing directly).
 */
public class JIPipeDesktopAcpSessionListPanel extends JIPipeDesktopProjectWorkbenchPanel {

    private static final DateTimeFormatter TIME_FORMAT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(ZoneId.systemDefault());

    private final DefaultListModel<AcpSessionRecord> listModel = new DefaultListModel<>();
    private final JList<AcpSessionRecord> sessionList = new JList<>(listModel);
    private final JPanel emptyCard = new JPanel(new GridBagLayout());
    private final JPanel listCard = new JPanel(new BorderLayout());
    private final JPanel cardPanel = new JPanel(new CardLayout());
    private static final String CARD_EMPTY = "empty";
    private static final String CARD_LIST = "list";

    private Consumer<AcpSessionRecord> sessionSelectedCallback;
    /** Exports one row's transcript (owned by the assistant panel). */
    private BiConsumer<AcpSessionRecord, AcpTranscriptExportFormat> exportHandler;
    /** Deletes one row's session (owned by the assistant panel). */
    private Consumer<AcpSessionRecord> deleteHandler;
    /** The agent display names of the last refresh, by record identity. */
    private final java.util.Map<AcpSessionRecord, String> agentNames = new java.util.IdentityHashMap<>();
    /**
     * The session manager's metadata sink, held as a stable object so the
     * subscription (constructor) and the removal ({@link #dispose()}) use the
     * SAME reference (a fresh method reference would not match and would
     * leak). Removal chain: the owning assistant panel's {@code dispose()}
     * calls this panel's {@link #dispose()}, which unregisters the sink from
     * the shared session manager.
     */
    private final Consumer<String> metadataSink = this::onSessionMetadata;

    /**
     * @param workbench the hosting workbench
     */
    public JIPipeDesktopAcpSessionListPanel(JIPipeDesktopProjectWorkbench workbench) {
        super(workbench);
        initialize();
        refresh();
        // Live agent-set session metadata: the workbench's shared session
        // manager fans the changed record's id out on the SDK's
        // update-delivery thread, and this panel re-renders the row. The
        // runtime already exists here (refresh reads the catalog through it),
        // so the subscription creates no new side effect.
        getDesktopProjectWorkbench().getAcpAgentRuntime().getSessions()
                .onMetadataChange(metadataSink);
    }

    /**
     * One session record's agent-side metadata changed (the agent set the
     * title or the activity time): when the record is rendered here, repaint
     * the list - the cell renderer reads the record live, so the row
     * re-renders with the new values. Runs on the SDK's update-delivery
     * thread: the model check hops to the event dispatch thread.
     *
     * @param recordId the changed session record's id
     */
    private void onSessionMetadata(String recordId) {
        SwingUtilities.invokeLater(() -> {
            for (int i = 0; i < listModel.size(); i++) {
                if (recordId.equals(listModel.getElementAt(i).getId())) {
                    sessionList.repaint();
                    return;
                }
            }
        });
    }

    /**
     * Disposes the panel: removes its metadata sink from the shared session
     * manager, so a disposed panel neither leaks its component tree through
     * the consumer list nor repaints as a ghost on later metadata events.
     * Null-safe: when the workbench has no ACP runtime (never created, or
     * already torn down by the workbench's close path), there is no manager
     * to unregister from; peeking (instead of getting) guarantees dispose
     * never builds a runtime as a side effect.
     */
    public void dispose() {
        AcpAgentRuntime runtime = getDesktopProjectWorkbench().peekAcpAgentRuntime();
        if (runtime != null) {
            runtime.getSessions().removeMetadataChange(metadataSink);
        }
    }

    /**
     * Sets the callback that receives a session when the user selects one.
     *
     * @param callback the callback, may be null
     */
    public void setSessionSelectedCallback(Consumer<AcpSessionRecord> callback) {
        this.sessionSelectedCallback = callback;
    }

    /**
     * Sets the export handler: one row's transcript in the given format
     * (the assistant panel's file-chooser-backed export).
     *
     * @param handler the handler, may be null (the menu hides the export
     *                entries)
     */
    public void setExportHandler(BiConsumer<AcpSessionRecord, AcpTranscriptExportFormat> handler) {
        this.exportHandler = handler;
    }

    /**
     * Sets the delete handler: confirms and removes one row's session (the
     * assistant panel owns the session lifecycle: the live runtime handle,
     * the active-record reset, the project modification).
     *
     * @param handler the handler, may be null (the menu hides the delete
     *                entry)
     */
    public void setDeleteHandler(Consumer<AcpSessionRecord> handler) {
        this.deleteHandler = handler;
    }

    /**
     * The display name of the agent a session record was opened with: the
     * built-in debug agent's name, a cached catalog entry's name, or the
     * stripped launch config id (never null; the raw prefixed id is never
     * shown).
     *
     * @param cachedEntries  the cached catalog entries (may be null or empty)
     * @param launchConfigId the record's launch config id, may be null
     * @return the agent's display name, never null
     */
    public static String agentDisplayName(List<AcpAgentCatalogEntry> cachedEntries, String launchConfigId) {
        if (launchConfigId == null || launchConfigId.isBlank()) {
            return "";
        }
        if (AcpDebugAgent.LAUNCH_CONFIG_ID.equals(launchConfigId)) {
            return AcpDebugAgent.AGENT_NAME;
        }
        String registryId = launchConfigId.startsWith("acp:agent:")
                ? launchConfigId.substring("acp:agent:".length())
                : launchConfigId;
        if (cachedEntries != null) {
            for (AcpAgentCatalogEntry entry : cachedEntries) {
                if (entry.id().equals(registryId)) {
                    return entry.name() != null && !entry.name().isBlank() ? entry.name() : registryId;
                }
            }
        }
        return registryId;
    }

    /**
     * Re-reads the project's session list and rebuilds the rows. The agent
     * display names resolve once per refresh against the runtime's cached
     * catalog (a file read, no network).
     */
    public void refresh() {
        List<AcpSessionRecord> sessions = getProject().getAiSessions();
        List<AcpAgentCatalogEntry> cachedEntries = AcpAgentCatalog.loadCached(
                getDesktopProjectWorkbench().getAcpAgentRuntime().getUserDir()
                        .resolve("ai/acp-registry.json"));
        agentNames.clear();
        for (AcpSessionRecord session : sessions) {
            agentNames.put(session, agentDisplayName(cachedEntries, session.getLaunchConfigId()));
        }
        listModel.removeAllElements();
        if (sessions == null || sessions.isEmpty()) {
            showCard(CARD_EMPTY);
            return;
        }
        // Newest first: the record's update time descends, the create time
        // breaks ties.
        sessions.stream()
                .sorted((a, b) -> {
                    int c = Long.compare(b.getUpdatedAtEpochMs(), a.getUpdatedAtEpochMs());
                    return c != 0 ? c : Long.compare(b.getCreatedAtEpochMs(), a.getCreatedAtEpochMs());
                })
                .forEach(listModel::addElement);
        showCard(CARD_LIST);
    }

    /**
     * Shows one of the card panel's cards. The layout is read from the
     * panel: the CardLayout instance lives there (adding the cards and
     * showing them must use the same layout instance, or Swing answers with
     * "wrong parent for CardLayout").
     */
    private void showCard(String name) {
        ((CardLayout) cardPanel.getLayout()).show(cardPanel, name);
    }

    private void initialize() {
        setLayout(new BorderLayout());

        // No toolbar: the panel header's "New" action starts sessions, and the
        // agent picker offers the explicit agent choice.

        // Empty card
        emptyCard.setOpaque(false);
        JLabel emptyLabel = new JLabel("No AI sessions yet. Start one with a new session.", SwingConstants.CENTER);
        emptyLabel.setForeground(UIManager.getColor("Label.disabledForeground"));
        GridBagConstraints gbc = new GridBagConstraints();
        gbc.gridx = 0;
        gbc.gridy = 0;
        gbc.anchor = GridBagConstraints.CENTER;
        emptyCard.add(emptyLabel, gbc);
        cardPanel.add(emptyCard, CARD_EMPTY);

        // List card
        sessionList.setCellRenderer(new SessionListCellRenderer());
        sessionList.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent e) {
                int index = sessionList.locationToIndex(e.getPoint());
                if (index < 0) {
                    return;
                }
                // locationToIndex answers the CLOSEST row: without the bounds
                // check, a click into the empty space below the rows selects
                // the last one.
                Rectangle bounds = sessionList.getCellBounds(index, index);
                if (bounds == null || !bounds.contains(e.getPoint())) {
                    return;
                }
                if (SwingUtilities.isRightMouseButton(e)) {
                    // Right-click selects the row under the cursor and opens
                    // its context menu (standard desktop list behavior).
                    sessionList.setSelectedIndex(index);
                    sessionList.ensureIndexIsVisible(index);
                    showSessionMenu(e, sessionList.getModel().getElementAt(index));
                    return;
                }
                // A single left click only selects (the JList does that); a
                // double click opens.
                if (SwingUtilities.isLeftMouseButton(e) && e.getClickCount() == 2
                        && sessionSelectedCallback != null) {
                    sessionSelectedCallback.accept(sessionList.getModel().getElementAt(index));
                }
            }
        });
        // Enter opens the selected session.
        sessionList.getInputMap(JComponent.WHEN_FOCUSED)
                .put(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0), "open-session");
        sessionList.getActionMap().put("open-session", new AbstractAction() {
            @Override
            public void actionPerformed(java.awt.event.ActionEvent e) {
                AcpSessionRecord record = sessionList.getSelectedValue();
                if (record != null && sessionSelectedCallback != null) {
                    sessionSelectedCallback.accept(record);
                }
            }
        });
        JScrollPane listScroll = new JScrollPane(sessionList);
        listScroll.setBorder(BorderFactory.createEmptyBorder());
        listCard.add(listScroll, BorderLayout.CENTER);
        cardPanel.add(listCard, CARD_LIST);

        add(cardPanel, BorderLayout.CENTER);
    }

    /**
     * The row's context menu: Continue (opens the session, the same callback
     * a double-click and Enter use), Rename..., Export transcript (JSON or
     * Markdown, handed to the owning panel's export handler), and Delete
     * (handed to the owning panel's delete handler). Export and Delete are
     * absent when their handler is not set.
     * <p>
     * Must be called on the EDT.
     *
     * @param e      the triggering mouse event (the menu's anchor)
     * @param record the row's record
     */
    private void showSessionMenu(MouseEvent e, AcpSessionRecord record) {
        JPopupMenu menu = new JPopupMenu();
        menu.add(UIUtils.createMenuItem("Continue", "Opens the session",
                JIPipe.RESOURCES.getIcon16("actions/media-playback-start.png"), () -> {
                    if (sessionSelectedCallback != null) {
                        sessionSelectedCallback.accept(record);
                    }
                }));
        menu.add(UIUtils.createMenuItem("Rename...", "Renames the session",
                JIPipe.RESOURCES.getIcon16("actions/accessories-text-editor.png"),
                () -> renameSession(record)));
        if (exportHandler != null) {
            JMenu exportMenu = new JMenu("Export transcript");
            exportMenu.setIcon(JIPipe.RESOURCES.getIcon16("actions/document-export.png"));
            exportMenu.add(UIUtils.createMenuItem("JSON", "Exports the transcript as a JSON document",
                    JIPipe.RESOURCES.getIcon16("actions/document-export.png"),
                    () -> exportHandler.accept(record, AcpTranscriptExportFormat.JSON)));
            exportMenu.add(UIUtils.createMenuItem("Markdown", "Exports the transcript as a Markdown document",
                    JIPipe.RESOURCES.getIcon16("actions/document-export.png"),
                    () -> exportHandler.accept(record, AcpTranscriptExportFormat.MARKDOWN)));
            menu.add(exportMenu);
        }
        if (deleteHandler != null) {
            menu.add(UIUtils.createMenuItem("Delete", "Deletes the session and its transcript",
                    JIPipe.RESOURCES.getIcon16("actions/delete.png"), () -> deleteHandler.accept(record)));
        }
        menu.show(sessionList, e.getX(), e.getY());
    }

    /**
     * Renames the session: asks for a new title seeded with the current one
     * (the same dialog the chat card's rename uses); a blank (counted as
     * dismiss by the dialog), unchanged, or cancelled input changes nothing.
     * Must be called on the EDT.
     *
     * @param record the row's record
     */
    private void renameSession(AcpSessionRecord record) {
        Optional<String> input = JIPipeDesktopDialogs.inputText(this, "Rename session",
                "Enter the new title of the session", record.getTitle());
        if (input.isEmpty() || input.get().equals(record.getTitle())) {
            return;
        }
        record.setTitle(input.get());
        getDesktopProjectWorkbench().setProjectModified(true);
        refresh();
    }

    /**
     * A row of the session list: the agent indicator (the same left-hand
     * accent bar the add-nodes panel's rows have), the session title (or its
     * truncated id), and its update time, with the agent's display name as
     * the meta line. An inner (non-static) class: it reads the refresh-time
     * agent names of its owning panel.
     */
    private final class SessionListCellRenderer extends JPanel implements ListCellRenderer<AcpSessionRecord> {
        private final JLabel title = new JLabel();
        private final JLabel meta = new JLabel();
        private final IndicatorBar indicator = new IndicatorBar();

        SessionListCellRenderer() {
            super(new BorderLayout(8, 0));
            // Opaque: the selection highlight is the row's background.
            setOpaque(true);
            setBorder(UIUtils.createEmptyBorder(4));
            title.setFont(title.getFont().deriveFont(Font.BOLD));
            meta.setForeground(UIManager.getColor("Label.disabledForeground"));
            JPanel left = new JPanel(new BorderLayout(0, 2));
            left.setOpaque(false);
            left.add(title, BorderLayout.NORTH);
            left.add(meta, BorderLayout.CENTER);
            add(indicator, BorderLayout.WEST);
            add(left, BorderLayout.CENTER);
        }

        @Override
        public Component getListCellRendererComponent(JList<? extends AcpSessionRecord> list,
                                                      AcpSessionRecord value, int index, boolean isSelected, boolean cellHasFocus) {
            setBackground(isSelected
                    ? UIManager.getColor("List.selectionBackground")
                    : UIManager.getColor("List.background"));
            title.setForeground(isSelected
                    ? UIManager.getColor("List.selectionForeground")
                    : UIManager.getColor("Label.foreground"));
            if (value == null) {
                title.setText("");
                meta.setText("");
                indicator.setColor(null);
                setToolTipText(null);
            } else {
                indicator.setColor(agentIndicatorColor(value.getLaunchConfigId()));
                String titleText = value.getTitle() != null && !value.getTitle().isBlank()
                        ? value.getTitle()
                        : value.getId();
                title.setText(elideToFit(list, titleText));
                // The full title is the row tooltip: the ellipsis hides text.
                setToolTipText(titleText);
                // The agent is secondary info; the internal id is not shown.
                String agent = agentNames.getOrDefault(value, "");
                meta.setText(agent + (agent.isEmpty() ? "" : "  |  ") + timeOf(value));
            }
            return this;
        }

        /**
         * Elides the title to the row's MEASURED available width (the list
         * width minus the list insets, the row border, the indicator bar,
         * and the layout gap): no character limit is assumed. Until the
         * list is laid out (width 0), the text renders unmeasured.
         *
         * @param list      the rendering list (its width is the row budget)
         * @param titleText the full title text
         * @return the text, ellipsized when it overflows the measured width
         */
        private String elideToFit(JList<?> list, String titleText) {
            Insets listInsets = list.getInsets();
            Insets rowInsets = getInsets();
            int available = list.getWidth()
                    - listInsets.left - listInsets.right
                    - rowInsets.left - rowInsets.right
                    - indicator.getPreferredSize().width
                    - ((BorderLayout) getLayout()).getHgap();
            if (available <= 0) {
                return titleText;
            }
            java.awt.FontMetrics metrics = title.getFontMetrics(title.getFont());
            Rectangle iconR = new Rectangle();
            Rectangle textR = new Rectangle();
            return SwingUtilities.layoutCompoundLabel(metrics, titleText, null, 0, 0, 0, 0,
                    new Rectangle(0, 0, available, metrics.getHeight()), iconR, textR, 0);
        }

        private static String timeOf(AcpSessionRecord record) {
            long time = record.getUpdatedAtEpochMs() > 0
                    ? record.getUpdatedAtEpochMs()
                    : record.getCreatedAtEpochMs();
            return TIME_FORMAT.format(Instant.ofEpochMilli(time));
        }
    }

    /**
     * The row's left-hand accent bar: a rounded vertical strip colored by
     * the session's agent (the add-nodes panel's rows carry the same bar,
     * colored by function). Height follows the row.
     */
    private static final class IndicatorBar extends JPanel {
        private Color color;

        IndicatorBar() {
            setOpaque(false);
            setPreferredSize(new Dimension(6, 36));
        }

        void setColor(Color color) {
            this.color = color;
            repaint();
        }

        @Override
        protected void paintComponent(Graphics g) {
            super.paintComponent(g);
            if (color == null) {
                return;
            }
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setColor(color);
            g2.fillRoundRect(0, 2, getWidth(), Math.max(0, getHeight() - 4), 6, 6);
            g2.dispose();
        }
    }

    /**
     * @param launchConfigId the session's launch config id, may be null
     * @return a stable, distinct accent color for the session's agent (the
     *         hue derives from the id's hash, the saturation and brightness
     *         are fixed pastel values)
     */
    private static Color agentIndicatorColor(String launchConfigId) {
        int hash = (launchConfigId == null ? "" : launchConfigId).hashCode();
        float hue = (Math.abs(hash) % 360) / 360f;
        return Color.getHSBColor(hue, 0.35f, 0.80f);
    }
}
