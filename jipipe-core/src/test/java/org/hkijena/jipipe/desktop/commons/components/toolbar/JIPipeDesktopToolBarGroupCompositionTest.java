package org.hkijena.jipipe.desktop.commons.components.toolbar;

import org.hkijena.jipipe.desktop.app.datatable.JIPipeDesktopDataTableToolBarGroups;
import org.junit.jupiter.api.Test;

import javax.swing.JButton;
import javax.swing.JMenuItem;
import javax.swing.JPopupMenu;
import javax.swing.JToggleButton;
import java.awt.Component;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import static org.hkijena.jipipe.desktop.commons.components.toolbar.JIPipeDesktopToolBarSolver.Tier;
import static org.junit.jupiter.api.Assertions.*;

class JIPipeDesktopToolBarGroupCompositionTest {

    @Test
    void getOrCreateGroupIsIdempotentByStableId() {
        JIPipeDesktopToolBar toolBar = new JIPipeDesktopToolBar(JIPipeDesktopToolBar.Mode.INLINE);
        JIPipeDesktopToolBar.Group a = toolBar.getOrCreateGroup("cache", "Cache", Tier.PRIMARY);
        JIPipeDesktopToolBar.Group b = toolBar.getOrCreateGroup("cache", "Cache", Tier.PRIMARY);
        assertSame(a, b);
        assertEquals(1, toolBar.getGroups().size());
    }

    @Test
    void clearDropsGroupsAndIdsAreReusable() {
        JIPipeDesktopToolBar toolBar = new JIPipeDesktopToolBar(JIPipeDesktopToolBar.Mode.INLINE);
        toolBar.getOrCreateGroup("data", "Data", Tier.ANCHOR);
        toolBar.clear();
        assertTrue(toolBar.getGroups().isEmpty());
        assertNotSame(null, toolBar.getOrCreateGroup("data", "Data", Tier.ANCHOR));
    }

    @Test
    void groupsSortByTierThenOrder() {
        JIPipeDesktopToolBar toolBar = new JIPipeDesktopToolBar(JIPipeDesktopToolBar.Mode.INLINE);
        toolBar.getOrCreateGroup("tertiary", "T", Tier.TERTIARY, 0);
        toolBar.getOrCreateGroup("anchor", "A", Tier.ANCHOR, 0);
        toolBar.getOrCreateGroup("primary2", "P2", Tier.PRIMARY, 2);
        toolBar.getOrCreateGroup("primary1", "P1", Tier.PRIMARY, 1);
        List<String> ids = toolBar.getGroups().stream().map(JIPipeDesktopToolBar.Group::getId).toList();
        assertEquals(List.of("anchor", "primary1", "primary2", "tertiary"), ids);
    }

    @Test
    void invisibleGroupsAreNotLaidOut() {
        JIPipeDesktopToolBar toolBar = new JIPipeDesktopToolBar(JIPipeDesktopToolBar.Mode.INLINE);
        JIPipeDesktopToolBar.Group group = toolBar.getOrCreateGroup("export", "Export", Tier.PRIMARY);
        group.setVisible(false);
        assertEquals(List.of(), toolBar.getVisibleGroups());
    }

    // ==================================================================
    // Export menu composition (work item #1400, single-owner Export menu)
    // ==================================================================

    /**
     * A menu item as the contributors hand them in: label plus tooltip (the user-visible
     * identity that must not appear twice in the merged menu).
     */
    private static JMenuItem item(String label, String tooltip) {
        JMenuItem menuItem = new JMenuItem(label);
        menuItem.setToolTipText(tooltip);
        return menuItem;
    }

    /**
     * The labels of the popup's menu entries in order (separators skipped).
     */
    private static List<String> menuLabels(JPopupMenu menu) {
        List<String> labels = new ArrayList<>();
        for (var component : menu.getComponents()) {
            if (component instanceof JMenuItem menuItem) {
                labels.add(menuItem.getText());
            }
        }
        return labels;
    }

    @Test
    void exportMenuIsOneButtonHoldingTheUnionOfAllContributors() {
        JIPipeDesktopToolBar toolBar = new JIPipeDesktopToolBar(JIPipeDesktopToolBar.Mode.INLINE);

        // First contribution, in rebuildUI() order: the data viewer window adds its data band
        // and data table band items
        List<JMenuItem> windowItems = new ArrayList<>();
        windowItems.add(item("As files", "Exports the data as file(s) according to a custom-set name"));
        windowItems.add(item("Into directory", "Exports the data as file(s) into a directory using JIPipe's standard naming"));
        windowItems.add(null);
        windowItems.add(item("As *.zip", "Exports the data table into a *.zip file"));
        windowItems.add(item("Into directory", "Exports the data table as file(s) into a directory using JIPipe's standard naming"));
        JIPipeDesktopToolBarAction windowAction = JIPipeDesktopDataTableToolBarGroups.buildExportMenu(toolBar, () -> windowItems);

        // Second contribution on the same rebuild: the data table UI appends its items
        List<JMenuItem> uiItems = new ArrayList<>();
        uiItems.add(item("As files", "Exports all data as files named according to annotations"));
        uiItems.add(null);
        uiItems.add(item("To CSV/Excel", "Exports the text annotations as table"));
        uiItems.add(item("Open as table", "Opens the text annotations as table"));
        uiItems.add(null);
        uiItems.add(item("As ZIP", "Exports the whole table as ZIP file"));
        uiItems.add(item("As directory", "Exports the whole table as directory"));
        JIPipeDesktopToolBarAction uiAction = JIPipeDesktopDataTableToolBarGroups.buildExportMenu(toolBar, () -> uiItems);

        // Exactly one Export menu button, and the later contributor appended to it
        JIPipeDesktopToolBar.Group export = toolBar.getGroup("export");
        assertEquals(1, export.getItems().size());
        assertSame(windowAction, export.getItems().get(0));
        assertSame(windowAction, uiAction);
        assertEquals(Tier.SECONDARY, export.getTier());
        assertEquals(2, export.getOrder());

        // The popup holds the union in contribution order (9 entries) plus the band and
        // contributor separators (4), and no entry appears with the same label and tooltip twice
        JPopupMenu menu = windowAction.getPopupMenu();
        assertEquals(List.of("As files", "Into directory", "As *.zip", "Into directory", "As files",
                "To CSV/Excel", "Open as table", "As ZIP", "As directory"), menuLabels(menu));
        assertEquals(13, menu.getComponentCount());
        Set<String> identities = new LinkedHashSet<>();
        for (var component : menu.getComponents()) {
            if (component instanceof JMenuItem menuItem) {
                assertTrue(identities.add(menuItem.getText() + "|" + menuItem.getToolTipText()),
                        "duplicate entry: " + menuItem.getText());
            }
        }
    }

    @Test
    void exportMenuAppendDoesNotDuplicateEntries() {
        JIPipeDesktopToolBar toolBar = new JIPipeDesktopToolBar(JIPipeDesktopToolBar.Mode.INLINE);
        List<JMenuItem> items = new ArrayList<>();
        items.add(item("As files", "Exports all data as files named according to annotations"));
        items.add(null);
        items.add(item("As ZIP", "Exports the whole table as ZIP file"));
        JIPipeDesktopToolBarAction action = JIPipeDesktopDataTableToolBarGroups.buildExportMenu(toolBar, () -> items);

        // A repeated contribution (same items handed in again) must not grow the menu
        JIPipeDesktopDataTableToolBarGroups.buildExportMenu(toolBar, () -> items);
        assertEquals(List.of("As files", "As ZIP"), menuLabels(action.getPopupMenu()));
        assertEquals(3, action.getPopupMenu().getComponentCount());
    }

    @Test
    void exportMenuIsCreatedForASingleContributor() {
        JIPipeDesktopToolBar toolBar = new JIPipeDesktopToolBar(JIPipeDesktopToolBar.Mode.INLINE);
        List<JMenuItem> items = new ArrayList<>();
        items.add(item("As files", "Exports all data as files named according to annotations"));
        items.add(null);
        items.add(item("To CSV/Excel", "Exports the text annotations as table"));
        items.add(item("Open as table", "Opens the text annotations as table"));
        items.add(null);
        items.add(item("As ZIP", "Exports the whole table as ZIP file"));
        items.add(item("As directory", "Exports the whole table as directory"));
        JIPipeDesktopToolBarAction action = JIPipeDesktopDataTableToolBarGroups.buildExportMenu(toolBar, () -> items);

        // Standalone embedding: the only contributor creates the button and its band separators
        assertEquals(1, toolBar.getGroup("export").getItems().size());
        assertEquals(List.of("As files", "To CSV/Excel", "Open as table", "As ZIP", "As directory"),
                menuLabels(action.getPopupMenu()));
        assertEquals(7, action.getPopupMenu().getComponentCount());
    }

    // ==================================================================
    // Table group composition (work item #1400, bottom toolbar task: the
    // preview state controls moved into the bottom toolbars)
    // ==================================================================

    @Test
    void tableGroupHoldsOnlyTheFourRowActions() {
        JIPipeDesktopToolBar toolBar = new JIPipeDesktopToolBar(JIPipeDesktopToolBar.Mode.INLINE);
        JIPipeDesktopDataTableToolBarGroups.installToolBarGroups(toolBar, () -> {
        }, () -> {
        }, () -> {
        }, () -> {
        });

        JIPipeDesktopToolBar.Group table = toolBar.getGroup("table");
        assertEquals(Tier.TERTIARY, table.getTier());
        assertEquals(4, table.getItems().size());

        // The row holds exactly the four flat buttons: the preview state controls live in
        // the bottom toolbar and must not return to the row. The buttons render icon-only;
        // the label is carried as data on the wrapper.
        List<String> labels = new ArrayList<>();
        for (JIPipeDesktopToolBar.Item value : table.getItems()) {
            assertInstanceOf(JIPipeDesktopToolBarAction.class, value);
            JIPipeDesktopToolBarAction tableAction = (JIPipeDesktopToolBarAction) value;
            assertNull(tableAction.getPopupMenu());
            Component component = tableAction.getFirstComponent();
            assertInstanceOf(JButton.class, component);
            assertFalse(component instanceof JToggleButton, "the previews toggle belongs in the bottom toolbar");
            labels.add(tableAction.getLabel());
        }
        assertEquals(List.of("Open as tab", "Filter", "Fit columns", "Compact columns"), labels);
    }
}
