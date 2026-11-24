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

import org.hkijena.jipipe.utils.StringUtils;

/**
 * The zoom gate of the agent placement protocol's coordinate contract:
 * placement operations are refused while the target compartment's open
 * canvas view is not at 100 percent zoom, because the agent measures what it
 * sees and what it sees is usually a live-view screenshot whose pixels
 * depend on the live zoom. The gate makes that measurement source valid
 * (screen = grid x 25). With no view open for the compartment (or no view
 * access registered at all), the gate passes trivially: grid space rules,
 * and captures render model-space at scale 1.0.
 */
public final class PlacementGate {

    /**
     * The zoom comparison tolerance. Zoom is set in 0.05 steps, so every
     * zoom the zoom step actions set differs from 1.0 by at least 0.05; the
     * tolerance only absorbs floating-point noise from zoom step
     * accumulation (around 1e-16 scale), which is far below any pixel-level
     * effect (1e-9 zoom deviation is 2.5e-8 px per 25 px cell) and cannot
     * pass a real 95 or 105 percent zoom. Exact equality would dead-lock a
     * view whose accumulated zoom landed one ULP off 1.0: no zoom step
     * action could repair it.
     */
    private static final double ZOOM_TOLERANCE = 1e-9;

    private PlacementGate() {
    }

    /**
     * Enforces the zoom gate for a placement operation in the compartment.
     *
     * @param compartmentKey the compartment key (compartment UUID string,
     *                       the empty string for no compartment)
     * @throws IllegalArgumentException if the compartment's open view is not
     *                                  at 100 percent zoom; the message
     *                                  carries the current zoom and the
     *                                  instruction to fix it
     */
    public static void requireZoom100(String compartmentKey) {
        PlacementViewAccess access = PlacementViews.get();
        if (access == null) {
            return;
        }
        String key = StringUtils.nullToEmpty(compartmentKey);
        Double zoom = access.compartmentZoom(key);
        if (zoom == null) {
            return;
        }
        if (Math.abs(zoom - 1.0) > ZOOM_TOLERANCE) {
            throw new IllegalArgumentException("Placement refused: the open canvas view of compartment '"
                    + key + "' is not at 100 percent zoom (current_zoom: " + zoom
                    + "). Set the view zoom to 100 percent via the zoom fire action"
                    + " (fire_action with action-id org.hkijena.jipipe.graph.zoom-reset),"
                    + " then retry the placement.");
        }
    }
}
