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

package org.hkijena.jipipe.desktop.app.grapheditor.commons.layout;

import com.google.common.collect.ImmutableList;
import org.hkijena.jipipe.api.data.JIPipeDataSlot;
import org.hkijena.jipipe.api.nodes.JIPipeGraph;
import org.hkijena.jipipe.desktop.app.grapheditor.commons.JIPipeDesktopGraphCanvasUI;
import org.hkijena.jipipe.desktop.app.grapheditor.commons.canvas.JIPipeDesktopGraphCanvasGrid;
import org.hkijena.jipipe.desktop.app.grapheditor.commons.nodeui.JIPipeDesktopGraphNodeUI;
import org.jgrapht.alg.spanning.KruskalMinimumSpanningTree;
import org.jgrapht.graph.DefaultDirectedGraph;
import org.jgrapht.graph.DefaultWeightedEdge;

import java.awt.*;
import java.util.*;
import java.util.List;
import java.util.stream.Collectors;

/**
 * MST-based auto-layout method
 */
public class MSTGraphAutoLayoutImplementation implements JIPipeGraphAutoLayoutImplementation {

    @Override
    public void accept(JIPipeDesktopGraphCanvasUI canvasUI) {
        if (canvasUI.getNodeUIs().size() <= 1)
            return;

        JIPipeGraph projectGraph = canvasUI.getGraph();

        // Free-floating nodes (no connected slots within this compartment)
        // join no spanning tree: the layout would line them up along the
        // track axis (a horizontal row, against the vertical convention).
        // They are stacked vertically right of the laid-out content instead,
        // the same treatment the Sugiyama layout gives them.
        Set<JIPipeDesktopGraphNodeUI> freeFloating = new LinkedHashSet<>();
        for (JIPipeDesktopGraphNodeUI ui : canvasUI.getNodeUIs().values()) {
            boolean connected = false;
            outer:
            for (JIPipeDataSlot inputSlot : ui.getNode().getInputSlots()) {
                for (JIPipeDataSlot sourceSlot : projectGraph.getInputIncomingSourceSlots(inputSlot)) {
                    if (Objects.equals(sourceSlot.getNode().getCompartmentUUIDInParentGraph(),
                            inputSlot.getNode().getCompartmentUUIDInParentGraph())) {
                        connected = true;
                        break outer;
                    }
                }
            }
            if (!connected) {
                outer:
                for (JIPipeDataSlot outputSlot : ui.getNode().getOutputSlots()) {
                    for (JIPipeDataSlot targetSlot : projectGraph.getOutputOutgoingTargetSlots(outputSlot)) {
                        if (Objects.equals(outputSlot.getNode().getCompartmentUUIDInParentGraph(),
                                targetSlot.getNode().getCompartmentUUIDInParentGraph())) {
                            connected = true;
                            break outer;
                        }
                    }
                }
            }
            if (!connected) {
                freeFloating.add(ui);
            }
        }

        Set<JIPipeDesktopGraphNodeUI> uis = new LinkedHashSet<>(canvasUI.getNodeUIs().values());
        uis.removeAll(freeFloating);
        if (uis.isEmpty()) {
            // Every node is free-floating: no spanning tree exists. Skip the
            // MST entirely and stack everything vertically (the Sugiyama
            // layout's treatment).
            stackFreeFloatingVertically(canvasUI, canvasUI.getNodeUIs().values());
            return;
        }

        DefaultDirectedGraph<Node, Edge> mstGraph = generateGraph(canvasUI, uis);

        // Extract the sorted list of roots
        // Sorted from highest to lowest depth
        int track = generateTracks(projectGraph, mstGraph);

        // Squash tracks (make them consecutive)
        squashTracks(mstGraph, track);

        autoLayoutVertical(mstGraph, canvasUI.getZoom());

        // Stack the free-floating nodes vertically right of the laid-out
        // content (the vertical convention; 1 empty grid cell between them)
        stackFreeFloatingVertically(canvasUI, freeFloating);
    }

    /**
     * Stacks the given node UIs vertically right of every other placed
     * content, one empty grid cell between them (the layout convention; the
     * same placement the Sugiyama layout uses for its free-floating nodes).
     * Nothing happens when the set is empty.
     *
     * @param canvasUI the canvas being laid out
     * @param uis      the free-floating node UIs (not a canvasUI snapshot:
     *                 an empty set skips the pass)
     */
    private void stackFreeFloatingVertically(JIPipeDesktopGraphCanvasUI canvasUI, Set<JIPipeDesktopGraphNodeUI> uis) {
        if (uis.isEmpty()) {
            return;
        }
        int minX = JIPipeDesktopGraphCanvasGrid.GRID_WIDTH * 4;
        for (JIPipeDesktopGraphNodeUI ui : canvasUI.getNodeUIs().values()) {
            if (!uis.contains(ui)) {
                minX = Math.max(ui.getRightX(), minX);
            }
        }
        int y = JIPipeDesktopGraphCanvasGrid.GRID_HEIGHT;
        for (JIPipeDesktopGraphNodeUI ui : uis) {
            ui.moveToClosestGridPoint(new Point(minX, y), true, true);
            y += ui.getHeight() + JIPipeDesktopGraphCanvasGrid.GRID_HEIGHT;
        }
    }

    private int generateTracks(JIPipeGraph projectGraph, DefaultDirectedGraph<Node, Edge> graph) {
        List<Node> roots = new ArrayList<>();
        for (Node node : graph.vertexSet()) {
            if (graph.incomingEdgesOf(node).isEmpty()) {
                roots.add(node);
            }
        }
        roots.sort(Comparator.comparing(Node::getDepth).reversed());

        int track = -1;
        for (Node root : roots) {
            Stack<Node> stack = new Stack<>();
            stack.push(root);

            while (!stack.isEmpty()) {
                Node top = stack.pop();
                ++track;
                top.track = track;
                Set<Edge> edges = graph.outgoingEdgesOf(top);
                while (edges.size() > 0) {
                    if (edges.size() == 1) {
                        // Iterate down until we find a branching section
                        do {
                            top = graph.getEdgeTarget(edges.iterator().next());
                            top.track = track;
                            edges = graph.outgoingEdgesOf(top);
                        }
                        while (edges.size() == 1);
                    }
                    if (edges.size() > 1) {
                        List<Node> branches = new ArrayList<>();
                        for (Edge edge : edges) {
                            branches.add(graph.getEdgeTarget(edge));
                        }
                        final Node source = top;
                        branches.sort((target0, target1) -> sortBranches(projectGraph, source, target0, target1));
                        top = branches.get(branches.size() - 1);
                        top.track = track;
                        edges = graph.outgoingEdgesOf(top);
                        for (int i = branches.size() - 2; i >= 0; i--) {
                            stack.push(branches.get(i));
                        }
                    }
                }
            }
        }
        return track;
    }

    private int sortBranches(JIPipeGraph projectGraph, Node source, Node target0, Node target1) {
        if (target0.depth == target1.depth) {
            Map.Entry<JIPipeDataSlot, JIPipeDataSlot> target0Edge = projectGraph.getEdgesBetween(source.getUi().getNode(), target0.getUi().getNode()).iterator().next();
            Map.Entry<JIPipeDataSlot, JIPipeDataSlot> target1Edge = projectGraph.getEdgesBetween(source.getUi().getNode(), target1.getUi().getNode()).iterator().next();
            int target0SlotIndex = source.getUi().getNode().getOutputSlots().indexOf(target0Edge.getKey());
            int target1SlotIndex = source.getUi().getNode().getOutputSlots().indexOf(target1Edge.getKey());

            return -Integer.compare(target0SlotIndex, target1SlotIndex);
        } else {
            return Integer.compare(target0.depth, target1.depth);
        }
    }

    private void squashTracks(DefaultDirectedGraph<Node, Edge> graph, int maxTrack) {
        Set<Integer> nonEmptyTracks = new HashSet<>();
        for (Node node : graph.vertexSet()) {
            nonEmptyTracks.add(node.track);
        }
        Map<Integer, Integer> trackRenaming = new HashMap<>();
        int trackModifier = 0;
        for (int i = 0; i <= maxTrack; i++) {
            if (nonEmptyTracks.contains(i)) {
                trackRenaming.put(i, i - trackModifier);
            } else {
                ++trackModifier;
                trackRenaming.put(i, i - trackModifier);
            }
        }
        for (Node node : graph.vertexSet()) {
            node.track = trackRenaming.get(node.track);
        }
    }

    private void autoLayoutVertical(DefaultDirectedGraph<Node, Edge> graph, double zoom) {
        Map<Integer, Integer> trackWidths = new HashMap<>();
        int minTrack = Integer.MAX_VALUE;
        int maxTrack = Integer.MIN_VALUE;
        int maxDepth = 0;
        for (Node node : graph.vertexSet()) {
            minTrack = Math.min(minTrack, node.track);
            maxTrack = Math.max(maxTrack, node.track);
            maxDepth = Math.max(maxDepth, node.depth);
            trackWidths.put(node.track, Math.max(trackWidths.getOrDefault(node.track, 0), node.ui.getWidth()));
        }
        int x = JIPipeDesktopGraphCanvasGrid.GRID_WIDTH * 4;
        for (int track = minTrack; track <= maxTrack; track++) {
            int finalTrack = track;
            for (Node node : graph.vertexSet().stream().filter(node -> node.track == finalTrack).collect(Collectors.toList())) {
                int y = (maxDepth - node.depth) * 4 * JIPipeDesktopGraphCanvasGrid.GRID_HEIGHT + JIPipeDesktopGraphCanvasGrid.GRID_HEIGHT;
                y = (int) (Math.round(y * zoom));
                node.getUi().moveToClosestGridPoint(new Point(x, y), true, true);
            }
            x += trackWidths.get(track) + JIPipeDesktopGraphCanvasGrid.GRID_WIDTH * 4;
        }
    }

    private DefaultDirectedGraph<Node, Edge> generateGraph(JIPipeDesktopGraphCanvasUI canvasUI, Set<JIPipeDesktopGraphNodeUI> uis) {
        DefaultDirectedGraph<Node, Edge> graph = new DefaultDirectedGraph<>(Edge.class);
        DefaultDirectedGraph<Node, Edge> helperGraph = new DefaultDirectedGraph<>(Edge.class);
        Map<JIPipeDesktopGraphNodeUI, Node> nodeMap = new HashMap<>();
        for (JIPipeDesktopGraphNodeUI ui : uis) {
            Node node = new Node(ui);
            graph.addVertex(node);
            helperGraph.addVertex(node);
            nodeMap.put(ui, node);
        }
        for (JIPipeDesktopGraphNodeUI ui : uis) {
            for (JIPipeDataSlot outputSlot : ui.getNode().getOutputSlots()) {
                for (JIPipeDataSlot targetSlot : ui.getGraphCanvasUI().getGraph().getOutputOutgoingTargetSlots(outputSlot)) {
                    JIPipeDesktopGraphNodeUI targetUI = canvasUI.getNodeUIs().getOrDefault(targetSlot.getNode(), null);
                    if (targetUI != null) {
                        Node targetNode = nodeMap.get(targetUI);
                        helperGraph.addEdge(nodeMap.get(ui), targetNode);
                        graph.addEdge(nodeMap.get(ui), targetNode);
                    }
                }
            }
        }

        // Find the node depths via the helper graph
        calculateMaximumNodeDepths(helperGraph);
        helperGraph = null;

        // Find the edge depths as min of all involved node depths
        calculateEdgeWeights(graph);
//        DOTExporter<Node, Edge> exporter = new DOTExporter<>(new IntegerComponentNameProvider<>(),
//                new StringComponentNameProvider<>(),
//                new StringComponentNameProvider<>());
//        try {
//            exporter.exportGraph(graph, new File("graph.dot"));
//        } catch (ExportException e) {
//            e.printStackTrace();
//        }

        // Find the mst
        KruskalMinimumSpanningTree<Node, Edge> minimumSpanningTree = new KruskalMinimumSpanningTree<>(graph);
        for (Edge edge : ImmutableList.copyOf(graph.edgeSet())) {
            if (!minimumSpanningTree.getSpanningTree().getEdges().contains(edge)) {
                graph.removeEdge(edge);
            }
        }

//        try {
//            exporter.exportGraph(graph, new File("mst.dot"));
//        } catch (ExportException e) {
//            e.printStackTrace();
//        }


        return graph;
    }

    private void calculateEdgeWeights(DefaultDirectedGraph<Node, Edge> graph) {
        for (Edge edge : graph.edgeSet()) {
            Node edgeSource = graph.getEdgeSource(edge);
            Node edgeTarget = graph.getEdgeTarget(edge);
            edge.depth = Math.min(edgeSource.depth, edgeTarget.depth);
        }
    }

    private void calculateMaximumNodeDepths(DefaultDirectedGraph<Node, Edge> helperGraph) {
        while (!helperGraph.vertexSet().isEmpty()) {
            Set<Node> leaves = new HashSet<>();
            for (Node node : helperGraph.vertexSet()) {
                if (helperGraph.outgoingEdgesOf(node).isEmpty()) {
                    leaves.add(node);
                }
            }
            for (Node leaf : leaves) {
                for (Edge edge : helperGraph.incomingEdgesOf(leaf)) {
                    Node edgeSource = helperGraph.getEdgeSource(edge);
                    edgeSource.depth = Math.max(edgeSource.depth, leaf.depth + 1);
                }
            }
            helperGraph.removeAllVertices(leaves);
        }
    }

    public static class Node {
        private final JIPipeDesktopGraphNodeUI ui;
        private int depth = 0;
        private int track = -1;

        public Node(JIPipeDesktopGraphNodeUI ui) {
            this.ui = ui;
        }

        public JIPipeDesktopGraphNodeUI getUi() {
            return ui;
        }

        public int getDepth() {
            return depth;
        }

        public void setDepth(int depth) {
            this.depth = depth;
        }

        @Override
        public String toString() {
            return String.format("%s d=%d, t=%d", ui.getNode().getName(), depth, track);
        }

        public int getTrack() {
            return track;
        }

        public void setTrack(int track) {
            this.track = track;
        }
    }

    public static class Edge extends DefaultWeightedEdge {
        private int depth = Integer.MAX_VALUE;

        public int getDepth() {
            return depth;
        }

        public void setDepth(int depth) {
            this.depth = depth;
        }

        @Override
        protected double getWeight() {
            return -depth;
        }

        @Override
        public String toString() {
            return "d=" + depth;
        }
    }
}
