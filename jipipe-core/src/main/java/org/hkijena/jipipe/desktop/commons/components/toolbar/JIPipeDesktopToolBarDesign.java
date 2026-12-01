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
import org.hkijena.jipipe.utils.ThemeUtils;
import org.hkijena.jipipe.utils.ui.RoundedLineBorder;

import javax.swing.*;
import javax.swing.border.Border;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;

/**
 * The visual design of a {@link JIPipeDesktopToolBar} (work item #1400, round-5 ruling 1): a
 * per-host presentation strategy that is independent of the layout mode (the INLINE solver and
 * the PANEL wrap stay as they are). The design owns
 * <ul>
 *     <li>the toolbar's background and opacity (flat: transparent over the host's background,
 *     island: the theme window background, opaque),</li>
 *     <li>the inter-group spacing the solver folds into the measured group widths (flat: the
 *     11 px separator, island: the chip gap) and the PANEL row's separator or gap entry,</li>
 *     <li>the group container decoration applied to the row entries (flat: none, island: one
 *     chip per group, the drawer chevron stays unboxed), and</li>
 *     <li>the side paddings (flat: none, island: from the toolbar's padding suppliers).</li>
 * </ul>
 * <p>
 * The flat design is the default and reproduces the pre-design rendering exactly, so every
 * existing host and test is unchanged. Island is the main-window design (rounded chips on the
 * window background, adopted by the data viewer window's main toolbar this round).
 * <p>
 * The singleton instances are stateless: the per-toolbar state (the island side paddings) lives
 * on the toolbar itself.
 */
public interface JIPipeDesktopToolBarDesign {

    /**
     * @return the color the toolbar carries as its background (flat: the host's panel
     * background, painted through since the toolbar is not opaque; island: the theme window
     * background)
     */
    Color getBackground(JIPipeDesktopToolBar toolBar);

    /**
     * @return whether the toolbar paints its background
     */
    boolean isOpaque(JIPipeDesktopToolBar toolBar);

    /**
     * @return the base border of the toolbar (the vertical padding, plus the island side
     * paddings read from the toolbar's suppliers on every layout pass). The design is
     * mode-independent: the border does not vary between the INLINE and the PANEL layout
     */
    Border getBorder(JIPipeDesktopToolBar toolBar);

    /**
     * @return the inter-group spacing the solver measurement folds into every group width
     * (the flat separator width, the island chip gap) and the value the PANEL wrap layout
     * sizes its gap entries to. The design is mode-independent
     */
    int interGroupSpacing();

    /**
     * @return the entry that separates row entries in the row: a fresh instance
     * per gap (the flat separator line, the island gap strut). Always non-null for the two
     * built-in designs; the method may return null for a design that decorates the gaps
     * elsewhere
     */
    JComponent createGroupSpacing(JIPipeDesktopToolBar toolBar);

    /**
     * Decorates the row entry of a group for the current design (the island chip around the
     * group's presentation). Flat is a no-op. Island decorates BEFORE the measurement reads
     * the entry's preferred size, so the chip's border and padding fold into the solver budget
     * automatically. The drawer chevron is not a group and stays unboxed.
     *
     * @param toolBar the toolbar
     * @param entry   the row entry (the expanded wrapper or the collapsed menu button)
     */
    void decorateGroupEntry(JIPipeDesktopToolBar toolBar, Component entry);

    /**
     * The flat design: the current default presentation (round-5 ruling 1). Transparent toolbar
     * over the host's background, the 11 px separator line between row entries, the standard
     * height contract, no side paddings.
     */
    class Flat implements JIPipeDesktopToolBarDesign {

        public static final Flat INSTANCE = new Flat();

        @Override
        public Color getBackground(JIPipeDesktopToolBar toolBar) {
            // The historical value the toolbar carried before the design concept existed:
            // the host's panel background (the toolbar is not opaque, so it shows through)
            return UIManager.getColor("Panel.background");
        }

        @Override
        public boolean isOpaque(JIPipeDesktopToolBar toolBar) {
            return false;
        }

        @Override
        public Border getBorder(JIPipeDesktopToolBar toolBar) {
            return BorderFactory.createEmptyBorder(JIPipeDesktopToolBar.VERTICAL_PADDING, 2, JIPipeDesktopToolBar.VERTICAL_PADDING, 2);
        }

        @Override
        public int interGroupSpacing() {
            return JIPipeDesktopToolBar.GROUP_SEPARATOR_WIDTH;
        }

        @Override
        public JComponent createGroupSpacing(JIPipeDesktopToolBar toolBar) {
            return JIPipeDesktopToolBar.createGroupSeparator();
        }

        @Override
        public void decorateGroupEntry(JIPipeDesktopToolBar toolBar, Component entry) {
            // The flat design renders the row entries as-is
        }
    }

    /**
     * The island design for main window toolbars (round-5 ruling 1): the toolbar paints the
     * theme window background and every group renders as one chip, a rounded line in the theme
     * border color around the group's items with a small inner padding, separated by a fixed
     * gap instead of separator lines. The drawer chevron stays unboxed. The side paddings
     * (the approved mockup's "Invis. Spacer" regions) come from the toolbar's padding
     * suppliers, so a host can span the content area between its dock columns.
     * <p>
     * All constants are convention and mockup values, never text-derived.
     */
    class Island implements JIPipeDesktopToolBarDesign {

        public static final Island INSTANCE = new Island();

        /**
         * The chip border's line width (the control border's rounded line)
         */
        static final int BORDER = 1;

        /**
         * The chip border's corner size (arc 5, the control border's rounded line). Shared
         * by the chip border and {@link #CHIP_INSET}, so the inset tracks the chip geometry
         * by construction
         */
        static final int CORNER_SIZE = 5;

        /**
         * The chip's inner padding (pure gap)
         */
        static final int INNER_PADDING = 3;

        /**
         * The per-side inset the chip border occupies: {@code RoundedLineBorder} reports
         * {@code Math.max(lineSize, cornerSize)}, so the 1 px line with the arc 5 rounded
         * corners reserves 5 px per side, not the 1 px line. The chip's definite height
         * ({@link #chipInset()}) sources the per-side inset from this value, so the row
         * height always matches the border's real geometry
         */
        static final int CHIP_INSET = Math.max(BORDER, CORNER_SIZE);

        /**
         * The gap between chips: the island's inter-group spacing (the flat 11 px separator's
         * island counterpart). Package-private: the design test pins the solver-budget/gap
         * coupling through it.
         */
        static final int GAP = 6;

        /**
         * @return the chip's per-side inset: the border's reserved space plus the inner
         * padding, sourced from {@link #CHIP_INSET} so the definite height matches the
         * border's real geometry (a chip around the 25 px standard control height is
         * 25 + 2 x (5 + 3) = 41 px tall)
         */
        static int chipInset() {
            return CHIP_INSET + INNER_PADDING;
        }

        @Override
        public Color getBackground(JIPipeDesktopToolBar toolBar) {
            return ThemeUtils.getCurrentStyle().getWindowBackground();
        }

        @Override
        public boolean isOpaque(JIPipeDesktopToolBar toolBar) {
            return true;
        }

        @Override
        public Border getBorder(JIPipeDesktopToolBar toolBar) {
            // The side paddings are re-read from the suppliers on every layout pass; the
            // supplier change listener only forces a re-layout, it does not cache values
            return BorderFactory.createEmptyBorder(JIPipeDesktopToolBar.VERTICAL_PADDING,
                    toolBar.getLeftPadding(), JIPipeDesktopToolBar.VERTICAL_PADDING, toolBar.getRightPadding());
        }

        @Override
        public int interGroupSpacing() {
            return GAP;
        }

        @Override
        public JComponent createGroupSpacing(JIPipeDesktopToolBar toolBar) {
            // The chip gap: a deterministic panel with a fixed width of {@link #GAP}. The
            // maximum height is unbounded so the INLINE BoxLayout row stretches it to the
            // row height, like the flat separator
            JPanel gap = new JPanel();
            gap.setOpaque(false);
            gap.setPreferredSize(new Dimension(GAP, 1));
            gap.setMaximumSize(new Dimension(GAP, Integer.MAX_VALUE));
            return gap;
        }

        @Override
        public void decorateGroupEntry(JIPipeDesktopToolBar toolBar, Component entry) {
            if (entry instanceof JPanel panel) {
                // The expanded wrapper: a chip around the group's items. The zoom control
                // hosted directly in this island group sheds its own control border: the chip
                // is the border there. The round-4 control border is createControlBorder()
                // (the visible line, which the chip now supplies) plus an empty(2,3,2,3) inner
                // padding; only the line is shed, the padding stays, because the control's
                // inner buttons (zoom-out, status, zoom-in) rely on those insets for their
                // spacing - dropping them leaves the status text colliding with the zoom-in
                // button and the glyphs cramped. The control is also made non-opaque so its
                // plain white panel background does not show inside the chip (the mockup
                // shows a uniform chip interior); this is safe for the layout because every
                // inner button is already non-opaque (the flat convention), so the panel's
                // opacity only affects its own background paint. The component's default
                // border and background are untouched for every other host; the sharing
                // constraint is the border's: no zoom control instance is shared between
                // toolbars, so each adoption site constructs its own
                for (Component child : panel.getComponents()) {
                    if (child instanceof JIPipeDesktopZoomControlUI zoomControl) {
                        zoomControl.setBorder(BorderFactory.createEmptyBorder(2, 3, 2, 3));
                        zoomControl.setOpaque(false);
                    }
                }
            }
            // The chip is the group's own border, not a wrapper: both presentations (the
            // expanded wrapper and the collapsed menu button, cached or fresh) are the row
            // entries. The chip replaces the entry's previous border on every decoration,
            // so the cached expanded wrapper (re-decorated on every layout pass) does not
            // stack a chip around the chip, and the collapsed button's own 3 px border is
            // replaced by the chip's inner padding (the mockup chip: border plus padding,
            // no double padding)
            if (entry instanceof JComponent component) {
                component.setBorder(createChipBorder());
            }
        }

        /**
         * @return the chip border: a 1 px rounded line in the theme border color (arc
         * {@value #CORNER_SIZE}, the control border's rounded line) plus the 3 px inner
         * padding
         */
        private Border createChipBorder() {
            return BorderFactory.createCompoundBorder(
                    new RoundedLineBorder(ThemeUtils.getCurrentStyle().getBorderColor(), BORDER, CORNER_SIZE),
                    BorderFactory.createEmptyBorder(INNER_PADDING, INNER_PADDING, INNER_PADDING, INNER_PADDING));
        }
    }
}
