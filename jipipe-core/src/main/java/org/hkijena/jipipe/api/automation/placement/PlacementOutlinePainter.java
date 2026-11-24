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

package org.hkijena.jipipe.api.automation.placement;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.Rectangle2D;
import java.awt.image.BufferedImage;
import java.util.List;

/**
 * The outline painter of the placement capture: draws the outlines of the
 * agent placement protocol over a rendered region image. The proposed
 * outline is drawn red, the current outline cyan, both with a 3 px stroke
 * on the rect's border path (the stroke straddles the border: half of it
 * inside the rect, half outside; the rect interior stays untouched so the
 * rendered canvas shows through).
 * <p>
 * The painter is pure Java2D on the given image: deterministic (antialiasing
 * off, fixed colors and stroke), headless-testable, and independent of any
 * live view. The grid-to-image mapping is the coordinate contract: an image
 * pixel is {@code (grid - gridOrigin) * 25 * scale}, where 25 is
 * {@link PlacementCapture#CELL_PX} (the canvas grid cell size at zoom 1.0).
 */
public final class PlacementOutlinePainter {

    /**
     * The color of a {@code proposed} outline (the tested spot).
     */
    public static final Color PROPOSED_COLOR = Color.RED;

    /**
     * The color of a {@code current} outline (the tested node's present
     * position, for moves).
     */
    public static final Color CURRENT_COLOR = Color.CYAN;

    /**
     * The outline stroke width in pixels.
     */
    public static final float STROKE_WIDTH_PX = 3.0f;

    private static final BasicStroke OUTLINE_STROKE = new BasicStroke(STROKE_WIDTH_PX);

    private PlacementOutlinePainter() {
    }

    /**
     * Paints the outlines onto the image.
     *
     * @param image      the image to paint on (modified in place)
     * @param gridOrigin the grid coordinate of the image's top-left pixel
     * @param scale      the render scale of the image (1.0 unless downscaled)
     * @param outlines   the outlines to draw (null or empty paints nothing)
     */
    public static void paint(BufferedImage image, GridPos gridOrigin, double scale, List<PlacementOutline> outlines) {
        if (image == null || outlines == null || outlines.isEmpty()) {
            return;
        }
        Graphics2D graphics = image.createGraphics();
        try {
            graphics.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_OFF);
            graphics.setStroke(OUTLINE_STROKE);
            for (PlacementOutline outline : outlines) {
                graphics.setColor("proposed".equals(outline.kind()) ? PROPOSED_COLOR : CURRENT_COLOR);
                int x = (int) Math.round((outline.rect().x() - gridOrigin.x()) * PlacementCapture.CELL_PX * scale);
                int y = (int) Math.round((outline.rect().y() - gridOrigin.y()) * PlacementCapture.CELL_PX * scale);
                int width = (int) Math.round(outline.rect().width() * PlacementCapture.CELL_PX * scale);
                int height = (int) Math.round(outline.rect().height() * PlacementCapture.CELL_PX * scale);
                // The outline path is exactly the rect border
                graphics.draw(new Rectangle2D.Double(x, y, width, height));
            }
        } finally {
            graphics.dispose();
        }
    }
}
