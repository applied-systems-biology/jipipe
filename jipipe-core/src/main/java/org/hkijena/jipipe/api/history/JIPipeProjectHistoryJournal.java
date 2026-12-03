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

import org.hkijena.jipipe.api.history.diff.JIPipeGraphDiffer;
import org.hkijena.jipipe.api.history.diff.JIPipeGraphElementChange;
import org.hkijena.jipipe.api.history.diff.JIPipeGraphState;
import org.hkijena.jipipe.api.history.diff.JIPipeProjectDelta;
import org.hkijena.jipipe.api.history.diff.JIPipeProjectState;
import org.hkijena.jipipe.api.nodes.JIPipeGraphNode;
import org.hkijena.jipipe.api.project.JIPipeProject;
import org.hkijena.jipipe.plugins.settings.application.JIPipeHistoryJournalApplicationSettings;

import javax.swing.*;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * The state-diff project history journal. Entries are delta-based: a snapshot call opens a
 * pending entry that captures the full before-state, and the NEXT journal interaction
 * (another snapshot, an undo, a redo, a go-to, or a clear) closes it by capturing the
 * after-state and diffing. A closed delta that is empty discards the entry entirely (no-op
 * mutations write nothing), a non-empty one is added to the undo stacks of all of the
 * entry's member contexts. Steady-state memory is deltas only; the before-state and the
 * retained node instances are dropped when the entry closes.
 * <p>
 * Undo and redo keep the wave-A stack architecture minus the whole-graph storage: per-context
 * undo and redo stacks of entry references (a cross-listed entry sits in several lists at
 * once), and the {@link #applying} flag for echo suppression. An undo or redo takes the
 * NEWEST entry of the acting context's stack, validates the entry's delta (the inverse for
 * undo, the forward one for redo) against a fresh capture of the live state, applies it,
 * and moves the entry between the undo and redo stacks of ALL of its member contexts at
 * once (a shared entry applies exactly once, no matter which member acts). The go-to
 * (restore) body is re-wired in Task 8 of wave C1; until then it throws
 * {@link UnsupportedOperationException}.
 */
public class JIPipeProjectHistoryJournal implements JIPipeHistoryJournal {

    /**
     * Session-scope sentinel context for the entries of the compartments editor (compartment
     * add/remove/cut and similar structure operations). The literal UUID is fixed: the journal is
     * in-memory and this constant is persisted nowhere, so the value only needs to be stable
     * within a session and distinct from every real compartment UUID.
     */
    public static final UUID COMPARTMENTS_CONTEXT = UUID.fromString("5f1e8c6a-3b7d-4e92-a1c4-8d2b6f0a9e37");

    private final HistoryChangedEventEmitter historyChangedEventEmitter = new HistoryChangedEventEmitter();
    private final JIPipeProject project;
    private final JIPipeHistoryJournalApplicationSettings settings;
    private final List<JIPipeHistoryEntry> entries = new ArrayList<>();
    private final Map<UUID, List<JIPipeHistoryEntry>> undoStacks = new LinkedHashMap<>();
    private final Map<UUID, List<JIPipeHistoryEntry>> redoStacks = new LinkedHashMap<>();
    private JIPipeHistoryEntry pendingEntry;
    private JIPipeProjectState pendingBeforeState;
    private Map<UUID, JIPipeGraphNode> pendingNodeInstances;
    private boolean applying = false;
    private String refusalReason;
    private JIPipeHistoryJournalSnapshot currentSnapshot;

    public JIPipeProjectHistoryJournal(JIPipeProject project) {
        this.project = project;
        this.settings = JIPipeHistoryJournalApplicationSettings.getInstance();
    }

    public JIPipeProject getProject() {
        return project;
    }

    /**
     * Opens a new pending entry: closes any open entry first (the after-state capture and the
     * delta of the previous entry), then creates the new entry and captures the before-state
     * synchronously on the calling thread. If {@code maxEntries == 0}, the pending entry is
     * closed and discarded WITHOUT computing a delta, and no new entry is opened. While the
     * journal itself applies deltas, the call is ignored entirely (echo suppression): the
     * apply fires the same graph events that user mutations fire, and the listeners that
     * snapshot on those events must not record the journal's own work.
     *
     * @param name        the name of the entry
     * @param description the description of the entry
     * @param compartment the editing context. can be null for unattributed entries.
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
        openEntry(name, description, compartment, icon);
    }

    /**
     * Captures the current project state synchronously: the before-state and the retained node
     * instance map are captured on the calling thread, so the entry holds exactly the state the
     * caller sees and exists when the call returns. Callers that mutate the graph immediately
     * after the snapshot rely on this: the delta computed at close is the pre-mutation state
     * versus the post-mutation state. The default delegates to {@link #snapshot}; this
     * implementation captures synchronously in both, so it does the same work.
     */
    @Override
    public void snapshotSync(String name, String description, UUID compartment, Icon icon) {
        snapshot(name, description, compartment, icon);
    }

    /**
     * Gets every journal entry (closed, on either stack side, and the pending one) in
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
        undoStacks.clear();
        redoStacks.clear();
        pendingEntry = null;
        pendingBeforeState = null;
        pendingNodeInstances = null;
        refusalReason = null;
        currentSnapshot = null;
        historyChangedEventEmitter.emit(new HistoryChangedEvent(this));
    }

    /**
     * Undoes the newest entry of the given editing context: takes the newest entry of the
     * context's undo stack, validates the INVERSE of its delta against a fresh capture of
     * the live state (a validation failure refuses the whole attempt and touches nothing),
     * applies the inverse, and moves the entry from the undo stack to the redo stack of ALL
     * of its member contexts at once (a cross-listed entry is shared: it applies exactly
     * once, no matter which member acts). The apply runs inside the {@link #applying} scope
     * (echo suppression), and the pending entry (if any) is closed first so it is not
     * silently folded into the undone entry's state.
     *
     * @param context the editing context
     * @return if the undo succeeded
     */
    @Override
    public boolean undo(UUID context) {
        return moveNewestEntry(context, true);
    }

    /**
     * Redoes the newest entry of the given editing context: the mirror of {@link #undo}:
     * takes the newest entry of the context's redo stack, validates the FORWARD of its delta
     * against a fresh capture, applies it, and moves the entry back to the undo stack of all
     * of its member contexts at once.
     *
     * @param context the editing context
     * @return if the redo succeeded
     */
    @Override
    public boolean redo(UUID context) {
        return moveNewestEntry(context, false);
    }

    /**
     * The shared body of undo and redo: close the pending entry, take the newest entry of
     * the acting context's undo stack (undo) or redo stack (redo), validate the appropriate
     * direction of its delta against a fresh capture of the live state, apply it inside the
     * {@link #applying} scope, and move the entry between the undo and redo stacks of all of
     * its member contexts. A validation failure refuses the whole attempt: the stacks, the
     * entries, and the graphs are all left untouched, and the refusal reason is set to the
     * validator's string.
     *
     * @param context the acting editing context
     * @param isUndo  true to undo (inverse apply, from the undo stack to the redo stack),
     *                false to redo (forward apply, from the redo stack to the undo stack)
     * @return if the attempt succeeded
     */
    private boolean moveNewestEntry(UUID context, boolean isUndo) {
        if (context == null) {
            refusalReason = "no editing context given";
            return false;
        }
        refusalReason = null;
        closePending();
        List<JIPipeHistoryEntry> sourceStack = stackOf(isUndo ? undoStacks : redoStacks, context);
        if (sourceStack.isEmpty()) {
            refusalReason = isUndo ? "no changes to undo in this context"
                    : "no changes to redo in this context";
            return false;
        }
        JIPipeHistoryEntry entry = sourceStack.get(sourceStack.size() - 1);
        JIPipeProjectDelta delta = entry.getDelta();
        // The delta is the forward change (before -> after). Undo applies and validates the
        // INVERSE of it (forward false), redo the FORWARD (forward true).
        boolean forward = !isUndo;
        JIPipeProjectState liveState = JIPipeProjectState.capture(project);
        String validation = JIPipeGraphDiffer.validate(liveState, delta, forward);
        if (validation != null) {
            refusalReason = validation;
            return false;
        }
        boolean previousApplying = applying;
        applying = true;
        try {
            JIPipeGraphDiffer.applyToProject(project, delta, forward);
        } finally {
            applying = previousApplying;
        }
        entry.setUndone(isUndo);
        moveEntryBetweenStacks(entry);
        currentSnapshot = entry;
        historyChangedEventEmitter.emit(new HistoryChangedEvent(this));
        return true;
    }

    /**
     * Moves the entry between the undo and redo stacks of all of its member contexts at
     * once: from the undo side to the redo side (when the entry is now undone) or the other
     * way around (when it is now not undone). A cross-listed entry is a single object in
     * several lists, so the move happens in every member stack at once, and the entry ends
     * up on the matching side of each (its position within a side is preserved by the order
     * of the member stacks: an entry is appended to the redo side in the same order its
     * members appear, so a later undo of the same member context finds it consistently).
     */
    private void moveEntryBetweenStacks(JIPipeHistoryEntry entry) {
        boolean undone = entry.isUndone();
        // Remove from whichever side it is currently on, in every member stack
        for (UUID member : entry.getMemberContexts()) {
            List<JIPipeHistoryEntry> undoStack = undoStacks.get(member);
            if (undoStack != null) {
                undoStack.remove(entry);
            }
            List<JIPipeHistoryEntry> redoStack = redoStacks.get(member);
            if (redoStack != null) {
                redoStack.remove(entry);
            }
        }
        // Append to the target side, in every member stack (same member order as the
        // removal, so the relative order is stable)
        for (UUID member : entry.getMemberContexts()) {
            List<JIPipeHistoryEntry> target = stackOf(undone ? redoStacks : undoStacks, member);
            target.add(entry);
        }
    }

    /**
     * Gets the refusal reason of the last refused attempt, or null if the last attempt
     * succeeded or no attempt was made. The undo and redo bodies set this when they refuse
     * (a missing context, an empty stack, or a validation failure) and clear it at the
     * start of every attempt, so a successful attempt leaves it null.
     */
    @Override
    public String getRefusalReason() {
        return refusalReason;
    }

    /**
     * Placeholder for wave C1 Task 8: the restore (go-to) body is re-wired there.
     *
     * @param snapshot the entry to restore
     * @param context  the acting context. can be null to use the entry's own attribution.
     * @return never
     * @throws UnsupportedOperationException until Task 8 rewires the go-to
     */
    @Override
    public boolean goToSnapshot(JIPipeHistoryJournalSnapshot snapshot, UUID context) {
        throw new UnsupportedOperationException("rewired in Task 8");
    }

    /**
     * Gets the current-position hint: the entry the last restore moved to, or null until a
     * restore happens (Task 7/8 set it).
     */
    @Override
    public JIPipeHistoryJournalSnapshot getCurrentSnapshot() {
        return currentSnapshot;
    }

    /**
     * Context-less hint for the next undo: the newest entry that is not yet undone.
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
     * Context-less hint for the next redo: the newest entry that is already undone.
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
     * True while this journal applies a delta to the project. Listeners that open entries from
     * graph events check this flag and skip the journal's own work (echo suppression).
     */
    @Override
    public boolean isApplying() {
        return applying;
    }

    /**
     * Closes the open pending entry (no-op when there is none): captures the after-state,
     * computes the delta, and either discards the entry (empty delta, or max-entries 0) or
     * registers it in the undo stacks of all of its member contexts.
     */
    private void closePending() {
        if (pendingEntry == null) {
            return;
        }
        JIPipeHistoryEntry entry = pendingEntry;
        JIPipeProjectState beforeState = pendingBeforeState;
        Map<UUID, JIPipeGraphNode> nodeInstances = pendingNodeInstances;
        pendingEntry = null;
        pendingBeforeState = null;
        pendingNodeInstances = null;
        JIPipeProjectState afterState = JIPipeProjectState.capture(project);
        JIPipeProjectDelta delta = JIPipeGraphDiffer.diff(beforeState, afterState);
        if (delta.isEmpty() || settings.getMaxEntries() == 0) {
            discardEntry(entry);
            return;
        }
        registerEntry(entry, delta, beforeState, afterState, nodeInstances);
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
     * Creates the new pending entry, captures the before-state and the retained node instance
     * map synchronously, adds the entry to the journal (visible in {@link #getSnapshots()}
     * from this moment on), and emits a {@link HistoryChangedEvent}.
     */
    private void openEntry(String name, String description, UUID compartment, Icon icon) {
        JIPipeHistoryEntry entry = new JIPipeHistoryEntry(this, LocalDateTime.now(), name, description, icon, compartment);
        pendingEntry = entry;
        pendingBeforeState = JIPipeProjectState.capture(project);
        pendingNodeInstances = new HashMap<>();
        for (JIPipeGraphNode node : project.getGraph().getGraphNodes()) {
            UUID uuid = project.getGraph().getUUIDOf(node);
            if (uuid != null) {
                pendingNodeInstances.put(uuid, node);
            }
        }
        entries.add(entry);
        historyChangedEventEmitter.emit(new HistoryChangedEvent(this));
    }

    /**
     * Registers a closed, non-empty entry: computes its member contexts, attaches the
     * retained instances of its Removed node changes (from the open-time instance map),
     * appends it to the undo stacks of all of its members with per-stack retention, and
     * emits a {@link HistoryChangedEvent}.
     */
    private void registerEntry(JIPipeHistoryEntry entry, JIPipeProjectDelta delta,
                               JIPipeProjectState beforeState, JIPipeProjectState afterState,
                               Map<UUID, JIPipeGraphNode> nodeInstances) {
        Set<UUID> members = computeMembers(delta, entry.getCompartment(), beforeState, afterState);
        entry.close(delta, members, nodeInstances);
        for (UUID member : members) {
            List<JIPipeHistoryEntry> stack = stackOf(undoStacks, member);
            if (settings.getMaxEntries() > 0) {
                while (stack.size() >= settings.getMaxEntries()) {
                    evictFromStack(stack.remove(0), stack);
                }
            }
            stack.add(entry);
        }
        historyChangedEventEmitter.emit(new HistoryChangedEvent(this));
    }

    /**
     * Evicts the entry from the given member stack (retention). The entry leaves the journal
     * (the global entry list and {@link #getSnapshots()}) only when it no longer belongs to
     * any member stack (undo or redo side): a cross-listed entry evicted from one context's
     * stack stays in the journal and in the other contexts' stacks, where it is still undoable.
     * The entry is not removed from the other member stacks here: each member stack keeps its
     * own retention, so the same entry is evicted from each of its stacks independently when
     * that stack overflows. Emits a {@link HistoryChangedEvent} only when the entry actually
     * left the journal (the last member stack was emptied of it).
     *
     * @param entry the entry evicted from the stack
     * @param stack the member stack the entry was just removed from
     */
    private void evictFromStack(JIPipeHistoryEntry entry, List<JIPipeHistoryEntry> stack) {
        if (stillInAnyMemberStack(entry, stack)) {
            return;
        }
        discardEntry(entry);
    }

    /**
     * True if the entry is still a member of any undo or redo stack other than the given one
     * (the stack it was just evicted from). A cross-listed entry survives its first eviction
     * because one of its other member stacks still holds it.
     *
     * @param entry          the entry
     * @param evictedFrom    the stack the entry was just removed from (excluded from the check)
     */
    private boolean stillInAnyMemberStack(JIPipeHistoryEntry entry, List<JIPipeHistoryEntry> evictedFrom) {
        for (Map<UUID, List<JIPipeHistoryEntry>> stacks : List.of(undoStacks, redoStacks)) {
            for (UUID member : entry.getMemberContexts()) {
                List<JIPipeHistoryEntry> memberStack = stacks.get(member);
                if (memberStack != evictedFrom && memberStack != null && memberStack.contains(entry)) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Removes the entry from the journal: from the global entry list and from the undo and
     * redo stacks of all of its member contexts. Used when the entry no longer belongs to any
     * member stack (an empty-delta close, a zero-membership discard, or the last retention
     * eviction). Emits a {@link HistoryChangedEvent} when the entry was actually in the
     * journal (a double discard is a no-op).
     */
    private void discardEntry(JIPipeHistoryEntry entry) {
        boolean inJournal = entries.remove(entry);
        for (Map<UUID, List<JIPipeHistoryEntry>> stacks : List.of(undoStacks, redoStacks)) {
            for (UUID member : entry.getMemberContexts()) {
                List<JIPipeHistoryEntry> stack = stacks.get(member);
                if (stack != null) {
                    stack.remove(entry);
                }
            }
        }
        if (currentSnapshot == entry) {
            currentSnapshot = null;
        }
        if (inJournal) {
            historyChangedEventEmitter.emit(new HistoryChangedEvent(this));
        }
    }

    /**
     * Gets (creating if needed) the ordered entry list of the given context in the given
     * stack map: the per-context undo/redo stacks are maps from the context UUID (null for
     * unattributed entries) to the entries of that context in creation order.
     */
    private static List<JIPipeHistoryEntry> stackOf(Map<UUID, List<JIPipeHistoryEntry>> stacks, UUID context) {
        return stacks.computeIfAbsent(context, c -> new ArrayList<>());
    }

    /**
     * Computes the member contexts of a closed entry from its delta, its primary context, and
     * the captured states it was diffed from: the primary context always; for attributed
     * entries additionally the before- and after-compartment of every project-graph node
     * change (read from the serialized node JSON of each state, so a membership change
     * cross-lists the entry into both compartments), the compartments of both endpoints of
     * every project-graph edge change, and, for a non-empty compartment-graph delta,
     * {@link #COMPARTMENTS_CONTEXT} plus the compartment UUIDs of the compartment-graph node
     * changes (the change key of the compartment graph IS the compartment node UUID).
     * Unattributed entries (for example agent mutations) act as their own context and are
     * never cross-listed: their members are {null} only.
     */
    private static Set<UUID> computeMembers(JIPipeProjectDelta delta, UUID primary,
                                            JIPipeProjectState beforeState, JIPipeProjectState afterState) {
        Set<UUID> members = new LinkedHashSet<>();
        members.add(primary);
        if (primary == null) {
            return Collections.unmodifiableSet(members);
        }
        JIPipeGraphState beforeGraph = beforeState.getGraph();
        JIPipeGraphState afterGraph = afterState.getGraph();
        for (JIPipeGraphElementChange change : delta.getGraph().getNodeChanges()) {
            addCompartmentOf(members, beforeGraph, change);
            addCompartmentOf(members, afterGraph, change);
        }
        for (JIPipeGraphElementChange change : delta.getGraph().getEdgeChanges()) {
            addEdgeEndpointCompartments(members, beforeGraph, change);
            addEdgeEndpointCompartments(members, afterGraph, change);
        }
        if (!delta.getCompartmentGraph().isEmpty()) {
            members.add(COMPARTMENTS_CONTEXT);
            for (JIPipeGraphElementChange change : delta.getCompartmentGraph().getNodeChanges()) {
                if (change.getElementKind() == JIPipeGraphElementChange.ElementKind.Node) {
                    members.add(parseUuid(change.getKey()));
                }
            }
        }
        return Collections.unmodifiableSet(members);
    }

    /**
     * Adds the compartment of a node change to the member set, read from the stored side of
     * the change: the before-tree for a removed node, the after-tree for an added node, both
     * for a changed node. Compartment-less locations (empty or missing field) add nothing:
     * the default location is not a context.
     */
    private static void addCompartmentOf(Set<UUID> members, JIPipeGraphState state, JIPipeGraphElementChange change) {
        if (state == null) {
            return;
        }
        UUID compartment = state.getCompartmentOfNode(change.getKey());
        if (compartment != null) {
            members.add(compartment);
        }
    }

    /**
     * Adds the compartments of both endpoints of an edge change to the member set: the
     * endpoints are parsed from the edge key ({@code <srcNodeUuid>|<srcSlot>-><tgtNodeUuid>|<tgtSlot>})
     * and looked up in the stored state. A malformed key is skipped without crashing the close
     * of the entry (the member computation must never take down a user interaction).
     */
    private static void addEdgeEndpointCompartments(Set<UUID> members, JIPipeGraphState state, JIPipeGraphElementChange change) {
        if (state == null) {
            return;
        }
        String[] endpoints;
        try {
            endpoints = parseEdgeKey(change.getKey());
        } catch (IllegalArgumentException | ArrayIndexOutOfBoundsException e) {
            return;
        }
        UUID sourceCompartment = state.getCompartmentOfNode(endpoints[0]);
        if (sourceCompartment != null) {
            members.add(sourceCompartment);
        }
        UUID targetCompartment = state.getCompartmentOfNode(endpoints[1]);
        if (targetCompartment != null) {
            members.add(targetCompartment);
        }
    }

    /**
     * Parses the two endpoint node UUIDs of an edge key
     * ({@code <srcNodeUuid>|<srcSlot>-><tgtNodeUuid>|<tgtSlot>}) as a 2-element array:
     * {@code [0] = source node UUID, [1] = target node UUID}. The slot names are not needed
     * for the member computation, so the array is shorter than the differ's 4-part parse.
     */
    private static String[] parseEdgeKey(String edgeKey) {
        int arrow = edgeKey.indexOf("->");
        int sourcePipe = edgeKey.indexOf('|');
        int targetPipe = arrow >= 0 ? edgeKey.indexOf('|', arrow + 2) : -1;
        if (arrow < 0 || sourcePipe < 0 || targetPipe < arrow + 1) {
            throw new IllegalArgumentException("Malformed edge key: " + edgeKey);
        }
        return new String[]{
                edgeKey.substring(0, sourcePipe),
                edgeKey.substring(arrow + 2, targetPipe)
        };
    }

    /**
     * Parses a UUID string, returning null instead of throwing for malformed keys (a member
     * computation must not fail the close of an entry).
     */
    private static UUID parseUuid(String value) {
        try {
            return UUID.fromString(value);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
