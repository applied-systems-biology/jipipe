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

package org.hkijena.jipipe.desktop.app.history;

import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.api.history.persistent.JIPipePersistentHistory;
import org.hkijena.jipipe.api.history.persistent.JIPipePersistentHistoryEntry;
import org.hkijena.jipipe.api.history.persistent.JIPipePersistentSnapshots;
import org.hkijena.jipipe.api.history.persistent.JIPipeSnapshotContent;
import org.hkijena.jipipe.desktop.app.JIPipeDesktopProjectWorkbench;
import org.hkijena.jipipe.desktop.commons.dialogs.JIPipeDesktopDialogs;
import org.hkijena.jipipe.utils.PathUtils;
import org.hkijena.jipipe.utils.StringUtils;
import org.scijava.Disposable;

import javax.swing.*;
import java.awt.*;
import java.awt.event.ComponentAdapter;
import java.awt.event.ComponentEvent;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * The document history timeline (wave D, #1419): the workbench singleton tab that lists
 * the project's {@link JIPipePersistentHistory} entries, newest first, with the actions
 * of the persistent history: open the time machine for the selected entry, take a manual
 * snapshot (the persisted producer: {@link JIPipePersistentSnapshots#materialize} plus
 * {@link JIPipePersistentHistory#append(String, String, JIPipeSnapshotContent)}), and
 * clear the history.
 * <p>
 * Visibility (Design decision 10 of the plan): the timeline is hidden for a project
 * whose save path is a legacy {@code .jip} file (the panel renders an explanatory notice
 * instead; the save format can change via "Save as", so the state is re-derived on every
 * refresh instead of hiding the tab statically). An unsaved project renders the empty
 * state: the history starts with the first save. A queued-but-unsaved pre-restore
 * snapshot ({@link JIPipePersistentHistory#hasQueuedPreRestoreSnapshot()}) is listed at
 * the top and marked as queued.
 * <p>
 * The panel refreshes when it is shown (tab activation), when the project is saved (a
 * save appends a timeline entry through the writer), when the store's state changes
 * (the store's {@link JIPipePersistentHistory.HistoryChangedEvent}: a snapshot appended
 * by a producer this panel does not hear about otherwise, such as the agent snapshot
 * operation or the dock's persistent Snapshot button, a queued pre-restore snapshot,
 * or a clear from another site), and after its own actions. The panel's own store
 * mutations (manual snapshot, clear, the pre-restore queue of the time machine) run on
 * the EDT; the save-time append runs on the save queue inside the writer's workspace
 * lock. The two sides are mutually excluded by the store's own lock (the store's public
 * methods synchronize on it; the final-review ruling), so no panel action needs extra
 * synchronization.
 * <p>
 * The history-changed subscription is STRONG and marshals the refresh onto the EDT
 * ({@code SwingUtilities.invokeLater}): the store fires synchronously under its own
 * lock, on the thread of the mutation, so a save-time append notifies on the
 * save-queue thread, where Swing may not be touched (the C2 coalescer's events, in
 * contrast, are EDT-dispatched by its scheduler).
 */
public class JIPipeDesktopDocumentHistoryPanel extends JPanel implements Disposable, JIPipeDesktopProjectWorkbench.ProjectSavedEventListener, JIPipePersistentHistory.HistoryChangedEventListener {

    private static final String MANUAL_SNAPSHOT_LABEL = "Manual snapshot";

    private final JIPipeDesktopProjectWorkbench workbench;
    private final JToolBar toolBar = new JToolBar();
    private final JButton timeMachineButton;
    private final JButton manualSnapshotButton;
    private final JButton clearHistoryButton;
    private final JList<JIPipePersistentHistoryEntry> entryList = new JList<>();
    private final DefaultListModel<JIPipePersistentHistoryEntry> listModel = new DefaultListModel<>();
    private final JPanel centerPanel = new JPanel(new BorderLayout());

    /**
     * Creates the timeline panel for a project workbench. The panel is used as a
     * workbench singleton tab (see {@code JIPipeDesktopProjectWorkbench}).
     *
     * @param workbench the project workbench (provides the project, the status bar,
     *                  and the saved event the timeline refreshes on)
     */
    public JIPipeDesktopDocumentHistoryPanel(JIPipeDesktopProjectWorkbench workbench) {
        this.workbench = workbench;
        setLayout(new BorderLayout());

        timeMachineButton = new JButton("Time machine", JIPipe.RESOURCES.getIcon16("actions/edit-undo-history.png"));
        timeMachineButton.setToolTipText("Opens the time machine for the selected snapshot: choose what to restore from it");
        timeMachineButton.addActionListener(e -> openTimeMachine());
        timeMachineButton.setEnabled(false);
        toolBar.add(timeMachineButton);

        manualSnapshotButton = new JButton("Manual snapshot", JIPipe.RESOURCES.getIcon16("actions/filesave.png"));
        manualSnapshotButton.setToolTipText("Records a snapshot of the current state in the document history. It is stored in the project file with the next save.");
        manualSnapshotButton.addActionListener(e -> createManualSnapshot());
        toolBar.add(manualSnapshotButton);

        toolBar.add(Box.createHorizontalGlue());

        clearHistoryButton = new JButton("Clear history", JIPipe.RESOURCES.getIcon16("actions/clear-brush.png"));
        clearHistoryButton.setToolTipText("Removes all snapshots from the document history");
        clearHistoryButton.addActionListener(e -> clearHistory());
        toolBar.add(clearHistoryButton);

        entryList.setModel(listModel);
        entryList.setCellRenderer(new EntryCellRenderer());
        entryList.addListSelectionListener(e -> {
            if (!e.getValueIsAdjusting()) {
                updateButtonStates();
            }
        });

        // Refresh on every show (the tab content is shown when its tab is selected,
        // also on re-selecting an already-open tab) and whenever the project is
        // saved (a save appends a timeline entry through the writer). The saved
        // subscription is STRONG: this panel and the emitter share the workbench's
        // lifetime (a weak subscriber would be silently dropped at the first GC).
        // The store's history-changed subscription is STRONG for the same reason:
        // it is released in dispose() next to the saved subscription (the
        // singleton-tab cache holds one instance per workbench, so there is no
        // double registration while the tab is open).
        addComponentListener(new ComponentAdapter() {
            @Override
            public void componentShown(ComponentEvent e) {
                refresh();
            }
        });
        workbench.getProjectSavedEventEmitter().subscribe(this);
        store().getHistoryChangedEventEmitter().subscribe(this);

        add(toolBar, BorderLayout.NORTH);
        add(centerPanel, BorderLayout.CENTER);
        refresh();
    }

    /**
     * Releases the panel's strong subscriptions: the workbench's project-saved event
     * and the project store's history-changed event.
     * <p>
     * The tab pane calls this on the panel's content when the tab is closed
     * ({@code JIPipeDesktopTabPane.forceCloseTab}) and on window teardown
     * ({@code JIPipeDesktopProjectWorkbench.dispose} calls the tab pane's
     * {@code dispose()}). Without it, closing the timeline tab drops the cached panel
     * instance WITHOUT unsubscribing, and re-opening it builds a fresh panel that
     * re-subscribes - leaving every previously closed panel still strongly held by the
     * emitters, refreshing on every save forever (the #753 self-unsubscribe cure, applied
     * here via the tab pane's Disposable hook). Re-opening after a close is safe: the
     * old panel unsubscribed itself, so the new panel is the only live subscriber.
     */
    @Override
    public void dispose() {
        workbench.getProjectSavedEventEmitter().unsubscribe(this);
        store().getHistoryChangedEventEmitter().unsubscribe(this);
    }

    /**
     * The project was saved: the writer appended the save's own timeline entry (and
     * any queued pre-restore snapshot), so the list is stale.
     */
    @Override
    public void onProjectSaved(JIPipeDesktopProjectWorkbench.ProjectSavedEvent event) {
        refresh();
    }

    /**
     * The store's state changed while this panel is open: an append from a producer
     * this panel does not otherwise hear about (the agent snapshot operation, the
     * dock's persistent Snapshot button), an accepted pre-restore queue, or a clear.
     * The store fires on the thread of the mutation (a save-time append notifies on
     * the save-queue thread), so the refresh is marshaled onto the EDT.
     */
    @Override
    public void onHistoryChangedEvent(JIPipePersistentHistory.HistoryChangedEvent event) {
        SwingUtilities.invokeLater(this::refresh);
    }

    /**
     * The project's persistent history store.
     */
    private JIPipePersistentHistory store() {
        return workbench.getProject().getPersistentHistory();
    }

    /**
     * Rebuilds the panel for the current project state: the entry list (newest first,
     * with the queued pre-restore snapshot on top and marked), the empty state, or the
     * legacy-format notice.
     */
    public void refresh() {
        listModel.clear();
        JIPipePersistentHistory history = store();
        if (history.hasQueuedPreRestoreSnapshot()) {
            listModel.addElement(history.peekQueuedPreRestoreSnapshot());
        }
        List<JIPipePersistentHistoryEntry> entries = new ArrayList<>(history.getEntries());
        for (int i = entries.size() - 1; i >= 0; i--) {
            listModel.addElement(entries.get(i));
        }

        centerPanel.removeAll();
        if (isLegacyProject()) {
            // The timeline is hidden for legacy .jip projects (no persistent history
            // is recorded for them); the tab explains itself instead
            toolBar.setVisible(false);
            JLabel notice = new JLabel("The document history is available for projects saved in the JIPipe project crate format (.jipx).");
            notice.setBorder(BorderFactory.createEmptyBorder(16, 16, 16, 16));
            centerPanel.add(notice, BorderLayout.NORTH);
        } else {
            toolBar.setVisible(true);
            if (listModel.isEmpty()) {
                JLabel emptyState = new JLabel("The document history starts with the first save.");
                emptyState.setBorder(BorderFactory.createEmptyBorder(16, 16, 16, 16));
                centerPanel.add(emptyState, BorderLayout.NORTH);
            } else {
                centerPanel.add(new JScrollPane(entryList), BorderLayout.CENTER);
            }
        }
        centerPanel.revalidate();
        centerPanel.repaint();
        updateButtonStates();
    }

    /**
     * True if the project's save path is a legacy {@code .jip} file: the persistent
     * history is not recorded for it and the timeline is hidden.
     */
    private boolean isLegacyProject() {
        Path projectFile = workbench.getProject().getProjectFile();
        return projectFile != null && PathUtils.isJipPath(projectFile);
    }

    /**
     * True if the given entry is the queued pre-restore snapshot: it is not a timeline
     * entry yet and cannot be restored (it is the state as it is now).
     */
    private boolean isQueuedEntry(JIPipePersistentHistoryEntry entry) {
        return entry != null && entry == store().peekQueuedPreRestoreSnapshot();
    }

    private void updateButtonStates() {
        JIPipePersistentHistoryEntry selected = entryList.getSelectedValue();
        timeMachineButton.setEnabled(selected != null && !isQueuedEntry(selected));
    }

    private void openTimeMachine() {
        JIPipePersistentHistoryEntry selected = entryList.getSelectedValue();
        if (selected == null) {
            return;
        }
        if (isQueuedEntry(selected)) {
            sendStatus("The queued snapshot is the state as it is now. It is stored in the project file with the next save.");
            return;
        }
        JIPipeDesktopTimeMachineDialog.open(workbench, selected, this::refresh);
    }

    /**
     * The persisted producer of a manual snapshot (Design decision 9): prompts for a
     * label (default "Manual snapshot"), materializes the current state, and appends
     * it to the persistent history. The entry lands in the project file with the next
     * save (immediately for a saved .jipx project; with the first save for an unsaved
     * project).
     */
    private void createManualSnapshot() {
        Optional<String> label = JIPipeDesktopDialogs.inputText(this,
                "Manual snapshot",
                "Enter a label for the snapshot:",
                MANUAL_SNAPSHOT_LABEL);
        if (label.isEmpty()) {
            return;
        }
        try {
            // The flush commit point (spec: immediately before any manual snapshot):
            // open parameter bursts commit before the state is materialized, so the
            // snapshot and the session journal agree on the current state
            workbench.getProject().flushParameterHistory();
            JIPipeSnapshotContent content = JIPipePersistentSnapshots.materialize(workbench.getProject());
            JIPipePersistentHistoryEntry entry = store().append(label.get(), "Created via the Journal interface", content);
            boolean queued = workbench.getProject().getProjectFile() == null;
            sendStatus("Snapshot '" + entry.getLabel() + "' recorded in the document history"
                    + (queued ? ". It is stored in the project file with the next save." : "."));
        } catch (IOException e) {
            JIPipeDesktopDialogs.error(this, "Manual snapshot", "The snapshot could not be created.", e);
        }
        refresh();
    }

    private void clearHistory() {
        if (JIPipeDesktopDialogs.confirm(this,
                "Clear history",
                "Do you really want to clear the document history? The snapshots are removed from the project file with the next save.")) {
            store().clear();
            refresh();
        }
    }

    private void sendStatus(String text) {
        workbench.sendStatusBarText(text);
    }

    /**
     * The row renderer of the timeline: label, timestamp, and description, with the
     * queued pre-restore snapshot marked as such.
     */
    private class EntryCellRenderer extends JPanel implements ListCellRenderer<JIPipePersistentHistoryEntry> {

        private final JLabel iconLabel = new JLabel();
        private final JLabel titleLabel = new JLabel();
        private final JLabel descriptionLabel = new JLabel();

        private EntryCellRenderer() {
            setOpaque(true);
            setBorder(BorderFactory.createEmptyBorder(4, 4, 4, 4));
            setLayout(new GridBagLayout());

            add(iconLabel, new GridBagConstraints() {
                {
                    gridx = 0;
                    gridy = 0;
                    gridheight = 2;
                    insets = new Insets(0, 4, 0, 4);
                }
            });
            titleLabel.setFont(titleLabel.getFont().deriveFont(Font.BOLD));
            add(titleLabel, new GridBagConstraints() {
                {
                    gridx = 1;
                    gridy = 0;
                    anchor = WEST;
                    weightx = 1;
                }
            });
            descriptionLabel.setForeground(Color.GRAY);
            add(descriptionLabel, new GridBagConstraints() {
                {
                    gridx = 1;
                    gridy = 1;
                    anchor = WEST;
                    weightx = 1;
                }
            });
        }

        @Override
        public Component getListCellRendererComponent(JList<? extends JIPipePersistentHistoryEntry> list, JIPipePersistentHistoryEntry entry, int index, boolean isSelected, boolean cellHasFocus) {
            setFont(list.getFont());
            titleLabel.setFont(getFont().deriveFont(Font.BOLD));
            descriptionLabel.setFont(getFont());
            Color background = isSelected ? list.getSelectionBackground() : list.getBackground();
            Color foreground = isSelected ? list.getSelectionForeground() : list.getForeground();
            setBackground(background);
            titleLabel.setForeground(foreground);
            descriptionLabel.setForeground(isSelected ? foreground : Color.GRAY);

            if (entry == null) {
                iconLabel.setIcon(null);
                titleLabel.setText("");
                descriptionLabel.setText("");
                setToolTipText(null);
                return this;
            }

            boolean queued = isQueuedEntry(entry);
            iconLabel.setIcon(JIPipe.RESOURCES.getIcon16(queued ? "actions/clock.png" : "actions/filesave.png"));
            String label = entry.getLabel() != null && !entry.getLabel().isEmpty() ? entry.getLabel() : "Unnamed snapshot";
            titleLabel.setText(label + "  " + StringUtils.formatDateTime(entry.getTimestamp()));
            String description = entry.getDescription() != null ? entry.getDescription() : "";
            if (queued) {
                descriptionLabel.setText("queued: stored in the project file with the next save"
                        + (description.isEmpty() ? "" : " - " + description));
                setToolTipText("This snapshot was taken before a restore into the live project. It is stored in the project file with the next save.");
            } else if (!description.isEmpty()) {
                descriptionLabel.setText(description);
                setToolTipText(null);
            } else {
                descriptionLabel.setText("");
                setToolTipText(null);
            }
            return this;
        }
    }
}
