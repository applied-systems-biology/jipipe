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
import org.hkijena.jipipe.api.history.JIPipeHistoryJournal;
import org.hkijena.jipipe.api.history.JIPipeHistoryJournalSnapshot;
import org.hkijena.jipipe.desktop.commons.dialogs.JIPipeDesktopDialogs;

import javax.swing.*;
import java.awt.*;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Supplier;

public class JIPipeDesktopHistoryJournalUI extends JPanel implements JIPipeHistoryJournal.HistoryChangedEventListener {
    private final JIPipeHistoryJournal historyJournal;
    private final Supplier<UUID> contextSupplier;
    private final Consumer<String> statusFeedback;
    private JList<JIPipeHistoryJournalSnapshot> snapshotJList;

    /**
     * Creates a history dock that acts on the editing context provided by the supplier.
     * All undo, redo, go-to, and snapshot actions are scoped to that context: the dock
     * does not silently change the state of other editing contexts.
     *
     * @param historyJournal  the journal
     * @param contextSupplier provides the editing context (a compartment UUID or a sentinel context such as
     *                        {@link org.hkijena.jipipe.api.history.JIPipeProjectHistoryJournal#COMPARTMENTS_CONTEXT});
     *                        a null context is passed to the journal as-is, which fails closed
     * @param statusFeedback  receives human-readable outcome messages for refused actions; may be null to
     *                        discard them
     */
    public JIPipeDesktopHistoryJournalUI(JIPipeHistoryJournal historyJournal, Supplier<UUID> contextSupplier, Consumer<String> statusFeedback) {
        this.historyJournal = historyJournal;
        this.contextSupplier = contextSupplier;
        this.statusFeedback = statusFeedback;
        initialize();
        reloadList();
        historyJournal.getHistoryChangedEventEmitter().subscribeWeak(this);
    }

    private void initialize() {
        setLayout(new BorderLayout());
        snapshotJList = new JList<>();
        snapshotJList.setCellRenderer(new JIPipeDesktopHistorySnapshotListCellRenderer());
        add(new JScrollPane(snapshotJList), BorderLayout.CENTER);

        JToolBar toolBar = new JToolBar();
        toolBar.setFloatable(false);

        JButton undoButton = new JButton("Undo", JIPipe.RESOURCES.getIcon16("actions/edit-undo.png"));
        undoButton.addActionListener(e -> journalAction("Undo", getHistoryJournal().undo(contextSupplier.get())));
        toolBar.add(undoButton);

        JButton redoButton = new JButton("Redo", JIPipe.RESOURCES.getIcon16("actions/edit-redo.png"));
        redoButton.addActionListener(e -> journalAction("Redo", getHistoryJournal().redo(contextSupplier.get())));
        toolBar.add(redoButton);

        JButton selectButton = new JButton("Go to", JIPipe.RESOURCES.getIcon16("actions/go-jump.png"));
        selectButton.addActionListener(e -> {
            JIPipeHistoryJournalSnapshot snapshot = snapshotJList.getSelectedValue();
            if (snapshot != null && !(snapshot instanceof JIPipeDesktopCurrentStateSnapshot)) {
                journalAction("Go to", getHistoryJournal().goToSnapshot(snapshot, contextSupplier.get()));
            }
        });
        toolBar.add(selectButton);

        toolBar.add(Box.createHorizontalGlue());

        JButton clearButton = new JButton("Clear", JIPipe.RESOURCES.getIcon16("actions/clear-brush.png"));
        clearButton.addActionListener(e -> clearSnapshots());
        toolBar.add(clearButton);

        JButton createSnapshotButton = new JButton("Snapshot", JIPipe.RESOURCES.getIcon16("actions/filesave.png"));
        createSnapshotButton.addActionListener(e -> createSnapshot());
        toolBar.add(createSnapshotButton);

        add(toolBar, BorderLayout.NORTH);
    }

    private void clearSnapshots() {
        if (JIPipeDesktopDialogs.confirm(this,
                "Clear journal",
                "Do you really want to clear the journal?")) {
            getHistoryJournal().clear();
        }
    }

    private void createSnapshot() {
        historyJournal.snapshot("Manual snapshot", "Created via the Journal interface", contextSupplier.get(), JIPipe.RESOURCES.getIcon16("actions/filesave.png"));
    }

    /**
     * Reports the outcome of a journal action through the status feedback: refusals carry the
     * journal's reason, so a dock action never fails silently.
     *
     * @param action    the display name of the action ("Undo", "Redo", "Go to")
     * @param succeeded whether the journal accepted the action
     */
    private void journalAction(String action, boolean succeeded) {
        if (succeeded) {
            return;
        }
        if (statusFeedback == null) {
            return;
        }
        String reason = historyJournal.getRefusalReason();
        statusFeedback.accept(reason != null ? action + " refused: " + reason : action + " unsuccessful");
    }

    public void reloadList() {
        DefaultListModel<JIPipeHistoryJournalSnapshot> model = new DefaultListModel<>();
        JIPipeHistoryJournalSnapshot currentSnapshot = historyJournal.getCurrentSnapshot();
        for (JIPipeHistoryJournalSnapshot snapshot : historyJournal.getSnapshots()) {
            model.add(0, snapshot);
        }
        if (currentSnapshot == null) {
            currentSnapshot = new JIPipeDesktopCurrentStateSnapshot();
            model.add(0, currentSnapshot);
        }
        snapshotJList.setModel(model);
        snapshotJList.setSelectedValue(currentSnapshot, true);
    }

    public JIPipeHistoryJournal getHistoryJournal() {
        return historyJournal;
    }

    @Override
    public void onHistoryChangedEvent(JIPipeHistoryJournal.HistoryChangedEvent event) {
        reloadList();
    }
}
