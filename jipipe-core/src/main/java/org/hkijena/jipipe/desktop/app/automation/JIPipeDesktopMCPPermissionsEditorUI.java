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

package org.hkijena.jipipe.desktop.app.automation;

import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.api.automation.AutomationOperation;
import org.hkijena.jipipe.api.automation.AutomationOperationCategory;
import org.hkijena.jipipe.api.automation.permissions.AutomationPermissionService;
import org.hkijena.jipipe.api.automation.permissions.AutomationPermissionState;
import org.hkijena.jipipe.desktop.api.JIPipeDesktopParameterEditorUI;
import org.hkijena.jipipe.plugins.automation.settings.MCPPermissionStates;

import javax.swing.*;
import javax.swing.table.DefaultTableCellRenderer;
import javax.swing.table.DefaultTableModel;
import javax.swing.table.TableColumn;
import java.awt.*;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The per-tool permission table of the MCP settings sheet: one row per operation id from
 * the automation operation registry, a dropdown (Default, Allow, Ask, Deny, Hide) per row.
 * <p>
 * An edit writes a copy of the states through the parameter access (so the parameter
 * change events and the settings bridge fire) and applies it to the live permission
 * service immediately. "Default" clears the stored state: the category default applies
 * (read-only operations: Allow, others: Ask). The Default entries are displayed with
 * their resolved category default ("Default (Allow)" / "Default (Ask)"); the stored
 * value stays the cleared-state sentinel. The bulk buttons ("Allow all", "Ask all",
 * "Reset") write every operation row through the same path in one step.
 */
public class JIPipeDesktopMCPPermissionsEditorUI extends JIPipeDesktopParameterEditorUI<MCPPermissionStates> {

    private static final String DEFAULT_LABEL = "Default";
    private static final String DEFAULT_ALLOW_LABEL = "Default (Allow)";
    private static final String DEFAULT_ASK_LABEL = "Default (Ask)";

    private final DefaultTableModel model = new DefaultTableModel(new Object[]{"Operation", "Permission"}, 0) {
        @Override
        public boolean isCellEditable(int row, int column) {
            return column == 1 && !isSectionRow(row);
        }
    };
    /**
     * Guards the change listener against the editor's own rebuilds.
     */
    private boolean reloading;
    /**
     * The rows that carry a category heading (the permission sets): their
     * cells are not editable and not written back.
     */
    private final Set<Integer> sectionRows = new HashSet<>();

    private boolean isSectionRow(int row) {
        return sectionRows.contains(row);
    }

    public JIPipeDesktopMCPPermissionsEditorUI(InitializationParameters initializationParameters) {
        super(MCPPermissionStates.class, initializationParameters);
        initialize();
        reload();
    }

    private void initialize() {
        setLayout(new BorderLayout(8, 8));

        JTable table = new JTable(model);
        // The established data-table row height of the codebase (all data table UIs
        // use it as their non-preview default, same as the keyboard shortcuts
        // section); the Swing default is too dense for the dropdown column.
        table.setRowHeight(25);
        TableColumn permissionColumn = table.getColumnModel().getColumn(1);
        permissionColumn.setCellRenderer(new PermissionStateCellRenderer());
        JComboBox<String> stateBox = new JComboBox<>(new String[]{DEFAULT_LABEL,
                AutomationPermissionState.Allow.name(), AutomationPermissionState.Ask.name(),
                AutomationPermissionState.Deny.name(), AutomationPermissionState.Hide.name()});
        PermissionStateCellEditor editor = new PermissionStateCellEditor(stateBox);
        stateBox.setRenderer(new PermissionStateComboRenderer(editor));
        permissionColumn.setCellEditor(editor);
        model.addTableModelListener(e -> apply());

        JPanel bulkButtons = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
        JButton allowAll = new JButton("Allow all");
        allowAll.addActionListener(e -> applyBulk(AutomationPermissionState.Allow));
        bulkButtons.add(allowAll);
        JButton askAll = new JButton("Ask all");
        askAll.addActionListener(e -> applyBulk(AutomationPermissionState.Ask));
        bulkButtons.add(askAll);
        JButton reset = new JButton("Reset");
        reset.addActionListener(e -> applyBulk(null));
        bulkButtons.add(reset);
        add(bulkButtons, BorderLayout.NORTH);

        JScrollPane scrollPane = new JScrollPane(table);
        add(scrollPane, BorderLayout.CENTER);

        JLabel hint = new JLabel("Operations without a selection use their category default "
                + "(read-only operations: Allow, others: Ask).");
        hint.setBorder(BorderFactory.createEmptyBorder(4, 0, 0, 0));
        add(hint, BorderLayout.SOUTH);
    }

    @Override
    public boolean isUIInline() {
        return false;
    }

    @Override
    public void reload() {
        reloading = true;
        try {
            MCPPermissionStates states = getParameter();
            // The operations are grouped by their functional category (the
            // permission sets): a user can deny or ask on one set - for example
            // the cache operations, whose clearing may discard expensive
            // computations - without scanning the flat list
            Map<AutomationOperationCategory, List<String>> byCategory = new EnumMap<>(AutomationOperationCategory.class);
            for (String id : JIPipe.getAutomation().getOperationRegistry().getIds()) {
                AutomationOperation operation = JIPipe.getAutomation().getOperationRegistry().get(id);
                AutomationOperationCategory category = operation != null ? operation.getCategory() : null;
                byCategory.computeIfAbsent(category, key -> new ArrayList<>()).add(id);
            }
            model.setRowCount(0);
            sectionRows.clear();
            for (AutomationOperationCategory category : AutomationOperationCategory.values()) {
                List<String> ids = byCategory.getOrDefault(category, Collections.emptyList());
                if (ids.isEmpty()) {
                    continue;
                }
                sectionRows.add(model.getRowCount());
                model.addRow(new Object[]{category.name(), ""});
                Collections.sort(ids);
                for (String id : ids) {
                    String stored = states.get(id);
                    model.addRow(new Object[]{id, stored != null ? stored : DEFAULT_LABEL});
                }
            }
            // Operations without a registered category (plugins of an older build)
            List<String> uncategorized = byCategory.getOrDefault(null, Collections.emptyList());
            if (!uncategorized.isEmpty()) {
                sectionRows.add(model.getRowCount());
                model.addRow(new Object[]{"Other", ""});
                Collections.sort(uncategorized);
                for (String id : uncategorized) {
                    String stored = states.get(id);
                    model.addRow(new Object[]{id, stored != null ? stored : DEFAULT_LABEL});
                }
            }
        } finally {
            reloading = false;
        }
    }

    /**
     * Writes one state into every operation row (the bulk actions): the model
     * update is silenced by the reloading guard, and the whole table is then
     * written through the single {@link #apply()} path (the parameter access
     * copy and the live permission service update). A null state is the
     * cleared-state sentinel: every operation returns to its category default.
     */
    private void applyBulk(AutomationPermissionState state) {
        reloading = true;
        try {
            String value = state == null ? DEFAULT_LABEL : state.name();
            for (int row = 0; row < model.getRowCount(); row++) {
                if (!isSectionRow(row)) {
                    model.setValueAt(value, row, 1);
                }
            }
        } finally {
            reloading = false;
        }
        apply();
    }

    /**
     * Writes the table content through the parameter access and applies it to the live
     * permission service.
     */
    private void apply() {
        if (reloading) {
            return;
        }
        MCPPermissionStates updated = new MCPPermissionStates(getParameter());
        AutomationPermissionService service = JIPipe.getAutomation().getPermissionService();
        for (int row = 0; row < model.getRowCount(); row++) {
            if (isSectionRow(row)) {
                continue;
            }
            String operationId = String.valueOf(model.getValueAt(row, 0));
            String value = String.valueOf(model.getValueAt(row, 1));
            if (DEFAULT_LABEL.equals(value)) {
                updated.set(operationId, null);
                service.setUserState(operationId, null);
            } else {
                updated.set(operationId, value);
                try {
                    service.setUserState(operationId, AutomationPermissionState.valueOf(value));
                } catch (IllegalArgumentException ignored) {
                    // Unknown label: keep the persisted map untouched for this row.
                }
            }
        }
        setParameter(updated, true);
    }

    /**
     * Returns the displayed label of a stored cell value: the Default entry is decorated
     * with the category default of the operation ("Default (Allow)" for read-only
     * operations, "Default (Ask)" otherwise). Operations that are no longer in the
     * registry keep the plain label. Only the display is decorated; the stored value
     * stays the plain cleared-state sentinel.
     */
    private static String displayLabel(String value, String operationId) {
        if (value == null || !DEFAULT_LABEL.equals(value)) {
            return value;
        }
        AutomationOperation operation = operationId != null
                ? JIPipe.getAutomation().getOperationRegistry().get(operationId) : null;
        if (operation == null) {
            return DEFAULT_LABEL;
        }
        return operation.isReadOnly() ? DEFAULT_ALLOW_LABEL : DEFAULT_ASK_LABEL;
    }

    /**
     * Displays the permission column: the Default entry is decorated with the category
     * default of the row's operation. The model keeps holding the plain stored values.
     */
    private static class PermissionStateCellRenderer extends DefaultTableCellRenderer {

        @Override
        public Component getTableCellRendererComponent(JTable table, Object value, boolean isSelected,
                                                       boolean hasFocus, int row, int column) {
            super.getTableCellRendererComponent(table, value, isSelected, hasFocus, row, column);
            Object id = table.getModel().getValueAt(row, 0);
            setText(displayLabel(value != null ? String.valueOf(value) : null,
                    id != null ? String.valueOf(id) : null));
            return this;
        }
    }

    /**
     * The dropdown editor of the permission column: resolves the edited row's operation
     * id so the combo renderer can decorate the Default entry. The combo items stay the
     * plain stored values, so the selected display text never leaks into the persisted
     * map (the table writes the selected item, which is always a plain item).
     */
    private static class PermissionStateCellEditor extends DefaultCellEditor {

        private String currentOperationId;

        private PermissionStateCellEditor(JComboBox<String> stateBox) {
            super(stateBox);
        }

        @Override
        public Component getTableCellEditorComponent(JTable table, Object value, boolean isSelected,
                                                     int row, int column) {
            Object id = table.getModel().getValueAt(row, 0);
            currentOperationId = id != null ? String.valueOf(id) : null;
            return super.getTableCellEditorComponent(table, value, isSelected, row, column);
        }
    }

    /**
     * Renders the combo items (popup and closed editor state): the Default entry is
     * decorated with the category default of the edited row's operation.
     */
    private static class PermissionStateComboRenderer extends DefaultListCellRenderer {

        private final PermissionStateCellEditor editor;

        private PermissionStateComboRenderer(PermissionStateCellEditor editor) {
            this.editor = editor;
        }

        @Override
        public Component getListCellRendererComponent(JList<?> list, Object value, int index,
                                                      boolean isSelected, boolean cellHasFocus) {
            JLabel label = (JLabel) super.getListCellRendererComponent(list, value, index, isSelected, cellHasFocus);
            label.setText(displayLabel(value != null ? String.valueOf(value) : null, editor.currentOperationId));
            return label;
        }
    }
}
