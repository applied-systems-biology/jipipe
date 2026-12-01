package org.hkijena.jipipe.desktop.commons.components.toolbar;

import org.hkijena.jipipe.desktop.commons.components.zoom.JIPipeDesktopZoomControlUI;
import org.junit.jupiter.api.Test;

import javax.swing.AbstractButton;
import javax.swing.DefaultComboBoxModel;
import javax.swing.Icon;
import javax.swing.ImageIcon;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JMenu;
import javax.swing.JMenuItem;
import javax.swing.JLabel;
import javax.swing.JPopupMenu;
import javax.swing.JRadioButtonMenuItem;
import javax.swing.JSeparator;
import java.awt.Component;
import java.awt.Graphics;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.hkijena.jipipe.desktop.commons.components.toolbar.JIPipeDesktopToolBarSolver.Tier;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Tests the popup rendering of the adaptive toolbar: combo boxes must disassemble into
 * submenus of selectable rows (the live combo is never a popup child), a zoom control must
 * mirror as a submenu of its zoom menu's rows (the live control is never a popup child),
 * other component items keep the as-is rendering, and the collapsed popup of a menu-only
 * group must flatten the items' popups into the group popup instead of nested submenus.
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

    @Test
    void zoomControlMirrorsAsTitledSubmenuWithBindingRows() {
        RecordingZoomBinding binding = new RecordingZoomBinding();
        JIPipeDesktopZoomControlUI control = new JIPipeDesktopZoomControlUI(binding);
        control.setToolTipText("Zoom");

        JIPipeDesktopToolBar toolBar = new JIPipeDesktopToolBar(JIPipeDesktopToolBar.Mode.INLINE);
        JIPipeDesktopToolBar.Group group = toolBar.getOrCreateGroup("zoom", "Zoom", Tier.PRIMARY);
        group.addAction(JIPipeDesktopToolBarAction.zoomControl(control));

        JPopupMenu menu = new JPopupMenu();
        JIPipeDesktopToolBarMenus.fillCollapsedMenu(menu, group);

        // The live control is never a child of the popup: it mirrors as one submenu titled
        // by the control's tooltip (the wrapper label is read from it)
        assertEquals(1, menu.getComponentCount());
        Component only = menu.getComponent(0);
        assertNotSame(control, only);
        assertInstanceOf(JMenu.class, only);
        JMenu subMenu = (JMenu) only;
        assertEquals("Zoom", subMenu.getText());

        // The rows mirror the zoom menu's two preset rows; they are copies, not borrowed
        assertEquals(2, subMenu.getPopupMenu().getComponentCount());
        JMenuItem halfRow = (JMenuItem) subMenu.getPopupMenu().getComponent(0);
        JMenuItem fullRow = (JMenuItem) subMenu.getPopupMenu().getComponent(1);
        assertEquals("50%", halfRow.getText());
        assertEquals("100%", fullRow.getText());
        assertNotSame(binding.halfRow, halfRow);
        assertNotSame(binding.fullRow, fullRow);

        // Clicking a row runs the live menu row, which applies the zoom to the binding
        fullRow.doClick();
        assertEquals(1.0, binding.zoom, 1e-9);
    }

    @Test
    void menuOnlyPopupFlattensItemPopups() {
        // The menu button's popup holds menu rows like the real contributors' (the driver
        // and the export menu builders pass JMenuItems)
        AtomicInteger updateClicks = new AtomicInteger();
        JMenuItem updateCache = new JMenuItem("Update cache");
        updateCache.addActionListener(e -> updateClicks.incrementAndGet());
        JMenuItem cacheIntermediate = new JMenuItem("Cache intermediate results");
        AtomicInteger siblingClicks = new AtomicInteger();
        JIPipeDesktopToolBarAction siblingAction =
                JIPipeDesktopToolBarAction.button("Refresh slot", "Refreshes the slot", testIcon16(),
                        siblingClicks::incrementAndGet);

        JIPipeDesktopToolBar toolBar = new JIPipeDesktopToolBar(JIPipeDesktopToolBar.Mode.INLINE);
        JIPipeDesktopToolBar.Group group = toolBar.getOrCreateGroup("cache", "Cache", Tier.PRIMARY);
        group.setMenuOnly(true);
        group.addAction(JIPipeDesktopToolBarAction.menuButton("Update cache",
                "Updates the cache. Intermediate results are not stored", testIcon16(),
                updateCache, null, cacheIntermediate));
        group.addAction(siblingAction);

        JPopupMenu menu = new JPopupMenu();
        JIPipeDesktopToolBarMenus.fillCollapsedMenu(menu, group);

        // The menu button's popup rows appear DIRECTLY in the group popup, one level deep:
        // no nested submenu named after the menu button
        for (Component child : menu.getComponents()) {
            assertFalse(child instanceof JMenu, "a flattened popup must not hold a nested submenu");
            assertNotSame(updateCache, child, "the live popup rows must be mirrored, not borrowed");
            assertNotSame(cacheIntermediate, child, "the live popup rows must be mirrored, not borrowed");
        }

        // Two rows, the separator between them, then the sibling's mirrored row
        assertEquals(4, menu.getComponentCount());
        JMenuItem firstRow = (JMenuItem) menu.getComponent(0);
        assertInstanceOf(JSeparator.class, menu.getComponent(1));
        JMenuItem secondRow = (JMenuItem) menu.getComponent(2);
        assertInstanceOf(JMenuItem.class, menu.getComponent(3));

        // The rows mirror the live popup rows: clicking them runs the live rows
        assertEquals("Update cache", firstRow.getText());
        firstRow.doClick();
        assertEquals(1, updateClicks.get());
        assertEquals("Cache intermediate results", secondRow.getText());

        // The sibling is a plain button: it renders as a mirrored row AFTER the flattened
        // rows, labelled by the wrapper label of the managed action
        JMenuItem siblingRow = (JMenuItem) menu.getComponent(3);
        assertEquals("Refresh slot", siblingRow.getText());
        siblingRow.doClick();
        assertEquals(1, siblingClicks.get());
    }

    @Test
    void collapsedGroupButtonFallsBackToLabelWithoutAnyIcon() {
        JIPipeDesktopToolBar toolBar = new JIPipeDesktopToolBar(JIPipeDesktopToolBar.Mode.INLINE);
        JIPipeDesktopToolBar.Group group = toolBar.getOrCreateGroup("plain", "Plain", Tier.PRIMARY, 0);
        group.add(new JIPipeDesktopToolBar.Item(new JLabel("x")));  // no icon anywhere
        JButton b = group.getCollapsedMenuButton();
        assertEquals("Plain", b.getText());
        assertNotNull(b.getIcon());  // the dropdown caret
    }

    /**
     * Records the binding interactions for the zoom mirroring test: the status text is
     * derived from the mutable {@code zoom} field, and the menu holds two preset rows that
     * apply their zoom to the binding.
     */
    private static class RecordingZoomBinding implements JIPipeDesktopZoomControlUI.Binding {
        public double zoom = 0.25;
        public Runnable changeListener;
        public JMenuItem halfRow;
        public JMenuItem fullRow;

        @Override
        public double getZoom() {
            return zoom;
        }

        @Override
        public void setZoom(double zoom) {
            this.zoom = zoom;
            if (changeListener != null) {
                changeListener.run();
            }
        }

        @Override
        public void zoomIn() {
            setZoom(Math.min(3.0, zoom + 0.25));
        }

        @Override
        public void zoomOut() {
            setZoom(Math.max(0.05, zoom - 0.25));
        }

        @Override
        public String getStatusText() {
            return (int) (zoom * 100) + "%";
        }

        @Override
        public void addZoomChangedListener(Runnable listener) {
            changeListener = listener;
        }

        @Override
        public void populateMenu(JPopupMenu menu) {
            halfRow = new JMenuItem("50%");
            halfRow.addActionListener(e -> setZoom(0.5));
            menu.add(halfRow);
            fullRow = new JMenuItem("100%");
            fullRow.addActionListener(e -> setZoom(1.0));
            menu.add(fullRow);
        }
    }

    private static Icon testIcon16() {
        return new ImageIcon(new BufferedImage(16, 16, BufferedImage.TYPE_INT_ARGB));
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
