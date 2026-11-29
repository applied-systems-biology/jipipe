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

package org.hkijena.jipipe.desktop.app.datatable;

import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.api.JIPipeProgressInfo;
import org.hkijena.jipipe.api.annotation.JIPipeDataAnnotation;
import org.hkijena.jipipe.api.annotation.JIPipeDataAnnotationMergeMode;
import org.hkijena.jipipe.api.annotation.JIPipeTextAnnotation;
import org.hkijena.jipipe.api.annotation.JIPipeTextAnnotationMergeMode;
import org.hkijena.jipipe.api.cache.JIPipeCache;
import org.hkijena.jipipe.api.data.JIPipeData;
import org.hkijena.jipipe.api.data.JIPipeDataInfo;
import org.hkijena.jipipe.api.data.JIPipeDataSlot;
import org.hkijena.jipipe.api.data.JIPipeDataTable;
import org.hkijena.jipipe.api.parameters.JIPipeParameterCollection;
import org.hkijena.jipipe.api.run.JIPipeQueuedRunnableExecutor;
import org.hkijena.jipipe.desktop.JIPipeDesktop;
import org.hkijena.jipipe.desktop.api.data.JIPipeDesktopDataDisplayOperation;
import org.hkijena.jipipe.desktop.app.JIPipeDesktopProjectWorkbench;
import org.hkijena.jipipe.desktop.app.JIPipeDesktopWorkbench;
import org.hkijena.jipipe.desktop.app.JIPipeDesktopWorkbenchPanel;
import org.hkijena.jipipe.desktop.app.cache.JIPipeDesktopDataInfoCellRenderer;
import org.hkijena.jipipe.desktop.app.cache.JIPipeDesktopDataTableRowDisplayUtil;
import org.hkijena.jipipe.desktop.app.cache.exporters.JIPipeDesktopDataExporterRun;
import org.hkijena.jipipe.desktop.app.cache.exporters.JIPipeDesktopDataTableToFilesByMetadataExporterRun;
import org.hkijena.jipipe.desktop.app.cache.exporters.JIPipeDesktopDataTableToOutputExporterRun;
import org.hkijena.jipipe.desktop.app.cache.exporters.JIPipeDesktopDataTableToZIPExporterRun;
import org.hkijena.jipipe.desktop.app.datatracer.JIPipeDesktopDataTracerUI;
import org.hkijena.jipipe.desktop.app.resultanalysis.renderers.JIPipeDesktopAnnotationTableCellRenderer;
import org.hkijena.jipipe.desktop.app.running.JIPipeDesktopRunExecuteUI;
import org.hkijena.jipipe.desktop.app.tableeditor.JIPipeDesktopTableEditor;
import org.hkijena.jipipe.desktop.commons.components.renderers.JIPipeDesktopComponentCellRenderer;
import org.hkijena.jipipe.desktop.commons.components.ribbon.JIPipeDesktopLargeButtonRibbonAction;
import org.hkijena.jipipe.desktop.commons.components.ribbon.JIPipeDesktopRibbon;
import org.hkijena.jipipe.desktop.commons.components.ribbon.JIPipeDesktopSmallButtonRibbonAction;
import org.hkijena.jipipe.desktop.commons.components.ribbon.JIPipeDesktopSmallToggleButtonRibbonAction;
import org.hkijena.jipipe.desktop.commons.components.search.JIPipeDesktopExtendedDataTableSearchTextFieldTableRowFilter;
import org.hkijena.jipipe.desktop.commons.components.search.JIPipeDesktopSearchTextField;
import org.hkijena.jipipe.desktop.commons.components.tabs.JIPipeDesktopTabPane;
import org.hkijena.jipipe.desktop.commons.dialogs.JIPipeDesktopDialogs;
import org.hkijena.jipipe.plugins.expressions.JIPipeExpressionParameterVariableInfo;
import org.hkijena.jipipe.plugins.expressions.ui.ExpressionBuilderUI;
import org.hkijena.jipipe.plugins.parameters.library.markup.HTMLText;
import org.hkijena.jipipe.plugins.settings.application.JIPipeFileChooserApplicationSettings;
import org.hkijena.jipipe.plugins.settings.application.JIPipeGeneralDataApplicationSettings;
import org.hkijena.jipipe.plugins.tables.datatypes.ResultsTableData;
import org.hkijena.jipipe.utils.PathUtils;
import org.hkijena.jipipe.utils.StringUtils;
import org.hkijena.jipipe.utils.UIUtils;
import org.hkijena.jipipe.utils.data.OwningStore;
import org.hkijena.jipipe.utils.data.Store;
import org.hkijena.jipipe.utils.debounce.StaticDebouncer;
import org.hkijena.jipipe.utils.scripting.ScriptUtils;
import org.jdesktop.swingx.JXTable;

import javax.swing.*;
import javax.swing.table.TableCellRenderer;
import javax.swing.table.TableColumn;
import javax.swing.table.TableColumnModel;
import java.awt.*;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * UI that displays a {@link JIPipeDataTable} that is cached
 */
public class JIPipeDesktopExtendedDataTableUI extends JIPipeDesktopWorkbenchPanel implements JIPipeCache.ModifiedEventListener, JIPipeParameterCollection.ParameterChangedEventListener {

    private final boolean updateWithCache;
    private final boolean externalRibbon;
    private final JIPipeDesktopSearchTextField searchTextField = new JIPipeDesktopSearchTextField();
    private final JIPipeDesktopRibbon ribbon = new JIPipeDesktopRibbon(2);
    private final JLabel infoLabel = new JLabel();
    private final StaticDebouncer updateStatusDebouncer;
    private Store<JIPipeDataTable> dataTableStore;
    private JXTable table;
    private JIPipeDesktopExtendedDataTableModel dataTableModel;
    private JScrollPane scrollPane;

    /**
     * @param workbenchUI     the workbench UI
     * @param dataTableStore  The slot
     * @param updateWithCache if the table should refresh on project cache changes
     * @param externalRibbon  if an external ribbon should be provided
     */
    public JIPipeDesktopExtendedDataTableUI(JIPipeDesktopWorkbench workbenchUI, Store<JIPipeDataTable> dataTableStore, boolean updateWithCache, boolean externalRibbon) {
        super(workbenchUI);
        this.dataTableStore = dataTableStore;
        this.updateWithCache = updateWithCache;
        this.externalRibbon = externalRibbon;
        this.updateStatusDebouncer = new StaticDebouncer(1500, this::updateStatus);

        initialize();
        reloadTable();
        if (updateWithCache && getDesktopWorkbench() instanceof JIPipeDesktopProjectWorkbench) {
            getDesktopWorkbench().getProject().getCache().getModifiedEventEmitter().subscribeWeak(this);
        }
        updateStatus();
        JIPipeGeneralDataApplicationSettings.getInstance().getParameterChangedEventEmitter().subscribeWeak(this);
        showDataRows(new int[0]);
    }

    public JIPipeDataTable getDataTable() {
        return dataTableStore.get();
    }

    public void setDataTable(Store<JIPipeDataTable> dataTableStore) {
        this.dataTableStore = dataTableStore;
        reloadTable();
    }

    private void reloadTable() {
        dataTableModel = new JIPipeDesktopExtendedDataTableModel(table, dataTableStore);
        table.setModel(dataTableModel);
        dataTableModel.setScrollPane(scrollPane);
        if (JIPipeGeneralDataApplicationSettings.getInstance().isGenerateCachePreviews())
            table.setRowHeight(JIPipeGeneralDataApplicationSettings.getInstance().getPreviewSize());
        else
            table.setRowHeight(25);
        table.setRowFilter(new JIPipeDesktopExtendedDataTableSearchTextFieldTableRowFilter(searchTextField));
        TableColumnModel columnModel = table.getColumnModel();
        for (int i = 0; i < columnModel.getColumnCount(); ++i) {
            TableColumn column = columnModel.getColumn(i);
            column.setHeaderRenderer(new WrapperColumnHeaderRenderer(dataTableStore));
        }
        table.setAutoCreateRowSorter(true);
        UIUtils.packDataTable(table);
        columnModel.getColumn(1).setPreferredWidth(JIPipeGeneralDataApplicationSettings.getInstance().getPreviewSize());
        SwingUtilities.invokeLater(dataTableModel::updateRenderedPreviews);
    }

    private void initialize() {
        setLayout(new BorderLayout());
        table = new JXTable();
        if (JIPipeGeneralDataApplicationSettings.getInstance().isGenerateCachePreviews())
            table.setRowHeight(JIPipeGeneralDataApplicationSettings.getInstance().getPreviewSize());
        else
            table.setRowHeight(25);
        table.setDefaultRenderer(JIPipeDataInfo.class, new JIPipeDesktopDataInfoCellRenderer());
        table.setDefaultRenderer(Component.class, new JIPipeDesktopComponentCellRenderer());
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
                if (SwingUtilities.isLeftMouseButton(e) && e.getClickCount() == 2) {
                    int[] selectedRows = table.getSelectedRows();
                    if (selectedRows.length > 0)
                        handleSlotRowDefaultAction(selectedRows[0], table.columnAtPoint(e.getPoint()));
                } else if (SwingUtilities.isRightMouseButton(e)) {
                    showContextMenu(e);
                }
            }
        });

        // Add info label
        infoLabel.setBorder(UIUtils.createEmptyBorder(4));
        add(infoLabel, BorderLayout.SOUTH);

        // Menu/Toolbar
        JPanel menuContainerPanel = new JPanel();
        menuContainerPanel.setLayout(new BoxLayout(menuContainerPanel, BoxLayout.Y_AXIS));
        add(menuContainerPanel, BorderLayout.NORTH);

        // Ribbon
        if (!externalRibbon) {
            menuContainerPanel.add(ribbon);
            buildRibbon(ribbon);
            ribbon.rebuildRibbon();
        }

        // Search toolbar
        initializeToolbar(menuContainerPanel);
    }

    private void showContextMenu(MouseEvent e) {
        int viewRow = table.rowAtPoint(e.getPoint());
        int viewCol = table.columnAtPoint(e.getPoint());
        if (viewRow >= 0) {
            int modelRow = table.convertRowIndexToModel(viewRow);
            table.setRowSelectionInterval(viewRow, viewRow);
            Object objectAtColumn;
            JIPipeDataTable dataTable = dataTableModel.getDataTable();
            int dataAnnotationColumn = -1;
            if (viewCol >= 0) {
                int modelColumn = table.convertColumnIndexToModel(viewCol);
                objectAtColumn = table.getModel().getValueAt(modelRow,
                        modelColumn);
                dataAnnotationColumn = modelColumn >= 0 ? dataTableModel.toDataAnnotationColumnIndex(table.convertColumnIndexToModel(modelColumn)) : -1;
            } else {
                objectAtColumn = null;
            }

            JPopupMenu popupMenu = new JPopupMenu();

            // Show/open with for data
            if (dataAnnotationColumn >= 0) {
                JIPipeDataAnnotation dataAnnotation = dataTable.getDataAnnotation(modelRow, dataAnnotationColumn);
                popupMenu.add(UIUtils.createMenuItem("Show data annotation", "Shows the data annotation '" + dataAnnotation.getName() + "'",
                        JIPipe.RESOURCES.getIcon16("actions/search.png"), () -> handleSlotRowDefaultAction(viewRow, viewCol)));
            }

            // Show/open with controls
            popupMenu.add(UIUtils.createMenuItem("Show", "Shows the data", JIPipe.RESOURCES.getIcon16("actions/search.png"), () -> handleSlotRowDefaultAction(viewRow, 0)));

            {
                JMenu openWithMenu = new JMenu();
                openWithMenu.setText("Open with ...");

                Class<? extends JIPipeData> dataClass = dataTable.getDataClass(modelRow);
                String datatypeId = JIPipe.getInstance().getDataTypes().getIdOf(dataClass);
                for (JIPipeDesktopDataDisplayOperation displayOperation : JIPipe.getInstance().getDataTypes().getSortedDisplayOperationsFor(datatypeId)) {
                    openWithMenu.add(UIUtils.createMenuItem(displayOperation.getName(), displayOperation.getDescription(), displayOperation.getIcon(),
                            () -> displayOperation.display(dataTable, modelRow, getDesktopWorkbench(), false)));
                }
                popupMenu.add(openWithMenu);
            }

            if (dataAnnotationColumn >= 0) {
                JIPipeDataAnnotation dataAnnotation = dataTable.getDataAnnotation(modelRow, dataAnnotationColumn);
                JMenu openWithMenu = new JMenu();
                openWithMenu.setText("Open " + dataAnnotation.getName() + " with ...");

                Class<? extends JIPipeData> dataClass = dataAnnotation.getDataClass();
                String datatypeId = JIPipe.getInstance().getDataTypes().getIdOf(dataClass);
                for (JIPipeDesktopDataDisplayOperation displayOperation : JIPipe.getInstance().getDataTypes().getSortedDisplayOperationsFor(datatypeId)) {
                    openWithMenu.add(UIUtils.createMenuItem(displayOperation.getName(), displayOperation.getDescription(), displayOperation.getIcon(),
                            () -> displayOperation.displayDataAnnotation(dataTable, modelRow, dataAnnotation, getDesktopWorkbench())));
                }
                popupMenu.add(openWithMenu);
            }

            // Trace
            if (getDesktopWorkbench() instanceof JIPipeDesktopProjectWorkbench) {
                popupMenu.add(UIUtils.createMenuItem("Trace ...",
                        "Allows to trace how the selected data was generated",
                        JIPipe.RESOURCES.getIcon16("actions/footsteps.png"),
                        () -> traceData(dataTable.getDataContext(modelRow).getId())));
            }

            // String (preview)
            if (objectAtColumn instanceof String) {
                popupMenu.addSeparator();
                popupMenu.add(UIUtils.createMenuItem("Copy string representation", "Copies the string '" + objectAtColumn + "' into the clipboard",
                        JIPipe.RESOURCES.getIcon16("actions/edit-copy.png"), () -> UIUtils.copyToClipboard(StringUtils.nullToEmpty(objectAtColumn))));
            }

            // Annotations
            if (objectAtColumn instanceof JIPipeTextAnnotation) {
                popupMenu.addSeparator();
                String annotationName = ((JIPipeTextAnnotation) objectAtColumn).getName();
                String annotationValue = ((JIPipeTextAnnotation) objectAtColumn).getValue();
                String annotationNameAndValue = annotationName + "=" + annotationValue;
                String filterExpression = annotationName + " == " + "\"" + ScriptUtils.escapeString(annotationValue) + "\"";
                popupMenu.add(UIUtils.createMenuItem("Copy " + annotationName + " name", "Copies the string '" + annotationName + "' into the clipboard",
                        JIPipe.RESOURCES.getIcon16("actions/edit-copy.png"), () -> UIUtils.copyToClipboard(StringUtils.nullToEmpty(annotationName))));
                popupMenu.add(UIUtils.createMenuItem("Copy " + annotationName + " value", "Copies the string '" + annotationValue + "' into the clipboard",
                        JIPipe.RESOURCES.getIcon16("actions/edit-copy.png"), () -> UIUtils.copyToClipboard(StringUtils.nullToEmpty(annotationValue))));
                popupMenu.add(UIUtils.createMenuItem("Copy " + annotationName + " name and value", "Copies the string '" + annotationNameAndValue + "' into the clipboard",
                        JIPipe.RESOURCES.getIcon16("actions/edit-copy.png"), () -> UIUtils.copyToClipboard(StringUtils.nullToEmpty(annotationNameAndValue))));
                popupMenu.add(UIUtils.createMenuItem("Copy " + annotationName + " as filter", "Copies the string '" + filterExpression + "' into the clipboard",
                        JIPipe.RESOURCES.getIcon16("actions/filter.png"), () -> UIUtils.copyToClipboard(StringUtils.nullToEmpty(filterExpression))));
            }

            popupMenu.addSeparator();

            popupMenu.add(UIUtils.createMenuItem("Export", "Exports the data", JIPipe.RESOURCES.getIcon16("actions/document-export.png"),
                    () -> {
                        Path path = JIPipeDesktop.saveFile(this, getDesktopWorkbench(), JIPipeFileChooserApplicationSettings.LastDirectoryKey.Data, "Export row " + modelRow, HTMLText.EMPTY);
                        if (path != null) {
                            Path directory = path.getParent();
                            String name = path.getFileName().toString();
                            JIPipeDesktopDataExporterRun run = new JIPipeDesktopDataExporterRun(dataTable.getData(modelRow, JIPipeData.class, new JIPipeProgressInfo()),
                                    directory, name);
                            JIPipeDesktopRunExecuteUI.runInDialog(getDesktopWorkbench(), SwingUtilities.getWindowAncestor(this), run, new JIPipeQueuedRunnableExecutor("Export"), JIPipeDesktopRunExecuteUI.GlobalLogMode.OnlyFailures);
                        }
                    }));

            if (dataAnnotationColumn >= 0) {
                JIPipeDataAnnotation dataAnnotation = dataTable.getDataAnnotation(modelRow, dataAnnotationColumn);
                popupMenu.add(UIUtils.createMenuItem("Export " + dataAnnotation.getName(), "Exports the data annotation '" + dataAnnotation.getName() + "'", JIPipe.RESOURCES.getIcon16("actions/document-export.png"),
                        () -> {
                            Path path = JIPipeDesktop.saveFile(this, getDesktopWorkbench(), JIPipeFileChooserApplicationSettings.LastDirectoryKey.Data, "Export row " + modelRow, HTMLText.EMPTY);
                            if (path != null) {
                                Path directory = path.getParent();
                                String name = path.getFileName().toString();
                                JIPipeDesktopDataExporterRun run = new JIPipeDesktopDataExporterRun(dataAnnotation.getData(JIPipeData.class, new JIPipeProgressInfo()),
                                        directory, name);
                                JIPipeDesktopRunExecuteUI.runInDialog(getDesktopWorkbench(), SwingUtilities.getWindowAncestor(this), run, new JIPipeQueuedRunnableExecutor("Export"), JIPipeDesktopRunExecuteUI.GlobalLogMode.OnlyFailures);
                            }
                        }));
            }

            popupMenu.show(table, e.getX(), e.getY());
        }
    }

    private void traceData(String id) {
        JIPipeDesktopDataTracerUI.openWindow((JIPipeDesktopProjectWorkbench) getDesktopWorkbench(), id);
    }

    public void buildRibbon(JIPipeDesktopRibbon ribbon) {
        initializeTableRibbon(ribbon);
        initializeExportRibbon(ribbon);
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

    public JIPipeDesktopRibbon getRibbon() {
        return ribbon;
    }

    private void initializeTableRibbon(JIPipeDesktopRibbon ribbon) {
        JIPipeDesktopRibbon.Task viewTask = ribbon.getOrCreateTask("Table");
        JIPipeDesktopRibbon.Band tableBand = viewTask.getOrCreateBand("General");
        JIPipeDesktopRibbon.Band previewBand = viewTask.getOrCreateBand("Previews");

        // Table band
        tableBand.add(new JIPipeDesktopLargeButtonRibbonAction("Open as tab", "Opens the current table in a new tab", JIPipe.RESOURCES.getIcon32("actions/open-in-new-window.png"), this::openTableInNewTab));
        tableBand.add(new JIPipeDesktopLargeButtonRibbonAction("Filter", "Opens the current filtered table in a new tab", JIPipe.RESOURCES.getIcon32("actions/view-filter.png"), this::openFilteredTableInNewTab));
        tableBand.add(new JIPipeDesktopSmallButtonRibbonAction("Fit columns", "Fits the table columns to their contents", JIPipe.RESOURCES.getIcon16("actions/zoom-fit-width.png"), table::packAll));
        tableBand.add(new JIPipeDesktopSmallButtonRibbonAction("Compact columns", "Auto-size columns to the default size", JIPipe.RESOURCES.getIcon16("actions/zoom-fit-width.png"), () -> UIUtils.packDataTable(table)));

        // Preview band
        previewBand.add(new JIPipeDesktopSmallToggleButtonRibbonAction("Enable previews", "Allows to toggle previews on and off", JIPipe.RESOURCES.getIcon16("actions/zoom.png"), JIPipeDesktopDataTableToolBarGroups.isGenerateCachePreviews(), (toggle) -> JIPipeDesktopDataTableToolBarGroups.setGenerateCachePreviews(toggle.isSelected(), this::reloadTable)));
        previewBand.add(new JIPipeDesktopRibbon.Action(JIPipeDesktopDataTableToolBarGroups.createSizeControl(), 1, new Insets(2, 2, 2, 2)));
    }

    private void initializeExportRibbon(JIPipeDesktopRibbon ribbon) {
        JIPipeDesktopRibbon.Task exportTask = ribbon.getOrCreateTask("Export");
        JIPipeDesktopRibbon.Band dataBand = exportTask.getOrCreateBand("Data");
        JIPipeDesktopRibbon.Band metadataBand = exportTask.getOrCreateBand("Metadata");
        JIPipeDesktopRibbon.Band tableBand = exportTask.getOrCreateBand("Table");

        // Data band
        dataBand.add(new JIPipeDesktopLargeButtonRibbonAction("As files", "Exports all data as files named according to annotations", JIPipe.RESOURCES.getIcon32("actions/document-export.png"), this::exportByMetadataExporter));

        // Metadata band
        metadataBand.add(new JIPipeDesktopSmallButtonRibbonAction("To CSV/Excel", "Exports the text annotations as table", JIPipe.RESOURCES.getIcon16("actions/table.png"), this::exportMetadataAsFiles));
        metadataBand.add(new JIPipeDesktopSmallButtonRibbonAction("Open as table", "Opens the text annotations as table", JIPipe.RESOURCES.getIcon16("actions/open-in-new-window.png"), this::exportMetadataAsTableEditor));

        // Table band
        tableBand.add(new JIPipeDesktopSmallButtonRibbonAction("As ZIP", "Exports the whole table as ZIP file", JIPipe.RESOURCES.getIcon16("actions/package.png"), this::exportAsJIPipeSlotZIP));
        tableBand.add(new JIPipeDesktopSmallButtonRibbonAction("As directory", "Exports the whole table as directory", JIPipe.RESOURCES.getIcon16("actions/folder-open.png"), this::exportAsJIPipeSlotDirectory));
    }

    /**
     * Builds the Export bands' actions as menu items: the shared source for the export menu of
     * the adaptive toolbar (via {@link JIPipeDesktopDataTableToolBarGroups#buildExportMenu}).
     * The legacy ribbon keeps its Export bands. Null entries become separators.
     *
     * @return the export menu items
     */
    public List<JMenuItem> createExportMenuItems() {
        List<JMenuItem> items = new ArrayList<>();

        // Data band
        items.add(UIUtils.createMenuItem("As files", "Exports all data as files named according to annotations",
                JIPipe.RESOURCES.getIcon16("actions/document-export.png"), this::exportByMetadataExporter));

        // Metadata band
        items.add(null);
        items.add(UIUtils.createMenuItem("To CSV/Excel", "Exports the text annotations as table",
                JIPipe.RESOURCES.getIcon16("actions/table.png"), this::exportMetadataAsFiles));
        items.add(UIUtils.createMenuItem("Open as table", "Opens the text annotations as table",
                JIPipe.RESOURCES.getIcon16("actions/open-in-new-window.png"), this::exportMetadataAsTableEditor));

        // Table band
        items.add(null);
        items.add(UIUtils.createMenuItem("As ZIP", "Exports the whole table as ZIP file",
                JIPipe.RESOURCES.getIcon16("actions/package.png"), this::exportAsJIPipeSlotZIP));
        items.add(UIUtils.createMenuItem("As directory", "Exports the whole table as directory",
                JIPipe.RESOURCES.getIcon16("actions/folder-open.png"), this::exportAsJIPipeSlotDirectory));
        return items;
    }

    private void openFilteredTableInNewTab() {
        String name = getDataTable().getDisplayName();
        if (searchTextField.getSearchStrings().length > 0) {
            name = "[Filtered] " + name;
        } else {
            name = "Copy of " + name;
        }
        JIPipeDataTable dataTable = dataTableStore.get();
        if (dataTable != null) {
            JIPipeDataTable copy = new JIPipeDataTable(dataTable.getAcceptedDataType());
            if (table.getRowFilter() != null) {
                for (int viewRow = 0; viewRow < table.getRowCount(); viewRow++) {
                    int modelRow = table.convertRowIndexToModel(viewRow);
                    copy.addData(dataTable.getDataItemStore(modelRow),
                            dataTable.getTextAnnotations(modelRow),
                            JIPipeTextAnnotationMergeMode.OverwriteExisting,
                            dataTable.getDataAnnotations(modelRow),
                            JIPipeDataAnnotationMergeMode.OverwriteExisting,
                            dataTable.getDataContext(modelRow),
                            new JIPipeProgressInfo());
                }
            }
            getDesktopWorkbench().getDocumentTabPane().addTab(name,
                    JIPipe.RESOURCES.getIcon16("data-types/data-table.png"),
                    new JIPipeDesktopExtendedDataTableUI(getDesktopWorkbench(), new OwningStore<>(copy), true, false),
                    JIPipeDesktopTabPane.CloseMode.withSilentCloseButton,
                    true);
            getDesktopWorkbench().getDocumentTabPane().switchToLastTab();
        }
    }

    private void openTableInNewTab() {
        String name = "Cache: " + getDataTable().getDisplayName();
        getDesktopWorkbench().getDocumentTabPane().addTab(name,
                JIPipe.RESOURCES.getIcon16("actions/database.png"),
                new JIPipeDesktopExtendedDataTableUI(getDesktopWorkbench(), dataTableStore, true, false),
                JIPipeDesktopTabPane.CloseMode.withSilentCloseButton,
                true);
        getDesktopWorkbench().getDocumentTabPane().switchToLastTab();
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

    private void exportMetadataAsTableEditor() {
        JIPipeDataTable dataTable = dataTableStore.get();
        if (dataTable != null) {
            ResultsTableData tableData = dataTableModel.getDataTable().toAnnotationTable(true);
            JIPipeDesktopTableEditor.openWindow(getDesktopWorkbench(), tableData, dataTable.getLocation(JIPipeDataSlot.LOCATION_KEY_NODE_DISPLAY_NAME, "")
                    + "/" + dataTable.getLocation(JIPipeDataSlot.LOCATION_KEY_SLOT_NAME, ""));
        }

    }

    private void exportByMetadataExporter() {
        JIPipeDataTable dataTable = dataTableStore.get();
        if (dataTable != null) {
            JIPipeDesktopDataTableToFilesByMetadataExporterRun run = new JIPipeDesktopDataTableToFilesByMetadataExporterRun(getDesktopWorkbench(), Collections.singletonList(dataTable), false);
            if (run.setup()) {
                JIPipeQueuedRunnableExecutor.getInstance().enqueue(run);
            }
        }
    }

    private void exportAsJIPipeSlotDirectory() {
        JIPipeDataTable dataTable = dataTableStore.get();
        if (dataTable != null) {
            Path directory = JIPipeDesktop.openDirectory(this, getDesktopWorkbench(), JIPipeFileChooserApplicationSettings.LastDirectoryKey.Data, "Export as JIPipe data table", HTMLText.EMPTY);
            if (directory != null) {
                try {
                    if (Files.isDirectory(directory) && Files.list(directory).findAny().isPresent()) {
                        if (!JIPipeDesktopDialogs.confirm(this, "Export as JIPipe data table", "The selected directory " + directory + " is not empty. The contents will be deleted before writing the outputs. " +
                                "Continue anyway?"))
                            return;
                    }
                } catch (Exception e) {
                    e.printStackTrace();
                }
                JIPipeDesktopDataTableToOutputExporterRun run = new JIPipeDesktopDataTableToOutputExporterRun(getDesktopWorkbench(),
                        directory,
                        Collections.singletonList(dataTable),
                        false,
                        true);
                JIPipeQueuedRunnableExecutor.getInstance().enqueue(run);
            }
        }
    }

    private void exportAsJIPipeSlotZIP() {
        JIPipeDataTable dataTable = dataTableStore.get();
        if (dataTable != null) {
            Path outputZipFile = JIPipeDesktop.saveFile(this, getDesktopWorkbench(), JIPipeFileChooserApplicationSettings.LastDirectoryKey.Data, "Export as JIPipe data table (*.zip)", HTMLText.EMPTY, PathUtils.EXTENSION_FILTER_ZIP);
            if (outputZipFile != null) {
                outputZipFile = PathUtils.ensureExtension(outputZipFile, ".zip");
                if (Files.isRegularFile(outputZipFile)) {
                    if (!JIPipeDesktopDialogs.confirm(getDesktopWorkbench().getWindow(),
                            "Export *.zip",
                            "The file '" + outputZipFile + "' already exists. Do you want to overwrite the file?"))
                        return;
                }
                JIPipeDesktopDataTableToZIPExporterRun run = new JIPipeDesktopDataTableToZIPExporterRun(getDesktopWorkbench(),
                        outputZipFile,
                        dataTable);
                JIPipeQueuedRunnableExecutor.getInstance().enqueue(run);
            }
        }
    }

    private void exportMetadataAsFiles() {
        Path path = JIPipeDesktop.saveFile(this, getDesktopWorkbench(), JIPipeFileChooserApplicationSettings.LastDirectoryKey.Projects, "Export as file", HTMLText.EMPTY, PathUtils.EXTENSION_FILTER_CSV, PathUtils.EXTENSION_FILTER_XLSX);
        if (path != null) {
            ResultsTableData tableData = dataTableModel.getDataTable().toAnnotationTable(true);
            if (PathUtils.EXTENSION_FILTER_XLSX.accept(path.toFile())) {
                tableData.saveAsXLSX(path);
            } else {
                tableData.saveAsCSV(path);
            }
        }
    }

    private void handleSlotRowDefaultAction(int selectedRow, int selectedColumn) {
        JIPipeDataTable dataTable = dataTableStore.get();
        if (dataTable != null) {
            int row = table.getRowSorter().convertRowIndexToModel(selectedRow);
            int dataAnnotationColumn = selectedColumn >= 0 ? dataTableModel.toDataAnnotationColumnIndex(table.convertColumnIndexToModel(selectedColumn)) : -1;
            JIPipeDesktopDataTableRowDisplayUtil rowUI = new JIPipeDesktopDataTableRowDisplayUtil(getDesktopWorkbench(), dataTableStore, row);
            rowUI.handleDefaultActionOrDisplayDataAnnotation(dataAnnotationColumn);
        }
    }

    private void showDataRows(int[] selectedRows) {

        JIPipeDataTable dataTable = dataTableStore.get();
        if (dataTable != null) {
            infoLabel.setText(dataTable.getRowCount() + " rows" + (selectedRows.length > 0 ? ", " + selectedRows.length + " selected" : ""));
        } else {
            infoLabel.setText("No data available");
        }
    }

    /**
     * Triggered when the cache was updated
     *
     * @param event generated event
     */
    @Override
    public void onCacheModified(JIPipeCache.ModifiedEvent event) {
        this.updateStatusDebouncer.debounce();
    }

    private void updateStatus() {
        JIPipeDataTable dataTable = dataTableStore.get();
        if (dataTable != null) {
            if (updateWithCache && dataTable.getRowCount() == 0) {
                if (getDesktopWorkbench() instanceof JIPipeDesktopProjectWorkbench) {
                    ((JIPipeDesktopProjectWorkbench) getDesktopWorkbench()).getProject().getCache().getModifiedEventEmitter().unsubscribe(this);
                }
            }
        }
    }

    @Override
    public void onParameterChanged(JIPipeParameterCollection.ParameterChangedEvent event) {
        if (isDisplayable() && "preview-size".equals(event.getKey())) {
            reloadTable();
        }
    }

    /**
     * Renders the column header of {@link JIPipeDesktopExtendedDataTableModel}
     */
    public static class WrapperColumnHeaderRenderer implements TableCellRenderer {
        private final Store<JIPipeDataTable> dataTableStore;

        /**
         * Creates a new instance
         *
         * @param dataTableStore The table reference
         */
        public WrapperColumnHeaderRenderer(Store<JIPipeDataTable> dataTableStore) {
            this.dataTableStore = dataTableStore;
        }

        /**
         * Converts the column index to an annotation column index, or returns -1 if the column is not one
         *
         * @param columnIndex absolute column index
         * @return relative annotation column index, or -1
         */
        public int toAnnotationColumnIndex(int columnIndex) {
            JIPipeDataTable dataTable = dataTableStore.get();
            if (dataTable != null) {
                if (columnIndex >= dataTable.getDataAnnotationColumnNames().size() + 4)
                    return columnIndex - dataTable.getDataAnnotationColumnNames().size() - 4;
                else
                    return -1;
            } else {
                return -1;
            }
        }

        /**
         * Converts the column index to a data annotation column index, or returns -1 if the column is not one
         *
         * @param columnIndex absolute column index
         * @return relative data annotation column index, or -1
         */
        public int toDataAnnotationColumnIndex(int columnIndex) {
            JIPipeDataTable dataTable = dataTableStore.get();
            if (dataTable != null) {
                if (columnIndex < dataTable.getDataAnnotationColumnNames().size() + 4 && (columnIndex - 4) < dataTable.getDataAnnotationColumnNames().size()) {
                    return columnIndex - 4;
                } else {
                    return -1;
                }
            } else {
                return -1;
            }
        }

        @Override
        public Component getTableCellRendererComponent(JTable table, Object value, boolean isSelected, boolean hasFocus, int row, int column) {
            TableCellRenderer defaultRenderer = table.getTableHeader().getDefaultRenderer();
            JIPipeDataTable dataTable = dataTableStore.get();
            int modelColumn = table.convertColumnIndexToModel(column);
            if (modelColumn < 4) {
                return defaultRenderer.getTableCellRendererComponent(table, value, isSelected, hasFocus, row, column);
            } else if (toDataAnnotationColumnIndex(modelColumn) != -1) {
                if (dataTable != null) {
                    String info = dataTable.getDataAnnotationColumnNames().get(toDataAnnotationColumnIndex(modelColumn));
                    String html = String.format("<html><table><tr><td><img src=\"%s\"/></td><td>%s</tr>",
                            JIPipe.RESOURCES.getIcon16("data-types/data-annotation.png"),
                            info);
                    return defaultRenderer.getTableCellRendererComponent(table, html, isSelected, hasFocus, row, column);
                } else {
                    return new JLabel("NA");
                }
            } else {
                if (dataTable != null) {
                    int annotationColumnIndex = toAnnotationColumnIndex(modelColumn);
                    if (annotationColumnIndex < dataTable.getTextAnnotationColumnNames().size()) {
                        String info = dataTable.getTextAnnotationColumnNames().get(annotationColumnIndex);
                        String html = String.format("<html><table><tr><td><img src=\"%s\"/></td><td>%s</tr>",
                                JIPipe.RESOURCES.getIcon16("data-types/annotation.png"),
                                info);
                        return defaultRenderer.getTableCellRendererComponent(table, html, isSelected, hasFocus, row, column);
                    } else {
                        return defaultRenderer.getTableCellRendererComponent(table, "Annotation", isSelected, hasFocus, row, column);
                    }
                } else {
                    return new JLabel("NA");
                }
            }
        }
    }
}
