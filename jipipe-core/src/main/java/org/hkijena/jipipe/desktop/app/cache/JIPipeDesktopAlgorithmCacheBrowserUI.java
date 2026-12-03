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

package org.hkijena.jipipe.desktop.app.cache;

import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.api.acp.AcpAttachment;
import org.hkijena.jipipe.api.JIPipeProgressInfo;
import org.hkijena.jipipe.api.cache.JIPipeCache;
import org.hkijena.jipipe.api.cache.JIPipeCacheClearOutdatedRun;
import org.hkijena.jipipe.api.data.JIPipeDataSlot;
import org.hkijena.jipipe.api.data.JIPipeDataTable;
import org.hkijena.jipipe.api.data.JIPipeOutputDataSlot;
import org.hkijena.jipipe.api.nodes.JIPipeGraphNode;
import org.hkijena.jipipe.api.run.JIPipeGraphRun;
import org.hkijena.jipipe.api.run.JIPipeQueuedRunnableExecutor;
import org.hkijena.jipipe.api.run.JIPipeRunnable;
import org.hkijena.jipipe.desktop.JIPipeDesktop;
import org.hkijena.jipipe.desktop.app.JIPipeDesktopProjectWorkbench;
import org.hkijena.jipipe.desktop.app.JIPipeDesktopProjectWorkbenchPanel;
import org.hkijena.jipipe.desktop.app.cache.exporters.JIPipeDesktopDataTableToOutputExporterRun;
import org.hkijena.jipipe.desktop.app.cache.importers.JIPipeDesktopImportCachedSlotOutputRun;
import org.hkijena.jipipe.desktop.app.cache.renderers.JIPipeDesktopCachedOutputDataSlotListCellRenderer;
import org.hkijena.jipipe.desktop.app.datatable.JIPipeDesktopExtendedDataTableUI;
import org.hkijena.jipipe.desktop.app.datatable.JIPipeDesktopExtendedMultiDataTableUI;
import org.hkijena.jipipe.desktop.app.grapheditor.commons.JIPipeDesktopGraphCanvasUI;
import org.hkijena.jipipe.desktop.app.grapheditor.commons.nodeui.JIPipeDesktopGraphNodeUI;
import org.hkijena.jipipe.desktop.app.grapheditor.commons.nodeui.events.NodeUIActionRequestedEvent;
import org.hkijena.jipipe.desktop.app.grapheditor.flavors.pipeline.actions.JIPipeDesktopUpdateCacheAction;
import org.hkijena.jipipe.desktop.app.quickrun.JIPipeDesktopQuickRun;
import org.hkijena.jipipe.desktop.app.quickrun.JIPipeDesktopQuickRunSettings;
import org.hkijena.jipipe.desktop.app.running.JIPipeDesktopRunExecuteUI;
import org.hkijena.jipipe.desktop.commons.dialogs.JIPipeDesktopDialogs;
import org.hkijena.jipipe.desktop.commons.components.toolbar.JIPipeDesktopToolBar;
import org.hkijena.jipipe.desktop.commons.components.toolbar.JIPipeDesktopToolBarAction;
import org.hkijena.jipipe.desktop.commons.components.toolbar.JIPipeDesktopToolBarSolver;
import org.hkijena.jipipe.plugins.parameters.library.markup.HTMLText;
import org.hkijena.jipipe.plugins.settings.application.JIPipeFileChooserApplicationSettings;
import org.hkijena.jipipe.utils.data.WeakStore;
import org.hkijena.jipipe.utils.debounce.StaticDebouncer;
import org.hkijena.jipipe.utils.json.JsonUtils;

import javax.swing.*;
import java.awt.*;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.List;
import java.util.stream.Collectors;

/**
 * UI around an {@link JIPipeGraphRun} result
 */
public class JIPipeDesktopAlgorithmCacheBrowserUI extends JIPipeDesktopProjectWorkbenchPanel implements JIPipeCache.ModifiedEventListener, JIPipeRunnable.InterruptedEventListener, JIPipeRunnable.FinishedEventListener {
    private final JIPipeGraphNode graphNode;
    private final JIPipeDesktopGraphCanvasUI graphCanvasUI;
    private final StaticDebouncer refreshTableDebouncer;
    private JIPipeDataSlot selectedSlot;
    private Component currentContent;

    /**
     * @param workbenchUI   the workbench
     * @param graphNode     the node
     * @param graphCanvasUI can be null
     */
    public JIPipeDesktopAlgorithmCacheBrowserUI(JIPipeDesktopProjectWorkbench workbenchUI, JIPipeGraphNode graphNode, JIPipeDesktopGraphCanvasUI graphCanvasUI) {
        super(workbenchUI);
        this.graphNode = graphNode;
        this.graphCanvasUI = graphCanvasUI;
        this.refreshTableDebouncer = new StaticDebouncer(1500, this::refreshTable);
        initialize();

        getProject().getCache().getModifiedEventEmitter().subscribeWeak(this);
        JIPipeQueuedRunnableExecutor.getInstance().getInterruptedEventEmitter().subscribeWeak(this);
        JIPipeQueuedRunnableExecutor.getInstance().getFinishedEventEmitter().subscribeWeak(this);

        // Show all data slots
        refreshTable();
    }

    private void initialize() {
        setLayout(new BorderLayout());
    }

    public void refreshTable() {
        List<JIPipeDataTable> slotsToDisplay = new ArrayList<>();
        Map<String, JIPipeDataTable> slotMap = getProject().getCache().query(graphNode, graphNode.getUUIDInParentGraph(), new JIPipeProgressInfo());
        if (slotMap != null) {
            if (selectedSlot == null) {
                slotsToDisplay.addAll(getSortedDataTables(slotMap));
            } else {
                JIPipeDataTable cachedSlot = slotMap.getOrDefault(selectedSlot.getName(), null);
                if (cachedSlot != null) {
                    slotsToDisplay.add(cachedSlot);
                }
            }
        }
        if (slotsToDisplay.size() == 1) {
            JIPipeDataTable first = slotsToDisplay.iterator().next();
            showDataSlot(first);
        } else {
            showDataSlots(slotsToDisplay);
        }
    }

    public JIPipeGraphNode getGraphNode() {
        return graphNode;
    }

    private List<JIPipeDataTable> getSortedDataTables(Map<String, JIPipeDataTable> slotMap) {
        List<JIPipeDataTable> result = new ArrayList<>();
        for (JIPipeOutputDataSlot outputSlot : graphNode.getOutputSlots()) {
            JIPipeDataTable dataTable = slotMap.getOrDefault(outputSlot.getName(), null);
            if (dataTable != null) {
                result.add(dataTable);
            }
        }
        return result;
    }

    private void showDataSlots(List<JIPipeDataTable> dataTables) {
        if (currentContent != null) {
            remove(currentContent);
        }
        JIPipeDesktopExtendedMultiDataTableUI ui = new JIPipeDesktopExtendedMultiDataTableUI(getDesktopProjectWorkbench(), dataTables.stream().map(WeakStore::new).collect(Collectors.toList()), false);
        initializeDataTableAdditionalToolBar(ui.getToolBar());
        add(ui, BorderLayout.CENTER);
        currentContent = ui;
        revalidate();
    }

    private void showDataSlot(JIPipeDataTable dataTable) {
        if (currentContent != null) {
            remove(currentContent);
        }
        JIPipeDesktopExtendedDataTableUI ui = new JIPipeDesktopExtendedDataTableUI(getDesktopProjectWorkbench(), new WeakStore<>(dataTable), true, false);
        initializeDataTableAdditionalToolBar(ui.getToolBar());
//        initializeTableMenu(ui.getMenuManager());
        add(ui, BorderLayout.CENTER);
        currentContent = ui;
        revalidate();
    }

    /**
     * Adds the cache browser's groups to the toolbar of the embedded data table UI: the Cache
     * group (slot selection combo, AI chat attachment, cache update), the Manage group (clear
     * all and clear outdated), and the cache Import/Export items, which merge into the shared
     * Export group (the ribbon relabeled that shared task the same way). The group is
     * menu-only: it renders as one permanent menu containing the export items plus Import
     * cache and Export cache.
     *
     * @param toolBar the toolbar of the embedded data table UI
     */
    private void initializeDataTableAdditionalToolBar(JIPipeDesktopToolBar toolBar) {
        JIPipeDesktopToolBar.Group cache = toolBar.getOrCreateGroup("cache", "Cache", JIPipeDesktopToolBarSolver.Tier.PRIMARY);

        // Displayed results: the combo alone (it disassembles into selectable rows when the
        // group renders inside a popup)
        JComboBox<JIPipeDataSlot> slotSelection = new JComboBox<>();

        initializeSlotSelectionComboBox(slotSelection);

        cache.addAction(JIPipeDesktopToolBarAction.comboBox(slotSelection));

        // Attach to AI chat: a summary of the displayed cached result(s)
        // rides along with the next prompt (the cache itself is in memory).
        if (getDesktopWorkbench() instanceof JIPipeDesktopProjectWorkbench) {
            cache.addAction(JIPipeDesktopToolBarAction.button("Attach to AI chat",
                    "Attaches a summary of the displayed result(s) to the AI chat",
                    JIPipe.RESOURCES.getIcon16("actions/mail-attachment.png"), this::attachResultsToAIChat));
        }

        // Update cache: one menu with both update variants
        JMenuItem updateCacheMenuItem = new JMenuItem("Update cache", JIPipe.RESOURCES.getIcon16("actions/update-cache.png"));
        updateCacheMenuItem.addActionListener(e -> updateCache(false));
        JMenuItem cacheIntermediateResultsItem = new JMenuItem("Cache intermediate results", JIPipe.RESOURCES.getIcon16("actions/cache-intermediate-results.png"));
        cacheIntermediateResultsItem.addActionListener(e -> updateCache(true));
        cache.addAction(JIPipeDesktopToolBarAction.menuButton("Update cache",
                "Updates the cache. Intermediate results are not stored",
                JIPipe.RESOURCES.getIcon16("actions/update-cache.png"),
                updateCacheMenuItem,
                cacheIntermediateResultsItem));

        // Manage the cache
        JIPipeDesktopToolBar.Group cacheManage = toolBar.getOrCreateGroup("cache-manage", "Manage", JIPipeDesktopToolBarSolver.Tier.TERTIARY);
        cacheManage.addAction(JIPipeDesktopToolBarAction.button("Clear all",
                "Clears all cached data of this node",
                JIPipe.RESOURCES.getIcon16("actions/clear-brush.png"),
                () -> getProject().getCache().clearAll(this.graphNode.getUUIDInParentGraph(), false, new JIPipeProgressInfo())));
        cacheManage.addAction(JIPipeDesktopToolBarAction.button("Clear outdated",
                "Clears all cached data of this node that was not generated with the current parameters",
                JIPipe.RESOURCES.getIcon16("actions/document-open-recent.png"),
                () -> JIPipeQueuedRunnableExecutor.getInstance().enqueue(new JIPipeCacheClearOutdatedRun(getProject().getCache()))));

        // Cache import/export merges into the shared Export group, rendered permanently as
        // its menu button
        JIPipeDesktopToolBar.Group export = toolBar.getOrCreateGroup("export", "Export", JIPipeDesktopToolBarSolver.Tier.SECONDARY);
        export.setLabel("Import/Export");
        export.setMenuOnly(true);
        export.addAction(JIPipeDesktopToolBarAction.button("Import cache",
                "Imports the whole cache from a directory",
                JIPipe.RESOURCES.getIcon16("actions/document-import.png"), this::importCache));
        export.addAction(JIPipeDesktopToolBarAction.button("Export cache",
                "Exports the whole cache into a directory",
                JIPipe.RESOURCES.getIcon16("actions/document-export.png"), this::exportCache));

        toolBar.rebuild();
    }

    private void initializeSlotSelectionComboBox(JComboBox<JIPipeDataSlot> slotSelection) {
        slotSelection.setRenderer(new JIPipeDesktopCachedOutputDataSlotListCellRenderer());
        DefaultComboBoxModel<JIPipeDataSlot> model = new DefaultComboBoxModel<>();
        model.addElement(null);
        for (JIPipeOutputDataSlot slot : graphNode.getOutputSlots()) {
            model.addElement(slot);
        }
        slotSelection.setModel(model);
        slotSelection.setSelectedItem(selectedSlot);
        slotSelection.addActionListener(e -> {
            selectedSlot = (JIPipeDataSlot) slotSelection.getSelectedItem();
            refreshTable();
        });
    }

    /**
     * Attaches a summary of the displayed cached result(s) to the AI chat.
     * The cache itself lives in memory, so the payload is the table shape
     * (rows, columns) per slot: the agent learns what the result is and can
     * ask for an export next.
     */
    private void attachResultsToAIChat() {
        if (!(getDesktopWorkbench() instanceof JIPipeDesktopProjectWorkbench projectWorkbench)) {
            return;
        }
        Map<String, JIPipeDataTable> slotMap = getProject().getCache().query(
                graphNode, graphNode.getUUIDInParentGraph(), new JIPipeProgressInfo());
        if (slotMap == null || slotMap.isEmpty()) {
            JIPipeDesktopDialogs.message(this, "Attach to AI chat",
                    "There is no cached data to attach. Run the algorithm with caching enabled first.");
            return;
        }
        StringBuilder payload = new StringBuilder();
        for (Map.Entry<String, JIPipeDataTable> entry : slotMap.entrySet()) {
            if (selectedSlot != null && !entry.getKey().equals(selectedSlot.getName())) {
                continue;
            }
            JIPipeDataTable table = entry.getValue();
            payload.append("Slot '").append(entry.getKey()).append("': ")
                    .append(table.getRowCount()).append(" rows, ")
                    .append(table.getColumnCount()).append(" columns");
            if (table.getColumnCount() > 0) {
                List<String> columns = new ArrayList<>();
                for (int i = 0; i < table.getColumnCount(); i++) {
                    columns.add(table.getColumnName(i));
                }
                payload.append(" (").append(String.join(", ", columns)).append(")");
            }
            payload.append("\n");
        }
        if (payload.isEmpty()) {
            return;
        }
        projectWorkbench.attachToAIChat(AcpAttachment.of(AcpAttachment.Kind.Text,
                "Results of " + graphNode.getDisplayName(), null, payload.toString().stripTrailing()));
    }

    private void updateCache(boolean storeIntermediateResults) {
        if (graphCanvasUI != null) {
            JIPipeDesktopGraphNodeUI ui = graphCanvasUI.getNodeUIs().getOrDefault(graphNode, null);
            if (ui != null) {
                // Same event as triggered by any other canvas tool
                ui.getNodeUIActionRequestedEventEmitter().emit(new NodeUIActionRequestedEvent(ui, new JIPipeDesktopUpdateCacheAction(storeIntermediateResults, false, true)));
                return;
            }
        }

        // The backup case
        JIPipeDesktopQuickRunSettings settings = new JIPipeDesktopQuickRunSettings(getProject());
        settings.setLoadFromCache(true);
        settings.setStoreIntermediateResults(storeIntermediateResults);
        settings.setSaveToDisk(false);
        settings.setStoreToCache(true);
        JIPipeDesktopQuickRun testBench = new JIPipeDesktopQuickRun(getProject(), graphNode, settings);
        JIPipeQueuedRunnableExecutor.getInstance().enqueue(testBench);
    }

    private void exportCache() {
        Map<String, JIPipeDataTable> slotMap = getProject().getCache().query(graphNode, graphNode.getUUIDInParentGraph(), new JIPipeProgressInfo());
        if (slotMap == null || slotMap.isEmpty()) {
            JIPipeDesktopDialogs.message(this, "Export cache", "There is no cached data to export!");
            return;
        }
        Path outputFolder = JIPipeDesktop.saveDirectory(this, getDesktopWorkbench(), JIPipeFileChooserApplicationSettings.LastDirectoryKey.Data, "Export cache", HTMLText.EMPTY);
        if (outputFolder != null) {
            // Save the node's state to a file
            Path nodeStateFile = outputFolder.resolve("node.json");
            try {
                Files.createDirectories(outputFolder);
                JsonUtils.getObjectMapper().writerWithDefaultPrettyPrinter().writeValue(nodeStateFile.toFile(), graphNode);
            } catch (IOException e) {
                e.printStackTrace();
            }
            JIPipeDesktopDataTableToOutputExporterRun run = new JIPipeDesktopDataTableToOutputExporterRun(getDesktopWorkbench(), outputFolder,
                    new ArrayList<>(slotMap.values()), true, false);
            JIPipeDesktopRunExecuteUI.runInDialog(getDesktopWorkbench(), getDesktopWorkbench().getWindow(), run);
        }
    }

    private void importCache() {
        Path inputFolder = JIPipeDesktop.openDirectory(this, getDesktopWorkbench(), JIPipeFileChooserApplicationSettings.LastDirectoryKey.Data, "Import cache", HTMLText.EMPTY);
        // Temporarily removed
//        Path nodeStateFile = inputFolder.resolve("node.json");
//        if (Files.exists(nodeStateFile)) {
//            try {
//                JsonNode node = JsonUtils.getObjectMapper().readerFor(JsonNode.class).readValue(nodeStateFile.toFile());
//                JIPipeIssueReport report = new JIPipeIssueReport();
//                JIPipeNotificationInbox notifications = new JIPipeNotificationInbox();
//                JIPipeGraphNode stateNode = JIPipeGraphNode.fromJsonNode(node, report, notifications);
//                if (!report.isValid()) {
//                    UIUtils.openValidityReportDialog(this, report, "Error while loading node", new HTMLText("Information about the cached node could not be loaded.<br/>" +
//                            "Although the data will be loaded, this could indicate a problem with the cached data.").getHtml(), true);
//                }
//                if (stateNode.getInfo() != graphNode.getInfo()) {
//                    if (showConfirmDialog(this,
//                            "It looks like that this folder was created for a different node type.\n" +
//                                    "The node you have selected has the type ID '" + graphNode.getInfo().getId() + "',\n" +
//                                    "while the cache folder was created for type ID '" + stateNode.getInfo().getId() + "'.\n\nContinue anyway?",
//                            "Import cache",
//                            YES_NO_OPTION,
//                            QUESTION_MESSAGE) == NO_OPTION) {
//                        return;
//                    }
//                } else if ((graphNode instanceof JIPipeAlgorithm) && (stateNode instanceof JIPipeAlgorithm)) {
//                    String stateId = ((JIPipeAlgorithm) stateNode).getStateId();
//                    String currentStateId = ((JIPipeAlgorithm) graphNode).getStateId();
//                    ObjectNode stateIdJson = JsonUtils.getObjectMapper().readerFor(ObjectNode.class).readValue(stateId);
//                    ObjectNode currentStateIdJson = JsonUtils.getObjectMapper().readerFor(ObjectNode.class).readValue(currentStateId);
//                    stateIdJson.remove("jipipe:node-alias-id");
//                    stateIdJson.remove("jipipe:node-uuid");
//                    currentStateIdJson.remove("jipipe:node-alias-id");
//                    currentStateIdJson.remove("jipipe:node-uuid");
//                    if (!Objects.equals(stateIdJson, currentStateIdJson)) {
//                        if (showConfirmDialog(this,
//                                "The cache folder was created for a different parameter set.\n\nContinue anyway?",
//                                "Import cache",
//                                YES_NO_OPTION,
//                                QUESTION_MESSAGE) == NO_OPTION) {
//                            return;
//                        }
//                    }
//                }
//            } catch (Exception e) {
//                UIUtils.openErrorDialog(this, e);
//                if (showConfirmDialog(this,
//                        "There was an error while checking for data compatibility.\n\nContinue anyway?",
//                        "Import cache",
//                        YES_NO_OPTION,
//                        QUESTION_MESSAGE) == NO_OPTION) {
//                    return;
//                }
//            }
//        } else {
//            if (showConfirmDialog(this,
//                    "The folder does not contain 'node.json', which is there to check if " +
//                            "you have chosen the correct node.\n\nContinue anyway?",
//                    "Import cache",
//                    YES_NO_OPTION,
//                    QUESTION_MESSAGE) == NO_OPTION) {
//                return;
//            }
//        }
        List<String> missingSlots = new ArrayList<>();
        for (JIPipeDataSlot outputSlot : graphNode.getOutputSlots()) {
            if (!Files.isDirectory(inputFolder.resolve(outputSlot.getName()))) {
                missingSlots.add(outputSlot.getName());
            }
        }
        if (!missingSlots.isEmpty()) {
            if (!JIPipeDesktopDialogs.confirm(this,
                    "Import cache",
                    "Could not find cached folders for following outputs:\n\n" + String.join("\n", missingSlots) + "\n\nContinue anyway?")) {
                return;
            }
        }
        JIPipeDesktopImportCachedSlotOutputRun run = new JIPipeDesktopImportCachedSlotOutputRun(getDesktopProjectWorkbench().getProject(), graphNode, inputFolder);
        JIPipeDesktopRunExecuteUI.runInDialog(getDesktopWorkbench(), getDesktopWorkbench().getWindow(), run);
    }

    @Override
    public void onCacheModified(JIPipeCache.ModifiedEvent event) {
        if (!isDisplayable())
            return;
        if (JIPipeQueuedRunnableExecutor.getInstance().getCurrentRun() == null) {
            refreshTableDebouncer.debounce();
        }
    }

    @Override
    public void onRunnableInterrupted(JIPipeRunnable.InterruptedEvent event) {
        if (!isDisplayable())
            return;
        refreshTableDebouncer.debounce();
    }

    @Override
    public void onRunnableFinished(JIPipeRunnable.FinishedEvent event) {
        if (!isDisplayable())
            return;
        refreshTableDebouncer.debounce();
    }
}
