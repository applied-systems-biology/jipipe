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

package org.hkijena.jipipe.desktop.commons.components.selection;

import org.junit.jupiter.api.Test;

import javax.swing.Icon;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The width contract of the rich selection box's button text (see #1424):
 * with a maximum component width set, a long display text is limited with
 * an ellipsis so the button's preferred width stays within the cap
 * (measured against the real font, not assumed); without a cap nothing
 * changes. The icon-only mode shows just an icon in every selection state.
 */
class RichSelectionBoxTextWidthTest {

    private static final String LONG_MODEL_NAME = "claude-sonnet-4-5-20250929 [1M context] (recommended)";

    private static JIPipeDesktopRichSelectionBox box() {
        JIPipeDesktopRichSelectionBox box = new JIPipeDesktopRichSelectionBox("Model", false,
                () -> List.of(new JIPipeDesktopRichSelectionBox.Option<>("m1", LONG_MODEL_NAME, null, null)),
                selection -> {
                });
        box.setSelectedValues(List.of("m1"));
        box.refreshDisplay();
        return box;
    }

    @Test
    void longTextIsUnboundedByDefault() {
        JIPipeDesktopRichSelectionBox box = box();
        assertEquals(LONG_MODEL_NAME, box.getText());
    }

    @Test
    void generousCapKeepsTheFullText() {
        JIPipeDesktopRichSelectionBox box = box();
        box.setMaxComponentWidth(10000);
        assertEquals(LONG_MODEL_NAME, box.getText());
    }

    @Test
    void tightCapEllipsizesAndShrinksThePreferredWidth() {
        JIPipeDesktopRichSelectionBox box = box();
        int unbounded = box.getPreferredSize().width;
        int cap = unbounded / 2;
        box.setMaxComponentWidth(cap);
        assertTrue(box.getText().endsWith("..."));
        assertNotEquals(LONG_MODEL_NAME, box.getText());
        assertTrue(box.getPreferredSize().width < unbounded);
        assertTrue(box.getPreferredSize().width <= cap);
    }

    @Test
    void clearingTheCapRestoresTheFullText() {
        JIPipeDesktopRichSelectionBox box = box();
        box.setMaxComponentWidth(80);
        assertTrue(box.getText().endsWith("..."));
        box.setMaxComponentWidth(0);
        assertEquals(LONG_MODEL_NAME, box.getText());
    }

    @Test
    void capAppliesToTheBaseLabelToo() {
        JIPipeDesktopRichSelectionBox box = new JIPipeDesktopRichSelectionBox("All data", false,
                List::of, selection -> {
        });
        box.setMaxComponentWidth(24);
        assertTrue(box.getText().endsWith("..."));
    }

    @Test
    void iconOnlyShowsNoTextInEveryState() {
        JIPipeDesktopRichSelectionBox box = new JIPipeDesktopRichSelectionBox("Commands", false,
                List::of, selection -> {
        });
        Icon icon = new javax.swing.plaf.metal.MetalIconFactory.FileIcon16();
        box.setIconOnly(icon);
        assertEquals("", box.getText());
        assertSame(icon, box.getIcon());
        assertEquals("Commands", box.getToolTipText());
        // Picking an option (a state change) must not bring the text back.
        box.setSelectedValues(List.of("x"));
        assertEquals("", box.getText());
        assertSame(icon, box.getIcon());
        // Turning the mode off restores the label.
        box.setIconOnly(null);
        box.setSelectedValues(List.of());
        assertEquals("Commands", box.getText());
    }
}
