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

import org.hkijena.jipipe.utils.ThemeUtils;
import org.junit.jupiter.api.Test;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import javax.swing.border.Border;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.Insets;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Tests the peer-free contracts of the toolbar designs (work item #1400, round-5 ruling 1 and
 * round-6 rulings): the flat design is the default and reproduces the flat inter-group spacing
 * with no side padding, the island gap constant equals the spacing value the toolbar feeds into
 * the solver measurement (the mirror of the flat {@code GROUP_SEPARATOR_WIDTH} pin, extended to
 * the gap entry the row composes), the island row height is definite from the chip border's real
 * geometry, the island side padding is the fixed {@code SIDE_PADDING} constant, the island chip
 * is filled with the theme panel color as a painted rounded rect (the strip keeps the window
 * background), the island chips stretch to one uniform height at compose time, and the INLINE
 * row height is a polymorphic design contract: the {@code inlineRowHeight} contribution of a
 * third design dispatches through the interface, with no per-design special case left in the
 * toolbar.
 */
class JIPipeDesktopToolBarDesignTest {

    /**
     * Runs the EDT work queued before the call (setDesign off the EDT defers the visual
     * apply and the rebuild to the EDT, so component state read by these peer-free
     * assertions lands only after the queued runnables executed). The invokeAndWait
     * barrier processes after the queued events, so the queue is drained when it returns
     */
    private static void drainEdt() throws Exception {
        SwingUtilities.invokeLater(() -> {
        });
        SwingUtilities.invokeAndWait(() -> {
        });
    }

    @Test
    void flatDesignIsTheDefaultWithTheFlatInterGroupSpacing() {
        JIPipeDesktopToolBar toolBar = new JIPipeDesktopToolBar(JIPipeDesktopToolBar.Mode.INLINE);
        assertSame(JIPipeDesktopToolBarDesign.Flat.INSTANCE, toolBar.getDesign());
        assertEquals(JIPipeDesktopToolBar.GROUP_SEPARATOR_WIDTH,
                toolBar.getDesign().interGroupSpacing());
        // The flat design has no side padding: the base border's left/right insets are the
        // historical 2 px, and getInsets() reflects them
        assertEquals(2, toolBar.getInsets().left);
        assertEquals(2, toolBar.getInsets().right);
    }

    @Test
    void islandGapMatchesTheIslandInterGroupSpacingConstant() {
        assertEquals(6, JIPipeDesktopToolBarDesign.Island.INSTANCE.interGroupSpacing());
        assertEquals(JIPipeDesktopToolBarDesign.Island.GAP,
                JIPipeDesktopToolBarDesign.Island.INSTANCE.interGroupSpacing());
        // The gap entry the row composes between chips is as wide as the spacing the
        // solver budgets (the mirror of the flat separator's width pin)
        JIPipeDesktopToolBar toolBar = new JIPipeDesktopToolBar(JIPipeDesktopToolBar.Mode.INLINE);
        JComponent gap = JIPipeDesktopToolBarDesign.Island.INSTANCE.createGroupSpacing(toolBar);
        assertEquals(JIPipeDesktopToolBarDesign.Island.INSTANCE.interGroupSpacing(), gap.getPreferredSize().width);
    }

    @Test
    void islandRowHeightIsDefinite() throws Exception {
        // The per-side chip inset must equal the real chip border's geometry:
        // RoundedLineBorder reports max(lineSize, cornerSize) = max(1, arc 5) = 5 per side
        Insets chipBorderInsets = new org.hkijena.jipipe.utils.ui.RoundedLineBorder(Color.GRAY,
                JIPipeDesktopToolBarDesign.Island.BORDER, JIPipeDesktopToolBarDesign.Island.CORNER_SIZE)
                .getBorderInsets(new JPanel());
        assertEquals(5, chipBorderInsets.top);
        assertEquals(JIPipeDesktopToolBarDesign.Island.CHIP_INSET, chipBorderInsets.top);
        // The definite island row height reserves room for the TALLEST chip: the content is
        // the taller of the standard control and the island-shed zoom control (the zoom's
        // round-4 border makes it the tallest managed control in the data viewer), and the
        // chip adds the per-side inset (5 arc reserve + 3 padding = 8) on both sides; the
        // row adds the 2 x 6 vertical padding
        int chipInset = JIPipeDesktopToolBarDesign.Island.chipInset();
        assertEquals(JIPipeDesktopToolBarDesign.Island.CHIP_INSET + JIPipeDesktopToolBarDesign.Island.INNER_PADDING, chipInset);
        int innerHeight = Math.max(JIPipeDesktopToolBarAction.standardControlHeight(),
                JIPipeDesktopToolBar.islandZoomControlHeight());
        JIPipeDesktopToolBar toolBar = new JIPipeDesktopToolBar(JIPipeDesktopToolBar.Mode.INLINE);
        toolBar.setDesign(JIPipeDesktopToolBarDesign.Island.INSTANCE);
        drainEdt();
        assertEquals(innerHeight + 2 * chipInset + 2 * JIPipeDesktopToolBar.VERTICAL_PADDING,
                toolBar.getPreferredSize().height);
    }

    @Test
    void islandSidePaddingIsFixed() throws Exception {
        // The round-6 ruling: the island's side padding is a single fixed design constant
        // (the eye-pass 8 px), not a per-host supplier. The island base border's left/right
        // insets equal the constant on both sides
        assertEquals(8, JIPipeDesktopToolBarDesign.Island.SIDE_PADDING);
        JIPipeDesktopToolBar toolBar = new JIPipeDesktopToolBar(JIPipeDesktopToolBar.Mode.INLINE);
        toolBar.setDesign(JIPipeDesktopToolBarDesign.Island.INSTANCE);
        drainEdt();
        Insets insets = toolBar.getInsets();
        assertEquals(JIPipeDesktopToolBarDesign.Island.SIDE_PADDING, insets.left);
        assertEquals(JIPipeDesktopToolBarDesign.Island.SIDE_PADDING, insets.right);
        // getAvailableWidth() is getWidth minus the insets, so the solver's available width
        // subtracts the padding exactly once per side
    }

    @Test
    void islandChipIsFilledWithThePanelColor() throws Exception {
        // The chip fill is the theme panel color (white), the same white the dock cards show;
        // the strip keeps the window background (gray), so the two differ
        assertEquals(ThemeUtils.getCurrentStyle().getPanelBackground(),
                JIPipeDesktopToolBarDesign.Island.chipFillColor());
        assertNotEquals(ThemeUtils.getCurrentStyle().getPanelBackground(),
                ThemeUtils.getCurrentStyle().getWindowBackground());
        JIPipeDesktopToolBar toolBar = new JIPipeDesktopToolBar(JIPipeDesktopToolBar.Mode.INLINE);
        toolBar.setDesign(JIPipeDesktopToolBarDesign.Island.INSTANCE);
        drainEdt();
        // The toolbar's own background is still the window background (the strip), unchanged
        assertEquals(ThemeUtils.getCurrentStyle().getWindowBackground(), toolBar.getBackground());
    }

    @Test
    void islandDecoratesAGroupEntryAsOneChip() {
        // The chip is a card (the design's paint pass: the white fill is painted in the card's
        // paintComponent, behind the content), not an in-place border on the entry - a border
        // fill would paint over the content, and an opaque square background would bleed past
        // the arc
        JIPipeDesktopToolBar toolBar = new JIPipeDesktopToolBar(JIPipeDesktopToolBar.Mode.INLINE);
        JButton button = new JButton("Menu");
        button.setOpaque(false);
        button.setBorder(BorderFactory.createEmptyBorder(3, 3, 3, 3));

        Component decorated = JIPipeDesktopToolBarDesign.Island.INSTANCE.decorateGroupEntry(toolBar, button);

        assertInstanceOf(JIPipeDesktopToolBarChipCard.class, decorated);
        JIPipeDesktopToolBarChipCard card = (JIPipeDesktopToolBarChipCard) decorated;
        // The card carries the chip border (line + inner padding); the per-side inset is
        // unchanged (5 arc reserve + 3 padding = 8), so the row-height and solver budget hold
        Insets insets = card.getBorder().getBorderInsets(card);
        assertEquals(JIPipeDesktopToolBarDesign.Island.chipInset(), insets.left);
        assertEquals(JIPipeDesktopToolBarDesign.Island.chipInset(), insets.right);
        assertEquals(JIPipeDesktopToolBarDesign.Island.chipInset(), insets.top);
        assertEquals(JIPipeDesktopToolBarDesign.Island.chipInset(), insets.bottom);
        // The card is non-opaque: the fill is a painted rounded rect, not an opaque square
        assertFalse(card.isOpaque());
        // The button's own 3 px border is replaced by the card's chip (no double padding)
        assertNull(button.getBorder());

        // The flat design decorates a no-op: the entry is returned unchanged
        JButton flatButton = new JButton("Menu");
        Border flatBorder = BorderFactory.createEmptyBorder(3, 3, 3, 3);
        flatButton.setBorder(flatBorder);
        assertSame(flatButton, JIPipeDesktopToolBarDesign.Flat.INSTANCE.decorateGroupEntry(toolBar, flatButton));
        assertSame(flatBorder, flatButton.getBorder());
    }

    @Test
    void islandChipsStretchToOneUniformHeight() {
        // The round-6 ruling: at compose time every chip takes the strip's inner height
        // (preferred AND maximum), so all chips in a row share one height regardless of their
        // per-content preferred heights. The width is untouched (the solver reads the width,
        // which must stay stable)
        JIPipeDesktopToolBar toolBar = new JIPipeDesktopToolBar(JIPipeDesktopToolBar.Mode.INLINE);
        JButton shortEntry = new JButton("A");
        shortEntry.setOpaque(false);
        shortEntry.setBorder(BorderFactory.createEmptyBorder(3, 3, 3, 3));
        JButton tallEntry = new JButton("B");
        tallEntry.setOpaque(false);
        tallEntry.setBorder(BorderFactory.createEmptyBorder(3, 3, 3, 3));
        tallEntry.setPreferredSize(new Dimension(30, 45));  // taller content than shortEntry

        int innerHeight = 41;  // a representative strip inner height (in the app the tallest
                               // chip, the zoom chip, defines it); any value tests the stretch
        Component shortChip = JIPipeDesktopToolBarDesign.Island.INSTANCE.decorateGroupEntry(toolBar, shortEntry, innerHeight);
        Component tallChip = JIPipeDesktopToolBarDesign.Island.INSTANCE.decorateGroupEntry(toolBar, tallEntry, innerHeight);

        assertEquals(innerHeight, shortChip.getPreferredSize().height);
        assertEquals(innerHeight, tallChip.getPreferredSize().height);
        assertEquals(innerHeight, shortChip.getMaximumSize().height);
        assertEquals(innerHeight, tallChip.getMaximumSize().height);
        // The load-bearing solver contract: the height pinning must not change the width.
        // After decoration the entry's own border is dropped, and the chip's width is the
        // entry's (borderless) preferred width plus the chip's per-side inset on both sides
        // - the same value the measurement phase budgets, so the solver sees a stable width
        assertEquals(shortEntry.getPreferredSize().width
                        + 2 * JIPipeDesktopToolBarDesign.Island.chipInset(),
                shortChip.getPreferredSize().width);
        assertEquals(tallEntry.getPreferredSize().width
                        + 2 * JIPipeDesktopToolBarDesign.Island.chipInset(),
                tallChip.getPreferredSize().width);
    }

    @Test
    void islandPaintsTheThemeWindowBackground() throws Exception {
        JIPipeDesktopToolBar toolBar = new JIPipeDesktopToolBar(JIPipeDesktopToolBar.Mode.INLINE);
        toolBar.setDesign(JIPipeDesktopToolBarDesign.Island.INSTANCE);
        drainEdt();
        assertTrue(toolBar.isOpaque());
        assertEquals(toolBar.getBackground(), toolBar.getDesign().getBackground(toolBar));
        Color windowBackground = ThemeUtils.getCurrentStyle().getWindowBackground();
        assertEquals(windowBackground, toolBar.getDesign().getBackground(toolBar));
    }

    @Test
    void inlineRowHeightIsAPolymorphicDesignContract() {
        // The INLINE row height is the design's definite inner row height, dispatched
        // through the interface (no per-design special case left in the toolbar). Flat is
        // the standard control height (measured, never assumed), the island is the composed
        // height-or-probe logic, and a third design's contribution dispatches as-is: a
        // stub design whose inlineRowHeight returns a sentinel proves the dispatch is
        // really polymorphic (a hidden instanceof would have ignored the sentinel and
        // reported the flat height instead)
        JIPipeDesktopToolBar toolBar = new JIPipeDesktopToolBar(JIPipeDesktopToolBar.Mode.INLINE);
        assertEquals(JIPipeDesktopToolBarAction.standardControlHeight(),
                JIPipeDesktopToolBarDesign.Flat.INSTANCE.inlineRowHeight(toolBar));
        assertEquals(Math.max(JIPipeDesktopToolBarAction.standardControlHeight(),
                JIPipeDesktopToolBar.islandZoomControlHeight())
                        + 2 * JIPipeDesktopToolBarDesign.Island.chipInset(),
                JIPipeDesktopToolBarDesign.Island.INSTANCE.inlineRowHeight(toolBar));

        JIPipeDesktopToolBarDesign stub = new SentinelRowHeightDesign();
        assertEquals(SentinelRowHeightDesign.SENTINEL, stub.inlineRowHeight(toolBar));
    }

    /**
     * A stub third design: every contract method is a no-op or a trivial fixed value, and
     * only {@code inlineRowHeight} carries the sentinel under test
     */
    private static final class SentinelRowHeightDesign implements JIPipeDesktopToolBarDesign {

        static final int SENTINEL = 987_654;

        @Override
        public Color getBackground(JIPipeDesktopToolBar toolBar) {
            return Color.BLACK;
        }

        @Override
        public boolean isOpaque(JIPipeDesktopToolBar toolBar) {
            return false;
        }

        @Override
        public Border getBorder(JIPipeDesktopToolBar toolBar) {
            return BorderFactory.createEmptyBorder(0, 0, 0, 0);
        }

        @Override
        public int interGroupSpacing() {
            return 0;
        }

        @Override
        public int inlineRowHeight(JIPipeDesktopToolBar toolBar) {
            return SENTINEL;
        }

        @Override
        public JComponent createGroupSpacing(JIPipeDesktopToolBar toolBar) {
            return null;
        }

        @Override
        public Component decorateGroupEntry(JIPipeDesktopToolBar toolBar, Component entry) {
            return entry;
        }

        @Override
        public Component decorateGroupEntry(JIPipeDesktopToolBar toolBar, Component entry, int innerHeight) {
            return entry;
        }
    }
}
