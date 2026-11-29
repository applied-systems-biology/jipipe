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

package org.hkijena.jipipe.utils.ui;

import org.hkijena.jipipe.utils.ThemeUtils;
import javax.swing.*;
import java.awt.*;
import java.io.Serializable;

/**
 * Reusable circular progress icon. Draws a ring with a filled arc representing
 * the progress fraction in the specified color.
 * <p>
 * The icon size is 16x16 by default. Subclass and override
 * {@link #resolveColor()} to pick the arc color based on the fraction.
 * </p>
 */
public class CircularProgressIcon implements Icon, Serializable {

    private final int size;
    private double fraction = 0.0;

    /**
     * Creates a 16x16 icon at 0% progress.
     */
    public CircularProgressIcon() {
        this(16);
    }

    /**
     * @param size the icon width and height in pixels
     */
    public CircularProgressIcon(int size) {
        this.size = size;
    }

    /**
     * @return the current progress fraction (0.0 to 1.0+)
     */
    public double getFraction() {
        return fraction;
    }

    /**
     * Sets the progress fraction.
     *
     * @param fraction the progress fraction (0.0 to 1.0+)
     */
    public void setFraction(double fraction) {
        this.fraction = fraction;
    }

    /**
     * Returns the arc color. Subclasses can override to pick a color
     * based on {@link #getFraction()}.
     *
     * @return the arc color
     */
    protected Color resolveColor() {
        return ThemeUtils.getCurrentStyle().getPrimaryColor();
    }

    @Override
    public void paintIcon(Component c, Graphics g, int x, int y) {
        Graphics2D g2 = (Graphics2D) g.create();
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);

        int ringSize = size - 2;
        int arcAngle = (int) Math.round(fraction * 360.0);

        // Background ring (unfilled portion)
        g2.setColor(ThemeUtils.getCurrentStyle().getBorderColor());
        g2.setStroke(new BasicStroke(2, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        g2.drawOval(x + 1, y + 1, ringSize - 1, ringSize - 1);

        // Filled arc
        if (fraction > 0.0) {
            g2.setColor(resolveColor());
            g2.drawArc(x + 1, y + 1, ringSize - 1, ringSize - 1, 90, -arcAngle);
        }

        g2.dispose();
    }

    @Override
    public int getIconWidth() {
        return size;
    }

    @Override
    public int getIconHeight() {
        return size;
    }
}
