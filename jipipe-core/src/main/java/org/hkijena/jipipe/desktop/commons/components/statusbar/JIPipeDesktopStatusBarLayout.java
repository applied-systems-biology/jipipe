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

package org.hkijena.jipipe.desktop.commons.components.statusbar;

import org.hkijena.jipipe.utils.StringUtils;

import javax.swing.*;
import java.awt.*;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/**
 * Adaptive layout for the status bar (issue #1482): the status message is
 * ellipsized instead of pushing the right-hand controls (author, AI item,
 * memory meter, and their notification bubbles) off-screen, and the text of
 * the collapsible controls degrades to icon-only when the message would
 * become too small.
 * <p>
 * Roles are assigned via layout constraints when adding a component:
 * {@link #MESSAGE} for the status message label, {@link #COLLAPSIBLE} for
 * controls that can render icon-only (JButton), and {@code null} for fixed
 * items (they keep their preferred width; left items are packed from the
 * left, right items from the right edge). All sizes are measured from the
 * components themselves; the degrade decision comes from the pure
 * {@link JIPipeDesktopStatusBarLayoutSolver}.
 * <p>
 * The full message text is set via {@link #setMessageText(String)}; the
 * ellipsized text is applied to the label during layout and the full text
 * stays available as the label's tooltip.
 */
public class JIPipeDesktopStatusBarLayout implements LayoutManager2 {

    /**
     * Constraint for the status message label (ellipsized as needed).
     */
    public static final String MESSAGE = "message";

    /**
     * Constraint for collapsible controls (degrade to icon-only as needed).
     */
    public static final String COLLAPSIBLE = "collapsible";

    /**
     * The width the message should keep before collapsible controls degrade
     * to icon-only. This is a layout policy floor, not a text-derived size.
     */
    private static final int MESSAGE_FLOOR = 32;

    private final List<Component> ordered = new ArrayList<>();
    private final Map<Component, Object> constraints = new IdentityHashMap<>();
    private final Map<Component, String> storedTexts = new IdentityHashMap<>();
    private final Map<Component, Boolean> collapsed = new IdentityHashMap<>();
    private Component messageComponent;
    private String messageFullText = "";
    private boolean relayouting;

    /**
     * Sets the full status message. The label renders the ellipsized form as
     * needed; the full text remains available as the tooltip.
     *
     * @param text the full message text
     */
    public void setMessageText(String text) {
        messageFullText = text == null ? "" : text;
        if (messageComponent instanceof JComponent) {
            ((JComponent) messageComponent).setToolTipText(messageFullText);
        }
    }

    /**
     * The full status message (never ellipsized).
     *
     * @return the full message text
     */
    public String getMessageText() {
        return messageFullText;
    }

    @Override
    public void addLayoutComponent(Component comp, Object constraints) {
        if (ordered.contains(comp)) {
            throw new IllegalArgumentException("Component is already part of the status bar layout");
        }
        ordered.add(comp);
        this.constraints.put(comp, constraints);
        if (MESSAGE.equals(constraints)) {
            messageComponent = comp;
            if (comp instanceof JLabel) {
                // Adopt the current text as the initial full message
                messageFullText = ((JLabel) comp).getText();
                ((JComponent) comp).setToolTipText(messageFullText);
            }
        } else if (COLLAPSIBLE.equals(constraints)) {
            collapsed.put(comp, Boolean.FALSE);
        }
    }

    @Override
    public void removeLayoutComponent(Component comp) {
        restoreText(comp);
        ordered.remove(comp);
        constraints.remove(comp);
        storedTexts.remove(comp);
        collapsed.remove(comp);
        if (comp == messageComponent) {
            messageComponent = null;
        }
    }

    @Override
    public void layoutContainer(Container parent) {
        if (relayouting) {
            return;
        }
        relayouting = true;
        try {
            relayout(parent);
        } finally {
            relayouting = false;
        }
    }

    private void relayout(Container parent) {
        Insets insets = parent.getInsets();
        int availableWidth = parent.getWidth() - insets.left - insets.right;
        int height = parent.getHeight() - insets.top - insets.bottom;

        List<Component> leftFixed = new ArrayList<>();
        List<Component> rightSide = new ArrayList<>();
        List<Component> rightCollapsibles = new ArrayList<>();
        boolean messageSeen = false;
        for (Component component : ordered) {
            if (!component.isVisible()) {
                continue;
            }
            Object role = constraints.get(component);
            if (MESSAGE.equals(role)) {
                messageSeen = true;
            } else if (COLLAPSIBLE.equals(role) && messageSeen) {
                rightCollapsibles.add(component);
                rightSide.add(component);
            } else if (messageSeen) {
                rightSide.add(component);
            } else {
                leftFixed.add(component);
            }
        }

        // Measure everything: fixed items at preferred size, collapsibles in
        // both presentations (the expanded width uses the stored full text)
        int leftFixedWidth = 0;
        for (Component component : leftFixed) {
            leftFixedWidth += component.getPreferredSize().width;
        }
        Map<Component, Integer> rightWidths = new IdentityHashMap<>();
        int rightFixedWidth = 0;
        for (Component component : rightSide) {
            if (!rightCollapsibles.contains(component)) {
                int width = component.getPreferredSize().width;
                rightWidths.put(component, width);
                rightFixedWidth += width;
            }
        }

        List<JIPipeDesktopStatusBarLayoutSolver.CollapsibleItem> items = new ArrayList<>();
        Map<Component, Integer> expandedWidths = new IdentityHashMap<>();
        Map<Component, Integer> collapsedWidths = new IdentityHashMap<>();
        for (Component component : rightCollapsibles) {
            String expandedText = storedTexts.getOrDefault(component, getText(component));
            measureWithText(component, expandedText);
            int expandedWidth = component.getPreferredSize().width;
            measureWithText(component, "");
            int collapsedWidth = component.getPreferredSize().width;
            measureWithText(component, expandedText);
            expandedWidths.put(component, expandedWidth);
            collapsedWidths.put(component, collapsedWidth);
            items.add(new JIPipeDesktopStatusBarLayoutSolver.CollapsibleItem(items.size(), expandedWidth, collapsedWidth));
        }

        int fullMessageWidth = 0;
        if (messageComponent != null) {
            measureWithText(messageComponent, messageFullText);
            fullMessageWidth = messageComponent.getPreferredSize().width;
        }

        JIPipeDesktopStatusBarLayoutSolver.Solution solution = JIPipeDesktopStatusBarLayoutSolver.solve(
                availableWidth,
                leftFixedWidth + rightFixedWidth,
                fullMessageWidth,
                items,
                MESSAGE_FLOOR);

        // Apply the solved collapse states
        for (int i = 0; i < rightCollapsibles.size(); i++) {
            Component component = rightCollapsibles.get(i);
            boolean shouldCollapse = solution.collapsedIndexes().contains(i);
            boolean wasCollapsed = collapsed.getOrDefault(component, Boolean.FALSE);
            if (shouldCollapse && !wasCollapsed) {
                storedTexts.put(component, getText(component));
                collapsed.put(component, Boolean.TRUE);
                applyText(component, "");
            } else if (shouldCollapse) {
                // The measurement pass restored the expanded text
                applyText(component, "");
            } else if (!shouldCollapse && wasCollapsed) {
                restoreText(component);
            }
        }

        // Apply the message text
        if (messageComponent instanceof JLabel) {
            JLabel label = (JLabel) messageComponent;
            String text;
            if (solution.messageWidth() >= fullMessageWidth) {
                text = messageFullText;
            } else {
                text = StringUtils.limitWithEllipsis(messageFullText, Math.max(solution.messageWidth(), 1),
                        label.getFontMetrics(label.getFont()));
            }
            if (!text.equals(label.getText())) {
                label.setText(text);
            }
        }

        // Place the components: left fixed from the left edge, then the
        // message, then the right side from the right edge. The right side is
        // placed in reverse bar order, so the on-screen order always matches
        // the child order (collapsible and anchored items interleaved as added)
        int y = insets.top;
        int x = insets.left;
        for (Component component : leftFixed) {
            Dimension size = component.getPreferredSize();
            component.setBounds(x, y, size.width, height);
            x += size.width;
        }
        if (messageComponent != null) {
            messageComponent.setBounds(x, y, solution.messageWidth(), height);
        }
        x = parent.getWidth() - insets.right;
        for (int i = rightSide.size() - 1; i >= 0; i--) {
            Component component = rightSide.get(i);
            int width;
            if (rightCollapsibles.contains(component)) {
                width = Boolean.TRUE.equals(collapsed.get(component))
                        ? collapsedWidths.get(component)
                        : expandedWidths.get(component);
            } else {
                width = rightWidths.get(component);
            }
            x -= width;
            component.setBounds(x, y, width, height);
        }
    }

    private String getText(Component component) {
        if (component instanceof JButton) {
            return ((JButton) component).getText();
        }
        if (component instanceof JLabel) {
            return ((JLabel) component).getText();
        }
        return "";
    }

    private void applyText(Component component, String text) {
        if (component instanceof JButton) {
            ((JButton) component).setText(text);
        } else if (component instanceof JLabel) {
            ((JLabel) component).setText(text);
        }
    }

    private void restoreText(Component component) {
        String stored = storedTexts.remove(component);
        if (stored != null) {
            applyText(component, stored);
        }
        collapsed.put(component, Boolean.FALSE);
    }

    private void measureWithText(Component component, String text) {
        String previous = getText(component);
        if (!previous.equals(text)) {
            applyText(component, text);
        }
    }

    @Override
    public Dimension preferredLayoutSize(Container parent) {
        Insets insets = parent.getInsets();
        int width = insets.left + insets.right;
        int height = insets.top + insets.bottom;
        for (Component component : ordered) {
            if (!component.isVisible()) {
                continue;
            }
            Dimension size = component.getPreferredSize();
            width += size.width;
            height = Math.max(height, size.height + insets.top + insets.bottom);
        }
        return new Dimension(width, height);
    }

    @Override
    public Dimension minimumLayoutSize(Container parent) {
        Insets insets = parent.getInsets();
        int width = insets.left + insets.right;
        int height = insets.top + insets.bottom;
        for (Component component : ordered) {
            if (!component.isVisible()) {
                continue;
            }
            Object role = constraints.get(component);
            Dimension size;
            if (COLLAPSIBLE.equals(role)) {
                String expanded = storedTexts.getOrDefault(component, getText(component));
                measureWithText(component, "");
                size = component.getPreferredSize();
                measureWithText(component, expanded);
            } else if (MESSAGE.equals(role)) {
                size = new Dimension(0, component.getPreferredSize().height);
            } else {
                size = component.getPreferredSize();
            }
            width += size.width;
            height = Math.max(height, size.height + insets.top + insets.bottom);
        }
        return new Dimension(width, height);
    }

    @Override
    public Dimension maximumLayoutSize(Container parent) {
        return new Dimension(Integer.MAX_VALUE, preferredLayoutSize(parent).height);
    }

    @Override
    public float getLayoutAlignmentX(Container target) {
        return 0.5f;
    }

    @Override
    public float getLayoutAlignmentY(Container target) {
        return 0.5f;
    }

    @Override
    public void invalidateLayout(Container target) {
        // Everything is measured on each layout pass
    }

    @Override
    public void addLayoutComponent(String name, Component comp) {
        addLayoutComponent(comp, name);
    }
}
