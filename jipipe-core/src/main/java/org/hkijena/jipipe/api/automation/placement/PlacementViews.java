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
 * The static holder of the {@link PlacementViewAccess} seam: the same
 * pattern as <code>ScreenshotOperations.setSource</code>. The desktop wiring
 * registers the production access when a project window is available (Task
 * 12) and removes it on shutdown; tests register stubs. Consumers read
 * {@link #get()} and handle null (no access registered): headless contexts
 * follow the grid-space rules of the placement protocol.
 */
public final class PlacementViews {

    private static volatile PlacementViewAccess access;

    private PlacementViews() {
    }

    /**
     * Registers the view access. Called by the desktop application wiring
     * and by tests.
     *
     * @param access the access to register
     */
    public static void set(PlacementViewAccess access) {
        PlacementViews.access = access;
    }

    /**
     * Returns the registered view access, or null if none is active.
     *
     * @return the registered access, or null
     */
    public static PlacementViewAccess get() {
        return access;
    }

    /**
     * Removes the registered access (used on shutdown and by tests).
     */
    public static void clear() {
        access = null;
    }
}
