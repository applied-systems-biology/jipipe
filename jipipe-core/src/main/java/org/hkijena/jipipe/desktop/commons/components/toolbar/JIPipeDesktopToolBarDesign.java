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
 *     <li>the definite inner row height of INLINE mode (flat: the standard control height,
 *     island: the tallest chip, content plus the chip's per-side inset),</li>
 *     <li>the group container decoration applied to the row entries (flat: none, island: one
 *     chip per group, the drawer chevron stays unboxed), and</li>
 *     <li>the side paddings (flat: none, island: the fixed {@code SIDE_PADDING} constant).</li>
 * </ul>
 * <p>
 * The flat design is the default and reproduces the pre-design rendering exactly, so every
 * existing host and test is unchanged. Island is the main-window design (rounded chips on the
 * window background, adopted by the data viewer window's main toolbar this round).
 * <p>
 * The singleton instances are stateless and carry only fixed design constants (the island's
 * {@code SIDE_PADDING}, chip geometry, and gap), so they are shared freely across toolbars.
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
     * @return the base border of the toolbar (the vertical padding, plus the island's fixed
     * {@code SIDE_PADDING} on both sides). The design is mode-independent: the border does not
     * vary between the INLINE and the PANEL layout
     */
    Border getBorder(JIPipeDesktopToolBar toolBar);

    /**
     * @return the inter-group spacing the solver measurement folds into every group width
     * (the flat separator width, the island chip gap) and the value the PANEL wrap layout
     * sizes its gap entries to. The design is mode-independent
     */
    int interGroupSpacing();

    /**
     * The definite inner row height of INLINE mode (the row content height the toolbar adds
     * its 2 x vertical padding to in {@link JIPipeDesktopToolBar#getPreferredSize()}): the
     * standard control height for flat, the tallest island chip (content plus the chip's
     * per-side inset) for island. PANEL mode wraps and does not use this. The design is
     * mode-independent like {@link #interGroupSpacing()}.
     *
     * @param toolBar the toolbar, so a design can read its state (the island reads the
     * composed inner height the toolbar measured on its last INLINE compose pass)
     * @return the definite inner row height
     */
    int inlineRowHeight(JIPipeDesktopToolBar toolBar);

    /**
     * @return the entry that separates row entries in the row: a fresh instance
     * per gap (the flat separator line, the island gap strut). Always non-null for the two
     * built-in designs; the method may return null for a design that decorates the gaps
     * elsewhere
     */
    JComponent createGroupSpacing(JIPipeDesktopToolBar toolBar);

    /**
     * Decorates the row entry of a group for the current design and returns the row component
     * to add (flat: the entry itself, the island: the chip card around the entry). Island
     * decorates BEFORE the measurement reads the component's preferred size, so the chip's
     * border and padding fold into the solver budget automatically. The drawer chevron is not
     * a group and stays unboxed. The entry's preferred width is preserved by the decoration
     * (the chip's width is the entry's width plus the chip insets); the height is left at the
     * entry's preferred value so the strip's inner height can be measured from the decorated
     * entries before compose time sets the uniform height.
     *
     * @param toolBar the toolbar
     * @param entry   the row entry (the expanded wrapper or the collapsed menu button)
     * @return the row component to add (the entry, or the island's chip card around it)
     */
    Component decorateGroupEntry(JIPipeDesktopToolBar toolBar, Component entry);

    /**
     * Like {@link #decorateGroupEntry(JIPipeDesktopToolBar, Component)}, but sets the
     * decorated component's height (preferred and maximum) to the strip's inner height so
     * every chip in a row shares one height (round-6 ruling 3). Called at compose time,
     * after the solver has read the entries' preferred widths (the width stays stable);
     * flat returns the entry unchanged (the row stretches it as before).
     *
     * @param toolBar   the toolbar
     * @param entry     the row entry
     * @param innerHeight the strip's inner height (the max of the decorated entries' preferred heights)
     * @return the row component to add, with its height set to {@code innerHeight}
     */
    Component decorateGroupEntry(JIPipeDesktopToolBar toolBar, Component entry, int innerHeight);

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
        public int inlineRowHeight(JIPipeDesktopToolBar toolBar) {
            // The flat row is as tall as the standard control (measured, never assumed)
            return JIPipeDesktopToolBarAction.standardControlHeight();
        }

        @Override
        public JComponent createGroupSpacing(JIPipeDesktopToolBar toolBar) {
            return JIPipeDesktopToolBar.createGroupSeparator();
        }

        @Override
        public Component decorateGroupEntry(JIPipeDesktopToolBar toolBar, Component entry) {
            // The flat design renders the row entries as-is
            return entry;
        }

        @Override
        public Component decorateGroupEntry(JIPipeDesktopToolBar toolBar, Component entry, int innerHeight) {
            // The flat design has no chip to stretch: the row stretches its entries as before
            return entry;
        }
    }

    /**
     * The island design for main window toolbars (round-5 ruling 1): the toolbar paints the
     * theme window background and every group renders as one chip, a rounded line in the theme
     * border color around the group's items with a small inner padding, separated by a fixed
     * gap instead of separator lines. The drawer chevron stays unboxed. The side paddings
     * (the approved mockup's "Invis. Spacer" regions) are the fixed {@link #SIDE_PADDING}
     * constant (round-6 ruling 1): a regular gap on both sides, not dock-derived.
     * <p>
     * All constants are convention and mockup values, never text-derived.
     * <p>
     * The island-in-PANEL chip-height contract (work item #1428, item 3): in the
     * {@link JIPipeDesktopToolBar.Mode#PANEL} mode, every group entry is chipped in the wrap
     * layout, and the chips share the height of the wrapped row they land in (one uniform
     * height across all wrapped rows today), which matches the per-row uniform chip height
     * of the island's INLINE contract (round-6 ruling 3). A host that needs per-row chip
     * heights would need row grouping in the PANEL path; no host needs it today, and none is
     * built speculatively.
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
         * The "no height pinned" sentinel for {@code innerHeight} in
         * {@link #decorateGroupEntry(JIPipeDesktopToolBar, Component, int)}: the measure
         * path decorates with this so the card keeps the entry's natural (per-content)
         * height, and only the compose path pins the uniform strip height. Named so the
         * compose-vs-measure call sites read unambiguously
         */
        static final int UNPINNED_HEIGHT = -1;

        /**
         * The regular fixed side padding of the island strip (round-6 ruling 1): the eye-pass
         * 8 px, the same regular gap the dock cards sit in. Single-sourced here; the toolbar's
         * base border takes it on both sides and the solver's available width subtracts it
         * exactly once per side. The round-5 dock-derived supplier API was removed because no
         * host needs dynamic padding and it was the source of the stale/zero paddings
         */
        static final int SIDE_PADDING = 8;

        /**
         * @return the chip's per-side inset: the border's reserved space plus the inner
         * padding, sourced from {@link #CHIP_INSET} so the definite height matches the
         * border's real geometry (a chip around the 25 px standard control height is
         * 25 + 2 x (5 + 3) = 41 px tall)
         */
        static int chipInset() {
            return CHIP_INSET + INNER_PADDING;
        }

        /**
         * @return the chip's fill: the theme panel color (the white the dock cards show).
         * Painted as a rounded rect at the chip's own geometry, behind the content; the strip
         * keeps the window background, so the chips read as white cards on the gray strip
         */
        static Color chipFillColor() {
            return ThemeUtils.getCurrentStyle().getPanelBackground();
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
            // The fixed regular side padding (round-6 ruling 1): the strip's "Invis. Spacer"
            // regions on both sides. The solver's available width (getWidth minus the
            // insets) subtracts it exactly once per side
            return BorderFactory.createEmptyBorder(JIPipeDesktopToolBar.VERTICAL_PADDING,
                    SIDE_PADDING, JIPipeDesktopToolBar.VERTICAL_PADDING, SIDE_PADDING);
        }

        @Override
        public int interGroupSpacing() {
            return GAP;
        }

        @Override
        public int inlineRowHeight(JIPipeDesktopToolBar toolBar) {
            // The tallest chip (content plus the chip's per-side inset). Prefer the composed
            // inner height (measured from the live chips on the last pass, so a control
            // taller than the probe grows the row rather than clipping it); before the first
            // compose pass the -1 sentinel stands in and the static probe (the taller of the
            // standard control and the island-shed zoom control) defines the tallest chip
            return toolBar.getComposedInnerHeight() >= 0 ? toolBar.getComposedInnerHeight() : toolBar.islandProbeInnerHeight();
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
        public Component decorateGroupEntry(JIPipeDesktopToolBar toolBar, Component entry) {
            // Measure path: the height is unpinned, so the card keeps the entry's natural
            // (per-content) height and the solver reads a stable width
            return decorateGroupEntry(toolBar, entry, UNPINNED_HEIGHT);
        }

        @Override
        public Component decorateGroupEntry(JIPipeDesktopToolBar toolBar, Component entry, int innerHeight) {
            // The zoom control hosted directly in this island group sheds its own control
            // border: the chip is the border there. The round-4 control border is
            // createControlBorder() (the visible line, which the chip now supplies) plus an
            // empty(2,3,2,3) inner padding; the setBorder(empty(2,3,2,3)) half replaces the
            // line with just the padding, because the line itself must go (or it would be a
            // doubled border line around the chip), and the inner buttons (zoom-out, status,
            // zoom-in) rely on the padding's insets for their spacing. The setOpaque(false)
            // half is redundant for the default theme: the control's panel background is the
            // same theme panel color the card paints, and its bounds lie strictly inside the
            // card's inner padding, so it cannot reach the border line or the rounded
            // corners. It is kept defensively: a host-set control background or a diverging
            // LAF default would otherwise paint a plain box around the control inside the
            // chip. The control's default border and background are untouched for every other
            // host; the sharing constraint is the border's: no zoom control instance is shared
            // between toolbars
            if (entry instanceof JPanel panel) {
                for (Component child : panel.getComponents()) {
                    if (child instanceof JIPipeDesktopZoomControlUI zoomControl) {
                        zoomControl.setBorder(BorderFactory.createEmptyBorder(2, 3, 2, 3));
                        zoomControl.setOpaque(false);
                    }
                }
            }
            // The entry becomes the chip card's content. The card (BorderLayout.CENTER)
            // stretches the content to the card interior, so every chip's content shares the
            // card's height. The entry's own 3 px border is dropped: the card supplies the
            // chip's border and inner padding, so the button's border would double the
            // padding inside the chip
            JComponent content = (JComponent) entry;
            content.setBorder(null);
            JIPipeDesktopToolBarChipCard card = new JIPipeDesktopToolBarChipCard(content);
            // Compose time only (innerHeight is a real height, not UNPINNED_HEIGHT): the card
            // takes the strip's inner height (preferred AND maximum), so every chip in a row
            // shares one height (round-6 ruling 3). The width is the entry's width plus the
            // card's insets (the same the measurement phase budgets), so the solver's width
            // stays stable
            if (innerHeight != UNPINNED_HEIGHT) {
                int width = content.getPreferredSize().width + 2 * chipInset();
                Dimension size = new Dimension(width, innerHeight);
                card.setPreferredSize(size);
                card.setMaximumSize(size);
            }
            return card;
        }
    }
}
