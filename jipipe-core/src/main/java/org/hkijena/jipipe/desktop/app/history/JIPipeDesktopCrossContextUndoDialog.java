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

import org.hkijena.jipipe.api.history.JIPipeHistoryEntry;
import org.hkijena.jipipe.api.history.JIPipeHistoryJournal;
import org.hkijena.jipipe.api.history.JIPipeProjectHistoryJournal;
import org.hkijena.jipipe.api.history.diff.JIPipeDeltaSummaries;
import org.hkijena.jipipe.api.history.diff.JIPipeGraphDiffer;
import org.hkijena.jipipe.api.history.diff.JIPipeProjectDelta;
import org.hkijena.jipipe.api.history.diff.JIPipeProjectState;
import org.hkijena.jipipe.api.project.JIPipeProject;
import org.hkijena.jipipe.desktop.commons.dialogs.Button;
import org.hkijena.jipipe.desktop.commons.dialogs.JIPipeDesktopDialogs;

import javax.swing.*;
import java.awt.*;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

/**
 * The cross-context warning dialog of the history integration: an undo, redo, or restore
 * whose entry belongs to several editing contexts is confirmed here before the journal
 * call happens. The default content is a plain warning that names the other affected
 * contexts; the Preview control expands the per-context summary groups (rendered through
 * {@link JIPipeDeltaSummaries#summarizeByContext}). OK proceeds (the journal call runs as
 * before, its semantics are unchanged), Cancel aborts.
 * <p>
 * The gate helpers ({@link #confirmUndoRedo}, {@link #confirmRestore}) are the single
 * entry points for the history dock and the graph editor's undo/redo actions. Both are
 * no-ops (returning {@code true}) when the journal is not the project journal (a dedicated
 * journal has a single context and can never cross), when there is nothing to act on, or
 * when the affected contexts do not exceed the acting one.
 */
public final class JIPipeDesktopCrossContextUndoDialog {

    /**
     * The fixed dialog size: a sensible app-dialog size with scroll panes for overflow
     * (both content states scroll; the dialog never derives its size from the content).
     */
    private static final Dimension DIALOG_SIZE = new Dimension(640, 400);

    private static final String UNDO_WARNING = "The next undo reverts a change that also belongs to other editing "
            + "contexts: it is reverted in every context at once.";
    private static final String REDO_WARNING = "The next redo re-applies a change that also belongs to other editing "
            + "contexts: it is re-applied in every context at once.";
    private static final String RESTORE_WARNING = "This restore applies changes that also belong to other editing "
            + "contexts.";

    private JIPipeDesktopCrossContextUndoDialog() {
    }

    /**
     * The warning gate of an undo or redo: flushes the open parameter bursts first (the
     * journal's own undo/redo flushes again afterwards, which is then a no-op), peeks the
     * entry the journal call would take, and shows the dialog when its member contexts
     * exceed the acting one.
     * <p>
     * Known limitation (documented, accepted): the peek and the journal call are two
     * separate steps, and the modal dialog pumps the EDT in between, so an agent dispatch
     * that lands while the dialog is open can record a new entry on top of the stack. The
     * journal call then acts on THAT entry, not the one the dialog described. This is
     * accepted instead of a re-peek after OK: the journal call itself stays semantically
     * valid (it validates and applies the newest entry's delta as always), and a restore
     * re-validates its chain before applying it, so a stale description never leads to a
     * corrupt apply, only to an undo/redo of the newest entry rather than the warned one.
     *
     * @param parent the parent component of the dialog
     * @param journal the journal the action acts on
     * @param context the acting editing context
     * @param undo    true for an undo, false for a redo
     * @return true when the action may proceed (the caller dispatches the journal call)
     */
    public static boolean confirmUndoRedo(Component parent, JIPipeHistoryJournal journal, UUID context, boolean undo) {
        if (!(journal instanceof JIPipeProjectHistoryJournal projectJournal)) {
            // A dedicated journal has one context: its undo and redo can never cross
            return true;
        }
        JIPipeProject project = projectJournal.getProject();
        // The commit point BEFORE the peek: flushing an open parameter burst can record a
        // new entry on top of the stack, and the warned entry must be the entry that is
        // actually undone or redone (the journal's own flush hook is a no-op afterwards)
        project.flushParameterHistory();
        JIPipeHistoryEntry entry = undo ? projectJournal.getNextUndoEntry(context)
                : projectJournal.getNextRedoEntry(context);
        if (entry == null) {
            // Nothing to act on: the journal call reports its refusal on the status bar
            return true;
        }
        Set<UUID> otherContexts = affectedOthers(entry.getMemberContexts(), context);
        if (otherContexts.isEmpty()) {
            return true;
        }
        return showDialog(parent,
                undo ? "Undo" : "Redo",
                undo ? UNDO_WARNING : REDO_WARNING,
                project,
                context,
                otherContexts,
                effectDelta(project, entry, undo));
    }

    /**
     * The warning gate of a restore: shows the dialog when the preview's affected contexts
     * exceed the acting one. The preview must be applicable ({@link
     * JIPipeProjectHistoryJournal.JIPipeRestorePreview#getRefusalReason()} null); a refused
     * preview is reported by the caller, which holds the reason.
     *
     * @param parent        the parent component of the dialog
     * @param journal       the journal the action acts on
     * @param actingContext the acting editing context
     * @param preview       the applicable restore preview (the forward restore effect)
     * @return true when the action may proceed (the caller dispatches the journal call)
     */
    public static boolean confirmRestore(Component parent, JIPipeHistoryJournal journal, UUID actingContext,
                                         JIPipeProjectHistoryJournal.JIPipeRestorePreview preview) {
        if (preview.getRefusalReason() != null) {
            // Defensive: a refused preview never reaches the dialog
            return false;
        }
        if (!(journal instanceof JIPipeProjectHistoryJournal projectJournal)) {
            return true;
        }
        Set<UUID> affected = preview.getAffectedContexts();
        Set<UUID> otherContexts = affectedOthers(affected != null ? affected : Collections.emptySet(), actingContext);
        if (otherContexts.isEmpty()) {
            return true;
        }
        return showDialog(parent, "Restore", RESTORE_WARNING, projectJournal.getProject(), actingContext,
                otherContexts, preview.getDelta());
    }

    /**
     * The contexts of a member set that exceed the acting one: the member contexts minus the
     * acting context. An empty result means the action stays inside the acting context and no
     * dialog is needed.
     *
     * @param memberContexts the member contexts of the entry (or of the restore preview)
     * @param actingContext  the acting editing context
     * @return the other affected contexts, in the member set's order
     */
    static Set<UUID> affectedOthers(Set<UUID> memberContexts, UUID actingContext) {
        Set<UUID> others = new LinkedHashSet<>(memberContexts);
        others.remove(actingContext);
        return others;
    }

    /**
     * The delta the journal call would apply to the live state: the recorded change for a
     * redo (the forward delta re-applied) and its inverse for an undo, or null when the
     * summary is unavailable (the change no longer matches the live state, so the journal
     * call itself will refuse and report the reason). The inverse is the answer to "what
     * will the undo change": it is computed like the journal computes it (validate the
     * recorded change against a fresh capture of the live state, then fold the inverse).
     *
     * @param project the project (the live state is captured from it)
     * @param entry   the entry to act on
     * @param undo    true for an undo, false for a redo
     * @return the delta the journal call applies, or null when the summary is unavailable
     */
    static JIPipeProjectDelta effectDelta(JIPipeProject project, JIPipeHistoryEntry entry, boolean undo) {
        JIPipeProjectDelta delta = entry.getDelta();
        if (delta == null) {
            return null;
        }
        boolean forward = !undo;
        JIPipeProjectState liveState = JIPipeProjectState.capture(project);
        if (JIPipeGraphDiffer.validate(liveState, delta, forward) != null) {
            return null;
        }
        if (!undo) {
            return delta;
        }
        JIPipeProjectState beforeState = JIPipeGraphDiffer.fold(liveState, delta, false);
        return JIPipeGraphDiffer.diff(liveState, beforeState);
    }

    /**
     * Shows the dialog. The collapsed content names the other affected contexts; the Preview
     * toggle swaps in the per-context summary groups.
     *
     * @param parent         the parent component
     * @param actionName     the display name of the action ("Undo", "Redo", "Restore")
     * @param warning        the plain warning text
     * @param project        the project the context names come from
     * @param actingContext  the acting editing context
     * @param otherContexts  the other affected contexts
     * @param effect         the delta the action applies (may be null: the summary is then unavailable)
     * @return true when the user chose OK
     */
    private static boolean showDialog(Component parent, String actionName, String warning, JIPipeProject project,
                                      UUID actingContext, Set<UUID> otherContexts, JIPipeProjectDelta effect) {
        // Collapsed state: the other contexts by name
        JPanel contextPanel = new JPanel(new BorderLayout(0, 4));
        contextPanel.add(new JLabel("Other affected editing contexts:"), BorderLayout.NORTH);
        DefaultListModel<String> contextListModel = new DefaultListModel<>();
        for (UUID other : otherContexts) {
            contextListModel.addElement(JIPipeDesktopHistoryNames.contextDisplayName(project, other));
        }
        contextPanel.add(new JScrollPane(new JList<>(contextListModel)), BorderLayout.CENTER);

        // Expanded state: the per-context summary groups. Built LAZILY on the first
        // Preview toggle (and cached): the full summary component is only worth
        // building when the user actually expands it, and it is built off the
        // dialog-open path, so a dialog dismissed on the plain warning alone never
        // pays for it.
        AtomicReference<JScrollPane> summaryCache = new AtomicReference<>();

        JPanel swapPanel = new JPanel(new BorderLayout());
        swapPanel.add(contextPanel, BorderLayout.CENTER);

        JToggleButton previewToggle = new JToggleButton("Preview changes");
        previewToggle.setToolTipText("Shows what the " + actionName.toLowerCase(Locale.ROOT)
                + " changes in each editing context");
        previewToggle.addActionListener(e -> {
            if (previewToggle.isSelected()) {
                summaryCache.updateAndGet(cache -> cache != null ? cache
                        : buildSummaryComponent(project, effect, actingContext, otherContexts));
                swapPanel.removeAll();
                swapPanel.add(summaryCache.get(), BorderLayout.CENTER);
            } else {
                swapPanel.removeAll();
                swapPanel.add(contextPanel, BorderLayout.CENTER);
            }
            swapPanel.revalidate();
            swapPanel.repaint();
        });

        JPanel content = new JPanel(new BorderLayout(0, 8));
        content.add(swapPanel, BorderLayout.CENTER);
        content.add(previewToggle, BorderLayout.SOUTH);

        Button okButton = Button.OK.asDefault();
        Optional<Button> result = JIPipeDesktopDialogs.builder(parent, actionName + " in several editing contexts")
                .message(warning)
                .content(content)
                .buttons(okButton)
                .size(DIALOG_SIZE.width, DIALOG_SIZE.height)
                .show();
        // Identity comparison: the dialog preserves the caller's button instance
        return result.orElse(null) == okButton;
    }

    /**
     * The preview area: one group per context (the acting context first, then the warned
     * ones in the order they were listed), each headed by the context name and listing the
     * summary lines of the changes it touches, followed by the lines that touch no
     * resolvable compartment context (they appear in no {@code summarizeByContext} group).
     */
    private static JScrollPane buildSummaryComponent(JIPipeProject project, JIPipeProjectDelta effect,
                                                     UUID actingContext, Set<UUID> otherContexts) {
        JPanel panel = new JPanel();
        panel.setLayout(new BoxLayout(panel, BoxLayout.Y_AXIS));
        panel.setBorder(BorderFactory.createEmptyBorder(0, 4, 0, 4));
        if (effect == null || effect.isEmpty()) {
            panel.add(mutedLabel("The change summary is not available."));
        } else {
            JIPipeDeltaSummaries.NameResolver resolver = JIPipeDesktopHistoryNames.buildNameResolver(project);
            List<String> allLines = JIPipeDeltaSummaries.summarize(effect, resolver);
            Map<UUID, List<String>> groups = JIPipeDeltaSummaries.summarizeByContext(effect, resolver);

            List<UUID> order = new ArrayList<>();
            order.add(actingContext);
            order.addAll(otherContexts);
            for (UUID context : order) {
                List<String> lines = groups.get(context);
                if (lines == null) {
                    continue;
                }
                panel.add(groupHeader(context.equals(actingContext)
                        ? "This editing context"
                        : JIPipeDesktopHistoryNames.contextDisplayName(project, context)));
                for (String line : lines) {
                    panel.add(mutedLabel(line));
                }
            }
            // The "Other changes" pass: lines that touch no resolvable compartment
            // context appear in no summarizeByContext group. Compared by per-string
            // OCCURRENCE COUNTS (all lines versus the grouped union): a line is
            // ungrouped only when it occurs more often in allLines than in the union,
            // so an ungrouped occurrence next to an identical grouped line is not
            // swallowed (set membership would drop it). The ungrouped lines are emitted
            // at their positions in allLines (the delta's change order).
            Map<String, Integer> ungroupedCounts = new HashMap<>();
            for (String line : allLines) {
                ungroupedCounts.merge(line, 1, Integer::sum);
            }
            for (List<String> lines : groups.values()) {
                for (String line : lines) {
                    // A line's remaining ungrouped count is its allLines occurrences
                    // minus the number of groups it appears in; a line touching 2+
                    // contexts (one line, several groups) ends at 0 or below, and
                    // grouped lines are skipped below either way.
                    ungroupedCounts.computeIfPresent(line, (k, v) -> v - 1);
                }
            }
            Map<String, Integer> emittedUngrouped = new HashMap<>();
            boolean ungroupedHeader = false;
            for (String line : allLines) {
                int ungroupedTotal = ungroupedCounts.getOrDefault(line, 0);
                int alreadyEmitted = emittedUngrouped.getOrDefault(line, 0);
                if (alreadyEmitted >= ungroupedTotal) {
                    continue;
                }
                emittedUngrouped.put(line, alreadyEmitted + 1);
                if (!ungroupedHeader) {
                    panel.add(groupHeader("Other changes"));
                    ungroupedHeader = true;
                }
                panel.add(mutedLabel(line));
            }
            if (panel.getComponentCount() == 0) {
                panel.add(mutedLabel("The change summary is not available."));
            }
        }
        JScrollPane scrollPane = new JScrollPane(panel);
        scrollPane.setBorder(null);
        return scrollPane;
    }

    /**
     * A bold group header.
     */
    private static JLabel groupHeader(String text) {
        JLabel label = new JLabel(text);
        label.setFont(label.getFont().deriveFont(Font.BOLD));
        label.setAlignmentX(Component.LEFT_ALIGNMENT);
        label.setBorder(BorderFactory.createEmptyBorder(8, 0, 2, 0));
        return label;
    }

    /**
     * A muted summary line.
     */
    private static JLabel mutedLabel(String text) {
        JLabel label = new JLabel(text);
        label.setForeground(Color.GRAY);
        label.setAlignmentX(Component.LEFT_ALIGNMENT);
        return label;
    }
}
