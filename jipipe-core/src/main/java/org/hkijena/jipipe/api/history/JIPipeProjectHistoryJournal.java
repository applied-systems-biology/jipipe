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

import org.hkijena.jipipe.api.compartments.algorithms.JIPipeProjectCompartment;
import org.hkijena.jipipe.api.compartments.algorithms.JIPipeProjectCompartmentOutput;
import org.hkijena.jipipe.api.data.JIPipeDataSlot;
import org.hkijena.jipipe.api.nodes.JIPipeGraph;
import org.hkijena.jipipe.api.nodes.JIPipeGraphNode;
import org.hkijena.jipipe.api.project.JIPipeProject;
import org.hkijena.jipipe.plugins.settings.application.JIPipeHistoryJournalApplicationSettings;

import javax.swing.*;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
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
     * graphs, before the restore mutates them, so the entry can be re-applied later. The restore
     * itself is scoped to the entry's editing context (see {@link #restorePreState(Snapshot)}).
     *
     * @param entry the entry to undo
     * @return if the restore succeeded
     */
    private boolean restoreUndoneEntry(Snapshot entry) {
        entry.setAfterState(new JIPipeGraph(project.getGraph()), new JIPipeGraph(project.getCompartmentGraph()));
        if (!restorePreState(entry)) {
            if (refusalReason == null) {
                return refuse("the entry could not be restored in this context");
            }
            return false;
        }
        undoStack.remove(entry);
        redoStack.add(entry);
        currentSnapshot = entry;
        historyChangedEventEmitter.emit(new HistoryChangedEvent(this));
        return true;
    }

    /**
     * Restores the captured post-entry state of the given entry and moves it from the redo stack
     * onto the undo stack, so the entry can be undone again. The restore itself is scoped to the
     * entry's editing context (see {@link #restorePostState(Snapshot)}).
     *
     * @param entry the entry to re-apply
     * @return if the restore succeeded
     */
    private boolean restoreRedoneEntry(Snapshot entry) {
        if (!restorePostState(entry)) {
            if (refusalReason == null) {
                return refuse("the entry has no post-entry state to re-apply");
            }
            return false;
        }
        redoStack.remove(entry);
        undoStack.add(entry);
        currentSnapshot = entry;
        historyChangedEventEmitter.emit(new HistoryChangedEvent(this));
        return true;
    }

    /**
     * Restores the pre-entry state of the entry, scoped to the entry's editing context: the
     * compartments context restores the compartment graph, every other attributed context
     * restores only its compartment's subgraph, and an unattributed entry takes the legacy
     * whole-graph restore.
     *
     * @param entry the entry to restore
     * @return if the restore succeeded
     */
    private boolean restorePreState(Snapshot entry) {
        UUID context = entry.getCompartment();
        if (Objects.equals(context, COMPARTMENTS_CONTEXT)) {
            return entry.restoreCompartmentGraph();
        } else if (context != null) {
            return entry.restoreCompartmentSubgraph(context);
        } else {
            return entry.restore();
        }
    }

    /**
     * Same scoping as {@link #restorePreState(Snapshot)}, but restores the captured post-entry
     * state, which the redo paths re-apply.
     *
     * @param entry the entry to re-apply
     * @return if the restore succeeded
     */
    private boolean restorePostState(Snapshot entry) {
        UUID context = entry.getCompartment();
        if (Objects.equals(context, COMPARTMENTS_CONTEXT)) {
            return entry.restoreAfterCompartmentGraph();
        } else if (context != null) {
            return entry.restoreAfterCompartmentSubgraph(context);
        } else {
            return entry.restoreAfter();
        }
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
     * direction: mirrored. The attempt is atomic: the target's restore runs first and the
     * sibling entries move between the stacks only after the restore succeeded, so a refused
     * go-to leaves both stacks and the graphs exactly as they were.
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
            if (target.getCompartment() == null) {
                return refuse("the entry has no editing context");
            }
            return refuse("the entry belongs to a different editing context");
        }
        if (undoStack.contains(target)) {
            // Undo direction: every entry of the context from the top down to and including the
            // target moves onto the redo stack. The post-entry state of each moved entry is
            // captured synchronously BEFORE the restore mutates the graphs (the redo of the
            // moved entries re-applies the pre-go-to state), but the entries move only AFTER
            // the restore succeeded, so a refused go-to leaves both stacks unchanged.
            List<Snapshot> moved = new ArrayList<>();
            for (int i = undoStack.size() - 1; i >= 0; i--) {
                Snapshot entry = undoStack.get(i);
                boolean reachedTarget = entry == target;
                if (Objects.equals(effectiveContext, entry.getCompartment())) {
                    entry.setAfterState(new JIPipeGraph(project.getGraph()), new JIPipeGraph(project.getCompartmentGraph()));
                    moved.add(entry);
                }
                if (reachedTarget) {
                    break;
                }
            }
            if (!restorePreState(target)) {
                if (refusalReason == null) {
                    return refuse("the entry could not be restored in this context");
                }
                return false;
            }
            for (Snapshot entry : moved) {
                undoStack.remove(entry);
                redoStack.add(entry);
            }
        } else if (redoStack.contains(target)) {
            // Redo direction: move every entry of the context from the top down to and including
            // the target onto the undo stack, after the restore succeeded
            List<Snapshot> moved = new ArrayList<>();
            for (int i = redoStack.size() - 1; i >= 0; i--) {
                Snapshot entry = redoStack.get(i);
                boolean reachedTarget = entry == target;
                if (Objects.equals(effectiveContext, entry.getCompartment())) {
                    moved.add(entry);
                }
                if (reachedTarget) {
                    break;
                }
            }
            if (!restorePostState(target)) {
                if (refusalReason == null) {
                    return refuse("the entry has no post-entry state to re-apply");
                }
                return false;
            }
            for (Snapshot entry : moved) {
                redoStack.remove(entry);
                undoStack.add(entry);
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
         * Restores the subgraph of the given compartment from the pre-entry state: the nodes of
         * the compartment are synced by UUID against the live graph (a duplicate of each stored
         * node is inserted under the stored UUID, so the entry's state is never aliased by the
         * live graph and later edits of the live node cannot leak into the journal), and the
         * edges with at least one endpoint in the compartment are synced from the compartment's
         * side. Nodes of other compartments are not touched. Fails without mutating anything when
         * the restore would need a cross-compartment neighbor that no longer exists in the live
         * graph.
         *
         * @param compartment the compartment UUID
         * @return if the subgraph was restored
         */
        public boolean restoreCompartmentSubgraph(UUID compartment) {
            return restoreCompartmentSubgraphFrom(graph, compartment);
        }

        /**
         * Restores the subgraph of the given compartment from the captured post-entry state. Fails
         * when the entry was never undone, because no after-state was captured then.
         *
         * @param compartment the compartment UUID
         * @return if the subgraph was restored
         */
        public boolean restoreAfterCompartmentSubgraph(UUID compartment) {
            if (afterGraph == null) {
                return false;
            }
            return restoreCompartmentSubgraphFrom(afterGraph, compartment);
        }

        /**
         * Restores the compartment graph from the pre-entry state: the live compartment graph is
         * replaced with the snapshot's, the node memberships are synced, and the compartment list
         * is rebuilt. The contents of the project graph nodes are never touched. Fails without
         * mutating anything when a snapshot membership references a compartment that the snapshot
         * itself does not contain, or when a live node that the snapshot does not know references
         * a compartment that the restore removes (undoing would hide it).
         *
         * @return if the compartment graph was restored
         */
        public boolean restoreCompartmentGraph() {
            return restoreCompartmentGraphFrom(graph, compartmentGraph);
        }

        /**
         * Restores the compartment graph from the captured post-entry state. Fails when the entry
         * was never undone, because no after-state was captured then.
         *
         * @return if the compartment graph was restored
         */
        public boolean restoreAfterCompartmentGraph() {
            if (afterGraph == null || afterCompartmentGraph == null) {
                return false;
            }
            return restoreCompartmentGraphFrom(afterGraph, afterCompartmentGraph);
        }

        /**
         * Scoped restore of one compartment's subgraph, shared by the pre-entry and post-entry
         * variants.
         *
         * @param snapshotGraph the stored state to restore from
         * @param compartment   the compartment UUID
         * @return if the subgraph was restored
         */
        private boolean restoreCompartmentSubgraphFrom(JIPipeGraph snapshotGraph, UUID compartment) {
            JIPipeProject project = historyJournal.getProject();
            JIPipeGraph liveGraph = project.getGraph();

            // Refusal check: every cross-compartment neighbor that a snapshot edge needs must
            // still exist in the live graph. Nothing is mutated before this check passes.
            for (Map.Entry<JIPipeDataSlot, JIPipeDataSlot> edge : snapshotGraph.getSlotEdges()) {
                boolean sourceInside = compartment.equals(snapshotGraph.getCompartmentUUIDOf(edge.getKey().getNode()));
                boolean targetInside = compartment.equals(snapshotGraph.getCompartmentUUIDOf(edge.getValue().getNode()));
                if (sourceInside == targetInside) {
                    continue;
                }
                JIPipeGraphNode outsideNode = sourceInside ? edge.getValue().getNode() : edge.getKey().getNode();
                if (liveGraph.getNodeByUUID(snapshotGraph.getUUIDOf(outsideNode)) == null) {
                    return historyJournal.refuse("the change affects a node in another compartment that has since been removed");
                }
            }

            // Node sync: a duplicate of every snapshot node of the compartment is inserted under
            // the snapshot's UUID (the entry's stored state stays immutable: the live graph never
            // aliases it, so edits made after the restore cannot resurface on a later restore),
            // and nodes the snapshot does not know are removed
            for (JIPipeGraphNode snapshotNode : new ArrayList<>(snapshotGraph.getNodesWithinCompartment(compartment))) {
                UUID uuid = snapshotGraph.getUUIDOf(snapshotNode);
                JIPipeGraphNode liveNode = liveGraph.getNodeByUUID(uuid);
                if (liveNode != null) {
                    liveGraph.removeNode(liveNode, false);
                }
                liveGraph.insertNode(uuid, snapshotNode.getInfo().duplicate(snapshotNode), compartment);
            }
            for (JIPipeGraphNode liveNode : new ArrayList<>(liveGraph.getNodesWithinCompartment(compartment))) {
                if (snapshotGraph.getNodeByUUID(liveGraph.getUUIDOf(liveNode)) == null) {
                    liveGraph.removeNode(liveNode, false);
                }
            }

            // Edge sync from the compartment's side: connect missing edges, disconnect extra ones
            Set<EdgeKey> desired = new HashSet<>();
            for (Map.Entry<JIPipeDataSlot, JIPipeDataSlot> edge : snapshotGraph.getSlotEdges()) {
                if (isEdgeEndpointInCompartment(snapshotGraph, edge, compartment)) {
                    desired.add(EdgeKey.of(snapshotGraph, edge.getKey(), edge.getValue()));
                }
            }
            Set<EdgeKey> current = new HashSet<>();
            for (Map.Entry<JIPipeDataSlot, JIPipeDataSlot> edge : liveGraph.getSlotEdges()) {
                if (isEdgeEndpointInCompartment(liveGraph, edge, compartment)) {
                    current.add(EdgeKey.of(liveGraph, edge.getKey(), edge.getValue()));
                }
            }
            for (Map.Entry<JIPipeDataSlot, JIPipeDataSlot> edge : new ArrayList<>(liveGraph.getSlotEdges())) {
                if (!isEdgeEndpointInCompartment(liveGraph, edge, compartment)) {
                    continue;
                }
                if (desired.contains(EdgeKey.of(liveGraph, edge.getKey(), edge.getValue()))) {
                    continue;
                }
                liveGraph.disconnect(liveGraph.getConnection(edge.getKey(), edge.getValue()), false);
            }
            for (Map.Entry<JIPipeDataSlot, JIPipeDataSlot> edge : snapshotGraph.getSlotEdges()) {
                if (!isEdgeEndpointInCompartment(snapshotGraph, edge, compartment)) {
                    continue;
                }
                if (current.contains(EdgeKey.of(snapshotGraph, edge.getKey(), edge.getValue()))) {
                    continue;
                }
                JIPipeDataSlot source = resolveSlot(liveGraph, snapshotGraph, edge.getKey());
                JIPipeDataSlot target = resolveSlot(liveGraph, snapshotGraph, edge.getValue());
                if (source == null || target == null) {
                    continue;
                }
                liveGraph.connect(source, target);
            }

            // The node sync replaced node instances, so the compartment output references may
            // point at instances that are no longer in the live graph: drop them and let the
            // project re-match them against the surviving nodes
            for (JIPipeProjectCompartment projectCompartment : project.getCompartments().values()) {
                boolean remap = false;
                for (JIPipeProjectCompartmentOutput outputNode : new ArrayList<>(projectCompartment.getOutputNodes().values())) {
                    if (liveGraph.getUUIDOf(outputNode) == null) {
                        projectCompartment.getOutputNodes().values().remove(outputNode);
                        remap = true;
                    }
                }
                if (remap) {
                    project.updateCompartmentOutputs(projectCompartment);
                }
            }
            return true;
        }

        /**
         * Scoped restore of the compartment graph, shared by the pre-entry and post-entry
         * variants.
         *
         * @param snapshotGraph            the stored project graph state, whose memberships are synced
         * @param snapshotCompartmentGraph the stored compartment graph state to apply
         * @return if the compartment graph was restored
         */
        private boolean restoreCompartmentGraphFrom(JIPipeGraph snapshotGraph, JIPipeGraph snapshotCompartmentGraph) {
            JIPipeProject project = historyJournal.getProject();
            JIPipeGraph liveGraph = project.getGraph();

            // Refusal check: a membership that references a compartment the snapshot itself does
            // not contain cannot be restored
            for (JIPipeGraphNode snapshotNode : snapshotGraph.getGraphNodes()) {
                UUID snapshotCompartment = snapshotGraph.getCompartmentUUIDOf(snapshotNode);
                if (snapshotCompartment != null && snapshotCompartmentGraph.getNodeByUUID(snapshotCompartment) == null) {
                    return historyJournal.refuse("the change references a compartment that has since been removed");
                }
            }

            // Refusal check: a live node that the snapshot does not know and whose compartment
            // the restore removes would keep its membership into the removed compartment (the
            // membership sync below skips nodes the snapshot does not know), so it would vanish
            // from every editing context while the restore reports success
            for (JIPipeGraphNode liveNode : liveGraph.getGraphNodes()) {
                if (snapshotGraph.getNodeByUUID(liveGraph.getUUIDOf(liveNode)) != null) {
                    continue;
                }
                UUID liveCompartment = liveGraph.getCompartmentUUIDOf(liveNode);
                if (liveCompartment != null && snapshotCompartmentGraph.getNodeByUUID(liveCompartment) == null) {
                    JIPipeGraphNode compartmentNode = project.getCompartmentGraph().getNodeByUUID(liveCompartment);
                    String compartmentName = compartmentNode != null ? compartmentNode.getDisplayName() : liveCompartment.toString();
                    return historyJournal.refuse("undoing this would hide nodes that were added into compartment '"
                            + compartmentName + "' afterwards; undo those changes first");
                }
            }

            // The compartment graph change runs the project's compartment visibility maintenance,
            // which must not evaluate the intermediate state where the compartment graph is
            // already restored but the memberships are not: defer it and rebuild once at the end
            project.runWithDeferredCompartmentMaintenance(() -> {
                project.getCompartmentGraph().replaceWith(new JIPipeGraph(snapshotCompartmentGraph));
                for (JIPipeGraphNode liveNode : new ArrayList<>(liveGraph.getGraphNodes())) {
                    UUID uuid = liveGraph.getUUIDOf(liveNode);
                    JIPipeGraphNode snapshotNode = snapshotGraph.getNodeByUUID(uuid);
                    if (snapshotNode == null) {
                        continue;
                    }
                    UUID snapshotCompartment = snapshotGraph.getCompartmentUUIDOf(snapshotNode);
                    if (!Objects.equals(snapshotCompartment, liveGraph.getCompartmentUUIDOf(liveNode))) {
                        liveGraph.moveNodeToCompartment(uuid, snapshotCompartment);
                    }
                }
            });
            project.rebuildCompartmentsFromGraph();
            return true;
        }

        /**
         * Returns true if at least one endpoint of the edge is owned by a node of the compartment
         */
        private static boolean isEdgeEndpointInCompartment(JIPipeGraph graph, Map.Entry<JIPipeDataSlot, JIPipeDataSlot> edge, UUID compartment) {
            return compartment.equals(graph.getCompartmentUUIDOf(edge.getKey().getNode()))
                    || compartment.equals(graph.getCompartmentUUIDOf(edge.getValue().getNode()));
        }

        /**
         * Resolves the live counterpart of a snapshot slot: the owning node is matched by UUID,
         * then the slot by name among that node's input or output slots. Returns null if the node
         * or the slot does not exist in the live graph.
         */
        private JIPipeDataSlot resolveSlot(JIPipeGraph liveGraph, JIPipeGraph snapshotGraph, JIPipeDataSlot snapshotSlot) {
            UUID nodeUuid = snapshotGraph.getUUIDOf(snapshotSlot.getNode());
            JIPipeGraphNode liveNode = liveGraph.getNodeByUUID(nodeUuid);
            if (liveNode == null) {
                return null;
            }
            if (snapshotSlot.isOutput()) {
                return liveNode.getOutputSlotMap().get(snapshotSlot.getName());
            } else {
                return liveNode.getInputSlotMap().get(snapshotSlot.getName());
            }
        }

        /**
         * Identifies an edge independently of the graph instance: the UUID of the source node, the
         * source slot name, the UUID of the target node, and the target slot name
         */
        private record EdgeKey(UUID sourceNode, String sourceSlot, UUID targetNode, String targetSlot) {
            public static EdgeKey of(JIPipeGraph graph, JIPipeDataSlot source, JIPipeDataSlot target) {
                return new EdgeKey(graph.getUUIDOf(source.getNode()), source.getName(),
                        graph.getUUIDOf(target.getNode()), target.getName());
            }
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
