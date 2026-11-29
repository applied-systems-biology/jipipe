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

import org.hkijena.jipipe.utils.UIUtils;

import javax.swing.*;
import java.awt.*;
import java.util.List;
import java.util.function.Consumer;

import static org.hkijena.jipipe.desktop.commons.components.toolbar.JIPipeDesktopToolBarSolver.Tier;

/**
 * An item of the {@link JIPipeDesktopToolBar} that wraps one or more buttons.
 * <p>
 * The static factory methods create the standard flat button presentations: a button,
 * a button with a popup menu, a toggle button, a check box, and an icon-only toggle.
 */
public class JIPipeDesktopToolBarAction extends JIPipeDesktopToolBar.Item {

    /**
     * Compares two groups by tier, then by order.
     * Returns negative when the first group sorts before the second one, 0 when they are equal,
     * and positive otherwise. The final tie-break (append order) is handled by the caller's stable sort.
     *
     * @param aTier the tier of the first group
     * @param aOrder the order of the first group within its tier
     * @param bTier the tier of the second group
     * @param bOrder the order of the second group within its tier
     * @return negative, 0, or positive
     */
    public static int compareByTier(Tier aTier, int aOrder, Tier bTier, int bOrder) {
        int byTier = Integer.compare(aTier.ordinal(), bTier.ordinal());
        if (byTier != 0) {
            return byTier;
        }
        return Integer.compare(aOrder, bOrder);
    }

    public JIPipeDesktopToolBarAction(Component component) {
        super(component);
    }

    public JIPipeDesktopToolBarAction(Component component, JPopupMenu popupMenu) {
        super(component);
        setPopupMenu(popupMenu);
    }

    public JIPipeDesktopToolBarAction(List<Component> components) {
        super(components);
    }

    /**
     * Creates a flat button that runs the given action.
     *
     * @param label   the label
     * @param tooltip the tooltip
     * @param icon    the icon
     * @param action  the action to run on click
     * @return the action item
     */
    public static JIPipeDesktopToolBarAction button(String label, String tooltip, Icon icon, Runnable action) {
        JButton button = styleFlatButton(new JButton(), label, tooltip, icon, SwingConstants.LEFT);
        button.addActionListener(e -> action.run());
        return new JIPipeDesktopToolBarAction(button);
    }

    /**
     * Creates a flat button with a popup menu built from the given items.
     * Null items become separators.
     *
     * @param label     the label
     * @param tooltip   the tooltip
     * @param icon      the icon
     * @param menuItems the menu items
     * @return the action item
     */
    public static JIPipeDesktopToolBarAction menuButton(String label, String tooltip, Icon icon, Component... menuItems) {
        JButton button = styleFlatButton(new JButton(), label, tooltip, icon, SwingConstants.LEFT);

        JPopupMenu menu = UIUtils.addPopupMenuToButton(button);
        for (Component item : menuItems) {
            if (item == null) {
                menu.addSeparator();
            } else {
                menu.add(item);
            }
        }
        return new JIPipeDesktopToolBarAction(button, menu);
    }

    /**
     * Creates a flat toggle button.
     *
     * @param label    the label
     * @param tooltip  the tooltip
     * @param icon     the icon
     * @param selected the initial selection state
     * @param action   the action to run on toggle, receiving the button
     * @return the action item
     */
    public static JIPipeDesktopToolBarAction toggle(String label, String tooltip, Icon icon, boolean selected, Consumer<JToggleButton> action) {
        JToggleButton button = styleFlatButton(new JToggleButton(), label, tooltip, icon, SwingConstants.LEFT);
        button.setSelected(selected);
        button.addActionListener(e -> action.accept(button));
        return new JIPipeDesktopToolBarAction(button);
    }

    /**
     * Creates a flat check box. The check box keeps its natural text alignment.
     *
     * @param label    the label
     * @param tooltip  the tooltip
     * @param selected the initial selection state
     * @param action   the action to run on change, receiving the check box
     * @return the action item
     */
    public static JIPipeDesktopToolBarAction checkBox(String label, String tooltip, boolean selected, Consumer<JCheckBox> action) {
        JCheckBox check = new JCheckBox();
        styleFlatButton(check, label, tooltip, null, check.getHorizontalAlignment());
        check.setSelected(selected);
        check.addActionListener(e -> action.accept(check));
        return new JIPipeDesktopToolBarAction(check);
    }

    /**
     * Creates an icon-only flat toggle button styled by {@link UIUtils#makeButtonFlat25x25}.
     *
     * @param tooltip  the tooltip
     * @param icon     the icon
     * @param selected the initial selection state
     * @param action   the action to run on toggle, receiving the button
     * @return the action item
     */
    public static JIPipeDesktopToolBarAction iconToggle(String tooltip, Icon icon, boolean selected, Consumer<JToggleButton> action) {
        JToggleButton button = UIUtils.makeButtonFlat25x25(new JToggleButton());
        button.setToolTipText(tooltip);
        button.setSelected(selected);
        button.setIcon(icon);
        button.addActionListener(e -> action.accept(button));
        return new JIPipeDesktopToolBarAction(button);
    }

    /**
     * Applies the standard flat small-button presentation to a button: non-opaque, tooltip,
     * label, icon, text alignment, and the flat 2 px border.
     *
     * @param button              the button
     * @param label               the label
     * @param tooltip             the tooltip
     * @param icon                the icon
     * @param horizontalAlignment the text alignment; pass the button's current alignment to
     *                            keep its natural alignment
     * @return the styled button
     */
    private static <T extends AbstractButton> T styleFlatButton(T button, String label, String tooltip, Icon icon, int horizontalAlignment) {
        button.setOpaque(false);
        button.setToolTipText(tooltip);
        button.setText(label);
        button.setIcon(icon);
        button.setHorizontalAlignment(horizontalAlignment);
        button.setBorder(BorderFactory.createEmptyBorder(2, 2, 2, 2));
        return button;
    }
}
