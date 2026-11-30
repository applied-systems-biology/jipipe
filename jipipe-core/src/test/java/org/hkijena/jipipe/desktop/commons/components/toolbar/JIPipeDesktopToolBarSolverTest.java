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

    private static GroupState[] solve(int availableWidth, List<DegradableGroup> groups) {
        GroupState[] out = new GroupState[groups.size()];
        // Qualified call: this helper shadows the static import of the 3-argument solve (JLS 6.4.1)
        JIPipeDesktopToolBarSolver.solve(availableWidth, groups, out);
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
        // 900 needed, 720 available: only TERTIARY's 300->110 fits
        assertArrayEquals(new GroupState[]{GroupState.EXPANDED, GroupState.EXPANDED, GroupState.COLLAPSED_MENU},
                solve(720, list));
    }

    @Test
    void collapseBeatsDrawerWithinATier() {
        List<DegradableGroup> list = new ArrayList<>(List.of(
                new DegradableGroup(Tier.PRIMARY, 0, 300, 110, false),
                new DegradableGroup(Tier.PRIMARY, 1, 300, 110, false)));
        // 600 needed, 400 available: one collapse to 410 still overflows, so the second collapses (220) before any drawer
        assertArrayEquals(new GroupState[]{GroupState.COLLAPSED_MENU, GroupState.COLLAPSED_MENU},
                solve(400, list));
    }

    @Test
    void drawerOnlyWhenCollapseCannotRecover() {
        List<DegradableGroup> list = new ArrayList<>(List.of(
                new DegradableGroup(Tier.SECONDARY, 0, 300, 200, false)));
        GroupState[] out = new GroupState[list.size()];
        // The return is the number of groups in the drawer (happy path)
        int drawers = JIPipeDesktopToolBarSolver.solve(100, list, out);
        assertEquals(1, drawers);
        assertArrayEquals(new GroupState[]{GroupState.DRAWER}, out);
    }

    @Test
    void sameTierTiesUseReverseInsertionOrder() {
        List<DegradableGroup> list = new ArrayList<>(List.of(
                new DegradableGroup(Tier.PRIMARY, 0, 300, 110, false),
                new DegradableGroup(Tier.PRIMARY, 1, 300, 110, false)));
        // 600 needed, 490 available: exactly one collapse suffices (410); the later group collapses
        assertArrayEquals(new GroupState[]{GroupState.EXPANDED, GroupState.COLLAPSED_MENU},
                solve(490, list));
    }

    @Test
    void highestTierCollapsesBeforeLowerTierDrawers() {
        List<DegradableGroup> list = new ArrayList<>(List.of(
                new DegradableGroup(Tier.PRIMARY, 0, 300, 110, false),
                new DegradableGroup(Tier.TERTIARY, 0, 300, 110, false)));
        // 600 needed, 300 available: TERTIARY collapses to 110 (410 still too wide), then drawers; PRIMARY must not hit the drawer first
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
        int drawers = JIPipeDesktopToolBarSolver.solve(10, list, new GroupState[list.size()]);
        assertEquals(3, drawers);
    }

    @Test
    void deadEndReturnsSimulatedDrawerCountAndRevertsOutToExpanded() {
        List<DegradableGroup> list = List.of(
                new DegradableGroup(Tier.ANCHOR, 0, 400, 400, false),
                new DegradableGroup(Tier.PRIMARY, 0, 300, 110, false));
        GroupState[] out = new GroupState[list.size()];
        // Impossible width: the ANCHOR alone exceeds it and no group can degrade further. The
        // documented dead-end contract: the return is the drawer count the simulation reached
        // while out is reverted to the initial states (all EXPANDED here since no group is
        // menu-only), so consumers re-measure and detect the unrecoverable overflow
        int drawers = JIPipeDesktopToolBarSolver.solve(10, list, out);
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
        // 410 needed, 350 available: the anchor can never degrade, so the menu-only group
        // is the only victim and goes to the drawer (300 + 24 chevron = 324 <= 350)
        assertArrayEquals(new GroupState[]{GroupState.DRAWER, GroupState.EXPANDED},
                solve(350, list));
    }

    @Test
    void menuOnlyAnchorStaysMenuAtAnyWidth() {
        List<DegradableGroup> list = List.of(
                new DegradableGroup(Tier.ANCHOR, 0, 110, 110, true));
        GroupState[] out = new GroupState[1];
        int drawers = JIPipeDesktopToolBarSolver.solve(10, list, out);
        assertEquals(0, drawers);
        assertArrayEquals(new GroupState[]{GroupState.COLLAPSED_MENU}, out);
    }

    @Test
    void menuOnlyGroupCountsAtCollapsedWidthInTheBudget() {
        List<DegradableGroup> list = List.of(
                new DegradableGroup(Tier.PRIMARY, 0, 300, 110, true),
                new DegradableGroup(Tier.PRIMARY, 1, 300, 110, false));
        // The menu-only group counts at its collapsed width (110) in the budget: the
        // normal group collapses (collapse beats drawer within a tier) and 110 + 110
        // fits exactly at 220
        assertArrayEquals(new GroupState[]{GroupState.COLLAPSED_MENU, GroupState.COLLAPSED_MENU},
                solve(220, list));
    }
}
