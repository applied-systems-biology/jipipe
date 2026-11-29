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

package org.hkijena.jipipe.desktop.app.resultanalysis;

import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.api.annotation.JIPipeTextAnnotation;
import org.hkijena.jipipe.api.compartments.algorithms.JIPipeProjectCompartment;
import org.hkijena.jipipe.api.data.JIPipeDataInfo;
import org.hkijena.jipipe.api.data.JIPipeDataSlot;
import org.hkijena.jipipe.api.data.serialization.JIPipeDataAnnotationInfo;
import org.hkijena.jipipe.api.data.serialization.JIPipeDataTableInfo;
import org.hkijena.jipipe.api.data.serialization.JIPipeDataTableRowInfo;
import org.hkijena.jipipe.api.data.serialization.JIPipeMergedDataTableInfo;
import org.hkijena.jipipe.api.nodes.JIPipeGraphNode;
import org.hkijena.jipipe.api.parameters.JIPipeParameterCollection;
import org.hkijena.jipipe.api.project.JIPipeProject;
import org.hkijena.jipipe.api.run.JIPipeQueuedRunnableExecutor;
import org.hkijena.jipipe.desktop.JIPipeDesktop;
import org.hkijena.jipipe.desktop.app.JIPipeDesktopProjectWorkbench;
import org.hkijena.jipipe.desktop.app.JIPipeDesktopProjectWorkbenchPanel;
import org.hkijena.jipipe.desktop.app.cache.JIPipeDesktopDataInfoCellRenderer;
import org.hkijena.jipipe.desktop.app.datatable.JIPipeDesktopDataTableToolBarGroups;
import org.hkijena.jipipe.desktop.app.resultanalysis.renderers.*;
import org.hkijena.jipipe.desktop.app.tableeditor.JIPipeDesktopTableEditor;
import org.hkijena.jipipe.desktop.commons.components.panels.JIPipeDesktopFormPanel;
import org.hkijena.jipipe.desktop.commons.components.parameters.JIPipeDesktopParameterFormPanel;
import org.hkijena.jipipe.desktop.commons.components.project.JIPipeDesktopDataPreviewControlUI;
import org.hkijena.jipipe.desktop.commons.components.toolbar.JIPipeDesktopToolBar;
import org.hkijena.jipipe.desktop.commons.components.toolbar.JIPipeDesktopToolBarAction;
import org.hkijena.jipipe.desktop.commons.components.search.JIPipeDesktopSearchTextField;
import org.hkijena.jipipe.desktop.commons.components.search.JIPipeDesktopSearchTextFieldTableRowFilter;
import org.hkijena.jipipe.plugins.expressions.JIPipeExpressionParameterVariableInfo;
import org.hkijena.jipipe.plugins.expressions.ui.ExpressionBuilderUI;
import org.hkijena.jipipe.plugins.parameters.library.markup.HTMLText;
import org.hkijena.jipipe.plugins.settings.application.JIPipeFileChooserApplicationSettings;
import org.hkijena.jipipe.plugins.settings.application.JIPipeGeneralDataApplicationSettings;
import org.hkijena.jipipe.plugins.tables.datatypes.AnnotationTableData;
import org.hkijena.jipipe.utils.PathUtils;
import org.hkijena.jipipe.utils.TooltipUtils;
import org.hkijena.jipipe.utils.UIUtils;
import org.jdesktop.swingx.JXTable;

import javax.swing.*;
import javax.swing.table.DefaultTableModel;
import javax.swing.table.TableColumn;
import javax.swing.table.TableColumnModel;
import java.awt.*;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.hkijena.jipipe.desktop.commons.components.toolbar.JIPipeDesktopToolBarSolver.Tier;

/**
 * Displays the result of multiple {@link JIPipeDataSlot}
 */
public class JIPipeDesktopMergedResultDataSlotTableUI extends JIPipeDesktopProjectWorkbenchPanel implements JIPipeParameterCollection.ParameterChangedEventListener {

    private final JIPipeProject project;
    private final Path storagePath;
    private final List<JIPipeDataSlot> slots;
    private final JIPipeDesktopSearchTextField searchTextField = new JIPipeDesktopSearchTextField();
    private final JIPipeDesktopToolBar toolBar = new JIPipeDesktopToolBar();
    private JXTable table;
    private JIPipeMergedDataTableInfo mergedDataTable;
    private JIPipeDesktopFormPanel rowUIList;
    private JScrollPane scrollPane;
    private JIPipeDesktopRowDataMergedTableCellRenderer previewRenderer;
    private JIPipeDesktopRowDataAnnotationMergedTableCellRenderer dataAnnotationPreviewRenderer;

    public JIPipeDesktopMergedResultDataSlotTableUI(JIPipeDesktopProjectWorkbench projectWorkbench, JIPipeProject project, Path storagePath, List<JIPipeDataSlot> slots) {
        super(projectWorkbench);
        this.project = project;
        this.storagePath = storagePath;
        this.slots = slots;

        initialize();
        reloadTable();
        JIPipeGeneralDataApplicationSettings.getInstance().getParameterChangedEventEmitter().subscribeWeak(this);
    }

    private void initialize() {
        setLayout(new BorderLayout());
        table = new JXTable();
        if (JIPipeGeneralDataApplicationSettings.getInstance().isGenerateResultPreviews())
            table.setRowHeight(JIPipeGeneralDataApplicationSettings.getInstance().getPreviewSize());
        else
            table.setRowHeight(25);
        table.setDefaultRenderer(Path.class, new JIPipeDesktopRowIndexTableCellRenderer());
        table.setDefaultRenderer(JIPipeDataInfo.class, new JIPipeDesktopDataInfoCellRenderer());
        table.setDefaultRenderer(JIPipeGraphNode.class, new JIPipeDesktopNodeTableCellRenderer());
        table.setDefaultRenderer(JIPipeProjectCompartment.class, new JIPipeDesktopProjectCompartmentTableCellRenderer());
        table.setDefaultRenderer(JIPipeTextAnnotation.class, new JIPipeDesktopAnnotationTableCellRenderer());
        table.setAutoResizeMode(JTable.AUTO_RESIZE_OFF);

        scrollPane = new JScrollPane(table);
        scrollPane.getViewport().setBackground(UIManager.getColor("TextArea.background"));
        add(scrollPane, BorderLayout.CENTER);
        add(table.getTableHeader(), BorderLayout.NORTH);

        table.setSelectionMode(ListSelectionModel.MULTIPLE_INTERVAL_SELECTION);
        table.getSelectionModel().addListSelectionListener(e -> {
            showDataRows(table.getSelectedRows());
        });
        table.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent e) {
                if (e.getClickCount() == 2) {
                    int[] selectedRows = table.getSelectedRows();
                    if (selectedRows.length > 0)
                        handleSlotRowDefaultAction(selectedRows[0], table.columnAtPoint(e.getPoint()));
                }
            }
        });

        rowUIList = new JIPipeDesktopFormPanel(null, JIPipeDesktopParameterFormPanel.WITH_SCROLLING);
        add(rowUIList, BorderLayout.SOUTH);

        // Menu/Toolbar
        JPanel menuContainerPanel = new JPanel();
        menuContainerPanel.setLayout(new BoxLayout(menuContainerPanel, BoxLayout.Y_AXIS));
        add(menuContainerPanel, BorderLayout.NORTH);

        // Toolbar
        initializeToolBar(menuContainerPanel);

        // Search toolbar
        initializeToolbar(menuContainerPanel);
    }

    private void initializeToolBar(JPanel menuContainerPanel) {
        menuContainerPanel.add(toolBar);
        buildToolBarGroups(toolBar);
        toolBar.rebuild();
    }

    private void initializeToolbar(JPanel menuContainerPanel) {
        JToolBar searchToolbar = new JToolBar();
        searchToolbar.setFloatable(false);
        menuContainerPanel.add(Box.createVerticalStrut(8));
        menuContainerPanel.add(searchToolbar);

        searchTextField.addActionListener(e -> reloadTable());
        searchTextField.addButton("Open expression editor",
                JIPipe.RESOURCES.getIcon16("actions/insert-math-expression.png"),
                this::openSearchExpressionEditor);
        searchToolbar.add(searchTextField);
    }

    /**
     * Adds this UI's toolbar groups into the given toolbar. This UI is its own component
     * family in the data table world: its groups are built from its own actions, and only the
     * family-agnostic single-Export helper is shared with the extended data table UIs. The
     * preview state controls stay in the Table group: the SOUTH area of this UI hosts the
     * selected-row form, so there is no bottom toolbar here.
     *
     * @param toolBar the toolbar that receives the groups
     */
    public void buildToolBarGroups(JIPipeDesktopToolBar toolBar) {
        JIPipeDesktopToolBar.Group dataGroup = toolBar.getOrCreateGroup("data", "Data", Tier.PRIMARY);
        dataGroup.addAction(JIPipeDesktopToolBarAction.button("Open directory",
                "Opens the directory that contains the displayed results",
                JIPipe.RESOURCES.getIcon16("actions/folder-open.png"), this::openResultsFolder));

        JIPipeDesktopToolBar.Group tableGroup = toolBar.getOrCreateGroup("table", "Table", Tier.TERTIARY);

        // General band
        tableGroup.addAction(JIPipeDesktopToolBarAction.button("Fit columns",
                "Fits the table columns to their contents",
                JIPipe.RESOURCES.getIcon16("actions/zoom-fit-width.png"), table::packAll));
        tableGroup.addAction(JIPipeDesktopToolBarAction.button("Compact columns",
                "Auto-size columns to the default size",
                JIPipe.RESOURCES.getIcon16("actions/zoom-fit-width.png"), () -> UIUtils.packDataTable(table)));

        // Preview band (no bottom toolbar in this UI)
        tableGroup.addAction(JIPipeDesktopToolBarAction.toggle("Enable previews",
                "Allows to toggle previews on and off",
                JIPipe.RESOURCES.getIcon16("actions/zoom.png"),
                JIPipeGeneralDataApplicationSettings.getInstance().isGenerateResultPreviews(),
                (toggle) -> {
                    JIPipeGeneralDataApplicationSettings.getInstance().setGenerateResultPreviews(toggle.isSelected());
                    reloadTable();
                }));
        tableGroup.add(new JIPipeDesktopToolBar.Item(UIUtils.boxHorizontal(new JLabel("Size"), new JIPipeDesktopDataPreviewControlUI())));

        JIPipeDesktopDataTableToolBarGroups.buildExportMenu(toolBar, this::createExportMenuItems);
    }

    /**
     * Builds the Export bands' actions as menu items: the shared source for the single Export
     * menu (via {@link JIPipeDesktopDataTableToolBarGroups#buildExportMenu}). The null entry
     * marks the band boundary between the Data and Metadata bands.
     *
     * @return the export menu items
     */
    public List<JMenuItem> createExportMenuItems() {
        List<JMenuItem> items = new ArrayList<>();

        // Data band
        items.add(UIUtils.createMenuItem("As files", "Exports all data as files named according to annotations",
                JIPipe.RESOURCES.getIcon16("actions/document-export.png"), this::exportFilesByMetadata));

        // Metadata band
        items.add(null);
        items.add(UIUtils.createMenuItem("To CSV/Excel", "Exports the text annotations as table",
                JIPipe.RESOURCES.getIcon16("actions/table.png"), this::exportMetadataAsFiles));
        items.add(UIUtils.createMenuItem("Open as table", "Opens the text annotations as table",
                JIPipe.RESOURCES.getIcon16("actions/open-in-new-window.png"), this::exportMetadataAsTableEditor));
        return items;
    }

    private void openSearchExpressionEditor(JIPipeDesktopSearchTextField searchTextField) {
        Set<JIPipeExpressionParameterVariableInfo> variables = new HashSet<>();
        for (int i = 0; i < table.getModel().getColumnCount(); i++) {
            variables.add(new JIPipeExpressionParameterVariableInfo(table.getModel().getColumnName(i), table.getModel().getColumnName(i), ""));
        }
        String result = ExpressionBuilderUI.showDialog(getDesktopWorkbench().getWindow(), getDesktopWorkbench(), searchTextField.getText(), variables);
        if (result != null) {
            searchTextField.setText(result);
        }
    }

    private void openResultsFolder() {
        if (slots.size() == 1) {
            UIUtils.desktopOpenFile(slots.get(0).getSlotStoragePath());
        } else if (slots.stream().map(JIPipeDataSlot::getNode).distinct().count() == 1) {
            UIUtils.desktopOpenFile(slots.get(0).getSlotStoragePath().getParent());
        } else {
            UIUtils.desktopOpenFile(storagePath);
        }
    }

    private void exportFilesByMetadata() {
        JIPipeResultCopyFilesByMetadataExporterRun run = new JIPipeResultCopyFilesByMetadataExporterRun(getDesktopWorkbench(), slots, true);
        if (run.setup()) {
            JIPipeQueuedRunnableExecutor.getInstance().enqueue(run);
        }
    }

    private void exportMetadataAsTableEditor() {
        AnnotationTableData tableData = new AnnotationTableData();
        for (JIPipeDataTableInfo exportedDataTable : mergedDataTable.getAddedTables()) {
            tableData.addRows(exportedDataTable.toAnnotationTable());
        }
        JIPipeDesktopTableEditor.openWindow(getDesktopWorkbench(), tableData, "Metadata");
    }

    private void exportMetadataAsFiles() {
        Path path = JIPipeDesktop.saveFile(this, getDesktopWorkbench(), JIPipeFileChooserApplicationSettings.LastDirectoryKey.Projects, "Export as file", HTMLText.EMPTY, PathUtils.EXTENSION_FILTER_CSV, PathUtils.EXTENSION_FILTER_XLSX);
        if (path != null) {
            AnnotationTableData tableData = new AnnotationTableData();
            for (JIPipeDataTableInfo exportedDataTable : mergedDataTable.getAddedTables()) {
                tableData.addRows(exportedDataTable.toAnnotationTable());
            }
            if (PathUtils.EXTENSION_FILTER_XLSX.accept(path.toFile())) {
                tableData.saveAsXLSX(path);
            } else {
                tableData.saveAsCSV(path);
            }
        }
    }

    private void handleSlotRowDefaultAction(int selectedRow, int selectedColumn) {
        int multiRow = table.getRowSorter().convertRowIndexToModel(selectedRow);
        int multiDataAnnotationColumn = selectedColumn >= 0 ? mergedDataTable.toDataAnnotationColumnIndex(table.convertColumnIndexToModel(selectedColumn)) : -1;
        JIPipeDataTableRowInfo rowInstance = mergedDataTable.getRowList().get(multiRow);
        JIPipeDataSlot slot = mergedDataTable.getSlot(multiRow);
        JIPipeDesktopResultDataSlotRowUI ui = JIPipe.getDataTypes().getUIForResultSlot(getDesktopProjectWorkbench(), slot, rowInstance);
        int dataAnnotationColumn = -1;
        if (multiDataAnnotationColumn >= 0) {
            String name = mergedDataTable.getDataAnnotationColumns().get(multiDataAnnotationColumn);
            dataAnnotationColumn = slot.getDataAnnotationColumnNames().indexOf(name);
        }
        ui.handleDefaultActionOrDisplayDataAnnotation(dataAnnotationColumn);
    }

    private void showDataRows(int[] selectedRows) {
        rowUIList.clear();
        for (int viewRow : selectedRows) {
            int row = table.getRowSorter().convertRowIndexToModel(viewRow);
            JIPipeDataTableRowInfo rowInstance = mergedDataTable.getRowList().get(row);
            JIPipeDataSlot slot = mergedDataTable.getSlot(row);
            JLabel nameLabel = new JLabel("" + rowInstance.getIndex(), JIPipe.getDataTypes().getIconFor(slot.getAcceptedDataType()), JLabel.LEFT);
            nameLabel.setToolTipText(TooltipUtils.getDataTableTooltip(slot));
            JIPipeDesktopResultDataSlotRowUI rowUI = JIPipe.getDataTypes().getUIForResultSlot(getDesktopProjectWorkbench(), slot, rowInstance);
            rowUIList.addToForm(rowUI, nameLabel, null);
        }
    }

    private void reloadTable() {
        mergedDataTable = new JIPipeMergedDataTableInfo();
        for (JIPipeDataSlot slot : this.slots) {
            JIPipeDataTableInfo dataTable = JIPipeDataTableInfo.loadFromJson(slot.getSlotStoragePath().resolve("data-table.json"));
            mergedDataTable.add(getProject(), slot, dataTable);
        }
        if (JIPipeGeneralDataApplicationSettings.getInstance().isGenerateResultPreviews())
            table.setRowHeight(JIPipeGeneralDataApplicationSettings.getInstance().getPreviewSize());
        else
            table.setRowHeight(25);
        previewRenderer = new JIPipeDesktopRowDataMergedTableCellRenderer(getDesktopProjectWorkbench(), mergedDataTable, scrollPane, table);
        dataAnnotationPreviewRenderer = new JIPipeDesktopRowDataAnnotationMergedTableCellRenderer(getDesktopProjectWorkbench(), mergedDataTable, scrollPane, table);
        table.setDefaultRenderer(JIPipeDataTableRowInfo.class, previewRenderer);
        table.setDefaultRenderer(JIPipeDataAnnotationInfo.class, dataAnnotationPreviewRenderer);
        table.setModel(mergedDataTable);
        refreshTable();
    }

    private void refreshTable() {
        table.setModel(new DefaultTableModel());
        table.setModel(mergedDataTable);
        TableColumnModel columnModel = table.getColumnModel();
        for (int i = 0; i < columnModel.getColumnCount(); ++i) {
            TableColumn column = columnModel.getColumn(i);
            column.setHeaderRenderer(new JIPipeDesktopMergedDataSlotTableColumnHeaderRenderer(mergedDataTable));
        }
        table.setAutoCreateRowSorter(true);
        table.setRowFilter(new JIPipeDesktopSearchTextFieldTableRowFilter(searchTextField));
        UIUtils.packDataTable(table);

        if (mergedDataTable.getRowCount() == 1) {
            table.setRowSelectionInterval(0, 0);
        }

        SwingUtilities.invokeLater(previewRenderer::updateRenderedPreviews);
        SwingUtilities.invokeLater(dataAnnotationPreviewRenderer::updateRenderedPreviews);
    }

    @Override
    public void onParameterChanged(JIPipeParameterCollection.ParameterChangedEvent event) {
        if (isDisplayable() && "preview-size".equals(event.getKey())) {
            reloadTable();
        }
    }
}
