package org.hkijena.jipipe.api.automation.operations;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.hkijena.jipipe.api.automation.AutomationContext;
import org.hkijena.jipipe.api.automation.AutomationOperation;
import org.hkijena.jipipe.api.automation.AutomationOperationCategory;
import org.hkijena.jipipe.api.automation.AutomationSchemaSpec;
import org.hkijena.jipipe.api.automation.JIPipeAutomationAPI;
import org.hkijena.jipipe.api.automation.placement.NodeFootprintCache;
import org.hkijena.jipipe.api.data.JIPipeDataSlot;
import org.hkijena.jipipe.api.nodes.JIPipeGraph;
import org.hkijena.jipipe.api.nodes.JIPipeGraphNode;
import org.hkijena.jipipe.api.nodes.annotation.JIPipeGraphCanvasNote;
import org.hkijena.jipipe.api.project.JIPipeProject;
import org.hkijena.jipipe.api.compartments.algorithms.JIPipeProjectCompartment;
import org.hkijena.jipipe.desktop.app.JIPipeDesktopProjectWindow;
import org.hkijena.jipipe.desktop.app.grapheditor.commons.JIPipeDesktopGraphEditorUI;
import org.hkijena.jipipe.desktop.commons.components.tabs.JIPipeDesktopTabPane;
import org.hkijena.jipipe.plugins.core.nodes.JIPipeCommentNode;

import javax.swing.SwingUtilities;
import java.awt.*;
import java.lang.reflect.InvocationTargetException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Built-in graph arrangement operations.
 * <p>
 * The existing auto-layout implementations (Sugiyama, MST) consume a live
 * {@link org.hkijena.jipipe.desktop.app.grapheditor.commons.JIPipeDesktopGraphCanvasUI}
 * and are not callable from headless automation contexts. arrange_nodes therefore applies
 * a deterministic layered fallback: rows by topological depth (JIPipe's layout
 * convention is vertical - the chain flows downward, matching the UI's own
 * auto-layout), spacing that adapts to
 * the compartment's actual node footprints.
 * <p>
 * The operation does not require the event dispatch thread: the layout math and the
 * preview run on the caller's thread, so a preview cannot queue behind a busy UI (an
 * active run keeps the EDT busy and used to time the client out). Only the apply
 * branch bridges its position writes and the one graph-changed event to the EDT.
 */
public class ArrangeOperations {

    private static final ObjectMapper mapper = new ObjectMapper();

    /**
     * The pure gap, in grid cells, between a node's border-expanded footprint
     * and the next node in the same direction. The column and row strides are
     * computed per compartment: the widest and tallest arranged node footprint
     * plus this gap. 1 cell (25 px) is the layout convention's empty cell
     * between nodes (the same spacing the placement suggester and the UI's
     * own auto-layout use).
     */
    private static final int BASE_GAP_CELLS = 1;

    /**
     * Distance of the first column and row from the canvas origin.
     */
    private static final int MARGIN = 60;

    /**
     * Runs the runnable on the event dispatch thread (directly when already there,
     * otherwise via invokeAndWait).
     */
    /**
     * Fits the arranged compartment's editor into view: opens (or focuses) the
     * compartment's tab and applies the same fit the fit_to_nodes operation
     * uses. Deferred on the EDT; a call without an open project window (the
     * headless case) is a no-op. The arrange rewrites every stored position,
     * so without this the arranged content can sit far outside the viewport.
     */
    private static void fitCompartmentIntoView(JIPipeProject project, JIPipeProjectCompartment compartment,
                                               AutomationContext ctx) {
        JIPipeDesktopProjectWindow window = AutomationOperationUtils.resolveDefaultProjectWindow(ctx);
        if (window == null || window.getProject() != project) {
            return;
        }
        var workbench = window.getProjectWorkbench();
        SwingUtilities.invokeLater(() -> {
            JIPipeDesktopTabPane.DocumentTab tab = workbench.getOrOpenPipelineEditorTab(compartment, true);
            if (tab.getContent() instanceof JIPipeDesktopGraphEditorUI editorUI) {
                UiStateOperations.FitToNodes.applyFit(editorUI);
            }
        });
    }
    private static void runOnEdt(Runnable runnable) {
        if (SwingUtilities.isEventDispatchThread()) {
            runnable.run();
            return;
        }
        try {
            SwingUtilities.invokeAndWait(runnable);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RuntimeException("Interrupted while waiting for the event dispatch thread", e);
        } catch (InvocationTargetException e) {
            Throwable cause = e.getCause() != null ? e.getCause() : e;
            throw new RuntimeException(cause.getMessage(), cause);
        }
    }

    public static class ArrangeNodes implements AutomationOperation {
        @Override
        public String getId() {
            return "arrange_nodes";
        }

        @Override
        public String getDescription() {
            return "Arrange the algorithm nodes of a WHOLE COMPARTMENT into vertical topological layers (JIPipe's layout "
                    + "convention: the chain flows downward - each layer is a row) and return the proposed positions "
                    + "(grid cells, 1 cell = 25 px). The column and row spacing adapts to the compartment's actual node "
                    + "footprints: the widest and tallest arranged node plus the 1-empty-cell layout convention gap, so "
                    + "nodes never overlap. This rewrites every stored position: do not use it to fix a single "
                    + "node - move_node places one node. PREVIEW BY DEFAULT: nothing is written unless apply is true - "
                    + "an apply records the previous positions in the undo history, but inspect the proposal first. "
                    + "Canvas notes and comments are "
                    + "excluded from the layout and keep their positions";
        }

        private static final AutomationSchemaSpec SPEC = AutomationSchemaSpec.object()
                .string("compartment", "Compartment whose nodes are arranged (UUID, alias, or name)").required()
                .bool("apply", "true commits the computed positions; false (default) only returns them for inspection").defaultsTo(false)
                .build();

        @Override
        public AutomationSchemaSpec getSchemaSpec() {
            return SPEC;
        }

        @Override
        public AutomationOperationCategory getCategory() {
            return AutomationOperationCategory.Execute;
        }

        @Override
        public boolean isReadOnly() {
            return false;
        }

        @Override
        public JsonNode execute(AutomationContext ctx, JsonNode params) {
            JIPipeProject project = ctx.getProject();
            if (project == null) {
                return mapper.createObjectNode().put("error", "No project loaded");
            }
            var compartment = AutomationOperationUtils.findCompartment(project, params.get("compartment").asText());
            if (compartment == null) {
                return mapper.createObjectNode().put("error",
                        "Compartment not found: " + params.get("compartment").asText());
            }
            JIPipeGraph graph = ctx.getGraph();
            UUID compartmentUUID = compartment.getProjectCompartmentUUID();
            List<JIPipeGraphNode> nodes = new ArrayList<>(graph.getNodesWithinCompartment(compartmentUUID));
            // Canvas notes and comments are excluded from the layout: their
            // sealed slot configurations cannot be used meaningfully in a
            // topological layout (they would all be placed at depth 0 in
            // meaningless positions) and they are positioned by the user
            // relative to the content they annotate. Consequence: a comment
            // wired between two algorithms (A -> comment -> B) no longer
            // carries depth, so A and B land in the same layer and the
            // left-to-right order the connection implied is flattened. The
            // preview default exists so the proposal can be inspected before
            // any write.
            nodes.removeIf(node -> node instanceof JIPipeGraphCanvasNote || node instanceof JIPipeCommentNode);
            // Deterministic order: alias, then UUID as a tiebreaker
            nodes.sort(Comparator.comparing((JIPipeGraphNode node) -> {
                String alias = graph.getAliasIdOf(node);
                return alias != null ? alias : String.valueOf(graph.getUUIDOf(node));
            }).thenComparing(node -> String.valueOf(graph.getUUIDOf(node))));

            // Adaptive spacing: the strides make room for the compartment's
            // actual node footprints (the widest arranged node defines the
            // column stride, the tallest the row stride) plus the 1-empty-cell
            // layout convention gap. Everything is
            // in grid cells, the unit of the stored node UI locations (the
            // same unit the placement validator reads), so a wide slot-heavy
            // node can no longer overlap its neighbor, and the previous fixed
            // 380/160-cell strides (which placed deep pipelines tens of
            // thousands of pixels off-canvas) compact to the content. The
            // cache measures each node type once per call.
            NodeFootprintCache footprintCache = new NodeFootprintCache();
            int maxWidthCells = 0;
            int maxHeightCells = 0;
            for (JIPipeGraphNode node : nodes) {
                if (node.getInfo() == null) {
                    throw new IllegalStateException("Cannot arrange: the node '" + node.getName()
                            + "' has no node info, so its footprint cannot be measured");
                }
                Dimension footprint = footprintCache.footprintOf(node.getInfo());
                maxWidthCells = Math.max(maxWidthCells, footprint.width);
                maxHeightCells = Math.max(maxHeightCells, footprint.height);
            }
            int columnSpacing = maxWidthCells + BASE_GAP_CELLS;
            int rowSpacing = maxHeightCells + BASE_GAP_CELLS;

            boolean apply = params.has("apply") && params.get("apply").asBoolean();
            Map<JIPipeGraphNode, Integer> depths = computeDepths(graph, nodes);
            Map<Integer, Integer> depthCounter = new HashMap<>();
            ArrayNode positions = mapper.createObjectNode().putArray("positions");
            record Placement(JIPipeGraphNode node, Point location) {
            }
            List<Placement> placements = new ArrayList<>();
            for (JIPipeGraphNode node : nodes) {
                // JIPipe's layout convention is vertical (the UI's own
                // auto-layout arranges layers as rows): topological depth maps
                // to rows (y), and same-depth nodes spread along the column
                // axis (x).
                int depth = depths.getOrDefault(node, 0);
                int indexInDepth = depthCounter.merge(depth, 1, Integer::sum) - 1;
                Point location = new Point(MARGIN + indexInDepth * columnSpacing, MARGIN + depth * rowSpacing);
                placements.add(new Placement(node, location));
                ObjectNode position = positions.addObject();
                String alias = graph.getAliasIdOf(node);
                position.put("node", alias != null ? alias : String.valueOf(graph.getUUIDOf(node)));
                UUID uuid = graph.getUUIDOf(node);
                if (uuid != null) {
                    position.put("uuid", uuid.toString());
                }
                position.put("x", location.x);
                position.put("y", location.y);
            }
            if (apply) {
                // The history entry: the UI's "Auto-layout all nodes" menu item snapshots before
                // applying (the layout menu of JIPipeDesktopGraphEditorUI), so the agent's arrange
                // carries the entry too. Written before the layout is applied, the entry restores
                // the pre-arrange positions.
                JIPipeAutomationAPI.snapshotAgentHistory(ctx, "arrange_nodes",
                        "Arranged " + placements.size() + " nodes in '" + compartment.getName() + "'", compartmentUUID);
                // The layout math above ran on the caller's thread; only the
                // writes and the one event after the whole layout are
                // EDT-confined (an open canvas applies the new positions only
                // in its graph-changed handler, the same contract move_node
                // fulfills).
                runOnEdt(() -> {
                    for (Placement placement : placements) {
                        placement.node().setNodeUILocationWithin(compartmentUUID.toString(), placement.location());
                    }
                    graph.getGraphChangedEventEmitter().emit(new JIPipeGraph.GraphChangedEvent(graph));
                });
                // Crop the compartment into view: the arrange rewrites every
                // position, so the content can end up far outside the viewport
                // (the blob-analysis session's empty canvas). The fit runs
                // deferred on the EDT like fit_to_nodes, and opens the
                // compartment's tab when none is open, so the user sees the
                // arranged result. No open project window: a no-op.
                fitCompartmentIntoView(project, compartment, ctx);
            }
            ObjectNode data = mapper.createObjectNode();
            data.set("positions", positions);
            data.put("applied", apply);
            return data;
        }

        /**
         * Layers the nodes by longest-path depth over the slot connections inside the
         * compartment. Nodes on cycles never reach in-degree zero and are placed in the
         * column after the deepest computed layer.
         */
        private Map<JIPipeGraphNode, Integer> computeDepths(JIPipeGraph graph, List<JIPipeGraphNode> nodes) {
            Set<JIPipeGraphNode> nodeSet = new HashSet<>(nodes);
            Map<JIPipeGraphNode, Set<JIPipeGraphNode>> predecessors = new HashMap<>();
            Map<JIPipeGraphNode, Set<JIPipeGraphNode>> successors = new HashMap<>();
            for (JIPipeGraphNode node : nodes) {
                predecessors.put(node, new HashSet<>());
                successors.put(node, new HashSet<>());
            }
            for (JIPipeGraphNode node : nodes) {
                for (JIPipeDataSlot inputSlot : node.getInputSlots()) {
                    for (JIPipeDataSlot incomingSlot : graph.getInputIncomingSourceSlots(inputSlot)) {
                        JIPipeGraphNode source = incomingSlot.getNode();
                        if (source == node || !nodeSet.contains(source)) {
                            // Skip self loops and connections that leave the compartment
                            continue;
                        }
                        if (predecessors.get(node).add(source)) {
                            successors.get(source).add(node);
                        }
                    }
                }
            }
            Map<JIPipeGraphNode, Integer> depths = new HashMap<>();
            Map<JIPipeGraphNode, Integer> remainingInputs = new HashMap<>();
            Deque<JIPipeGraphNode> queue = new ArrayDeque<>();
            for (JIPipeGraphNode node : nodes) {
                int inDegree = predecessors.get(node).size();
                remainingInputs.put(node, inDegree);
                if (inDegree == 0) {
                    depths.put(node, 0);
                    queue.add(node);
                }
            }
            while (!queue.isEmpty()) {
                JIPipeGraphNode node = queue.poll();
                for (JIPipeGraphNode successor : successors.get(node)) {
                    depths.merge(successor, depths.getOrDefault(node, 0) + 1, Math::max);
                    if (remainingInputs.merge(successor, -1, Integer::sum) == 0) {
                        queue.add(successor);
                    }
                }
            }
            int maxDepth = depths.values().stream().max(Integer::compare).orElse(0);
            for (JIPipeGraphNode node : nodes) {
                depths.putIfAbsent(node, maxDepth + 1);
            }
            return depths;
        }
    }
}
