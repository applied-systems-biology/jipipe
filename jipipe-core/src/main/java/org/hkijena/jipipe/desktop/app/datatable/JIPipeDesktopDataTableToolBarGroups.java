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
import org.hkijena.jipipe.api.data.JIPipeDataTable;
import org.hkijena.jipipe.desktop.commons.components.project.JIPipeDesktopDataPreviewControlUI;
import org.hkijena.jipipe.desktop.commons.components.toolbar.JIPipeDesktopToolBar;
import org.hkijena.jipipe.desktop.commons.components.toolbar.JIPipeDesktopToolBarAction;
import org.hkijena.jipipe.plugins.settings.application.JIPipeGeneralDataApplicationSettings;
import org.hkijena.jipipe.utils.UIUtils;

import javax.swing.*;
import java.awt.Component;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

import static org.hkijena.jipipe.desktop.commons.components.toolbar.JIPipeDesktopToolBarSolver.Tier;

/**
 * Shared builders for the data table toolbar groups (work item #1400). The data table UIs build
 * their Table and Export content through this class so the adaptive toolbar and the legacy ribbon
 * render the same actions: the runnables and the previews handling live here, the callers hand in
 * their action targets and export menu items.
 */
public class JIPipeDesktopDataTableToolBarGroups {

    private JIPipeDesktopDataTableToolBarGroups() {

    }

    /**
     * Builds the {@code table} group (tier {@link Tier#TERTIARY}): Open as tab, Filter,
     * Fit columns, Compact columns, the Previews toggle, and the Size control row.
     *
     * @param toolBar            the toolbar that receives the group
     * @param tableSupplier      the displayed data table (source for the group's actions)
     * @param openAsTab          opens the current table in a new tab
     * @param openFilteredTable  opens the current filtered table in a new tab
     * @param fitColumns         fits the table columns to their contents
     * @param compactColumns     auto-sizes the columns to the default size
     * @param togglePreviews     runs after the previews setting was toggled (e.g. reload the table)
     */
    public static void installToolBarGroups(JIPipeDesktopToolBar toolBar, Supplier<JIPipeDataTable> tableSupplier,
                                            Runnable openAsTab, Runnable openFilteredTable, Runnable fitColumns,
                                            Runnable compactColumns, Runnable togglePreviews) {
        JIPipeDesktopToolBar.Group table = toolBar.getOrCreateGroup("table", "Table", Tier.TERTIARY);
        table.addAction(JIPipeDesktopToolBarAction.button("Open as tab",
                "Opens the current table in a new tab",
                JIPipe.RESOURCES.getIcon16("actions/open-in-new-window.png"), openAsTab));
        table.addAction(JIPipeDesktopToolBarAction.button("Filter",
                "Opens the current filtered table in a new tab",
                JIPipe.RESOURCES.getIcon16("actions/view-filter.png"), openFilteredTable));
        table.addAction(JIPipeDesktopToolBarAction.button("Fit columns",
                "Fits the table columns to their contents",
                JIPipe.RESOURCES.getIcon16("actions/zoom-fit-width.png"), fitColumns));
        table.addAction(JIPipeDesktopToolBarAction.button("Compact columns",
                "Auto-size columns to the default size",
                JIPipe.RESOURCES.getIcon16("actions/zoom-fit-width.png"), compactColumns));
        table.addAction(JIPipeDesktopToolBarAction.toggle("Enable previews",
                "Allows to toggle previews on and off",
                JIPipe.RESOURCES.getIcon16("actions/zoom.png"),
                isGenerateCachePreviews(),
                toggle -> setGenerateCachePreviews(toggle.isSelected(), togglePreviews)));
        table.add(new JIPipeDesktopToolBar.Item(createSizeControl()));
    }

    /**
     * Builds the {@code export} group (tier {@link Tier#SECONDARY}): one menu button whose items
     * come from the given supplier (the Export bands' actions as menu items). Null entries are
     * rendered as separators by this method itself, so callers hand in their items verbatim.
     * <p>
     * Callers must re-call this method on every toolbar rebuild: the menu items bind to the
     * displayed table at call time.
     *
     * @param toolBar     the toolbar that receives the group
     * @param exportItems the export actions as menu items (null entries become separators)
     * @return the export menu action
     */
    public static JIPipeDesktopToolBarAction buildExportMenu(JIPipeDesktopToolBar toolBar, Supplier<List<JMenuItem>> exportItems) {
        JIPipeDesktopToolBar.Group export = toolBar.getOrCreateGroup("export", "Export", Tier.SECONDARY);
        List<Component> items = new ArrayList<>();
        for (JMenuItem item : exportItems.get()) {
            items.add(item != null ? item : new JPopupMenu.Separator());
        }
        JIPipeDesktopToolBarAction action = JIPipeDesktopToolBarAction.menuButton("Export",
                "Exports the data",
                JIPipe.RESOURCES.getIcon16("actions/document-export.png"),
                items.toArray(new Component[0]));
        export.addAction(action);
        return action;
    }

    /**
     * Returns whether cache previews are currently generated (shared by the toolbar toggle and
     * the legacy ribbon toggle).
     *
     * @return the previews setting
     */
    public static boolean isGenerateCachePreviews() {
        return JIPipeGeneralDataApplicationSettings.getInstance().isGenerateCachePreviews();
    }

    /**
     * Applies the previews toggle: writes the setting, then runs the follow-up action. Shared by
     * the toolbar toggle and the legacy ribbon toggle.
     *
     * @param selected    the new toggle state
     * @param afterChange runs after the setting was written
     */
    public static void setGenerateCachePreviews(boolean selected, Runnable afterChange) {
        JIPipeGeneralDataApplicationSettings.getInstance().setGenerateCachePreviews(selected);
        afterChange.run();
    }

    /**
     * Returns the Size control row: the label in front of the preview size control. Shared by the
     * toolbar group and the legacy ribbon band.
     *
     * @return the component
     */
    public static Component createSizeControl() {
        return UIUtils.boxHorizontal(new JLabel("Size"), new JIPipeDesktopDataPreviewControlUI());
    }
}
