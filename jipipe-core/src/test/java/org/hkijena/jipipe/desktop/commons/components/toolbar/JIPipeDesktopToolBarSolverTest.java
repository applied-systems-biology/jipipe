package org.hkijena.jipipe.desktop.commons.components.toolbar;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.hkijena.jipipe.desktop.commons.components.toolbar.JIPipeDesktopToolBarSolver.*;
import static org.junit.jupiter.api.Assertions.*;

class JIPipeDesktopToolBarSolverTest {

    private static List<DegradableGroup> groups(int... widths) {
        List<DegradableGroup> list = new ArrayList<>();
        for (int w : widths) {
            list.add(new DegradableGroup(Tier.PRIMARY, 0, w, 110, false));
        }
        return list;
    }

    /**
     * The inter-group spacing the toolbar's measurement folds into every group width
     * (the flat design's separator width; any value exercises the solver's gap arithmetic
     * identically)
     */
    static final int SPACING = 11;

    private static GroupState[] solve(int availableWidth, List<DegradableGroup> groups) {
        GroupState[] out = new GroupState[groups.size()];
        // Qualified call: this helper shadows the static import of the 4-argument solve (JLS 6.4.1)
        JIPipeDesktopToolBarSolver.solve(availableWidth, groups, SPACING, out);
        return out;
    }

    @Test
    void everythingExpandedWhenItFits() {
        assertArrayEquals(new GroupState[]{GroupState.EXPANDED, GroupState.EXPANDED},
                solve(1000, groups(300, 300)));
    }

    @Test
    void lowestTierCollapsesFirst() {
        List<DegradableGroup> list = new ArrayList<>(List.of(
                new DegradableGroup(Tier.PRIMARY, 0, 300, 110, false),
                new DegradableGroup(Tier.SECONDARY, 0, 300, 110, false),
                new DegradableGroup(Tier.TERTIARY, 0, 300, 110, false)));
        // 889 painted (900 measured), 720 available: only TERTIARY's 300->110
        // collapse fits (699 painted)
        assertArrayEquals(new GroupState[]{GroupState.EXPANDED, GroupState.EXPANDED, GroupState.COLLAPSED_MENU},
                solve(720, list));
    }

    @Test
    void collapseBeatsDrawerWithinATier() {
        List<DegradableGroup> list = new ArrayList<>(List.of(
                new DegradableGroup(Tier.PRIMARY, 0, 300, 110, false),
                new DegradableGroup(Tier.PRIMARY, 1, 300, 110, false)));
        // 589 painted (600 measured), 390 available: one collapse to 399 painted still
        // overflows, so the second collapses (209 painted) before any drawer
        assertArrayEquals(new GroupState[]{GroupState.COLLAPSED_MENU, GroupState.COLLAPSED_MENU},
                solve(390, list));
    }

    @Test
    void drawerOnlyWhenCollapseCannotRecover() {
        List<DegradableGroup> list = new ArrayList<>(List.of(
                new DegradableGroup(Tier.SECONDARY, 0, 300, 200, false)));
        GroupState[] out = new GroupState[list.size()];
        // The return is the number of groups in the drawer (happy path)
        int drawers = JIPipeDesktopToolBarSolver.solve(100, list, SPACING, out);
        assertEquals(1, drawers);
        assertArrayEquals(new GroupState[]{GroupState.DRAWER}, out);
    }

    @Test
    void sameTierTiesUseReverseInsertionOrder() {
        List<DegradableGroup> list = new ArrayList<>(List.of(
                new DegradableGroup(Tier.PRIMARY, 0, 300, 110, false),
                new DegradableGroup(Tier.PRIMARY, 1, 300, 110, false)));
        // 589 painted (600 measured), 490 available: exactly one collapse
        // suffices (399 painted); the later group collapses
        assertArrayEquals(new GroupState[]{GroupState.EXPANDED, GroupState.COLLAPSED_MENU},
                solve(490, list));
    }

    @Test
    void highestTierCollapsesBeforeLowerTierDrawers() {
        List<DegradableGroup> list = new ArrayList<>(List.of(
                new DegradableGroup(Tier.PRIMARY, 0, 300, 110, false),
                new DegradableGroup(Tier.TERTIARY, 0, 300, 110, false)));
        // 589 painted (600 measured), 300 available: TERTIARY collapses to 110 (399
        // painted, still too wide), then drawers; PRIMARY must not hit the drawer first
        assertArrayEquals(new GroupState[]{GroupState.COLLAPSED_MENU, GroupState.DRAWER},
                solve(300, list));
    }

    @Test
    void anchorsNeverDegrade() {
        List<DegradableGroup> list = new ArrayList<>(List.of(
                new DegradableGroup(Tier.ANCHOR, 0, 400, 400, false),
                new DegradableGroup(Tier.PRIMARY, 0, 200, 110, false)));
        assertArrayEquals(new GroupState[]{GroupState.EXPANDED, GroupState.EXPANDED}, solve(10, list));
    }

    @Test
    void determinismAtFixedWidth() {
        List<DegradableGroup> list = groups(300, 300, 200, 150);
        assertArrayEquals(solve(600, list), solve(600, list));
    }

    @Test
    void tinyWidthsTerminateAndCountDrawers() {
        List<DegradableGroup> list = groups(300, 300, 300);
        // Qualified call: no 2-argument static solve exists, and the helper shadows the static import
        int drawers = JIPipeDesktopToolBarSolver.solve(10, list, SPACING, new GroupState[list.size()]);
        assertEquals(3, drawers);
    }

    @Test
    void deadEndRevertsToInitialStates() {
        List<DegradableGroup> list = List.of(
                new DegradableGroup(Tier.ANCHOR, 0, 400, 400, false),
                new DegradableGroup(Tier.PRIMARY, 0, 300, 110, false));
        GroupState[] out = new GroupState[list.size()];
        // Impossible width: the ANCHOR alone exceeds it and no group can degrade further. The
        // documented dead-end contract: the return is the drawer count the simulation reached
        // while out is reverted to the initial states (all EXPANDED here since no group is
        // menu-only), so consumers re-measure and detect the unrecoverable overflow
        int drawers = JIPipeDesktopToolBarSolver.solve(10, list, SPACING, out);
        assertEquals(1, drawers);
        assertArrayEquals(new GroupState[]{GroupState.EXPANDED, GroupState.EXPANDED}, out);
    }

    @Test
    void menuOnlyGroupStartsCollapsedWhileOthersExpand() {
        List<DegradableGroup> list = List.of(
                new DegradableGroup(Tier.PRIMARY, 0, 300, 110, true),
                new DegradableGroup(Tier.PRIMARY, 1, 300, 110, false));
        // Plenty of width: the normal group expands, the menu-only group does not
        assertArrayEquals(new GroupState[]{GroupState.COLLAPSED_MENU, GroupState.EXPANDED},
                solve(1000, list));
    }

    @Test
    void menuOnlyGroupDegradesToDrawerUnderPressure() {
        List<DegradableGroup> list = List.of(
                new DegradableGroup(Tier.PRIMARY, 0, 300, 110, true),
                new DegradableGroup(Tier.ANCHOR, 1, 300, 110, false));
        // 410 measured, 350 available: the anchor can never degrade, so the menu-only
        // group is the only victim and goes to the drawer (the drawer-state row paints
        // 300 + 24 chevron - 11 = 313 <= 350)
        assertArrayEquals(new GroupState[]{GroupState.DRAWER, GroupState.EXPANDED},
                solve(350, list));
    }

    @Test
    void menuOnlyAnchorStaysMenuAtAnyWidth() {
        List<DegradableGroup> list = List.of(
                new DegradableGroup(Tier.ANCHOR, 0, 110, 110, true));
        GroupState[] out = new GroupState[1];
        int drawers = JIPipeDesktopToolBarSolver.solve(10, list, SPACING, out);
        assertEquals(0, drawers);
        assertArrayEquals(new GroupState[]{GroupState.COLLAPSED_MENU}, out);
    }

    @Test
    void menuOnlyGroupCountsAtCollapsedWidthInTheBudget() {
        List<DegradableGroup> list = List.of(
                new DegradableGroup(Tier.PRIMARY, 0, 300, 110, true),
                new DegradableGroup(Tier.PRIMARY, 1, 300, 110, false));
        // The menu-only group counts at its collapsed width (110) in the budget: the
        // normal group collapses (collapse beats drawer within a tier), leaving the
        // row to paint 110 + 110 - 11 = 209, which fits at 220
        assertArrayEquals(new GroupState[]{GroupState.COLLAPSED_MENU, GroupState.COLLAPSED_MENU},
                solve(220, list));
    }

    @Test
    void anOverflowOfExactlyOneSpacingStillFitsExpanded() {
        // The measurement folds one spacing into every shown group's width (300 each here),
        // but a row of two entries paints only one gap: the measured total of 600 exceeds
        // the available width by exactly one spacing. The solver's fit check subtracts the
        // over-reserved spacing (600 - 11 = 589 = the painted total), so the row stays
        // fully expanded instead of degrading (the old off-by-one fit check would have
        // collapsed the later group, reserving 600 - 11 - 11 = 578 of painted space)
        List<DegradableGroup> list = groups(300, 300);
        assertArrayEquals(new GroupState[]{GroupState.EXPANDED, GroupState.EXPANDED}, solve(589, list));
    }

    @Test
    void anOverflowOfMoreThanOneSpacingStillDegrades() {
        // The same row at 588 available: the measured total of 600 now exceeds the
        // available width by 12, one spacing plus 1 px. The painted total (589) still
        // overflows by 1 px, so the row must degrade: the later group collapses to 110
        // (300 + 110 - 11 painted at 399)
        List<DegradableGroup> list = groups(300, 300);
        assertArrayEquals(new GroupState[]{GroupState.EXPANDED, GroupState.COLLAPSED_MENU}, solve(588, list));
    }
}
