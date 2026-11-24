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

import java.util.Optional;

/**
 * A rectangle on the graph canvas grid, in whole grid cells (one cell is 25 x 25 px at zoom 1.0).
 * The rectangle covers the cells {@code [x, x + width)} x {@code [y, y + height)}.
 * This is the geometry unit of the agent placement protocol's overlap checks.
 *
 * @param x      the leftmost cell column
 * @param y      the topmost cell row
 * @param width  the size in cells, along the x axis
 * @param height the size in cells, along the y axis
 */
public record GridRect(int x, int y, int width, int height) {

    /**
     * Returns a rectangle grown by the given number of cells on every side
     * (a footprint expanded by one cell is the hard border around a node).
     * Negative values shrink the rectangle.
     *
     * @param cells the number of cells to add on every side
     * @return the expanded rectangle
     */
    public GridRect expandedBy(int cells) {
        return new GridRect(x - cells, y - cells, width + 2 * cells, height + 2 * cells);
    }

    /**
     * Checks whether this rectangle and the other rectangle share at least one whole cell.
     * Rectangles with a non-positive size never intersect.
     *
     * @param other the other rectangle
     * @return if the rectangles intersect
     */
    public boolean intersects(GridRect other) {
        return Math.max(x, other.x) < Math.min(x + width, other.x + other.width)
                && Math.max(y, other.y) < Math.min(y + height, other.y + other.height);
    }

    /**
     * Computes the overlapping rectangle of this rectangle and the other rectangle.
     *
     * @param other the other rectangle
     * @return the intersection, or empty if the rectangles do not intersect
     */
    public Optional<GridRect> intersection(GridRect other) {
        if (!intersects(other)) {
            return Optional.empty();
        }
        int left = Math.max(x, other.x);
        int top = Math.max(y, other.y);
        int right = Math.min(x + width, other.x + other.width);
        int bottom = Math.min(y + height, other.y + other.height);
        return Optional.of(new GridRect(left, top, right - left, bottom - top));
    }
}
