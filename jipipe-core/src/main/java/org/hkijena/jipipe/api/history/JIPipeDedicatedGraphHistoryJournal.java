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

package org.hkijena.jipipe.api.history;

import org.hkijena.jipipe.api.history.diff.JIPipeGraphDelta;
import org.hkijena.jipipe.api.history.diff.JIPipeGraphDiffer;
import org.hkijena.jipipe.api.history.diff.JIPipeGraphState;
import org.hkijena.jipipe.api.history.diff.JIPipeProjectDelta;
import org.hkijena.jipipe.api.nodes.JIPipeGraph;
import org.hkijena.jipipe.api.nodes.JIPipeGraphNode;
import org.hkijena.jipipe.plugins.settings.application.JIPipeHistoryJournalApplicationSettings;

import javax.swing.*;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * The state-diff history journal for a STANDALONE {@link JIPipeGraph} (a graph without a
 * project, for example the editor of a compartment's inner pipeline or a rendered pipeline).
 * It reuses the exact same engine as {@link JIPipeProjectHistoryJournal} -
 * {@link JIPipeGraphState}, {@link JIPipeGraphDelta}, {@link JIPipeGraphDiffer}, and
 * {@link JIPipeHistoryEntry} - with ONE difference: there is no project and no compartments,
 * so the journal keeps a single pseudo-stack of unattributed entries (null context) instead
 * of per-context stacks.
 * <p>
 * A {@code snapshot} call opens a pending entry that captures the graph's before-state
 * synchronously, and the NEXT journal interaction (another snapshot, an undo, a redo, a
 * go-to, or a clear) closes it by capturing the after-state and diffing. A closed delta that
 * is empty discards the entry entirely (no-op mutations write nothing), a non-empty one is
 * appended to the pseudo-stack's undo side with per-stack retention. Steady-state memory is
 * deltas only: the before- and after-states are dropped when the entry closes (the retained
 * node instances attached to removed-node changes are the one memory-only exception, exactly
 * like in the project journal).
 * <p>
 * Undo and redo take the NEWEST entry of the pseudo-stack's undo or redo side, validate the
 * entry's delta (the inverse for undo, the forward one for redo) against a fresh capture of
 * the live graph, apply it with {@link JIPipeGraphDiffer#applyToGraph} (the single-graph
 * apply: no project-level compartment maintenance), and move the entry between the two sides
 * of the pseudo-stack. Validation reuses the project journal's machinery: the single-graph
 * deltas are lifted to the project level with an empty compartment graph
 * ({@link JIPipeGraphDiffer#validate(JIPipeGraphState, JIPipeGraphDelta, boolean)} and its
 * chain variant), so there is exactly one validation engine. The go-to takes the
 * unattributed legacy path of the project journal (its {@code legacyGoTo}): the chain of
 * deltas from the current state to the target's state is validated and applied as ONE bulk
 * operation and the walked entries flip sides of the pseudo-stack, appended top-first (the
 * oldest of them, the target, becomes the next undo/redo). No restore entry is recorded on
 * this path, and no jump-time captures exist (the wave-A "Before undo" synthetic entry and
 * full-graph snapshots are gone).
 * <p>
 * The {@code compartment} arguments of the public methods stay ACCEPTED BUT IGNORED: the
 * standalone-graph editor passes a compartment context (for example the owning compartment's
 * UUID), which does not apply to a project-less graph, and the journal's entries are
 * unattributed by construction (their {@code getCompartment()} is always null).
 * <p>
 * <b>Project-less contract.</b> This journal is valid for a STANDALONE graph (a graph whose
 * {@code getProject()} is null): every node's serialized {@code jipipe:graph-compartment}
 * field is empty, so the lifted validation (empty compartment graph) never over-refuses. If
 * it is constructed on a graph that BELONGS TO A PROJECT (for example the render command's
 * canvas), the lifted validation over-refuses (a fail-safe refusal): a project node inside a
 * compartment serializes a non-empty {@code jipipe:graph-compartment}, which the structural
 * check rejects against the journal's empty lifted compartment graph. The live construction
 * sites are the pipeline editor's no-project fallback and the render path (which exposes no
 * undo), so the over-refusal is never reachable in practice; a project-backed graph should
 * use {@link JIPipeProjectHistoryJournal} instead.
 */
public class JIPipeDedicatedGraphHistoryJournal implements JIPipeHistoryJournal {

    private final JIPipeHistoryJournalApplicationSettings settings;
    private final JIPipeGraph graph;
    private final HistoryChangedEventEmitter historyChangedEventEmitter = new HistoryChangedEventEmitter();
    private final List<JIPipeHistoryEntry> entries = new ArrayList<>();
    private final List<JIPipeHistoryEntry> undoStack = new ArrayList<>();
    private final List<JIPipeHistoryEntry> redoStack = new ArrayList<>();
    private JIPipeHistoryEntry pendingEntry;
    private JIPipeGraphState pendingBeforeState;
    private Map<UUID, JIPipeGraphNode> pendingNodeInstances;
    private boolean applying = false;
    private String refusalReason;
    private JIPipeHistoryJournalSnapshot currentSnapshot;

    public JIPipeDedicatedGraphHistoryJournal(JIPipeGraph graph) {
        this.graph = graph;
        this.settings = JIPipeHistoryJournalApplicationSettings.getInstance();
    }

    /**
     * The graph this journal tracks.
     *
     * @return the graph
     */
    public JIPipeGraph getGraph() {
        return graph;
    }

    /**
     * Opens a new pending entry: closes any open entry first (the after-state capture and
     * the delta of the previous entry), then creates the new entry (unattributed: the
     * dedicated journal's entries have no context) and captures the before-state
     * synchronously on the calling thread. The {@code compartment} argument is accepted but
     * ignored (see the class Javadoc). If {@code maxEntries == 0}, the pending entry is
     * closed and discarded WITHOUT computing a delta, and no new entry is opened. While the
     * journal itself applies deltas, the call is ignored entirely (echo suppression): the
     * apply fires the same graph events that user mutations fire, and the listeners that
     * snapshot on those events must not record the journal's own work.
     *
     * @param name        the name of the entry
     * @param description the description of the entry
     * @param compartment accepted but ignored: the dedicated journal's entries are unattributed
     * @param icon        an icon. can be null.
     */
    @Override
    public void snapshot(String name, String description, UUID compartment, Icon icon) {
        if (applying) {
            return;
        }
        if (settings.getMaxEntries() == 0) {
            closePendingDiscard();
            return;
        }
        closePending();
        openEntry(name, description, icon);
    }

    /**
     * Captures the current graph state synchronously: the before-state is captured on the
     * calling thread, so the entry holds exactly the state the caller sees and exists when
     * the call returns. Callers that mutate the graph immediately after the snapshot rely
     * on this: the delta computed at close is the pre-mutation state versus the
     * post-mutation state. The default delegates to {@link #snapshot}; this implementation
     * captures synchronously in both, so it does the same work.
     */
    @Override
    public void snapshotSync(String name, String description, UUID compartment, Icon icon) {
        snapshot(name, description, compartment, icon);
    }

    /**
     * Gets every journal entry (closed, on either pseudo-stack side, and the pending one) in
     * creation order.
     */
    @Override
    public List<JIPipeHistoryJournalSnapshot> getSnapshots() {
        return new ArrayList<>(entries);
    }

    /**
     * Drops everything, including the pending entry (its delta is not computed), resets the
     * refusal reason and the current-position hint, and emits a {@link HistoryChangedEvent}.
     */
    @Override
    public void clear() {
        entries.clear();
        undoStack.clear();
        redoStack.clear();
        pendingEntry = null;
        pendingBeforeState = null;
        pendingNodeInstances = null;
        refusalReason = null;
        currentSnapshot = null;
        historyChangedEventEmitter.emit(new HistoryChangedEvent(this));
    }

    /**
     * Undoes the newest entry of the pseudo-stack (the dedicated journal has no context
     * distinction; the {@code compartment} argument is accepted but ignored). Takes the
     * newest entry of the undo side, validates the INVERSE of its delta against a fresh
     * capture of the live graph (a validation failure refuses the whole attempt and touches
     * nothing), applies the inverse, and moves the entry to the redo side. The apply runs
     * inside the {@link #applying} scope (echo suppression), and the pending entry (if any)
     * is closed first so it is not silently folded into the undone entry's state.
     *
     * @param compartment accepted but ignored
     * @return if the undo succeeded
     */
    @Override
    public boolean undo(UUID compartment) {
        return moveNewestEntry(true);
    }

    /**
     * Redoes the newest entry of the pseudo-stack: the mirror of {@link #undo}: takes the
     * newest entry of the redo side, validates the FORWARD of its delta against a fresh
     * capture, applies it, and moves the entry back to the undo side.
     *
     * @param compartment accepted but ignored
     * @return if the redo succeeded
     */
    @Override
    public boolean redo(UUID compartment) {
        return moveNewestEntry(false);
    }

    /**
     * The shared body of undo and redo: close the pending entry, take the newest entry of
     * the undo side (undo) or redo side (redo), validate the appropriate direction of its
     * delta against a fresh capture of the live graph, apply it inside the {@link #applying}
     * scope, and move the entry between the pseudo-stack sides. A validation failure refuses
     * the whole attempt: the stacks, the entries, and the graph are all left untouched, and
     * the refusal reason is set to the validator's string.
     *
     * @param isUndo true to undo (inverse apply, from the undo side to the redo side),
     *               false to redo (forward apply, from the redo side to the undo side)
     * @return if the attempt succeeded
     */
    private boolean moveNewestEntry(boolean isUndo) {
        refusalReason = null;
        closePending();
        List<JIPipeHistoryEntry> sourceStack = isUndo ? undoStack : redoStack;
        if (sourceStack.isEmpty()) {
            refusalReason = isUndo ? "no changes to undo" : "no changes to redo";
            return false;
        }
        JIPipeHistoryEntry entry = sourceStack.get(sourceStack.size() - 1);
        // The delta is the forward change (before -> after). Undo applies and validates the
        // INVERSE of it (forward false), redo the FORWARD (forward true).
        boolean forward = !isUndo;
        JIPipeGraphState liveState = JIPipeGraphState.capture(graph);
        String validation = JIPipeGraphDiffer.validate(liveState, entry.getDelta().getGraph(), forward);
        if (validation != null) {
            refusalReason = validation;
            return false;
        }
        boolean previousApplying = applying;
        applying = true;
        try {
            JIPipeGraphDiffer.applyToGraph(graph, entry.getDelta().getGraph(), forward);
        } finally {
            applying = previousApplying;
        }
        entry.setUndone(isUndo);
        sourceStack.remove(entry);
        (isUndo ? redoStack : undoStack).add(entry);
        currentSnapshot = entry;
        historyChangedEventEmitter.emit(new HistoryChangedEvent(this));
        return true;
    }

    /**
     * Gets the refusal reason of the last refused attempt, or null if the last attempt
     * succeeded or no attempt was made. The undo and redo bodies set this when they refuse
     * (an empty stack, or a validation failure) and clear it at the start of every attempt,
     * so a successful attempt leaves it null.
     */
    @Override
    public String getRefusalReason() {
        return refusalReason;
    }

    /**
     * True while this journal applies a delta to the graph. Listeners that open entries from
     * graph events check this flag and skip the journal's own work (echo suppression).
     */
    @Override
    public boolean isApplying() {
        return applying;
    }

    /**
     * Goes to the given entry of this journal: the unattributed legacy path of
     * {@link JIPipeProjectHistoryJournal} (its {@code legacyGoTo}) over the single
     * pseudo-stack. Undo direction (the target is on the undo side): the entries from the
     * top of the pseudo-stack down to and including the target are validated and applied
     * newest-first inverse as ONE bulk operation, and then move onto the redo side, appended
     * top-first, so the oldest of them (the target) becomes the next redo. Redo direction:
     * mirrored (the redo-side entries from the oldest up to and including the target,
     * oldest-first forward). No restore entry is recorded: the go-to restores in both
     * directions through the movement semantics. The {@code compartment} argument is
     * accepted but ignored.
     *
     * @param snapshot    the entry to restore
     * @param compartment accepted but ignored
     * @return if the entry was restored
     */
    @Override
    public boolean goToSnapshot(JIPipeHistoryJournalSnapshot snapshot, UUID compartment) {
        refusalReason = null;
        if (!(snapshot instanceof JIPipeHistoryEntry) || ((JIPipeHistoryEntry) snapshot).journal != this) {
            return refuse("the entry does not belong to this journal");
        }
        JIPipeHistoryEntry target = (JIPipeHistoryEntry) snapshot;
        closePending();
        if (!entries.contains(target)) {
            return refuse("the entry is not part of the journal");
        }
        boolean undoDirection = undoStack.contains(target);
        boolean redoDirection = !undoDirection && redoStack.contains(target);
        if (!undoDirection && !redoDirection) {
            return refuse("the entry is not part of the journal");
        }
        List<JIPipeHistoryEntry> sourceStack = undoDirection ? undoStack : redoStack;
        int targetIndex = sourceStack.indexOf(target);
        // The walk always reads from the top of the source stack down to the target. In the
        // undo direction that is newest-first inverse, in the redo direction it is
        // oldest-first forward (the redo side is ordered oldest first by construction:
        // entries are appended there when they are undone, newest undone first).
        List<JIPipeHistoryEntry> moved = new ArrayList<>();
        List<JIPipeGraphDelta> chain = new ArrayList<>();
        for (int i = sourceStack.size() - 1; i >= targetIndex; i--) {
            JIPipeHistoryEntry entry = sourceStack.get(i);
            moved.add(entry);
            chain.add(entry.getDelta().getGraph());
        }
        boolean forward = redoDirection;
        JIPipeGraphState liveState = JIPipeGraphState.capture(graph);
        String validation = JIPipeGraphDiffer.validateChain(liveState, chain, forward);
        if (validation != null) {
            refusalReason = validation;
            return false;
        }
        boolean previousApplying = applying;
        applying = true;
        try {
            for (JIPipeGraphDelta step : chain) {
                JIPipeGraphDiffer.applyToGraph(graph, step, forward);
            }
        } finally {
            applying = previousApplying;
        }
        // Wave-A movement semantics: the walked entries flip sides of the pseudo-stack,
        // appended top-first, so the oldest of them (the target) becomes the next undo/redo
        for (JIPipeHistoryEntry entry : moved) {
            entry.setUndone(undoDirection);
            undoStack.remove(entry);
            redoStack.remove(entry);
            (undoDirection ? redoStack : undoStack).add(entry);
        }
        currentSnapshot = target;
        historyChangedEventEmitter.emit(new HistoryChangedEvent(this));
        return true;
    }

    /**
     * Sets the refusal reason and returns false (the shared refusal return of the go-to
     * path).
     *
     * @param reason the refusal reason
     * @return always false
     */
    private boolean refuse(String reason) {
        refusalReason = reason;
        return false;
    }

    /**
     * Gets the current-position hint: the entry the last restore moved to, or null until a
     * restore happens.
     */
    @Override
    public JIPipeHistoryJournalSnapshot getCurrentSnapshot() {
        return currentSnapshot;
    }

    /**
     * Hint for the next undo: the newest entry that is not yet undone.
     */
    @Override
    public JIPipeHistoryJournalSnapshot getUndoSnapshot() {
        for (int i = entries.size() - 1; i >= 0; i--) {
            JIPipeHistoryEntry entry = entries.get(i);
            if (!entry.isPending() && !entry.isUndone()) {
                return entry;
            }
        }
        return null;
    }

    /**
     * Hint for the next redo: the newest entry that is already undone.
     */
    @Override
    public JIPipeHistoryJournalSnapshot getRedoSnapshot() {
        for (int i = entries.size() - 1; i >= 0; i--) {
            JIPipeHistoryEntry entry = entries.get(i);
            if (!entry.isPending() && entry.isUndone()) {
                return entry;
            }
        }
        return null;
    }

    @Override
    public HistoryChangedEventEmitter getHistoryChangedEventEmitter() {
        return historyChangedEventEmitter;
    }

    /**
     * Closes the open pending entry (no-op when there is none): captures the after-state,
     * computes the delta, and either discards the entry (empty delta, or max-entries 0) or
     * registers it on the undo side of the pseudo-stack with retention.
     */
    private void closePending() {
        if (pendingEntry == null) {
            return;
        }
        JIPipeHistoryEntry entry = pendingEntry;
        JIPipeGraphState beforeState = pendingBeforeState;
        Map<UUID, JIPipeGraphNode> nodeInstances = pendingNodeInstances;
        pendingEntry = null;
        pendingBeforeState = null;
        pendingNodeInstances = null;
        JIPipeGraphState afterState = JIPipeGraphState.capture(graph);
        JIPipeGraphDelta delta = JIPipeGraphDiffer.diff(beforeState, afterState);
        if (delta.isEmpty() || settings.getMaxEntries() == 0) {
            discardEntry(entry);
            return;
        }
        registerEntry(entry, delta, nodeInstances);
    }

    /**
     * The close of a pending entry when journaling is disabled (max-entries 0): the pending
     * entry is dropped WITHOUT computing the after-state or the delta.
     */
    private void closePendingDiscard() {
        if (pendingEntry == null) {
            return;
        }
        JIPipeHistoryEntry entry = pendingEntry;
        pendingEntry = null;
        pendingBeforeState = null;
        pendingNodeInstances = null;
        discardEntry(entry);
    }

    /**
     * Creates the new pending entry (unattributed: the dedicated journal's entries have no
     * context), captures the before-state and the retained node instance map synchronously,
     * adds the entry to the journal (visible in {@link #getSnapshots()} from this moment
     * on), and emits a {@link HistoryChangedEvent}.
     */
    private void openEntry(String name, String description, Icon icon) {
        JIPipeHistoryEntry entry = new JIPipeHistoryEntry(this, LocalDateTime.now(), name, description, icon, null);
        pendingEntry = entry;
        pendingBeforeState = JIPipeGraphState.capture(graph);
        pendingNodeInstances = new HashMap<>();
        for (JIPipeGraphNode node : graph.getGraphNodes()) {
            UUID uuid = graph.getUUIDOf(node);
            if (uuid != null) {
                pendingNodeInstances.put(uuid, node);
            }
        }
        entries.add(entry);
        historyChangedEventEmitter.emit(new HistoryChangedEvent(this));
    }

    /**
     * Registers a closed, non-empty entry: lifts the single-graph delta to the project
     * level (with an empty compartment graph, which the apply and validation treat as a
     * no-op), closes the entry with members = {null} (the entry is unattributed and acts as
     * its own context) and the retained instances of its Removed node changes (so a later
     * inverse apply re-registers the same instances: the identity contract), appends it to
     * the undo side of the pseudo-stack with retention, and emits a
     * {@link HistoryChangedEvent}.
     */
    private void registerEntry(JIPipeHistoryEntry entry, JIPipeGraphDelta delta, Map<UUID, JIPipeGraphNode> nodeInstances) {
        entry.close(
                new JIPipeProjectDelta(delta, emptyGraphDelta()),
                Collections.singleton(null),
                nodeInstances);
        if (settings.getMaxEntries() > 0) {
            while (undoStack.size() >= settings.getMaxEntries()) {
                evictFromStack(undoStack.remove(0));
            }
        }
        undoStack.add(entry);
        historyChangedEventEmitter.emit(new HistoryChangedEvent(this));
    }

    /**
     * The empty single-graph delta: the companion of a lifted project delta of this journal.
     */
    private static JIPipeGraphDelta emptyGraphDelta() {
        return new JIPipeGraphDelta(Collections.emptyList(), Collections.emptyList());
    }

    /**
     * Evicts the entry from the pseudo-stack (retention): with a single stack the entry
     * leaves the journal entirely.
     *
     * @param entry the entry evicted from the pseudo-stack
     */
    private void evictFromStack(JIPipeHistoryEntry entry) {
        discardEntry(entry);
    }

    /**
     * Removes the entry from the journal: from the global entry list and from the undo and
     * redo sides of the pseudo-stack. Used when the entry no longer belongs to the journal
     * (an empty-delta close or a retention eviction). Emits a {@link HistoryChangedEvent}
     * when the entry was actually in the journal (a double discard is a no-op).
     */
    private void discardEntry(JIPipeHistoryEntry entry) {
        boolean inJournal = entries.remove(entry);
        undoStack.remove(entry);
        redoStack.remove(entry);
        if (currentSnapshot == entry) {
            currentSnapshot = null;
        }
        if (inJournal) {
            historyChangedEventEmitter.emit(new HistoryChangedEvent(this));
        }
    }
}
