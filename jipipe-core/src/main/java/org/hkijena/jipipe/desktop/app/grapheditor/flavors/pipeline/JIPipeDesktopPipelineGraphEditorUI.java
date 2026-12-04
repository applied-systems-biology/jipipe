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

package org.hkijena.jipipe.desktop.app.grapheditor.flavors.pipeline;

import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.api.JIPipeDocumentation;
import org.hkijena.jipipe.api.SetJIPipeDocumentation;
import org.hkijena.jipipe.api.compartments.algorithms.JIPipeProjectCompartment;
import org.hkijena.jipipe.api.compartments.algorithms.JIPipeProjectCompartmentOutput;
import org.hkijena.jipipe.api.data.JIPipeOutputDataSlot;
import org.hkijena.jipipe.api.grouping.JIPipeNodeGroup;
import org.hkijena.jipipe.api.history.JIPipeDedicatedGraphHistoryJournal;
import org.hkijena.jipipe.api.nodes.*;
import org.hkijena.jipipe.api.nodes.iterationstep.JIPipeIterationStepAlgorithm;
import org.hkijena.jipipe.api.parameters.RegisterJIPipeParameterCollectionContextAction;
import org.hkijena.jipipe.api.project.JIPipeProject;
import org.hkijena.jipipe.api.settings.JIPipeSettingKey;
import org.hkijena.jipipe.api.settings.SettingsBinding;
import org.hkijena.jipipe.desktop.app.JIPipeDesktopProjectWorkbench;
import org.hkijena.jipipe.desktop.app.JIPipeDesktopWorkbench;
import org.hkijena.jipipe.desktop.app.ai.assistant.JIPipeDesktopAIAssistantPanel;
import org.hkijena.jipipe.desktop.app.batchassistant.JIPipeDesktopDataBatchAssistantUI;
import org.hkijena.jipipe.desktop.app.cache.JIPipeDesktopAlgorithmCacheBrowserUI;
import org.hkijena.jipipe.desktop.app.grapheditor.addnodepanel.JIPipeDesktopNodeBrowser;
import org.hkijena.jipipe.desktop.app.grapheditor.commons.JIPipeDesktopGraphEditorLogPanel;
import org.hkijena.jipipe.desktop.app.grapheditor.commons.JIPipeDesktopGraphEditorUI;
import org.hkijena.jipipe.desktop.app.grapheditor.commons.JIPipeDesktopGraphInteractiveObjectUI;
import org.hkijena.jipipe.desktop.app.grapheditor.commons.JIPipeDesktopMapState;
import org.hkijena.jipipe.desktop.app.grapheditor.commons.contextmenu.GraphInteractiveObjectUIContextAction;
import org.hkijena.jipipe.desktop.app.grapheditor.commons.contextmenu.NodeContextActionWrapperUIContextAction;
import org.hkijena.jipipe.desktop.app.grapheditor.commons.contextmenu.actions.*;
import org.hkijena.jipipe.desktop.app.grapheditor.commons.contextmenu.add.AddNewNodeUIContextAction;
import org.hkijena.jipipe.desktop.app.grapheditor.commons.contextmenu.add.AddNewParameterSetNodeUIContextAction;
import org.hkijena.jipipe.desktop.app.grapheditor.commons.contextmenu.add.AddTunnelEntranceUIContextAction;
import org.hkijena.jipipe.desktop.app.grapheditor.commons.contextmenu.add.AddTunnelExitUIContextAction;
import org.hkijena.jipipe.desktop.app.grapheditor.commons.contextmenu.bookmarks.AddBookmarkNodeUIContextAction;
import org.hkijena.jipipe.desktop.app.grapheditor.commons.contextmenu.bookmarks.RemoveBookmarkNodeUIContextAction;
import org.hkijena.jipipe.desktop.app.grapheditor.commons.contextmenu.cache.ClearCacheNodeUIContextAction;
import org.hkijena.jipipe.desktop.app.grapheditor.commons.contextmenu.cache.OpenCacheBrowserInWindowUIContextAction;
import org.hkijena.jipipe.desktop.app.grapheditor.commons.contextmenu.io.*;
import org.hkijena.jipipe.desktop.app.grapheditor.commons.contextmenu.layers.LowerUIContextAction;
import org.hkijena.jipipe.desktop.app.grapheditor.commons.contextmenu.layers.RaiseUIContextAction;
import org.hkijena.jipipe.desktop.app.grapheditor.commons.contextmenu.layers.SendToBackgroundUIContextAction;
import org.hkijena.jipipe.desktop.app.grapheditor.commons.contextmenu.layers.SendToForegroundUIContextAction;
import org.hkijena.jipipe.desktop.app.grapheditor.commons.contextmenu.locking.LockNodeLocationSizeUIContextAction;
import org.hkijena.jipipe.desktop.app.grapheditor.commons.contextmenu.locking.UnlockNodeLocationSizeUIContextAction;
import org.hkijena.jipipe.desktop.app.grapheditor.commons.contextmenu.misc.CollapseIOInterfaceNodeUIContextAction;
import org.hkijena.jipipe.desktop.app.grapheditor.commons.contextmenu.running.*;
import org.hkijena.jipipe.desktop.app.grapheditor.commons.contextmenu.select.InvertSelectionNodeUIContextAction;
import org.hkijena.jipipe.desktop.app.grapheditor.commons.contextmenu.select.SelectAllNodeUIContextAction;
import org.hkijena.jipipe.desktop.app.grapheditor.commons.contextmenu.select.SelectAndMoveNodeHereNodeUIContextAction;
import org.hkijena.jipipe.desktop.app.grapheditor.commons.nodeui.JIPipeDesktopGraphNodeUI;
import org.hkijena.jipipe.desktop.app.grapheditor.commons.nodeui.events.DefaultNodeUIActionRequestedEvent;
import org.hkijena.jipipe.desktop.app.grapheditor.commons.nodeui.events.NodeUIActionRequestedEvent;
import org.hkijena.jipipe.desktop.app.grapheditor.commons.properties.JIPipeDesktopGraphEditorErrorPanel;
import org.hkijena.jipipe.desktop.app.grapheditor.commons.properties.JIPipeDesktopGraphNodeSlotEditorUI;
import org.hkijena.jipipe.desktop.app.grapheditor.findpanel.JIPipeDesktopFindPanel;
import org.hkijena.jipipe.desktop.app.grapheditor.relationspanel.JIPipeDesktopRelationsPanel;
import org.hkijena.jipipe.desktop.app.grapheditor.flavors.groups.JIPipeDesktopNodeGroupUI;
import org.hkijena.jipipe.desktop.app.grapheditor.flavors.pipeline.actions.JIPipeDesktopPipelineGraphEditorRunManager;
import org.hkijena.jipipe.desktop.app.grapheditor.flavors.pipeline.actions.JIPipeDesktopRunAndShowResultsAction;
import org.hkijena.jipipe.desktop.app.grapheditor.flavors.pipeline.actions.JIPipeDesktopUpdateCacheAction;
import org.hkijena.jipipe.desktop.app.grapheditor.flavors.pipeline.contextmenu.*;
import org.hkijena.jipipe.desktop.app.grapheditor.flavors.pipeline.dragdrop.JIPipeCreatePipelineNodesFromDraggedDataDragAndDropBehavior;
import org.hkijena.jipipe.desktop.app.grapheditor.flavors.pipeline.properties.JIPipeDesktopPipelineCodePanel;
import org.hkijena.jipipe.desktop.app.grapheditor.flavors.pipeline.properties.JIPipeDesktopPipelineParametersPanel;
import org.hkijena.jipipe.desktop.app.grapheditor.nodefinder.JIPipeDesktopNodeFinderDialogUI;
import org.hkijena.jipipe.desktop.app.history.JIPipeDesktopHistoryJournalUI;
import org.hkijena.jipipe.desktop.app.settings.JIPipeDesktopRunSetsListEditor;
import org.hkijena.jipipe.desktop.commons.components.parameters.JIPipeDesktopParameterFormPanel;
import org.hkijena.jipipe.desktop.commons.components.tools.JIPipeDesktopExpressionCalculatorUI;
import org.hkijena.jipipe.plugins.parameters.ui.api.JIPipeDesktopScriptParameterEditorUI;
import org.hkijena.jipipe.plugins.ai.AIApplicationSettings;
import org.hkijena.jipipe.plugins.settings.SettingsKeys;
import org.hkijena.jipipe.plugins.settings.application.JIPipeGeneralUIApplicationSettings;
import org.hkijena.jipipe.utils.DocumentationUtils;
import org.hkijena.jipipe.utils.JIPipeResourceManager;
import org.hkijena.jipipe.utils.UIUtils;
import org.hkijena.jipipe.utils.json.JsonUtils;
import org.hkijena.jipipe.utils.ui.JIPipeDesktopDockPanel;

import javax.swing.*;
import java.awt.KeyboardFocusManager;
import java.awt.Component;
import java.awt.event.MouseEvent;
import java.beans.PropertyChangeEvent;
import java.beans.PropertyChangeListener;
import java.lang.reflect.Method;
import java.util.*;
import java.util.stream.Collectors;

/**
 * Editor for a project graph compartment
 */
public class JIPipeDesktopPipelineGraphEditorUI extends JIPipeDesktopGraphEditorUI {

    public static final String DOCK_ADD_NODES = "ADD_NODES";
    public static final String DOCK_NODE_CONTEXT_HELP = "_HELP";
    public static final String DOCK_NODE_CONTEXT_PARAMETERS = "_PARAMETERS";
    public static final String DOCK_NODE_CONTEXT_SLOT_MANAGER = "_SLOT_MANAGER";
    public static final String DOCK_NODE_CONTEXT_INPUT_MANAGER = "_INPUT_MANAGER";
    public static final String DOCK_NODE_CONTEXT_RESULTS = "_RESULTS";

    /**
     * The AI assistant panel, held so {@link #dispose()} can release this
     * editor's AI session listener with the editor (the panel's update sink is
     * registered on the workbench's shared ACP runtime, which outlives
     * individual editor tabs).
     */
    private JIPipeDesktopAIAssistantPanel aiAssistantPanel;

    /**
     * The live binding to {@link SettingsKeys#PIPELINE_DOCK_STATE}. Created
     * lazily (the editor may be built before the settings service exists) and
     * closed in {@link #closeDockStateBinding()} when the editor is disposed.
     */
    private SettingsBinding<JIPipeDesktopDockPanel.State> pipelineDockStateBinding;

    /**
     * Set while this editor writes its own dock layout into the settings
     * document: the write synchronously delivers the new value back to this
     * editor's binding subscriber ({@link #applyPipelineDockState}), and
     * re-applying it would tear down and re-add every displayed panel
     * (the addNotify chain of a live progress panel costs seconds). Foreign
     * writers keep re-applying: their events arrive outside our own write.
     */
    private boolean applyingOwnDockStateWrite;
    /**
     * The "Add nodes" browser, held so {@link #dispose()} can release its
     * pinned-ids binding with the editor.
     */
    private JIPipeDesktopNodeBrowser nodeBrowser;

    /**
     * The keyboard-focus listener of the node-parameters dock, a flush seam of the
     * parameter journal: focus leaving the dock commits its open parameter burst.
     * Installed once per editor (the dock's content is re-created on every node
     * selection, so the listener reads the current dock instead of holding it) and
     * removed in {@link #dispose()}.
     */
    private final PropertyChangeListener parameterDockFocusListener = this::onParameterDockFocusChanged;

    /**
     * @return the AI assistant panel, or null when AI was disabled at build
     * time (the panel is only created when AI is enabled and the workbench
     * is a project workbench)
     */
    public JIPipeDesktopAIAssistantPanel getAiAssistantPanel() {
        return aiAssistantPanel;
    }

    /**
     * Creates a project graph compartment editor
     *
     * @param workbenchUI    The workbench
     * @param algorithmGraph The graph
     * @param compartment    The compartment
     */
    public JIPipeDesktopPipelineGraphEditorUI(JIPipeDesktopWorkbench workbenchUI, JIPipeGraph algorithmGraph, UUID compartment) {
        super(workbenchUI, algorithmGraph, compartment, algorithmGraph.getProject() != null ? algorithmGraph.getProject().getHistoryJournal() : new JIPipeDedicatedGraphHistoryJournal(algorithmGraph));
        KeyboardFocusManager.getCurrentKeyboardFocusManager().addPropertyChangeListener("permanentFocusOwner", parameterDockFocusListener);
        initializeDefaultPanels();

        // Set D&D and Copy&Paste behavior
        initializeContextActions();
    }

    private void initializeContextActions() {
        getCanvasUI().setDragAndDropBehavior(new JIPipeCreatePipelineNodesFromDraggedDataDragAndDropBehavior());
        List<GraphInteractiveObjectUIContextAction> nodeSpecificContextActions = new ArrayList<>();
        if (JIPipeGeneralUIApplicationSettings.getInstance().isAddContextActionsToContextMenu()) {
            for (JIPipeNodeInfo info : JIPipe.getNodes().getRegisteredNodeInfos().values()) {
                for (Method method : info.getInstanceClass().getMethods()) {
                    RegisterJIPipeParameterCollectionContextAction actionAnnotation = method.getAnnotation(RegisterJIPipeParameterCollectionContextAction.class);
                    if (actionAnnotation == null)
                        continue;
                    if (!actionAnnotation.showInContextMenu())
                        continue;
                    SetJIPipeDocumentation documentationAnnotation = method.getAnnotation(SetJIPipeDocumentation.class);
                    if (documentationAnnotation == null) {
                        documentationAnnotation = new JIPipeDocumentation(method.getName(), "");
                    }
                    ImageIcon icon = JIPipeResourceManager.safeIcon16FromResourceManagerSupplier(actionAnnotation.icon(),
                            actionAnnotation.iconResourceManager(),
                            JIPipe.RESOURCES.getIcon16("actions/configure.png"));

                    NodeContextActionWrapperUIContextAction action = new NodeContextActionWrapperUIContextAction(info,
                            documentationAnnotation.name(),
                            DocumentationUtils.getDocumentationDescription(documentationAnnotation),
                            icon,
                            method);
                    nodeSpecificContextActions.add(action);
                }
            }
        }

        List<GraphInteractiveObjectUIContextAction> actions = new ArrayList<>(Arrays.asList(
                new AddNewNodeUIContextAction(),
                new AddNewParameterSetNodeUIContextAction(),
                new AddTunnelEntranceUIContextAction(),
                new AddTunnelExitUIContextAction(),
                GraphInteractiveObjectUIContextAction.SEPARATOR,
                new AddEdgeControlPointUIContextAction(),
                new RemoveEdgeControlPointUIContextAction(),
                new ClearEdgeControlsPointUIContextAction(),
                GraphInteractiveObjectUIContextAction.SEPARATOR,
                new SelectAllNodeUIContextAction(),
                new InvertSelectionNodeUIContextAction(),
                new AddBookmarkNodeUIContextAction(),
                new RemoveBookmarkNodeUIContextAction(),
                GraphInteractiveObjectUIContextAction.SEPARATOR,
                new AlgorithmGraphCutNodeUIContextAction(),
                new AlgorithmGraphCopyNodeUIContextAction(),
                new CopyEdgeUIContextAction(),
                new AlgorithmGraphPasteNodeUIContextAction(),
                new AlgorithmGraphDuplicateNodeUIContextAction(),
                new AlgorithmGraphDuplicateWithInputConnectionsNodeUIContextAction(),
                GraphInteractiveObjectUIContextAction.SEPARATOR,
                new RunAndShowResultsNodeUIContextAction(),
                new UpdateCacheNodeUIContextAction(),
                new OpenCacheBrowserInWindowUIContextAction(),
                GraphInteractiveObjectUIContextAction.SEPARATOR,
                new RunAndShowIntermediateResultsNodeUIContextAction(),
                new UpdateCacheShowIntermediateNodeUIContextAction(),
                new UpdateCacheOnlyPredecessorsNodeUIContextAction(),
                GraphInteractiveObjectUIContextAction.SEPARATOR,
                new ClearCacheNodeUIContextAction(),
                GraphInteractiveObjectUIContextAction.SEPARATOR,
                new IsolateNodesUIContextAction(),
                new GroupNodeUIContextAction(),
                new CollapseIOInterfaceNodeUIContextAction(),
                GraphInteractiveObjectUIContextAction.SEPARATOR,
                new EnableNodeUIContextAction(),
                new DisableNodeUIContextAction(),
                new EnablePassThroughNodeUIContextAction(),
                new DisablePassThroughNodeUIContextAction(),
                new EnableSaveOutputsNodeUIContextAction(),
                new DisableSaveOutputsNodeUIContextAction(),
                new DeleteWorkflowNodesAndEdgesContextAction(),
                GraphInteractiveObjectUIContextAction.SEPARATOR,
                new SendToForegroundUIContextAction(),
                new RaiseUIContextAction(),
                new LowerUIContextAction(),
                new SendToBackgroundUIContextAction(),
                GraphInteractiveObjectUIContextAction.SEPARATOR,
                new SelectAndMoveNodeHereNodeUIContextAction(),
                new LockNodeLocationSizeUIContextAction(),
                new UnlockNodeLocationSizeUIContextAction()
        ));

        // Custom entries (from registry)
        List<GraphInteractiveObjectUIContextAction> registeredEntries = JIPipe.getCustomMenus().getRegisteredContextMenuActions().stream()
                .filter(GraphInteractiveObjectUIContextAction::showInGraphCompartment)
                .sorted(Comparator.comparing(GraphInteractiveObjectUIContextAction::getName))
                .collect(Collectors.toList());
        if (!registeredEntries.isEmpty()) {
            actions.add(GraphInteractiveObjectUIContextAction.SEPARATOR);
            actions.addAll(registeredEntries);
        }

        // Node context actions
        if (!nodeSpecificContextActions.isEmpty()) {
            actions = new ArrayList<>(actions);
            actions.add(GraphInteractiveObjectUIContextAction.SEPARATOR);
            nodeSpecificContextActions.sort(Comparator.comparing(GraphInteractiveObjectUIContextAction::getName));
            actions.addAll(nodeSpecificContextActions);
        }

        getCanvasUI().setContextActions(actions);
    }

    private void initializeDefaultPanels() {
        nodeBrowser = new JIPipeDesktopNodeBrowser(getDesktopWorkbench(), this);

        getDockPanel().addDockPanel(JIPipeDesktopGraphEditorUI.DOCK_CALCULATOR,
                "Calculator",
                JIPipe.RESOURCES.getIcon24("actions/insert-math-expression.png"),
                JIPipeDesktopDockPanel.PanelLocation.TopLeft,
                true,
                0, new JIPipeDesktopExpressionCalculatorUI(getDesktopWorkbench()));
        getDockPanel().addDockPanel(DOCK_ADD_NODES,
                "Add nodes",
                JIPipe.RESOURCES.getIcon24("actions/node-add.png"),
                JIPipeDesktopDockPanel.PanelLocation.TopLeft,
                false,
                JIPipeDesktopDockPanel.UI_ORDER_FIRST, nodeBrowser);
        getDockPanel().addDockPanel(JIPipeDesktopGraphEditorUI.DOCK_FIND,
                "Find",
                JIPipe.RESOURCES.getIcon24("actions/find.png"),
                JIPipeDesktopDockPanel.PanelLocation.TopLeft,
                false,
                0, new JIPipeDesktopFindPanel(getDesktopWorkbench(), this));
        getDockPanel().addDockPanel(JIPipeDesktopGraphEditorUI.DOCK_RELATIONS,
                "Relations",
                JIPipe.RESOURCES.getIcon24("actions/link.png"),
                JIPipeDesktopDockPanel.PanelLocation.TopLeft,
                false,
                0, new JIPipeDesktopRelationsPanel(getDesktopWorkbench(), this));
        getDockPanel().addDockPanel(JIPipeDesktopGraphEditorUI.DOCK_HISTORY,
                "History",
                JIPipe.RESOURCES.getIcon24("actions/edit-undo-history.png"),
                JIPipeDesktopDockPanel.PanelLocation.TopLeft,
                false,
                0, new JIPipeDesktopHistoryJournalUI(getHistoryJournal(), this::getCompartment, getDesktopWorkbench()::sendStatusBarText));
        getDockPanel().addDockPanel(JIPipeDesktopGraphEditorUI.DOCK_LOG,
                "Log",
                JIPipe.RESOURCES.getIcon24("actions/rabbitvcs-show_log.png"),
                JIPipeDesktopDockPanel.PanelLocation.BottomBottom,
                false,
                0, new JIPipeDesktopGraphEditorLogPanel(getDesktopWorkbench()));
        getDockPanel().addDockPanel(DOCK_ERRORS,
                "Errors",
                JIPipe.RESOURCES.getIcon24("actions/dialog-warning-2.png"),
                JIPipeDesktopDockPanel.PanelLocation.BottomRight,
                false,
                0, new JIPipeDesktopGraphEditorErrorPanel(getDesktopWorkbench(), this));

        getDockPanel().addDockPanel(JIPipeDesktopScriptParameterEditorUI.DOCK_CODE,
                "Code",
                JIPipe.RESOURCES.getIcon24("actions/format-text-code.png"),
                JIPipeDesktopDockPanel.PanelLocation.BottomBottom,
                false,
                0,
                new JIPipeDesktopPipelineCodePanel(this));

        // The AI assistant dock: registered only when the AI feature is
        // enabled AND this editor is hosted on a project workbench (the panel
        // needs a project). The enable guard is applied at BUILD time only:
        // a live "enable-ai" toggle while this editor is open does not add or
        // remove the dock (the workbench's own listener rebuilds the status
        // bar item, not the docks). A user who toggles AI live must open a
        // fresh editor tab (or restart) to pick up the dock change - the dock
        // state is re-derived from the setting on every editor build.
        if (AIApplicationSettings.getInstance().isEnableAI()
                && getDesktopWorkbench() instanceof JIPipeDesktopProjectWorkbench projectWorkbench) {
            aiAssistantPanel = new JIPipeDesktopAIAssistantPanel(projectWorkbench);
            getDockPanel().addDockPanel(DOCK_AI_ASSISTANT,
                    "AI",
                    JIPipe.RESOURCES.getIcon24("actions/ai.png"),
                    JIPipeDesktopDockPanel.PanelLocation.TopRight,
                    false,
                    1,
                    aiAssistantPanel);
        }
    }

    @Override
    protected void updateSelection() {
        super.updateSelection();

        getDockPanel().removeDockPanelsIf(p -> p.getId().startsWith("_"));

        if (getSelectionManager().getSelection().size() == 1) {
            JIPipeDesktopGraphInteractiveObjectUI interactiveObjectUI = getSelectionManager().getSelection().iterator().next();
            if (interactiveObjectUI instanceof JIPipeDesktopGraphNodeUI) {
                showSelectedNodeDocks((JIPipeDesktopGraphNodeUI) interactiveObjectUI);
            }
        }
    }

    private void showSelectedNodeDocks(JIPipeDesktopGraphNodeUI nodeUI) {
        JIPipeGraphNode node = nodeUI.getNode();
        JIPipeDesktopPipelineParametersPanel parametersPanel = new JIPipeDesktopPipelineParametersPanel(getDesktopWorkbench(),
                getCanvasUI(),
                node);
        parametersPanel.getParametersUI().getContextHelpEventEmitter().subscribeLambda((source, event) -> {
            getDockPanel().activatePanel(DOCK_NODE_CONTEXT_HELP, true);
        });
        getDockPanel().addDockPanel(DOCK_NODE_CONTEXT_PARAMETERS,
                "Parameters",
                JIPipe.RESOURCES.getIcon24("actions/configure3.png"),
                JIPipeDesktopDockPanel.PanelLocation.TopRight,
                true,
                -80, parametersPanel);
        getDockPanel().addDockPanel(DOCK_NODE_CONTEXT_HELP,
                "Documentation",
                JIPipe.RESOURCES.getIcon24("actions/help-question.png"),
                JIPipeDesktopDockPanel.PanelLocation.BottomRight,
                true,
                0, parametersPanel.getParametersUI().getHelpPanel());
        getDockPanel().addDockPanel(DOCK_NODE_CONTEXT_SLOT_MANAGER,
                "Slots",
                JIPipe.RESOURCES.getIcon24("actions/labplot-editbreaklayout.png"),
                JIPipeDesktopDockPanel.PanelLocation.TopRight,
                false,
                -70, () -> new JIPipeDesktopGraphNodeSlotEditorUI(this, node));
        if (node instanceof JIPipeIterationStepAlgorithm && getDesktopWorkbench() instanceof JIPipeDesktopProjectWorkbench) {
            if (getDesktopWorkbench().getProject() != null) {
                getDockPanel().addDockPanel(
                        DOCK_NODE_CONTEXT_INPUT_MANAGER,
                        "Inputs",
                        JIPipe.RESOURCES.getIcon24("actions/input-management-2.png"),
                        JIPipeDesktopDockPanel.PanelLocation.TopRight,
                        false,
                        -60, () -> new JIPipeDesktopDataBatchAssistantUI((JIPipeDesktopProjectWorkbench) getDesktopWorkbench(), node, () -> {
                            nodeUI.getNodeUIActionRequestedEventEmitter().emit(new NodeUIActionRequestedEvent(nodeUI,
                                    new JIPipeDesktopUpdateCacheAction(false, true, false)));
                        }));
            } else {
                getDockPanel().addDockPanel(
                        DOCK_NODE_CONTEXT_INPUT_MANAGER,
                        "Inputs",
                        JIPipe.RESOURCES.getIcon24("actions/input-management-2.png"),
                        JIPipeDesktopDockPanel.PanelLocation.TopRight,
                        false,
                        -60, new JIPipeDesktopParameterFormPanel(getDesktopWorkbench(), ((JIPipeIterationStepAlgorithm) node).getGenericIterationStepGenerationSettings(),
                                null, JIPipeDesktopParameterFormPanel.WITH_SEARCH_BAR | JIPipeDesktopParameterFormPanel.WITH_SCROLLING));
            }
        }
        if (node instanceof JIPipeAlgorithm && getDesktopWorkbench() instanceof JIPipeDesktopProjectWorkbench) {
            getDockPanel().addDockPanel(DOCK_NODE_CONTEXT_RESULTS,
                    "Results",
                    JIPipe.RESOURCES.getIcon24("actions/network-server-database.png"),
                    JIPipeDesktopDockPanel.PanelLocation.TopRight,
                    false,
                    -50, () -> new JIPipeDesktopAlgorithmCacheBrowserUI((JIPipeDesktopProjectWorkbench) getDesktopWorkbench(),
                            node,
                            getCanvasUI()));
        }
//        if (getDesktopWorkbench() instanceof JIPipeDesktopProjectWorkbench && node instanceof JIPipeAlgorithm &&
//                !getDesktopWorkbench().getProject().getNodeExamples(node.getInfo().getId()).isEmpty()) {
//            getDockPanel().addDockPanel("_EXAMPLES",
//                    "Examples",
//                    JIPipe.RESOURCES.getIcon32("actions/graduation-cap.png"),
//                    JIPipeDesktopDockPanel.PanelLocation.TopRight,
//                    false,
//                    () -> new JIPipeDesktopNodeExamplesUI((JIPipeDesktopProjectWorkbench) getDesktopWorkbench(), (JIPipeAlgorithm) node, getDockPanel()));
//        }
    }


    @Override
    public void onDefaultNodeUIActionRequested(DefaultNodeUIActionRequestedEvent event) {
        JIPipeGraphNode node = event.getUi().getNode();
        if (node instanceof JIPipeNodeGroup) {
            handleOpenNodeGroupAction((JIPipeNodeGroup) node);
        } else if (node instanceof JIPipeProjectCompartmentOutput) {
            handleNavigateToCompartmentAction(event, node);
        } else {
            super.onDefaultNodeUIActionRequested(event);
        }
    }

    private void handleNavigateToCompartmentAction(DefaultNodeUIActionRequestedEvent event, JIPipeGraphNode node) {
        // Open the compartment
        if (!Objects.equals(getCompartment(), node.getCompartmentUUIDInParentGraph()) && getDesktopWorkbench() instanceof JIPipeDesktopProjectWorkbench) {
            // This is an input
            JIPipeDesktopProjectWorkbench projectWorkbench = (JIPipeDesktopProjectWorkbench) getDesktopWorkbench();
            UUID uuid = node.getCompartmentUUIDInParentGraph();
            JIPipeProjectCompartment projectCompartment = projectWorkbench.getProject().getCompartments().get(uuid);
            projectWorkbench.getOrOpenPipelineEditorTab(projectCompartment, true);
        } else if (getDesktopWorkbench() instanceof JIPipeDesktopProjectWorkbench) {
            JIPipeDesktopProjectWorkbench projectWorkbench = (JIPipeDesktopProjectWorkbench) getDesktopWorkbench();
            UUID uuid = node.getCompartmentUUIDInParentGraph();
            JIPipeProjectCompartment projectCompartment = projectWorkbench.getProject().getCompartments().get(uuid);
            JIPipeOutputDataSlot outputSlot = projectCompartment.getFirstOutputSlot();
            JIPipeGraph compartmentGraph = projectWorkbench.getProject().getCompartmentGraph();
            List<JIPipeProjectCompartment> targets = new ArrayList<>();
            for (JIPipeGraphEdge edge : compartmentGraph.getGraph().edgesOf(outputSlot)) {
                JIPipeGraphNode edgeTarget = compartmentGraph.getGraph().getEdgeTarget(edge).getNode();
                if (edgeTarget instanceof JIPipeProjectCompartment && edgeTarget != projectCompartment) {
                    targets.add((JIPipeProjectCompartment) edgeTarget);
                }
            }
            if (targets.size() > 1) {
                JPopupMenu popupMenu = new JPopupMenu();
                for (JIPipeProjectCompartment target : targets) {
                    popupMenu.add(UIUtils.createMenuItem("Go to '" + target.getName() + "'", "Open the '" + target.getName() + "' compartment", JIPipe.RESOURCES.getIcon16("actions/graph-compartment.png"), () -> {
                        projectWorkbench.getOrOpenPipelineEditorTab(target, true);
                    }));
                }
                popupMenu.show(event.getUi().getGraphCanvasUI(),
                        event.getUi().getGraphCanvasUI().getLastMousePosition().x,
                        event.getUi().getGraphCanvasUI().getLastMousePosition().y);
            } else if (targets.size() == 1) {
                projectWorkbench.getOrOpenPipelineEditorTab(targets.get(0), true);
            }
        }
    }

    private void handleOpenNodeGroupAction(JIPipeNodeGroup node) {
        if (getDesktopWorkbench() instanceof JIPipeDesktopProjectWorkbench) {
            JIPipeDesktopNodeGroupUI.openGroupNodeGraph(getDesktopWorkbench(), node, true);
        }
    }

    /**
     * Listens to events of algorithms requesting some action
     *
     * @param event the event
     */
    @Override
    public void onNodeUIActionRequested(NodeUIActionRequestedEvent event) {
        if (event.getAction() instanceof JIPipeDesktopRunAndShowResultsAction) {
            handleRunAndShowResultsAction(event);
        } else if (event.getAction() instanceof JIPipeDesktopUpdateCacheAction) {
            handleUpdateCacheAction(event);
        } else {
            super.onNodeUIActionRequested(event);
        }
    }

    private void handleUpdateCacheAction(NodeUIActionRequestedEvent event) {
        getSelectionManager().selectOnly(event.getUi());
        JIPipeDesktopPipelineGraphEditorRunManager runManager = new JIPipeDesktopPipelineGraphEditorRunManager(getWorkbench().getProject(),
                getCanvasUI(),
                event.getUi(),
                getDockPanel(),
                ((JIPipeDesktopUpdateCacheAction) event.getAction()).isAllowChangePanels());
        runManager.run(false,
                ((JIPipeDesktopUpdateCacheAction) event.getAction()).isStoreIntermediateResults(),
                ((JIPipeDesktopUpdateCacheAction) event.getAction()).isOnlyPredecessors());
    }

    private void handleRunAndShowResultsAction(NodeUIActionRequestedEvent event) {
        getSelectionManager().selectOnly(event.getUi());
        JIPipeDesktopPipelineGraphEditorRunManager runManager = new JIPipeDesktopPipelineGraphEditorRunManager(getWorkbench().getProject(), getCanvasUI(), event.getUi(), getDockPanel(), true);
        runManager.run(true,
                ((JIPipeDesktopRunAndShowResultsAction) event.getAction()).isStoreIntermediateResults(),
                false);
    }

    @Override
    public void beforeOpenContextMenu(JPopupMenu menu) {
        if (getGraph().isProjectGraph()) {
            Set<JIPipeDesktopGraphNodeUI> selectedNodes = getSelectionManager().getSelectionByType(JIPipeDesktopGraphNodeUI.class);
            if (selectedNodes.stream().anyMatch(ui -> ui != null
                    && ((JIPipeDesktopGraphNodeUI) ui).getNode().getInfo().isRunnable())) {
                menu.addSeparator();
                JMenu runSetsMenu = new JMenu("Run sets ...");
                menu.add(runSetsMenu);

                JIPipeDesktopRunSetsListEditor.createRunSetsManagementContextMenu(runSetsMenu,
                        selectedNodes.stream().map(JIPipeDesktopGraphNodeUI::getNode).filter(node -> node.getInfo().isRunnable()).collect(Collectors.toSet()),
                        getDesktopWorkbench());
            }
        }

    }

    @Override
    public void onCanvasEmptyDoubleClick(MouseEvent mouseEvent) {
        JIPipeDesktopNodeFinderDialogUI dialogUI = new JIPipeDesktopNodeFinderDialogUI(getCanvasUI(), null);
        dialogUI.setVisible(true);
    }

    @Override
    protected JIPipeSettingKey<JIPipeDesktopMapState> getMapStateKey() {
        return SettingsKeys.PIPELINE_MAP_STATE;
    }

    @Override
    protected void restoreDockStateFromSettings() {
        if (!JIPipe.isInstantiated()) {
            return;
        }
        pipelineDockStateBinding = JIPipe.getSettingsService().bind(SettingsKeys.PIPELINE_DOCK_STATE);
        applyPipelineDockState(pipelineDockStateBinding.get());
        // A change made by another view (a second pipeline editor, a merged
        // foreign write) re-applies the stored layout live.
        pipelineDockStateBinding.subscribe(this::applyPipelineDockState);
    }

    /**
     * @param state the stored layout; restored only when it differs from the
     *              layout currently shown, so the echo of our own write (the
     *              dock panel saves on every layout change) re-applies nothing
     */
    private void applyPipelineDockState(JIPipeDesktopDockPanel.State state) {
        if (state == null) {
            return;
        }
        // The echo of this editor's own write: the live layout already IS the
        // stored state, so applying it is a pure teardown + re-add of every
        // displayed panel. Skip it; the serialized-equality guard below stays
        // as the second line of defense for foreign writes.
        if (applyingOwnDockStateWrite) {
            return;
        }
        // Self-heal layouts stored by older versions: the activity state of
        // context docks is not part of the persisted layout anymore (#1353),
        // and the legacy "always show right panel" flag becomes the Tools
        // dock pin (#1367)
        state = state.migrated(JIPipeDesktopGraphEditorUI.DOCK_CONTEXT_PANEL).withoutContextDockVisibilities();
        // JIPipeDesktopDockPanel.State has no equals(): compare the serialized
        // form, which is exactly what the document stores.
        if (!JsonUtils.getObjectMapper().valueToTree(state)
                .equals(JsonUtils.getObjectMapper().valueToTree(getDockPanel().getCurrentState().withoutContextDockVisibilities()))) {
            getDockPanel().restoreState(state);
        }
    }

    @Override
    protected void saveDockStateToSettings() {
        if (JIPipe.isInstantiated()) {
            if (pipelineDockStateBinding == null) {
                pipelineDockStateBinding = JIPipe.getSettingsService().bind(SettingsKeys.PIPELINE_DOCK_STATE);
            }
            // set() fires the binding subscribers synchronously inside the
            // call, so the flag is consumed by our own subscriber during the
            // write; a no-op write (unchanged state) fires nothing, and the
            // finally resets the flag so the next foreign change still applies
            applyingOwnDockStateWrite = true;
            try {
                pipelineDockStateBinding.set(getDockPanel().getCurrentState().withoutContextDockVisibilities());
            } finally {
                applyingOwnDockStateWrite = false;
            }
        }
    }

    @Override
    protected void closeDockStateBinding() {
        super.closeDockStateBinding();
        if (pipelineDockStateBinding != null) {
            pipelineDockStateBinding.close();
            pipelineDockStateBinding = null;
        }
    }

    @Override
    public void dispose() {
        KeyboardFocusManager.getCurrentKeyboardFocusManager().removePropertyChangeListener("permanentFocusOwner", parameterDockFocusListener);
        if (aiAssistantPanel != null) {
            aiAssistantPanel.dispose();
            aiAssistantPanel = null;
        }
        if (nodeBrowser != null) {
            nodeBrowser.dispose();
            nodeBrowser = null;
        }
        super.dispose();
    }

    /**
     * Flushes the parameter journal when the keyboard focus leaves the node-parameters dock
     * (the commit point for the burst of the parameter the user just edited): the burst is
     * recorded when the focus moves from a component inside the dock to one outside of it.
     * The keyboard focus manager fires the property change on the event dispatch thread, the
     * same thread every coalescer flush serializes with.
     */
    private void onParameterDockFocusChanged(PropertyChangeEvent event) {
        if (!(event.getOldValue() instanceof Component oldFocus)) {
            return;
        }
        JComponent parameterDock = getDockPanel().getPanelComponent(DOCK_NODE_CONTEXT_PARAMETERS, JComponent.class);
        if (parameterDock == null) {
            return;
        }
        boolean wasInside = SwingUtilities.isDescendingFrom(oldFocus, parameterDock);
        boolean isInside = event.getNewValue() instanceof Component newFocus
                && SwingUtilities.isDescendingFrom(newFocus, parameterDock);
        if (wasInside && !isInside) {
            JIPipeProject project = getDesktopWorkbench().getProject();
            if (project != null) {
                project.flushParameterHistory();
            }
        }
    }

    @Override
    protected void restoreDefaultDockState() {
        JIPipeDesktopDockPanel.State state = new JIPipeDesktopDockPanel.State();
        state.setLeftSplitPaneRatio(0.33);
        state.setRightSplitPaneRatio(0.66);
        state.setLeftPanelWidth(350);
        state.setRightPanelWidth(500);

        state.put(DOCK_ADD_NODES, true, JIPipeDesktopDockPanel.PanelLocation.TopLeft);
        state.put(DOCK_HISTORY, false, JIPipeDesktopDockPanel.PanelLocation.TopLeft);
        state.put(DOCK_LOG, false, JIPipeDesktopDockPanel.PanelLocation.BottomBottom);
        state.put(DOCK_ERRORS, false, JIPipeDesktopDockPanel.PanelLocation.BottomRight);
        state.put(DOCK_NODE_CONTEXT_PARAMETERS, true, JIPipeDesktopDockPanel.PanelLocation.TopRight);
        state.put(DOCK_NODE_CONTEXT_SLOT_MANAGER, false, JIPipeDesktopDockPanel.PanelLocation.TopRight);
        state.put(DOCK_NODE_CONTEXT_INPUT_MANAGER, false, JIPipeDesktopDockPanel.PanelLocation.TopRight);
        state.put(DOCK_NODE_CONTEXT_RESULTS, false, JIPipeDesktopDockPanel.PanelLocation.TopRight);
        state.put(DOCK_NODE_CONTEXT_HELP, true, JIPipeDesktopDockPanel.PanelLocation.BottomRight);

        if (AIApplicationSettings.getInstance().isEnableAI()) {
            state.put(DOCK_AI_ASSISTANT, false, JIPipeDesktopDockPanel.PanelLocation.TopRight);
        }

        state.getPins().put("right", JIPipeDesktopGraphEditorUI.DOCK_CONTEXT_PANEL);

        getDockPanel().restoreState(state);
    }
}
