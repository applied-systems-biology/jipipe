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

package org.hkijena.jipipe.desktop.app.running.logs;

import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.api.run.JIPipeRunnableLogEntry;
import org.hkijena.jipipe.api.acp.AcpAttachment;
import org.hkijena.jipipe.desktop.app.JIPipeDesktopProjectWorkbench;
import org.hkijena.jipipe.desktop.app.JIPipeDesktopProjectWorkbenchPanel;
import org.hkijena.jipipe.utils.JIPipeDesktopSplitPane;
import org.hkijena.jipipe.utils.StringUtils;
import org.hkijena.jipipe.utils.ThemeUtils;
import org.hkijena.jipipe.utils.UIUtils;

import javax.swing.*;
import java.awt.*;

public class JIPipeDesktopLogViewer extends JIPipeDesktopProjectWorkbenchPanel implements JIPipeDesktopRunnableLogsCollection.LogClearedEventListener, JIPipeDesktopRunnableLogsCollection.LogEntryAddedEventListener, JIPipeDesktopRunnableLogsCollection.LogUpdatedEventListener {
    private final JList<JIPipeRunnableLogEntry> logEntryJList = new JList<>();
    private JIPipeRunnableLogEntry currentlyDisplayedLog;
    private JIPipeDesktopLogViewLogUI currentlyShownLog;
    private JIPipeDesktopSplitPane splitPane;

    public JIPipeDesktopLogViewer(JIPipeDesktopProjectWorkbench workbenchUI) {
        super(workbenchUI);
        initialize();
        JIPipeDesktopRunnableLogsCollection.getInstance().getLogClearedEventEmitter().subscribeWeak(this);
        JIPipeDesktopRunnableLogsCollection.getInstance().getLogEntryAddedEventEmitter().subscribeWeak(this);
        JIPipeDesktopRunnableLogsCollection.getInstance().getLogUpdatedEventEmitter().subscribeWeak(this);
        updateEntryList();
    }

    private void initialize() {
        setLayout(new BorderLayout());
        logEntryJList.setCellRenderer(new LogEntryRenderer());

        // List panel
        JPanel leftPanel = new JPanel(new BorderLayout());
        leftPanel.add(new JScrollPane(logEntryJList), BorderLayout.CENTER);
        logEntryJList.addListSelectionListener(e -> {
            JIPipeRunnableLogEntry selectedValue = logEntryJList.getSelectedValue();
            if (selectedValue != null) {
                showLog(selectedValue);
            }
        });

        JToolBar leftToolbar = new JToolBar();
        leftToolbar.setFloatable(false);
        leftPanel.add(leftToolbar, BorderLayout.NORTH);

        JButton clearButton = new JButton("Clear", JIPipe.RESOURCES.getIcon16("actions/edit-clear.png"));
        clearButton.addActionListener(e -> JIPipeDesktopRunnableLogsCollection.getInstance().clear());
        leftToolbar.add(clearButton);

        leftToolbar.add(UIUtils.createButton("Mark all as read",
                JIPipe.RESOURCES.getIcon16("actions/check-double.png"),
                () -> JIPipeDesktopRunnableLogsCollection.getInstance().markAllAsRead()));

        // Attach the shown run's log to the AI chat: the agent reads the
        // NDJSON file directly (fewer turns than asking the user where it is).
        leftToolbar.add(UIUtils.createButton("Attach to AI chat",
                JIPipe.RESOURCES.getIcon16("actions/mail-attachment.png"),
                this::attachShownLogToAIChat));

        // Split pane
        splitPane = new JIPipeDesktopSplitPane(JSplitPane.HORIZONTAL_SPLIT,
                UIUtils.wrapInIslandPanelIfNeeded(leftPanel),
                UIUtils.wrapInIslandPanelIfNeeded(new JPanel()),
                new JIPipeDesktopSplitPane.DynamicSidebarRatio(450, true));
        add(splitPane, BorderLayout.CENTER);
    }

    @Override
    public void onLogCleared(JIPipeDesktopRunnableLogsCollection.LogClearedEvent event) {
        currentlyDisplayedLog = null;
        updateEntryList();
    }

    /**
     * Attaches the currently shown run's log to the AI chat (the project
     * workbench's attachment tray; an AI panel sends it with the next
     * prompt). The log is referenced by its NDJSON path - the agent reads
     * it directly.
     */
    private void attachShownLogToAIChat() {
        JIPipeRunnableLogEntry entry = currentlyDisplayedLog;
        if (entry == null || !(getWorkbench() instanceof JIPipeDesktopProjectWorkbench projectWorkbench)) {
            return;
        }
        String label = entry.getName() != null ? entry.getName() : "Run log";
        // The log is an ndjson file on disk: it travels as a resource link
        // (the agent reads the file itself, the IntelliJ pattern).
        projectWorkbench.attachToAIChat(AcpAttachment.of(AcpAttachment.Kind.Log,
                label, entry.getPath() != null ? entry.getPath().toString() : null, null));
    }

    @Override
    public void onLogEntryAdded(JIPipeDesktopRunnableLogsCollection.LogEntryAddedEvent event) {
        updateEntryList();
        if (currentlyDisplayedLog != null) {
            logEntryJList.setSelectedValue(currentlyDisplayedLog, true);
            showLog(currentlyDisplayedLog);
        }
    }

    private void updateEntryList() {
        DefaultListModel<JIPipeRunnableLogEntry> model = new DefaultListModel<>();
        for (JIPipeRunnableLogEntry logEntry : JIPipeDesktopRunnableLogsCollection.getInstance().getLogEntries()) {
            if (!model.contains(logEntry)) {
                model.add(0, logEntry);
            }
        }
        logEntryJList.setModel(model);
    }

    public void showLog(JIPipeRunnableLogEntry entry) {
        currentlyDisplayedLog = entry;
        // One panel per opened entry: releasing the previous one unsubscribes its batch listener
        // and stops its tree panel's timer and background reads (no listener leak per entry)
        if (currentlyShownLog != null) {
            currentlyShownLog.dispose();
        }
        currentlyShownLog = new JIPipeDesktopLogViewLogUI(getDesktopWorkbench(), entry);
        splitPane.setRightComponent(UIUtils.wrapInIslandPanelIfNeeded(currentlyShownLog));
        JIPipeDesktopRunnableLogsCollection.getInstance().markAsRead(entry);
        splitPane.applyRatio();
    }

    @Override
    public void onLogUpdated(JIPipeDesktopRunnableLogsCollection.LogUpdatedEvent event) {
        logEntryJList.repaint(50);
    }

    public static class LogEntryRenderer extends JPanel implements ListCellRenderer<JIPipeRunnableLogEntry> {

        private JLabel nameLabel;
        private JLabel timeLabel;
        private JLabel successLabel;

        public LogEntryRenderer() {
            initialize();
        }

        private void initialize() {
            setLayout(new GridBagLayout());
            setOpaque(true);
            setFont(new Font(Font.DIALOG, Font.PLAIN, ThemeUtils.getCurrentStyle().getFontSizeNormal()));
            setBorder(BorderFactory.createEmptyBorder(4, 4, 4, 4));

            Insets border = new Insets(2, 4, 2, 2);

            nameLabel = new JLabel();
            add(nameLabel, new GridBagConstraints() {
                {
                    gridx = 0;
                    gridy = 0;
                    anchor = WEST;
                    insets = border;
                }
            });

            timeLabel = new JLabel();
            timeLabel.setFont(new Font(Font.MONOSPACED, Font.BOLD, ThemeUtils.getCurrentStyle().getFontSizeNormal()));
            add(timeLabel, new GridBagConstraints() {
                {
                    gridx = 0;
                    gridy = 1;
                    anchor = WEST;
                    insets = border;
                }
            });

            successLabel = new JLabel();
            add(successLabel, new GridBagConstraints() {
                {
                    gridx = 0;
                    gridy = 2;
                    anchor = WEST;
                    insets = border;
                }
            });

            JPanel glue = new JPanel();
            glue.setOpaque(false);
            add(glue, new GridBagConstraints() {
                {
                    gridx = 2;
                    weightx = 1;
                }
            });
        }

        @Override
        public Component getListCellRendererComponent(JList<? extends JIPipeRunnableLogEntry> list, JIPipeRunnableLogEntry value, int index, boolean isSelected, boolean cellHasFocus) {
            nameLabel.setText(value.getName());
            timeLabel.setText(StringUtils.formatDateTime(value.getDateTime()));
            if (value.isSuccess()) {
                if (value.getNotifications().isEmpty()) {
                    nameLabel.setIcon(JIPipe.RESOURCES.getIcon16("emblems/emblem-rabbitvcs-normal.png"));
                    successLabel.setText("Successful");
                } else {
                    nameLabel.setIcon(JIPipe.RESOURCES.getIcon16("emblems/warning.png"));
                    successLabel.setText("Successful (" + value.getNotifications().getNotifications().size() + " warnings)");
                }
            } else {
                nameLabel.setIcon(JIPipe.RESOURCES.getIcon16("emblems/vcs-conflicting.png"));
                successLabel.setText("Failed");
            }

            if (isSelected) {
                nameLabel.setForeground(UIManager.getColor("List.selectionForeground"));
                setBackground(UIManager.getColor("List.selectionBackground"));
            } else {
                if (value.isRead()) {
                    nameLabel.setForeground(Color.LIGHT_GRAY);
                } else {
                    nameLabel.setForeground(UIManager.getColor("List.selectionForeground"));
                }
                setBackground(UIManager.getColor("List.background"));
            }

            timeLabel.setForeground(nameLabel.getForeground());
            successLabel.setForeground(nameLabel.getForeground());

            return this;
        }
    }
}
