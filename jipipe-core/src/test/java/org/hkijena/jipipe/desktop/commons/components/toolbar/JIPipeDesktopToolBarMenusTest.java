package org.hkijena.jipipe.desktop.commons.components.toolbar;

import org.hkijena.jipipe.desktop.commons.components.zoom.JIPipeDesktopZoomControlUI;
import org.junit.jupiter.api.Test;

import javax.swing.AbstractButton;
import javax.swing.DefaultComboBoxModel;
import javax.swing.Icon;
import javax.swing.ImageIcon;
import javax.swing.JButton;
import javax.swing.JCheckBoxMenuItem;
import javax.swing.JComboBox;
import javax.swing.JMenu;
import javax.swing.JMenuItem;
import javax.swing.JLabel;
import javax.swing.JPopupMenu;
import javax.swing.JRadioButtonMenuItem;
import javax.swing.JSeparator;
import java.awt.Component;
import java.awt.Graphics;
import java.awt.event.HierarchyEvent;
import java.awt.event.HierarchyListener;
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

        // The group label header, then exactly one submenu holding one selectable row per
        // combo element
        assertGroupHeader(menu, "Cache");
        assertEquals(2, menu.getComponentCount());
        Component only = menu.getComponent(1);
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

        // The group label header leads; the combo submenu is the first row after it
        assertGroupHeader(menu, "Cache");
        JMenu subMenu = (JMenu) menu.getComponent(1);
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

        // The group label header leads; both live components are rendered after it, neither as-is
        assertGroupHeader(menu, "Mixed");
        assertEquals(3, menu.getComponentCount());
        for (Component child : menu.getComponents()) {
            assertNotSame(combo, child);
            assertNotSame(button, child);
        }
        assertInstanceOf(JMenu.class, menu.getComponent(1));
        assertInstanceOf(JMenuItem.class, menu.getComponent(2));

        // The button row mirrors the live button: one click per row click
        ((JMenuItem) menu.getComponent(2)).doClick();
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

        // The group label header leads; the live control is never a child of the popup: it
        // mirrors as one submenu titled by the control's tooltip (the wrapper label is read from it)
        assertGroupHeader(menu, "Zoom");
        assertEquals(2, menu.getComponentCount());
        Component only = menu.getComponent(1);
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

        // The group label header leads, then two rows, the separator between them, then the
        // sibling's mirrored row
        assertGroupHeader(menu, "Cache");
        assertEquals(5, menu.getComponentCount());
        JMenuItem firstRow = (JMenuItem) menu.getComponent(1);
        assertInstanceOf(JSeparator.class, menu.getComponent(2));
        JMenuItem secondRow = (JMenuItem) menu.getComponent(3);
        assertInstanceOf(JMenuItem.class, menu.getComponent(4));

        // The rows mirror the live popup rows: clicking them runs the live rows
        assertEquals("Update cache", firstRow.getText());
        firstRow.doClick();
        assertEquals(1, updateClicks.get());
        assertEquals("Cache intermediate results", secondRow.getText());

        // The sibling is a plain button: it renders as a mirrored row AFTER the flattened
        // rows, labelled by the wrapper label of the managed action
        JMenuItem siblingRow = (JMenuItem) menu.getComponent(4);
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

    @Test
    void collapsedMenuLeadsWithTheGroupLabelHeader() {
        // A group of a plain button and a toggle: the collapsed popup leads with the group
        // label header, then the mirrored rows. The header is present exactly once.
        JIPipeDesktopToolBar toolBar = new JIPipeDesktopToolBar(JIPipeDesktopToolBar.Mode.INLINE);
        JIPipeDesktopToolBar.Group group = toolBar.getOrCreateGroup("edit", "Edit", Tier.PRIMARY, 0);
        group.addAction(JIPipeDesktopToolBarAction.button("Do it", "Does it", testIcon16(), () -> { }));
        group.addAction(JIPipeDesktopToolBarAction.toggle("Flag", "Flags", testIcon16(), false, b -> { }));

        JPopupMenu menu = new JPopupMenu();
        JIPipeDesktopToolBarMenus.fillCollapsedMenu(menu, group);

        // Header first, then the two mirrored rows
        assertGroupHeader(menu, "Edit");
        assertEquals(3, menu.getComponentCount());
        assertInstanceOf(JMenuItem.class, menu.getComponent(1));
        assertInstanceOf(JCheckBoxMenuItem.class, menu.getComponent(2));
        // Exactly one header (no duplicate)
        assertEquals(1, countLabels(menu));
    }

    @Test
    void collapsedMenuOfAnEmptyGroupShowsHeaderThenTheNoItemsFallback() {
        // An empty group: the header is still first, then the disabled "No items" fallback.
        JIPipeDesktopToolBar toolBar = new JIPipeDesktopToolBar(JIPipeDesktopToolBar.Mode.INLINE);
        JIPipeDesktopToolBar.Group group = toolBar.getOrCreateGroup("empty", "Empty", Tier.PRIMARY, 0);

        JPopupMenu menu = new JPopupMenu();
        JIPipeDesktopToolBarMenus.fillCollapsedMenu(menu, group);

        assertGroupHeader(menu, "Empty");
        assertEquals(2, menu.getComponentCount());
        JMenuItem fallback = (JMenuItem) menu.getComponent(1);
        assertEquals("No items", fallback.getText());
        assertFalse(fallback.isEnabled());
    }

    @Test
    void drawerStillLeadsEachGroupWithItsSectionHeader() {
        // Round-8 rule 3: the drawer keeps its per-group section headers (unchanged). The
        // single-group drawer leads with the group label header, then the group's rows.
        JComboBox<String> combo = new JComboBox<>(new String[] {"A", "B"});
        JIPipeDesktopToolBar toolBar = new JIPipeDesktopToolBar(JIPipeDesktopToolBar.Mode.INLINE);
        JIPipeDesktopToolBar.Group group = toolBar.getOrCreateGroup("cache", "Cache", Tier.PRIMARY);
        group.add(new JIPipeDesktopToolBar.Item(combo));

        JPopupMenu menu = new JPopupMenu();
        JIPipeDesktopToolBarMenus.fillDrawer(menu, List.of(group));

        assertGroupHeader(menu, "Cache");
        assertEquals(2, menu.getComponentCount());
        assertInstanceOf(JMenu.class, menu.getComponent(1));
    }

    // ==================================================================
    // Button-menu title (round 8): an action's popup leads with the action's
    // label header when it is shown. Injected by the show-time hook that
    // setPopupMenu registers once per popup; verified peer-free by driving
    // that registered hook with a showing hierarchy event (the hook is what
    // the real show path fires, after every refill and before paint).
    // ==================================================================

    @Test
    void buttonMenuTitleLeadsWithTheActionLabelHeader() {
        JIPipeDesktopToolBarAction action = JIPipeDesktopToolBarAction.menuButton("Export", "Exports",
                testIcon16(), new JMenuItem("As files"), new JMenuItem("As ZIP"));
        JPopupMenu popup = action.getPopupMenu();
        assertEquals("Export", action.getLabel());
        // setPopupMenu registers the show-time hook once per popup
        assertEquals(1, popup.getHierarchyListeners().length);

        ensureTitleHeader(action, popup);
        Component first = popup.getComponent(0);
        assertInstanceOf(JLabel.class, first);
        assertEquals("Export", ((JLabel) first).getText());
        // The header leads, the action's rows follow, and there is exactly one header
        assertEquals(3, popup.getComponentCount());
        assertEquals(1, countLabels(popup));
        // The hook is order-independent: running it again (a re-show) never duplicates
        ensureTitleHeader(action, popup);
        assertEquals(1, countLabels(popup));
        assertEquals("Export", ((JLabel) popup.getComponent(0)).getText());
    }

    @Test
    void buttonMenuTitleSurvivesAHostRefill() {
        JIPipeDesktopToolBarAction action = JIPipeDesktopToolBarAction.menuButton("Apply", "Applies",
                testIcon16(), new JMenuItem("Old A"), new JMenuItem("Old B"));
        JPopupMenu popup = action.getPopupMenu();

        ensureTitleHeader(action, popup);
        assertEquals("Apply", ((JLabel) popup.getComponent(0)).getText());

        // A host that refills its popup on every show (removeAll + re-add the rows) wipes
        // the header; the next show re-inserts exactly one header ahead of the fresh rows
        popup.removeAll();
        popup.add(new JMenuItem("New A"));
        popup.add(new JMenuItem("New B"));
        ensureTitleHeader(action, popup);

        assertEquals(3, popup.getComponentCount());
        assertEquals("Apply", ((JLabel) popup.getComponent(0)).getText());
        assertEquals("New A", ((JMenuItem) popup.getComponent(1)).getText());
        assertEquals("New B", ((JMenuItem) popup.getComponent(2)).getText());
        assertEquals(1, countLabels(popup));
    }

    @Test
    void buttonMenuTitleDoesNotDuplicateAcrossShows() {
        JIPipeDesktopToolBarAction action = JIPipeDesktopToolBarAction.menuButton("Do it", "Does it",
                testIcon16(), new JMenuItem("Row"));
        JPopupMenu popup = action.getPopupMenu();

        // Several shows in a row: the header is re-ensured each time but never duplicated
        for (int show = 0; show < 3; show++) {
            ensureTitleHeader(action, popup);
            assertEquals(2, popup.getComponentCount());
            assertEquals(1, countLabels(popup));
            assertEquals("Do it", ((JLabel) popup.getComponent(0)).getText());
        }
    }

    @Test
    void actionWithoutALabelAddsNoButtonMenuTitleHeader() {
        // An icon-only action has a null label: no title header is built (the popup stays
        // bare rather than showing an empty bold header)
        JIPipeDesktopToolBarAction action = JIPipeDesktopToolBarAction.iconToggle("Only icon",
                testIcon16(), false, b -> { });
        assertNull(action.getLabel());
        JPopupMenu popup = new JPopupMenu();
        popup.add(new JMenuItem("Row"));
        action.setPopupMenu(popup);

        ensureTitleHeader(action, popup);
        assertEquals(1, popup.getComponentCount());
        assertEquals(0, countLabels(popup));
        assertInstanceOf(JMenuItem.class, popup.getComponent(0));
    }

    @Test
    void mirroringAButtonPopupSkipsItsInjectedTitleHeader() {
        // A titled action popup that has already been shown carries its title header at
        // index 0. When the group mirrors that popup (a menu-only group flattens it), the
        // header must not be copied as a row: the mirrored submenu is already titled by the
        // same action label, so copying the header would double the title.
        JIPipeDesktopToolBarAction action = JIPipeDesktopToolBarAction.menuButton("Apply", "Applies",
                testIcon16(), new JMenuItem("A"), new JMenuItem("B"));
        JPopupMenu popup = action.getPopupMenu();
        ensureTitleHeader(action, popup);
        assertEquals(3, popup.getComponentCount());
        assertEquals("Apply", ((JLabel) popup.getComponent(0)).getText());

        JIPipeDesktopToolBar toolBar = new JIPipeDesktopToolBar(JIPipeDesktopToolBar.Mode.INLINE);
        JIPipeDesktopToolBar.Group group = toolBar.getOrCreateGroup("ops", "Ops", Tier.PRIMARY);
        group.setMenuOnly(true);
        group.addAction(action);

        JPopupMenu menu = new JPopupMenu();
        JIPipeDesktopToolBarMenus.fillCollapsedMenu(menu, group);

        // Group header, then the two flattened rows - no second "Apply" label
        assertGroupHeader(menu, "Ops");
        assertEquals(3, menu.getComponentCount());
        assertEquals("A", ((JMenuItem) menu.getComponent(1)).getText());
        assertEquals("B", ((JMenuItem) menu.getComponent(2)).getText());
        assertEquals(1, countLabels(menu), "the injected title header must not be mirrored");
    }

    @Test
    void setPopupMenuRegistersTheShowTimeHookOnce() {
        JIPipeDesktopToolBarAction action = JIPipeDesktopToolBarAction.button("Export", "Exports",
                testIcon16(), () -> { });
        JPopupMenu popup = new JPopupMenu();
        popup.add(new JMenuItem("Row"));

        // A plain button carries no popup until one is attached; attaching registers the
        // show-time hook once, and a repeat attach of the same popup is idempotent
        assertEquals(0, countTitleHooks(popup));
        action.setPopupMenu(popup);
        assertEquals(1, countTitleHooks(popup));
        action.setPopupMenu(popup);
        assertEquals(1, countTitleHooks(popup));
    }

    @Test
    void reattachingAPopupForAnotherActionReplacesTheForeignHook() {
        // A popup first titled by action A, then reused for action B: the hook is keyed on the
        // action, so B's attach must drop A's hook and B's label must title the popup, not A's
        JIPipeDesktopToolBarAction a = JIPipeDesktopToolBarAction.button("Action A", "tooltip",
                testIcon16(), () -> { });
        JIPipeDesktopToolBarAction b = JIPipeDesktopToolBarAction.button("Action B", "tooltip",
                testIcon16(), () -> { });
        JPopupMenu popup = new JPopupMenu();
        popup.add(new JMenuItem("Row"));

        a.setPopupMenu(popup);
        assertEquals(1, countTitleHooks(popup));
        ensureTitleHeader(a, popup);
        assertEquals("Action A", ((JLabel) popup.getComponent(0)).getText());

        // Reuse the popup for action B: A's hook is replaced, B titles it with its own label
        b.setPopupMenu(popup);
        assertEquals(1, countTitleHooks(popup));
        ensureTitleHeader(b, popup);
        assertEquals("Action B", ((JLabel) popup.getComponent(0)).getText());
        assertEquals(1, countLabels(popup));
    }

    @Test
    void detachingRemovesTheHookAndTheFrontedHeader() {
        // A null popup detaches: the hook is removed from the previously attached popup and
        // the title header the action was fronting there is taken down
        JIPipeDesktopToolBarAction action = JIPipeDesktopToolBarAction.button("Export", "Exports",
                testIcon16(), () -> { });
        JPopupMenu popup = new JPopupMenu();
        popup.add(new JMenuItem("Row"));

        action.setPopupMenu(popup);
        assertEquals(1, countTitleHooks(popup));
        ensureTitleHeader(action, popup);
        assertEquals("Export", ((JLabel) popup.getComponent(0)).getText());
        assertEquals(1, countLabels(popup));

        action.setPopupMenu(null);
        assertNull(action.getPopupMenu());
        assertEquals(0, countTitleHooks(popup));
        assertEquals(0, countLabels(popup), "detaching takes the fronted header down");
        assertInstanceOf(JMenuItem.class, popup.getComponent(0));
    }

    @Test
    void zoomControlRoutesItsZoomMenuThroughTheTitleSeam() {
        // The zoom control's own dropdown is a toolbar dropdown popup: the factory routes the
        // zoom menu through the title seam, so it carries the show-time hook and is titled by
        // the action's label (read from the control's tooltip).
        RecordingZoomBinding binding = new RecordingZoomBinding();
        JIPipeDesktopZoomControlUI control = new JIPipeDesktopZoomControlUI(binding);
        control.setToolTipText("Zoom");
        JIPipeDesktopToolBarAction action = JIPipeDesktopToolBarAction.zoomControl(control);

        // The action's popup is the control's zoom menu, and the label is non-empty
        assertSame(control.getZoomMenu(), action.getPopupMenu());
        assertNotNull(action.getLabel());
        assertFalse(action.getLabel().isBlank());
        assertEquals(1, countTitleHooks(action.getPopupMenu()));

        // Showing the zoom menu titles it with the action's label
        JPopupMenu zoomMenu = action.getPopupMenu();
        ensureTitleHeader(action, zoomMenu);
        assertEquals(action.getLabel(), ((JLabel) zoomMenu.getComponent(0)).getText());
    }

    /**
     * @param menu the popup
     * @return the number of label components it holds (for header-uniqueness assertions)
     */
    private static int countLabels(JPopupMenu menu) {
        int count = 0;
        for (Component child : menu.getComponents()) {
            if (child instanceof JLabel) {
                count++;
            }
        }
        return count;
    }

    /**
     * @param menu the popup
     * @return the number of hierarchy listeners on the popup. The title hook is the only
     * hierarchy listener these tests attach (no test popup carries another), so this counts
     * the registered title hooks.
     */
    private static int countTitleHooks(JPopupMenu menu) {
        return menu.getHierarchyListeners().length;
    }

    /**
     * Invokes the action's show-time hook the way the real show path does: with a
     * SHOWING_CHANGED hierarchy event on the popup (the peer sends it after every
     * willBecomeVisible refill and before paint). Peer-free: no display, no realize.
     *
     * @param action the action that owns the popup
     * @param popup  the popup to show
     */
    private static void ensureTitleHeader(JIPipeDesktopToolBarAction action, JPopupMenu popup) {
        HierarchyListener[] listeners = popup.getHierarchyListeners();
        for (HierarchyListener listener : listeners) {
            HierarchyEvent showing = new HierarchyEvent(popup, HierarchyEvent.HIERARCHY_CHANGED,
                    popup, null, HierarchyEvent.SHOWING_CHANGED);
            listener.hierarchyChanged(showing);
        }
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

    @Test
    void collapsedMenuRunsThePopupRefillHookBeforeMirroring() {
        JIPipeDesktopToolBar toolBar = new JIPipeDesktopToolBar(JIPipeDesktopToolBar.Mode.INLINE);
        JIPipeDesktopToolBar.Group group = toolBar.getOrCreateGroup("layout", "Layout", Tier.SECONDARY);
        JIPipeDesktopToolBarAction action = JIPipeDesktopToolBarAction.menuButton("Layout", "Layout", null);
        group.addAction(action);

        AtomicInteger refills = new AtomicInteger();
        action.setPopupRefill(() -> {
            refills.incrementAndGet();
            action.getPopupMenu().add(new JMenuItem("Template " + refills.get()));
        });

        JPopupMenu menu = new JPopupMenu();
        JIPipeDesktopToolBarMenus.fillCollapsedMenu(menu, group);

        // The hook ran exactly once before the rows were read; the mirror is a submenu of
        // the refilled rows (without the hook an empty popup would mirror as a plain
        // button row, and the template list would never appear)
        assertEquals(1, refills.get());
        assertGroupHeader(menu, "Layout");
        assertEquals(2, menu.getComponentCount());
        JMenu subMenu = (JMenu) menu.getComponent(1);
        assertEquals(1, subMenu.getPopupMenu().getComponentCount());
        assertEquals("Template 1", ((JMenuItem) subMenu.getPopupMenu().getComponent(0)).getText());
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

    /**
     * Asserts that the collapsed popup leads with the group's section header: the first
     * component is a bold, non-selectable label carrying the group label (the drawer's
     * section-header style; non-selectable because a popup selects only menu items).
     */
    private static void assertGroupHeader(JPopupMenu menu, String groupLabel) {
        // A JLabel is a non-selectable display (a popup selects only menu items), so the
        // label type is what makes the header non-selectable
        Component first = menu.getComponent(0);
        assertInstanceOf(JLabel.class, first);
        JLabel header = (JLabel) first;
        assertEquals(groupLabel, header.getText());
        assertTrue(header.getFont().isBold(), "the section header is bold");
    }
}
