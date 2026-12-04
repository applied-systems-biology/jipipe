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

import org.hkijena.jipipe.utils.JIPipeDesktopSplitPane;
import org.junit.jupiter.api.Test;

import javax.swing.*;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The drag absorption and the re-application of a {@link JIPipeDesktopSplitPane.FixedRatio}
 * must share one denominator.
 * <p>
 * The absorption (a divider drag end) and the re-application (dock reopen, window resize)
 * are the two halves of the round trip that keeps a resized dock at its size. The
 * application goes through {@code JSplitPane.setDividerLocation(double)}, which multiplies
 * the fraction by the size minus the divider width. The absorption formerly divided by
 * {@code getMaximumDividerLocation()} - the size minus the divider width minus the bottom
 * component's minimum size - so every re-apply drifted the divider by that minimum: the
 * log dock shrank back toward its pre-drag size on every open/close cycle (owner report
 * 2026-12-04, work item 1432).
 */
class JIPipeDesktopSplitPaneRatioTest {

    @Test
    void draggedRatioRoundTripsThroughApplyRatioWithoutDrift() {
        JIPipeDesktopSplitPane pane = new JIPipeDesktopSplitPane(JIPipeDesktopSplitPane.TOP_BOTTOM,
                new JIPipeDesktopSplitPane.FixedRatio(0.66, true));
        pane.setSize(1200, 1250);

        // The user drags the divider (the field is set; the drag end absorbs the position)
        pane.setDividerLocation(695);
        pane.getRatio().onUpdated(pane, 695);

        // The absorption is proportional over the size minus the divider width - the same
        // base JSplitPane.setDividerLocation(double) multiplies by
        double expected = 695.0 / (1250 - pane.getDividerSize());
        assertEquals(expected, ((JIPipeDesktopSplitPane.FixedRatio) pane.getRatio()).getRatio(), 1e-9);

        // Re-applying (the dock reopen / window resize path) must land back on the dragged
        // position instead of drifting by the bottom component's minimum size
        pane.applyRatio();
        assertEquals(695, pane.getDividerLocation(), 1);
    }

    @Test
    void absorptionIsClampedToTheValidRange() {
        JIPipeDesktopSplitPane pane = new JIPipeDesktopSplitPane(JIPipeDesktopSplitPane.TOP_BOTTOM,
                new JIPipeDesktopSplitPane.FixedRatio(0.66, true));
        pane.setSize(1200, 1250);

        pane.getRatio().onUpdated(pane, -50);
        assertEquals(0.01, ((JIPipeDesktopSplitPane.FixedRatio) pane.getRatio()).getRatio(), 1e-9);

        pane.getRatio().onUpdated(pane, 5000);
        assertEquals(0.99, ((JIPipeDesktopSplitPane.FixedRatio) pane.getRatio()).getRatio(), 1e-9);
    }
}
