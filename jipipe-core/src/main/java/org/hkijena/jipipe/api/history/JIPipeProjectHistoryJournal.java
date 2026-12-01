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

import org.hkijena.jipipe.api.nodes.JIPipeGraph;
import org.hkijena.jipipe.api.project.JIPipeProject;
import org.hkijena.jipipe.plugins.settings.application.JIPipeHistoryJournalApplicationSettings;

import javax.swing.*;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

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
    private final List<Snapshot> undoStack = new ArrayList<>();
    private final List<Snapshot> redoStack = new ArrayList<>();
    private Snapshot currentSnapshot;
    private String refusalReason;

    public JIPipeProjectHistoryJournal(JIPipeProject project) {
        this.project = project;
        this.settings = JIPipeHistoryJournalApplicationSettings.getInstance();
    }

    public JIPipeProject getProject() {
        return project;
    }

    @Override
    public void snapshot(String name, String description, UUID compartment, Icon icon) {
        snapshotSync(name, description, compartment, icon);
    }

    /**
     * Captures the current project state synchronously: both graphs are deep-copied on the
     * calling thread, so the entry holds exactly the state the caller sees and exists when the
     * call returns. Callers that mutate the graph immediately after the snapshot rely on this:
     * the entry deterministically holds the pre-mutation state.
     */
    @Override
    public void snapshotSync(String name, String description, UUID compartment, Icon icon) {
        if (settings.getMaxEntries() == 0) {
            return;
        }
        addSnapshot(new Snapshot(this,
                LocalDateTime.now(),
                name,
                description,
                icon,
                compartment,
                new JIPipeGraph(project.getGraph()),
                new JIPipeGraph(project.getCompartmentGraph())));
    }

    @Override
    public List<JIPipeHistoryJournalSnapshot> getSnapshots() {
        List<JIPipeHistoryJournalSnapshot> snapshots = new ArrayList<>(undoStack);
        for (int i = redoStack.size() - 1; i >= 0; i--) {
            Snapshot snapshot = redoStack.get(i);
            snapshots.add(snapshot);
        }
        return snapshots;
    }

    @Override
    public void clear() {
        undoStack.clear();
        redoStack.clear();
        currentSnapshot = null;
        historyChangedEventEmitter.emit(new HistoryChangedEvent(this));
    }

    /**
     * Undoes the newest entry of the given editing context: the undo stack is walked top-down for
     * the first entry attributed to the context, that entry is restored, and exactly that entry
     * moves between the stacks. Entries of other contexts are skipped. The post-entry state is
     * captured synchronously before the restore, so the entry can be re-applied later. A null
     * context (no editing surface known) fails closed with a refusal reason.
     *
     * @param context the editing context
     * @return if an entry of the context was undone
     */
    @Override
    public boolean undo(UUID context) {
        refusalReason = null;
        if (context == null) {
            return refuse("no editing context given");
        }
        for (int i = undoStack.size() - 1; i >= 0; i--) {
            Snapshot entry = undoStack.get(i);
            if (context.equals(entry.getCompartment())) {
                return restoreUndoneEntry(entry);
            }
        }
        return refuse("no changes to undo in this context");
    }

    /**
     * Redoes the newest re-appliable entry of the given editing context: the redo stack is walked
     * top-down for the first entry attributed to the context, its captured post-entry state is
     * restored, and exactly that entry moves between the stacks. Entries of other contexts are
     * skipped. A null context (no editing surface known) fails closed with a refusal reason.
     *
     * @param context the editing context
     * @return if an entry of the context was re-applied
     */
    @Override
    public boolean redo(UUID context) {
        refusalReason = null;
        if (context == null) {
            return refuse("no editing context given");
        }
        for (int i = redoStack.size() - 1; i >= 0; i--) {
            Snapshot entry = redoStack.get(i);
            if (context.equals(entry.getCompartment())) {
                return restoreRedoneEntry(entry);
            }
        }
        return refuse("no changes to redo in this context");
    }

    /**
     * Restores the pre-entry state of the given entry and moves it from the undo stack onto the
     * redo stack. The post-entry state is captured synchronously, as full copies of both live
     * graphs, before the restore mutates them, so the entry can be re-applied later.
     *
     * @param entry the entry to undo
     * @return if the restore succeeded
     */
    private boolean restoreUndoneEntry(Snapshot entry) {
        entry.setAfterState(new JIPipeGraph(project.getGraph()), new JIPipeGraph(project.getCompartmentGraph()));
        // TODO(#1420 Task 3): dispatch the restore by context instead of the whole-graph restore
        if (!entry.restore()) {
            return refuse("the entry could not be restored in this context");
        }
        undoStack.remove(entry);
        redoStack.add(entry);
        currentSnapshot = entry;
        historyChangedEventEmitter.emit(new HistoryChangedEvent(this));
        return true;
    }

    /**
     * Restores the captured post-entry state of the given entry and moves it from the redo stack
     * onto the undo stack, so the entry can be undone again.
     *
     * @param entry the entry to re-apply
     * @return if the restore succeeded
     */
    private boolean restoreRedoneEntry(Snapshot entry) {
        // TODO(#1420 Task 3): dispatch the restore by context on the after-state graphs
        if (!entry.restoreAfter()) {
            return refuse("the entry has no post-entry state to re-apply");
        }
        redoStack.remove(entry);
        undoStack.add(entry);
        currentSnapshot = entry;
        historyChangedEventEmitter.emit(new HistoryChangedEvent(this));
        return true;
    }

    private boolean refuse(String reason) {
        refusalReason = reason;
        return false;
    }

    @Override
    public String getRefusalReason() {
        return refusalReason;
    }

    /**
     * Attempts to go to the given entry of the acting context. The context is resolved from the
     * argument, falling back to the entry's own attribution. An entry whose attribution differs
     * from the requested context is refused: restoring it from a foreign context would silently
     * revert changes the acting context cannot see. An entry without any attribution together
     * with a null context (for example an agent mutation entry, which does not know an editing
     * surface) takes the legacy unattributed path: the unattributed entries act as their own
     * context, and the restore is the pre-attribution whole-graph behavior. Undo direction:
     * every entry of the resolved context from the top of the undo stack down to and including
     * the target moves onto the redo stack, appended top-first, so the oldest of them becomes
     * the next redo of the context; entries of other contexts stay where they are. Redo
     * direction: mirrored.
     *
     * @param snapshot the entry to restore
     * @param context  the acting context. can be null to use the entry's own attribution.
     * @return if the entry was restored
     */
    @Override
    public boolean goToSnapshot(JIPipeHistoryJournalSnapshot snapshot, UUID context) {
        refusalReason = null;
        if (!(snapshot instanceof Snapshot)) {
            return refuse("the entry does not belong to this journal");
        }
        Snapshot target = (Snapshot) snapshot;
        UUID effectiveContext = context != null ? context : target.getCompartment();
        if (!Objects.equals(effectiveContext, target.getCompartment())) {
            return refuse("the entry belongs to a different editing context");
        }
        if (undoStack.contains(target)) {
            // Undo direction: move every entry of the context from the top down to and including
            // the target onto the redo stack. The post-entry state of each moved entry is captured
            // synchronously, before the restore mutates the graphs.
            for (int i = undoStack.size() - 1; i >= 0; i--) {
                Snapshot entry = undoStack.get(i);
                boolean reachedTarget = entry == target;
                if (Objects.equals(effectiveContext, entry.getCompartment())) {
                    undoStack.remove(i);
                    entry.setAfterState(new JIPipeGraph(project.getGraph()), new JIPipeGraph(project.getCompartmentGraph()));
                    redoStack.add(entry);
                }
                if (reachedTarget) {
                    break;
                }
            }
            // TODO(#1420 Task 3): dispatch the restore by context instead of the whole-graph restore
            if (!target.restore()) {
                return refuse("the entry could not be restored in this context");
            }
        } else if (redoStack.contains(target)) {
            // Redo direction: move every entry of the context from the top down to and including
            // the target onto the undo stack
            for (int i = redoStack.size() - 1; i >= 0; i--) {
                Snapshot entry = redoStack.get(i);
                boolean reachedTarget = entry == target;
                if (Objects.equals(effectiveContext, entry.getCompartment())) {
                    redoStack.remove(i);
                    undoStack.add(entry);
                }
                if (reachedTarget) {
                    break;
                }
            }
            // TODO(#1420 Task 3): dispatch the restore by context on the after-state graphs
            if (!target.restoreAfter()) {
                return refuse("the entry has no post-entry state to re-apply");
            }
        } else {
            return refuse("the entry is not part of the journal");
        }
        currentSnapshot = target;
        historyChangedEventEmitter.emit(new HistoryChangedEvent(this));
        return true;
    }

    @Override
    public JIPipeHistoryJournalSnapshot getCurrentSnapshot() {
        return currentSnapshot;
    }

    @Override
    public JIPipeHistoryJournalSnapshot getUndoSnapshot() {
        if (undoStack.isEmpty()) {
            return null;
        } else {
            for (int i = undoStack.size() - 1; i >= 0; i--) {
                if (undoStack.get(i) != currentSnapshot) {
                    return undoStack.get(i);
                }
            }
            return null;
        }
    }

    @Override
    public JIPipeHistoryJournalSnapshot getRedoSnapshot() {
        if (redoStack.isEmpty()) {
            return null;
        } else {
            for (int i = redoStack.size() - 1; i >= 0; i--) {
                if (redoStack.get(i) != currentSnapshot) {
                    return redoStack.get(i);
                }
            }
            return null;
        }
    }

    /**
     * Adds a snapshot
     *
     * @param snapshot the snapshot
     */
    private void addSnapshot(Snapshot snapshot) {
        redoStack.clear();
        if (settings.getMaxEntries() > 0) {
            while (undoStack.size() >= settings.getMaxEntries()) {
                Snapshot removed = undoStack.remove(0);
                if (currentSnapshot == removed) {
                    currentSnapshot = null;
                }
            }
        }
        undoStack.add(snapshot);
        historyChangedEventEmitter.emit(new HistoryChangedEvent(this));
    }

    @Override
    public HistoryChangedEventEmitter getHistoryChangedEventEmitter() {
        return historyChangedEventEmitter;
    }

    /**
     * Stores all information about a journal entry: the state before the entry's action (used by
     * undo), the post-entry state captured when the entry is undone (used by redo), and the
     * editing context the entry is attributed to.
     */
    public static class Snapshot implements JIPipeHistoryJournalSnapshot {
        private final JIPipeProjectHistoryJournal historyJournal;
        private final LocalDateTime creationTime;
        private final String name;
        private final String description;
        private final UUID compartment;
        private final Icon icon;
        private final JIPipeGraph graph;
        private final JIPipeGraph compartmentGraph;
        private JIPipeGraph afterGraph;
        private JIPipeGraph afterCompartmentGraph;

        public Snapshot(JIPipeProjectHistoryJournal historyJournal, LocalDateTime creationTime, String name, String description, Icon icon, UUID compartment, JIPipeGraph graph, JIPipeGraph compartmentGraph) {
            this.historyJournal = historyJournal;
            this.creationTime = creationTime;
            this.name = name;
            this.description = description;
            this.icon = icon;
            this.compartment = compartment;
            this.graph = graph;
            this.compartmentGraph = compartmentGraph;
        }

        /**
         * Captures the given state as the state AFTER this entry's action, as full copies. Called
         * at undo time, synchronously, before the undo restores the pre-entry state, so a later
         * redo can re-apply the entry.
         *
         * @param graph             the live project graph
         * @param compartmentGraph  the live compartment graph
         */
        public void setAfterState(JIPipeGraph graph, JIPipeGraph compartmentGraph) {
            this.afterGraph = new JIPipeGraph(graph);
            this.afterCompartmentGraph = new JIPipeGraph(compartmentGraph);
        }

        /**
         * Gets the captured post-entry state of the project graph, or null if the entry was never
         * undone.
         */
        public JIPipeGraph getAfterGraph() {
            return afterGraph;
        }

        /**
         * Gets the captured post-entry state of the compartment graph, or null if the entry was
         * never undone.
         */
        public JIPipeGraph getAfterCompartmentGraph() {
            return afterCompartmentGraph;
        }

        @Override
        public String getName() {
            return name;
        }

        @Override
        public String getDescription() {
            return description;
        }

        @Override
        public Icon getIcon() {
            return icon;
        }

        @Override
        public UUID getCompartment() {
            return compartment;
        }

        @Override
        public boolean restore() {
            historyJournal.getProject().getGraph().replaceWith(new JIPipeGraph(graph));
            historyJournal.getProject().getCompartmentGraph().replaceWith(new JIPipeGraph(compartmentGraph));
            historyJournal.getProject().rebuildCompartmentsFromGraph();
            return true;
        }

        /**
         * Restores the captured post-entry state: the whole-graph swap used by the redo paths.
         * Fails when the entry was never undone, because no after-state was captured then.
         *
         * @return if the after-state was restored
         */
        public boolean restoreAfter() {
            if (afterGraph == null || afterCompartmentGraph == null) {
                return false;
            }
            historyJournal.getProject().getGraph().replaceWith(new JIPipeGraph(afterGraph));
            historyJournal.getProject().getCompartmentGraph().replaceWith(new JIPipeGraph(afterCompartmentGraph));
            historyJournal.getProject().rebuildCompartmentsFromGraph();
            return true;
        }

        public JIPipeGraph getGraph() {
            return graph;
        }

        public JIPipeProjectHistoryJournal getHistoryJournal() {
            return historyJournal;
        }

        public JIPipeGraph getCompartmentGraph() {
            return compartmentGraph;
        }

        @Override
        public LocalDateTime getCreationTime() {
            return creationTime;
        }
    }
}
