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

package org.hkijena.jipipe.desktop.app.settings.ai;

import org.hkijena.jipipe.utils.ThemeUtils;
import org.hkijena.jipipe.utils.UIUtils;

import javax.swing.*;
import java.awt.*;

/**
 * One row of the AI store's agent list: the agent's name with its meta
 * (inline after the name) on the left, a status chip and an optional action
 * button on the right.
 * <p>
 * The row is self-contained (its state, text and action are all plain values)
 * so the same component is reused by the AI chat's agent picker (ACP client
 * panel plan, Task 11). The four states are derived by the caller from the
 * agent candidate's provider kind and installability:
 * <ul>
 * <li>{@link State#READY} (the provider is present)</li>
 * <li>{@link State#SIGN_IN_REQUIRED} (present after the user's sign-in step;
 *     an installable provider that still needs setup)</li>
 * <li>{@link State#NOT_INSTALLED} (no provider, or an installable hint)</li>
 * <li>{@link State#CUSTOM} (a user-defined launch config, not from the
 *     catalog: a {@code custom:} provider kind)</li>
 * </ul>
 * <p>
 * The chip is sized by its own text (measured through {@link FontMetrics}),
 * so no text dimension is assumed.
 */
public class JIPipeDesktopAgentListItem extends JPanel {

    /**
     * The display states of an agent row. The chip color is a theme
     * semantic color pair (foreground + background, both from the style),
     * read at paint time so a theme change repaints the row.
     */
    public enum State {
        READY("Ready"),
        SIGN_IN_REQUIRED("Sign-in required"),
        NOT_INSTALLED("Not installed"),
        CUSTOM("Custom");

        private final String label;

        State(String label) {
            this.label = label;
        }

        /**
         * @return the chip text for this state
         */
        public String getLabel() {
            return label;
        }

        /**
         * @return the chip's foreground (semantic) color for the current theme
         */
        public Color getChipColor() {
            switch (this) {
                case READY:
                    return ThemeUtils.getCurrentStyle().getSuccessColor();
                case SIGN_IN_REQUIRED:
                    return ThemeUtils.getCurrentStyle().getWarningColor();
                case NOT_INSTALLED:
                    return UIManager.getColor("Label.disabledForeground");
                case CUSTOM:
                default:
                    return ThemeUtils.getCurrentStyle().getInfoColor();
            }
        }

        /**
         * @return the chip's background: the theme's semantic background for
         *         this state (a neutral disabled tint for the gray states)
         */
        public Color getChipBackground() {
            switch (this) {
                case READY:
                    return ThemeUtils.getCurrentStyle().getSuccessBackground();
                case SIGN_IN_REQUIRED:
                    return ThemeUtils.getCurrentStyle().getWarningBackground();
                case NOT_INSTALLED:
                    return ThemeUtils.getCurrentStyle().getButtonDisabledBackground();
                case CUSTOM:
                default:
                    return ThemeUtils.getCurrentStyle().getInfoBackground();
            }
        }
    }

    private final JLabel name;
    private final JLabel meta;
    /** The status chip, or null when the row shows its state through the button only. */
    private final Chip chip;

    /**
     * Creates an agent row.
     *
     * @param name          the agent's display name
     * @param meta          the meta line (vendor, "provides acp:agent", ...),
     *                      may be null
     * @param state         the row's display state (drives the chip)
     * @param actionLabel   the action button's text, or null for no button
     * @param action        the action button's handler, or null for no button
     */
    public JIPipeDesktopAgentListItem(String name, String meta, State state,
                                      String actionLabel, Runnable action) {
        this(name, meta, state, actionLabel, action, true);
    }

    /**
     * Creates an agent row with or without the status chip. A row whose
     * action button already states the situation (Uninstall, Install,
     * Unavailable) passes false: the chip would repeat the button.
     *
     * @param name          the agent's display name
     * @param meta          the meta line (vendor, "provides acp:agent", ...),
     *                      may be null
     * @param state         the row's display state (drives the chip when shown)
     * @param actionLabel   the action button's text, or null for no button
     * @param action        the action button's handler, or null for no button
     * @param showChip      whether to render the status chip
     */
    public JIPipeDesktopAgentListItem(String name, String meta, State state,
                                      String actionLabel, Runnable action, boolean showChip) {
        super(new BorderLayout(8, 0));
        setOpaque(false);
        setBorder(UIUtils.createEmptyBorder(6));

        this.name = new JLabel(name);
        this.name.setFont(this.name.getFont().deriveFont(Font.BOLD));
        this.meta = new JLabel(meta == null ? "" : meta);
        this.meta.setForeground(UIManager.getColor("Label.disabledForeground"));
        // The meta renders INLINE after the name (a version next to an agent
        // name), not stacked below it: a stacked second line starts at the
        // row's left edge (under the icon) instead of in line with the name.
        JPanel left = new JPanel();
        left.setLayout(new BoxLayout(left, BoxLayout.X_AXIS));
        left.setOpaque(false);
        left.add(this.name);
        if (this.meta.getText() != null && !this.meta.getText().isEmpty()) {
            left.add(Box.createHorizontalStrut(6));
            left.add(this.meta);
        }
        add(left, BorderLayout.WEST);

        JPanel right = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        right.setOpaque(false);
        if (showChip) {
            this.chip = new Chip(state);
            right.add(chip);
        } else {
            // The button alone carries the row's state (the store page's
            // Uninstall/Install/Unavailable); a chip would repeat it.
            this.chip = null;
        }
        if (actionLabel != null) {
            // A null action renders a DISABLED button with the label: the row
            // states its situation ("Unavailable") without offering a dead
            // action.
            JButton button = UIUtils.createButton(actionLabel, null, action != null ? action : () -> {
            });
            button.setEnabled(action != null);
            right.add(button);
        }
        add(right, BorderLayout.EAST);
    }

    /**
     * Sets the agent's icon: rendered left of the bold name label. A null
     * icon clears it. The icon can be swapped in after the row was built (an
     * agent's icon that only arrives from the background fetch), so callers
     * do not have to rebuild the row to show it.
     *
     * @param icon the icon, may be null (clears the icon)
     */
    public void setIcon(Icon icon) {
        this.name.setIcon(icon);
    }

    /**
     * The row never stretches vertically: the rows sit in BoxLayout
     * Y_AXIS columns (the agent picker's row stack), which grows components
     * to fill the container. Capping the height at the preferred height
     * keeps each row at its measured height and leaves the extra space below
     * the last row; the width stays unbounded so the row still fills its
     * container horizontally.
     */
    @Override
    public Dimension getMaximumSize() {
        return new Dimension(Integer.MAX_VALUE, getPreferredSize().height);
    }

    /**
     * A measured status chip: the state's label on the theme's semantic
     * background for that state. The chip is measured to the text in
     * {@link #paintComponent}, so it never assumes a text width.
     */
    static final class Chip extends JComponent {
        private final State state;
        private final Color foreground;
        private final Color background;

        Chip(State state) {
            this.state = state;
            this.foreground = state.getChipColor();
            this.background = state.getChipBackground();
            setToolTipText(state.getLabel());
        }

        @Override
        public Dimension getPreferredSize() {
            FontMetrics fm = getFontMetrics(getFont());
            int textWidth = fm.stringWidth(state.getLabel());
            // Pure gaps around the measured text (no assumed text size): 8 px
            // horizontal and 2 px vertical inset on each side.
            int width = textWidth + 16;
            int height = fm.getHeight() + 4;
            return new Dimension(width, height);
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setColor(background);
            int arc = getHeight() - 1;
            g2.fillRoundRect(0, 0, getWidth() - 1, getHeight() - 1, arc, arc);
            g2.setColor(foreground);
            g2.setFont(getFont());
            FontMetrics fm = g2.getFontMetrics();
            int textX = (getWidth() - fm.stringWidth(state.getLabel())) / 2;
            int textY = (getHeight() - fm.getHeight()) / 2 + fm.getAscent();
            g2.drawString(state.getLabel(), textX, textY);
            g2.dispose();
        }
    }
}
