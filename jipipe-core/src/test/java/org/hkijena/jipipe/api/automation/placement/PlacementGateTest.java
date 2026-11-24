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

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests the placement zoom gate: placement operations are refused while the
 * target compartment's open canvas view is not at 100 percent zoom, because
 * the agent's screen-derived measurements are only exact at that zoom.
 * The gate reads the live zoom through the {@link PlacementViews} seam, so
 * these tests register stub access objects and never touch Swing. With no
 * access registered (headless contexts) or no open view for the compartment
 * (the access reports null), the gate passes trivially: grid space rules and
 * captures render model-space at scale 1.0.
 */
class PlacementGateTest {

    @AfterEach
    void clearViewAccess() {
        // The seam is a global holder: never leak a stub into other tests
        PlacementViews.clear();
    }

    /**
     * A compartment whose open view is at 75 percent zoom is refused with an
     * IllegalArgumentException whose message carries the current zoom
     * (current_zoom) and instructs the agent to set the view zoom to 100
     * percent via the zoom fire action.
     */
    @Test
    void zoomOtherThanOneIsRefused() {
        PlacementViews.set(fixedZoomAccess("comp-a", 0.75));
        IllegalArgumentException exception = assertThrows(IllegalArgumentException.class,
                () -> PlacementGate.requireZoom100("comp-a"));
        String message = exception.getMessage();
        assertTrue(message.contains("current_zoom"), "message must carry current_zoom: " + message);
        assertTrue(message.contains("0.75"), "message must carry the current zoom value: " + message);
        assertTrue(message.contains("100"), "message must name the 100 percent target: " + message);
        assertTrue(message.contains("fire_action"), "message must instruct via the zoom fire action: " + message);
    }

    /**
     * No open view passes: neither a registered access that reports no open
     * view for the compartment (null zoom) nor a context without any
     * registered access at all.
     */
    @Test
    void noOpenViewPasses() {
        PlacementViews.set(fixedZoomAccess("comp-a", null));
        assertDoesNotThrow(() -> PlacementGate.requireZoom100("comp-a"));
        PlacementViews.clear();
        assertDoesNotThrow(() -> PlacementGate.requireZoom100("comp-a"));
    }

    /**
     * A view at exactly 100 percent zoom passes the gate.
     */
    @Test
    void zoomExactlyOnePasses() {
        PlacementViews.set(fixedZoomAccess("comp-a", 1.0));
        assertDoesNotThrow(() -> PlacementGate.requireZoom100("comp-a"));
    }

    /**
     * A stub access whose compartment reports the fixed zoom (null = no open
     * view); other compartments report no open view. Rendering and the
     * modified mark are unused by the gate.
     */
    private static PlacementViewAccess fixedZoomAccess(String key, Double zoom) {
        return new PlacementViewAccess() {
            @Override
            public Double compartmentZoom(String compartmentKey) {
                return key.equals(compartmentKey) ? zoom : null;
            }

            @Override
            public PlacementRender renderPlacementRegion(String compartmentKey, GridRect region, List<PlacementOutline> outlines) {
                return null;
            }

            @Override
            public void markProjectModified(String compartmentKey) {
            }
        };
    }
}
