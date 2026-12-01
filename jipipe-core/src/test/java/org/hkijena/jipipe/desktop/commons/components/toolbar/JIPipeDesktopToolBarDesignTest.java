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

import org.junit.jupiter.api.Test;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import javax.swing.border.Border;
import java.awt.Color;
import java.awt.Insets;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Tests the peer-free contracts of the toolbar designs (work item #1400, round-5 ruling 1):
 * the flat design is the default and reproduces the flat inter-group spacing, the island
 * gap constant equals the spacing value the toolbar feeds into the solver measurement for
 * the island design (the mirror of the flat {@code GROUP_SEPARATOR_WIDTH} pin, extended to
 * the gap entry the row composes), the island row height is definite from the chip border's
 * real geometry, the island decoration chips a group entry (the collapsed presentation
 * included), and the island side paddings are read from their suppliers on every layout
 * pass (the supplier change listener only forces a re-layout).
 */
class JIPipeDesktopToolBarDesignTest {

    @Test
    void flatDesignIsTheDefaultWithTheFlatInterGroupSpacing() {
        JIPipeDesktopToolBar toolBar = new JIPipeDesktopToolBar(JIPipeDesktopToolBar.Mode.INLINE);
        assertSame(JIPipeDesktopToolBarDesign.Flat.INSTANCE, toolBar.getDesign());
        assertEquals(JIPipeDesktopToolBar.GROUP_SEPARATOR_WIDTH,
                toolBar.getDesign().interGroupSpacing());
        assertEquals(0, toolBar.getLeftPadding());
        assertEquals(0, toolBar.getRightPadding());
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
    void islandRowHeightIsDefinite() {
        // The per-side chip inset must equal the real chip border's geometry:
        // RoundedLineBorder reports max(lineSize, cornerSize) = max(1, arc 5) = 5 per side
        Insets chipBorderInsets = new org.hkijena.jipipe.utils.ui.RoundedLineBorder(Color.GRAY,
                JIPipeDesktopToolBarDesign.Island.BORDER, JIPipeDesktopToolBarDesign.Island.CORNER_SIZE)
                .getBorderInsets(new JPanel());
        assertEquals(5, chipBorderInsets.top);
        assertEquals(JIPipeDesktopToolBarDesign.Island.CHIP_INSET, chipBorderInsets.top);
        // Chip = the measured standard control height plus the per-side inset (5 border +
        // 3 inner padding = 8) on both sides: 41 at the app's 25 px standard. The toolbar
        // row adds the 2 x 6 vertical padding
        int chipInset = JIPipeDesktopToolBarDesign.Island.chipInset();
        assertEquals(JIPipeDesktopToolBarDesign.Island.CHIP_INSET + JIPipeDesktopToolBarDesign.Island.INNER_PADDING, chipInset);
        int chipHeight = JIPipeDesktopToolBarAction.standardControlHeight() + 2 * chipInset;
        JIPipeDesktopToolBar toolBar = new JIPipeDesktopToolBar(JIPipeDesktopToolBar.Mode.INLINE);
        toolBar.setDesign(JIPipeDesktopToolBarDesign.Island.INSTANCE);
        assertEquals(chipHeight + 2 * JIPipeDesktopToolBar.VERTICAL_PADDING, toolBar.getPreferredSize().height);
    }

    @Test
    void islandDecoratesAGroupEntryAsOneChip() {
        // The chip is the group's own border: a collapsed menu button (a plain JButton with
        // its own 3 px border, the collapsed presentation's shape) decorated by the island
        // design carries the chip's insets. The chip replaces the button's own border, so the
        // preferred size grows by the inset delta (chip inset minus the replaced border's
        // inset) on both sides, which is what the solver budgets and the row renders
        JIPipeDesktopToolBar toolBar = new JIPipeDesktopToolBar(JIPipeDesktopToolBar.Mode.INLINE);
        JButton button = new JButton("Menu");
        button.setOpaque(false);
        Border originalBorder = BorderFactory.createEmptyBorder(3, 3, 3, 3);
        button.setBorder(originalBorder);
        int originalInset = originalBorder.getBorderInsets(button).left;
        int bareWidth = button.getPreferredSize().width;
        int bareHeight = button.getPreferredSize().height;

        JIPipeDesktopToolBarDesign.Island.INSTANCE.decorateGroupEntry(toolBar, button);

        assertNotNull(button.getBorder());
        Insets insets = button.getBorder().getBorderInsets(button);
        assertEquals(JIPipeDesktopToolBarDesign.Island.chipInset(), insets.left);
        assertEquals(JIPipeDesktopToolBarDesign.Island.chipInset(), insets.right);
        assertEquals(JIPipeDesktopToolBarDesign.Island.chipInset(), insets.top);
        assertEquals(JIPipeDesktopToolBarDesign.Island.chipInset(), insets.bottom);
        int delta = 2 * (JIPipeDesktopToolBarDesign.Island.chipInset() - originalInset);
        assertEquals(bareWidth + delta, button.getPreferredSize().width);
        assertEquals(bareHeight + delta, button.getPreferredSize().height);

        // Re-decorating replaces the chip, it does not stack another around it
        JIPipeDesktopToolBarDesign.Island.INSTANCE.decorateGroupEntry(toolBar, button);
        assertEquals(JIPipeDesktopToolBarDesign.Island.chipInset(),
                button.getBorder().getBorderInsets(button).left);

        // The flat design decorates a no-op: the button keeps its own border
        JButton flatButton = new JButton("Menu");
        Border flatBorder = BorderFactory.createEmptyBorder(3, 3, 3, 3);
        flatButton.setBorder(flatBorder);
        JIPipeDesktopToolBarDesign.Flat.INSTANCE.decorateGroupEntry(toolBar, flatButton);
        assertSame(flatBorder, flatButton.getBorder());
    }

    @Test
    void islandPaintsTheThemeWindowBackground() {
        JIPipeDesktopToolBar toolBar = new JIPipeDesktopToolBar(JIPipeDesktopToolBar.Mode.INLINE);
        toolBar.setDesign(JIPipeDesktopToolBarDesign.Island.INSTANCE);
        assertTrue(toolBar.isOpaque());
        assertEquals(toolBar.getBackground(), toolBar.getDesign().getBackground(toolBar));
        Color windowBackground = org.hkijena.jipipe.utils.ThemeUtils.getCurrentStyle().getWindowBackground();
        assertEquals(windowBackground, toolBar.getDesign().getBackground(toolBar));
    }

    @Test
    void islandReReadsThePaddingSuppliersOnALayoutPass() {
        JIPipeDesktopToolBar toolBar = new JIPipeDesktopToolBar(JIPipeDesktopToolBar.Mode.INLINE);
        AtomicInteger left = new AtomicInteger(10);
        AtomicInteger right = new AtomicInteger(20);
        AtomicInteger forced = new AtomicInteger();
        toolBar.setDesign(JIPipeDesktopToolBarDesign.Island.INSTANCE);
        toolBar.setLeftPaddingSupplier(() -> left.get());
        toolBar.setRightPaddingSupplier(() -> right.get());
        toolBar.setPaddingChangedListener(forced::incrementAndGet);

        // The suppliers are read on every layout pass: the insets carry the padding
        assertEquals(10, toolBar.getLeftPadding());
        assertEquals(20, toolBar.getRightPadding());
        assertEquals(10, toolBar.getInsets().left);
        assertEquals(20, toolBar.getInsets().right);

        // A padding change re-lays out the row without a resize: the listener fires and
        // the new values flow into the insets on the next pass. The listener is invoked
        // on the EDT (deferred when already on it), so flush the queue before asserting
        left.set(30);
        toolBar.notifyPaddingChanged();
        try {
            SwingUtilities.invokeAndWait(() -> {
            });
        } catch (InterruptedException | java.lang.reflect.InvocationTargetException e) {
            throw new AssertionError("Failed to flush the event queue", e);
        }
        assertEquals(1, forced.get());
        assertEquals(30, toolBar.getInsets().left);
    }
}
