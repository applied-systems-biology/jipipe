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

package org.hkijena.jipipe.api.history.persistent;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.NullNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.api.JIPipeProgressInfo;
import org.hkijena.jipipe.api.history.diff.JIPipeGraphDelta;
import org.hkijena.jipipe.api.history.diff.JIPipeGraphDiffer;
import org.hkijena.jipipe.api.history.diff.JIPipeGraphElementChange;
import org.hkijena.jipipe.api.history.diff.JIPipeGraphState;
import org.hkijena.jipipe.api.history.diff.JIPipeProjectDelta;
import org.hkijena.jipipe.api.history.diff.JIPipeProjectState;
import org.hkijena.jipipe.api.notifications.JIPipeNotificationInbox;
import org.hkijena.jipipe.api.project.JIPipeProject;
import org.hkijena.jipipe.api.project.jipx.JIPipeProjectParts;
import org.hkijena.jipipe.api.validation.JIPipeValidationReport;
import org.hkijena.jipipe.api.validation.JIPipeValidationReportContext;
import org.hkijena.jipipe.utils.json.JsonUtils;

import java.io.IOException;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;

/**
 * The selective restore engine of the persistent document history (wave D, #1419):
 * assembles deltas from a snapshot's persisted objects and applies them through the
 * diff engine ({@link JIPipeGraphDiffer}), plus the restore into a fresh project.
 * This is the headless core of the time machine; the dialog (the caller) queues the
 * pre-restore snapshot into the store and applies the returned delta through
 * {@code JIPipeProjectHistoryJournal.applyDocumentJump}.
 *
 * <h2>Delta direction</h2>
 * Every delta this class builds is in the direction the session journal's {@code
 * diffToCurrent} renders (the plan pairs the two): the BEFORE-state is the
 * snapshot's state, the AFTER-state is the live state. The forward direction
 * re-asserts the live state; the INVERSE direction ({@code forward = false})
 * applies the snapshot's state - which is exactly what {@code
 * applyDocumentJump} does. A delta against the unchanged live project is empty.
 *
 * <h2>Validation contract (fail-closed)</h2>
 * Every delta is {@link JIPipeGraphDiffer#validate(JIPipeProjectState,
 * JIPipeProjectDelta, boolean)}-checked against the live capture in the direction
 * it is applied (inverse) before it is returned; a refusal (a corrupted or
 * incoherent snapshot, or a selection the fold cannot make sound) throws an
 * {@link IllegalStateException} carrying the validator's string, and nothing is
 * applied. Before that, every node change whose before-tree is non-null (the
 * trees the inverse apply deserializes) is checked against the node registry: an
 * unknown {@code jipipe:node-info-id} refuses with the pinned {@link
 * #UNKNOWN_NODE_TYPE_REFUSAL} at BUILD time, so a snapshot written by an
 * environment with an extension this JIPipe lacks cannot surface as a
 * mid-apply deserialization failure; a selection that excludes the broken node
 * never trips the check (the selective restore around it keeps working). The
 * snapshot's integrity is verified on the way in: the tree document must hash to
 * the entry's tree hash, and every object must hash to the hash its tree path
 * references. {@link #restoreIntoNewProject} verifies its result the same way:
 * the reload path silently skips unknown node types, so the reloaded project
 * must diff empty against the assembled snapshot state.
 *
 * <h2>Selection semantics</h2>
 * A selection delta carries only the selected elements; unselected elements stay
 * as the live project has them. The edge contract completes this:
 * <ul>
 * <li><b>Removed nodes take their live edges.</b> A selected node that the restore
 * removes (it exists only in the live project) cannot leave its incident live
 * edges behind: an edge cannot outlive its endpoint, and without them the folded
 * state would be structurally unsound. The incident live edges are part of the
 * delta (the apply removes the node through the graph primitives, which
 * disconnects them - the same event parity a user deletion has).</li>
 * <li><b>Restored nodes get their edges back only if the edges are selected.</b>
 * A selected node that the restore re-inserts (it exists only in the snapshot)
 * comes back WITHOUT its snapshot edges unless they are selected too; the
 * unselected ones are the dangling edges ({@link #danglingEdgeKeys}), which the
 * dialog warns about before applying.</li>
 * <li><b>The compartment orphan refusal is reachable only through an incoherent
 * selection.</b> The differ's pinned "would hide nodes ..." refusal triggers when
 * the delta removes a compartment while a folded project-graph node is still its
 * member. For a coherent snapshot that can only happen when the selection removes
 * a compartment whose live member nodes are NOT selected ("unselected elements
 * stay as live has them" is impossible there: their compartment would vanish), so
 * the builder fails closed with the validator's string. A well-formed selection
 * either includes those members or drops the compartment from the selection.</li>
 * <li><b>An edge whose endpoints are not restored is refused.</b> Selecting an
 * edge that exists only in the snapshot while selecting neither endpoint (and the
 * endpoints not being live) folds to a state with a dangling edge; the structural
 * check refuses (fail-closed, the generic refusal string).</li>
 * </ul>
 * <p>
 * The {@link Selection}'s document paths are carried for the caller: the pinned
 * {@code jipipe-graph-delta} envelope has no document section, so a selection
 * delta covers the graph elements; whole-document parts are part of the restore
 * into a new project ({@link #restoreIntoNewProject}), not of the jump.
 */
public class JIPipeSnapshotRestorer {

    /**
     * The pinned refusal prefix of an entry whose snapshot cannot be loaded (no
     * materialized content and no IO root, missing or corrupt files, a hash
     * mismatch, or a reassembly that is not coherent). Documented on every method
     * that resolves an entry's content.
     */
    public static final String CANNOT_LOAD_REFUSAL = "the entry's snapshot cannot be loaded from the document history";

    /**
     * The pinned refusal prefix of a delta whose before-trees (the trees the
     * inverse apply deserializes) reference a node type that is not known to this
     * JIPipe. Surfaced at BUILD time by {@link #diffAgainstLive} and {@link
     * #buildSelectionDelta}, before the caller can queue or apply anything.
     */
    public static final String UNKNOWN_NODE_TYPE_REFUSAL = "the entry's snapshot holds a node of a type that is not known to this JIPipe";

    private final JIPipePersistentHistory store;

    /**
     * Creates a restorer over the given store (the project's own persistent
     * history). The store resolves an entry's content from memory, falling back to
     * the workspace files on disk for a store loaded from a container manifest.
     *
     * @param store the store holding (or backing) the snapshots
     */
    public JIPipeSnapshotRestorer(JIPipePersistentHistory store) {
        this.store = Objects.requireNonNull(store, "store");
    }

    /**
     * The full snapshot-vs-live delta (both graphs): the delta from the snapshot's
     * assembled state to the current live state, in the direction documented on the
     * class (before = the snapshot, after = the live state; the document jump
     * applies the inverse). An entry whose snapshot equals the live state yields an
     * empty delta.
     *
     * @param project the live project
     * @param entry   the persistent history entry to diff against the live state
     * @return the delta
     * @throws IllegalStateException with the {@link #UNKNOWN_NODE_TYPE_REFUSAL} prefix
     *                               when a before-tree of the delta carries a node
     *                               info id unknown to this JIPipe (build-time, before
     *                               any caller side effect), with the {@link
     *                               #CANNOT_LOAD_REFUSAL} prefix when the entry's
     *                               tree/objects cannot be loaded, and with the
     *                               validator's string when the assembled delta does
     *                               not validate against the live capture (a
     *                               corrupted snapshot; fail-closed)
     */
    public JIPipeProjectDelta diffAgainstLive(JIPipeProject project, JIPipePersistentHistoryEntry entry) {
        Objects.requireNonNull(project, "project");
        JIPipeSnapshotContent content = contentOf(entry);
        JIPipeProjectState liveState = JIPipeProjectState.capture(project);
        JIPipeProjectDelta delta = new JIPipeProjectDelta(
                JIPipeGraphDiffer.diff(assembleGraphState(content, "graph"), liveState.getGraph()),
                JIPipeGraphDiffer.diff(assembleGraphState(content, "compartment-graph"), liveState.getCompartmentGraph()));
        return validated(delta, liveState, entry);
    }

    /**
     * The delta of the selected elements only; unselected elements stay as the live
     * project has them. Built from the full snapshot-vs-live delta, restricted to
     * the selection, plus the edge contract documented on the class (the live edges
     * of removed nodes are included; the snapshot edges of re-inserted nodes are
     * not - they are the dangling edges). The selection's document paths are not
     * part of the delta envelope (see the class Javadoc).
     *
     * @param project   the live project
     * @param entry     the persistent history entry to restore from
     * @param selection the selected elements
     * @return the delta
     * @throws IllegalStateException with the {@link #UNKNOWN_NODE_TYPE_REFUSAL} prefix
     *                               when a selected before-tree carries a node info id
     *                               unknown to this JIPipe (build-time, before any
     *                               caller side effect; a selection that excludes the
     *                               broken node never trips the check), with the
     *                               {@link #CANNOT_LOAD_REFUSAL} prefix when the
     *                               entry's tree/objects cannot be loaded, and with
     *                               the validator's string when the selection cannot
     *                               be made sound (the compartment orphan refusal for
     *                               a compartment removal without its members, the
     *                               structural refusal for an edge without restorable
     *                               endpoints; fail-closed)
     */
    public JIPipeProjectDelta buildSelectionDelta(JIPipeProject project, JIPipePersistentHistoryEntry entry, Selection selection) {
        Objects.requireNonNull(project, "project");
        Objects.requireNonNull(selection, "selection");
        JIPipeSnapshotContent content = contentOf(entry);
        JIPipeProjectState liveState = JIPipeProjectState.capture(project);
        JIPipeProjectDelta delta = new JIPipeProjectDelta(
                selectionDelta(content, "graph", liveState.getGraph(), selection.graphNodes, selection.graphEdges),
                selectionDelta(content, "compartment-graph", liveState.getCompartmentGraph(),
                        selection.compartmentGraphNodes, selection.compartmentGraphEdges));
        return validated(delta, liveState, entry);
    }

    /**
     * The edges present in the snapshot, incident to a selected node, and NOT
     * selected themselves: the dangling edges the dialog warns about before
     * applying (a restored node gets its edges back only if the edges are selected
     * too). Resolves the snapshot through the given project's own persistent
     * history store.
     *
     * @param project   the live project (its store resolves the snapshot)
     * @param entry     the persistent history entry to restore from
     * @param selection the selected elements
     * @return the dangling edge keys (both graphs), ordered
     * @throws IllegalStateException with the {@link #CANNOT_LOAD_REFUSAL} prefix when
     *                               the entry's tree/objects cannot be loaded
     */
    public static Set<String> danglingEdgeKeys(JIPipeProject project, JIPipePersistentHistoryEntry entry, Selection selection) {
        Objects.requireNonNull(project, "project");
        Objects.requireNonNull(selection, "selection");
        JIPipeSnapshotContent content = contentOf(project.getPersistentHistory(), entry);
        Set<String> result = new TreeSet<>();
        collectDanglingEdges(result, content, "graph", selection.graphNodes, selection.graphEdges);
        collectDanglingEdges(result, content, "compartment-graph", selection.compartmentGraphNodes, selection.compartmentGraphEdges);
        return result;
    }

    /**
     * Restores the snapshot into a NEW project (the live project is untouched):
     * reassembles the part documents from the snapshot's objects (the reload path:
     * {@link JIPipeProjectParts#assembleParts} + {@link JIPipeProject#fromJson}),
     * so the metadata, dependencies, runtime partitions, run sets, settings, and
     * parameters documents are included; no AI sessions (session artifacts are not
     * document state). The caller opens the returned project like any fresh one.
     * <p>
     * The result is verified before it is returned: the reload path silently skips
     * node types unknown to this JIPipe (the reader's extension tolerance), so the
     * reloaded project must diff empty against the assembled snapshot state, both
     * graphs; a difference refuses instead of silently losing nodes.
     *
     * @param entry the persistent history entry to restore
     * @return the new project holding the snapshot's state
     * @throws IllegalStateException with the {@link #CANNOT_LOAD_REFUSAL} prefix when
     *                               the entry's tree/objects cannot be loaded or the
     *                               reassembled project does not match the assembled
     *                               snapshot state (the refusal names the entry and
     *                               the first difference)
     */
    public JIPipeProject restoreIntoNewProject(JIPipePersistentHistoryEntry entry) {
        JIPipeSnapshotContent content = contentOf(entry);
        JIPipeGraphState graph = assembleGraphState(content, "graph");
        JIPipeGraphState compartmentGraph = assembleGraphState(content, "compartment-graph");
        try {
            JsonNode monolith = JIPipeProjectParts.assembleParts(assemblePartDocuments(content), JIPipe.getJIPipeVersion());
            JIPipeProject project = new JIPipeProject();
            project.fromJson(monolith, JIPipeValidationReportContext.UNSPECIFIED, new JIPipeValidationReport(),
                    new JIPipeNotificationInbox(), JIPipeProgressInfo.SILENT);
            JIPipeProjectState restored = JIPipeProjectState.capture(project);
            JIPipeGraphDelta graphDiff = JIPipeGraphDiffer.diff(graph, restored.getGraph());
            if (!graphDiff.isEmpty()) {
                throw incoherentReassembly(entry, "graph", graphDiff);
            }
            JIPipeGraphDelta compartmentDiff = JIPipeGraphDiffer.diff(compartmentGraph, restored.getCompartmentGraph());
            if (!compartmentDiff.isEmpty()) {
                throw incoherentReassembly(entry, "compartment graph", compartmentDiff);
            }
            return project;
        } catch (IOException e) {
            throw new IllegalStateException(CANNOT_LOAD_REFUSAL + ": the entry '" + entry.getId() + "' cannot be reassembled into a project", e);
        }
    }

    /**
     * The incoherent-reassembly refusal: names the entry and the first difference
     * (the change whose element the reload lost or altered).
     */
    private static IllegalStateException incoherentReassembly(JIPipePersistentHistoryEntry entry, String section,
                                                              JIPipeGraphDelta diff) {
        JIPipeGraphElementChange first = !diff.getNodeChanges().isEmpty() ? diff.getNodeChanges().get(0)
                : diff.getEdgeChanges().get(0);
        return new IllegalStateException(CANNOT_LOAD_REFUSAL + ": the entry '" + entry.getId()
                + "' does not reassemble into a coherent project: the first difference is " + first
                + " in the " + section);
    }

    /**
     * The snapshot's assembled project state (both graphs), the pure state
     * materialization for snapshot-vs-live and snapshot-vs-snapshot comparisons
     * (the diff_history pair diffs): the same assembly {@link #diffAgainstLive}
     * diffs from, without any validation gate (a state with unknown node types is
     * a legitimate diff input; only restoring it is refused).
     *
     * @param entry the persistent history entry to assemble
     * @return the assembled project state
     * @throws IllegalStateException with the {@link #CANNOT_LOAD_REFUSAL} prefix when
     *                               the entry's tree/objects cannot be loaded
     */
    public JIPipeProjectState assembleState(JIPipePersistentHistoryEntry entry) {
        JIPipeSnapshotContent content = contentOf(entry);
        return JIPipeProjectState.assemble(assembleGraphState(content, "graph"),
                assembleGraphState(content, "compartment-graph"));
    }

    // ---------------------------------------------------------------------
    // Internals
    // ---------------------------------------------------------------------

    /**
     * Validates the built delta against the live capture in the direction it is
     * applied (inverse: the snapshot's state), the fail-closed gate before any
     * caller can apply it. The unknown-node-type check runs first (its refusal is
     * the more specific one), then the differ's validation.
     */
    private static JIPipeProjectDelta validated(JIPipeProjectDelta delta, JIPipeProjectState liveState,
                                                JIPipePersistentHistoryEntry entry) {
        String unknownType = unknownNodeTypeRefusal(delta, entry);
        if (unknownType != null) {
            throw new IllegalStateException(unknownType);
        }
        String validation = JIPipeGraphDiffer.validate(liveState, delta, false);
        if (validation != null) {
            throw new IllegalStateException("The snapshot of entry '" + entry.getId()
                    + "' does not assemble into a state that can be restored: " + validation);
        }
        return delta;
    }

    /**
     * The unknown-node-type refusal of a built delta, or null: every node change
     * whose before-tree is non-null (the trees the inverse apply deserializes: a
     * re-inserted Removed node, a replaced non-trivial Changed node) must carry a
     * {@code jipipe:node-info-id} that is registered in this JIPipe, and the field
     * must be present (its absence would fail the deserialization mid-apply).
     * Changes for elements the caller excluded are not in the delta and never
     * reach this check, so a selective restore around a broken node keeps working.
     * <p>
     * Known residual (documented): a node change whose before-tree is a non-object
     * JSON value (a corrupt container with a non-object document at
     * {@code graph/nodes/<uuid>}) slips past this gate's {@code isObject} guard and is
     * not refused here, so it could fail mid-apply instead. That is external corruption
     * only: the tree and every object are hash-verified on load
     * ({@link #contentOf}), so a well-formed snapshot always carries object documents
     * for its node paths and this residual is unreachable for a valid container.
     */
    private static String unknownNodeTypeRefusal(JIPipeProjectDelta delta, JIPipePersistentHistoryEntry entry) {
        String refusal = unknownNodeTypeIn(delta.getGraph(), "graph", entry);
        return refusal != null ? refusal : unknownNodeTypeIn(delta.getCompartmentGraph(), "compartment graph", entry);
    }

    private static String unknownNodeTypeIn(JIPipeGraphDelta graphDelta, String section, JIPipePersistentHistoryEntry entry) {
        for (JIPipeGraphElementChange change : graphDelta.getNodeChanges()) {
            JsonNode before = change.getBefore();
            if (before == null || !before.isObject()) {
                continue;
            }
            JsonNode idNode = before.get("jipipe:node-info-id");
            String id = idNode != null && idNode.isTextual() ? idNode.asText() : null;
            if (id == null || id.isEmpty() || !JIPipe.getNodes().hasNodeInfoWithId(id)) {
                return UNKNOWN_NODE_TYPE_REFUSAL + ": the " + section + " node '" + change.getKey()
                        + "' of entry '" + entry.getId() + "' carries the node info id '"
                        + (id == null ? "<missing>" : id) + "', which is not known to this JIPipe";
            }
        }
        return null;
    }

    /**
     * The selection delta of one graph: the full snapshot-vs-live delta restricted
     * to the selected keys, plus the live edges incident to a node the restore
     * removes (see the class Javadoc's edge contract).
     */
    private static JIPipeGraphDelta selectionDelta(JIPipeSnapshotContent content, String prefix, JIPipeGraphState liveGraph,
                                                   Set<String> selectedNodes, Set<String> selectedEdges) {
        JIPipeGraphDelta full = JIPipeGraphDiffer.diff(assembleGraphState(content, prefix), liveGraph);
        List<JIPipeGraphElementChange> nodeChanges = new ArrayList<>();
        List<JIPipeGraphElementChange> edgeChanges = new ArrayList<>();
        Set<String> handledEdges = new LinkedHashSet<>();
        for (JIPipeGraphElementChange change : full.getNodeChanges()) {
            if (selectedNodes.contains(change.getKey())) {
                nodeChanges.add(change);
            }
        }
        for (JIPipeGraphElementChange change : full.getEdgeChanges()) {
            if (selectedEdges.contains(change.getKey())) {
                edgeChanges.add(change);
                handledEdges.add(change.getKey());
            }
        }
        // The live edges of a node the restore removes (an Added change in the
        // snapshot-to-live direction): part of the node's removal, for the folded
        // state's structural soundness and the apply's event parity.
        for (JIPipeGraphElementChange change : nodeChanges) {
            if (change.getType() != JIPipeGraphElementChange.Type.Added) {
                continue;
            }
            for (Map.Entry<String, JsonNode> edge : liveGraph.getEdgeStates().entrySet()) {
                if (handledEdges.contains(edge.getKey())) {
                    continue;
                }
                String[] endpoints = edgeEndpoints(edge.getKey());
                if (endpoints != null && (endpoints[0].equals(change.getKey()) || endpoints[1].equals(change.getKey()))) {
                    edgeChanges.add(new JIPipeGraphElementChange(JIPipeGraphElementChange.Type.Added,
                            JIPipeGraphElementChange.ElementKind.Edge, edge.getKey(), null, edge.getValue()));
                    handledEdges.add(edge.getKey());
                }
            }
        }
        return new JIPipeGraphDelta(nodeChanges, edgeChanges);
    }

    private static void collectDanglingEdges(Set<String> result, JIPipeSnapshotContent content, String prefix,
                                             Set<String> selectedNodes, Set<String> selectedEdges) {
        String edgesPrefix = prefix + "/edges/";
        for (Map.Entry<String, String> entry : content.getTree().entrySet()) {
            if (!entry.getKey().startsWith(edgesPrefix)) {
                continue;
            }
            String key = entry.getKey().substring(edgesPrefix.length());
            if (selectedEdges.contains(key)) {
                continue;
            }
            String[] endpoints = edgeEndpoints(key);
            if (endpoints == null) {
                continue;
            }
            if (selectedNodes.contains(endpoints[0]) || selectedNodes.contains(endpoints[1])) {
                result.add(key);
            }
        }
    }

    /**
     * Resolves an entry's snapshot content: the store's materialized content, or -
     * for a store loaded from a container manifest (in-memory contents empty) - the
     * workspace files on disk. The loaded tree must hash to the entry's tree hash
     * (integrity, fail-closed).
     */
    private static JIPipeSnapshotContent contentOf(JIPipePersistentHistory store, JIPipePersistentHistoryEntry entry) {
        Objects.requireNonNull(store, "store");
        Objects.requireNonNull(entry, "entry");
        JIPipeSnapshotContent content = store.getEntryContent(entry);
        if (content != null) {
            return content;
        }
        if (store.getIoRoot() == null) {
            throw new IllegalStateException(CANNOT_LOAD_REFUSAL + ": the entry '" + entry.getId()
                    + "' has no materialized content and the store has no IO root to load it from");
        }
        try {
            Map<String, String> tree = store.loadTree(entry.getTreeHash());
            Map<String, byte[]> objects = new LinkedHashMap<>();
            for (String objectHash : new TreeSet<>(tree.values())) {
                // The store hands the object over as a parsed tree; the snapshot
                // content holds the canonical compact bytes (the form the files
                // were written in, so the round trip is byte-stable)
                JsonNode object = store.loadObject(objectHash);
                objects.put(objectHash, JsonUtils.getObjectMapper().writeValueAsBytes(object));
            }
            JIPipeSnapshotContent loaded = new JIPipeSnapshotContent(tree, objects);
            if (!loaded.getTreeHash().equals(entry.getTreeHash())) {
                throw new IllegalStateException(CANNOT_LOAD_REFUSAL + ": the tree '" + entry.getTreeHash()
                        + "' does not hash to the entry's tree hash (the container is corrupt)");
            }
            return loaded;
        } catch (IOException e) {
            throw new IllegalStateException(CANNOT_LOAD_REFUSAL + ": " + e.getMessage(), e);
        }
    }

    private JIPipeSnapshotContent contentOf(JIPipePersistentHistoryEntry entry) {
        return contentOf(store, entry);
    }

    /**
     * Assembles one graph's state from the snapshot's per-element objects: the node
     * objects (with their {@code jipipe:visible-compartments} stamps read as the
     * visibility sets), the edge records, through the public {@link
     * JIPipeGraphState#assemble} factory.
     */
    private static JIPipeGraphState assembleGraphState(JIPipeSnapshotContent content, String prefix) {
        Map<String, JsonNode> nodeStates = new LinkedHashMap<>();
        Map<String, JsonNode> edgeStates = new LinkedHashMap<>();
        Map<String, Set<String>> visibilitySets = new LinkedHashMap<>();
        String nodesPrefix = prefix + "/nodes/";
        String edgesPrefix = prefix + "/edges/";
        for (Map.Entry<String, String> entry : content.getTree().entrySet()) {
            String path = entry.getKey();
            if (path.startsWith(nodesPrefix)) {
                JsonNode nodeJson = objectOf(content, entry.getValue());
                String uuid = path.substring(nodesPrefix.length());
                nodeStates.put(uuid, nodeJson);
                visibilitySets.put(uuid, visibilityStampOf(nodeJson));
            } else if (path.startsWith(edgesPrefix)) {
                edgeStates.put(path.substring(edgesPrefix.length()), objectOf(content, entry.getValue()));
            }
        }
        return JIPipeGraphState.assemble(nodeStates, edgeStates, visibilitySets);
    }

    /**
     * Reads one node's visibility set from its {@code jipipe:visible-compartments}
     * stamp (the materializer's comparison form); absent for an empty set, which
     * {@link JIPipeGraphState#assemble} reads as the empty set of the reloaded
     * document.
     */
    private static Set<String> visibilityStampOf(JsonNode nodeJson) {
        Set<String> result = new TreeSet<>();
        JsonNode stamp = nodeJson.get(JIPipeGraphDiffer.VISIBLE_COMPARTMENTS_FIELD);
        if (stamp != null && stamp.isArray()) {
            for (JsonNode item : stamp) {
                if (item.isTextual() && !item.asText().isEmpty()) {
                    result.add(item.asText());
                }
            }
        }
        return result;
    }

    /**
     * Reassembles the part documents from the snapshot's objects: the two graph
     * documents from their per-element objects (the monolith graph field's shape:
     * the {@code nodes} map and the {@code edges} array, edge endpoints and slots
     * parsed from the engine edge keys), every whole-document part from its object.
     * The result feeds {@link JIPipeProjectParts#assembleParts} and {@link
     * JIPipeProject#fromJson} (the reload path).
     */
    private static Map<String, JsonNode> assemblePartDocuments(JIPipeSnapshotContent content) {
        ObjectMapper mapper = JsonUtils.getObjectMapper();
        Map<String, JsonNode> parts = new LinkedHashMap<>();
        for (String prefix : List.of("graph", "compartment-graph")) {
            ObjectNode document = mapper.createObjectNode();
            ObjectNode nodes = document.putObject("nodes");
            ArrayNode edges = document.putArray("edges");
            String nodesPrefix = prefix + "/nodes/";
            String edgesPrefix = prefix + "/edges/";
            for (Map.Entry<String, String> entry : content.getTree().entrySet()) {
                String path = entry.getKey();
                if (path.startsWith(nodesPrefix)) {
                    nodes.set(path.substring(nodesPrefix.length()), objectOf(content, entry.getValue()));
                } else if (path.startsWith(edgesPrefix)) {
                    edges.add(edgeDocumentOf(content, path.substring(edgesPrefix.length()), entry.getValue()));
                }
            }
            if (prefix.equals("graph")) {
                parts.put("graph", document);
            } else {
                ObjectNode compartments = mapper.createObjectNode();
                compartments.set("compartment-graph", document);
                parts.put("compartments", compartments);
            }
        }
        for (String path : content.getTree().keySet()) {
            if (path.contains("/")) {
                continue;
            }
            parts.put(path, objectOf(content, content.getTree().get(path)));
        }
        return parts;
    }

    /**
     * Builds one edge of the reassembled graph document from the snapshot's edge
     * record: the endpoints and slots parsed from the engine edge key, the record's
     * {@code metadata} verbatim (the {@code user-can-disconnect} flag travels INSIDE
     * the metadata object, serialized only when false; the reloaded project
     * reconnects with the stored flag).
     */
    private static ObjectNode edgeDocumentOf(JIPipeSnapshotContent content, String edgeKey, String objectHash) {
        int arrow = edgeKey.indexOf("->");
        int sourcePipe = edgeKey.indexOf('|');
        int targetPipe = arrow >= 0 ? edgeKey.indexOf('|', arrow + 2) : -1;
        if (arrow < 0 || sourcePipe < 0 || sourcePipe > arrow || targetPipe < arrow + 1) {
            throw new IllegalStateException(CANNOT_LOAD_REFUSAL + ": the edge key '" + edgeKey
                    + "' does not have the engine format");
        }
        ObjectNode edge = JsonUtils.getObjectMapper().createObjectNode();
        edge.put("source-node", edgeKey.substring(0, sourcePipe));
        edge.put("source-slot", edgeKey.substring(sourcePipe + 1, arrow));
        edge.put("target-node", edgeKey.substring(arrow + 2, targetPipe));
        edge.put("target-slot", edgeKey.substring(targetPipe + 1));
        JsonNode record = objectOf(content, objectHash);
        edge.set("metadata", record.has("metadata") ? record.get("metadata") : NullNode.getInstance());
        return edge;
    }

    /**
     * Reads one snapshot object (parse + integrity): the bytes must exist and hash
     * to the referenced hash, so a corrupted container refuses instead of applying
     * wrong content.
     */
    private static JsonNode objectOf(JIPipeSnapshotContent content, String objectHash) {
        byte[] bytes = content.getObjects().get(objectHash);
        if (bytes == null) {
            throw new IllegalStateException(CANNOT_LOAD_REFUSAL + ": the object '" + objectHash + "' is not part of the snapshot");
        }
        if (!sha256Hex(bytes).equals(objectHash)) {
            throw new IllegalStateException(CANNOT_LOAD_REFUSAL + ": the object '" + objectHash
                    + "' does not match its hash (the container is corrupt)");
        }
        try {
            return JsonUtils.getObjectMapper().readTree(bytes);
        } catch (IOException e) {
            throw new IllegalStateException(CANNOT_LOAD_REFUSAL + ": the object '" + objectHash + "' is not valid JSON", e);
        }
    }

    /**
     * Parses the two endpoint node UUIDs of an edge key ({@code
     * <srcNodeUuid>|<srcSlot>-><tgtNodeUuid>|<tgtSlot>}) as {@code [source, target]},
     * or null for a malformed key (the same first-occurrence parse the journal's
     * member computation and the differ's endpoint check use).
     */
    private static String[] edgeEndpoints(String edgeKey) {
        int arrow = edgeKey.indexOf("->");
        int sourcePipe = edgeKey.indexOf('|');
        int targetPipe = arrow >= 0 ? edgeKey.indexOf('|', arrow + 2) : -1;
        if (arrow < 0 || sourcePipe < 0 || sourcePipe > arrow || targetPipe < arrow + 1) {
            return null;
        }
        return new String[]{
                edgeKey.substring(0, sourcePipe),
                edgeKey.substring(arrow + 2, targetPipe)
        };
    }

    private static String sha256Hex(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 is not available", e);
        }
    }

    /**
     * The selected elements of a selective restore: per graph the node UUID strings
     * and the edge keys ({@code JIPipeGraphState.edgeKey} format), plus the
     * whole-document paths (metadata, settings, ...). The sets are copied;
     * null becomes empty.
     * <p>
     * The document paths are carried for the caller: the pinned {@code
     * jipipe-graph-delta} envelope has no document section, so a selection delta
     * covers the graph elements (see {@link JIPipeSnapshotRestorer}); whole-document
     * parts are restored by {@link JIPipeSnapshotRestorer#restoreIntoNewProject}.
     */
    public static final class Selection {

        /**
         * The selected node UUID strings of the project graph.
         */
        public final Set<String> graphNodes;
        /**
         * The selected edge keys of the project graph.
         */
        public final Set<String> graphEdges;
        /**
         * The selected node UUID strings of the compartment graph.
         */
        public final Set<String> compartmentGraphNodes;
        /**
         * The selected edge keys of the compartment graph.
         */
        public final Set<String> compartmentGraphEdges;
        /**
         * The selected whole-document paths (carried for the caller; see the class
         * Javadoc).
         */
        public final Set<String> documentPaths;

        /**
         * Creates an empty selection.
         */
        public Selection() {
            this(Set.of(), Set.of(), Set.of(), Set.of(), Set.of());
        }

        /**
         * Creates a selection.
         *
         * @param graphNodes             the selected node UUID strings of the project graph
         * @param graphEdges             the selected edge keys of the project graph
         * @param compartmentGraphNodes  the selected node UUID strings of the compartment graph
         * @param compartmentGraphEdges  the selected edge keys of the compartment graph
         * @param documentPaths          the selected whole-document paths
         */
        public Selection(Set<String> graphNodes, Set<String> graphEdges, Set<String> compartmentGraphNodes,
                         Set<String> compartmentGraphEdges, Set<String> documentPaths) {
            this.graphNodes = copy(graphNodes);
            this.graphEdges = copy(graphEdges);
            this.compartmentGraphNodes = copy(compartmentGraphNodes);
            this.compartmentGraphEdges = copy(compartmentGraphEdges);
            this.documentPaths = copy(documentPaths);
        }

        private static Set<String> copy(Set<String> set) {
            return set == null ? Set.of() : Set.copyOf(set);
        }
    }
}
