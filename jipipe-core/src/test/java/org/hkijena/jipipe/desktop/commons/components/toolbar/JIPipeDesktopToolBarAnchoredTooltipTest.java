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
import org.hkijena.jipipe.desktop.commons.components.tools.JIPipeDesktopAnchoredTooltip;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.ToolTipManager;
import java.awt.Component;
import java.awt.event.MouseListener;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Every managed toolbar control is anchored-tooltip managed (#1124 user
 * report: the tool tip manager clamps tooltips into the usable screen area
 * computed from the screen insets, which is wrong on multi-monitor Linux and
 * pulled the tooltips far away from the hovered control). The tooltip text
 * stays on the control: the menu-mode mirrors read it.
 */
class JIPipeDesktopToolBarAnchoredTooltipTest {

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

    @BeforeAll
    static void initialize() {
        JIPipe.ensureInstance();
    }

    @Test
    void factoryButtonsAreAnchoredTooltipManaged() {
        JIPipeDesktopToolBarAction action = JIPipeDesktopToolBarAction.button(
                "Save", "Saves the pipeline", null, () -> {
                });
        JButton button = findButton(action);
        assertTrue(JIPipeDesktopAnchoredTooltip.isInstalled(button),
                "the factory button's tooltip is anchored-managed");
        assertFalse(nativelyRegistered(button), "the native tool tip manager is bypassed");
        assertEquals("Saves the pipeline", button.getToolTipText(), "the tooltip text stays on the control");
    }

    @Test
    void liveWrappedControlsAreAnchoredTooltipManaged() {
        JButton live = new JButton();
        live.setToolTipText("Custom control");
        JIPipeDesktopToolBarAction.button(live);
        assertTrue(JIPipeDesktopAnchoredTooltip.isInstalled(live),
                "the live-wrapped control's tooltip is anchored-managed");
        assertFalse(nativelyRegistered(live), "the native tool tip manager is bypassed");
        assertEquals("Custom control", live.getToolTipText(), "the tooltip text stays on the control");
    }

    private static JButton findButton(JIPipeDesktopToolBarAction action) {
        for (Component component : action.getComponents()) {
            if (component instanceof JButton jButton) {
                return jButton;
            }
        }
        throw new AssertionError("the action has no button");
    }
}
