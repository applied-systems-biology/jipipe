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

package org.hkijena.jipipe.desktop.app.grapheditor.commons.nodeui;

import com.google.common.collect.ImmutableList;
import org.apache.commons.lang3.SystemUtils;
import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.api.JIPipeGraphType;
import org.hkijena.jipipe.api.JIPipeProgressInfo;
import org.hkijena.jipipe.api.cache.JIPipeCache;
import org.hkijena.jipipe.api.compartments.algorithms.JIPipeProjectCompartment;
import org.hkijena.jipipe.api.compartments.algorithms.JIPipeProjectCompartmentOutput;
import org.hkijena.jipipe.api.data.*;
import org.hkijena.jipipe.api.grouping.GraphWrapperAlgorithmInput;
import org.hkijena.jipipe.api.grouping.GraphWrapperAlgorithmOutput;
import org.hkijena.jipipe.api.nodes.JIPipeAlgorithm;
import org.hkijena.jipipe.api.nodes.JIPipeGraph;
import org.hkijena.jipipe.api.nodes.JIPipeGraphNode;
import org.hkijena.jipipe.api.nodes.algorithm.JIPipeParameterSlotAlgorithm;
import org.hkijena.jipipe.api.nodes.iterationstep.JIPipeIterationStepAlgorithm;
import org.hkijena.jipipe.api.nodes.iterationstep.JIPipeIterationStepGenerationSettingsVisualization;
import org.hkijena.jipipe.api.nodes.taxonomy.JIPipeNodeTaxonomyFramework;
import org.hkijena.jipipe.api.nodes.taxonomy.NoFramework;
import org.hkijena.jipipe.api.parameters.JIPipeParameterCollection;
import org.hkijena.jipipe.api.project.JIPipeProject;
import org.hkijena.jipipe.api.runtimepartitioning.JIPipeRuntimePartition;
import org.hkijena.jipipe.desktop.app.JIPipeDesktopProjectWorkbench;
import org.hkijena.jipipe.desktop.app.JIPipeDesktopWorkbench;
import org.hkijena.jipipe.desktop.app.JIPipeDesktopWorkbenchPanel;
import org.hkijena.jipipe.desktop.app.grapheditor.commons.JIPipeDesktopGraphCanvasUI;
import org.hkijena.jipipe.desktop.app.grapheditor.commons.JIPipeDesktopGraphInteractiveObjectUI;
import org.hkijena.jipipe.desktop.app.grapheditor.commons.JIPipeDesktopGraphInteractiveObjectUIUpdateViewCommand;
import org.hkijena.jipipe.desktop.app.grapheditor.commons.canvas.JIPipeDesktopGraphCanvasGrid;
import org.hkijena.jipipe.desktop.app.grapheditor.commons.canvas.JIPipeDesktopGraphCanvasResources;
import org.hkijena.jipipe.desktop.app.grapheditor.commons.contextmenu.GraphInteractiveObjectUIContextAction;
import org.hkijena.jipipe.desktop.app.grapheditor.commons.contextmenu.cache.ClearCacheNodeUIContextAction;
import org.hkijena.jipipe.desktop.app.grapheditor.commons.contextmenu.running.UpdateCacheNodeUIContextAction;
import org.hkijena.jipipe.desktop.app.grapheditor.commons.contextmenu.running.UpdateCacheOnlyPredecessorsNodeUIContextAction;
import org.hkijena.jipipe.desktop.app.grapheditor.commons.contextmenu.running.UpdateCacheShowIntermediateNodeUIContextAction;
import org.hkijena.jipipe.desktop.app.grapheditor.commons.nodeui.events.NodeUIActionRequestedEventEmitter;
import org.hkijena.jipipe.desktop.app.grapheditor.commons.nodeui.managers.*;
import org.hkijena.jipipe.desktop.app.grapheditor.commons.nodeui.triggers.*;
import org.hkijena.jipipe.desktop.commons.nodepatterns.NodePatternRenderer;
import org.hkijena.jipipe.desktop.commons.nodepatterns.NodePatternStyles;
import org.hkijena.jipipe.desktop.commons.theme.JIPipeDesktopModernThemeStyle;
import org.hkijena.jipipe.plugins.settings.application.JIPipeGraphEditorUIApplicationSettings;
import org.hkijena.jipipe.plugins.statistics.items.LongestNodeWidthStatisticsItem;
import org.hkijena.jipipe.utils.*;
import org.hkijena.jipipe.utils.debounce.StaticDebouncer;

import javax.swing.*;
import java.awt.*;
import java.awt.event.MouseEvent;
import java.awt.event.MouseListener;
import java.awt.event.MouseMotionListener;
import java.awt.image.BufferedImage;
import java.util.*;
import java.util.List;

/**
 * UI around an {@link JIPipeGraphNode} instance
 */
public class JIPipeDesktopGraphNodeUI extends JIPipeDesktopWorkbenchPanel implements JIPipeDesktopGraphInteractiveObjectUI, MouseListener, MouseMotionListener,
        JIPipeCache.ModifiedEventListener, JIPipeGraphNode.NodeSlotsChangedEventListener, JIPipeGraph.NodeConnectedEventListener,
        JIPipeGraph.NodeDisconnectedEventListener, JIPipeParameterCollection.ParameterChangedEventListener {
    public static final Color COLOR_DISABLED_1 = new Color(227, 86, 86);
    public static final Color COLOR_DISABLED_2 = new Color(0xc36262);
    public static final Color COLOR_RUN_BUTTON_ICON = new Color(0x22A02D);
    public static final GraphInteractiveObjectUIContextAction[] RUN_NODE_CONTEXT_MENU_ENTRIES = new GraphInteractiveObjectUIContextAction[]{
            new UpdateCacheNodeUIContextAction(),
            new UpdateCacheShowIntermediateNodeUIContextAction(),
            new UpdateCacheOnlyPredecessorsNodeUIContextAction(),
            GraphInteractiveObjectUIContextAction.SEPARATOR,
            new ClearCacheNodeUIContextAction()
    };
    protected final List<JIPipeDesktopGraphNodeUIActiveArea> activeAreas = new ArrayList<>();
    private final JIPipeDesktopGraphNodeUINodeContextMenu nodeContextMenu = new JIPipeDesktopGraphNodeUINodeContextMenu(this);
    private final JIPipeDesktopGraphNodeUIInputConfigContextMenu inputConfigMenu = new JIPipeDesktopGraphNodeUIInputConfigContextMenu(this);
    private final JIPipeDesktopGraphNodeUISlotContextMenu slotContextMenu = new JIPipeDesktopGraphNodeUISlotContextMenu(this);
    private final JIPipeDesktopGraphNodeUIEdgeManager edgeManager = new JIPipeDesktopGraphNodeUIEdgeManager(this);
    private final JIPipeDesktopGraphNodeUISlotManager slotManager = new JIPipeDesktopGraphNodeUISlotManager(this);
    private final JIPipeDesktopGraphNodeUIConnectSlotContextMenu connectSlotContextMenu = new JIPipeDesktopGraphNodeUIConnectSlotContextMenu(this);
    private final JIPipeDesktopGraphCanvasUI graphCanvasUI;
    private final JIPipeGraphNode node;
    private final JIPipeNodeTaxonomyFramework nodeFramework;
    private final Color nodeFillColor;
    private final Color highlightedNodeBorderColor;
    private final LinearGradientPaint nodeDisabledPaint;
    private final LinearGradientPaint nodePassThroughPaint;
    private final boolean slotsInputsEditable;
    private final boolean slotsOutputsEditable;
    private final Map<String, JIPipeDesktopGraphNodeUISlotActiveArea> inputSlotMap = new HashMap<>();
    private final Map<String, JIPipeDesktopGraphNodeUISlotActiveArea> outputSlotMap = new HashMap<>();
    private final Color slotParametersFillColor;
    private final Image nodeIcon;
    private final Font nativeMainFont = new Font(Font.DIALOG, Font.PLAIN, ThemeUtils.getCurrentStyle().getFontSizeNormal());
    private final Font nativeSecondaryFont = new Font(Font.DIALOG, Font.PLAIN, ThemeUtils.getCurrentStyle().getFontSizeSmall());
    private final Font nativeTertiaryFont = new Font(Font.DIALOG, Font.PLAIN, ThemeUtils.getCurrentStyle().getFontSizeTiny());
    private final Color mainTextColor;
    private final boolean nodeGeneratesIterationSteps;
    private final boolean showInputs;
    private final boolean showOutputs;
    private final NodeUIActionRequestedEventEmitter nodeUIActionRequestedEventEmitter = new NodeUIActionRequestedEventEmitter();
    private final boolean nodeIsRunnable;
    private final StaticDebouncer updateViewOnCacheUpdatedDebouncer;
    private final Color nodeBorderColor;
    private final Color slotFillColor;
    private Color buttonFillColor;
    private Color buttonFillColorDarker;
    private JIPipeDesktopGraphNodeUIAddSlotButtonActiveArea addInputSlotArea;
    private JIPipeDesktopGraphNodeUIAddSlotButtonActiveArea addOutputSlotArea;
    private boolean mouseIsEntered = false;
    private double zoom = 1;
    private Font zoomedMainFont;
    private Font zoomedSecondaryFont;
    private Font zoomedTertiaryFont;
    private Font zoomedHighlightedSecondaryFont;
    private JIPipeDesktopGraphNodeUIActiveArea currentActiveArea;
    private BufferedImage nodeBuffer;
    private boolean nodeBufferInvalid = true;
    private boolean buffered = true;
    private Color partitionColor;
    private JIPipeIterationStepGenerationSettingsVisualization iterationStepGenerationSettingsVisualization;

    /**
     * Creates a new UI
     *
     * @param workbench     thr workbench
     * @param graphCanvasUI The graph UI that contains this UI
     * @param node          The algorithm
     */
    public JIPipeDesktopGraphNodeUI(JIPipeDesktopWorkbench workbench, JIPipeDesktopGraphCanvasUI graphCanvasUI, JIPipeGraphNode node) {
        super(workbench);
        this.graphCanvasUI = graphCanvasUI;
        this.node = node;
        this.nodeFramework = node.getInfo().getFramework();
        this.zoom = graphCanvasUI.getZoom();
        this.nodeGeneratesIterationSteps = node instanceof JIPipeIterationStepAlgorithm;
        // Cache events re-run updateSlots + updateSize through the slots path
        // (updateView re-layouts whenever slots is true), so exact-mode badge
        // widths follow count changes; the size flag adds nothing here.
        this.updateViewOnCacheUpdatedDebouncer = new StaticDebouncer(500, () -> updateView(false, true, false));

        this.getNode().getParameterChangedEventEmitter().subscribeWeak(this);
        this.getNode().getNodeSlotsChangedEventEmitter().subscribeWeak(this);

        JIPipeGraph graph = this.graphCanvasUI.getGraph();
        graph.getNodeConnectedEventEmitter().subscribeWeak(this);
        graph.getNodeDisconnectedEventEmitter().subscribeWeak(this);

        if (workbench instanceof JIPipeDesktopProjectWorkbench) {
            workbench.getProject().getCache().getModifiedEventEmitter().subscribeWeak(this);
        }
        JIPipeGraphEditorUIApplicationSettings.getInstance().getParameterChangedEventEmitter().subscribeWeak(this);

        // Node information
        nodeIsRunnable = node.getInfo().isRunnable() || node instanceof JIPipeAlgorithm || node instanceof JIPipeProjectCompartment;

        switch (node) {
            case JIPipeProjectCompartmentOutput ignored -> {
                if (isDisplayedInForeignCompartment()) {
                    showInputs = false;
                    showOutputs = true;
                } else {
                    showInputs = true;
                    showOutputs = true;
                }
            }
            case GraphWrapperAlgorithmInput ignored -> {
                showInputs = false;
                showOutputs = true;
            }
            case GraphWrapperAlgorithmOutput ignored -> {
                showInputs = true;
                showOutputs = false;
            }
            default -> {
                showInputs = true;
                showOutputs = true;
            }
        }

        // Slot information
        if (node.getSlotConfiguration() instanceof JIPipeMutableSlotConfiguration) {
            slotsInputsEditable = ((JIPipeMutableSlotConfiguration) node.getSlotConfiguration()).canModifyInputSlots();
            slotsOutputsEditable = ((JIPipeMutableSlotConfiguration) node.getSlotConfiguration()).canModifyOutputSlots();
        } else {
            slotsInputsEditable = false;
            slotsOutputsEditable = false;
        }

        // Generate colors, icons
        this.nodeIcon = JIPipe.getNodes().getIconFor(node.getInfo()).getImage();
        this.nodeFillColor = ThemeUtils.getNodeFillColor(node.getInfo());
        this.nodeBorderColor = ThemeUtils.getNodeBorderColor(node.getInfo());
        this.highlightedNodeBorderColor = ThemeUtils.getCurrentStyle().getNodeHighlightBorder();
        this.slotFillColor = ThemeUtils.getCurrentStyle().getNodeSlotBackground();
        this.slotParametersFillColor = ColorUtils.mix(getSlotFillColor(), getNodeFillColor(), 0.5);
        if (node.getInfo().isUnstable()) {
            this.mainTextColor = ThemeUtils.getCurrentStyle().getDangerColor();
        } else if (node.getInfo().isDeprecated()) {
            this.mainTextColor = ThemeUtils.getCurrentStyle().getWarningColor();
        } else {
            this.mainTextColor = UIManager.getColor("Label.foreground");
        }
        this.nodeDisabledPaint = new LinearGradientPaint(
                (float) 0, (float) 0, (float) (8), (float) (8),
                new float[]{0, 0.5f, 0.5001f, 1}, new Color[]{COLOR_DISABLED_1, COLOR_DISABLED_1, COLOR_DISABLED_2, COLOR_DISABLED_2}, MultipleGradientPaint.CycleMethod.REPEAT);
        Color desaturatedFillColor = ColorUtils.multiplyHSB(getNodeFillColor(), 1f, 0.25f, 0.8f);
        this.nodePassThroughPaint = new LinearGradientPaint(
                (float) 0, (float) 0, (float) (8), (float) (8),
                new float[]{0, 0.5f, 0.5001f, 1}, new Color[]{desaturatedFillColor, desaturatedFillColor, getNodeFillColor(), getNodeFillColor()}, MultipleGradientPaint.CycleMethod.REPEAT);
        this.buttonFillColor = ColorUtils.multiplyHSB(getSlotFillColor(), 1, 1, 0.95f);
        this.buttonFillColorDarker = ColorUtils.multiplyHSB(getSlotFillColor(), 1, 1, 0.85f);

        // Initialization
        initialize();
        updateView(true, true, true);
    }


    public JIPipeIterationStepGenerationSettingsVisualization getIterationStepGenerationSettingsVisualization() {
        return iterationStepGenerationSettingsVisualization;
    }

    public boolean isBuffered() {
        return buffered;
    }

    public void setBuffered(boolean buffered) {
        this.buffered = buffered;
    }

    public NodeUIActionRequestedEventEmitter getNodeUIActionRequestedEventEmitter() {
        return nodeUIActionRequestedEventEmitter;
    }

    private void initialize() {
        setBackground(getNodeFillColor());
        setBorder(null);
//        setBorder(BorderFactory.createLineBorder(getBorderColor()));
        setLayout(new GridBagLayout());
        setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
    }

    public boolean isNodeRunnable() {
        if (!getNode().getInfo().isRunnable())
            return false;
        if (!(getNode() instanceof JIPipeAlgorithm))
            return false;
        return getNode().getParentGraph().getAttachment(JIPipeGraphType.class) == JIPipeGraphType.Project;
    }

    public boolean isDisplayInputConfigVisualization() {
        return nodeGeneratesIterationSteps && iterationStepGenerationSettingsVisualization != null && iterationStepGenerationSettingsVisualization.isShowVisualization();
    }

    private int getBaseSlotXShift() {
        return isDisplayInputConfigVisualization() ? 22 : 0;
    }

    public double getZoom() {
        return zoom;
    }

    public void setZoom(double zoom) {
        this.zoom = zoom;
        updateView(true, false, true);
    }

    public void updateView(boolean assets, boolean slots, boolean size) {
        updateIterationStepVisualization();
        updateColors();
        if (assets) {
            updateAssets();
        }
        if (slots) {
            updateSlots();
        }
        if (slots || size) {
            updateSize();
            invalidateAndRepaint(true, true);
        }
        updateActiveAreas();
    }

    private void updateIterationStepVisualization() {
        this.iterationStepGenerationSettingsVisualization = getNode() instanceof JIPipeIterationStepAlgorithm ? ((JIPipeIterationStepAlgorithm) getNode()).getGenericIterationStepGenerationSettings().createVisualization() : null;
    }

    protected void updateActiveAreas() {
        activeAreas.clear();

        // Add whole node
        updateWholeNodeActiveAreas();

        // Add slots
        updateSlotActiveAreas();

        // Sort
        activeAreas.sort(Comparator.naturalOrder());
    }

    public Map<String, JIPipeDesktopGraphNodeUISlotActiveArea> getInputSlotMap() {
        return inputSlotMap;
    }

    /**
     * The node's current active areas, sorted by priority (the same list the mouse
     * listeners hit-test, whole-node area last). Returns the live list, not a copy:
     * external consumers (the agent UI probe, which maps a point to the node's run
     * badge, slot, or body) classify a point the way the mouse events do without
     * duplicating the area bookkeeping. Callers must not modify the list.
     */
    public List<JIPipeDesktopGraphNodeUIActiveArea> getActiveAreas() {
        return activeAreas;
    }

    public Map<String, JIPipeDesktopGraphNodeUISlotActiveArea> getOutputSlotMap() {
        return outputSlotMap;
    }

    protected void updateSlotActiveAreas() {

        final int shift = getBaseSlotXShift();

        // Input slots
        for (JIPipeDesktopGraphNodeUISlotActiveArea slotState : inputSlotMap.values()) {
            Rectangle slotArea = new Rectangle((int) Math.round(slotState.getNativeLocation().x * zoom + shift * zoom),
                    (int) Math.round(slotState.getNativeLocation().y * zoom),
                    (int) Math.round(slotState.getNativeWidth() * zoom),
                    (int) Math.round(JIPipeDesktopGraphCanvasGrid.GRID_HEIGHT * zoom));
            slotState.setZoomedHitArea(slotArea);
            activeAreas.add(slotState);

            // Slot button
            double centerY = slotState.getZoomedHitArea().y + slotState.getZoomedHitArea().height / 2.0;
            Rectangle slotButtonArea = new Rectangle((int) Math.round(slotState.getNativeLocation().x * zoom + 8 * zoom + shift * zoom),
                    (int) Math.round(centerY - 11 * zoom),
                    (int) Math.round(22 * zoom),
                    (int) Math.round(22 * zoom));
            JIPipeDesktopGraphNodeUISlotButtonActiveArea slotButtonActiveArea = new JIPipeDesktopGraphNodeUISlotButtonActiveArea(this, slotState);
            slotButtonActiveArea.setZoomedHitArea(slotButtonArea);
            activeAreas.add(slotButtonActiveArea);
        }
        if (addInputSlotArea != null) {
            Rectangle slotArea = new Rectangle((int) Math.round(addInputSlotArea.getNativeLocation().x * zoom + shift * zoom),
                    (int) Math.round(addInputSlotArea.getNativeLocation().y * zoom),
                    (int) Math.round(addInputSlotArea.getNativeWidth() * zoom),
                    (int) Math.round(JIPipeDesktopGraphCanvasGrid.GRID_HEIGHT * zoom));
            addInputSlotArea.setZoomedHitArea(slotArea);
            activeAreas.add(addInputSlotArea);
        }

        // Output slots
        for (JIPipeDesktopGraphNodeUISlotActiveArea slotState : outputSlotMap.values()) {
            Rectangle slotArea = new Rectangle((int) Math.round(slotState.getNativeLocation().x * zoom + shift * zoom),
                    (int) Math.round(slotState.getNativeLocation().y * zoom),
                    (int) Math.round(slotState.getNativeWidth() * zoom),
                    (int) Math.round(JIPipeDesktopGraphCanvasGrid.GRID_HEIGHT * zoom));
            slotState.setZoomedHitArea(slotArea);
            activeAreas.add(slotState);

            // Slot button
            double centerY = slotState.getZoomedHitArea().y + slotState.getZoomedHitArea().height / 2.0;
            Rectangle slotButtonArea = new Rectangle((int) Math.round(slotState.getNativeLocation().x * zoom + 8 * zoom + shift * zoom),
                    (int) Math.round(centerY - 11 * zoom),
                    (int) Math.round(22 * zoom),
                    (int) Math.round(22 * zoom));
            JIPipeDesktopGraphNodeUISlotButtonActiveArea slotButtonActiveArea = new JIPipeDesktopGraphNodeUISlotButtonActiveArea(this, slotState);
            slotButtonActiveArea.setZoomedHitArea(slotButtonArea);
            activeAreas.add(slotButtonActiveArea);
        }
        if (addOutputSlotArea != null) {
            Rectangle slotArea = new Rectangle((int) Math.round(addOutputSlotArea.getNativeLocation().x * zoom + shift * zoom),
                    (int) Math.round(addOutputSlotArea.getNativeLocation().y * zoom),
                    (int) Math.round(addOutputSlotArea.getNativeWidth() * zoom),
                    (int) Math.round(JIPipeDesktopGraphCanvasGrid.GRID_HEIGHT * zoom));
            addOutputSlotArea.setZoomedHitArea(slotArea);
            activeAreas.add(addOutputSlotArea);
        }
    }

    protected void updateWholeNodeActiveAreas() {
        final int shift = getBaseSlotXShift();
        FontMetrics mainFontMetrics;

        if (getGraphics() != null) {
            mainFontMetrics = getGraphics().getFontMetrics(zoomedMainFont);
        } else {
            Canvas c = new Canvas();
            mainFontMetrics = c.getFontMetrics(zoomedMainFont);
        }

        // Whole node
        JIPipeDesktopGraphNodeUIWholeNodeActiveArea wholeNodeActiveArea = new JIPipeDesktopGraphNodeUIWholeNodeActiveArea(this);
        wholeNodeActiveArea.setZoomedHitArea(new Rectangle(0, 0, getWidth(), getHeight()));
        activeAreas.add(wholeNodeActiveArea);

        // Input management visualization
        if (isDisplayInputConfigVisualization()) {
            JIPipeDesktopGraphNodeUIInputConfigActiveArea configActiveArea = new JIPipeDesktopGraphNodeUIInputConfigActiveArea(this);
            configActiveArea.setZoomedHitArea(new Rectangle(0, 0, shift, getHeight()));

            activeAreas.add(configActiveArea);
        }

        // Node button
        if (nodeIsRunnable) {
            int realSlotHeight = JIPipeDesktopGraphCanvasGrid.gridToRealSize(new Dimension(1, 1), zoom).height;
            boolean hasInputs = (!getNode().getInputSlots().isEmpty() || isSlotsInputsEditable()) && isShowInputs();
            boolean hasOutputs = (!getNode().getOutputSlots().isEmpty() || isSlotsOutputsEditable()) && isShowOutputs();

            int centerY;
            if (hasInputs && !hasOutputs) {
                centerY = (getHeight() - realSlotHeight) / 2 + realSlotHeight;
            } else if (!hasInputs && hasOutputs) {
                centerY = (getHeight() - realSlotHeight) / 2;
            } else {
                centerY = getHeight() / 2;
            }

            double nameWidth = getNameWidth(mainFontMetrics);
            double badgeExtraWidth = getBadgeExtraWidth();
            int centerNativeWidth = (int) Math.round(22 * zoom + 22 * zoom + nameWidth + badgeExtraWidth);
            double startX = getWidth() / 2.0 - centerNativeWidth / 2.0 + shift;

            JIPipeDesktopGraphNodeUIRunNodeActiveArea activeArea = new JIPipeDesktopGraphNodeUIRunNodeActiveArea(this);
            activeArea.setZoomedHitArea(new Rectangle((int) Math.round(startX), (int) Math.round(centerY - 11 * zoom), (int) Math.round(22 * zoom), (int) Math.round(22 * zoom)));

            activeAreas.add(activeArea);
        }
    }

    protected void updateColors() {
        // Border colors (partitioning)
        int partition = 0;
        if (getDesktopWorkbench() instanceof JIPipeDesktopProjectWorkbench) {
            if (getNode() instanceof JIPipeAlgorithm) {
                partition = ((JIPipeAlgorithm) getNode()).getRuntimePartition().getIndex();
            } else if (getNode() instanceof JIPipeProjectCompartment) {
//                // Color after output
//                JIPipeCompartmentOutput outputNode = ((JIPipeProjectCompartment) node).getOutputNodes();
//                partition = outputNode.getRuntimePartition().getIndex();
                partition = 0; // Do no coloring
            }
            JIPipeRuntimePartition runtimePartition = getDesktopWorkbench().getProject().getRuntimePartitions().get(partition);
            if (runtimePartition.getColor().isEnabled()) {
                this.partitionColor = runtimePartition.getColor().getContent();
            } else {
                this.partitionColor = null;
            }
        } else {
            this.partitionColor = null;
        }

        this.buttonFillColor = ColorUtils.multiplyHSB(getSlotFillColor(), 1, 1, 0.95f);
        this.buttonFillColorDarker = ColorUtils.multiplyHSB(getSlotFillColor(), 1, 1, 0.85f);

        nodeBufferInvalid = true;
        repaint(50);
        if (SystemUtils.IS_OS_LINUX) {
            Toolkit.getDefaultToolkit().sync();
        }
    }

    protected void updateAssets() {
        // Update fonts
        zoomedMainFont = getNativeMainFont().deriveFont((float) (getNativeMainFont().getSize() * zoom));
        zoomedSecondaryFont = getNativeSecondaryFont().deriveFont((float) (getNativeSecondaryFont().getSize() * zoom));
        zoomedTertiaryFont = getNativeTertiaryFont().deriveFont((float) (getNativeTertiaryFont().getSize() * zoom));
        zoomedHighlightedSecondaryFont = new Font(getNativeSecondaryFont().getFontName(), Font.ITALIC, (int) Math.round(getNativeSecondaryFont().getSize() * zoom));
    }

    /**
     * @return The displayed algorithm
     */
    public JIPipeGraphNode getNode() {
        return node;
    }

    public void updateHotkeyInfo() {
        // TODO
    }

    /**
     * Get the Y location of the bottom part
     *
     * @return y coordinate
     */
    public int getBottomY() {
        return getY() + getHeight();
    }


    @Override
    public void onNodeSlotsChanged(JIPipeGraphNode.NodeSlotsChangedEvent event) {
        if (event.getNode() == getNode()) {
            updateView(false, true, true);
        }
    }

    @Override
    public void onNodeConnected(JIPipeGraph.NodeConnectedEvent event) {
        if (event.getSource().getNode() == getNode() || event.getTarget().getNode() == getNode()) {
            updateView(false, true, true);
        }
    }

    @Override
    public void onNodeDisconnected(JIPipeGraph.NodeDisconnectedEvent event) {
        if (event.getSource().getNode() == getNode() || event.getTarget().getNode() == getNode()) {
            updateView(false, true, true);
        }
    }

    /**
     * Should be triggered when an algorithm's name parameter is changed
     *
     * @param event The generated event
     */
    @Override
    public void onParameterChanged(JIPipeParameterCollection.ParameterChangedEvent event) {
        if (event.getSource() == getNode() && "jipipe:node:name".equals(event.getKey())) {
            updateView(false, false, true);
        } else if (event.getSource() == getNode() && "jipipe:algorithm:enabled".equals(event.getKey())) {
            invalidateAndRepaint(true, false);
        } else if (event.getSource() == getNode() && "jipipe:algorithm:pass-through".equals(event.getKey())) {
            invalidateAndRepaint(true, false);
        } else if (event.getSource() == getNode() && "jipipe:node:bookmarked".equals(event.getKey())) {
            invalidateAndRepaint(false, true);
        } else if (event.getSource() instanceof JIPipeDataSlotInfo) {
            updateView(false, true, true);
        } else if (event.getSource() == getNode() && "jipipe:algorithm:runtime-partition".equals(event.getKey())) {
            updateColors();
            invalidateAndRepaint(true, false);
        } else if (nodeGeneratesIterationSteps && getNode() instanceof JIPipeIterationStepAlgorithm && ((JIPipeIterationStepAlgorithm) getNode()).getGenericIterationStepGenerationSettings() == event.getSource()) {
            updateView(false, false, true);
        } else if ("cache-indicator-view-mode".equals(event.getKey())) {
            updateView(false, true, true);
        }
    }

    /**
     * Recalculates the UI size
     */
    protected void updateSize() {

        FontMetrics mainFontMetrics;
        FontMetrics secondaryFontMetrics;
        FontMetrics tertiaryFontMetrics;

        if (getGraphics() != null) {
            mainFontMetrics = getGraphics().getFontMetrics(getNativeMainFont());
            secondaryFontMetrics = getGraphics().getFontMetrics(getNativeSecondaryFont());
            tertiaryFontMetrics = getGraphics().getFontMetrics(getNativeTertiaryFont());
        } else {
            Canvas c = new Canvas();
            mainFontMetrics = c.getFontMetrics(getNativeMainFont());
            secondaryFontMetrics = c.getFontMetrics(getNativeSecondaryFont());
            tertiaryFontMetrics = c.getFontMetrics(getNativeTertiaryFont());
        }

        JIPipeCacheIndicatorViewMode cacheIndicatorMode =
                JIPipeGraphEditorUIApplicationSettings.getInstance().getCacheIndicatorViewMode();

        double nameWidth;
        if (isDisplayedInForeignCompartment()) {
            JIPipeProject project = getGraphCanvasUI().getWorkbench().getProject();
            JIPipeProjectCompartment projectCompartment = project.getCompartments().get(getNode().getCompartmentUUIDInParentGraph());
            if (projectCompartment != null) {
                nameWidth = Math.max(tertiaryFontMetrics.stringWidth(getDisplayedNodeName()),
                        tertiaryFontMetrics.stringWidth("⮤ " + projectCompartment.getName()));
            } else {
                nameWidth = mainFontMetrics.stringWidth(getDisplayedNodeName());
            }
        } else {
            nameWidth = mainFontMetrics.stringWidth(getDisplayedNodeName());
        }
        double mainWidth = (nodeIsRunnable ? 22 : 0) + getBaseSlotXShift() + (isDrawNodeIcon() ? 22 : 0) + nameWidth + 16
                + badgeExtraNativeWidth();

        // Slot widths
        double sumInputSlotWidths = 0;
        double sumOutputSlotWidths = 0;

        if (isShowInputs()) {

            for (JIPipeInputDataSlot inputSlot : getNode().getInputSlots()) {
                JIPipeDesktopGraphNodeUISlotActiveArea slotState = inputSlotMap.get(inputSlot.getName());
                double nativeWidth = secondaryFontMetrics.stringWidth(getDisplayedSlotLabel(slotState)) + 22 + (isDrawSlotIndicators() ? 22 : 0) + 16;
                slotState.setNativeWidth(nativeWidth);
                slotState.setNativeLocation(new Point((int) sumInputSlotWidths, 0));
                sumInputSlotWidths += nativeWidth;
            }
            if (isSlotsInputsEditable()) {
                addInputSlotArea = new JIPipeDesktopGraphNodeUIAddSlotButtonActiveArea(this, JIPipeSlotType.Input);
                double nativeWidth = 22;
                addInputSlotArea.setNativeWidth(nativeWidth);
                addInputSlotArea.setNativeLocation(new Point((int) sumInputSlotWidths, 0));
                sumInputSlotWidths += nativeWidth;
            } else {
                addInputSlotArea = null;
            }
        }
        if (isShowOutputs()) {

            for (JIPipeDataSlot outputSlots : getNode().getOutputSlots()) {
                JIPipeDesktopGraphNodeUISlotActiveArea slotState = outputSlotMap.get(outputSlots.getName());
                if (slotState == null)
                    continue;
                double nativeWidth = secondaryFontMetrics.stringWidth(getDisplayedSlotLabel(slotState)) + 22
                        + (isDrawSlotIndicators()
                                ? outputIndicatorZoneNativeWidth(tertiaryFontMetrics, cacheIndicatorMode, slotState.getCachedItemCount())
                                : 0)
                        + 16;
                slotState.setNativeWidth(nativeWidth);
                slotState.setNativeLocation(new Point((int) sumOutputSlotWidths, getOutputSlotYLocation()));
                sumOutputSlotWidths += nativeWidth;
            }
            if (isSlotsOutputsEditable()) {
                addOutputSlotArea = new JIPipeDesktopGraphNodeUIAddSlotButtonActiveArea(this, JIPipeSlotType.Output);
                double nativeWidth = 22;
                addOutputSlotArea.setNativeWidth(nativeWidth);
                addOutputSlotArea.setNativeLocation(new Point((int) sumOutputSlotWidths, getOutputSlotYLocation()));
                sumOutputSlotWidths += nativeWidth;
            } else {
                addOutputSlotArea = null;
            }
        }

        // Calculate the grid width
        double maxWidth = Math.max(mainWidth, Math.max(sumInputSlotWidths, sumOutputSlotWidths));
        maxWidth += getBaseSlotXShift();
        int gridWidth = (int) Math.ceil(maxWidth / JIPipeDesktopGraphCanvasGrid.GRID_WIDTH);

        // Correct the slot width to fit the actual native width of the control
        int nativeWidth = JIPipeDesktopGraphCanvasGrid.GRID_WIDTH * gridWidth;

        scaleSlotsNativeWidth(inputSlotMap, addInputSlotArea, nativeWidth, sumInputSlotWidths, isSlotsInputsEditable());
        scaleSlotsNativeWidth(outputSlotMap, addOutputSlotArea, nativeWidth, sumOutputSlotWidths, isSlotsOutputsEditable());

        // Update the real size of the control
        Dimension gridSize = new Dimension(gridWidth, getGridHeight());
        Dimension realSize = JIPipeDesktopGraphCanvasGrid.gridToRealSize(gridSize, zoom);
        setSize(realSize);
        revalidate();

        // Update the active areas
        updateActiveAreas();
    }

    @Override
    public void setBounds(int x, int y, int width, int height) {
        super.setBounds(x, y, width, height);
        if (width > 0) {
            LongestNodeWidthStatisticsItem.reportWidth(width);
        }
    }

    protected int getOutputSlotYLocation() {
        return JIPipeDesktopGraphCanvasGrid.GRID_HEIGHT * 2;
    }

    protected String getDisplayedNodeName() {
        if (node.getInfo().isUnstable()) {
            return getNode().getName() + " (unstable!)";
        }
        if (node.getInfo().isDeprecated()) {
            return getNode().getName() + " (deprecated)";
        }
        return getNode().getName();
    }

    protected int getGridHeight() {
        return 3;
    }

    private void scaleSlotsNativeWidth(Map<String, JIPipeDesktopGraphNodeUISlotActiveArea> slotStateMap, JIPipeDesktopGraphNodeUIAddSlotButtonActiveArea addSlotActiveArea, double nodeWidth, double sumWidth, boolean hasButton) {
//        if(slotStateMap.size() == 1 && hasButton) {
//            return;
//        }
        ;
        boolean excludeButton = false;
        if (!slotStateMap.isEmpty() && hasButton) {
            nodeWidth -= 22;
            sumWidth -= 22;
            excludeButton = true;
        }

        nodeWidth -= getBaseSlotXShift();

//        if(displayInputConfigVisualization) {
//            // Subtract from the calculations here
//            nodeWidth -= 22;
//            sumWidth -= 22;
//        }
        double factor = nodeWidth / sumWidth;
        for (JIPipeDesktopGraphNodeUISlotActiveArea slotState : slotStateMap.values()) {
            slotState.getNativeLocation().x = (int) Math.round(slotState.getNativeLocation().x * factor);
            slotState.setNativeWidth(slotState.getNativeWidth() * factor);
        }
        if (addSlotActiveArea != null) {
            if (!excludeButton) {
                addSlotActiveArea.setNativeWidth(addSlotActiveArea.getNativeWidth() * factor);
            } else {
                addSlotActiveArea.getNativeLocation().x = (int) Math.round(addSlotActiveArea.getNativeLocation().x * factor);
            }
        }
    }

    /**
     * Moves the node to a grid location
     *
     * @param gridLocation the grid location
     * @param force        if false, no overlap check is applied
     * @param save         save the grid location to the node
     * @return if setting the location was successful
     */
    public boolean moveToGridLocation(Point gridLocation, boolean force, boolean save) {
        Point location = JIPipeDesktopGraphCanvasGrid.gridToRealLocation(gridLocation, graphCanvasUI.getZoom());
        if (!force) {
            Rectangle futureBounds = new Rectangle(location.x, location.y, getWidth(), getHeight());
            for (int i = 0; i < graphCanvasUI.getComponentCount(); ++i) {
                Component component = graphCanvasUI.getComponent(i);
                if (component instanceof JIPipeDesktopGraphNodeUI ui) {
                    if (ui != this) {
                        if (ui.getBounds().intersects(futureBounds)) {
                            return false;
                        }
                    }
                }
            }
        }
        if (location.x != getX() || location.y != getY()) {
            setLocation(location);
        }
        if (save) {
            getNode().setNodeUILocationWithin(graphCanvasUI.getCompartmentUUID(), gridLocation);
            getGraphCanvasUI().getDesktopWorkbench().setProjectModified(true);
        }
        return true;
    }

    public Point getStoredGridLocation() {
        return getNode().getNodeUILocationWithin(StringUtils.nullToEmpty(graphCanvasUI.getCompartmentUUID()));
    }

    /**
     * Moves the UI back to the stored grid location
     *
     * @param force if false, no overlap check is applied
     * @return either the location was not set or no stored location is available
     */
    @SuppressWarnings("deprecation")
    public boolean moveToStoredGridLocation(boolean force) {
        Point point = getNode().getNodeUILocationWithin(StringUtils.nullToEmpty(graphCanvasUI.getCompartmentUUID()));
        if (point != null) {
            return moveToGridLocation(point, force, false);
        } else {
            return false;
        }
    }

    /**
     * Returns the location of a slot in relative coordinates
     *
     * @param slot the slot
     * @return coordinates relative to this algorithm UI
     */
    public PointRange getSlotLocation(JIPipeDataSlot slot) {
        JIPipeDesktopGraphNodeUISlotActiveArea slotState;
        if (slot.isInput()) {
            slotState = inputSlotMap.get(slot.getName());
        } else if (slot.isOutput()) {
            slotState = outputSlotMap.get(slot.getName());
        } else {
            return new PointRange(0, 0);
        }
        if (slotState == null || slotState.getNativeLocation() == null) {
            return new PointRange(0, 0);
        }
        if (slot.isInput()) {
            int y = (int) (zoom * slotState.getNativeLocation().y);
            return new PointRange(new Point((int) (zoom * (slotState.getNativeLocation().x + slotState.getNativeWidth() / 2)) + getBaseSlotXShift(), y),
                    new Point((int) (zoom * slotState.getNativeLocation().x) + 8 + getBaseSlotXShift(), y),
                    new Point((int) (zoom * (slotState.getNativeLocation().x + slotState.getNativeWidth())) - 8 + getBaseSlotXShift(), y));
        } else {
            int y = (int) (zoom * (slotState.getNativeLocation().y + JIPipeDesktopGraphCanvasGrid.GRID_HEIGHT));
            return new PointRange(new Point((int) (zoom * (slotState.getNativeLocation().x + slotState.getNativeWidth() / 2)) + getBaseSlotXShift(), y),
                    new Point((int) (zoom * slotState.getNativeLocation().x) + 8 + getBaseSlotXShift(), y),
                    new Point((int) (zoom * (slotState.getNativeLocation().x + slotState.getNativeWidth())) - 8 + getBaseSlotXShift(), y));
        }
    }

    public JIPipeDesktopGraphCanvasUI getGraphCanvasUI() {
        return graphCanvasUI;
    }

    public int getRightX() {
        return getX() + getWidth();
    }

    @Override
    protected void paintComponent(Graphics g) {
        Graphics2D g2 = (Graphics2D) g;

        super.paintComponent(g);

        if (buffered) {
            if (nodeBufferInvalid || nodeBuffer == null || nodeBuffer.getWidth() != getWidth() || nodeBuffer.getHeight() != getHeight()) {
                if (nodeBuffer == null || nodeBuffer.getWidth() != getWidth() || nodeBuffer.getHeight() != getHeight()) {
                    nodeBuffer = new BufferedImage(getWidth(), getHeight(), BufferedImage.TYPE_INT_BGR);
                }
                Graphics2D bufferGraphics = nodeBuffer.createGraphics();
//            bufferGraphics.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
                bufferGraphics.setRenderingHints(graphCanvasUI.getDesktopRenderingHints());
                bufferGraphics.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                bufferGraphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
                paintNode(bufferGraphics);
                bufferGraphics.dispose();
                nodeBufferInvalid = false;
            }

            g2.drawImage(nodeBuffer, 0, 0, getWidth(), getHeight(), null);
        } else {
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            paintNode(g2);
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_OFF);
            g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_OFF);
        }

        try {
            if (getWorkbench().getProject() != null) {
                boolean highlight = getWorkbench().getProject().getRunSetsConfiguration().getUuidCache().contains(getNode().getUUIDInParentGraph().toString());
                if (highlight) {
                    g2.setStroke(JIPipeDesktopGraphCanvasResources.STROKE_THICK);
                    g2.setColor(ThemeUtils.getCurrentStyle().getNodeSlotCached());
                    g2.drawRect(0, 0, getWidth() - 1, getHeight() - 1);
                }
            }
        } catch (Throwable e) {
            e.printStackTrace();
        }

//        for (JIPipeNodeUIActiveArea activeArea : activeAreas) {
//            g2.setPaint(Color.RED);
//            g2.draw(activeArea.getZoomedHitArea());
//        }
    }

    public boolean isDrawShadow() {
        return true;
    }

    public boolean isDisplayedInForeignCompartment() {
        if (graphCanvasUI.getDesktopWorkbench().getProject() == null)
            return false;
        if (getNode().getCompartmentUUIDInParentGraph() != null && graphCanvasUI.getCompartmentUUID() != null) {
            return !Objects.equals(getNode().getCompartmentUUIDInParentGraph(), graphCanvasUI.getCompartmentUUID());
        } else {
            return false;
        }
    }

    protected void paintNode(Graphics2D g2) {

        g2.setPaint(getNodeFillColor());
        g2.fillRect(0, 0, getWidth(), getHeight());

        // Framework signature pattern over the whole body (spec: hatch
        // paints over it, so disabled/pass-through nodes read as disabled).
        JIPipeDesktopModernThemeStyle style = ThemeUtils.getCurrentStyle();
        if (isFrameworkPatternEnabled(style)) {
            NodePatternRenderer.paint(g2, 0, 0, getWidth(), getHeight(),
                    nodeFramework.getPatternStyleId(), nodeFramework.getId(),
                    style.getNodePatternInk(), style.getNodePatternOpacity());
        }

        // Paint disabled/pass-through
        if (getNode() instanceof JIPipeAlgorithm algorithm) {
            if (!algorithm.isEnabled()) {
                g2.setPaint(nodeDisabledPaint);
                g2.fillRect(0, 0, getWidth(), getHeight());
            } else if (algorithm.isPassThrough()) {
                g2.setPaint(nodePassThroughPaint);
                g2.fillRect(0, 0, getWidth(), getHeight());
            }
        }

        if (isDisplayedInForeignCompartment()) {
            g2.setFont(zoomedTertiaryFont);
        } else {
            g2.setFont(zoomedMainFont);
        }

        FontMetrics fontMetrics = g2.getFontMetrics();

        int realSlotHeight = JIPipeDesktopGraphCanvasGrid.gridToRealSize(new Dimension(1, 1), zoom).height;
        boolean hasInputs = !getNode().getInputSlots().isEmpty() || isSlotsInputsEditable();
        boolean hasOutputs = !getNode().getOutputSlots().isEmpty() || isSlotsOutputsEditable();

        // Paint controls
        paintNodeControls(g2, fontMetrics, realSlotHeight, hasInputs && isShowInputs(), hasOutputs && isShowOutputs());

        // Paint slots
        g2.setStroke(JIPipeDesktopGraphCanvasResources.STROKE_UNIT);

        if (hasInputs && isShowInputs()) {
            paintInputSlots(g2, realSlotHeight);
        }
        if (hasOutputs && isShowOutputs()) {
            paintOutputSlots(g2, realSlotHeight);
        }

        // Paint input config visualization
        if (isDisplayInputConfigVisualization()) {
            paintInputConfigVisualization(g2);
        }

        // Paint outside border
        g2.setStroke(JIPipeDesktopGraphCanvasResources.STROKE_UNIT);
        g2.setColor(currentActiveArea instanceof JIPipeDesktopGraphNodeUIWholeNodeActiveArea ? getHighlightedNodeBorderColor() : getNodeBorderColor());
        g2.drawRect(0, 0, getWidth() - 1, getHeight() - 1);
    }

    private void paintInputConfigVisualization(Graphics2D g2) {
        final int shift = getBaseSlotXShift();

        if (getCurrentActiveArea() instanceof JIPipeDesktopGraphNodeUIInputConfigActiveArea) {
            g2.setPaint(Color.getHSBColor(iterationStepGenerationSettingsVisualization.getFillColorHue(),
                    ThemeUtils.getCurrentStyle().getNodeFillSaturation() * 0.8f,
                    ThemeUtils.getCurrentStyle().getNodeFillBrightness()));
        } else {
            g2.setPaint(Color.getHSBColor(iterationStepGenerationSettingsVisualization.getFillColorHue(),
                    ThemeUtils.getCurrentStyle().getNodeFillSaturation() * 0.5f,
                    ThemeUtils.getCurrentStyle().getNodeFillBrightness()));
        }
        g2.fillRect(0, 0, (int) (zoom * shift), getHeight());

        // Draw icons
        Dimension realSize = JIPipeDesktopGraphCanvasGrid.gridToRealSize(new Dimension(1, 1), zoom);
        int zoomedIconSize = (int) Math.round(16 * zoom);
        int startX = (int) Math.round(zoom * 3);
        int startY = (int) Math.round(realSize.height / 2f - (zoom * 16) / 2f);
        if (iterationStepGenerationSettingsVisualization.getIconInput() != null) {
            g2.drawImage(JIPipe.RESOURCES.getIcon16(iterationStepGenerationSettingsVisualization.getIconInput()).getImage(),
                    startX,
                    startY,
                    zoomedIconSize,
                    zoomedIconSize,
                    null);
        }
        if (iterationStepGenerationSettingsVisualization.getIconCenter() != null) {
            Image image = JIPipe.RESOURCES.getVariantResourceAsImage(iterationStepGenerationSettingsVisualization.getIconCenter());
            if (image == null) {
                image = JIPipe.RESOURCES.getIcon16(iterationStepGenerationSettingsVisualization.getIconCenter()).getImage();
            }
            g2.drawImage(image,
                    startX,
                    (int) Math.round((realSize.height * 3 / 2.0f) - (image.getHeight(null) * zoom / 2f)),
                    zoomedIconSize,
                    (int) (image.getHeight(null) * zoom),
                    null);
        }
        if (iterationStepGenerationSettingsVisualization.getIconOutput() != null) {
            g2.drawImage(JIPipe.RESOURCES.getIcon16(iterationStepGenerationSettingsVisualization.getIconOutput()).getImage(),
                    startX,
                    startY + 2 * realSize.height,
                    zoomedIconSize,
                    zoomedIconSize,
                    null);
        }

        g2.setStroke(JIPipeDesktopGraphCanvasResources.STROKE_UNIT);
        g2.setPaint(getNodeBorderColor());
        g2.drawLine((int) (zoom * shift), 0, (int) (zoom * shift), getHeight());
    }


    private void paintOutputSlots(Graphics2D g2, int realSlotHeight) {
        List<JIPipeOutputDataSlot> outputSlots = getNode().getOutputSlots();

        // Slot main filling
        g2.setPaint(getSlotFillColor());
        g2.fillRect(0, getHeight() - realSlotHeight, getWidth(), realSlotHeight);

        int startX = (int) (getBaseSlotXShift() * zoom);

        for (int i = 0; i < outputSlots.size(); i++) {
            JIPipeDataSlot outputSlot = outputSlots.get(i);
            JIPipeDesktopGraphNodeUISlotActiveArea slotState = outputSlotMap.get(outputSlot.getName());

            if (slotState == null)
                continue;

            int slotWidth = (int) Math.round(slotState.getNativeWidth() * zoom);

            // Save the highlight for later
            slotState.setLastFillRect(new Rectangle(startX, getHeight() - realSlotHeight, slotWidth, realSlotHeight));

            // Draw highlight
            if (slotState == currentActiveArea && graphCanvasUI.getToolManager().currentToolAllowsConnectionDragging()) {
                g2.setPaint(getButtonFillColor());
                g2.fillRect(startX, getHeight() - realSlotHeight, slotWidth, realSlotHeight);
            }

            // Draw separator
            if (i > 0) {
                g2.setStroke(JIPipeDesktopGraphCanvasResources.STROKE_UNIT);
                g2.setPaint(getNodeBorderColor());
                g2.drawLine(startX, getHeight() - realSlotHeight, startX, getHeight());
            }

            // Draw slot itself
            paintSlot(g2,
                    slotState,
                    realSlotHeight,
                    startX,
                    slotWidth,
                    slotState.getSlotStatus() == JIPipeDesktopGraphNodeUISlotStatus.Cached
                            && slotState.getCachedItemCount() != null
                            && slotState.getCachedItemCount() > 0
                            ? ThemeUtils.getCurrentStyle().getNodeSlotCached() : null,
                    null,
                    getHeight() - realSlotHeight - 1,
                    (int) Math.round(getHeight() - 4 * zoom),
                    (int) Math.round(getHeight() - 1 - realSlotHeight / 2.0));

            startX += slotWidth;
        }
        if (isSlotsOutputsEditable()) {

            // Draw separator
            if (outputSlots.size() > 1) {
                g2.setStroke(JIPipeDesktopGraphCanvasResources.STROKE_UNIT);
                g2.setPaint(getNodeBorderColor());
                g2.drawLine(startX, getHeight() - realSlotHeight, startX, getHeight());
            }

            // Draw button
            if (addOutputSlotArea != null) {
                int slotWidth = (int) Math.round(addOutputSlotArea.getNativeWidth() * zoom);
                paintAddSlotButton(g2, addOutputSlotArea, slotWidth, realSlotHeight, startX, getHeight() - realSlotHeight);
            }
        }

        // Line above the slots
        g2.setStroke(JIPipeDesktopGraphCanvasResources.STROKE_UNIT);
        g2.setPaint(getNodeBorderColor());
        g2.drawLine(0, getHeight() - realSlotHeight, getWidth(), getHeight() - realSlotHeight);
    }

    private void paintAddSlotButton(Graphics2D g2, JIPipeDesktopGraphNodeUIAddSlotButtonActiveArea activeArea, int slotWidth, int realSlotHeight, int startX, int y) {

        boolean isHighlighted = currentActiveArea instanceof JIPipeDesktopGraphNodeUIAddSlotButtonActiveArea && ((JIPipeDesktopGraphNodeUIAddSlotButtonActiveArea) currentActiveArea).getSlotType() == activeArea.getSlotType();

        g2.setStroke(JIPipeDesktopGraphCanvasResources.STROKE_UNIT);
        g2.setPaint(isHighlighted ? getButtonFillColorDarker() : getButtonFillColor());
        g2.fillRect(startX, y, slotWidth, realSlotHeight);
        g2.setPaint(getNodeBorderColor());
        g2.drawRect(startX, y, slotWidth, realSlotHeight);

        int zoomedSize = (int) Math.round(16 * zoom);

        g2.drawImage(JIPipe.RESOURCES.getIcon16("actions/add.png").getImage(), startX + slotWidth / 2 - zoomedSize / 2, y + realSlotHeight / 2 - zoomedSize / 2, zoomedSize, zoomedSize, null);
    }

    private void paintInputSlots(Graphics2D g2, int realSlotHeight) {
        List<JIPipeInputDataSlot> inputSlots = getNode().getInputSlots();

        // Slot main filling
        g2.setPaint(getSlotFillColor());
        g2.fillRect(0, 0, getWidth(), realSlotHeight);

        int startX = (int) (getBaseSlotXShift() * zoom);

        for (int i = 0; i < inputSlots.size(); i++) {
            JIPipeInputDataSlot inputSlot = inputSlots.get(i);
            JIPipeDesktopGraphNodeUISlotActiveArea slotState = inputSlotMap.get(inputSlot.getName());

            if (slotState == null)
                continue;

            int slotWidth = (int) Math.round(slotState.getNativeWidth() * zoom);

            // Draw parameter slots differently
            JIPipeDataSlotRole slotRole = slotState.getSlot().getInfo().getRole();
            if (slotRole == JIPipeDataSlotRole.Parameters || slotRole == JIPipeDataSlotRole.ParametersLooping) {
                g2.setPaint(getSlotParametersFillColor());
                g2.fillRect(startX, 0, slotWidth, realSlotHeight);
            }

            // Save the highlight for later
            slotState.setLastFillRect(new Rectangle(startX, 0, slotWidth, realSlotHeight));

            // Draw highlight
            if (slotState == currentActiveArea && graphCanvasUI.getToolManager().currentToolAllowsConnectionDragging()) {
                g2.setPaint(getButtonFillColor());
                g2.fillRect(startX, 0, slotWidth, realSlotHeight);
            }

            // Draw separator
            if (i > 0) {
                g2.setStroke(JIPipeDesktopGraphCanvasResources.STROKE_UNIT);
                g2.setPaint(getNodeBorderColor());
                g2.drawLine(startX, 0, startX, realSlotHeight);
            }

            // Draw slot itself
            paintSlot(g2,
                    slotState,
                    realSlotHeight,
                    startX,
                    slotWidth,
                    slotState.getSlotStatus() == JIPipeDesktopGraphNodeUISlotStatus.Unconnected ? ThemeUtils.getCurrentStyle().getNodeSlotDisconnected() : null,
                    slotState.getSlotStatus() == JIPipeDesktopGraphNodeUISlotStatus.Unconnected ? ThemeUtils.getCurrentStyle().getNodeSlotDisconnected() : null,
                    0,
                    (int) Math.round(2 * zoom),
                    (int) Math.round(realSlotHeight / 2.0));

            startX += slotWidth;
        }
        if (isSlotsInputsEditable()) {

            // Draw separator
            if (inputSlots.size() > 1) {
                g2.setStroke(JIPipeDesktopGraphCanvasResources.STROKE_UNIT);
                g2.setPaint(getNodeBorderColor());
                g2.drawLine(startX, 0, startX, realSlotHeight);
            }

            // Draw button
            if (addInputSlotArea != null) {
                int slotWidth = (int) Math.round(addInputSlotArea.getNativeWidth() * zoom);
                paintAddSlotButton(g2, addInputSlotArea, slotWidth, realSlotHeight, startX, 0);
            }
        }

        // Line below the slots
        g2.setStroke(JIPipeDesktopGraphCanvasResources.STROKE_UNIT);
        g2.setPaint(getNodeBorderColor());
        g2.drawLine(0, realSlotHeight, getWidth(), realSlotHeight);
    }

    private void paintSlot(Graphics2D g2, JIPipeDesktopGraphNodeUISlotActiveArea slotState, int realSlotHeight, double startX, int slotWidth, Color indicatorColor, Color indicatorTextColor, int slotY, int indicatorY, int centerY) {

        if (slotState.isSlotLabelIsCustom()) {
            g2.setFont(zoomedHighlightedSecondaryFont);
        } else {
            g2.setFont(zoomedSecondaryFont);
        }

        final double originalStartX = startX;
        boolean hasMouseOver = currentActiveArea == slotState || (currentActiveArea instanceof JIPipeDesktopGraphNodeUISlotButtonActiveArea && ((JIPipeDesktopGraphNodeUISlotButtonActiveArea) currentActiveArea).getUISlot() == slotState);
        boolean hasButtonHover = (currentActiveArea instanceof JIPipeDesktopGraphNodeUISlotButtonActiveArea && ((JIPipeDesktopGraphNodeUISlotButtonActiveArea) currentActiveArea).getUISlot() == slotState);

        // Draw selection
//        g2.setStroke(STROKE_MOUSE_OVER);
//        g2.setPaint(nodeBorderColor);
//        g2.drawRect((int) Math.round(startX) + 1, slotY + 1,slotWidth - 3, realSlotHeight - 3);

        if (indicatorColor != null && !hasMouseOver) {
            g2.setPaint(indicatorColor);
            int x = (int) Math.round(startX + 2 * zoom);
            int width = slotWidth - (int) Math.round(2 * 2 * zoom);
            int height = (int) Math.round(2 * zoom);
            int arc = (int) Math.round(2 * zoom);
            g2.fillRoundRect(x, indicatorY, width, height, arc, arc);
        }
        startX += 8 * zoom;
        Image icon = getDisplayedSlotIcon(slotState);
        if (hasButtonHover) {
            g2.setPaint(getButtonFillColorDarker());
            g2.fillRoundRect((int) Math.round(startX + 2 * zoom), (int) Math.round(centerY - 9 * zoom), (int) Math.round(18 * zoom), (int) Math.round(18 * zoom), 1, 1);
        }
        g2.drawImage(icon, (int) Math.round(startX + 3 * zoom), (int) Math.round(centerY - 8 * zoom), (int) Math.round(16 * zoom), (int) Math.round(16 * zoom), null);
        if (hasMouseOver) {
            g2.setPaint(getNodeBorderColor());
            g2.drawRoundRect((int) Math.round(startX + 2 * zoom), (int) Math.round(centerY - 9 * zoom), (int) Math.round(18 * zoom), (int) Math.round(18 * zoom), 1, 1);
        }

        startX += 22 * zoom;

        // Draw name
        if (indicatorTextColor != null) {
            g2.setPaint(indicatorTextColor);
        } else if (slotState.getSlot().getInfo().isOptional()) {
            g2.setPaint(Color.GRAY);
        } else {
            g2.setPaint(getMainTextColor());
        }
        FontMetrics fontMetrics = g2.getFontMetrics();
        UIUtils.drawStringVerticallyCentered(g2, getDisplayedSlotLabel(slotState), (int) Math.round(startX + 3 * zoom), (int) Math.round(centerY - 1 * zoom), fontMetrics);

        if (isDrawSlotIndicators()) {
            if (slotState.getSlotStatus() == JIPipeDesktopGraphNodeUISlotStatus.Cached) {
                JIPipeCacheIndicatorViewMode mode = JIPipeGraphEditorUIApplicationSettings.getInstance()
                        .getCacheIndicatorViewMode();
                if (mode == JIPipeCacheIndicatorViewMode.Icon) {
                    double iconX = originalStartX + slotWidth - 8 * zoom - 12 * zoom;
                    g2.drawImage(JIPipe.RESOURCES.getIcon12Inverted("actions/database.png").getImage(),
                            (int) Math.round(iconX),
                            (int) Math.round(centerY - 6 * zoom),
                            (int) Math.round(12 * zoom),
                            (int) Math.round(12 * zoom),
                            null);
                } else {
                    Integer count = slotState.getCachedItemCount();
                    int itemCount = count == null ? 0 : count;
                    String label = mode == JIPipeCacheIndicatorViewMode.CompactCount
                            ? JIPipeCacheIndicatorViewMode.formatCompactCount(itemCount)
                            : Integer.toString(itemCount);
                    paintCacheBadge(g2, originalStartX, slotWidth, centerY, label, itemCount > 0);
                }
            } else if (slotState.getSlot().isInput()) {
                ImageIcon uiInputSlotIcon = getNode().getUIInputSlotIcon(slotState.getSlotName());
                if (uiInputSlotIcon != null) {
                    Dimension dimension = getNode().getUIInputSlotIconBaseDimensions(slotState.getSlotName());
                    startX = originalStartX + slotWidth - 8 * zoom - dimension.width * zoom;
                    g2.drawImage(uiInputSlotIcon.getImage(),
                            (int) Math.round(startX),
                            (int) Math.round(centerY - dimension.height / 2.0 * zoom),
                            (int) Math.round(dimension.width * zoom),
                            (int) Math.round(dimension.width * zoom),
                            null);
                }
            }
        }
    }

    protected boolean isDrawSlotIndicators() {
        return true;
    }

    protected boolean isDrawNodeIcon() {
        return true;
    }

    protected String getDisplayedSlotLabel(JIPipeDesktopGraphNodeUISlotActiveArea slotState) {
        return slotState.getSlotLabel();
    }

    protected Image getDisplayedSlotIcon(JIPipeDesktopGraphNodeUISlotActiveArea slotState) {
        return slotState.getIcon();
    }

    private void paintNodeControls(Graphics2D g2, FontMetrics fontMetrics, int realSlotHeight, boolean hasInputs, boolean hasOutputs) {
        final int shift = getBaseSlotXShift();
        int centerY;
        if (hasInputs && !hasOutputs) {
            centerY = (getHeight() - realSlotHeight) / 2 + realSlotHeight;
        } else if (!hasInputs && hasOutputs) {
            centerY = (getHeight() - realSlotHeight) / 2;
        } else {
            centerY = getHeight() / 2;
        }
        {
            String nameLabel = getDisplayedNodeName();
            double nameWidth = getNameWidth(fontMetrics);
            FontMetrics tertiaryFontMetrics = g2.getFontMetrics(zoomedTertiaryFont);
            double badgeExtraWidth = getBadgeExtraWidth();

            int centerNativeWidth = (int) Math.round((nodeIsRunnable ? 22 : 0) * zoom + 22 * zoom + nameWidth + badgeExtraWidth);
            double startX = getWidth() / 2.0 - centerNativeWidth / 2.0 + shift;

            if (nodeIsRunnable) {
                boolean isButtonHighlighted = currentActiveArea instanceof JIPipeDesktopGraphNodeUIRunNodeActiveArea;

                // Draw button
                g2.setPaint(isButtonHighlighted ? getButtonFillColorDarker() : getButtonFillColor());
                g2.fillOval((int) Math.round(startX + 3 * zoom), (int) Math.round(centerY - 8 * zoom), (int) Math.round(16 * zoom), (int) Math.round(16 * zoom));
                g2.setPaint(getNodeBorderColor());
                g2.drawOval((int) Math.round(startX + 3 * zoom), (int) Math.round(centerY - 8 * zoom), (int) Math.round(16 * zoom), (int) Math.round(16 * zoom));

                // Draw play button
                g2.setPaint(COLOR_RUN_BUTTON_ICON);
                g2.fillPolygon(new int[]{(int) Math.round(startX + (6 + 3) * zoom), (int) Math.round(startX + (13 + 3) * zoom), (int) Math.round(startX + (6 + 3) * zoom)},
                        new int[]{(int) Math.round(centerY - (5) * zoom), centerY, (int) Math.round(centerY + (5 + 1) * zoom)},
                        3);

                startX += 22 * zoom;
            }

            // Draw partition
            if (getPartitionColor() != null) {
                g2.setPaint(getPartitionColor());
                g2.fillRoundRect((int) Math.round(startX + 1 * zoom), (int) Math.round(centerY - 9 * zoom), (int) Math.round(20 * zoom), (int) Math.round(18 * zoom), 4, 4);
                g2.setPaint(getNodeBorderColor());
                g2.drawRoundRect((int) Math.round(startX + 1 * zoom), (int) Math.round(centerY - 9 * zoom), (int) Math.round(20 * zoom), (int) Math.round(18 * zoom), 4, 4);
            }

            // Draw icon
            if (isDrawNodeIcon()) {
                g2.drawImage(getNodeIcon(), (int) Math.round(startX + 3 * zoom), (int) Math.round(centerY - 8 * zoom), (int) Math.round(16 * zoom), (int) Math.round(16 * zoom), null);
                startX += 22 * zoom;
            }

            // Draw name
            g2.setPaint(getMainTextColor());
            if (isDisplayedInForeignCompartment()) {
                UIUtils.drawStringVerticallyCentered(g2, nameLabel, (int) Math.round(startX + 3 * zoom), centerY - (fontMetrics.getAscent() + fontMetrics.getLeading()) / 2, fontMetrics);
                JIPipeProject project = getGraphCanvasUI().getWorkbench().getProject();
                JIPipeProjectCompartment projectCompartment = project.getCompartments().get(getNode().getCompartmentUUIDInParentGraph());
                if (projectCompartment != null) {
                    UIUtils.drawStringVerticallyCentered(g2, "* " + projectCompartment.getName(), (int) Math.round(startX + 3 * zoom), centerY + (fontMetrics.getAscent() + fontMetrics.getLeading()) / 2, fontMetrics);
                } else {
                    UIUtils.drawStringVerticallyCentered(g2, nameLabel, (int) Math.round(startX + 3 * zoom), centerY, fontMetrics);
                }
            } else {
                UIUtils.drawStringVerticallyCentered(g2, nameLabel, (int) Math.round(startX + 3 * zoom), centerY, fontMetrics);
            }

            // Draw framework abbreviation chip (after the name, same centered group)
            if (badgeExtraWidth > 0) {
                paintFrameworkBadge(g2, startX + 3 * zoom + nameWidth + 4 * zoom, centerY, tertiaryFontMetrics);
            }
        }
    }

    private double getNameWidth(FontMetrics fontMetrics) {
        double nameWidth;
        String nameLabel = getDisplayedNodeName();

        if (isDisplayedInForeignCompartment()) {
            JIPipeProject project = getGraphCanvasUI().getWorkbench().getProject();
            JIPipeProjectCompartment projectCompartment = project.getCompartments().get(getNode().getCompartmentUUIDInParentGraph());
            if (projectCompartment != null) {
                nameWidth = Math.max(fontMetrics.stringWidth(nameLabel),
                        fontMetrics.stringWidth("* " + projectCompartment.getName()));
            } else {
                nameWidth = fontMetrics.stringWidth(nameLabel);
            }
        } else {
            nameWidth = fontMetrics.stringWidth(nameLabel);
        }
        return nameWidth;
    }

    /**
     * Whether the framework signature pattern is painted for this node
     * (the theme setting is on and the node declares a real framework).
     */
    private boolean isFrameworkPatternEnabled(JIPipeDesktopModernThemeStyle style) {
        return style != null && style.isShowNodeFrameworkPattern()
                && nodeFramework != null && !NoFramework.ID.equals(nodeFramework.getId());
    }

    /**
     * Whether the framework abbreviation chip is painted for this node
     * (the theme setting is on and the node declares a real framework).
     */
    private boolean isFrameworkBadgeEnabled(JIPipeDesktopModernThemeStyle style) {
        return style != null && style.isShowNodeFrameworkBadge()
                && nodeFramework != null && !NoFramework.ID.equals(nodeFramework.getId())
                && NodePatternStyles.family(nodeFramework.getPatternStyleId()) != null;
    }

    /**
     * The width the framework abbreviation chip adds to the centered title-band
     * group, in ZOOMED units. Zero when the chip is not shown.
     * <p>
     * Derived from {@link #badgeExtraNativeWidth()} (one native measurement
     * × zoom) so the title-band centering (drawing), the run-button hit areas,
     * and the node width ({@code updateSize}) can never drift apart
     * (review ruling 20).
     */
    private double getBadgeExtraWidth() {
        return badgeExtraNativeWidth() * zoom;
    }

    /**
     * The width of a cache badge for the given label, in NATIVE units: the
     * label width in the given font plus horizontal padding.
     */
    public static int cacheBadgeNativeWidth(FontMetrics fontMetrics, String label) {
        return fontMetrics.stringWidth(label) + 8;
    }

    /**
     * The badge width of the widest possible compact label, in NATIVE units.
     * The compact format produces either three digits plus a suffix or digit
     * dot digit plus a suffix, so the bound is computed from the widest digit
     * and the widest suffix glyph instead of a fixed reference set (which
     * would assume uniform digit widths).
     */
    private static int compactBadgeReferenceNativeWidth(FontMetrics fontMetrics) {
        int maxDigit = 0;
        for (char c = '0'; c <= '9'; c++) {
            maxDigit = Math.max(maxDigit, fontMetrics.stringWidth(String.valueOf(c)));
        }
        int maxSuffix = 0;
        for (String suffix : new String[]{"K", "M", "B", "T"}) {
            maxSuffix = Math.max(maxSuffix, fontMetrics.stringWidth(suffix));
        }
        int widestForm = Math.max(3 * maxDigit + maxSuffix,
                maxDigit + fontMetrics.stringWidth(".") + maxDigit + maxSuffix);
        return widestForm + 8;
    }

    /**
     * The width of the right-side indicator zone of an OUTPUT slot, in NATIVE
     * units, for the given view mode. Icon mode keeps the legacy 22px zone.
     * Compact mode reserves a fixed, count-independent zone so nodes never
     * resize based on the count. Exact mode reserves the measured badge width
     * of the slot's own count (22 when the slot is not cached and shows no
     * badge), so nodes may resize to fit the badge. Every result keeps the
     * badge right-aligned with a minimum gap to the slot name.
     * <p>
     * Note for headless footprint measurements (the agent placement
     * protocol): a measurement graph has no project, so counts are always
     * null there and an exact-mode slot reserves the 22px zone. A cached
     * slot's real width can then exceed the measured footprint by a grid
     * cell or two; grid rounding usually absorbs this. Compact mode, the
     * default, measures exactly.
     */
    public static int outputIndicatorZoneNativeWidth(FontMetrics badgeFontMetrics,
                                                     JIPipeCacheIndicatorViewMode mode,
                                                     Integer cachedItemCount) {
        if (mode == JIPipeCacheIndicatorViewMode.Icon) {
            return 22;
        }
        if (mode == JIPipeCacheIndicatorViewMode.CompactCount) {
            return Math.max(22, compactBadgeReferenceNativeWidth(badgeFontMetrics) + 12);
        }
        if (cachedItemCount == null) {
            return 22;
        }
        return Math.max(22, cacheBadgeNativeWidth(badgeFontMetrics, Integer.toString(cachedItemCount)) + 12);
    }

    /**
     * The width the framework abbreviation chip adds to the title-band group,
     * in NATIVE units: the gap (4) plus the chip (abbreviation width in the
     * native tertiary font + 6 padding). Zero when the chip is not shown.
     * <p>
     * Measured with {@code getNativeTertiaryFont()} - the same font source
     * {@code updateSize} uses - so all three badge-width sites
     * ({@code updateSize}, {@code paintNodeControls},
     * {@code updateWholeNodeActiveAreas}) share one zoom-independent
     * measurement (review ruling 20).
     */
    private double badgeExtraNativeWidth() {
        if (!isFrameworkBadgeEnabled(ThemeUtils.getCurrentStyle())) {
            return 0;
        }
        return 4 + badgeChipNativeWidth();
    }

    /**
     * The framework abbreviation chip width in NATIVE units: the abbreviation
     * width in the native tertiary font (the same font source {@code updateSize}
     * uses) plus 6 padding.
     */
    private double badgeChipNativeWidth() {
        FontMetrics fontMetrics;
        if (getGraphics() != null) {
            fontMetrics = getGraphics().getFontMetrics(getNativeTertiaryFont());
        } else {
            fontMetrics = new Canvas().getFontMetrics(getNativeTertiaryFont());
        }
        return fontMetrics.stringWidth(nodeFramework.getAbbreviation()) + 6;
    }

    /**
     * Draws the framework abbreviation chip at {@code chipX}, vertically
     * centered on {@code centerY}. Fill = the framework color, 1px border =
     * the node border color, abbreviation in a contrasting color.
     * <p>
     * The chip width is the shared native measurement × zoom (review ruling 20),
     * so the drawn chip always fits the width reserved by
     * {@code updateSize}/{@code getBadgeExtraWidth}.
     */
    private void paintFrameworkBadge(Graphics2D g2, double chipX, int centerY, FontMetrics tertiaryFontMetrics) {
        String abbreviation = nodeFramework.getAbbreviation();
        double chipWidth = badgeChipNativeWidth() * zoom;
        double chipHeight = 14 * zoom;
        double chipY = centerY - chipHeight / 2;
        double arc = 6 * zoom;
        int x = (int) Math.round(chipX);
        int y = (int) Math.round(chipY);
        int w = (int) Math.round(chipWidth);
        int h = (int) Math.round(chipHeight);
        int a = (int) Math.round(arc);

        g2.setPaint(nodeFramework.getColor());
        g2.fillRoundRect(x, y, w, h, a, a);

        g2.setStroke(JIPipeDesktopGraphCanvasResources.STROKE_UNIT);
        g2.setPaint(getNodeBorderColor());
        g2.drawRoundRect(x, y, w, h, a, a);

        // Contrasting text: white on dark/mid chips, black on light ones
        // (simple luminance heuristic; the 12-color palette is mid-tone)
        Color chipColor = nodeFramework.getColor();
        g2.setPaint(contrastingTextColor(chipColor));
        Font originalFont = g2.getFont();
        g2.setFont(zoomedTertiaryFont);
        UIUtils.drawStringVerticallyCentered(g2, abbreviation,
                (int) Math.round(chipX + (chipWidth - tertiaryFontMetrics.stringWidth(abbreviation)) / 2.0),
                centerY, tertiaryFontMetrics);
        g2.setFont(originalFont);
    }

    /**
     * Draws the cache count badge right-aligned inside the slot's indicator
     * zone, vertically centered. The badge width is the shared native
     * measurement times zoom (review ruling 20), so the drawn badge always
     * fits the zone reserved by {@code updateSize}. Green fill for caches
     * with items, the theme's cache-empty color for 0 rows.
     */
    private void paintCacheBadge(Graphics2D g2, double originalStartX, int slotWidth, int centerY, String label, boolean hasItems) {
        FontMetrics nativeTertiaryMetrics;
        if (getGraphics() != null) {
            nativeTertiaryMetrics = getGraphics().getFontMetrics(getNativeTertiaryFont());
        } else {
            nativeTertiaryMetrics = new Canvas().getFontMetrics(getNativeTertiaryFont());
        }
        double badgeWidth = cacheBadgeNativeWidth(nativeTertiaryMetrics, label) * zoom;
        double badgeHeight = 14 * zoom;
        double x = originalStartX + slotWidth - 8 * zoom - badgeWidth;
        double y = centerY - badgeHeight / 2.0;
        int ix = (int) Math.round(x);
        int iy = (int) Math.round(y);
        int iw = (int) Math.round(badgeWidth);
        int ih = (int) Math.round(badgeHeight);
        int arc = (int) Math.round(7 * zoom);

        Color fill = hasItems
                ? ThemeUtils.getCurrentStyle().getNodeSlotCached()
                : ThemeUtils.getCurrentStyle().getNodeSlotCacheEmpty();
        g2.setPaint(fill);
        g2.fillRoundRect(ix, iy, iw, ih, arc, arc);
        g2.setStroke(JIPipeDesktopGraphCanvasResources.STROKE_UNIT);
        g2.setPaint(getNodeBorderColor());
        g2.drawRoundRect(ix, iy, iw, ih, arc, arc);

        Font originalFont = g2.getFont();
        g2.setFont(zoomedTertiaryFont);
        FontMetrics zoomedTertiaryMetrics = g2.getFontMetrics();
        g2.setPaint(contrastingTextColor(fill));
        UIUtils.drawStringVerticallyCentered(g2, label,
                (int) Math.round(x + (badgeWidth - zoomedTertiaryMetrics.stringWidth(label)) / 2.0),
                centerY, zoomedTertiaryMetrics);
        g2.setFont(originalFont);
    }

    /**
     * A text color with contrast on the given fill: white on dark/mid colors,
     * black on light ones (simple luminance heuristic; the shared palettes
     * are mid-tone).
     */
    private static Color contrastingTextColor(Color fill) {
        float luminance = (0.2126f * fill.getRed() + 0.7152f * fill.getGreen() + 0.0722f * fill.getBlue()) / 255f;
        return luminance < 0.6f ? Color.WHITE : Color.BLACK;
    }

    /**
     * Moves the node to the next grid location, given a real location
     *
     * @param location a real location
     * @param force    whether to disable checking for overlaps
     * @param save     store the location in the node
     * @return if setting the location was successful
     */
    public boolean moveToClosestGridPoint(Point location, boolean force, boolean save) {
        Point gridPoint = JIPipeDesktopGraphCanvasGrid.realLocationToGrid(location, graphCanvasUI.getZoom());
        return moveToGridLocation(gridPoint, force, save);
    }

    public JIPipeDesktopGraphNodeUISlotActiveArea pickSlotAtMousePosition(MouseEvent event) {
        MouseEvent converted = SwingUtilities.convertMouseEvent(getGraphCanvasUI(), event, this);
        Point mousePosition = converted.getPoint();
        return pickSlotAtMousePosition(mousePosition);
    }

    public JIPipeDesktopGraphNodeUISlotActiveArea pickSlotAtMousePosition(Point mousePosition) {
        for (JIPipeDesktopGraphNodeUIActiveArea activeArea : activeAreas) {
            if (activeArea instanceof JIPipeDesktopGraphNodeUISlotActiveArea) {
                if (activeArea.getZoomedHitArea().contains(mousePosition)) {
                    return (JIPipeDesktopGraphNodeUISlotActiveArea) activeArea;
                }
            }
        }
        return null;
    }

    public JIPipeDesktopGraphNodeUIActiveArea pickAddSlotAtMousePosition(MouseEvent event) {
        if (addInputSlotArea != null || addOutputSlotArea != null) {
            MouseEvent converted = SwingUtilities.convertMouseEvent(getGraphCanvasUI(), event, this);
            Point mousePosition = converted.getPoint();
            if (addInputSlotArea != null && addInputSlotArea.getZoomedHitArea().contains(mousePosition)) {
                return addInputSlotArea;
            }
            if (addOutputSlotArea != null && addOutputSlotArea.getZoomedHitArea().contains(mousePosition)) {
                return addOutputSlotArea;
            }
        }
        return null;
    }

    public boolean isSlotsInputsEditable() {
        return slotsInputsEditable;
    }

    public boolean isSlotsOutputsEditable() {
        return slotsOutputsEditable;
    }

    public JIPipeDesktopGraphNodeUIAddSlotButtonActiveArea getAddInputSlotArea() {
        return addInputSlotArea;
    }

    public JIPipeDesktopGraphNodeUIAddSlotButtonActiveArea getAddOutputSlotArea() {
        return addOutputSlotArea;
    }

    protected void updateSlots() {
        JIPipeGraph graph = getNode().getParentGraph();

        inputSlotMap.clear();
        outputSlotMap.clear();

        if (isShowInputs()) {
            for (JIPipeInputDataSlot inputSlot : getNode().getInputSlots()) {
                inputSlot.getInfo().getParameterChangedEventEmitter().subscribeWeak(this);

                JIPipeDesktopGraphNodeUISlotActiveArea slotState = new JIPipeDesktopGraphNodeUISlotActiveArea(this, JIPipeSlotType.Input, inputSlot.getName(), inputSlot);
                slotState.setIcon(JIPipe.getDataTypes().getIconFor(inputSlot.getAcceptedDataType()).getImage());
                inputSlotMap.put(inputSlot.getName(), slotState);
                if (StringUtils.isNullOrEmpty(inputSlot.getInfo().getCustomName())) {
                    slotState.setSlotLabel(inputSlot.getName());
                    slotState.setSlotLabelIsCustom(false);
                } else {
                    slotState.setSlotLabel(inputSlot.getInfo().getCustomName());
                    slotState.setSlotLabelIsCustom(true);
                }
                if (slotState.getSlotName().equals(JIPipeParameterSlotAlgorithm.SLOT_PARAMETERS)) {
                    slotState.setSlotLabel("Parameters");
                }
                if (graph != null && graph.containsNode(inputSlot)) {
                    if (!inputSlot.getInfo().isOptional() && graph.getGraph().inDegreeOf(inputSlot) <= 0 && !(inputSlot.getNode() instanceof GraphWrapperAlgorithmInput)) {
                        slotState.setSlotStatus(JIPipeDesktopGraphNodeUISlotStatus.Unconnected);
                    } else {
                        slotState.setSlotStatus(JIPipeDesktopGraphNodeUISlotStatus.Default);
                    }
                }
            }
        }

        Map<String, JIPipeDataTable> cachedData = null;
        if (graph != null && graph.getProject() != null) {
            cachedData = graph.getProject().getCache().query(getNode(), getNode().getUUIDInParentGraph(), new JIPipeProgressInfo());
        }

        if (isShowOutputs()) {
            for (JIPipeDataSlot outputSlot : getNode().getOutputSlots()) {
                outputSlot.getInfo().getParameterChangedEventEmitter().subscribeWeak(this);

                JIPipeDesktopGraphNodeUISlotActiveArea slotState = new JIPipeDesktopGraphNodeUISlotActiveArea(this, JIPipeSlotType.Output, outputSlot.getName(), outputSlot);
                slotState.setIcon(JIPipe.getDataTypes().getIconFor(outputSlot.getAcceptedDataType()).getImage());
                outputSlotMap.put(outputSlot.getName(), slotState);
                if (StringUtils.isNullOrEmpty(outputSlot.getInfo().getCustomName())) {
                    slotState.setSlotLabel(outputSlot.getName());
                    slotState.setSlotLabelIsCustom(false);
                } else {
                    slotState.setSlotLabel(outputSlot.getInfo().getCustomName());
                    slotState.setSlotLabelIsCustom(true);
                }

                if (cachedData != null && cachedData.containsKey(outputSlot.getName())) {
                    slotState.setSlotStatus(JIPipeDesktopGraphNodeUISlotStatus.Cached);
                    slotState.setCachedItemCount(cachedData.get(outputSlot.getName()).getRowCount());
                } else {
                    slotState.setSlotStatus(JIPipeDesktopGraphNodeUISlotStatus.Default);
                }
            }
        }

        // Special case for project compartments
        if (graph != null && graph.getProject() != null && getNode() instanceof JIPipeProjectCompartment) {
            for (Map.Entry<String, JIPipeDesktopGraphNodeUISlotActiveArea> entry : outputSlotMap.entrySet()) {
                JIPipeProjectCompartmentOutput outputNode = ((JIPipeProjectCompartment) getNode()).getOutputNode(entry.getKey());
                if (outputNode != null) {
                    cachedData = graph.getProject().getCache().query(outputNode, outputNode.getUUIDInParentGraph(), new JIPipeProgressInfo());
                    if (cachedData != null && !cachedData.isEmpty()) {
                        entry.getValue().setSlotStatus(JIPipeDesktopGraphNodeUISlotStatus.Cached);
                        int total = 0;
                        for (JIPipeDataTable table : cachedData.values()) {
                            total += table.getRowCount();
                        }
                        entry.getValue().setCachedItemCount(total);
                    }
                }
            }
        }

        updateSize();
    }

    @Override
    public void mouseClicked(MouseEvent e) {
        if (e.getClickCount() == 1) {
            if (currentActiveArea instanceof JIPipeDesktopGraphNodeUISlotButtonActiveArea || currentActiveArea instanceof JIPipeDesktopGraphNodeUISlotActiveArea && SwingUtilities.isRightMouseButton(e)) {
                JIPipeDesktopGraphNodeUISlotActiveArea slotState;
                if (currentActiveArea instanceof JIPipeDesktopGraphNodeUISlotButtonActiveArea) {
                    slotState = ((JIPipeDesktopGraphNodeUISlotButtonActiveArea) currentActiveArea).getUISlot();
                } else if (currentActiveArea instanceof JIPipeDesktopGraphNodeUISlotActiveArea) {
                    slotState = (JIPipeDesktopGraphNodeUISlotActiveArea) currentActiveArea;
                } else {
                    return;
                }
                slotContextMenu.openSlotMenu(slotState, e);
                e.consume();
            } else if (currentActiveArea instanceof JIPipeDesktopGraphNodeUIAddSlotButtonActiveArea) {
                slotManager.openAddSlotDialog(((JIPipeDesktopGraphNodeUIAddSlotButtonActiveArea) currentActiveArea).getSlotType());
                e.consume();
            } else if (currentActiveArea instanceof JIPipeDesktopGraphNodeUIRunNodeActiveArea) {
                nodeContextMenu.openRunNodeMenu(e);
                e.consume();
            } else if (currentActiveArea instanceof JIPipeDesktopGraphNodeUIInputConfigActiveArea) {
                inputConfigMenu.openInputConfigMenu(e);
                e.consume();
            }
        } else {
            if (currentActiveArea instanceof JIPipeDesktopGraphNodeUISlotButtonActiveArea || currentActiveArea instanceof JIPipeDesktopGraphNodeUISlotActiveArea && SwingUtilities.isLeftMouseButton(e)) {
                JIPipeDesktopGraphNodeUISlotActiveArea slotState;
                if (currentActiveArea instanceof JIPipeDesktopGraphNodeUISlotButtonActiveArea) {
                    slotState = ((JIPipeDesktopGraphNodeUISlotButtonActiveArea) currentActiveArea).getUISlot();
                } else if (currentActiveArea instanceof JIPipeDesktopGraphNodeUISlotActiveArea) {
                    slotState = (JIPipeDesktopGraphNodeUISlotActiveArea) currentActiveArea;
                } else {
                    return;
                }
                if (slotState.isInput()) {
                    e.consume();
                    slotManager.openInputAlgorithmFinder(slotState.getSlot());
                } else {
                    e.consume();
                    slotManager.openOutputAlgorithmFinder(slotState.getSlot());
                }
            }
        }
    }


    public JIPipeDesktopGraphNodeUISlotActiveArea getSlotActiveArea(JIPipeDataSlot slot) {
        return slot.isInput() ? inputSlotMap.get(slot.getName()) : outputSlotMap.get(slot.getName());
    }


    @Override
    public void mousePressed(MouseEvent e) {

    }

    @Override
    public void mouseReleased(MouseEvent e) {

    }

    @Override
    public void mouseEntered(MouseEvent e) {
        mouseIsEntered = true;
        updateCurrentActiveArea(e);
        invalidateAndRepaint(true, false);
    }

    @Override
    public void mouseExited(MouseEvent e) {
        mouseIsEntered = false;
        updateCurrentActiveArea(e);
        invalidateAndRepaint(true, false);
    }

    @Override
    public void mouseDragged(MouseEvent e) {

    }

    @Override
    public void mouseMoved(MouseEvent e) {
        updateCurrentActiveArea(e);
    }

    @Override
    public void onCacheModified(JIPipeCache.ModifiedEvent event) {
        updateViewOnCacheUpdatedDebouncer.debounce();
    }

    private void updateCurrentActiveArea(MouseEvent e) {
        if (mouseIsEntered) {
            MouseEvent mouseEvent = SwingUtilities.convertMouseEvent(getGraphCanvasUI(), e, this);
            Point mousePosition = mouseEvent.getPoint();
            for (JIPipeDesktopGraphNodeUIActiveArea activeArea : ImmutableList.copyOf(activeAreas)) {
                if (activeArea.getZoomedHitArea() != null && activeArea.getZoomedHitArea().contains(mousePosition)) {
                    if (currentActiveArea != activeArea) {
                        currentActiveArea = activeArea;
                        invalidateAndRepaint(true, false);
                    }
                    break;
                }
            }
        } else {
            if (currentActiveArea != null) {
                currentActiveArea = null;
                invalidateAndRepaint(true, false);
            }
        }
    }

    public void invalidateAndRepaint(boolean node, boolean canvas) {
        if (node) {
            nodeBufferInvalid = true;
        }
        if (canvas) {
            graphCanvasUI.repaintLowLag();
        } else {
            repaint(50);
        }
    }

    public void paintMinimap(Graphics2D graphics2D, int x, int y, int width, int height, BasicStroke defaultStroke, BasicStroke selectedStroke, Set<JIPipeDesktopGraphInteractiveObjectUI> selection) {
        // Fill
        graphics2D.setColor(getNodeFillColor());
        graphics2D.fillRect(x, y, width, height);

        // Framework signature pattern (under the runtime-partition triangle)
        JIPipeDesktopModernThemeStyle style = ThemeUtils.getCurrentStyle();
        if (isFrameworkPatternEnabled(style)) {
            NodePatternRenderer.paint(graphics2D, x, y, width, height,
                    nodeFramework.getPatternStyleId(), nodeFramework.getId(),
                    style.getNodePatternInk(), style.getNodePatternOpacity());
        }

        // Runtime partition color
        if (getDesktopWorkbench() instanceof JIPipeDesktopProjectWorkbench) {
            if (getNode() instanceof JIPipeAlgorithm) {
                JIPipeRuntimePartition runtimePartition = ((JIPipeDesktopProjectWorkbench) getDesktopWorkbench()).getProject()
                        .getRuntimePartitions().get(((JIPipeAlgorithm) getNode()).getRuntimePartition().getIndex());
                if (runtimePartition.getColor().isEnabled()) {
                    graphics2D.setColor(runtimePartition.getColor().getContent());
                    graphics2D.fillPolygon(new int[]{x, x + width, x + width}, new int[]{y, y, y + height}, 3);
                }
            }
        }

        // Outline
        graphics2D.setStroke(selection.contains(this) ? selectedStroke : defaultStroke);
        if (getNode().isBookmarked()) {
            graphics2D.setColor(new Color(0x33cc33));
        } else {
            graphics2D.setColor(getNodeBorderColor());
        }

        graphics2D.drawRect(x, y, width, height);

        // Icon
        ImageIcon icon = JIPipe.getInstance().getNodes().getIconFor(getNode().getInfo());
        int iconSize = Math.min(16, Math.min(width, height)) - 3;
        if (iconSize > 4) {
            graphics2D.drawImage(icon.getImage(),
                    x + (int) Math.round((width / 2.0) - (iconSize / 2.0)),
                    y + (int) Math.round((height / 2.0) - (iconSize / 2.0)),
                    iconSize,
                    iconSize,
                    null);
        }
    }

    public JIPipeDesktopGraphNodeUIActiveArea getCurrentActiveArea() {
        return currentActiveArea;
    }

    @Override
    public Set<JIPipeGraphNode> getNodes() {
        return Set.of(getNode());
    }

    @Override
    public void updateView(JIPipeDesktopGraphInteractiveObjectUIUpdateViewCommand command) {
        if (command instanceof JIPipeDesktopGraphNodeUIUpdateViewCommand nodeUIUpdateViewCommand) {
            updateView(nodeUIUpdateViewCommand.isUpdateAssets(), nodeUIUpdateViewCommand.isUpdateSlots(), nodeUIUpdateViewCommand.isUpdateSize());
        } else {
            updateView(false, false, false);
        }
    }

    @Override
    public String getDisplayName() {
        return node.getDisplayName();
    }

    @Override
    public String getDescription() {
        return node.getInfo().getDescription().toPlainText();
    }

    @Override
    public Icon getIcon() {
        return node.getInfo().getIcon();
    }

    public JIPipeDesktopGraphNodeUISlotContextMenu getSlotContextMenu() {
        return slotContextMenu;
    }

    public JIPipeDesktopGraphNodeUIEdgeManager getEdgeManager() {
        return edgeManager;
    }

    public JIPipeDesktopGraphNodeUIConnectSlotContextMenu getConnectSlotContextMenu() {
        return connectSlotContextMenu;
    }

    public JIPipeDesktopGraphNodeUISlotManager getSlotManager() {
        return slotManager;
    }

    public JIPipeDesktopGraphNodeUINodeContextMenu getNodeContextMenu() {
        return nodeContextMenu;
    }

    public JIPipeDesktopGraphNodeUIInputConfigContextMenu getInputConfigMenu() {
        return inputConfigMenu;
    }

    public Image getNodeIcon() {
        return nodeIcon;
    }

    public Color getNodeFillColor() {
        return nodeFillColor;
    }

    public Color getHighlightedNodeBorderColor() {
        return highlightedNodeBorderColor;
    }

    public Color getSlotParametersFillColor() {
        return slotParametersFillColor;
    }

    public boolean isShowInputs() {
        return showInputs;
    }

    public boolean isShowOutputs() {
        return showOutputs;
    }

    public Color getNodeBorderColor() {
        return nodeBorderColor;
    }

    public Color getSlotFillColor() {
        return slotFillColor;
    }

    public Color getButtonFillColor() {
        return buttonFillColor;
    }

    public Color getButtonFillColorDarker() {
        return buttonFillColorDarker;
    }

    public Color getPartitionColor() {
        return partitionColor;
    }

    public Font getNativeMainFont() {
        return nativeMainFont;
    }

    public Font getNativeSecondaryFont() {
        return nativeSecondaryFont;
    }

    public Font getNativeTertiaryFont() {
        return nativeTertiaryFont;
    }

    public Color getMainTextColor() {
        return mainTextColor;
    }
}
