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

import javax.swing.SwingUtilities;
import java.awt.Color;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Tests the peer-free contracts of the toolbar designs (work item #1400, round-5 ruling 1):
 * the flat design is the default and reproduces the flat inter-group spacing, the island
 * gap constant equals the spacing value the toolbar feeds into the solver measurement for
 * the island design (the mirror of the flat {@code GROUP_SEPARATOR_WIDTH} pin), the island
 * row height is definite, and the island side paddings are read from their suppliers on
 * every layout pass (the supplier change listener only forces a re-layout).
 */
class JIPipeDesktopToolBarDesignTest {

    @Test
    void flatDesignIsTheDefaultWithTheFlatInterGroupSpacing() {
        JIPipeDesktopToolBar toolBar = new JIPipeDesktopToolBar(JIPipeDesktopToolBar.Mode.INLINE);
        assertSame(JIPipeDesktopToolBarDesign.Flat.INSTANCE, toolBar.getDesign());
        assertEquals(JIPipeDesktopToolBar.GROUP_SEPARATOR_WIDTH,
                toolBar.getDesign().interGroupSpacing(JIPipeDesktopToolBar.Mode.INLINE));
        assertEquals(0, toolBar.getLeftPadding());
        assertEquals(0, toolBar.getRightPadding());
    }

    @Test
    void islandGapMatchesTheIslandInterGroupSpacingConstant() {
        assertEquals(6, JIPipeDesktopToolBarDesign.Island.INSTANCE.interGroupSpacing(JIPipeDesktopToolBar.Mode.INLINE));
        assertEquals(6, JIPipeDesktopToolBarDesign.Island.INSTANCE.interGroupSpacing(JIPipeDesktopToolBar.Mode.PANEL));
        assertEquals(JIPipeDesktopToolBarDesign.Island.GAP,
                JIPipeDesktopToolBarDesign.Island.INSTANCE.interGroupSpacing(JIPipeDesktopToolBar.Mode.INLINE));
    }

    @Test
    void islandRowHeightIsDefinite() {
        // 25 standard control height + 2 x (1 chip border + 3 chip padding) = 34 chip,
        // plus the toolbar's 2 x 6 vertical padding = 46
        int chipHeight = JIPipeDesktopToolBarAction.standardControlHeight()
                + 2 * (JIPipeDesktopToolBarDesign.Island.BORDER + JIPipeDesktopToolBarDesign.Island.INNER_PADDING);
        assertEquals(34, chipHeight);
        JIPipeDesktopToolBar toolBar = new JIPipeDesktopToolBar(JIPipeDesktopToolBar.Mode.INLINE);
        toolBar.setDesign(JIPipeDesktopToolBarDesign.Island.INSTANCE);
        assertEquals(chipHeight + 2 * JIPipeDesktopToolBar.VERTICAL_PADDING, toolBar.getPreferredSize().height);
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
