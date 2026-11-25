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
import org.hkijena.jipipe.utils.UIUtils;

import javax.swing.*;
import java.awt.*;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.function.Consumer;

/**
 * The session list card of the AI assistant panel: one row per
 * {@link AcpSessionRecord} of the project, newest first. A row click
 * delivers the record to the {@link #setSessionSelectedCallback consumer};
 * the "New session" button fires the {@link #setNewSessionCallback} callback
 * (the panel then opens the agent picker).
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
                if (sessionSelectedCallback != null) {
                    sessionSelectedCallback.accept(sessionList.getModel().getElementAt(index));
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
            } else {
                indicator.setColor(agentIndicatorColor(value.getLaunchConfigId()));
                String titleText = value.getTitle() != null && !value.getTitle().isBlank()
                        ? value.getTitle()
                        : value.getId();
                if (titleText.length() > 40) {
                    titleText = titleText.substring(0, 37) + "...";
                }
                title.setText(titleText);
                // The agent is secondary info; the internal id is not shown.
                String agent = agentNames.getOrDefault(value, "");
                meta.setText(agent + (agent.isEmpty() ? "" : "  |  ") + timeOf(value));
            }
            return this;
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
