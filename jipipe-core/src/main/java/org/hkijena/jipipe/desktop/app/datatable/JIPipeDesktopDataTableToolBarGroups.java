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
import org.hkijena.jipipe.desktop.commons.components.project.JIPipeDesktopDataPreviewControlUI;
import org.hkijena.jipipe.desktop.commons.components.toolbar.JIPipeDesktopToolBar;
import org.hkijena.jipipe.desktop.commons.components.toolbar.JIPipeDesktopToolBarAction;
import org.hkijena.jipipe.plugins.settings.application.JIPipeGeneralDataApplicationSettings;
import org.hkijena.jipipe.utils.UIUtils;

import javax.swing.*;
import java.awt.BorderLayout;
import java.awt.Component;
import java.util.List;
import java.util.Objects;
import java.util.function.Supplier;

import static org.hkijena.jipipe.desktop.commons.components.toolbar.JIPipeDesktopToolBarSolver.Tier;

/**
 * Shared builders for the data table toolbar groups and the data table bottom toolbar
 * (work item #1400). The data table UIs build their Table and Export content and their
 * bottom toolbar through this class: the runnables and the previews handling live here,
 * the callers hand in their action targets, export menu items, and info labels.
 */
public class JIPipeDesktopDataTableToolBarGroups {

    private JIPipeDesktopDataTableToolBarGroups() {

    }

    /**
     * Builds the {@code table} group (tier {@link Tier#TERTIARY}): Open as tab, Filter,
     * Fit columns, and Compact columns. The preview state controls (the Enable previews
     * toggle and the Size control) are not part of the row: they live in the bottom toolbar
     * of the extended data table UIs ({@link #createBottomToolBar}).
     *
     * @param toolBar           the toolbar that receives the group
     * @param openAsTab         opens the current table in a new tab
     * @param openFilteredTable opens the current filtered table in a new tab
     * @param fitColumns        fits the table columns to their contents
     * @param compactColumns    auto-sizes the columns to the default size
     */
    public static void installToolBarGroups(JIPipeDesktopToolBar toolBar,
                                            Runnable openAsTab, Runnable openFilteredTable, Runnable fitColumns,
                                            Runnable compactColumns) {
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
                JIPipe.RESOURCES.getIcon16("actions/view-compact.png"), compactColumns));
    }

    /**
     * Builds the {@code table} group (tier {@link Tier#TERTIARY}) of the result-analysis table
     * UIs: Fit columns, Compact columns, the Enable previews toggle, and the preview size
     * control, all in one row (these UIs host the selected-row form in their SOUTH area, so
     * they have no bottom toolbar; the preview state controls stay in the row). The toggle
     * reads and writes the generate-result-previews setting and runs the follow-up action;
     * the size control edits the shared preview-size setting, the same as the extended data
     * table UIs. The Data and Export groups are family-specific and are built by the callers.
     *
     * <p>
     * This method is idempotent across a re-call on the same toolbar: when the group already
     * holds exactly these four actions in order, nothing is added again, so a repeated build
     * (e.g. a toolbar rebuild that re-runs the caller without clearing it) does not duplicate
     * the actions. The installed actions keep the runnables of the first call: a re-call with
     * different runnables does not rebind them (the opposite of {@link #buildExportMenu}, whose
     * Javadoc carries the explicit re-call note because it does append the re-called items).
     * The guard recognizes an already-populated toolbar by the tooltips it installs, so those
     * tooltip texts must stay stable for the idempotency to keep working.
     *
     * @param toolBar           the toolbar that receives the group
     * @param fitColumns        fits the table columns to their contents
     * @param compactColumns    auto-sizes the columns to the default size
     * @param afterPreviewToggle runs after the previews setting was toggled (e.g. reload the table)
     */
    public static void installResultTableGroups(JIPipeDesktopToolBar toolBar,
                                                Runnable fitColumns, Runnable compactColumns,
                                                Runnable afterPreviewToggle) {
        JIPipeDesktopToolBar.Group table = toolBar.getOrCreateGroup("table", "Table", Tier.TERTIARY);
        if (hasResultTableActions(table)) {
            // The group was already built for this toolbar; a repeated build must not
            // duplicate the actions
            return;
        }
        table.addAction(JIPipeDesktopToolBarAction.button("Fit columns",
                "Fits the table columns to their contents",
                JIPipe.RESOURCES.getIcon16("actions/zoom-fit-width.png"), fitColumns));
        table.addAction(JIPipeDesktopToolBarAction.button("Compact columns",
                "Auto-size columns to the default size",
                JIPipe.RESOURCES.getIcon16("actions/view-compact.png"), compactColumns));
        table.addAction(JIPipeDesktopToolBarAction.toggle("Enable previews",
                "Allows to toggle previews on and off",
                JIPipe.RESOURCES.getIcon16("actions/zoom.png"),
                JIPipeGeneralDataApplicationSettings.getInstance().isGenerateResultPreviews(),
                toggle -> {
                    JIPipeGeneralDataApplicationSettings.getInstance().setGenerateResultPreviews(toggle.isSelected());
                    afterPreviewToggle.run();
                }));
        table.addAction(JIPipeDesktopToolBarAction.zoomControl(new JIPipeDesktopDataPreviewControlUI()));
    }

    /**
     * Returns whether the group already holds exactly the result-analysis table actions in
     * order (the idempotency marker of {@link #installResultTableGroups}): four actions whose
     * components are the Fit columns and Compact columns buttons, the Enable previews toggle,
     * and the preview size control, recognized by their tooltip and component type.
     *
     * @param table the table group
     * @return true when the group is already built
     */
    private static boolean hasResultTableActions(JIPipeDesktopToolBar.Group table) {
        List<JIPipeDesktopToolBar.Item> items = table.getItems();
        if (items.size() != 4) {
            return false;
        }
        Component fit = items.get(0).getFirstComponent();
        Component compact = items.get(1).getFirstComponent();
        Component previews = items.get(2).getFirstComponent();
        Component size = items.get(3).getFirstComponent();
        return "Fits the table columns to their contents".equals(tooltipOf(fit)) && fit instanceof JButton
                && "Auto-size columns to the default size".equals(tooltipOf(compact)) && compact instanceof JButton
                && "Allows to toggle previews on and off".equals(tooltipOf(previews)) && previews instanceof JToggleButton
                && "Preview size".equals(tooltipOf(size)) && size instanceof JIPipeDesktopDataPreviewControlUI;
    }

    /**
     * @param component the component (a Swing component, as the toolbar items here are)
     * @return its tooltip text, or null when it has none or is not a Swing component
     */
    private static String tooltipOf(Component component) {
        return component instanceof JComponent swingComponent ? swingComponent.getToolTipText() : null;
    }

    /**
     * Creates the bottom toolbar of the extended data table UIs: one row in the status bar
     * convention of the data viewer window (a plain row with the info label at the leading
     * edge and a flat control cluster at the trailing edge). The cluster holds the preview
     * state controls that moved here from the toolbar row: the Enable previews toggle and
     * the preview size control, with their exact previous behavior. The bottom toolbar is always
     * visible with the table: it is a status bar, not an adaptive row.
     *
     * @param infoLabel           the row count label: owned and updated by the caller
     * @param afterPreviewsChange runs after the previews setting was toggled (e.g. reload the table)
     * @return the bottom toolbar
     */
    public static JComponent createBottomToolBar(JLabel infoLabel, Runnable afterPreviewsChange) {
        infoLabel.setBorder(UIUtils.createEmptyBorder(4));

        JToolBar stateControlsBar = new JToolBar();
        stateControlsBar.setFloatable(false);
        stateControlsBar.setBorder(null);
        stateControlsBar.setOpaque(false);
        stateControlsBar.addSeparator();
        stateControlsBar.add(createPreviewStateControls(afterPreviewsChange));

        JPanel bottomToolBar = new JPanel(new BorderLayout());
        bottomToolBar.add(infoLabel, BorderLayout.WEST);
        bottomToolBar.add(stateControlsBar, BorderLayout.EAST);
        return bottomToolBar;
    }

    /**
     * Creates the preview state controls of the bottom toolbar: the Enable previews toggle
     * followed by the preview size control. Both keep their exact behavior from their time in
     * the toolbar row: the toggle reads and writes the generate-cache-previews setting and
     * runs the follow-up action, and the preview size control edits the preview-size setting.
     *
     * @param afterPreviewsChange runs after the previews setting was toggled (e.g. reload the table)
     * @return the controls as one component
     */
    public static Component createPreviewStateControls(Runnable afterPreviewsChange) {
        JIPipeDesktopToolBarAction previewsToggle = JIPipeDesktopToolBarAction.toggle("Enable previews",
                "Allows to toggle previews on and off",
                JIPipe.RESOURCES.getIcon16("actions/zoom.png"),
                isGenerateCachePreviews(),
                toggle -> setGenerateCachePreviews(toggle.isSelected(), afterPreviewsChange));
        return UIUtils.boxHorizontal(previewsToggle.getFirstComponent(), createSizeControl());
    }

    /**
     * Builds the {@code export} group (tier {@link Tier#SECONDARY}, order 2): exactly one menu
     * button whose popup contains the union of the items of all contributors. The group is
     * menu-only: it renders permanently as its collapsed menu button. The first caller on a
     * fresh toolbar creates the Export menu button; every later caller appends its items
     * to the same button's popup (after a separator), so hosts that merge contributors (the
     * data viewer window adds its data and data table items, then the data table UI adds its
     * table items) render one Export menu in contribution order.
     * <p>
     * Null entries mark band boundaries and are rendered as separators between the entries, so
     * callers hand in their items verbatim. An item whose label and tooltip match an entry that
     * is already in the popup is skipped instead of rendered twice.
     * <p>
     * Callers must re-call this method on every toolbar rebuild: the menu items bind to the
     * displayed table at call time.
     *
     * @param toolBar     the toolbar that receives the group
     * @param exportItems the export actions as menu items (null entries become separators)
     * @return the export menu action
     */
    public static JIPipeDesktopToolBarAction buildExportMenu(JIPipeDesktopToolBar toolBar, Supplier<List<JMenuItem>> exportItems) {
        JIPipeDesktopToolBar.Group export = toolBar.getOrCreateGroup("export", "Export", Tier.SECONDARY, 2);
        export.setMenuOnly(true);
        JIPipeDesktopToolBarAction action = findExportMenuAction(export);
        if (action == null) {
            action = JIPipeDesktopToolBarAction.menuButton("Export",
                    "Exports the data",
                    JIPipe.RESOURCES.getIcon16("actions/document-export.png"));
            export.addAction(action);
        }
        JPopupMenu menu = action.getPopupMenu();
        boolean addedItem = false;
        boolean pendingSeparator = false;
        for (JMenuItem item : exportItems.get()) {
            if (item == null) {
                // Band boundary: materialized in front of the next item that is actually
                // added, so a leading or trailing null does not leave a stray separator
                if (!endsWithSeparator(menu) && !pendingSeparator) {
                    pendingSeparator = true;
                }
            } else if (!containsMenuEntry(menu, item)) {
                // The first item of a later contributor is separated from the previous
                // contributor's items; items of the same contributor stay together
                if (pendingSeparator || (!addedItem && !endsWithSeparator(menu))) {
                    menu.addSeparator();
                }
                pendingSeparator = false;
                menu.add(item);
                addedItem = true;
            }
        }
        return action;
    }

    /**
     * Returns the Export menu button of the given group: the first action item that owns a
     * popup menu.
     *
     * @param export the export group
     * @return the action, or null when no contributor created the menu yet
     */
    private static JIPipeDesktopToolBarAction findExportMenuAction(JIPipeDesktopToolBar.Group export) {
        for (JIPipeDesktopToolBar.Item item : export.getItems()) {
            if (item instanceof JIPipeDesktopToolBarAction action && action.getPopupMenu() != null) {
                return action;
            }
        }
        return null;
    }

    /**
     * Returns whether the popup is empty or already ends with a separator, so the caller does
     * not stack two separators or open the menu with one.
     *
     * @param menu the popup
     * @return true when a separator must not be added at the end
     */
    private static boolean endsWithSeparator(JPopupMenu menu) {
        int count = menu.getComponentCount();
        return count == 0 || menu.getComponent(count - 1) instanceof JPopupMenu.Separator;
    }

    /**
     * Returns whether the popup already contains an entry with the same label and tooltip (the
     * user-visible identity of a menu entry): such an item is a duplicate and must not be
     * rendered twice.
     *
     * @param menu the popup
     * @param item the candidate item
     * @return true when an identical entry is present
     */
    private static boolean containsMenuEntry(JPopupMenu menu, JMenuItem item) {
        for (Component component : menu.getComponents()) {
            if (component instanceof JMenuItem existing
                    && Objects.equals(existing.getText(), item.getText())
                    && Objects.equals(existing.getToolTipText(), item.getToolTipText())) {
                return true;
            }
        }
        return false;
    }

    /**
     * Returns whether cache previews are currently generated (read by the bottom toolbar's
     * Enable previews toggle).
     *
     * @return the previews setting
     */
    public static boolean isGenerateCachePreviews() {
        return JIPipeGeneralDataApplicationSettings.getInstance().isGenerateCachePreviews();
    }

    /**
     * Applies the previews toggle: writes the setting, then runs the follow-up action. Shared
     * by the bottom toolbar's Enable previews toggle.
     *
     * @param selected    the new toggle state
     * @param afterChange runs after the setting was written
     */
    public static void setGenerateCachePreviews(boolean selected, Runnable afterChange) {
        JIPipeGeneralDataApplicationSettings.getInstance().setGenerateCachePreviews(selected);
        afterChange.run();
    }

    /**
     * Returns the preview size control. Part of the preview state controls of the bottom
     * toolbar ({@link #createPreviewStateControls}); the control's tooltip ("Preview size")
     * names it.
     *
     * @return the component
     */
    public static Component createSizeControl() {
        return new JIPipeDesktopDataPreviewControlUI();
    }
}
