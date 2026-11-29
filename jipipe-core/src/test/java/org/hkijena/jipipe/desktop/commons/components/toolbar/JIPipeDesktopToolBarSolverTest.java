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
            list.add(new DegradableGroup(Tier.PRIMARY, 0, w, 110));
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
                new DegradableGroup(Tier.PRIMARY, 0, 300, 110),
                new DegradableGroup(Tier.SECONDARY, 0, 300, 110),
                new DegradableGroup(Tier.TERTIARY, 0, 300, 110)));
        // 900 needed, 720 available: only TERTIARY's 300->110 fits
        assertArrayEquals(new GroupState[]{GroupState.EXPANDED, GroupState.EXPANDED, GroupState.COLLAPSED_MENU},
                solve(720, list));
    }

    @Test
    void collapseBeatsDrawerWithinATier() {
        List<DegradableGroup> list = new ArrayList<>(List.of(
                new DegradableGroup(Tier.PRIMARY, 0, 300, 110),
                new DegradableGroup(Tier.PRIMARY, 1, 300, 110)));
        // 600 needed, 400 available: one collapse to 410 still overflows, so the second collapses (220) before any drawer
        assertArrayEquals(new GroupState[]{GroupState.COLLAPSED_MENU, GroupState.COLLAPSED_MENU},
                solve(400, list));
    }

    @Test
    void drawerOnlyWhenCollapseCannotRecover() {
        List<DegradableGroup> list = new ArrayList<>(List.of(
                new DegradableGroup(Tier.SECONDARY, 0, 300, 200)));
        GroupState[] out = new GroupState[list.size()];
        // The return is the number of groups in the drawer (happy path)
        int drawers = JIPipeDesktopToolBarSolver.solve(100, list, out);
        assertEquals(1, drawers);
        assertArrayEquals(new GroupState[]{GroupState.DRAWER}, out);
    }

    @Test
    void sameTierTiesUseReverseInsertionOrder() {
        List<DegradableGroup> list = new ArrayList<>(List.of(
                new DegradableGroup(Tier.PRIMARY, 0, 300, 110),
                new DegradableGroup(Tier.PRIMARY, 1, 300, 110)));
        // 600 needed, 490 available: exactly one collapse suffices (410); the later group collapses
        assertArrayEquals(new GroupState[]{GroupState.EXPANDED, GroupState.COLLAPSED_MENU},
                solve(490, list));
    }

    @Test
    void highestTierCollapsesBeforeLowerTierDrawers() {
        List<DegradableGroup> list = new ArrayList<>(List.of(
                new DegradableGroup(Tier.PRIMARY, 0, 300, 110),
                new DegradableGroup(Tier.TERTIARY, 0, 300, 110)));
        // 600 needed, 300 available: TERTIARY collapses to 110 (410 still too wide), then drawers; PRIMARY must not hit the drawer first
        assertArrayEquals(new GroupState[]{GroupState.COLLAPSED_MENU, GroupState.DRAWER},
                solve(300, list));
    }

    @Test
    void anchorsNeverDegrade() {
        List<DegradableGroup> list = new ArrayList<>(List.of(
                new DegradableGroup(Tier.ANCHOR, 0, 400, 400),
                new DegradableGroup(Tier.PRIMARY, 0, 200, 110)));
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
                new DegradableGroup(Tier.ANCHOR, 0, 400, 400),
                new DegradableGroup(Tier.PRIMARY, 0, 300, 110));
        GroupState[] out = new GroupState[list.size()];
        // Impossible width: the ANCHOR alone exceeds it and no group can degrade further. The
        // documented dead-end contract: the return is the drawer count the simulation reached
        // while out is reverted to all EXPANDED, so consumers re-measure and detect the
        // unrecoverable overflow
        int drawers = JIPipeDesktopToolBarSolver.solve(10, list, out);
        assertEquals(1, drawers);
        assertArrayEquals(new GroupState[]{GroupState.EXPANDED, GroupState.EXPANDED}, out);
    }
}
