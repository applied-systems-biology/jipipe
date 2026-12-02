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
import org.hkijena.jipipe.utils.ui.RoundedLineBorder;

import javax.swing.*;
import javax.swing.border.Border;
import java.awt.*;

/**
 * The island chip card (work item #1400, round-6 ruling 2): a non-opaque card that holds a
 * group's row entry and paints the chip - a white (theme panel color) rounded rect at the
 * chip's own geometry. Per the round-6 item-4 eye-pass amendment, the border line also uses
 * the theme panel color: the chip reads as a borderless white card against the strip's
 * window background.
 * <p>
 * The fill is painted in {@link #paintComponent(Graphics)} (the first of JComponent's paint
 * passes: paintComponent, then the border, then the children), so it sits BEHIND both the
 * border line and the entry's controls and cannot cover them; the card stays non-opaque, so
 * the strip's window background shows through in the gaps. The fill is a rounded rect at the
 * chip's arc (1 px inside the border line), so it cannot bleed past the arc at the corners or
 * flow out onto the strip.
 * The chip's border (the rounded line plus the inner padding) is carried on the card, so the
 * per-side inset is {@link JIPipeDesktopToolBarDesign.Island#chipInset()} and the row-height
 * and solver budget are unchanged from the round-5 chip border.
 */
class JIPipeDesktopToolBarChipCard extends JPanel {

    JIPipeDesktopToolBarChipCard(JComponent entry) {
        super(new BorderLayout());
        setOpaque(false);
        setBorder(createChipBorder());
        add(entry, BorderLayout.CENTER);
    }

    /**
     * @return the chip border: the 1 px rounded line in the theme panel color (the round-6
     * item-4 eye-pass amendment; arc {@link JIPipeDesktopToolBarDesign.Island#CORNER_SIZE})
     * plus the inner padding, so the per-side inset is the island's
     * {@link JIPipeDesktopToolBarDesign.Island#chipInset()}
     */
    private static Border createChipBorder() {
        return BorderFactory.createCompoundBorder(
                new RoundedLineBorder(ThemeUtils.getCurrentStyle().getPanelBackground(),
                        JIPipeDesktopToolBarDesign.Island.BORDER, JIPipeDesktopToolBarDesign.Island.CORNER_SIZE),
                BorderFactory.createEmptyBorder(
                        JIPipeDesktopToolBarDesign.Island.INNER_PADDING, JIPipeDesktopToolBarDesign.Island.INNER_PADDING,
                        JIPipeDesktopToolBarDesign.Island.INNER_PADDING, JIPipeDesktopToolBarDesign.Island.INNER_PADDING));
    }

    @Override
    protected void paintComponent(Graphics g) {
        // The chip fill: a plain rounded rect at the chip's own geometry, in the theme panel
        // color (white). Painted in paintComponent (the first paint pass, before the border
        // and the children), so it sits behind both the border line and the entry's controls.
        // The 1 px inset keeps the fill inside the border line, so it cannot flow out past
        // the chip
        Graphics2D g2 = (Graphics2D) g.create();
        try {
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setColor(JIPipeDesktopToolBarDesign.Island.chipFillColor());
            int arc = JIPipeDesktopToolBarDesign.Island.CORNER_SIZE;
            g2.fillRoundRect(1, 1, Math.max(0, getWidth() - 2), Math.max(0, getHeight() - 2), arc, arc);
        } finally {
            g2.dispose();
        }
    }
}
