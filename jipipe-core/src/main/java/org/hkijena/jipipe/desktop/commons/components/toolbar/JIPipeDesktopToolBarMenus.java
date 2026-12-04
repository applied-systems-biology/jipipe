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

package org.hkijena.jipipe.desktop.commons.components.toolbar;

import org.hkijena.jipipe.desktop.commons.components.zoom.JIPipeDesktopZoomControlUI;

import javax.swing.*;
import java.awt.*;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;

/**
 * Popup content of the adaptive toolbar: the collapsed-menu popup of a group and the chevron's
 * drawer. Package-private: rendering detail of {@link JIPipeDesktopToolBar}.
 * <p>
 * Rows are built fresh on every show so they mirror the live components: plain buttons become
 * rows that click the live button, toggles become check or radio rows that flip the live toggle,
 * items with a popup become submenus with copied rows (nested submenus preserved), combo boxes
 * disassemble into submenus of selectable rows (one radio row per combo element, labelled and
 * iconized by the combo's own renderer so the popup mirrors the expanded combo; selecting a
 * row applies it to the live combo), zoom controls mirror as submenus of the zoom menu's rows
 * (titled by the control's tooltip; clicking a row runs the live menu row), and every other
 * component item is added to the popup as-is. The toolbar returns the as-is components to
 * their expanded wrappers when the popup closes. The live combo itself is never a child of a
 * popup: its dropdown would float detached from the menu.
 * <p>
 * The collapsed popup of a menu-only group flattens an item's popup: an item that owns a
 * popup menu contributes the rows of that popup directly to the group popup (separators
 * preserved) instead of a nested submenu, so every action of the group is one level deep.
 */
final class JIPipeDesktopToolBarMenus {

    private JIPipeDesktopToolBarMenus() {
    }

    /**
     * Fills the collapsed-menu popup of a group: the group label as a section header first,
     * then one row per component of the group's items. For a menu-only group the rows of an
     * item's popup menu are flattened directly into the group popup (separators preserved)
     * instead of a nested submenu. The header is inserted even for an empty group, so the
     * "No items" fallback still follows a titled popup.
     *
     * @param menu  the popup of the collapsed-menu button
     * @param group the group
     */
    static void fillCollapsedMenu(JPopupMenu menu, JIPipeDesktopToolBar.Group group) {
        menu.removeAll();
        menu.add(createSectionHeader(group));
        addGroupRows(menu::add, group, group.isMenuOnly());
        if (menu.getComponentCount() == 1) {
            menu.add(disabledItem("No items"));
        }
    }

    /**
     * Fills the drawer popup: one section per drawer group, headed by the group label, with
     * one row per component of the group's items.
     *
     * @param menu   the popup of the chevron button
     * @param groups the groups currently in the drawer, in row order
     */
    static void fillDrawer(JPopupMenu menu, List<JIPipeDesktopToolBar.Group> groups) {
        menu.removeAll();
        for (int i = 0; i < groups.size(); i++) {
            if (i > 0) {
                menu.addSeparator();
            }
            menu.add(createSectionHeader(groups.get(i)));
            addGroupRows(menu::add, groups.get(i), false);
        }
        if (menu.getComponentCount() == 0) {
            menu.add(disabledItem("No items"));
        }
    }

    private static void addGroupRows(Consumer<Component> target, JIPipeDesktopToolBar.Group group, boolean flat) {
        for (JIPipeDesktopToolBar.Item item : group.getItems()) {
            // The refill hook runs before the rows are read (and before the hasRows check,
            // whose result it can change), so a collapsed-menu or drawer mirror is as fresh
            // as the expanded popup (the layout menu's template list)
            if (item instanceof JIPipeDesktopToolBarAction action) {
                action.runPopupRefill();
            }
            if (flat && hasRows(item.getPopupMenu())) {
                // A menu-only group presents the item's popup rows directly, so the group
                // popup keeps one level of depth (no nested submenu)
                copyRows(target, item.getPopupMenu());
                continue;
            }
            for (Component component : item.getComponents()) {
                addMirroredRow(target, item, component);
            }
        }
    }

    private static void addMirroredRow(Consumer<Component> target, JIPipeDesktopToolBar.Item item, Component component) {
        if (component instanceof JRadioButton radioButton) {
            JRadioButtonMenuItem menuItem = new JRadioButtonMenuItem(displayText(item, radioButton), radioButton.getIcon(), radioButton.isSelected());
            mirrorToggle(menuItem, radioButton);
            target.accept(menuItem);
        } else if (component instanceof JToggleButton toggleButton) {
            JCheckBoxMenuItem menuItem = new JCheckBoxMenuItem(displayText(item, toggleButton), toggleButton.getIcon(), toggleButton.isSelected());
            mirrorToggle(menuItem, toggleButton);
            target.accept(menuItem);
        } else if (component instanceof AbstractButton button && hasRows(item.getPopupMenu())) {
            JMenu subMenu = new JMenu(displayText(item, button));
            subMenu.setIcon(button.getIcon());
            subMenu.setToolTipText(button.getToolTipText());
            copyRows(subMenu::add, item.getPopupMenu());
            target.accept(subMenu);
        } else if (component instanceof AbstractButton button) {
            JMenuItem menuItem = new JMenuItem(displayText(item, button), button.getIcon());
            menuItem.setToolTipText(button.getToolTipText());
            menuItem.setEnabled(button.isEnabled());
            menuItem.addActionListener(e -> button.doClick());
            target.accept(menuItem);
        } else if (component instanceof JComboBox<?> comboBox) {
            target.accept(createComboBoxSubmenu(comboBox));
        } else if (component instanceof JIPipeDesktopZoomControlUI zoomControl) {
            // A zoom control mirrors like a combo: its own popup (the status button's zoom
            // menu) would float detached from the mirrored popup, so the submenu holds
            // copies of the zoom menu's rows and a row click runs the live row
            JMenu subMenu = new JMenu(displayText(item, zoomControl));
            subMenu.setToolTipText(zoomControl.getToolTipText());
            copyRows(subMenu::add, zoomControl.getZoomMenu());
            target.accept(subMenu);
        } else if (component != null) {
            // Other component items (spinners and similar) render as-is
            target.accept(component);
        }
    }

    /**
     * Disassembles a combo box into a submenu of selectable rows: the popup shows one radio
     * row per combo element instead of the live combo (a combo's dropdown would float detached
     * from the popup, so a combo is never added to a popup). Each row's text and icon come from
     * the combo's own renderer, so the popup mirrors exactly what the expanded combo shows; a
     * renderer that yields no label or no text falls back to the element's string form, and a
     * null element to "All". The submenu is titled by the combo's accessible name, its tooltip,
     * or "Selection". The rows are exclusive like a button group: at build time, the row of the
     * currently selected element is the selected row, and the popup is rebuilt on every show.
     * Selecting a row applies the element to the live combo via {@code setSelectedItem} (menu
     * clicks run on the EDT), which fires the combo's action listeners.
     */
    private static <E> JMenu createComboBoxSubmenu(JComboBox<E> comboBox) {
        String title = comboBox.getAccessibleContext().getAccessibleName();
        if (title == null || title.isEmpty()) {
            title = comboBox.getToolTipText();
        }
        if (title == null || title.isEmpty()) {
            title = "Selection";
        }
        JMenu subMenu = new JMenu(title);
        subMenu.setToolTipText(comboBox.getToolTipText());
        JList<E> dummyList = new JList<>();
        ListCellRenderer<? super E> renderer = comboBox.getRenderer();
        Object selectedItem = comboBox.getSelectedItem();
        for (int i = 0; i < comboBox.getItemCount(); i++) {
            E element = comboBox.getItemAt(i);
            boolean selected = Objects.equals(element, selectedItem);
            String text = null;
            Icon icon = null;
            if (renderer != null) {
                Component rendered = renderer.getListCellRendererComponent(dummyList, element, i, selected, false);
                if (rendered instanceof JLabel label) {
                    text = label.getText();
                    icon = label.getIcon();
                }
            }
            if (text == null || text.isEmpty()) {
                text = element != null ? String.valueOf(element) : "All";
            }
            JRadioButtonMenuItem row = new JRadioButtonMenuItem(text, icon, selected);
            row.setEnabled(comboBox.isEnabled());
            row.addActionListener(e -> comboBox.setSelectedItem(element));
            subMenu.add(row);
        }
        return subMenu;
    }

    /**
     * Copies the rows of a live popup menu into a target container, keeping separators and
     * nested submenus and mirroring toggles. The live popup keeps its rows: the copies click
     * through to the live rows. The title header of a button popup is skipped: it is an
     * action-title label injected into the action's own popup, and the mirroring already titles
     * the submenu (or flattens) by the same action label, so copying it would double the title.
     */
    private static void copyRows(Consumer<Component> target, JPopupMenu source) {
        for (Component child : source.getComponents()) {
            // The injected title header is skipped (it is marked, not a row): the mirroring
            // already titles the submenu (or flattens) by the same action label, so copying
            // the header would double the title
            if (JIPipeDesktopToolBarAction.isTitleHeader(child)) {
                continue;
            }
            copyRow(target, child);
        }
    }

    private static void copyRow(Consumer<Component> target, Component child) {
        if (child instanceof JSeparator) {
            target.accept(new JPopupMenu.Separator());
        } else if (child instanceof JMenu subMenu) {
            JMenu copy = new JMenu(displayText(subMenu));
            copy.setIcon(subMenu.getIcon());
            copy.setToolTipText(subMenu.getToolTipText());
            copyRows(copy::add, subMenu.getPopupMenu());
            target.accept(copy);
        } else if (child instanceof JRadioButtonMenuItem radioButton) {
            JRadioButtonMenuItem menuItem = new JRadioButtonMenuItem(displayText(radioButton), radioButton.getIcon(), radioButton.isSelected());
            mirrorToggle(menuItem, radioButton);
            target.accept(menuItem);
        } else if (child instanceof JCheckBoxMenuItem checkBoxItem) {
            JCheckBoxMenuItem menuItem = new JCheckBoxMenuItem(displayText(checkBoxItem), checkBoxItem.getIcon(), checkBoxItem.isSelected());
            mirrorToggle(menuItem, checkBoxItem);
            target.accept(menuItem);
        } else if (child instanceof JMenuItem menuItem) {
            JMenuItem copy = new JMenuItem(displayText(menuItem), menuItem.getIcon());
            copy.setToolTipText(menuItem.getToolTipText());
            copy.setEnabled(menuItem.isEnabled());
            copy.addActionListener(e -> menuItem.doClick());
            target.accept(copy);
        } else if (child != null) {
            target.accept(child);
        }
    }

    /**
     * Mirrors a live toggle into a menu row: the row shows the live selection state, and
     * clicking it flips the live toggle (firing its action listeners) when the states differ.
     */
    private static void mirrorToggle(JMenuItem menuItem, AbstractButton live) {
        menuItem.setEnabled(live.isEnabled());
        menuItem.setToolTipText(live.getToolTipText());
        menuItem.addActionListener(e -> {
            if (live.isSelected() != menuItem.isSelected()) {
                live.doClick();
            }
        });
    }

    /**
     * @return the row text of a button: its label, or its tooltip for icon-only buttons
     */
    private static String displayText(AbstractButton button) {
        String text = button.getText();
        if (text != null && !text.isEmpty()) {
            return text;
        }
        String tooltip = button.getToolTipText();
        return tooltip != null ? tooltip : "";
    }

    /**
     * @return the row text of a mirrored button: the wrapper label of a managed action when
     * it is non-blank (the live button no longer displays text for icon-only actions), then
     * the button text, then the tooltip
     */
    private static String displayText(JIPipeDesktopToolBar.Item item, AbstractButton button) {
        if (item instanceof JIPipeDesktopToolBarAction action) {
            String label = action.getLabel();
            if (label != null && !label.isBlank()) {
                return label;
            }
        }
        return displayText(button);
    }

    /**
     * @return the row text of a mirrored non-button component (for example a zoom control
     * rendered as a submenu): the wrapper label of a managed action when it is non-blank,
     * then the control's accessible name, then its tooltip (the same preference the wrap
     * path uses, so the row titles from the control's tooltip)
     */
    private static String displayText(JIPipeDesktopToolBar.Item item, JComponent component) {
        if (item instanceof JIPipeDesktopToolBarAction action) {
            String label = action.getLabel();
            if (label != null && !label.isBlank()) {
                return label;
            }
        }
        String text = JIPipeDesktopToolBarAction.controlLabel(component);
        return text != null ? text : "";
    }

    /**
     * @return whether the popup carries any real row, ignoring the injected title header (a
     * popup that has only its title header - one that was shown and holds no rows - still
     * mirrors as a plain button row, not an empty submenu)
     */
    private static boolean hasRows(JPopupMenu popupMenu) {
        if (popupMenu == null) {
            return false;
        }
        for (Component child : popupMenu.getComponents()) {
            if (!JIPipeDesktopToolBarAction.isTitleHeader(child)) {
                return true;
            }
        }
        return false;
    }

    private static Component createSectionHeader(JIPipeDesktopToolBar.Group group) {
        return createTitleHeader(group.getLabel());
    }

    /**
     * Builds a popup title header in the drawer's section-header style: a bold, non-selectable
     * label (a plain display, not a menu item) with the drawer's exact insets. Shared by the
     * drawer's per-group headers, the collapsed-menu group header, and the action's button-menu
     * title, so every toolbar popup title renders identically.
     *
     * @param title the header text (a group label or an action label)
     * @return the header label
     */
    static JLabel createTitleHeader(String title) {
        JLabel header = new JLabel(title);
        header.setFont(header.getFont().deriveFont(Font.BOLD));
        header.setBorder(BorderFactory.createEmptyBorder(6, 12, 2, 12));
        header.setAlignmentX(Component.LEFT_ALIGNMENT);
        return header;
    }

    private static JMenuItem disabledItem(String text) {
        JMenuItem menuItem = new JMenuItem(text);
        menuItem.setEnabled(false);
        return menuItem;
    }
}
