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

import javax.swing.*;
import java.awt.*;
import java.util.List;
import java.util.function.Consumer;

/**
 * Popup content of the adaptive toolbar: the collapsed-menu popup of a group and the chevron's
 * drawer. Package-private: rendering detail of {@link JIPipeDesktopToolBar}.
 * <p>
 * Rows are built fresh on every show so they mirror the live components: plain buttons become
 * rows that click the live button, toggles become check or radio rows that flip the live toggle,
 * items with a popup become submenus with copied rows (nested submenus preserved), and every
 * other component item is added to the popup as-is. The toolbar returns the as-is components to
 * their expanded wrappers when the popup closes.
 */
final class JIPipeDesktopToolBarMenus {

    private JIPipeDesktopToolBarMenus() {
    }

    /**
     * Fills the collapsed-menu popup of a group: one row per component of the group's items.
     *
     * @param menu  the popup of the collapsed-menu button
     * @param group the group
     */
    static void fillCollapsedMenu(JPopupMenu menu, JIPipeDesktopToolBar.Group group) {
        menu.removeAll();
        addGroupRows(menu::add, group);
        if (menu.getComponentCount() == 0) {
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
            addGroupRows(menu::add, groups.get(i));
        }
        if (menu.getComponentCount() == 0) {
            menu.add(disabledItem("No items"));
        }
    }

    private static void addGroupRows(Consumer<Component> target, JIPipeDesktopToolBar.Group group) {
        for (JIPipeDesktopToolBar.Item item : group.getItems()) {
            for (Component component : item.getComponents()) {
                addMirroredRow(target, item, component);
            }
        }
    }

    private static void addMirroredRow(Consumer<Component> target, JIPipeDesktopToolBar.Item item, Component component) {
        if (component instanceof JRadioButton radioButton) {
            JRadioButtonMenuItem menuItem = new JRadioButtonMenuItem(displayText(radioButton), radioButton.getIcon(), radioButton.isSelected());
            mirrorToggle(menuItem, radioButton);
            target.accept(menuItem);
        } else if (component instanceof JToggleButton toggleButton) {
            JCheckBoxMenuItem menuItem = new JCheckBoxMenuItem(displayText(toggleButton), toggleButton.getIcon(), toggleButton.isSelected());
            mirrorToggle(menuItem, toggleButton);
            target.accept(menuItem);
        } else if (component instanceof AbstractButton button && hasRows(item.getPopupMenu())) {
            JMenu subMenu = new JMenu(displayText(button));
            subMenu.setIcon(button.getIcon());
            subMenu.setToolTipText(button.getToolTipText());
            copyRows(subMenu::add, item.getPopupMenu());
            target.accept(subMenu);
        } else if (component instanceof AbstractButton button) {
            JMenuItem menuItem = new JMenuItem(displayText(button), button.getIcon());
            menuItem.setToolTipText(button.getToolTipText());
            menuItem.setEnabled(button.isEnabled());
            menuItem.addActionListener(e -> button.doClick());
            target.accept(menuItem);
        } else if (component != null) {
            // Component items (combo boxes and similar) render as-is
            target.accept(component);
        }
    }

    /**
     * Copies the rows of a live popup menu into a target container, keeping separators and
     * nested submenus and mirroring toggles. The live popup keeps its rows: the copies click
     * through to the live rows.
     */
    private static void copyRows(Consumer<Component> target, JPopupMenu source) {
        for (Component child : source.getComponents()) {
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

    private static boolean hasRows(JPopupMenu popupMenu) {
        return popupMenu != null && popupMenu.getComponentCount() > 0;
    }

    private static Component createSectionHeader(JIPipeDesktopToolBar.Group group) {
        JLabel header = new JLabel(group.getLabel());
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
