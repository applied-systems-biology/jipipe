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

package org.hkijena.jipipe.desktop.app.tableeditor;

import com.google.common.html.HtmlEscapers;
import com.google.common.primitives.Ints;
import org.apache.commons.lang3.math.NumberUtils;
import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.api.JIPipeProgressInfo;
import org.hkijena.jipipe.api.compat.ImageJExportParameters;
import org.hkijena.jipipe.api.service.components.JIPipeExpressionFunctionsServiceComponent;
import org.hkijena.jipipe.desktop.JIPipeDesktop;
import org.hkijena.jipipe.desktop.app.JIPipeDesktopProjectWorkbench;
import org.hkijena.jipipe.desktop.app.JIPipeDesktopWorkbench;
import org.hkijena.jipipe.desktop.app.JIPipeDesktopWorkbenchPanel;
import org.hkijena.jipipe.desktop.app.ploteditor.JFreeChartPlotEditor;
import org.hkijena.jipipe.desktop.commons.components.toolbar.JIPipeDesktopToolBar;
import org.hkijena.jipipe.desktop.commons.components.toolbar.JIPipeDesktopToolBarAction;
import org.hkijena.jipipe.desktop.commons.components.tabs.JIPipeDesktopTabPane;
import org.hkijena.jipipe.desktop.commons.dialogs.JIPipeDesktopDialogs;
import org.hkijena.jipipe.plugins.parameters.library.markup.HTMLText;
import org.hkijena.jipipe.plugins.settings.application.JIPipeFileChooserApplicationSettings;
import org.hkijena.jipipe.plugins.settings.application.JIPipeTableViewerUIApplicationSettings;
import org.hkijena.jipipe.plugins.tables.ConvertingColumnOperation;
import org.hkijena.jipipe.plugins.tables.datatypes.ResultsTableData;
import org.hkijena.jipipe.utils.PathUtils;
import org.hkijena.jipipe.utils.StringUtils;
import org.hkijena.jipipe.utils.ThemeUtils;
import org.hkijena.jipipe.utils.UIUtils;
import org.hkijena.jipipe.utils.ui.BusyCursor;
import org.jdesktop.swingx.JXTable;

import javax.swing.*;
import javax.swing.border.LineBorder;
import javax.swing.event.PopupMenuEvent;
import javax.swing.event.PopupMenuListener;
import javax.swing.table.DefaultTableModel;
import javax.swing.table.TableCellRenderer;
import java.awt.*;
import java.nio.file.Path;
import java.util.*;
import java.util.List;
import java.util.stream.Collectors;

import static org.hkijena.jipipe.desktop.commons.components.toolbar.JIPipeDesktopToolBarSolver.Tier;

/**
 * Spreadsheet UI
 */
public class JIPipeDesktopTableEditor extends JIPipeDesktopWorkbenchPanel {
    private static final int MAX_UNDO = 10;
    private final JIPipeTableViewerUIApplicationSettings settings;
    private final Stack<ResultsTableData> undoBuffer = new Stack<>();
    private final JPanel contentPanel = new JPanel(new BorderLayout());
    private ResultsTableData tableModel;
    private JXTable jxTable;
    private boolean isRebuildingSelection = false;
    private final JIPipeDesktopToolBar toolBar = new JIPipeDesktopToolBar();

    /**
     * @param workbench  the workbench
     * @param tableModel the table
     */
    public JIPipeDesktopTableEditor(JIPipeDesktopWorkbench workbench, ResultsTableData tableModel) {
        super(workbench);
        if (JIPipe.getInstance() != null) {
            settings = JIPipeTableViewerUIApplicationSettings.getInstance();
        } else {
            settings = new JIPipeTableViewerUIApplicationSettings();
        }
        this.tableModel = tableModel;
        initialize();
        setTableModel(tableModel);
    }

    /**
     * Imports a table from CSV and creates a new editor tab
     *
     * @param fileName    CSV file
     * @param workbenchUI workbench
     */
    public static ResultsTableData importTableFromCSV(Path fileName, JIPipeDesktopProjectWorkbench workbenchUI) {
        ResultsTableData tableData = ResultsTableData.fromCSV(fileName);
        // Create table analyzer
        workbenchUI.getDocumentTabPane().addTab(fileName.getFileName().toString(), JIPipe.RESOURCES.getIcon16("data-types/results-table.png"),
                new JIPipeDesktopTableEditor(workbenchUI, tableData), JIPipeDesktopTabPane.CloseMode.withAskOnCloseButton, true);
        return tableData;
    }

    /**
     * Shows table data in a new window
     *
     * @param workbench the workbench
     * @param tableData the data
     * @param title     the title
     * @return the table editor component
     */
    public static JIPipeDesktopTableEditor openWindow(JIPipeDesktopWorkbench workbench, ResultsTableData tableData, String title) {
        JFrame window = new JFrame(title);
        window.getContentPane().setLayout(new BorderLayout());
        window.setIconImage(UIUtils.getJIPipeIcon128());
        JIPipeDesktopTableEditor editor = new JIPipeDesktopTableEditor(workbench, tableData);
        window.getContentPane().add(editor, BorderLayout.CENTER);
        window.getContentPane().add(editor.getToolBar(), BorderLayout.NORTH);
        window.pack();
        window.setSize(1024, 768);
        window.setLocationRelativeTo(workbench.getWindow());
        window.setVisible(true);
        SwingUtilities.invokeLater(editor::repaint);
        return editor;
    }

    private void initialize() {
        setLayout(new BorderLayout());
        add(contentPanel, BorderLayout.CENTER);

        // Generate toolbar
        rebuildToolBar();

        jxTable = new JXTable();
        jxTable.setModel(tableModel);
        jxTable.setColumnSelectionAllowed(true);
        jxTable.setRowSelectionAllowed(true);
        jxTable.setAutoResizeMode(JTable.AUTO_RESIZE_OFF);
        jxTable.setDefaultRenderer(String.class, new Renderer(this));
        jxTable.setDefaultRenderer(Double.class, new Renderer(this));
        jxTable.setDefaultEditor(Double.class, new NumberEditor());
        jxTable.packAll();

        getContentPanel().add(jxTable.getTableHeader(), BorderLayout.NORTH);
        getContentPanel().add(new JScrollPane(jxTable), BorderLayout.CENTER);
    }

    /**
     * Clears and refills the editor's toolbar, then rebuilds the row. Used by the standalone
     * window (the toolbar is hosted north of the editor) and by the data viewer viewers before
     * they hand the groups into the window toolbar via
     * {@link #buildToolBarGroups(JIPipeDesktopToolBar)}.
     */
    public void rebuildToolBar() {
        toolBar.clear();
        buildToolBarGroups(toolBar);
        toolBar.rebuild();
    }

    /**
     * Adds the editor's toolbar groups into the given toolbar. Called by {@link #rebuildToolBar()}
     * for the editor's own toolbar, and by the data viewer viewers that embed the editor inside
     * the data viewer window: there the groups join the window's toolbar row. The {@code file}
     * group stays its own group in both hosts: the Excel-like family's file handling (Open, Save,
     * Clone) is never merged into a host's export menu. The ImageJ import/export lives in its own
     * menu-only {@code import-export} group.
     *
     * @param toolBar the toolbar that receives the groups
     */
    public void buildToolBarGroups(JIPipeDesktopToolBar toolBar) {
        initializeEditToolBarGroups(toolBar);
        initializeRowsToolBarGroups(toolBar);
        initializeColumnsToolBarGroups(toolBar);
        initializeSelectToolBarGroups(toolBar);
        initializeViewToolBarGroups(toolBar);
    }

    private void initializeRowsToolBarGroups(JIPipeDesktopToolBar toolBar) {
        JIPipeDesktopToolBar.Group rows = toolBar.getOrCreateGroup("rows", "Rows", Tier.PRIMARY, 2);
        rows.addAction(JIPipeDesktopToolBarAction.button("Add row", "Adds a new row",
                JIPipe.RESOURCES.getIcon16("actions/edit-table-insert-row-below.png"), this::addRow));
        rows.addAction(JIPipeDesktopToolBarAction.button("Delete selection", "Deletes the selected rows",
                JIPipe.RESOURCES.getIcon16("actions/delete.png"), this::removeSelectedRows));
    }

    private void initializeSelectToolBarGroups(JIPipeDesktopToolBar toolBar) {
        JIPipeDesktopToolBar.Group select = toolBar.getOrCreateGroup("select", "Select", Tier.SECONDARY, 4);
        select.addAction(JIPipeDesktopToolBarAction.button("Invert selection", "Inverts the selection",
                JIPipe.RESOURCES.getIcon16("actions/edit-select-invert.png"), this::invertSelection));
        select.addAction(JIPipeDesktopToolBarAction.button("Select whole row", "Expands the selection to the whole row",
                JIPipe.RESOURCES.getIcon16("actions/stock_select-row.png"), this::selectWholeRow));
        select.addAction(JIPipeDesktopToolBarAction.button("Select equivalent rows",
                "Select all rows that contain the selection of values",
                JIPipe.RESOURCES.getIcon16("actions/view-filter.png"), this::selectEquivalent));
        select.addAction(JIPipeDesktopToolBarAction.button("Select whole column", "Expands the selection to the whole column",
                JIPipe.RESOURCES.getIcon16("actions/stock_select-column.png"), this::selectWholeColumn));
    }

    private void initializeViewToolBarGroups(JIPipeDesktopToolBar toolBar) {
        JIPipeDesktopToolBar.Group view = toolBar.getOrCreateGroup("view", "View", Tier.TERTIARY, 5);
        view.addAction(JIPipeDesktopToolBarAction.button("Auto-size columns",
                "Resizes the selected columns, so they fit their contents.",
                JIPipe.RESOURCES.getIcon16("actions/resizecol.png"), this::autoSizeColumns));
    }

    private void initializeColumnsToolBarGroups(JIPipeDesktopToolBar toolBar) {
        JIPipeDesktopToolBar.Group columns = toolBar.getOrCreateGroup("columns", "Columns", Tier.PRIMARY, 3);
        columns.addAction(JIPipeDesktopToolBarAction.button("New string column", "Adds a new string column",
                JIPipe.RESOURCES.getIcon16("actions/draw-text.png"), () -> addColumn(true)));
        columns.addAction(JIPipeDesktopToolBarAction.button("New numeric column", "Adds a new numeric column",
                JIPipe.RESOURCES.getIcon16("actions/format-number-percent.png"), () -> addColumn(false)));
        columns.addAction(JIPipeDesktopToolBarAction.button("Duplicate", "Duplicates the selected columns",
                JIPipe.RESOURCES.getIcon16("actions/edit-duplicate.png"), this::copyColumn));
        columns.addAction(JIPipeDesktopToolBarAction.button("Delete", "Deletes the selected columns",
                JIPipe.RESOURCES.getIcon16("actions/delete.png"), this::removeSelectedColumns));
        columns.addAction(JIPipeDesktopToolBarAction.button("Rename", "Renames the selected column",
                JIPipe.RESOURCES.getIcon16("actions/tag.png"), this::renameColumn));
        columns.addAction(JIPipeDesktopToolBarAction.button("To string column", "Converts the column to a string column",
                JIPipe.RESOURCES.getIcon16("actions/edit-select-text.png"), this::selectedColumnsToString));
        columns.addAction(JIPipeDesktopToolBarAction.button("To numeric column", "Converts the column to a numeric column",
                JIPipe.RESOURCES.getIcon16("actions/edit-select-number.png"), this::selectedColumnsToNumeric));
    }

    private void initializeEditToolBarGroups(JIPipeDesktopToolBar toolBar) {
        JIPipeDesktopToolBar.Group edit = toolBar.getOrCreateGroup("edit", "Edit", Tier.PRIMARY, 0);
        edit.addAction(JIPipeDesktopToolBarAction.button("Undo", "Reverts the last operation",
                JIPipe.RESOURCES.getIcon16("actions/edit-undo.png"), this::undo));
        edit.addAction(JIPipeDesktopToolBarAction.button("Summarize",
                "Collapses the table into a one-row table by applying a sum operation on each column",
                JIPipe.RESOURCES.getIcon16("actions/statistics.png"), this::summarizeColumns));
        {
            JIPipeDesktopToolBarAction convertAction = JIPipeDesktopToolBarAction.menuButton("Apply function",
                    "Applies a function to the selected table cells",
                    JIPipe.RESOURCES.getIcon16("actions/insert-math-expression.png"));
            JPopupMenu convertMenu = convertAction.getPopupMenu();
            // Per-show rebuild: the menu is refilled whenever it is about to open (the listener
            // runs before the popup is realized, so the fresh content defines the popup size)
            convertMenu.addPopupMenuListener(new PopupMenuListener() {
                @Override
                public void popupMenuWillBecomeVisible(PopupMenuEvent e) {
                    updateConvertMenu((JButton) convertAction.getFirstComponent(), convertMenu);
                }

                @Override
                public void popupMenuWillBecomeInvisible(PopupMenuEvent e) {

                }

                @Override
                public void popupMenuCanceled(PopupMenuEvent e) {

                }
            });
            edit.addAction(convertAction);
        }
        edit.addAction(JIPipeDesktopToolBarAction.button("Plot", "Creates a plot from this table",
                JIPipe.RESOURCES.getIcon16("actions/labplot-xy-plot-two-axes.png"), this::createNewPlot));

        // The file group is the Excel-like family's own file handling. It is never merged into
        // a host's export group: it coexists with it (e.g. with the data viewer window's Export
        // menu that handles the displayed data)
        JIPipeDesktopToolBar.Group file = toolBar.getOrCreateGroup("file", "File", Tier.SECONDARY, 1);
        file.addAction(JIPipeDesktopToolBarAction.button("Open", "Opens a table from a file",
                JIPipe.RESOURCES.getIcon16("actions/fileopen.png"), this::openTableFromFile));
        file.addAction(JIPipeDesktopToolBarAction.button("Save", "Saves the table to a file",
                JIPipe.RESOURCES.getIcon16("actions/document-save.png"), this::exportTableToFile));
        file.addAction(JIPipeDesktopToolBarAction.button("Clone", "Creates a copy of the table in a new window",
                JIPipe.RESOURCES.getIcon16("actions/entry-clone.png"), this::cloneTableToNewWindow));

        // ImageJ import/export as a menu-only group (the established pattern of the cache
        // browser's and mask drawer's Import/Export menus): the collapsed menu button shows the
        // first item's icon plus caret. Order 5 within SECONDARY: in a host toolbar that also
        // carries the data viewer window's own Export menu (SECONDARY, order 2), the editor's
        // groups are contributed after the window's, so order 2 (with its tie-break to the later
        // insertion) landed the Import/Export menu directly next to the Export menu. Order 5
        // trails the editor's own Select group, keeping the menu-only group at the end of the
        // row in the standalone editor and separating it from the host's Export menu there
        JIPipeDesktopToolBar.Group importExport = toolBar.getOrCreateGroup("import-export", "Import/Export", Tier.SECONDARY, 5);
        importExport.setMenuOnly(true);
        importExport.addAction(JIPipeDesktopToolBarAction.button("From ImageJ", "Imports a table from ImageJ",
                JIPipe.RESOURCES.getIcon16("actions/document-import.png"), this::importTableFromImageJ));
        importExport.addAction(JIPipeDesktopToolBarAction.button("To ImageJ", "Exports the table to ImageJ",
                JIPipe.RESOURCES.getIcon16("actions/document-export.png"), this::exportTableToImageJ));
    }

    private void exportTableToImageJ() {
        JIPipe.getImageJAdapters().getDefaultExporterFor(ResultsTableData.class).exportData(tableModel,
                new ImageJExportParameters(true, false, false, "" + tableModel), new JIPipeProgressInfo());
    }

    private void importTableFromImageJ() {
        JIPipeDesktopOpenTableFromImageJDialogUI dialog = new JIPipeDesktopOpenTableFromImageJDialogUI(getDesktopWorkbench());
        dialog.setSize(640, 480);
        dialog.setLocationRelativeTo(SwingUtilities.getWindowAncestor(this));
        dialog.pack();
        dialog.setModal(true);
        dialog.setVisible(true);
    }

    private void selectedColumnsToString() {
        try (BusyCursor busyCursor = new BusyCursor(this)) {
            if (jxTable.getSelectedColumns() != null) {
                createUndoSnapshot();
                Set<String> selection = new HashSet<>();
                for (int viewIndex : jxTable.getSelectedColumns()) {
                    int modelIndex = jxTable.convertColumnIndexToModel(viewIndex);
                    selection.add(tableModel.getColumnName(modelIndex));
                }
                for (String column : selection) {
                    int index = tableModel.getColumnIndex(column);
                    tableModel.convertToStringColumn(index);
                }

                refreshTable();
            }
        }
    }

    private void selectedColumnsToNumeric() {
        try (BusyCursor busyCursor = new BusyCursor(this)) {
            if (jxTable.getSelectedColumns() != null) {
                createUndoSnapshot();
                Set<String> selection = new HashSet<>();
                for (int viewIndex : jxTable.getSelectedColumns()) {
                    int modelIndex = jxTable.convertColumnIndexToModel(viewIndex);
                    selection.add(tableModel.getColumnName(modelIndex));
                }
                for (String column : selection) {
                    int index = tableModel.getColumnIndex(column);
                    tableModel.convertToNumericColumn(index);
                }

                refreshTable();
            }
        }
    }

    private void openTableFromFile() {
        Path fileName = JIPipeDesktop.openFile(this, getDesktopWorkbench(), JIPipeFileChooserApplicationSettings.LastDirectoryKey.Projects, "Open table", HTMLText.EMPTY, PathUtils.EXTENSION_FILTER_CSV, PathUtils.EXTENSION_FILTER_XLSX);
        if (fileName != null) {
            ResultsTableData tableData;
            if (PathUtils.EXTENSION_FILTER_XLSX.accept(fileName.toFile())) {
                tableData = ResultsTableData.fromXLSX(fileName).values().iterator().next();
            } else {
                tableData = ResultsTableData.fromCSV(fileName);
            }
            tableModel = tableData;
            jxTable.setModel(tableData);
            jxTable.packAll();
        }
    }

    private void mergeTablesFromDifferentWindows() {
        // TODO: Currently non-functional
        JIPipeDesktopJIPipeMergeTablesDialogUI dialog = new JIPipeDesktopJIPipeMergeTablesDialogUI(this);
        dialog.pack();
        dialog.setSize(800, 600);
        dialog.setLocationRelativeTo(SwingUtilities.getWindowAncestor(this));
        dialog.setModal(true);
        dialog.setVisible(true);
        refreshTable();
    }

    private void createNewPlot() {
        JFreeChartPlotEditor plotBuilderUI = JFreeChartPlotEditor.openWindow(getDesktopWorkbench(), "Plot");
        plotBuilderUI.importData(tableModel, getDesktopWorkbench().getDocumentTabPane().findTabNameFor(this));
    }

    private void summarizeColumns() {
        JIPipeDesktopSummarizeTableColumnsDialogUI dialog = new JIPipeDesktopSummarizeTableColumnsDialogUI(tableModel);
        dialog.pack();
        dialog.setSize(800, 600);
        dialog.setLocationRelativeTo(SwingUtilities.getWindowAncestor(this));
        dialog.setModal(true);
        dialog.setVisible(true);
        if (dialog.getOutputTableModel() != null) {
            createUndoSnapshot();
            tableModel = dialog.getOutputTableModel();
            jxTable.setModel(tableModel);
            jxTable.packAll();
        }
    }

    private void undo() {
        if (!undoBuffer.isEmpty()) {
            tableModel = undoBuffer.pop();
            jxTable.setModel(tableModel);
            jxTable.packAll();
        }
    }

    private void selectEquivalent() {
        try (BusyCursor busyCursor = new BusyCursor(this)) {
            if (jxTable.getSelectedRowCount() > 0 && jxTable.getSelectedColumnCount() > 0) {
                isRebuildingSelection = true;
                List<Object[]> possibleValues = new ArrayList<>();
                int[] columns = jxTable.getSelectedColumns().clone();
                for (int i = 0; i < columns.length; ++i) {
                    columns[i] = jxTable.convertColumnIndexToModel(columns[i]);
                }

                // Query all possible values
                for (int viewRow : jxTable.getSelectedRows()) {
                    Object[] tuple = new Object[columns.length];
                    for (int i = 0; i < columns.length; ++i) {
                        tuple[i] = tableModel.getValueAt(jxTable.convertRowIndexToModel(viewRow), columns[i]);
                    }
                    possibleValues.add(tuple);
                }

                jxTable.clearSelection();

                // Select all rows that match one of the possible values
                jxTable.addColumnSelectionInterval(0, tableModel.getColumnCount() - 1);
                for (int row = 0; row < tableModel.getRowCount(); ++row) {
                    boolean success = false;
                    for (Object[] possibleValue : possibleValues) {
                        boolean valueSuccess = true;
                        for (int i = 0; i < columns.length; ++i) {
                            if (!Objects.equals(tableModel.getValueAt(row, columns[i]), possibleValue[i])) {
                                valueSuccess = false;
                                break;
                            }
                        }
                        if (valueSuccess) {
                            success = true;
                            break;
                        }
                    }
                    if (success) {
                        jxTable.addRowSelectionInterval(jxTable.convertRowIndexToView(row), jxTable.convertRowIndexToView(row));
                    }
                }

                isRebuildingSelection = false;
            }
        }
    }

    private void invertSelection() {
        try (BusyCursor busyCursor = new BusyCursor(this)) {
            int[] cols = jxTable.getSelectedColumns().clone();
            int[] rows = jxTable.getSelectedRows().clone();
            isRebuildingSelection = true;
            jxTable.clearSelection();
            for (int column : cols) {
                jxTable.addColumnSelectionInterval(column, column);
            }
            for (int row = 0; row < jxTable.getRowCount(); ++row) {
                if (!Ints.contains(rows, row))
                    jxTable.addRowSelectionInterval(row, row);
            }
            isRebuildingSelection = false;
        }
    }

    private void selectWholeColumn() {
        jxTable.addRowSelectionInterval(0, tableModel.getRowCount() - 1);
    }

    private void selectWholeRow() {
        jxTable.addColumnSelectionInterval(0, tableModel.getColumnCount() - 1);
    }

    private void cloneTableToNewWindow() {
        openWindow(getDesktopWorkbench(), new ResultsTableData(tableModel), "Cloned table");
    }

    private void updateConvertMenu(JButton convertSelectedCellsButton, JPopupMenu convertSelectedCellsMenu) {
        if (isRebuildingSelection)
            return;
        convertSelectedCellsMenu.removeAll();
        for (JIPipeExpressionFunctionsServiceComponent.ColumnOperationEntry entry :
                JIPipe.getTableOperations().getTableColumnOperationsOfType(ConvertingColumnOperation.class)
                        .values().stream().sorted(Comparator.comparing(JIPipeExpressionFunctionsServiceComponent.ColumnOperationEntry::getName)).collect(Collectors.toList())) {
            JMenuItem item = new JMenuItem(entry.getName(), JIPipe.RESOURCES.getIcon16("actions/configure.png"));
            item.setToolTipText(entry.getDescription());
            item.addActionListener(e -> {
                createUndoSnapshot();
                tableModel.applyOperation(getSelectedCells(), (ConvertingColumnOperation) entry.getOperation());
            });
            convertSelectedCellsMenu.add(item);
        }
        convertSelectedCellsButton.setEnabled(convertSelectedCellsMenu.getComponentCount() > 0);
    }

    /**
     * Gets the selected cells
     *
     * @return the cell indices
     */
    private List<ResultsTableData.Index> getSelectedCells() {
        List<ResultsTableData.Index> result = new ArrayList<>();
        if (jxTable.getSelectedRows() != null && jxTable.getSelectedColumns() != null) {
            for (int row : jxTable.getSelectedRows()) {
                for (int column : jxTable.getSelectedColumns()) {
                    result.add(new ResultsTableData.Index(row, column));
                }
            }
        }
        return result;
    }

    /**
     * Auto-sizes all columns
     */
    public void autoSizeColumns() {
        jxTable.packAll();
    }

    private void addColumn(boolean stringColumn) {
        // The former wrapper pre-uniquified the initial value; preserved here
        Optional<String> name = JIPipeDesktopDialogs.inputUniqueText(this, "Input",
                "Please enter the name of the new column",
                StringUtils.makeUniqueString("Column", " ", tableModel::containsColumn),
                tableModel::containsColumn, null);
        if (name.isPresent()) {
            createUndoSnapshot();
            if (tableModel.getRowCount() == 0)
                tableModel.addRow();
            tableModel.addColumn(name.get(), stringColumn);
            refreshTable();
        }
    }

    private void copyColumn() {
        int sourceColumn = jxTable.getSelectedColumn();

        if (sourceColumn == -1)
            return;

        sourceColumn = jxTable.convertColumnIndexToModel(sourceColumn);
        String sourceColumnName = tableModel.getColumnName(sourceColumn);

        // The former wrapper pre-uniquified the initial value; preserved here
        Optional<String> newName = JIPipeDesktopDialogs.inputUniqueText(this, "Input", "Set the name of the new column:",
                StringUtils.makeUniqueString(sourceColumnName, " ", tableModel::containsColumn),
                tableModel::containsColumn, null);
        if (newName.isPresent() && !tableModel.containsColumn(newName.get())) {
            createUndoSnapshot();
            jxTable.setModel(new DefaultTableModel());
            tableModel.duplicateColumn(sourceColumn, newName.get());
            jxTable.setModel(tableModel);
            refreshTable();
        }
    }

    private void addNewCombinedColumn() {
        if (jxTable.getSelectedColumns() != null && jxTable.getSelectedColumns().length > 0) {
            int[] sourceColumns = jxTable.getSelectedColumns();
            for (int i = 0; i < sourceColumns.length; ++i) {
                sourceColumns[i] = jxTable.convertColumnIndexToModel(sourceColumns[i]);
            }

            StringBuilder generatedName = new StringBuilder();
            for (int i = 0; i < sourceColumns.length; ++i) {
                if (i > 0)
                    generatedName.append(", ");
                generatedName.append(tableModel.getColumnName(sourceColumns[i]));
            }

            // The former wrapper pre-uniquified the initial value; preserved here
            Optional<String> newName = JIPipeDesktopDialogs.inputUniqueText(this, "Input", "Set the name of the new column:",
                    StringUtils.makeUniqueString(generatedName.toString(), " ", tableModel::containsColumn),
                    tableModel::containsColumn, null);
            if (newName.isPresent() && !tableModel.containsColumn(newName.get())) {
                try (BusyCursor busyCursor = new BusyCursor(this)) {
                    createUndoSnapshot();
                    tableModel.mergeColumns(Ints.asList(sourceColumns), newName.get(), ", ", "=");
                    refreshTable();
                }
            }
        }
    }

    private void renameColumn() {
        if (jxTable.getSelectedColumn() != -1) {
            createUndoSnapshot();
            String oldName = tableModel.getColumnName(jxTable.convertColumnIndexToModel(jxTable.getSelectedColumn()));
            // The former wrapper pre-uniquified the initial value; preserved here
            Optional<String> name = JIPipeDesktopDialogs.inputUniqueText(this, "Input", "Please input a new name",
                    StringUtils.makeUniqueString(oldName, " ", tableModel::containsColumn),
                    tableModel::containsColumn, null);
            if (name.isPresent() && !Objects.equals(name.get(), oldName)) {
                jxTable.setModel(new DefaultTableModel());
                tableModel.renameColumn(oldName, name.get());
                jxTable.setModel(tableModel);
                jxTable.packAll();
            }
        }
    }

    private void refreshTable() {
        jxTable.setModel(new DefaultTableModel());
        jxTable.setModel(tableModel);
        jxTable.packAll();
    }

    private void addRow() {
        tableModel.addRow();
        refreshTable();
    }

    private void removeSelectedColumns() {
        try (BusyCursor busyCursor = new BusyCursor(this)) {
            if (jxTable.getSelectedColumns() != null) {
                createUndoSnapshot();
                Set<String> removedColumns = new HashSet<>();
                for (int viewIndex : jxTable.getSelectedColumns()) {
                    int modelIndex = jxTable.convertColumnIndexToModel(viewIndex);
                    removedColumns.add(tableModel.getColumnName(modelIndex));
                }
                jxTable.setModel(new DefaultTableModel());
                tableModel.removeColumns(removedColumns);
                jxTable.setModel(tableModel);
                jxTable.packAll();
            }
        }
    }

    private void removeSelectedRows() {
        try (BusyCursor busyCursor = new BusyCursor(this)) {
            if (jxTable.getSelectedRows() != null) {
                createUndoSnapshot();
                List<Integer> rows = new ArrayList<>();
                for (int i = 0; i < jxTable.getSelectedRows().length; ++i) {
                    rows.add(jxTable.convertRowIndexToModel(jxTable.getSelectedRows()[i]));
                }
                tableModel.removeRows(rows);
                refreshTable();
                jxTable.packAll();
            }
        }
    }

    /**
     * Creates a new 'Undo' point
     */
    public void createUndoSnapshot() {
        if (undoBuffer.size() >= MAX_UNDO)
            undoBuffer.remove(0);

        undoBuffer.push(new ResultsTableData(tableModel));
    }

    private void exportTableToFile() {
        Path selectedPath = JIPipeDesktop.saveFile(this, getDesktopWorkbench(), JIPipeFileChooserApplicationSettings.LastDirectoryKey.Projects, "Export table", HTMLText.EMPTY, PathUtils.EXTENSION_FILTER_CSV, PathUtils.EXTENSION_FILTER_XLSX);
        if (selectedPath != null) {
            if (PathUtils.EXTENSION_FILTER_XLSX.accept(selectedPath.toFile())) {
                tableModel.saveAsXLSX(selectedPath);
            } else {
                tableModel.saveAsCSV(selectedPath);
            }
        }
    }

    public ResultsTableData getTableModel() {
        return tableModel;
    }

    public void setTableModel(ResultsTableData tableModel) {
        this.tableModel = tableModel;
        jxTable.setModel(new ResultsTableData());
        jxTable.setModel(tableModel);
        SwingUtilities.invokeLater(this::autoSizeColumns);
    }

    public JPanel getContentPanel() {
        return contentPanel;
    }

    /**
     * @return the editor's toolbar (the row that replaced the ribbon)
     */
    public JIPipeDesktopToolBar getToolBar() {
        return toolBar;
    }

    /**
     * Renders a table cell
     */
    private static class Renderer extends JLabel implements TableCellRenderer {

        private final JIPipeDesktopTableEditor tableEditor;

        /**
         * Creates a new renderer
         *
         * @param tableEditor the parent component
         */
        public Renderer(JIPipeDesktopTableEditor tableEditor) {
            this.tableEditor = tableEditor;
            setOpaque(true);
            setBorder(BorderFactory.createEmptyBorder(4, 4, 4, 4));
            setFont(new Font(Font.DIALOG, Font.PLAIN, ThemeUtils.getCurrentStyle().getFontSizeNormal()));
        }

        @Override
        public Component getTableCellRendererComponent(JTable table, Object value, boolean isSelected, boolean hasFocus, int row, int column) {

            if (!tableEditor.tableModel.isNumericColumn(column)) {
                setText("<html><i><span style=\"color:gray;\">\"</span>" + HtmlEscapers.htmlEscaper().escape(StringUtils.nullToEmpty(value)) + "<span style=\"color:gray;\">\"</span></i></html>");
            } else {
                setText(String.valueOf(value));
            }

            if (isSelected) {
                setBackground(UIManager.getColor("List.selectionBackground"));
            } else {
                setBackground(UIManager.getColor("List.background"));
            }

            return this;
        }
    }

    public static class NumberEditor extends DefaultCellEditor {

        private Object value;

        public NumberEditor() {
            super(new JTextField());
        }

        @Override
        public Object getCellEditorValue() {
            return value;
        }

        @Override
        public boolean stopCellEditing() {
            JTextField textField = (JTextField) getComponent();
            boolean success = true;

            try {
                String editingValue = StringUtils.nullToEmpty(super.getCellEditorValue());
                editingValue = editingValue.replace(',', '.').replace(" ", "");
                if (NumberUtils.isCreatable(editingValue)) {
                    value = NumberUtils.createDouble(editingValue);
                } else if (StringUtils.isNullOrEmpty(editingValue)) {
                    value = 0d;
                } else if (editingValue.toLowerCase(Locale.ROOT).startsWith("-inf")) {
                    value = Double.NEGATIVE_INFINITY;
                } else if (editingValue.toLowerCase(Locale.ROOT).startsWith("inf")) {
                    value = Double.POSITIVE_INFINITY;
                } else if (editingValue.equalsIgnoreCase("na") || editingValue.equalsIgnoreCase("nan")) {
                    value = Double.NaN;
                } else {
                    success = false;
                }
            } catch (NumberFormatException exception) {
                success = false;
            }

            if (success) {
                textField.setBorder(UIManager.getBorder("TextField.border"));
                return super.stopCellEditing();
            } else {
                textField.setBorder(new LineBorder(Color.red));
                return false;
            }
        }
    }
}
