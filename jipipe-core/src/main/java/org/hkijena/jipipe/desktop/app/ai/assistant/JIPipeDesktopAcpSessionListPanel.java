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
import org.hkijena.jipipe.api.acp.AcpSessionRecord;
import org.hkijena.jipipe.desktop.app.JIPipeDesktopProjectWorkbench;
import org.hkijena.jipipe.desktop.app.JIPipeDesktopProjectWorkbenchPanel;
import org.hkijena.jipipe.desktop.commons.components.SplitButton;
import org.hkijena.jipipe.utils.ThemeUtils;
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
    private Runnable newSessionDefaultCallback;
    private Runnable chooseAgentCallback;

    /**
     * @param workbench the hosting workbench
     */
    public JIPipeDesktopAcpSessionListPanel(JIPipeDesktopProjectWorkbench workbench) {
        super(workbench);
        initialize();
        refresh();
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
     * Sets the callback for the split button's main action (start a new
     * session with the default agent).
     *
     * @param callback the callback, may be null
     */
    public void setNewSessionDefaultCallback(Runnable callback) {
        this.newSessionDefaultCallback = callback;
    }

    /**
     * Sets the callback for the split button's "Choose agent..." item (open
     * the agent picker).
     *
     * @param callback the callback, may be null
     */
    public void setChooseAgentCallback(Runnable callback) {
        this.chooseAgentCallback = callback;
    }

    /**
     * Re-reads the project's session list and rebuilds the rows.
     */
    public void refresh() {
        List<AcpSessionRecord> sessions = getProject().getAiSessions();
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

        JToolBar toolBar = new JToolBar();
        toolBar.setFloatable(false);
        toolBar.setBorder(BorderFactory.createMatteBorder(0, 0, 1, 0,
                ThemeUtils.getCurrentStyle().getBorderColor()));
        // A split button: the main action starts a session with the default
        // (last used) agent; the menu offers the explicit agent chooser and
        // the AI settings.
        SplitButton newSessionButton = new SplitButton("New session",
                JIPipe.RESOURCES.getIcon16("actions/document-new.png"));
        newSessionButton.getMainButton().addActionListener(e -> {
            if (newSessionDefaultCallback != null) {
                newSessionDefaultCallback.run();
            }
        });
        newSessionButton.addMenuItem("Choose agent...", e -> {
            if (chooseAgentCallback != null) {
                chooseAgentCallback.run();
            }
        });
        newSessionButton.addMenuItem("Open AI settings", e ->
                getDesktopProjectWorkbench().openSettingsSection(
                        org.hkijena.jipipe.api.settings.SettingsScope.APPLICATION,
                        "org.hkijena.jipipe:ai-store"));
        toolBar.add(newSessionButton);
        add(toolBar, BorderLayout.NORTH);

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
                if (index >= 0 && sessionSelectedCallback != null) {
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
     * A row of the session list: the session title (or its truncated id) and
     * its update time, with the agent's launch config id as the meta line.
     */
    private static final class SessionListCellRenderer extends JPanel implements ListCellRenderer<AcpSessionRecord> {
        private final JLabel title = new JLabel();
        private final JLabel meta = new JLabel();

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
            } else {
                String titleText = value.getTitle() != null && !value.getTitle().isBlank()
                        ? value.getTitle()
                        : value.getId();
                if (titleText.length() > 40) {
                    titleText = titleText.substring(0, 37) + "...";
                }
                title.setText(titleText);
                meta.setText(timeOf(value) + (value.getLaunchConfigId() != null
                        ? "  |  " + value.getLaunchConfigId() : ""));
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
}
