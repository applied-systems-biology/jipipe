package org.hkijena.jipipe.desktop.commons.components.toolbar;

import java.util.List;

/**
 * Pure layout decision for the adaptive toolbar (work item #1400).
 * No Swing: callers pass measured widths in and receive group states out.
 * A menu-only group is never presented expanded: it starts at the collapsed menu
 * presentation and degrades to the drawer under the usual victim selection.
 */
public final class JIPipeDesktopToolBarSolver {

    public static final int CHEVRON_GAP = 24;

    private JIPipeDesktopToolBarSolver() {
    }

    public enum Tier { ANCHOR, PRIMARY, SECONDARY, TERTIARY }

    public enum GroupState { EXPANDED, COLLAPSED_MENU, DRAWER }

    /**
     * A toolbar group with its measured widths in both presentations and its tier.
     * A group marked menu-only is never presented expanded: it starts at the collapsed menu
     * presentation and degrades to the drawer under the usual victim selection.
     */
    public record DegradableGroup(Tier tier, int order, int expandedWidth, int collapsedMenuWidth, boolean menuOnly) {
    }

    public static int chevronWidth() {
        return CHEVRON_GAP;
    }

    private static int widthOf(DegradableGroup group, GroupState state) {
        return switch (state) {
            case EXPANDED -> group.expandedWidth();
            case COLLAPSED_MENU -> group.collapsedMenuWidth();
            case DRAWER -> 0;
        };
    }

    private static boolean canDegrade(DegradableGroup group, GroupState state) {
        return group.tier() != Tier.ANCHOR && state != GroupState.DRAWER;
    }

    /**
     * Computes the per-group states that fit the available width and returns the number of groups in the drawer.
     * The measured group widths include one {@code interGroupSpacing} per shown group, folded in by the caller's
     * measurement, but a row of k shown entries paints only k-1 gaps, so the fit check subtracts one spacing from
     * the measured total (exact for k &gt;= 1, a no-op when nothing is shown on the row). On an unrecoverable dead
     * end (no group can be degraded further and the content still overflows) the method returns the simulated
     * drawer count while {@code out} is reverted to the initial states (EXPANDED, or
     * COLLAPSED_MENU for menu-only groups); consumers must re-measure to detect the unrecoverable overflow.
     *
     * @param availableWidth    the width the row may occupy
     * @param groups            the groups in row order, each width carrying one folded-in inter-group spacing
     * @param interGroupSpacing the design's inter-group spacing the measured widths fold in
     * @param out               receives the state of every group; {@code out.length} must equal {@code groups.size()}
     * @return the number of groups placed in the drawer
     */
    public static int solve(int availableWidth, List<DegradableGroup> groups, int interGroupSpacing, GroupState[] out) {
        for (int i = 0; i < out.length; i++) {
            out[i] = groups.get(i).menuOnly() ? GroupState.COLLAPSED_MENU : GroupState.EXPANDED;
        }

        while (true) {
            int total = 0;
            int drawers = 0;
            int shown = 0;
            for (int i = 0; i < groups.size(); i++) {
                total += widthOf(groups.get(i), out[i]);
                if (out[i] == GroupState.DRAWER) {
                    ++drawers;
                } else {
                    ++shown;
                }
            }
            if (drawers > 0) {
                total += chevronWidth();
            }
            // A row of k shown entries paints k-1 gaps: the measured total (k folded-in
            // spacings) over-reserves exactly one spacing, so subtract it back. The row
            // never ends with a trailing gap
            if (shown > 0) {
                total -= interGroupSpacing;
            }
            if (total <= availableWidth) {
                return drawers;
            }
            int victim = -1;
            for (int i = 0; i < groups.size(); i++) {
                if (!canDegrade(groups.get(i), out[i])) {
                    continue;
                }
                if (victim == -1) {
                    victim = i;
                    continue;
                }
                int byTier = Integer.compare(groups.get(i).tier().ordinal(), groups.get(victim).tier().ordinal());
                if (byTier > 0) {
                    victim = i;
                } else if (byTier == 0) {
                    if (out[i] != out[victim]) {
                        // Collapse beats drawer within a tier: finish the EXPANDED to COLLAPSED_MENU
                        // step of every group in the tier before any group is sent to the drawer.
                        if (out[i] == GroupState.EXPANDED) {
                            victim = i;
                        }
                    } else if (groups.get(i).order() >= groups.get(victim).order()) {
                        // Equal orders break to the later insertion index.
                        victim = i;
                    }
                }
            }
            if (victim == -1) {
                // Dead end: no group can be degraded further yet the content still does not fit, e.g. an
                // ANCHOR alone is wider than the available width. No degraded state will ever be laid out
                // in that case, so revert out to the initial states (EXPANDED, or COLLAPSED_MENU for
                // menu-only groups) and return the drawer count the simulation reached, which signals
                // that the overflow is unrecoverable.
                for (int i = 0; i < out.length; i++) {
                    out[i] = groups.get(i).menuOnly() ? GroupState.COLLAPSED_MENU : GroupState.EXPANDED;
                }
                return drawers;
            }
            out[victim] = out[victim] == GroupState.EXPANDED ? GroupState.COLLAPSED_MENU : GroupState.DRAWER;
        }
    }
}
