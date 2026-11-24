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

import java.util.List;

/**
 * The seam between the headless automation layer and the desktop's live
 * canvas views, for the agent placement protocol. Everything that needs the
 * state of an open view (the zoom gate, the placement capture, the commit
 * paths' project-modified mark) programs against this interface; the
 * production implementation is registered by the desktop wiring (Task 12)
 * via {@link PlacementViews}. With no access registered, headless contexts
 * follow the grid-space rules: the gate passes trivially and captures render
 * model-space at scale 1.0.
 * <p>
 * Compartment keys are compartment UUID strings; the empty string is the
 * no-compartment key (the placement package's existing convention).
 */
public interface PlacementViewAccess {

    /**
     * Returns the current zoom of the open canvas view of the compartment,
     * or null when no view is open for it (a zoom is only defined while a
     * view exists).
     *
     * @param compartmentKey the compartment key
     * @return the zoom, or null if no view is open for the compartment
     */
    Double compartmentZoom(String compartmentKey);

    /**
     * Renders a model-space image of a grid region of the compartment's
     * graph: the proposed outlines drawn in their real footprints over the
     * rendered region (the placement capture, Task 6). The render is
     * model-space and exact regardless of the view state: without an open
     * view it renders model-space at scale 1.0 (the coordinate contract).
     *
     * @param compartmentKey the compartment key
     * @param region         the region to render, in grid cells
     * @param outlines       the outlines to draw over the region
     * @return the rendered region, or null when no canvas is available for
     * the compartment (the caller reports an error, the same convention as
     * the screenshot source's null canvas)
     */
    PlacementRender renderPlacementRegion(String compartmentKey, GridRect region, List<PlacementOutline> outlines);

    /**
     * Marks the project as modified, attributed to a commit in the
     * compartment (the same mark the interactive edit paths perform).
     *
     * @param compartmentKey the compartment key
     */
    void markProjectModified(String compartmentKey);
}
