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

import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.utils.UIUtils;

import javax.swing.*;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

import static org.hkijena.jipipe.desktop.commons.components.toolbar.JIPipeDesktopToolBarSolver.Tier;

/**
 * An item of the {@link JIPipeDesktopToolBar} that wraps one or more buttons.
 * <p>
 * The static factory methods create the managed types of the toolbar: a button, a button with
 * a popup menu, a toggle button, a check box, an icon-only toggle, a combo box, an indicator
 * (non-interactive status control), and a labelled control (an inline label plus one control).
 * Existing live controls are wrapped by their matching factory.
 * <p>
 * Every managed control is normalized to the standard control height
 * ({@link #standardControlHeight()}, measured, never assumed): controls shorter than the
 * standard are raised to it, and the row height is the standard plus the row's vertical
 * padding, so every toolbar row is uniform. Controls taller than the standard are not
 * expected because every managed type is in the reference set.
 * <p>
 * Action buttons render icon-only on every surface; the label is carried as data on the
 * wrapper ({@link #getLabel()}) and appears only in menu mode (popup rows). An action created
 * with a null icon falls back to inline text.
 * <p>
 * The component-taking constructors are package-private: the managed factories above are the
 * only way to create an action, and every managed control is normalized to the standard
 * control height, so each toolbar row has a definite height.
 */
public class JIPipeDesktopToolBarAction extends JIPipeDesktopToolBar.Item {

    /**
     * The label of the action, carried as data for the menu-mode surfaces (the collapsed group
     * button, the collapsed-menu popup rows, and the drawer rows). Null when the action has no
     * label of its own (for example the icon toggle); existing-control factories read it from
     * the control's text or tooltip.
     */
    private String label;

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

    /**
     * Wraps a single component. Package-private: use the managed factories above, which
     * normalize the control to the standard control height.
     *
     * @param component the component
     */
    JIPipeDesktopToolBarAction(Component component) {
        super(component);
    }

    /**
     * Wraps a single component with a popup menu. Package-private: use the managed factories
     * above, which normalize the control to the standard control height.
     *
     * @param component   the component
     * @param popupMenu   the popup menu
     */
    JIPipeDesktopToolBarAction(Component component, JPopupMenu popupMenu) {
        super(component);
        setPopupMenu(popupMenu);
    }

    /**
     * Wraps several components. Package-private: use the managed factories above, which
     * normalize the controls to the standard control height.
     *
     * @param components the components
     */
    JIPipeDesktopToolBarAction(List<Component> components) {
        super(components);
    }

    /**
     * @return the label of the action, carried as data for the menu-mode surfaces. May be null
     * or blank; the popup rendering then falls back to the button text and tooltip.
     */
    String getLabel() {
        return label;
    }

    /**
     * Creates a flat button that runs the given action. The button renders icon-only; the
     * label is carried as data. A null icon falls back to the inline label text.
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
        return managed(label, button);
    }

    /**
     * Creates a flat button with a popup menu built from the given items. Null items become
     * separators. The button renders the icon plus a small caret (one composite icon); with a
     * null icon it falls back to the inline label text.
     *
     * @param label     the label
     * @param tooltip   the tooltip
     * @param icon      the icon
     * @param menuItems the menu items
     * @return the action item
     */
    public static JIPipeDesktopToolBarAction menuButton(String label, String tooltip, Icon icon, Component... menuItems) {
        JButton button = styleFlatButton(new JButton(), label, tooltip, withCaret(icon), SwingConstants.LEFT);

        JPopupMenu menu = UIUtils.addPopupMenuToButton(button);
        for (Component item : menuItems) {
            if (item == null) {
                menu.addSeparator();
            } else {
                menu.add(item);
            }
        }
        JIPipeDesktopToolBarAction action = managed(label, button);
        action.setPopupMenu(menu);
        return action;
    }

    /**
     * Creates a flat toggle button. The button renders icon-only; the label is carried as
     * data. A null icon falls back to the inline label text.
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
        return managed(label, button);
    }

    /**
     * Creates a flat check box. The check box keeps its natural text alignment and its inline
     * label (a bare check box is unreadable).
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
        return managed(label, check);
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
        return managed(null, button);
    }

    /**
     * Wraps a live combo box as a managed item. The combo keeps its own tooltip; the popup
     * rendering disassembles it into selectable rows.
     *
     * @param existing the live combo box
     * @return the action item
     */
    public static JIPipeDesktopToolBarAction comboBox(JComboBox<?> existing) {
        return existingControl(existing);
    }

    /**
     * Creates a flat indicator: a non-interactive status control (for example Row N/M) that
     * carries text and tooltip but no action. Consumers may attach their own popup to the
     * live button. Indicators are status controls, not actions: if a group containing one is
     * mirrored into a popup, the indicator renders as a clickable row that does nothing, so
     * do not add indicators to groups that can collapse or appear in the drawer.
     *
     * @param text    the text
     * @param tooltip the tooltip
     * @return the action item
     */
    public static JIPipeDesktopToolBarAction indicator(String text, String tooltip) {
        JButton button = styleFlatButton(new JButton(), text, tooltip, null, SwingConstants.LEFT);
        return managed(text, button);
    }

    /**
     * Wraps a live status button (for example the zoom status button) as a managed indicator.
     * The button keeps its text, tooltip, and popup; the label is read from the control. Like
     * every indicator it is a status display, not an action, so do not add it to groups that
     * can collapse or appear in the drawer, where it would mirror as a clickable row that
     * does nothing.
     *
     * @param existing the live status button
     * @return the action item
     */
    public static JIPipeDesktopToolBarAction indicator(JButton existing) {
        return existingControl(existing);
    }

    /**
     * Wraps a live toggle button as a managed item. The label is read from the control.
     *
     * @param existing the live toggle button
     * @return the action item
     */
    public static JIPipeDesktopToolBarAction toggle(JToggleButton existing) {
        return existingControl(existing);
    }

    /**
     * Wraps a live check box as a managed item. The label is read from the control.
     *
     * @param existing the live check box
     * @return the action item
     */
    public static JIPipeDesktopToolBarAction checkBox(JCheckBox existing) {
        return existingControl(existing);
    }

    /**
     * Wraps one control with an inline label that names the control (for example Size, FPS,
     * Mask color). The label stays visible inline: it names a control, not an action.
     *
     * @param label   the label of the control
     * @param control the control
     * @return the action item
     */
    public static JIPipeDesktopToolBarAction labeledControl(String label, JComponent control) {
        return managed(label, UIUtils.boxHorizontal(new JLabel(label), control));
    }

    /**
     * Applies the standard flat small-button presentation to a button: non-opaque, tooltip,
     * icon, text alignment, and the flat 2 px border. Icon-only rendering: the label is not
     * set as text when an icon exists (the action wrapper carries it as data); a null icon
     * falls back to the inline label text.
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
        button.setText(icon != null ? null : label);
        button.setIcon(icon);
        button.setHorizontalAlignment(horizontalAlignment);
        button.setBorder(BorderFactory.createEmptyBorder(2, 2, 2, 2));
        return button;
    }

    /**
     * Finishes a managed action created by a factory: stores the label as data and normalizes
     * the control to the standard height.
     *
     * @param label    the label
     * @param control  the created control
     * @return the action item
     */
    private static JIPipeDesktopToolBarAction managed(String label, JComponent control) {
        JIPipeDesktopToolBarAction action = new JIPipeDesktopToolBarAction(control);
        action.label = label;
        // The label doubles as the control's accessible name: wrapping an already managed
        // control again (a factory product handed into its existing-control factory) reads
        // the short name back instead of falling to the tooltip sentence
        control.getAccessibleContext().setAccessibleName(label);
        normalizeHeight(control);
        return action;
    }

    /**
     * Wraps a live control as a managed action: the label is read from the control and the
     * control is normalized to the standard height. The control keeps its own tooltip.
     *
     * @param control the live control
     * @return the action item
     */
    private static JIPipeDesktopToolBarAction existingControl(JComponent control) {
        JIPipeDesktopToolBarAction action = new JIPipeDesktopToolBarAction(control);
        action.label = controlLabel(control);
        control.getAccessibleContext().setAccessibleName(action.label);
        normalizeHeight(control);
        return action;
    }

    /**
     * @return the label of a live control: its text, then its accessible name when non-blank
     * (factory products carry their label there, so a re-wrapped icon-only control gets its
     * short name back instead of its tooltip sentence), then its tooltip
     */
    private static String controlLabel(JComponent control) {
        if (control instanceof AbstractButton button) {
            String text = button.getText();
            if (text != null && !text.isBlank()) {
                return text;
            }
        }
        String accessibleName = control.getAccessibleContext().getAccessibleName();
        if (accessibleName != null && !accessibleName.isBlank()) {
            return accessibleName;
        }
        return control.getToolTipText();
    }

    /**
     * Composes the menu button icon: the source icon with the small caret-down icon painted
     * to its right (the 2 px gap is a pure gap). The composite is sized from the two icons
     * only: its height is the maximum of both icon heights, and each icon is centered
     * vertically. A null source icon yields null (the action falls back to its inline label
     * text); a missing caret resource leaves the source icon unchanged.
     *
     * @param icon the source icon
     * @return the composite icon, or null when there is no source icon
     */
    private static Icon withCaret(Icon icon) {
        if (icon == null) {
            return null;
        }
        Icon caret = JIPipe.RESOURCES.getIcon16("actions/caret-down.png");
        if (caret == null || caret.getIconWidth() <= 0) {
            return icon;
        }
        int gap = 2;
        int height = Math.max(icon.getIconHeight(), caret.getIconHeight());
        int iconOffsetY = (height - icon.getIconHeight()) / 2;
        int caretX = icon.getIconWidth() + gap;
        int caretOffsetY = (height - caret.getIconHeight()) / 2;
        return new Icon() {
            @Override
            public void paintIcon(Component c, Graphics g, int x, int y) {
                icon.paintIcon(c, g, x, y + iconOffsetY);
                caret.paintIcon(c, g, x + caretX, y + caretOffsetY);
            }

            @Override
            public int getIconWidth() {
                return icon.getIconWidth() + gap + caret.getIconWidth();
            }

            @Override
            public int getIconHeight() {
                return height;
            }
        };
    }

    /**
     * Raises the preferred height of controls shorter than the standard control height to it
     * (the width is untouched). The row height is the standard plus the row's vertical
     * padding, and controls taller than the standard are not expected because every managed
     * type is in the reference set.
     *
     * @param control the control to normalize
     */
    static void normalizeHeight(JComponent control) {
        int standard = standardControlHeight();
        Dimension preferred = control.getPreferredSize();
        if (preferred.height < standard) {
            control.setPreferredSize(new Dimension(preferred.width, standard));
        }
    }

    /**
     * @return the standard control height: the maximum preferred height over the reference
     * set (flat icon button, text-bearing collapsed-menu button, combo box, spinner, check
     * box), measured once against the current font and look and feel
     */
    static int standardControlHeight() {
        return StandardHeightHolder.VALUE;
    }

    private static int measureStandardControlHeight() {
        Icon icon = new ImageIcon(new BufferedImage(16, 16, BufferedImage.TYPE_INT_ARGB));
        List<JComponent> referenceSet = new ArrayList<>();

        // The flat icon button of the row (the flat 2 px empty border)
        referenceSet.add(styleFlatButton(new JButton(), null, null, icon, SwingConstants.LEFT));

        // A text-bearing collapsed-menu button (same presentation as the group's button)
        JButton collapsedMenuButton = new JButton();
        collapsedMenuButton.setOpaque(false);
        collapsedMenuButton.setText("Menu");
        Icon caret = JIPipe.RESOURCES.getIcon16("actions/caret-down.png");
        if (caret != null && caret.getIconWidth() > 0) {
            collapsedMenuButton.setIcon(caret);
        }
        collapsedMenuButton.setBorder(BorderFactory.createEmptyBorder(2, 2, 2, 2));
        referenceSet.add(collapsedMenuButton);

        referenceSet.add(new JComboBox<String>());
        referenceSet.add(new JSpinner());
        referenceSet.add(new JCheckBox("Check"));

        int height = 0;
        for (JComponent component : referenceSet) {
            height = Math.max(height, component.getPreferredSize().height);
        }
        return height;
    }

    /**
     * Lazily measures the standard control height once per JVM (thread-safe by class
     * initialization).
     */
    private static final class StandardHeightHolder {
        private static final int VALUE = measureStandardControlHeight();
    }
}
