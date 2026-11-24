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

package org.hkijena.jipipe.api.automation.placement;

import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.api.JIPipeWorkbench;
import org.hkijena.jipipe.api.nodes.JIPipeGraph;
import org.hkijena.jipipe.api.nodes.JIPipeGraphNode;
import org.hkijena.jipipe.api.nodes.JIPipeNodeInfo;
import org.hkijena.jipipe.api.notifications.JIPipeNotificationInbox;
import org.hkijena.jipipe.api.project.JIPipeProject;
import org.hkijena.jipipe.desktop.app.JIPipeDesktopWorkbench;
import org.hkijena.jipipe.desktop.app.grapheditor.commons.JIPipeDesktopGraphCanvasUI;
import org.hkijena.jipipe.desktop.app.grapheditor.commons.canvas.JIPipeDesktopGraphCanvasGrid;
import org.hkijena.jipipe.desktop.app.grapheditor.commons.nodeui.JIPipeDesktopGraphNodeUI;
import org.hkijena.jipipe.desktop.commons.components.tabs.JIPipeDesktopTabPane;
import org.hkijena.jipipe.plugins.cef.JIPipeCefClientService;
import org.scijava.Context;

import java.awt.*;
import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.util.HashMap;
import java.util.Map;

/**
 * Caches the canvas footprint of registered node types in grid cells, for the
 * agent placement protocol's overlap checks (an agent cannot know a node's
 * footprint from the type id alone; the width is name-dependent).
 * The footprint width is measured from a real layout pass of an off-view node
 * UI that is instantiated exactly the way
 * {@link JIPipeDesktopGraphCanvasUI} creates node UIs; the height is
 * {@value #FOOTPRINT_GRID_HEIGHT} cells. Cache key is the node info id.
 * Text-box canvas notes are not cached: their footprint is their declared
 * grid-width/grid-height parameters.
 */
public class NodeFootprintCache {

    /**
     * The fixed footprint height of a node UI, in cells
     * ({@link JIPipeDesktopGraphNodeUI} lays out nodes three grid rows tall).
     */
    public static final int FOOTPRINT_GRID_HEIGHT = 3;

    private final Map<String, Dimension> footprints = new HashMap<>();

    private JIPipeDesktopWorkbench workbench;
    private JIPipeDesktopGraphCanvasUI canvas;

    /**
     * Returns the cached footprint of the node type in grid cells.
     * Measures it on first access.
     * Synchronized: the measurement instantiates Swing UIs, and the automation
     * layer can dispatch operations concurrently.
     *
     * @param info the node info
     * @return the footprint in grid cells (width from a real layout pass, height {@value #FOOTPRINT_GRID_HEIGHT})
     */
    public synchronized Dimension footprintOf(JIPipeNodeInfo info) {
        return footprints.computeIfAbsent(info.getId(), id -> measureFootprint(info));
    }

    /**
     * Clears the cache so the next {@link #footprintOf(JIPipeNodeInfo)} call
     * remeasures. Call after anything that can change a node type's layout
     * (theme or setting changes that affect fonts).
     */
    public void invalidate() {
        footprints.clear();
    }

    /**
     * Measures the footprint by instantiating the node's UI off-view and
     * running its size/layout pass. Swing font metrics work headless without
     * a peer: the node UI falls back to {@link Canvas#getFontMetrics(Font)}.
     *
     * @param info the node info
     * @return the measured footprint in grid cells
     */
    protected Dimension measureFootprint(JIPipeNodeInfo info) {
        try {
            JIPipeGraphNode node = info.newInstance();
            Constructor<? extends JIPipeDesktopGraphNodeUI> constructor = node.getNodeUiClass().getConstructor(
                    JIPipeDesktopWorkbench.class, JIPipeDesktopGraphCanvasUI.class, JIPipeGraphNode.class);
            JIPipeDesktopGraphNodeUI nodeUI = constructor.newInstance(workbench(), canvas(), node);
            int gridWidth = (int) Math.ceil(nodeUI.getWidth() / (double) JIPipeDesktopGraphCanvasGrid.GRID_WIDTH);
            if (gridWidth <= 0) {
                throw new RuntimeException("The measured footprint of node type '" + info.getId() + "' is " + gridWidth
                        + " cells wide: the off-view layout pass produced no width");
            }
            return new Dimension(gridWidth, FOOTPRINT_GRID_HEIGHT);
        } catch (InstantiationException | IllegalAccessException | InvocationTargetException | NoSuchMethodException e) {
            throw new RuntimeException("Could not measure the footprint of node type '" + info.getId() + "'", e);
        }
    }

    /**
     * Returns the canvas that hosts the off-view measurement UIs.
     * It is created on first use and never shown.
     */
    private JIPipeDesktopGraphCanvasUI canvas() {
        if (canvas == null) {
            canvas = new JIPipeDesktopGraphCanvasUI(workbench(), null, new JIPipeGraph(), null, null);
        }
        return canvas;
    }

    /**
     * Returns the workbench of the measurement canvas. A minimal
     * headless-safe implementation: the node UI constructor and its layout
     * pass never call into it beyond queries that tolerate null.
     */
    private JIPipeDesktopWorkbench workbench() {
        if (workbench == null) {
            workbench = new MeasurementWorkbench();
        }
        return workbench;
    }

    /**
     * Minimal {@link JIPipeDesktopWorkbench} for the off-view measurement,
     * modeled after {@link org.hkijena.jipipe.desktop.app.JIPipeDesktopDummyWorkbench}
     * but without the {@code JFrame} field (it would throw a
     * {@link HeadlessException} in headless environments).
     */
    private static class MeasurementWorkbench implements JIPipeDesktopWorkbench {

        private final JIPipeNotificationInbox notificationInbox = new JIPipeNotificationInbox();

        @Override
        public JIPipeCefClientService getCefClientService() {
            return null;
        }

        @Override
        public JIPipeDesktopTabPane getDocumentTabPane() {
            return null;
        }

        @Override
        public Window getWindow() {
            return null;
        }

        @Override
        public boolean isProjectModified() {
            return false;
        }

        @Override
        public void setProjectModified(boolean oldModified) {

        }

        @Override
        public void sendStatusBarText(String text) {

        }

        @Override
        public Context getContext() {
            if (JIPipe.getInstance() != null) {
                return JIPipe.getInstance().getContext();
            } else {
                return new Context();
            }
        }

        @Override
        public JIPipeNotificationInbox getNotificationInbox() {
            return notificationInbox;
        }

        @Override
        public void showMessageDialog(String message, String title) {

        }

        @Override
        public void showErrorDialog(String message, String title) {

        }

        @Override
        public JIPipeProject getProject() {
            return null;
        }
    }
}
