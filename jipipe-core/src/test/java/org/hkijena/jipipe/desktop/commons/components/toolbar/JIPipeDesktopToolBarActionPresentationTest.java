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

import javax.swing.AbstractButton;
import javax.swing.Icon;
import javax.swing.ImageIcon;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import java.awt.image.BufferedImage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests the peer-free presentation contracts of the managed toolbar actions: every factory
 * product is normalized to the standard control height, icon-only actions carry their label
 * as data on the wrapper, and a null icon falls back to inline text.
 */
class JIPipeDesktopToolBarActionPresentationTest {

    @Test
    void factoryProductsWithIconsAreNormalizedToTheStandardHeight() {
        JIPipeDesktopToolBarAction button = JIPipeDesktopToolBarAction.button("Export", "Exports", testIcon16(), () -> { });
        JIPipeDesktopToolBarAction combo = JIPipeDesktopToolBarAction.comboBox(new JComboBox<String>());
        int standard = JIPipeDesktopToolBarAction.standardControlHeight();
        assertTrue(standard >= ((JComponent) combo.getFirstComponent()).getPreferredSize().height);
        assertEquals(standard, ((JComponent) button.getFirstComponent()).getPreferredSize().height);
    }

    @Test
    void iconOnlyActionsCarryTheLabelAsData() {
        JIPipeDesktopToolBarAction action = JIPipeDesktopToolBarAction.button("Export", "Exports the data", testIcon16(), () -> { });
        AbstractButton button = (AbstractButton) action.getFirstComponent();
        assertTrue(button.getText() == null || button.getText().isEmpty());
        assertEquals("Export", action.getLabel());
    }

    @Test
    void nullIconFallsBackToInlineText() {
        JIPipeDesktopToolBarAction action = JIPipeDesktopToolBarAction.button("Export", "Exports the data", null, () -> { });
        assertEquals("Export", ((AbstractButton) action.getFirstComponent()).getText());
    }

    @Test
    void checkBoxKeepsItsInlineLabel() {
        JIPipeDesktopToolBarAction action = JIPipeDesktopToolBarAction.checkBox("Measure on changes", "Tooltip", true, b -> { });
        assertEquals("Measure on changes", ((AbstractButton) action.getFirstComponent()).getText());
    }

    private static Icon testIcon16() {
        return new ImageIcon(new BufferedImage(16, 16, BufferedImage.TYPE_INT_ARGB));
    }
}
