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

package org.hkijena.jipipe.desktop.commons.components.tools;

import org.junit.jupiter.api.Test;

import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.SwingUtilities;
import javax.swing.ToolTipManager;
import java.awt.Dimension;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.event.MouseListener;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The anchored tooltip takes the tooltip of a control over from the tool tip
 * manager and shows it below the control, clamped against the screen bounds
 * only (the screen insets are wrong on the affected multi-monitor Linux
 * setups; #1124 user report 2026-12-18). The tooltip text stays on the
 * control (the menu-mode surfaces read it for their mirrored rows).
 */
class JIPipeDesktopAnchoredTooltipTest {

    /**
     * The tool tip manager registers itself as a mouse listener on the
     * control: its presence is the observable registration state.
     */
    private static boolean nativelyRegistered(JComponent component) {
        for (MouseListener listener : component.getMouseListeners()) {
            if (listener instanceof ToolTipManager) {
                return true;
            }
        }
        return false;
    }

    @Test
    void installDisablesTheNativeTooltipAndKeepsTheText() {
        JButton button = new JButton();
        button.setToolTipText("hello");
        assertTrue(nativelyRegistered(button),
                "precondition: setToolTipText registers with the tool tip manager");
        JIPipeDesktopAnchoredTooltip.install(button);
        assertFalse(nativelyRegistered(button),
                "the native tooltip management is disabled");
        assertEquals("hello", button.getToolTipText(), "the tooltip text stays on the control");
        assertTrue(JIPipeDesktopAnchoredTooltip.isInstalled(button), "the control is marked as installed");
    }

    @Test
    void installIsIdempotent() {
        JButton button = new JButton();
        button.setToolTipText("hello");
        JIPipeDesktopAnchoredTooltip.install(button);
        JIPipeDesktopAnchoredTooltip.install(button);
        assertFalse(nativelyRegistered(button), "still unregistered");
        assertEquals("hello", button.getToolTipText(), "still keeps the text");
        assertTrue(JIPipeDesktopAnchoredTooltip.isInstalled(button));
    }

    @Test
    void laterTooltipChangesAreHealedAndShownLive() throws Exception {
        JButton button = new JButton();
        button.setToolTipText("first");
        JIPipeDesktopAnchoredTooltip.install(button);
        assertFalse(nativelyRegistered(button));
        // The re-set re-registers the control natively; the property change
        // listener schedules the re-unregister on the EDT. It is queued
        // before the flush runnable below (FIFO), so the flushed end state
        // is deterministic
        button.setToolTipText("second");
        SwingUtilities.invokeAndWait(() -> {
        });
        assertFalse(nativelyRegistered(button),
                "the deferred listener unregisters the control again");
        assertEquals("second", button.getToolTipText(),
                "the anchored tooltip reads the tooltip live, so the new text is shown");
        assertTrue(JIPipeDesktopAnchoredTooltip.isInstalled(button));
    }

    @Test
    void placementStaysBelowTheControl() {
        // Real numbers of the user report (#1124): the toolbar button at
        // (1208, 1662) on a 4K screen. The tool tip manager clamped the tip
        // to the fake usable height of 1257 (it rendered at y=1230); the
        // anchored placement keeps it below the control
        Point placed = JIPipeDesktopAnchoredTooltip.place(
                new Rectangle(1208, 1662, 25, 31),
                new Dimension(174, 27),
                new Rectangle(0, 0, 3840, 2160));
        assertEquals(new Point(1208, 1697), placed, "the tooltip is below the control");
    }

    @Test
    void placementFlipsAboveTheControlWhenItDoesNotFitBelow() {
        Point placed = JIPipeDesktopAnchoredTooltip.place(
                new Rectangle(0, 2100, 100, 31),
                new Dimension(174, 27),
                new Rectangle(0, 0, 3840, 2160));
        assertEquals(new Point(0, 2069), placed, "the tooltip flips above near the screen bottom");
    }

    @Test
    void placementClampsIntoTheScreenHorizontally() {
        Point placed = JIPipeDesktopAnchoredTooltip.place(
                new Rectangle(3820, 100, 25, 31),
                new Dimension(174, 27),
                new Rectangle(0, 0, 3840, 2160));
        assertEquals(new Point(3666, 135), placed, "the tooltip is clamped to the screen edges");
    }
}
