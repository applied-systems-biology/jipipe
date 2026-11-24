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

/**
 * An outline drawn over a placement capture: the proposed node at the
 * tested spot (kind {@code proposed}, rendered red) or the tested node at
 * its current position (kind {@code current}, rendered cyan, for moves).
 * Unknown kinds are refused: the renderer must know how to draw every
 * outline it is given.
 *
 * @param rect the outlined rect, in grid cells
 * @param kind the outline kind: {@code proposed} (red) or {@code current} (cyan)
 */
public record PlacementOutline(GridRect rect, String kind) {

    /**
     * Validates the kind: only {@code proposed} and {@code current} are
     * defined; anything else throws.
     */
    public PlacementOutline {
        if (!"proposed".equals(kind) && !"current".equals(kind)) {
            throw new IllegalArgumentException("Unknown outline kind: " + kind + " (supported: proposed, current)");
        }
    }
}
