package org.hkijena.jipipe.desktop.commons.components.toolbar;

import org.junit.jupiter.api.Test;

import javax.swing.AbstractButton;
import javax.swing.DefaultComboBoxModel;
import javax.swing.Icon;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JMenu;
import javax.swing.JMenuItem;
import javax.swing.JLabel;
import javax.swing.JPopupMenu;
import javax.swing.JRadioButtonMenuItem;
import java.awt.Component;
import java.awt.Graphics;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.hkijena.jipipe.desktop.commons.components.toolbar.JIPipeDesktopToolBarSolver.Tier;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Tests the popup rendering of the adaptive toolbar: combo boxes must disassemble into
 * submenus of selectable rows (the live combo is never a popup child), while other component
 * items keep the as-is rendering.
 */
class JIPipeDesktopToolBarMenusTest {

    @Test
    void collapsedMenuDisassemblesComboIntoSelectableRows() {
        JComboBox<String> combo = new JComboBox<>(new String[] {"Slot A", "Slot B", "Slot C"});
        combo.setSelectedItem("Slot B");

        JIPipeDesktopToolBar toolBar = new JIPipeDesktopToolBar(JIPipeDesktopToolBar.Mode.INLINE);
        JIPipeDesktopToolBar.Group group = toolBar.getOrCreateGroup("cache", "Cache", Tier.PRIMARY);
        group.add(new JIPipeDesktopToolBar.Item(combo));

        JPopupMenu menu = new JPopupMenu();
        JIPipeDesktopToolBarMenus.fillCollapsedMenu(menu, group);

        // The live combo itself is never a child of the popup
        for (Component child : menu.getComponents()) {
            assertNotSame(combo, child);
        }

        // Exactly one submenu holding one selectable row per combo element
        assertEquals(1, menu.getComponentCount());
        Component only = menu.getComponent(0);
        assertInstanceOf(JMenu.class, only);
        JMenu subMenu = (JMenu) only;
        assertEquals(3, subMenu.getPopupMenu().getComponentCount());
        List<JRadioButtonMenuItem> rows = new ArrayList<>();
        for (Component child : subMenu.getPopupMenu().getComponents()) {
            assertInstanceOf(JRadioButtonMenuItem.class, child);
            rows.add((JRadioButtonMenuItem) child);
        }
        assertEquals(List.of("Slot A", "Slot B", "Slot C"), rows.stream().map(AbstractButton::getText).toList());

        // The row of the selected element is the selected row
        assertFalse(rows.get(0).isSelected());
        assertTrue(rows.get(1).isSelected());
        assertFalse(rows.get(2).isSelected());

        // Selecting a row applies the element to the live combo through setSelectedItem
        // (which fires the combo's action listeners)
        AtomicInteger selections = new AtomicInteger();
        combo.addActionListener(e -> selections.incrementAndGet());
        rows.get(2).doClick();
        assertEquals("Slot C", combo.getSelectedItem());
        assertEquals(1, selections.get());
    }

    @Test
    void collapsedMenuRowsMirrorTheComboRenderer() {
        Icon rendererIcon = new Icon() {
            @Override
            public void paintIcon(Component c, Graphics g, int x, int y) {
            }

            @Override
            public int getIconWidth() {
                return 8;
            }

            @Override
            public int getIconHeight() {
                return 8;
            }
        };
        JComboBox<String> combo = new JComboBox<>(new String[] {null, "Slot A", "Slot B"});
        combo.setSelectedItem("Slot A");
        combo.setRenderer((list, value, index, isSelected, cellHasFocus) -> {
            JLabel label = new JLabel(value == null ? "All outputs" : "Row " + value);
            label.setIcon(rendererIcon);
            return label;
        });

        JIPipeDesktopToolBar toolBar = new JIPipeDesktopToolBar(JIPipeDesktopToolBar.Mode.INLINE);
        JIPipeDesktopToolBar.Group group = toolBar.getOrCreateGroup("cache", "Cache", Tier.PRIMARY);
        group.add(new JIPipeDesktopToolBar.Item(combo));

        JPopupMenu menu = new JPopupMenu();
        JIPipeDesktopToolBarMenus.fillCollapsedMenu(menu, group);

        JMenu subMenu = (JMenu) menu.getComponent(0);
        List<JRadioButtonMenuItem> rows = rowsOf(subMenu);

        // The rows show the renderer's text (what the expanded combo shows), not the
        // elements' toString()
        assertEquals(List.of("All outputs", "Row Slot A", "Row Slot B"),
                rows.stream().map(AbstractButton::getText).toList());

        // The rows carry the renderer's icon
        for (JRadioButtonMenuItem row : rows) {
            assertSame(rendererIcon, row.getIcon());
        }

        // The row of the selected element is the selected row, and selecting a row applies
        // the element to the live combo
        assertTrue(rows.get(1).isSelected());
        assertFalse(rows.get(0).isSelected());
        assertFalse(rows.get(2).isSelected());
        rows.get(2).doClick();
        assertEquals("Slot B", combo.getSelectedItem());
    }

    @Test
    void drawerDisassemblesComboIntoSelectableRows() {
        JComboBox<String> combo = new JComboBox<>();
        DefaultComboBoxModel<String> model = new DefaultComboBoxModel<>();
        model.addElement(null);
        model.addElement("Slot A");
        model.addElement("Slot B");
        combo.setModel(model);
        combo.setSelectedItem("Slot A");

        JIPipeDesktopToolBar toolBar = new JIPipeDesktopToolBar(JIPipeDesktopToolBar.Mode.INLINE);
        JIPipeDesktopToolBar.Group group = toolBar.getOrCreateGroup("cache", "Cache", Tier.PRIMARY);
        group.add(new JIPipeDesktopToolBar.Item(combo));

        JPopupMenu menu = new JPopupMenu();
        JIPipeDesktopToolBarMenus.fillDrawer(menu, List.of(group));

        // Section header, then the group's rows; the live combo is never a child of the popup
        assertNotEquals(0, menu.getComponentCount());
        for (Component child : menu.getComponents()) {
            assertNotSame(combo, child);
        }

        JMenu subMenu = null;
        for (Component child : menu.getComponents()) {
            if (child instanceof JMenu jMenu) {
                subMenu = jMenu;
                break;
            }
        }
        assertNotNull(subMenu, "the drawer must hold a submenu for the combo");
        assertEquals(List.of("All", "Slot A", "Slot B"),
                rowsOf(subMenu).stream().map(AbstractButton::getText).toList());

        // The row of the selected element is the selected row
        assertFalse(rowsOf(subMenu).get(0).isSelected());
        assertTrue(rowsOf(subMenu).get(1).isSelected());
        assertFalse(rowsOf(subMenu).get(2).isSelected());

        // Selecting a row applies the element to the live combo
        rowsOf(subMenu).get(2).doClick();
        assertEquals("Slot B", combo.getSelectedItem());
    }

    @Test
    void mixedGroupRendersSubmenuAndButtonRow() {
        JComboBox<String> combo = new JComboBox<>(new String[] {"A", "B"});
        combo.setSelectedItem("A");
        AtomicInteger clicks = new AtomicInteger();
        JButton button = new JButton("Do it");
        button.addActionListener(e -> clicks.incrementAndGet());

        JIPipeDesktopToolBar toolBar = new JIPipeDesktopToolBar(JIPipeDesktopToolBar.Mode.INLINE);
        JIPipeDesktopToolBar.Group group = toolBar.getOrCreateGroup("mixed", "Mixed", Tier.PRIMARY);
        group.add(new JIPipeDesktopToolBar.Item(combo));
        group.add(new JIPipeDesktopToolBar.Item(button));

        JPopupMenu menu = new JPopupMenu();
        JIPipeDesktopToolBarMenus.fillCollapsedMenu(menu, group);

        // Both live components are rendered, neither as-is
        assertEquals(2, menu.getComponentCount());
        for (Component child : menu.getComponents()) {
            assertNotSame(combo, child);
            assertNotSame(button, child);
        }
        assertInstanceOf(JMenu.class, menu.getComponent(0));
        assertInstanceOf(JMenuItem.class, menu.getComponent(1));

        // The button row mirrors the live button: one click per row click
        ((JMenuItem) menu.getComponent(1)).doClick();
        assertEquals(1, clicks.get());
    }

    /**
     * @return the radio rows of a submenu
     */
    private static List<JRadioButtonMenuItem> rowsOf(JMenu subMenu) {
        List<JRadioButtonMenuItem> rows = new ArrayList<>();
        for (Component child : subMenu.getPopupMenu().getComponents()) {
            assertInstanceOf(JRadioButtonMenuItem.class, child);
            rows.add((JRadioButtonMenuItem) child);
        }
        return rows;
    }
}
