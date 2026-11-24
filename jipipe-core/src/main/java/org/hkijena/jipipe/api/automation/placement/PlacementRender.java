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

import java.awt.image.BufferedImage;

/**
 * A model-space render of a grid region (the placement capture's image
 * payload). A cropped or downscaled image stays interpretable: a grid
 * coordinate is {@code gridOrigin + pixel offset / 25 / scale} (the origin
 * receipt of the coordinate contract).
 *
 * @param image      the rendered image
 * @param gridOrigin the grid coordinate of the image's top-left pixel
 * @param scale      the render scale (1.0 unless the renderer downscaled)
 */
public record PlacementRender(BufferedImage image, GridPos gridOrigin, double scale) {
}
