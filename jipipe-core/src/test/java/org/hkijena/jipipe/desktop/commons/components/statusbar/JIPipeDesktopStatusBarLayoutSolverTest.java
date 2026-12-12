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

package org.hkijena.jipipe.desktop.commons.components.statusbar;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Tests of {@link JIPipeDesktopStatusBarLayoutSolver}, the pure degrade
 * decision behind the adaptive status bar (issue #1482).
 */
public class JIPipeDesktopStatusBarLayoutSolverTest {

    private static final JIPipeDesktopStatusBarLayoutSolver.CollapsibleItem AUTHOR = new JIPipeDesktopStatusBarLayoutSolver.CollapsibleItem(0, 150, 40);
    private static final JIPipeDesktopStatusBarLayoutSolver.CollapsibleItem SERVER = new JIPipeDesktopStatusBarLayoutSolver.CollapsibleItem(1, 150, 40);

    @Test
    public void everythingFitsNothingCollapses() {
        JIPipeDesktopStatusBarLayoutSolver.Solution solution = JIPipeDesktopStatusBarLayoutSolver.solve(
                1000, 300, 200, List.of(AUTHOR, SERVER), 32);
        assertEquals(List.of(), solution.collapsedIndexes());
        assertEquals(200, solution.messageWidth(), "the message is not stretched beyond its full width");
    }

    @Test
    public void messageEllipsizesBeforeAnyControlCollapses() {
        // 600 - 300 fixed - 300 collapsibles leaves 0 for the message: the
        // rightmost collapsible degrades until the message reaches the floor
        JIPipeDesktopStatusBarLayoutSolver.Solution solution = JIPipeDesktopStatusBarLayoutSolver.solve(
                600, 300, 200, List.of(AUTHOR, SERVER), 32);
        assertEquals(List.of(1), solution.collapsedIndexes(), "only the rightmost collapsible degrades");
        assertEquals(110, solution.messageWidth());
    }

    @Test
    public void degradeProceedsRightToLeftUntilTheMessageReachesTheFloor() {
        JIPipeDesktopStatusBarLayoutSolver.Solution solution = JIPipeDesktopStatusBarLayoutSolver.solve(
                480, 300, 200, List.of(AUTHOR, SERVER), 32);
        assertEquals(List.of(1, 0), solution.collapsedIndexes(), "both collapsibles degrade, right to left");
        assertEquals(100, solution.messageWidth());
    }

    @Test
    public void extremeNarrowLeavesTheMessageAtZeroWithoutNegativeWidths() {
        JIPipeDesktopStatusBarLayoutSolver.Solution solution = JIPipeDesktopStatusBarLayoutSolver.solve(
                200, 150, 100, List.of(AUTHOR, SERVER), 32);
        assertEquals(List.of(1, 0), solution.collapsedIndexes());
        assertEquals(0, solution.messageWidth(), "no negative message width");
    }

    @Test
    public void anchoredFixedItemsAreNeverDegraded() {
        // The fixed width (AI item, memory meter, queues indicator) is not
        // reducible: the solver can only degrade the collapsibles
        JIPipeDesktopStatusBarLayoutSolver.Solution solution = JIPipeDesktopStatusBarLayoutSolver.solve(
                500, 350, 200, List.of(AUTHOR, SERVER), 32);
        assertEquals(List.of(1, 0), solution.collapsedIndexes());
        assertEquals(70, solution.messageWidth());
    }
}
