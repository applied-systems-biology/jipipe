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
import org.hkijena.jipipe.api.history.JIPipeHistoryEntry;
import org.hkijena.jipipe.api.history.JIPipeHistoryJournal;
import org.hkijena.jipipe.api.history.JIPipeHistoryJournalSnapshot;
import org.hkijena.jipipe.api.history.JIPipeProjectHistoryJournal;
import org.hkijena.jipipe.api.history.diff.JIPipeDeltaSummaries;
import org.hkijena.jipipe.desktop.commons.dialogs.JIPipeDesktopDialogs;

import javax.swing.*;
import java.awt.*;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Supplier;

public class JIPipeDesktopHistoryJournalUI extends JPanel implements JIPipeHistoryJournal.HistoryChangedEventListener {

    private static final String SCOPE_THIS_TAB = "This tab";
    private static final String SCOPE_ALL_CONTEXTS = "All contexts";
    private static final int SCOPE_THIS_TAB_INDEX = 0;

    private final JIPipeHistoryJournal historyJournal;
    private final Supplier<UUID> contextSupplier;
    private final Consumer<String> statusFeedback;
    /**
     * The delta summary lines of the closed entries, keyed by the session-stable entry id.
     * Pruned to the journal's current entries on every reload (an entry's delta never
     * changes after it closed).
     */
    private final Map<String, List<String>> summaryCache = new HashMap<>();
    private JList<JIPipeHistoryJournalSnapshot> snapshotJList;
    private JComboBox<String> scopeSelector;

    /**
     * Creates a history dock that acts on the editing context provided by the supplier.
     * All undo, redo, restore, and snapshot actions are scoped to that context: the dock
     * does not silently change the state of other editing contexts. An action whose entry
     * belongs to several editing contexts is confirmed in the cross-context warning dialog
     * before it runs; a refusal is reported through the status feedback.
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
        snapshotJList.setCellRenderer(new JIPipeDesktopHistorySnapshotListCellRenderer(this::summaryLinesOf));
        add(new JScrollPane(snapshotJList), BorderLayout.CENTER);

        JToolBar toolBar = new JToolBar();
        toolBar.setFloatable(false);

        JButton undoButton = new JButton("Undo", JIPipe.RESOURCES.getIcon16("actions/edit-undo.png"));
        undoButton.addActionListener(e -> undoAction());
        toolBar.add(undoButton);

        JButton redoButton = new JButton("Redo", JIPipe.RESOURCES.getIcon16("actions/edit-redo.png"));
        redoButton.addActionListener(e -> redoAction());
        toolBar.add(redoButton);

        JButton restoreButton = new JButton("Restore", JIPipe.RESOURCES.getIcon16("actions/go-jump.png"));
        restoreButton.addActionListener(e -> restoreAction());
        toolBar.add(restoreButton);

        toolBar.add(Box.createHorizontalGlue());

        JButton createSnapshotButton = new JButton("Snapshot", JIPipe.RESOURCES.getIcon16("actions/filesave.png"));
        createSnapshotButton.addActionListener(e -> createSnapshot());
        toolBar.add(createSnapshotButton);

        JButton clearButton = new JButton("Clear", JIPipe.RESOURCES.getIcon16("actions/clear-brush.png"));
        clearButton.addActionListener(e -> clearSnapshots());
        toolBar.add(clearButton);

        if (historyJournal instanceof JIPipeProjectHistoryJournal) {
            // The scope selector needs the per-context stacks of the project journal. A
            // dedicated journal (a project-less graph editor) has one context, so every
            // entry is "this tab" and the selector is omitted.
            scopeSelector = new JComboBox<>(new String[]{SCOPE_THIS_TAB, SCOPE_ALL_CONTEXTS});
            scopeSelector.setToolTipText("Choose whether the list shows the entries of this tab's editing context only, or every entry of the journal");
            scopeSelector.addActionListener(e -> reloadList());
            JPanel header = new JPanel(new BorderLayout(0, 4));
            header.add(toolBar, BorderLayout.NORTH);
            header.add(scopeSelector, BorderLayout.CENTER);
            add(header, BorderLayout.NORTH);
        } else {
            add(toolBar, BorderLayout.NORTH);
        }
    }

    private void undoAction() {
        UUID context = contextSupplier.get();
        if (!JIPipeDesktopCrossContextUndoDialog.confirmUndoRedo(this, historyJournal, context, true)) {
            return;
        }
        journalAction("Undo", historyJournal.undo(context));
    }

    private void redoAction() {
        UUID context = contextSupplier.get();
        if (!JIPipeDesktopCrossContextUndoDialog.confirmUndoRedo(this, historyJournal, context, false)) {
            return;
        }
        journalAction("Redo", historyJournal.redo(context));
    }

    private void restoreAction() {
        JIPipeHistoryJournalSnapshot selected = snapshotJList.getSelectedValue();
        if (selected == null || selected instanceof JIPipeDesktopCurrentStateSnapshot) {
            return;
        }
        UUID context = contextSupplier.get();
        if (historyJournal instanceof JIPipeProjectHistoryJournal projectJournal) {
            // Flush open parameter bursts BEFORE the preview: the restore walks the
            // context's stacks, and the preview must reason about the same entries the
            // real restore (which flushes at its top) walks
            projectJournal.getProject().flushParameterHistory();
            JIPipeProjectHistoryJournal.JIPipeRestorePreview preview = projectJournal.previewRestore(selected, context);
            if (preview.getRefusalReason() != null) {
                reportFailure("Restore", preview.getRefusalReason());
                return;
            }
            if (!JIPipeDesktopCrossContextUndoDialog.confirmRestore(this, historyJournal, context, preview)) {
                return;
            }
        }
        journalAction("Restore", historyJournal.goToSnapshot(selected, context));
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
     * @param action    the display name of the action ("Undo", "Redo", "Restore")
     * @param succeeded whether the journal accepted the action
     */
    private void journalAction(String action, boolean succeeded) {
        if (succeeded) {
            return;
        }
        reportFailure(action, historyJournal.getRefusalReason());
    }

    private void reportFailure(String action, String reason) {
        if (statusFeedback == null) {
            return;
        }
        statusFeedback.accept(reason != null ? action + " refused: " + reason : action + " unsuccessful");
    }

    public void reloadList() {
        pruneSummaryCache();
        DefaultListModel<JIPipeHistoryJournalSnapshot> model = new DefaultListModel<>();
        JIPipeHistoryJournalSnapshot currentSnapshot = historyJournal.getCurrentSnapshot();
        boolean filterToContext = scopeSelector != null && scopeSelector.getSelectedIndex() == SCOPE_THIS_TAB_INDEX;
        UUID context = contextSupplier.get();
        for (JIPipeHistoryJournalSnapshot snapshot : historyJournal.getSnapshots()) {
            if (filterToContext && !belongsToContext(snapshot, context)) {
                continue;
            }
            model.add(0, snapshot);
        }
        if (currentSnapshot == null) {
            currentSnapshot = new JIPipeDesktopCurrentStateSnapshot();
            model.add(0, currentSnapshot);
        }
        snapshotJList.setModel(model);
        snapshotJList.setSelectedValue(currentSnapshot, true);
    }

    /**
     * Whether the entry belongs to the acting editing context ("This tab" scope): a closed
     * entry belongs to every context in its member set, and a pending entry (whose member
     * contexts are assigned at close) belongs to the context that opened it, its primary
     * context. The current-state marker always belongs.
     */
    private boolean belongsToContext(JIPipeHistoryJournalSnapshot snapshot, UUID context) {
        if (snapshot instanceof JIPipeHistoryEntry entry) {
            if (entry.isPending()) {
                return context != null && context.equals(entry.getCompartment());
            }
            return entry.getMemberContexts().contains(context);
        }
        return true;
    }

    /**
     * The delta summary lines of an entry for the row renderer: computed once per closed
     * entry and cached (an entry's delta never changes after it closed). Pending entries
     * and entries without a delta render no summary.
     */
    private List<String> summaryLinesOf(JIPipeHistoryJournalSnapshot snapshot) {
        if (!(snapshot instanceof JIPipeHistoryEntry entry) || entry.isPending() || entry.getDelta() == null) {
            return List.of();
        }
        String id = entry.getId();
        List<String> cached = summaryCache.get(id);
        if (cached != null) {
            return cached;
        }
        List<String> lines = JIPipeDeltaSummaries.summarize(entry.getDelta(), buildNameResolver());
        summaryCache.put(id, lines);
        return lines;
    }

    private void pruneSummaryCache() {
        Set<String> liveEntryIds = new HashSet<>();
        for (JIPipeHistoryJournalSnapshot snapshot : historyJournal.getSnapshots()) {
            if (snapshot instanceof JIPipeHistoryEntry entry) {
                liveEntryIds.add(entry.getId());
            }
        }
        summaryCache.keySet().retainAll(liveEntryIds);
    }

    private JIPipeDeltaSummaries.NameResolver buildNameResolver() {
        return JIPipeDesktopHistoryNames.buildNameResolver(historyJournal instanceof JIPipeProjectHistoryJournal projectJournal
                ? projectJournal.getProject()
                : null);
    }

    public JIPipeHistoryJournal getHistoryJournal() {
        return historyJournal;
    }

    @Override
    public void onHistoryChangedEvent(JIPipeHistoryJournal.HistoryChangedEvent event) {
        reloadList();
    }
}
