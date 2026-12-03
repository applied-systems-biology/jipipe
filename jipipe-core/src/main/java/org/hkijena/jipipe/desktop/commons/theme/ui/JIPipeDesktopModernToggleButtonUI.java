package org.hkijena.jipipe.desktop.commons.theme.ui;

import org.hkijena.jipipe.utils.ui.RoundedLineBorder;

import javax.swing.*;
import javax.swing.border.Border;
import javax.swing.border.CompoundBorder;
import javax.swing.plaf.ComponentUI;
import javax.swing.plaf.basic.BasicToggleButtonUI;
import java.awt.*;

public class JIPipeDesktopModernToggleButtonUI extends BasicToggleButtonUI {

    private static final int ARC = 10;
    private static final int SPACING = 2;

    public static ComponentUI createUI(JComponent c) {
        return new JIPipeDesktopModernToggleButtonUI();
    }

    @Override
    protected void paintButtonPressed(Graphics g, AbstractButton b) {
        Graphics2D g2 = (Graphics2D) g.create();
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g2.setColor(UIManager.getColor("ToggleButton.select"));
        RoundedLineBorder outline = roundedOutline(b.getBorder());
        if (outline != null) {
            // The button carries a rounded outline (the theme's ToggleButton.border nests it
            // inside empty margins): fit the fill to it, so the toggled state reads as one
            // pill whose corners follow the outline (owner report 2026-12-03: the inset
            // chip-shaped fill left background slivers inside the outline's corners)
            int corner = outline.getCornerSize();
            g2.fillRoundRect(1, 1, b.getWidth() - 2, b.getHeight() - 2, corner, corner);
        } else {
            g2.fillRoundRect(SPACING, SPACING, b.getWidth() - SPACING * 2, b.getHeight() - SPACING * 2, ARC, ARC);
        }
        g2.dispose();
    }

    @Override
    public void installDefaults(AbstractButton b) {
        super.installDefaults(b);
        b.setContentAreaFilled(false);
        b.setOpaque(false);
        b.setFocusPainted(false);
        b.setBorderPainted(true);
    }

    @Override
    protected void paintText(Graphics g, JComponent c, Rectangle textRect, String text) {
        AbstractButton b = (AbstractButton) c;
        // Metal's text-AA hint is "default", which defers to the global antialiasing hint, and
        // Swing's global default is OFF: toggle text renders with hard aliased edges (owner
        // report 2026-12-04: the progress panel's Follow button). The checkbox labels next to
        // the toggles only look smooth by accident - their icon painter leaks a global AA=ON
        // into the text pass that follows it. One explicit text-AA graphics for both states,
        // so the toggles match the checkboxes.
        if (!(g instanceof Graphics2D)) {
            super.paintText(g, c, textRect, text);
            return;
        }
        Graphics2D g2 = (Graphics2D) g.create();
        try {
            g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            if (b.getModel().isEnabled()) {
                super.paintText(g2, c, textRect, text);
                return;
            }
            // BasicButtonUI renders disabled text as an engraved two-pass effect derived from the
            // button's background (a brighter pass at the base position, a darker pass one pixel
            // up and left). On the dark styles the background is near-black, so the engraving is
            // a barely visible dark-on-dark (owner report 2026-12-03: the progress panel's
            // disabled Follow button). One flat pass in the theme's disabled text color instead,
            // matching the flat disabled text of the Metal buttons.
            Color disabledText = UIManager.getColor("ToggleButton.disabledText");
            if (disabledText == null) {
                disabledText = b.getForeground();
            }
            g2.setColor(disabledText);
            FontMetrics fontMetrics = c.getFontMetrics(c.getFont());
            g2.drawString(text, textRect.x, textRect.y + fontMetrics.getAscent());
        } finally {
            g2.dispose();
        }
    }

    /**
     * @param border the button's border
     * @return the rounded outline in the border chain, or null for borders without one (the
     * flat empty borders of the toolbar's chip buttons)
     */
    private static RoundedLineBorder roundedOutline(Border border) {
        if (border instanceof RoundedLineBorder rounded) {
            return rounded;
        }
        if (border instanceof CompoundBorder compound) {
            RoundedLineBorder outside = roundedOutline(compound.getOutsideBorder());
            return outside != null ? outside : roundedOutline(compound.getInsideBorder());
        }
        return null;
    }
}
