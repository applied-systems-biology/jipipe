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

package org.hkijena.jipipe.desktop.app.grapheditor.flavors.compartments;

import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.api.compartments.algorithms.JIPipeProjectCompartment;
import org.hkijena.jipipe.api.history.JIPipeProjectHistoryJournal;
import org.hkijena.jipipe.api.nodes.JIPipeGraphNode;
import org.hkijena.jipipe.api.project.JIPipeProject;
import org.hkijena.jipipe.api.settings.JIPipeSettingKey;
import org.hkijena.jipipe.api.settings.SettingsBinding;
import org.hkijena.jipipe.desktop.app.JIPipeDesktopProjectWorkbench;
import org.hkijena.jipipe.desktop.app.ai.assistant.JIPipeDesktopAIAssistantPanel;
import org.hkijena.jipipe.desktop.app.grapheditor.addnodepanel.JIPipeDesktopNodeBrowser;
import org.hkijena.jipipe.desktop.app.grapheditor.commons.JIPipeDesktopGraphEditorLogPanel;
import org.hkijena.jipipe.desktop.app.grapheditor.commons.JIPipeDesktopGraphEditorUI;
import org.hkijena.jipipe.desktop.app.grapheditor.commons.JIPipeDesktopGraphInteractiveObjectUI;
import org.hkijena.jipipe.desktop.app.grapheditor.commons.JIPipeDesktopMapState;
import org.hkijena.jipipe.desktop.app.grapheditor.commons.contextmenu.GraphInteractiveObjectUIContextAction;
import org.hkijena.jipipe.desktop.app.grapheditor.commons.contextmenu.actions.*;
import org.hkijena.jipipe.desktop.app.grapheditor.commons.contextmenu.add.AddNewCompartmentUIContextAction;
import org.hkijena.jipipe.desktop.app.grapheditor.commons.contextmenu.bookmarks.AddBookmarkNodeUIContextAction;
import org.hkijena.jipipe.desktop.app.grapheditor.commons.contextmenu.bookmarks.RemoveBookmarkNodeUIContextAction;
import org.hkijena.jipipe.desktop.app.grapheditor.commons.contextmenu.cache.ClearCacheNodeUIContextAction;
import org.hkijena.jipipe.desktop.app.grapheditor.commons.contextmenu.layers.LowerUIContextAction;
import org.hkijena.jipipe.desktop.app.grapheditor.commons.contextmenu.layers.RaiseUIContextAction;
import org.hkijena.jipipe.desktop.app.grapheditor.commons.contextmenu.layers.SendToBackgroundUIContextAction;
import org.hkijena.jipipe.desktop.app.grapheditor.commons.contextmenu.layers.SendToForegroundUIContextAction;
import org.hkijena.jipipe.desktop.app.grapheditor.commons.contextmenu.locking.LockNodeLocationSizeUIContextAction;
import org.hkijena.jipipe.desktop.app.grapheditor.commons.contextmenu.locking.UnlockNodeLocationSizeUIContextAction;
import org.hkijena.jipipe.desktop.app.grapheditor.commons.contextmenu.misc.ExportCompartmentAsJsonNodeUIContextAction;
import org.hkijena.jipipe.desktop.app.grapheditor.commons.contextmenu.running.RunAndShowIntermediateResultsNodeUIContextAction;
import org.hkijena.jipipe.desktop.app.grapheditor.commons.contextmenu.running.RunAndShowResultsNodeUIContextAction;
import org.hkijena.jipipe.desktop.app.grapheditor.commons.contextmenu.running.UpdateCacheNodeUIContextAction;
import org.hkijena.jipipe.desktop.app.grapheditor.commons.contextmenu.running.UpdateCacheShowIntermediateNodeUIContextAction;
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
import org.hkijena.jipipe.desktop.app.grapheditor.flavors.compartments.actions.JIPipeDesktopCompartmentsGraphEditorRunManager;
import org.hkijena.jipipe.desktop.app.grapheditor.flavors.compartments.contextmenu.JIPipeDesktopCompartmentsCopyNodeUIContextAction;
import org.hkijena.jipipe.desktop.app.grapheditor.flavors.compartments.contextmenu.JIPipeDesktopCompartmentsCutNodeUIContextAction;
import org.hkijena.jipipe.desktop.app.grapheditor.flavors.compartments.contextmenu.JIPipeDesktopCompartmentsPasteNodeUIContextAction;
import org.hkijena.jipipe.desktop.app.grapheditor.flavors.compartments.dragdrop.JIPipeCreateCompartmentNodesFromDraggedDataDragAndDropBehavior;
import org.hkijena.jipipe.desktop.app.grapheditor.flavors.compartments.properties.JIPipeDesktopCompartmentGraphEditorResultsPanel;
import org.hkijena.jipipe.desktop.app.grapheditor.flavors.compartments.properties.JIPipeDesktopCompartmentsParametersPanel;
import org.hkijena.jipipe.desktop.app.grapheditor.flavors.pipeline.actions.JIPipeDesktopRunAndShowResultsAction;
import org.hkijena.jipipe.desktop.app.grapheditor.flavors.pipeline.actions.JIPipeDesktopUpdateCacheAction;
import org.hkijena.jipipe.desktop.app.history.JIPipeDesktopHistoryJournalUI;
import org.hkijena.jipipe.desktop.app.settings.JIPipeDesktopRunSetsListEditor;
import org.hkijena.jipipe.desktop.commons.components.tools.JIPipeDesktopExpressionCalculatorUI;
import org.hkijena.jipipe.desktop.commons.dialogs.JIPipeDesktopDialogs;
import org.hkijena.jipipe.plugins.ai.AIApplicationSettings;
import org.hkijena.jipipe.plugins.settings.SettingsKeys;
import org.hkijena.jipipe.utils.json.JsonUtils;
import org.hkijena.jipipe.utils.ui.JIPipeDesktopDockPanel;

import javax.swing.*;
import java.awt.event.MouseEvent;
import java.util.*;
import java.util.stream.Collectors;


/**
 * Graph editor UI for a project compartment graph
 */
public class JIPipeDesktopCompartmentsGraphEditorUI extends JIPipeDesktopGraphEditorUI {

    public static final String DOCK_ADD_NODES = "ADD_NODES";
    public static final String DOCK_NODE_CONTEXT_HELP = "_HELP";
    public static final String DOCK_NODE_CONTEXT_PARAMETERS = "_PARAMETERS";
    public static final String DOCK_NODE_CONTEXT_SLOT_MANAGER = "_SLOT_MANAGER";
    public static final String DOCK_NODE_CONTEXT_RESULTS = "_RESULTS";

    /**
     * The live binding to {@link SettingsKeys#COMPARTMENTS_DOCK_STATE}.
     * Created lazily (the editor may be built before the settings service
     * exists) and closed in {@link #closeDockStateBinding()} when the editor
     * is disposed.
     */
    private SettingsBinding<JIPipeDesktopDockPanel.State> compartmentsDockStateBinding;
    /**
     * The "Add nodes" browser, held so {@link #dispose()} can release its
     * pinned-ids binding with the editor.
     */
    private JIPipeDesktopNodeBrowser nodeBrowser;
    /**
     * The AI assistant panel, held so {@link #dispose()} can release this
     * editor's AI session listener with the editor (the panel's update sink is
     * registered on the workbench's shared ACP runtime, which outlives
     * individual editor tabs).
     */
    private JIPipeDesktopAIAssistantPanel aiAssistantPanel;

    /**
     * @param workbenchUI The workbench UI
     */
    public JIPipeDesktopCompartmentsGraphEditorUI(JIPipeDesktopProjectWorkbench workbenchUI) {
        super(workbenchUI, workbenchUI.getProject().getCompartmentGraph(), null, workbenchUI.getProject().getHistoryJournal());
        initializeDefaultPanels();

        getCanvasUI().setDragAndDropBehavior(new JIPipeCreateCompartmentNodesFromDraggedDataDragAndDropBehavior());
        List<GraphInteractiveObjectUIContextAction> actions = Arrays.asList(
                new AddNewCompartmentUIContextAction(),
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
                new JIPipeDesktopCompartmentsCutNodeUIContextAction(),
                new JIPipeDesktopCompartmentsCopyNodeUIContextAction(),
                new CopyEdgeUIContextAction(),
                new JIPipeDesktopCompartmentsPasteNodeUIContextAction(),
                GraphInteractiveObjectUIContextAction.SEPARATOR,
                new RunAndShowResultsNodeUIContextAction(),
                new UpdateCacheNodeUIContextAction(),
                GraphInteractiveObjectUIContextAction.SEPARATOR,
                new RunAndShowIntermediateResultsNodeUIContextAction(),
                new UpdateCacheShowIntermediateNodeUIContextAction(),
                GraphInteractiveObjectUIContextAction.SEPARATOR,
                new ClearCacheNodeUIContextAction(),
                GraphInteractiveObjectUIContextAction.SEPARATOR,
                new ExportCompartmentAsJsonNodeUIContextAction(),
                GraphInteractiveObjectUIContextAction.SEPARATOR,
                new DeleteCompartmentNodesAndEdgesContextAction(),
                GraphInteractiveObjectUIContextAction.SEPARATOR,
                new SendToForegroundUIContextAction(),
                new RaiseUIContextAction(),
                new LowerUIContextAction(),
                new SendToBackgroundUIContextAction(),
                GraphInteractiveObjectUIContextAction.SEPARATOR,
                new SelectAndMoveNodeHereNodeUIContextAction(),
                new LockNodeLocationSizeUIContextAction(),
                new UnlockNodeLocationSizeUIContextAction()
        );
        // Custom entries (from registry)
        List<GraphInteractiveObjectUIContextAction> registeredEntries = JIPipe.getCustomMenus().getRegisteredContextMenuActions().stream()
                .filter(GraphInteractiveObjectUIContextAction::showInCompartmentGraph)
                .sorted(Comparator.comparing(GraphInteractiveObjectUIContextAction::getName))
                .collect(Collectors.toList());
        if (!registeredEntries.isEmpty()) {
            actions.add(GraphInteractiveObjectUIContextAction.SEPARATOR);
            actions.addAll(registeredEntries);
        }
        getCanvasUI().setContextActions(actions);
    }

    /**
     * @return the session-scope compartments sentinel: this editor's journal actions and entries
     * belong to the compartments editing context, not to a displayed compartment (there is none:
     * the editor displays the compartment graph itself, whose nodes carry no membership)
     */
    @Override
    public UUID getEditingContext() {
        return JIPipeProjectHistoryJournal.COMPARTMENTS_CONTEXT;
    }

    /**
     * @return the AI assistant panel, or null when AI was disabled at build
     * time
     */
    public JIPipeDesktopAIAssistantPanel getAiAssistantPanel() {
        return aiAssistantPanel;
    }

    private void initializeDefaultPanels() {
        nodeBrowser = new JIPipeDesktopNodeBrowser(getDesktopWorkbench(), this);

        getDockPanel().addDockPanel(JIPipeDesktopGraphEditorUI.DOCK_CALCULATOR,
                "Calculator",
                JIPipe.RESOURCES.getIcon24("actions/insert-math-expression.png"),
                JIPipeDesktopDockPanel.PanelLocation.TopLeft,
                true,
                0, new JIPipeDesktopExpressionCalculatorUI(getDesktopWorkbench()));
        getDockPanel().addDockPanel(JIPipeDesktopGraphEditorUI.DOCK_HISTORY,
                "History",
                JIPipe.RESOURCES.getIcon24("actions/edit-undo-history.png"),
                JIPipeDesktopDockPanel.PanelLocation.TopLeft,
                false,
                0, new JIPipeDesktopHistoryJournalUI(getHistoryJournal(), () -> JIPipeProjectHistoryJournal.COMPARTMENTS_CONTEXT, getDesktopWorkbench()::sendStatusBarText));
        getDockPanel().addDockPanel(JIPipeDesktopGraphEditorUI.DOCK_LOG,
                "Log",
                JIPipe.RESOURCES.getIcon24("actions/rabbitvcs-show_log.png"),
                JIPipeDesktopDockPanel.PanelLocation.BottomBottom,
                false,
                0, new JIPipeDesktopGraphEditorLogPanel(getDesktopWorkbench()));
        getDockPanel().addDockPanel(DOCK_ADD_NODES,
                "Add nodes",
                JIPipe.RESOURCES.getIcon24("actions/node-add.png"),
                JIPipeDesktopDockPanel.PanelLocation.TopLeft,
                false,
                JIPipeDesktopDockPanel.UI_ORDER_FIRST,
                nodeBrowser);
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
        getDockPanel().addDockPanel(DOCK_ERRORS,
                "Errors",
                JIPipe.RESOURCES.getIcon24("actions/dialog-warning-2.png"),
                JIPipeDesktopDockPanel.PanelLocation.BottomRight,
                false,
                0, new JIPipeDesktopGraphEditorErrorPanel(getDesktopWorkbench(), this));

        // The AI assistant dock (same guard and location as the pipeline
        // editor; the compartments editor is always hosted on a project
        // workbench, so no instanceof check is needed here).
        if (AIApplicationSettings.getInstance().isEnableAI()) {
            aiAssistantPanel = new JIPipeDesktopAIAssistantPanel(getProjectWorkbench());
            getDockPanel().addDockPanel(DOCK_AI_ASSISTANT,
                    "AI",
                    JIPipe.RESOURCES.getIcon24("actions/ai.png"),
                    JIPipeDesktopDockPanel.PanelLocation.TopRight,
                    false,
                    1,
                    aiAssistantPanel);
        }
    }


//    @Override
//    public void installNodeUIFeatures(JIPipeAlgorithmUI ui) {
//        ui.installContextMenu(Arrays.asList(
//                new OpenSettingsAlgorithmContextMenuFeature(),
//                new AddToSelectionAlgorithmContextMenuFeature(),
//                new CutCopyAlgorithmContextMenuFeature(),
//                new DeleteCompartmentContextMenuFeature()
//        ));
//    }

    @Override
    protected void updateSelection() {
        super.updateSelection();

        getDockPanel().removeDockPanelsIf(panel -> panel.getId().startsWith("_"));
        if (getSelectionManager().getSelection().size() == 1) {
            JIPipeDesktopGraphInteractiveObjectUI interactiveObjectUI = getSelectionManager().getSelection().iterator().next();
            if (interactiveObjectUI instanceof JIPipeDesktopGraphNodeUI) {
                showSelectedNodeDocks((JIPipeDesktopGraphNodeUI) interactiveObjectUI);
            }
        }
    }

    private void showSelectedNodeDocks(JIPipeDesktopGraphNodeUI nodeUI) {
        JIPipeGraphNode node = nodeUI.getNode();

        JIPipeDesktopCompartmentsParametersPanel parametersPanel = new JIPipeDesktopCompartmentsParametersPanel(getProjectWorkbench(),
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
                0, parametersPanel);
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
                0, () -> new JIPipeDesktopGraphNodeSlotEditorUI(this, node));
        if (node instanceof JIPipeProjectCompartment && !((JIPipeProjectCompartment) node).getOutputNodes().isEmpty()) {
            getDockPanel().addDockPanel(DOCK_NODE_CONTEXT_RESULTS,
                    "Results",
                    JIPipe.RESOURCES.getIcon24("actions/network-server-database.png"),
                    JIPipeDesktopDockPanel.PanelLocation.TopRight,
                    false,
                    0, () -> new JIPipeDesktopCompartmentGraphEditorResultsPanel(getProjectWorkbench(), (JIPipeProjectCompartment) node, this));
        }
    }

    private JIPipeProject getProject() {
        return getDesktopWorkbench().getProject();
    }

    private JIPipeDesktopProjectWorkbench getProjectWorkbench() {
        return (JIPipeDesktopProjectWorkbench) getDesktopWorkbench();
    }

    public void addCompartment() {
        if (!JIPipeDesktopProjectWorkbench.canAddOrDeleteNodes(getDesktopWorkbench()))
            return;
        JIPipeDesktopDialogs.inputText(this, "Input", "Please enter the name of the compartment", "Compartment")
                .ifPresent(compartmentName -> {
                    if (getHistoryJournal() != null) {
                        getHistoryJournal().snapshotBeforeAddCompartment(compartmentName);
                    }
                    getProject().addCompartment(compartmentName);
                });
    }

    /**
     * Should be triggered when a user double-clicks a graph node to open it in the graph editor
     *
     * @param event Generated event
     */
    @Override
    public void onDefaultNodeUIActionRequested(DefaultNodeUIActionRequestedEvent event) {
        if (event.getUi() != null && event.getUi().getNode() instanceof JIPipeProjectCompartment) {
            handleOpenCompartmentPipelineEditorAction(event);
        } else {
            super.onDefaultNodeUIActionRequested(event);
        }
    }

    private void handleOpenCompartmentPipelineEditorAction(DefaultNodeUIActionRequestedEvent event) {
        getProjectWorkbench().getOrOpenPipelineEditorTab((JIPipeProjectCompartment) event.getUi().getNode(), true);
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
        JIPipeDesktopCompartmentsGraphEditorRunManager runManager = new JIPipeDesktopCompartmentsGraphEditorRunManager(getWorkbench().getProject(),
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
        JIPipeDesktopCompartmentsGraphEditorRunManager runManager = new JIPipeDesktopCompartmentsGraphEditorRunManager(getWorkbench().getProject(), getCanvasUI(), event.getUi(), getDockPanel(), true);
        runManager.run(true,
                ((JIPipeDesktopRunAndShowResultsAction) event.getAction()).isStoreIntermediateResults(),
                false);
    }

    @Override
    public void beforeOpenContextMenu(JPopupMenu menu) {
        Set<JIPipeDesktopGraphNodeUI> selectedNodes = getSelectionManager().getSelectionByType(JIPipeDesktopGraphNodeUI.class);
        if (getGraph().isProjectCompartmentGraph() && selectedNodes.stream().anyMatch(ui -> ui.getNode() instanceof JIPipeProjectCompartment)) {
            menu.addSeparator();
            JMenu runSetsMenu = new JMenu("Run sets ...");
            menu.add(runSetsMenu);

            Set<JIPipeGraphNode> selectedOutputs = new HashSet<>();
            for (JIPipeDesktopGraphNodeUI ui : selectedNodes) {
                if (ui.getNode() instanceof JIPipeProjectCompartment) {
                    selectedOutputs.add(ui.getNode());
                }
            }

            JIPipeDesktopRunSetsListEditor.createRunSetsManagementContextMenu(runSetsMenu,
                    selectedOutputs,
                    getProjectWorkbench());
        }
    }

    @Override
    public void onCanvasEmptyDoubleClick(MouseEvent mouseEvent) {
        addCompartment();
    }

    @Override
    protected JIPipeSettingKey<JIPipeDesktopMapState> getMapStateKey() {
        return SettingsKeys.COMPARTMENTS_MAP_STATE;
    }

    @Override
    protected void restoreDockStateFromSettings() {
        if (!JIPipe.isInstantiated()) {
            return;
        }
        compartmentsDockStateBinding = JIPipe.getSettingsService().bind(SettingsKeys.COMPARTMENTS_DOCK_STATE);
        applyCompartmentsDockState(compartmentsDockStateBinding.get());
        // A change made by another view (a second compartments editor, a
        // merged foreign write) re-applies the stored layout live.
        compartmentsDockStateBinding.subscribe(this::applyCompartmentsDockState);
    }

    /**
     * @param state the stored layout; restored only when it differs from the
     *              layout currently shown, so the echo of our own write (the
     *              dock panel saves on every layout change) re-applies nothing
     */
    private void applyCompartmentsDockState(JIPipeDesktopDockPanel.State state) {
        if (state == null) {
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
            if (compartmentsDockStateBinding == null) {
                compartmentsDockStateBinding = JIPipe.getSettingsService().bind(SettingsKeys.COMPARTMENTS_DOCK_STATE);
            }
            compartmentsDockStateBinding.set(getDockPanel().getCurrentState().withoutContextDockVisibilities());
        }
    }

    @Override
    protected void closeDockStateBinding() {
        super.closeDockStateBinding();
        if (compartmentsDockStateBinding != null) {
            compartmentsDockStateBinding.close();
            compartmentsDockStateBinding = null;
        }
    }

    @Override
    public void dispose() {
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

    @Override
    protected void restoreDefaultDockState() {
        JIPipeDesktopDockPanel.State state = new JIPipeDesktopDockPanel.State();
        state.setLeftSplitPaneRatio(0.33);
        state.setRightSplitPaneRatio(0.66);
        state.setLeftPanelWidth(350);
        state.setRightPanelWidth(500);

        state.put(DOCK_ADD_NODES, true, JIPipeDesktopDockPanel.PanelLocation.TopLeft);
        state.put(DOCK_HISTORY, false, JIPipeDesktopDockPanel.PanelLocation.TopLeft);

        state.put(DOCK_NODE_CONTEXT_HELP, true, JIPipeDesktopDockPanel.PanelLocation.BottomRight);
        state.put(DOCK_LOG, false, JIPipeDesktopDockPanel.PanelLocation.BottomBottom);
        state.put(DOCK_ERRORS, false, JIPipeDesktopDockPanel.PanelLocation.BottomRight);
        state.put(DOCK_NODE_CONTEXT_PARAMETERS, true, JIPipeDesktopDockPanel.PanelLocation.TopRight);
        state.put(DOCK_NODE_CONTEXT_SLOT_MANAGER, false, JIPipeDesktopDockPanel.PanelLocation.TopRight);
        state.put(DOCK_NODE_CONTEXT_RESULTS, false, JIPipeDesktopDockPanel.PanelLocation.TopRight);

        if (AIApplicationSettings.getInstance().isEnableAI()) {
            state.put(DOCK_AI_ASSISTANT, false,
                    JIPipeDesktopDockPanel.PanelLocation.TopRight);
        }

        state.getPins().put("right", JIPipeDesktopGraphEditorUI.DOCK_CONTEXT_PANEL);

        getDockPanel().restoreState(state);
    }
}
