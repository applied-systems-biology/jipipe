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

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.api.history.diff.JIPipeGraphDelta;
import org.hkijena.jipipe.api.history.diff.JIPipeGraphDiffer;
import org.hkijena.jipipe.api.history.diff.JIPipeGraphElementChange;
import org.hkijena.jipipe.api.history.diff.JIPipeProjectDelta;
import org.hkijena.jipipe.api.nodes.JIPipeGraph;
import org.hkijena.jipipe.api.nodes.JIPipeGraphNode;
import org.hkijena.jipipe.api.parameters.JIPipeParameterCollection;
import org.hkijena.jipipe.api.project.JIPipeProject;
import org.hkijena.jipipe.utils.json.JsonUtils;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

/**
 * Coalesces per-node bursts of parameter changes into journal entries (wave C2). Every node
 * of the project graph is subscribed (the find panel's mechanism: register on graph change,
 * unsubscribe when the node leaves), and a burst of
 * {@link JIPipeParameterCollection.ParameterChangedEvent}s of one node becomes ONE entry:
 * the node's pre-burst serialized state is pinned when the burst opens, the flush is
 * debounced ({@link #PARAMETER_BURST_DEBOUNCE_MS}, rescheduled on every further event), and
 * the flush records the whole burst as a single "Change parameters of node" entry via the
 * journal's {@code recordDelta} API - so one spinner drag or one dialog session is exactly
 * one undo step. Concurrent bursts (a multi-node dialog) stay separate: the bursts are per
 * node.
 * <p>
 * The pre-burst state comes from a per-node cache that is captured when the node is
 * subscribed and refreshed with the after-state of every flush: a parameter event fires
 * AFTER the parameter write, so the event alone cannot deliver the pre-burst state. At the
 * flush the structural fields of the pinned before-tree (compartment, alias, slot
 * configuration, node metadata, visibility stamp) are synced to the live node, so the entry
 * is a PURE parameter delta: an undo reverts the parameters but leaves compartment moves,
 * visibility changes, and slot edits of the burst window alone (those are journaled as
 * their own structural entries). The cache has one explicit staleness window: a parameter
 * write that fires no event (a direct setter call) between a cache refresh and the next
 * burst open is folded into that burst's delta, or is never recorded if no burst follows.
 * <p>
 * Concurrency: the executor scheduler dispatches fired flushes onto the EDT, so every
 * coalescer-driven journal step (recordDelta, the pending-entry close, the
 * HistoryChangedEvent) serializes with the EDT-driven undo, redo, restore, and graph
 * mutations, and the Swing dock receives its events on the event dispatch thread. The
 * coalescer's own mutating paths (the flush body, the subscription sync) are additionally
 * guarded by its monitor as the defense for non-EDT graph-event sources.
 * <p>
 * Parameter events fired while the journal itself applies a delta ({@code isApplying()}) are
 * ignored (echo suppression): the apply must not record entries of its own. The same holds
 * for the threads inside {@link #runWithoutRecording}: the agent's {@code set_parameter}
 * wraps its write, so its pending attributed entry alone records the change and the
 * coalescer does not duplicate it (other parameter listeners, the find panel, keep hearing
 * the write).
 * <p>
 * The flush is also forced before every journal interaction (undo, redo, restore, manual
 * snapshot, via the journal's flush hook) and by the save funnel, both wired by
 * {@link org.hkijena.jipipe.api.project.JIPipeProject}, which owns the coalescer next to the
 * journal. One coalescer per project: a second one must only be attached (headless tests)
 * after the first is {@link #close()}d.
 * <p>
 * Accepted limitation: parameter writes that bypass the parameter system (direct
 * {@code setCustomName} calls of a few internal code paths) fire no event and are not
 * captured; renames through the parameter system (the key {@code jipipe:node:name}, the path
 * every parameter editor uses) are captured like any parameter change.
 */
public class JIPipeParameterJournalCoalescer {

    /**
     * The debounce window of a parameter burst in milliseconds: the flush runs once the node
     * went this long without a parameter event. A constant, deliberately NOT a settings
     * entry (the history settings sheet is user-facing; the debounce is an implementation
     * detail of the coalescing).
     */
    public static final int PARAMETER_BURST_DEBOUNCE_MS = 750;

    /**
     * The structural fields of a serialized node (everything {@link JIPipeGraphNode#toJson}
     * writes before the parameters). They are synced from the live node when a burst is
     * flushed, so the recorded delta carries only parameter changes.
     */
    private static final Set<String> STRUCTURAL_FIELDS = Set.of(
            "jipipe:graph-compartment",
            "jipipe:alias-id",
            "jipipe:slot-configuration",
            "jipipe:metadata-v1",
            "jipipe:node-info-id",
            JIPipeGraphDiffer.VISIBLE_COMPARTMENTS_FIELD);

    private final JIPipeProject project;
    private final JIPipeProjectHistoryJournal journal;
    private final JIPipeParameterBurstScheduler scheduler;
    private final Map<JIPipeGraphNode, NodeParameterListener> parameterListeners = new LinkedHashMap<>();
    private final Map<JIPipeGraphNode, JsonNode> preStateJson = new LinkedHashMap<>();
    private final Map<UUID, Burst> bursts = new LinkedHashMap<>();
    private final JIPipeGraph.GraphChangedEventListener graphListener = this::onGraphChanged;
    /**
     * The per-thread recording suppression depth (reentrant): while it is positive on a
     * thread, parameter events on that thread open no burst (the agent's set_parameter wraps
     * its write, so the pending attributed entry alone records the change). The flush check
     * reads the depth of the flushing thread; with the EDT dispatch the wrapped write and
     * the timer flush share the EDT thread, and the wrapped write is short, so a flush
     * attempt while suppressed is the rare defensive path.
     */
    private final ThreadLocal<Integer> suppressionDepth = ThreadLocal.withInitial(() -> 0);
    private boolean closed = false;

    /**
     * Creates the coalescer and subscribes it to the project graph.
     *
     * @param project   the project
     * @param journal   the project history journal the entries are recorded into
     * @param scheduler the burst scheduler (the daemon executor in production)
     */
    public JIPipeParameterJournalCoalescer(JIPipeProject project, JIPipeProjectHistoryJournal journal,
                                           JIPipeParameterBurstScheduler scheduler) {
        this.project = project;
        this.journal = journal;
        this.scheduler = scheduler;
        project.getGraph().getGraphChangedEventEmitter().subscribe(graphListener);
        updateSubscriptions();
    }

    /**
     * Runs the operation with burst recording suppressed on the calling thread (reentrant:
     * nested calls stack). While the operation runs, parameter events on the thread open no
     * burst and a flush attempt behaves like the during-apply path (skip, keep the burst,
     * re-arm) - with the wrap in place the burst should never open, because the events that
     * would open it are the suppressed ones. This is a COALESCER-ONLY suppression: other
     * parameter listeners (the find panel) keep hearing the writes, and the journal keeps
     * recording through its own APIs. The agent's {@code set_parameter} wraps its write, so
     * the pending attributed entry alone records the change (no "Change parameters of node"
     * duplicate).
     *
     * @param operation the operation to run without burst recording
     */
    public void runWithoutRecording(Runnable operation) {
        suppressionDepth.set(suppressionDepth.get() + 1);
        try {
            operation.run();
        } finally {
            suppressionDepth.set(suppressionDepth.get() - 1);
        }
    }

    /**
     * True if burst recording is suppressed on the current thread (the reentrant depth) or
     * the journal is applying a delta (echo suppression).
     *
     * @return if parameter events must not open bursts right now
     */
    private boolean isRecordingSuppressed() {
        return suppressionDepth.get() > 0 || journal.isApplying();
    }

    /**
     * Flushes every open burst (one entry per node, in burst order). The body of the
     * journal's flush hook (undo, redo, restore, manual snapshot) and of the project's save
     * funnel. A no-op on a closed coalescer. A burst whose flush is skipped during a journal
     * apply or a recording suppression ({@link #flushNode}) stays open and re-arms its
     * timer; it does not block the other bursts of this call.
     */
    public synchronized void flushAll() {
        if (closed) {
            return;
        }
        for (UUID nodeUuid : new ArrayList<>(bursts.keySet())) {
            flushNode(nodeUuid);
        }
    }

    /**
     * Flushes the open burst of one node: records the burst as one entry, or discards it
     * when nothing changed (the values were written back) or the node is gone (it was
     * deleted mid-burst: the removing change's before-state already contains the parameter
     * values, so nothing is lost). A null {@code recordDelta} result (the journal refused or
     * is disabled) discards the burst silently. A no-op when the node has no open burst or
     * the coalescer is closed.
     * <p>
     * The whole body runs under the coalescer monitor: consuming the burst, capturing the
     * after-state, and refreshing the pre-state cache are ONE atomic step, so a parameter
     * event landing mid-flush either joins the burst (before the consumption) or opens the
     * next burst pinned to exactly this flush's after-state (after the cache refresh) - it
     * can never pin a cache that predates this flush. While the journal applies a delta, or
     * while burst recording is suppressed on the flushing thread ({@link #runWithoutRecording}),
     * the flush is SKIPPED but the burst is KEPT and its timer re-armed: a delta validated
     * against the transient state of an apply could be wrong (the burst's node may be being
     * replaced), so the burst flushes, debounced, once the cause completed. With the
     * suppression wrap in place the burst should never open, so that half is the defensive
     * path.
     *
     * @param nodeUuid the UUID of the node
     */
    public void flushNode(UUID nodeUuid) {
        if (nodeUuid == null) {
            return;
        }
        synchronized (this) {
            if (closed) {
                return;
            }
            Burst burst = bursts.remove(nodeUuid);
            if (burst == null) {
                return;
            }
            // The burst is consumed: its scheduled flush must not run again
            scheduler.cancel(nodeUuid);
            if (isRecordingSuppressed()) {
                // Skip during a journal apply or a recording suppression, but KEEP the burst
                // and re-arm its timer (the flush retries, debounced, once the cause
                // completed). With the suppression wrap in place the burst should never
                // open, so this is the defensive path
                bursts.put(nodeUuid, burst);
                scheduler.schedule(nodeUuid, burst.flushRunnable, PARAMETER_BURST_DEBOUNCE_MS);
                return;
            }
            JIPipeGraphNode node = project.getGraph().getNodeByUUID(nodeUuid);
            if (node == null) {
                // The node was deleted mid-burst: no after-state exists, the burst dies
                // silently (the removing change's before-state holds the parameter values)
                return;
            }
            JsonNode afterJson = captureNodeJson(node);
            // The after-state is the pre-burst state of the node's NEXT burst (atomic with
            // the consumption above)
            preStateJson.put(node, afterJson);
            JsonNode beforeJson = buildBeforeJson(burst.beforeJson, afterJson);
            if (beforeJson.equals(afterJson)) {
                // The values were written back: nothing changed, no entry
                return;
            }
            JIPipeGraphElementChange change = new JIPipeGraphElementChange(
                    JIPipeGraphElementChange.Type.Changed,
                    JIPipeGraphElementChange.ElementKind.Node,
                    nodeUuid.toString(),
                    beforeJson,
                    afterJson);
            JIPipeProjectDelta delta = new JIPipeProjectDelta(
                    new JIPipeGraphDelta(List.of(change), List.of()),
                    new JIPipeGraphDelta(List.of(), List.of()));
            String description = "Changed the parameters: " + String.join(", ", burst.keys);
            // A null result (refused or journaling disabled) discards the burst silently
            journal.recordDelta(delta,
                    "Change parameters of node " + node.getDisplayName(),
                    description,
                    JIPipe.RESOURCES.getIcon16("actions/edit.png"),
                    node.getCompartmentUUIDInParentGraph());
        }
    }

    /**
     * Closes the coalescer: cancels the pending flushes, unsubscribes every node and the
     * graph, and drops the open bursts. Called when the owning project is disposed (the
     * journal dies with it, so the bursts are dropped, not flushed).
     */
    public synchronized void close() {
        if (closed) {
            return;
        }
        closed = true;
        for (Map.Entry<JIPipeGraphNode, NodeParameterListener> entry : new LinkedHashMap<>(parameterListeners).entrySet()) {
            entry.getKey().getParameterChangedEventEmitter().unsubscribe(entry.getValue());
        }
        parameterListeners.clear();
        preStateJson.clear();
        for (UUID nodeUuid : new ArrayList<>(bursts.keySet())) {
            scheduler.cancel(nodeUuid);
        }
        bursts.clear();
        project.getGraph().getGraphChangedEventEmitter().unsubscribe(graphListener);
    }

    /**
     * Reacts to a project graph change by syncing the per-node parameter subscriptions: new
     * nodes are subscribed, nodes that left the graph are unsubscribed (the find panel's
     * mechanism; without the unsubscribe, an undo that re-adds the SAME node instance would
     * subscribe it twice and double every parameter event).
     */
    private void onGraphChanged(JIPipeGraph.GraphChangedEvent event) {
        updateSubscriptions();
    }

    /**
     * Syncs the per-node parameter subscriptions with the project graph's live nodes. A newly
     * subscribed node's pre-burst state is captured immediately (it is the state the node
     * entered the graph with, the before-state of its first burst).
     * <p>
     * Runs under the coalescer monitor: graph events can arrive from non-EDT sources while
     * the timer flush or the closing thread touches the same maps, and the subscriber
     * registry must never be mutated by two threads at once (the subscribe and unsubscribe
     * calls emit nothing, so no re-entrancy arises).
     */
    private synchronized void updateSubscriptions() {
        if (closed) {
            return;
        }
        Set<JIPipeGraphNode> liveNodes = new HashSet<>(project.getGraph().getGraphNodes());
        for (JIPipeGraphNode node : liveNodes) {
            if (parameterListeners.containsKey(node)) {
                continue;
            }
            NodeParameterListener listener = new NodeParameterListener(node);
            parameterListeners.put(node, listener);
            node.getParameterChangedEventEmitter().subscribeWeak(listener);
            preStateJson.put(node, JsonUtils.toJsonNode(node));
        }
        for (JIPipeGraphNode node : new ArrayList<>(parameterListeners.keySet())) {
            if (!liveNodes.contains(node)) {
                NodeParameterListener listener = parameterListeners.remove(node);
                if (listener != null) {
                    node.getParameterChangedEventEmitter().unsubscribe(listener);
                }
                preStateJson.remove(node);
            }
        }
    }

    /**
     * Handles one parameter event of one node: the first event of a burst pins the node's
     * pre-burst state (the cache) and schedules the flush; every further event only records
     * the key and reschedules the flush (the debounce). Events fired while the journal
     * applies a delta are ignored (echo suppression).
     *
     * @param node  the node whose parameter changed
     * @param event the event
     */
    private void onNodeParameterChanged(JIPipeGraphNode node, JIPipeParameterCollection.ParameterChangedEvent event) {
        if (closed) {
            return;
        }
        UUID nodeUuid = project.getGraph().getUUIDOf(node);
        if (nodeUuid == null) {
            return;
        }
        boolean first;
        Runnable flushRunnable;
        synchronized (this) {
            if (closed) {
                return;
            }
            if (isRecordingSuppressed()) {
                // Echo suppression (the journal's own applies fire the same events) and
                // recording suppression (the agent's wrapped parameter write). Checked under
                // the monitor so the pin decision below is atomic with it
                return;
            }
            Burst burst = bursts.get(nodeUuid);
            first = burst == null;
            if (first) {
                // Pin the pre-burst state: the event fires after the parameter write, so the
                // live node already carries the first written value; the cache holds the
                // state before the burst (captured at subscribe or at the previous flush)
                JsonNode preState = preStateJson.get(node);
                if (preState == null) {
                    preState = JsonUtils.toJsonNode(node);
                }
                burst = new Burst(preState, nodeUuid);
                bursts.put(nodeUuid, burst);
            }
            burst.keys.add(event.getKey());
            flushRunnable = burst.flushRunnable;
        }
        if (first) {
            scheduler.schedule(nodeUuid, flushRunnable, PARAMETER_BURST_DEBOUNCE_MS);
        } else {
            // Reschedule: cancel the pending flush and schedule it anew (the debounce)
            scheduler.cancel(nodeUuid);
            scheduler.schedule(nodeUuid, flushRunnable, PARAMETER_BURST_DEBOUNCE_MS);
        }
    }

    /**
     * Builds the before-tree of a recorded burst: a copy of the fresh after-state whose
     * parameter fields (every field that is not a structural one) are replaced by the pinned
     * pre-burst values. The structural fields stay at their live values, so the delta is a
     * pure parameter change: an undo reverts the parameters but keeps the compartment, the
     * alias, the slot configuration, the node metadata, and the visibility set of the live
     * node (structural changes of the burst window are journaled as their own entries).
     *
     * @param preState the pinned pre-burst state of the node
     * @param after    the fresh after-state of the node
     * @return the before-tree
     */
    private static JsonNode buildBeforeJson(JsonNode preState, JsonNode after) {
        ObjectNode before = after.deepCopy();
        List<String> fieldNames = new ArrayList<>();
        preState.fieldNames().forEachRemaining(fieldNames::add);
        for (String fieldName : fieldNames) {
            if (STRUCTURAL_FIELDS.contains(fieldName)) {
                continue;
            }
            before.set(fieldName, preState.get(fieldName).deepCopy());
        }
        return before;
    }

    /**
     * Captures the serialized JSON of one node in the EXACT form the graph state uses: the
     * node serialization with the visibility set stamped into it (the
     * {@code jipipe:visible-compartments} field, absent for an empty set), so the after
     * trees of recorded entries behave exactly like the trees of a diff-recorded entry (an
     * undo restores the stamped visibility set instead of clearing it).
     *
     * @param node the node
     * @return the serialized node JSON
     */
    private JsonNode captureNodeJson(JIPipeGraphNode node) {
        JsonNode json = JsonUtils.toJsonNode(node);
        Set<UUID> visibilitySet = project.getGraph().getVisibleCompartmentUUIDsOf(node);
        if (visibilitySet == null || visibilitySet.isEmpty()) {
            return json;
        }
        ObjectNode copy = json.deepCopy();
        ArrayNode array = JsonUtils.getObjectMapper().createArrayNode();
        for (UUID uuid : new TreeSet<>(visibilitySet)) {
            array.add(uuid.toString());
        }
        copy.set(JIPipeGraphDiffer.VISIBLE_COMPARTMENTS_FIELD, array);
        return copy;
    }

    /**
     * The per-node parameter listener: knows its node (the event alone does not identify the
     * node: a sub-collection's event is re-emitted by the node's emitter with the original
     * source) and hands the event to the coalescer. Held strongly by the coalescer, so the
     * emitter's weak subscription stays alive.
     */
    private class NodeParameterListener implements JIPipeParameterCollection.ParameterChangedEventListener {

        private final JIPipeGraphNode node;

        private NodeParameterListener(JIPipeGraphNode node) {
            this.node = node;
        }

        @Override
        public void onParameterChanged(JIPipeParameterCollection.ParameterChangedEvent event) {
            onNodeParameterChanged(node, event);
        }
    }

    /**
     * The state of one open burst: the pinned pre-burst state of the node, the parameter keys
     * seen during the burst (the entry description lists them), and the flush runnable (one
     * per burst: a reschedule re-arms the same runnable).
     */
    private final class Burst {

        private final JsonNode beforeJson;
        private final UUID nodeUuid;
        private final Set<String> keys = new LinkedHashSet<>();
        private final Runnable flushRunnable;

        private Burst(JsonNode beforeJson, UUID nodeUuid) {
            this.beforeJson = beforeJson;
            this.nodeUuid = nodeUuid;
            this.flushRunnable = () -> flushNode(nodeUuid);
        }
    }
}
