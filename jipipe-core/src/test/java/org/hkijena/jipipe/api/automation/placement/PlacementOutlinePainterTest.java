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

import org.junit.jupiter.api.Test;

import java.awt.Color;
import java.awt.image.BufferedImage;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Tests the outline painter of the placement capture: the proposed outline
 * is drawn red and the current outline cyan, with a 3 px stroke at their
 * rect borders, and the rect interiors stay untouched (the underlying
 * canvas render shows through). Pure Java2D on a plain image: no Swing, no
 * canvas.
 */
class PlacementOutlinePainterTest {

    /**
     * Paints one proposed and one current outline over a plain white image
     * and checks the rect borders and interiors by pixel: the border pixels
     * carry the exact red/cyan RGB, the interiors and the area outside the
     * outlines stay white (untouched).
     */
    @Test
    void outlinePainterDrawsRedProposedAndCyanCurrent() {
        BufferedImage image = new BufferedImage(300, 250, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < image.getHeight(); y++) {
            for (int x = 0; x < image.getWidth(); x++) {
                image.setRGB(x, y, Color.WHITE.getRGB());
            }
        }
        // One grid cell is 25 px at zoom 1.0: the proposed rect covers the
        // pixels [25, 100) x [25, 75), the current rect [150, 200) x [100, 150)
        List<PlacementOutline> outlines = List.of(
                new PlacementOutline(new GridRect(1, 1, 3, 2), "proposed"),
                new PlacementOutline(new GridRect(6, 4, 2, 2), "current"));

        PlacementOutlinePainter.paint(image, new GridPos(0, 0), 1.0, outlines);

        // The proposed rect border is red: the top-left corner and the edge
        // midpoints of the top and left edges
        assertEquals(Color.RED.getRGB(), image.getRGB(25, 25));
        assertEquals(Color.RED.getRGB(), image.getRGB(50, 25));
        assertEquals(Color.RED.getRGB(), image.getRGB(25, 50));
        // The proposed rect interior is untouched
        assertEquals(Color.WHITE.getRGB(), image.getRGB(50, 50));

        // The current rect border is cyan: the top-left corner and the edge
        // midpoints of the top and left edges
        assertEquals(Color.CYAN.getRGB(), image.getRGB(150, 100));
        assertEquals(Color.CYAN.getRGB(), image.getRGB(175, 100));
        assertEquals(Color.CYAN.getRGB(), image.getRGB(150, 125));
        // The current rect interior is untouched
        assertEquals(Color.WHITE.getRGB(), image.getRGB(175, 125));

        // Far outside both outlines: untouched
        assertEquals(Color.WHITE.getRGB(), image.getRGB(0, 0));
    }
}
