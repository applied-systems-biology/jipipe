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

package org.hkijena.jipipe.desktop.commons.components.toolbar;

import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.desktop.commons.components.layouts.JIPipeDesktopWrapLayout;
import org.hkijena.jipipe.desktop.commons.components.tools.JIPipeDesktopAnchoredTooltip;
import org.hkijena.jipipe.desktop.commons.components.zoom.JIPipeDesktopZoomControlUI;
import org.hkijena.jipipe.utils.UIUtils;

import javax.swing.*;
import javax.swing.event.PopupMenuEvent;
import javax.swing.event.PopupMenuListener;
import java.awt.*;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.hkijena.jipipe.desktop.commons.components.toolbar.JIPipeDesktopToolBarSolver.DegradableGroup;
import static org.hkijena.jipipe.desktop.commons.components.toolbar.JIPipeDesktopToolBarSolver.GroupState;
import static org.hkijena.jipipe.desktop.commons.components.toolbar.JIPipeDesktopToolBarSolver.Tier;
import static org.hkijena.jipipe.desktop.commons.components.toolbar.JIPipeDesktopToolBarSolver.chevronWidth;

/**
 * The adaptive toolbar (work item #1400): a single row of {@link Group}s that degrades per group
 * when the row is too narrow, following the pure decision of {@link JIPipeDesktopToolBarSolver}.
 * <p>
 * Consumers follow the ribbon lifecycle: {@link #clear()}, add groups and items, then
 * {@link #rebuild()}. The component never observes child component visibility, uses no timers,
 * and does all measurement and layout on the EDT.
 * <ul>
 *     <li>{@link Mode#INLINE}: the row degrades. {@code EXPANDED} groups show their items,
 *     {@code COLLAPSED_MENU} groups show one labelled menu button, and {@code DRAWER} groups are
 *     not on the row at all; they are listed in the chevron's drawer popup. The chevron renders
 *     icon-only and is only visible while at least one group is in the drawer; the drawer count
 *     lives in its tooltip.</li>
 *     <li>{@link Mode#PANEL}: the solver never runs. Groups are laid out left to right and all
 *     items are shown, wrapping onto additional rows when the row is too narrow (for hosts
 *     that prefer wrapping over collapsing; since round-5 ruling 2 no dock panel toolbar
 *     uses this mode).</li>
 * </ul>
 * <p>
 * The visual presentation is a {@link JIPipeDesktopToolBarDesign} chosen per host and
 * independent of the layout mode (round-5 ruling 1): the {@code Flat} design is the default
 * and reproduces the pre-design rendering exactly, while the {@code Island} design paints
 * the theme window background, renders every group as one white-filled rounded chip
 * separated by a fixed gap, and takes its side paddings from the design's fixed
 * {@code SIDE_PADDING} constant (round-6 ruling 1).
 * <p>
 * The managed types are the only way in: consumers add items exclusively through
 * {@link Group#addAction(JIPipeDesktopToolBarAction)} with items created by the static factories
 * of {@link JIPipeDesktopToolBarAction}. Raw component items have no public constructor or
 * entry point. Every toolbar control is normalized to the standard control height
 * (measured, never assumed), so each row has a definite height.
 */
public class JIPipeDesktopToolBar extends JPanel {

    /**
     * The horizontal margin the mockup gives the group separator on each side (the
     * approved mockup's {@code margin: 0 5px}).
     */
    static final int SEPARATOR_MARGIN = 5;

    /**
     * The width of the group separator between row entries: the 1 px line plus the
     * mockup's margin on both sides. Folded into the measured group widths so the solver's
     * total matches the composed row. Package-private: the presentation test pins the
     * solver-budget/separator coupling through it.
     */
    static final int GROUP_SEPARATOR_WIDTH = 1 + 2 * SEPARATOR_MARGIN;

    /**
     * The fixed vertical padding above and below the row (pure gap). Together with the
     * standard control height it defines the definite height of every toolbar.
     * Package-private: the design test pins the island row height through it.
     */
    static final int VERTICAL_PADDING = 6;

    public enum Mode {
        INLINE, PANEL
    }

    private final Mode mode;
    /**
     * The visual presentation of the row (round-5 ruling 1). The flat design is the default;
     * the island design is adopted per host through {@link #setDesign(JIPipeDesktopToolBarDesign)}.
     */
    private JIPipeDesktopToolBarDesign design = JIPipeDesktopToolBarDesign.Flat.INSTANCE;
    /**
     * The component index in {@link #rowPanel} where the right run of the right-aligned
     * composition starts (the right run's entries and the chevron that follows them), or
     * -1 when the row has no right-aligned composition (no right-aligned group on the row,
     * or no left-run entry before it). Written by the INLINE compose pass; read by
     * {@code rowPanel}'s post-layout shift, which moves the tail to the row's right edge.
     */
    private int rightRunStartIndex = -1;
    /**
     * The island strip's composed inner height (round-6 ruling 3, self-correcting row
     * height): the max of the decorated chips' preferred heights (the chip height, content
     * plus the per-side inset), measured on the last INLINE compose pass.
     * {@link #getPreferredSize()} prefers this over the static zoom-probe fallback, so a host
     * control taller than the probe grows the row instead of clipping it; before the first
     * compose pass (or after a design switch / clear) it is the -1 sentinel and the probe
     * stands in. Written by relayout on the EDT; setDesign may reset it off the EDT (before
     * its EDT branch), and clear resets it. A plain int write, no observed hazard
     */
    private int composedInnerHeight = -1;
    /**
     * The groups in insertion order. The map makes {@link #getOrCreateGroup(String, String, Tier)}
     * idempotent per ID and makes IDs reusable after {@link #clear()}.
     */
    private final LinkedHashMap<String, Group> groupsById = new LinkedHashMap<>();
    /**
     * The expanded wrapper of each group: a row of the group's items, used for the expanded
     * presentation and its measurement. Rebuilt from the live items on every layout pass.
     */
    private final Map<Group, JPanel> expandedWrappers = new HashMap<>();
    /**
     * The row of entries. The layout manager set in {@link #initialize()} (the INLINE
     * single-row layout, the PANEL wrap layout) left-packs the entries at their preferred
     * sizes; after the layout manager runs, {@link #shiftRightRun()} moves the right run of
     * the right-aligned composition (see {@link JIPipeDesktopToolBar.Group#setRightAligned})
     * to the row's right edge, so right alignment is independent of the layout manager's
     * surplus behavior.
     */
    private final JPanel rowPanel = new JPanel() {
        @Override
        public void doLayout() {
            super.doLayout();
            shiftRightRun();
        }
    };
    private JButton chevronButton;
    /**
     * The groups currently in the drawer, refreshed on every layout pass. The drawer popup is
     * filled from this list when it is shown.
     */
    private List<Group> drawerGroups = List.of();
    private int lastSolvedWidth = -1;
    private boolean relayouting;
    /**
     * The drawer or collapsed-menu popup that is currently open, if any. Tracked so a relayout
     * can close it before it would reparent a component the popup is showing.
     */
    private JPopupMenu openPopupMenu;
    /**
     * Set by {@link #refresh()} when a popup was open and the re-solve had to defer; the
     * popup-close listener runs the pending re-solve.
     */
    private boolean refreshPending;

    public JIPipeDesktopToolBar(Mode mode) {
        this.mode = mode;
        initialize();
    }

    public JIPipeDesktopToolBar() {
        this(Mode.INLINE);
    }

    private void initialize() {
        setLayout(new BorderLayout());
        if (mode == Mode.PANEL) {
            // Panel mode wraps: groups flow onto additional rows instead of clipping at
            // the dock panel's width (no silently hidden operations)
            rowPanel.setLayout(new JIPipeDesktopWrapLayout(FlowLayout.LEFT, 4, 4));
        } else {
            rowPanel.setLayout(new PreferredSizeLayout());
        }
        applyDesign();
    }

    /**
     * Returns the definite preferred size of the toolbar. INLINE mode is one row as tall as
     * the design's definite inner row height ({@link JIPipeDesktopToolBarDesign#inlineRowHeight(JIPipeDesktopToolBar)})
     * plus the vertical padding: the standard control height for the flat design, the tallest
     * chip (content plus the chip's per-side inset) for the island design. The tallest
     * chip's content is the composed inner height measured on the last INLINE compose pass
     * (a host control taller than the static probe grows the row instead of clipping it),
     * falling back to the static probe (the taller of the standard control and the
     * island-shed zoom control) before the first compose pass. PANEL mode is the wrap
     * layout's preferred height (which grows with the wrapped row count) plus the same
     * padding. Row height never varies with the width.
     *
     * @return the preferred size
     */
    @Override
    public Dimension getPreferredSize() {
        Dimension preferred = super.getPreferredSize();
        if (mode == Mode.PANEL) {
            return new Dimension(preferred.width, rowPanel.getPreferredSize().height + 2 * VERTICAL_PADDING);
        }
        int rowHeight = design.inlineRowHeight(this);
        return new Dimension(preferred.width, rowHeight + 2 * VERTICAL_PADDING);
    }

    /**
     * @return the island's tallest-chip inner height from the static probe: the taller of
     * the standard control and the island-shed zoom control, plus the chip's per-side inset
     * on both sides. The fallback {@link #getPreferredSize()} uses before the first compose
     * pass; the composed inner height (measured from the live chips) supersedes it
     */
    static int islandProbeInnerHeight() {
        return Math.max(JIPipeDesktopToolBarAction.standardControlHeight(), islandZoomControlHeight())
                + 2 * JIPipeDesktopToolBarDesign.Island.chipInset();
    }

    // ==================================================================
    // Group management
    // ==================================================================

    /**
     * Returns the group with the given stable ID, creating it with order 0 when it does not
     * exist yet. Calling this method again with the same ID returns the same group. Group IDs
     * are unique per toolbar instance and become reusable after {@link #clear()}.
     *
     * @param id    the stable group ID
     * @param label the group label
     * @param tier  the tier
     * @return the group
     */
    public Group getOrCreateGroup(String id, String label, Tier tier) {
        return getOrCreateGroup(id, label, tier, 0);
    }

    /**
     * Returns the group with the given stable ID, creating it when it does not exist yet.
     * Calling this method again with the same ID returns the same group unchanged.
     *
     * @param id    the stable group ID
     * @param label the group label
     * @param tier  the tier
     * @param order the order within the tier
     * @return the group
     */
    public Group getOrCreateGroup(String id, String label, Tier tier, int order) {
        Group existing = groupsById.get(id);
        if (existing != null) {
            return existing;
        }
        Group group = new Group(id, label, tier, order);
        groupsById.put(id, group);
        return group;
    }

    /**
     * Returns the group with the given ID, or null if it does not exist.
     *
     * @param id the stable group ID
     * @return the group, or null
     */
    public Group getGroup(String id) {
        return groupsById.get(id);
    }

    /**
     * Returns all groups sorted by tier, then order, then insertion order. The list includes
     * invisible groups; use {@link #getVisibleGroups()} for the groups that participate in
     * the layout.
     *
     * @return the sorted groups
     */
    public List<Group> getGroups() {
        List<Group> groups = new ArrayList<>(groupsById.values());
        groups.sort((a, b) -> JIPipeDesktopToolBarAction.compareByTier(a.getTier(), a.getOrder(), b.getTier(), b.getOrder()));
        return groups;
    }

    /**
     * Returns the visible groups, sorted like {@link #getGroups()}. These are the groups the
     * layout works with.
     *
     * @return the sorted visible groups
     */
    public List<Group> getVisibleGroups() {
        return getGroups().stream().filter(Group::isVisible).toList();
    }

    /**
     * Drops all groups and their items. Group IDs become reusable. Consumers follow with
     * adding groups and a {@link #rebuild()}.
     */
    public void clear() {
        closeOpenPopup();
        groupsById.clear();
        expandedWrappers.clear();
        drawerGroups = List.of();
        // The composed inner height belongs to the cleared row; reset to the sentinel so the
        // next compose pass re-measures from the (new) entries rather than reusing a stale height
        composedInnerHeight = -1;
    }

    // ==================================================================
    // Design (round-5 ruling 1)
    // ==================================================================

    /**
     * @return the current visual design (flat by default)
     */
    public JIPipeDesktopToolBarDesign getDesign() {
        return design;
    }

    /**
     * @return the island strip's composed inner height measured on the last INLINE compose
     * pass, or the -1 sentinel before the first pass (or after a design switch / clear). The
     * island design's {@link JIPipeDesktopToolBarDesign#inlineRowHeight(JIPipeDesktopToolBar)}
     * reads it so a control taller than the static probe grows the row instead of clipping
     * it; the sentinel makes the probe stand in
     */
    int getComposedInnerHeight() {
        return composedInnerHeight;
    }

    /**
     * Sets the visual presentation of the toolbar (round-5 ruling 1): the background and
     * opacity, the inter-group spacing fed into the solver measurement and the PANEL row, the
     * group container decoration, and the side paddings. The layout mode (INLINE solver,
     * PANEL wrap) is unchanged. The flat design is the default and reproduces the pre-design
     * rendering exactly, so every existing host is unaffected.
     * <p>
     * The design is stored immediately (the {@code composedInnerHeight} sentinel is reset at
     * the same time). All component mutation, the visual apply ({@code setOpaque},
     * {@code setBackground}, {@code setBorder}) and the row recomposition, runs on the EDT:
     * on the EDT they happen immediately, off the EDT (for example while the host is still
     * wiring the toolbar up) they are deferred to an EDT event, so a subsequent
     * {@link #rebuild()} from the same off-EDT thread still composes the row with the new
     * design. Switching designs on a populated toolbar follows the standard consumer
     * lifecycle (clear, re-add groups and items, {@link #rebuild()}), because the flat and
     * island presentations decorate the row entries differently (the island chip is the
     * entry's border and is replaced, not unwrapped, on every pass).
     *
     * @param design the design; the island design for main window toolbars
     */
    public void setDesign(JIPipeDesktopToolBarDesign design) {
        if (design == null || design == this.design) {
            return;
        }
        this.design = design;
        // The composed inner height is specific to the island design and its current row;
        // reset to the sentinel so the new design's first pass falls back to the probe
        composedInnerHeight = -1;
        if (SwingUtilities.isEventDispatchThread()) {
            applyDesign();
            rebuild();
        } else {
            // Defer the visual apply and the row recomposition to the EDT, so every
            // component mutation happens there (rebuild() itself refuses off the EDT)
            SwingUtilities.invokeLater(() -> {
                applyDesign();
                rebuild();
            });
        }
    }

    /**
     * Applies the current design to the toolbar component: the background and opacity, the
     * base border (the island's fixed side padding), and the row panel's transparency. The
     * layout mode (INLINE preferred-size row, PANEL wrap layout) is set once in
     * {@link #initialize()} and is not a design property.
     */
    private void applyDesign() {
        setOpaque(design.isOpaque(this));
        setBackground(design.getBackground(this));
        setBorder(design.getBorder(this));
        rowPanel.setOpaque(false);
    }

    /**
     * @return the preferred height of an island zoom control after the island's shed (its
     * control border replaced by the inner padding, non-opaque), the exact height the zoom
     * chip holds. Used by {@link #getPreferredSize()} so the definite island row height
     * reserves room for the tallest chip (the zoom chip), not just a button chip. The zoom
     * control's height is independent of its status text (the status button's height comes
     * from its font, not its content), so one representative instance is measured and cached
     */
    static int islandZoomControlHeight() {
        return IslandZoomControlHeightHolder.VALUE;
    }

    /**
     * Measures the island zoom control's shed height once per JVM (thread-safe by class
     * initialization), like {@link JIPipeDesktopToolBarAction}'s standard control height.
     * <p>
     * Shared once-per-JVM probe contract (work item #1428, item 4): the value is measured
     * once per JVM under the look and feel live at first use; a later look and feel or theme
     * switch does NOT re-measure it. A runtime switch that changes font metrics leaves a
     * bounded row-height skew, caught by the by-eye pass. This is the accepted shared
     * precedent of the two probes ({@link #islandZoomControlHeight()} and
     * {@link JIPipeDesktopToolBarAction#standardControlHeight()}), kept as once-per-JVM
     * statics with no invalidation machinery.
     */
    private static final class IslandZoomControlHeightHolder {
        private static final int VALUE = measureIslandZoomControlHeight();

        private static int measureIslandZoomControlHeight() {
            JIPipeDesktopZoomControlUI probe = new JIPipeDesktopZoomControlUI(new JIPipeDesktopZoomControlUI.Binding() {
                @Override public double getZoom() { return 1.0; }
                @Override public void setZoom(double zoom) { }
                @Override public void zoomIn() { }
                @Override public void zoomOut() { }
                @Override public String getStatusText() { return "100%"; }
                @Override public void populateMenu(JPopupMenu menu) { }
            });
            // The island shed (see JIPipeDesktopToolBarDesign.Island): the chip supplies the
            // control border, so only the inner padding stays
            probe.setBorder(BorderFactory.createEmptyBorder(2, 3, 2, 3));
            probe.setOpaque(false);
            return probe.getPreferredSize().height;
        }
    }

    // ==================================================================
    // Right alignment (work item #1433)
    // ==================================================================

    /**
     * The left and right runs of the right-aligned composition: the groups that are laid
     * out before and after the row's right-aligned tail.
     *
     * @param left  the non-right-aligned on-row groups, in flat order
     * @param right the right-aligned on-row groups, in flat order
     */
    public record Runs(List<Group> left, List<Group> right) {
    }

    /**
     * Partitions the on-row groups into the left and right runs of the right-aligned
     * composition, preserving the flat (tier, order, insertion) order within each run.
     * Pure: the solver is unaffected (the composition and the post-layout shift add no
     * width). {@code relayout()} is the semantic counterpart: it composes the two runs in
     * this order and shifts the right run to the row's right edge after the layout pass,
     * so changes here must keep the two in sync.
     *
     * @param onRowGroups the groups that are on the row (drawer groups excluded by the caller)
     * @return the two runs
     */
    static Runs partitionRuns(List<Group> onRowGroups) {
        List<Group> left = new ArrayList<>();
        List<Group> right = new ArrayList<>();
        for (Group group : onRowGroups) {
            (group.isRightAligned() ? right : left).add(group);
        }
        return new Runs(List.copyOf(left), List.copyOf(right));
    }

    // ==================================================================
    // Layout
    // ==================================================================

    /**
     * Rebuilds the toolbar row from the current groups and items. Consumers call this after
     * any change to the group set, the item set, or group visibility (the component never
     * observes those changes itself). Must run on the EDT.
     */
    public void rebuild() {
        if (!SwingUtilities.isEventDispatchThread()) {
            throw new IllegalStateException("The toolbar must be rebuilt on the EDT");
        }
        closeOpenPopup();
        // Re-read the design border (the island's fixed SIDE_PADDING)
        applyDesign();
        rowPanel.removeAll();
        if (rowPanel.getParent() != this) {
            add(rowPanel, BorderLayout.CENTER);
        }
        if (mode == Mode.PANEL) {
            // Panel mode never runs the solver: every visible group is laid out left to
            // right (expanded, or as its collapsed menu button when menu-only), wrapping
            // onto additional rows when the row is too narrow. The island design chips the
            // entries in this mode as well; the island-in-PANEL chip-height contract is
            // documented on JIPipeDesktopToolBarDesign.Island
            List<Group> visibleGroups = getVisibleGroups();
            // The wrap layout sizes every component at its preferred size, so the
            // separators are measured against the tallest group of the row instead of
            // stretching like they do on the solver's row. Island decorates
            // (chips) BEFORE the row height is measured, so the chip heights fold into
            // the wrapped row's height
            List<Component> entries = new ArrayList<>(visibleGroups.size());
            int rowHeight = 0;
            for (Group group : visibleGroups) {
                Component entry = getRowEntry(group);
                // Island returns the chip card around the entry, flat the entry itself (so
                // the flat wrap is byte-identical); the wrap layout sizes every component at
                // its preferred size, so the decorated height folds into the wrapped row
                Component decorated = design.decorateGroupEntry(this, entry);
                entries.add(decorated);
                rowHeight = Math.max(rowHeight, decorated.getPreferredSize().height);
            }
            // One separator per gap: the flat separator stretches to the row height, the
            // island gap strut does not. The separator entry is a factory product, so every
            // gap gets its own instance (JPanel.add moves a second add of the same component)
            for (int i = 0; i < entries.size(); i++) {
                if (i > 0) {
                    JComponent separatorEntry = design.createGroupSpacing(this);
                    separatorEntry.setPreferredSize(new Dimension(separatorEntry.getPreferredSize().width, rowHeight));
                    rowPanel.add(separatorEntry);
                }
                rowPanel.add(entries.get(i));
            }
            revalidate();
            repaint();
        } else {
            relayout();
        }
    }

    /**
     * Re-solves the group states for the current width and recomposes the row. INLINE mode
     * only; must run on the EDT. Called by {@link #rebuild()} and by {@link #doLayout()}
     * when the width changed since the last solve.
     */
    private void relayout() {
        if (mode != Mode.INLINE || relayouting) {
            return;
        }
        if (!SwingUtilities.isEventDispatchThread()) {
            throw new IllegalStateException("The toolbar must be laid out on the EDT");
        }
        relayouting = true;
        try {
            if (getWidth() <= 0) {
                // Not laid out yet: skip the degenerate solve at zero width; the first real
                // layout pass solves at the actual width
                return;
            }
            // A relayout must not reparent a component that a popup is currently showing
            closeOpenPopup();

            // Re-apply the design border (the island's fixed SIDE_PADDING, applied on every
            // layout pass so the border stays current)
            applyDesign();

            List<Group> visibleGroups = getVisibleGroups();

            // Measure both presentations of every visible group. The design's inter-group
            // spacing (the flat separator line plus its mockup margins, the island chip gap)
            // is folded into the measured width so the solver's total matches the composed
            // row. Island decorates the entries into chips BEFORE the measurement reads their
            // preferred widths, so the chip border and padding fold into the budget
            // automatically; the width is read from the decorated card (the entry's width
            // plus the chip insets) and stays stable for the solver. The decorated cards'
            // preferred heights also yield the strip's inner height (round-6 ruling 3): the
            // max over the chips (the zoom chip defines it today), which every chip is
            // stretched to at compose time
            List<DegradableGroup> degradableGroups = new ArrayList<>();
            int spacing = design.interGroupSpacing();
            int innerHeight = 0;
            for (int i = 0; i < visibleGroups.size(); i++) {
                Group group = visibleGroups.get(i);
                Component expandedCard = design.decorateGroupEntry(this, getExpandedWrapper(group));
                int expandedWidth = expandedCard.getPreferredSize().width + spacing;
                innerHeight = Math.max(innerHeight, expandedCard.getPreferredSize().height);
                Component collapsedCard = design.decorateGroupEntry(this, group.getCollapsedMenuButton());
                int collapsedWidth = collapsedCard.getPreferredSize().width + spacing;
                innerHeight = Math.max(innerHeight, collapsedCard.getPreferredSize().height);
                degradableGroups.add(new DegradableGroup(group.getTier(), i, expandedWidth, collapsedWidth, group.isMenuOnly()));
            }

            int availableWidth = getAvailableWidth();
            GroupState[] states = new GroupState[visibleGroups.size()];
            JIPipeDesktopToolBarSolver.solve(availableWidth, degradableGroups, spacing, states);
            List<Group> newDrawerGroups = collectDrawerGroups(visibleGroups, states);

            // The chevron renders icon-only at a pinned 25x25 width (the drawer count lives
            // in its tooltip, not on the row). The solver reserves a fixed gap for it
            // (chevronWidth()); the compensation pass tightens the budget by the chevron's
            // surplus over that gap and re-solves, so the pinned chevron always fits. The
            // surplus is constant, so the pass converges in two rounds.
            int extra = 0;
            for (int pass = 0; pass < 8 && !newDrawerGroups.isEmpty(); ++pass) {
                int required = Math.max(0, getChevronButton().getPreferredSize().width - chevronWidth());
                if (required == extra) {
                    break;
                }
                extra = required;
                JIPipeDesktopToolBarSolver.solve(availableWidth - extra, degradableGroups, spacing, states);
                newDrawerGroups = collectDrawerGroups(visibleGroups, states);
            }
            drawerGroups = newDrawerGroups;

            // Recompose the row from the solved states. On an unrecoverable dead end the
            // solver reverts every group to its initial state (EXPANDED, or COLLAPSED_MENU
            // for a menu-only group), so the row clips like the old ribbon and the chevron
            // stays hidden (no group is in the drawer). Island decorates each entry into its
            // chip at the strip's inner height (the uniform chip height, round-6 ruling 3);
            // flat decorates a no-op and adds the entry as before.
            // The right-aligned run split (work item #1433): the on-row groups partition into
            // the left run and the right run (same partition rule as partitionRuns); the
            // right run composes after the left one with no boundary separator, and the
            // post-layout shift (shiftRightRun) moves it to the row's right edge. The solver
            // is unaffected: it sees the flat list, and the shift adds no width
            rowPanel.removeAll();
            rightRunStartIndex = -1;
            List<Group> onRowGroups = new ArrayList<>();
            Map<Group, GroupState> stateByGroup = new IdentityHashMap<>();
            for (int i = 0; i < visibleGroups.size(); i++) {
                if (states[i] == GroupState.DRAWER) {
                    continue;
                }
                onRowGroups.add(visibleGroups.get(i));
                stateByGroup.put(visibleGroups.get(i), states[i]);
            }
            Runs runs = partitionRuns(onRowGroups);
            boolean firstEntry = true;
            for (int run = 0; run < 2; run++) {
                List<Group> runGroups = run == 0 ? runs.left() : runs.right();
                for (Group group : runGroups) {
                    // One separator per gap inside a run: the flat separator is a fresh
                    // stretching panel per gap, the island gap a fresh strut (JPanel.add
                    // moves a second add of the same component, so each gap gets its own).
                    // The run boundary takes no separator: the right run's post-layout shift
                    // is the gap
                    if (!firstEntry) {
                        rowPanel.add(design.createGroupSpacing(this));
                    }
                    firstEntry = false;
                    switch (stateByGroup.get(group)) {
                        case EXPANDED -> {
                            rowPanel.add(design.decorateGroupEntry(this, getExpandedWrapper(group), innerHeight));
                        }
                        case COLLAPSED_MENU -> {
                            // The display button is a fresh instance per pass (the measurement
                            // button is the one cached in the group), so the design decorates it
                            // here: the island chip around the collapsed presentation, the flat
                            // design a no-op. Without this the island row would render collapsed
                            // groups bare, and the solver budget (the cached button's chipped
                            // width) would no longer match the composed row
                            rowPanel.add(design.decorateGroupEntry(this, getCollapsedButton(group), innerHeight));
                        }
                        case DRAWER -> {
                        }
                    }
                }
                if (run == 0 && !runs.left().isEmpty() && !runs.right().isEmpty()) {
                    rightRunStartIndex = rowPanel.getComponentCount();
                }
            }
            // Attach the chevron to the row when at least one group is in the drawer. It
            // joins the row unboxed (no chip) like any other 25x25 flat button; its maximum
            // size is pinned to its preferred size (see getChevronButton), so the row layout
            // centers it vertically (the chip height) instead of stretching it,
            // keeping it vertically centered next to the uniform chips
            boolean showChevron = !drawerGroups.isEmpty();
            if (showChevron) {
                setChevronCount(drawerGroups.size());
                rowPanel.add(getChevronButton());
            }
            getChevronButton().setVisible(showChevron);

            // Store the compose-time inner height so the definite row height is
            // self-correcting: a host control taller than the static probe grows the row
            // instead of clipping it (island only; flat has no chips)
            if (design instanceof JIPipeDesktopToolBarDesign.Island) {
                composedInnerHeight = innerHeight;
            }

            lastSolvedWidth = getWidth();
            revalidate();
            repaint();
        } finally {
            relayouting = false;
        }
    }

    private int getAvailableWidth() {
        Insets insets = getInsets();
        return Math.max(0, getWidth() - insets.left - insets.right);
    }

    /**
     * Re-solves the row for the current content without a width change: call after a visible
     * control's preferred size changed outside a resize (the level toggles' live record counts
     * grow their labels, owner report 2026-12-03). The solver runs on width changes only, so a
     * content-driven growth would otherwise overflow the row until the next resize. An open
     * popup defers the re-solve: a relayout reparents the components a visible popup is
     * showing, so the solve runs when the popup closes.
     */
    public void refresh() {
        if (mode != Mode.INLINE) {
            // The wrap layout re-reads the preferred sizes on every validation
            revalidate();
            return;
        }
        if (openPopupMenu != null) {
            refreshPending = true;
            return;
        }
        relayout();
    }

    /**
     * Runs the re-solve a {@link #refresh()} deferred while a popup was open. Called when the
     * tracked popup closes.
     */
    private void runPendingRefresh() {
        if (refreshPending) {
            refreshPending = false;
            relayout();
        }
    }

    /**
     * The INLINE row and expanded-wrapper layout: components are laid out left-packed at
     * their preferred sizes; leftover width stays trailing. BoxLayout stretched the one
     * control whose maximum width is unbounded (a combo box) over the whole leftover row
     * width (owner report 2026-12-03: the progress display combo filled the header), and
     * per-component maximum caps would have clipped controls whose preferred width grows
     * after the last solve (the level toggles' live record counts). This layout re-reads the
     * preferred sizes on every pass, so a content-driven width change applies on the next
     * validation without a re-solve; the solver still re-solves on width changes.
     * <p>
     * Vertically it mirrors the BoxLayout behavior it replaces: a child whose maximum height
     * exceeds the container height stretches (the group wrappers, the stretching separators),
     * a rigid child is centered (the pinned chevron, the row's buttons).
     */
    static class PreferredSizeLayout implements LayoutManager {

        @Override
        public void addLayoutComponent(String name, Component comp) {
        }

        @Override
        public void removeLayoutComponent(Component comp) {
        }

        @Override
        public Dimension preferredLayoutSize(Container parent) {
            Insets insets = parent.getInsets();
            int width = 0;
            int height = 0;
            for (Component child : parent.getComponents()) {
                if (!child.isVisible()) {
                    continue;
                }
                Dimension preferred = child.getPreferredSize();
                width += preferred.width;
                height = Math.max(height, preferred.height);
            }
            return new Dimension(insets.left + insets.right + width, insets.top + insets.bottom + height);
        }

        @Override
        public Dimension minimumLayoutSize(Container parent) {
            // Rigid: the row is a fixed-control strip, never squeezed below its content
            return preferredLayoutSize(parent);
        }

        @Override
        public void layoutContainer(Container parent) {
            Insets insets = parent.getInsets();
            int availableHeight = parent.getHeight() - insets.top - insets.bottom;
            int x = insets.left;
            for (Component child : parent.getComponents()) {
                if (!child.isVisible()) {
                    continue;
                }
                Dimension preferred = child.getPreferredSize();
                int height;
                if (child.getMaximumSize().height > availableHeight) {
                    height = availableHeight;
                } else {
                    height = Math.min(preferred.height, availableHeight);
                }
                int y = insets.top + Math.max(0, (availableHeight - height) / 2);
                child.setBounds(x, y, preferred.width, height);
                x += preferred.width;
            }
        }
    }

    private List<Group> collectDrawerGroups(List<Group> visibleGroups, GroupState[] states) {
        List<Group> drawerGroupList = new ArrayList<>();
        for (int i = 0; i < visibleGroups.size(); i++) {
            if (states[i] == GroupState.DRAWER) {
                drawerGroupList.add(visibleGroups.get(i));
            }
        }
        return drawerGroupList;
    }

    @Override
    public void doLayout() {
        super.doLayout();
        if (mode == Mode.INLINE) {
            if (!relayouting && getWidth() != lastSolvedWidth) {
                relayout();
            }
        } else {
            // The wrap layout's preferred height is width-dependent: a width change wraps
            // onto a different row count than the height the parent just assigned (which
            // was measured at the previous width). Request one more pass whenever the
            // assigned height does not match the wrapped preferred height, so no wrapped
            // row is clipped.
            if (getWidth() > 0 && getHeight() > 0 && getPreferredSize().height != getHeight()) {
                revalidate();
            }
        }
    }

    /**
     * Returns the expanded wrapper of a group, rebuilt from the group's current items. The
     * rebuild returns components that a popup borrowed back into the wrapper, so the
     * measurement always sees the complete row content.
     */
    private JPanel getExpandedWrapper(Group group) {
        JPanel wrapper = expandedWrappers.get(group);
        if (wrapper == null) {
            wrapper = new JPanel();
            wrapper.setLayout(new PreferredSizeLayout());
            wrapper.setOpaque(false);
            expandedWrappers.put(group, wrapper);
        }
        fillExpandedWrapper(wrapper, group);
        return wrapper;
    }

    private void fillExpandedWrapper(JPanel wrapper, Group group) {
        wrapper.removeAll();
        for (Item item : group.getItems()) {
            for (Component component : item.getComponents()) {
                wrapper.add(component);
            }
        }
    }

    /**
     * Returns the row entry of a group for the PANEL presentation: the expanded wrapper, or
     * the collapsed menu button for a menu-only group (which is never presented expanded, in
     * either mode).
     */
    private Component getRowEntry(Group group) {
        return group.isMenuOnly() ? (Component) getCollapsedButton(group) : (Component) getExpandedWrapper(group);
    }

    /**
     * Returns the components that a popup borrowed for rendering (component items are added
     * to popup menus as-is) to their expanded wrappers. Called when a popup closes, so the
     * next measurement sees the complete row content again.
     */
    private void restoreExpandedWrappers() {
        for (Group group : groupsById.values()) {
            JPanel wrapper = expandedWrappers.get(group);
            if (wrapper != null) {
                fillExpandedWrapper(wrapper, group);
            }
        }
        revalidate();
        repaint();
    }

    /**
     * Returns a collapsed-menu button for a group: the collapsed presentation of the group on
     * the row (the group label plus a caret) with its popup wired. The popup content is
     * rebuilt from the group's current items whenever it is shown, so it always mirrors the
     * live items. A fresh button is built on every layout pass; the reusable measurement
     * button is the one cached in the group.
     */
    private JButton getCollapsedButton(Group group) {
        JButton button = group.createCollapsedMenuButton();
        JPopupMenu popupMenu = new JPopupMenu();
        popupMenu.addPopupMenuListener(createPopupListener(popupMenu,
                () -> JIPipeDesktopToolBarMenus.fillCollapsedMenu(popupMenu, group)));
        UIUtils.addPopupMenuToButton(button, popupMenu);
        return button;
    }

    /**
     * Returns the chevron button, creating and wiring it once. The drawer popup is rebuilt
     * from the current drawer groups whenever it is shown.
     */
    private JButton getChevronButton() {
        if (chevronButton == null) {
            chevronButton = new JButton();
            chevronButton.setOpaque(false);
            Icon icon = JIPipe.RESOURCES.getIcon16("actions/view-more.png");
            if (icon != null && icon.getIconWidth() > 0) {
                chevronButton.setIcon(icon);
            } else {
                chevronButton.setText("...");
            }
            // The chevron joins the app's fixed 25x25 flat button convention
            UIUtils.makeButtonFlatWithSize(chevronButton, 25, 3);
            // Pin the chevron's maximum size to its preferred size so the row layout can only
            // center it vertically (a child with an unbounded max height gets stretched to
            // the row height instead of centered). The centering is structural, not a
            // coincidence of the 25x25 convention
            chevronButton.setMaximumSize(chevronButton.getPreferredSize());
            JPopupMenu popupMenu = new JPopupMenu();
            popupMenu.addPopupMenuListener(createPopupListener(popupMenu,
                    () -> JIPipeDesktopToolBarMenus.fillDrawer(popupMenu, drawerGroups)));
            UIUtils.addPopupMenuToButton(chevronButton, popupMenu);
        }
        return chevronButton;
    }

    /**
     * Returns the popup listener shared by all toolbar popups. On show it tracks the open
     * popup (so a relayout can close it) and rebuilds the content: the listener runs before
     * the popup is realized, so the fresh content defines the popup size. On close it returns
     * the components a popup borrowed for rendering to their expanded wrappers.
     *
     * @param popupMenu the popup the listener is attached to
     * @param refill    rebuilds the popup content from the live items
     * @return the listener
     */
    private PopupMenuListener createPopupListener(JPopupMenu popupMenu, Runnable refill) {
        return new PopupMenuListener() {
            @Override
            public void popupMenuWillBecomeVisible(PopupMenuEvent e) {
                openPopupMenu = popupMenu;
                refill.run();
            }

            @Override
            public void popupMenuWillBecomeInvisible(PopupMenuEvent e) {
                if (openPopupMenu == popupMenu) {
                    openPopupMenu = null;
                }
                restoreExpandedWrappers();
                runPendingRefresh();
            }

            @Override
            public void popupMenuCanceled(PopupMenuEvent e) {
                if (openPopupMenu == popupMenu) {
                    openPopupMenu = null;
                }
                restoreExpandedWrappers();
                runPendingRefresh();
            }
        };
    }

    /**
     * Closes the drawer or collapsed-menu popup if one is open. Called before a rebuild or
     * relayout so the row recomposition cannot reparent a component that a visible popup is
     * currently showing.
     */
    private void closeOpenPopup() {
        if (openPopupMenu != null) {
            openPopupMenu.setVisible(false);
            openPopupMenu = null;
        }
    }

    /**
     * Updates the chevron's drawer-count tooltip. The chevron itself renders icon-only: the
     * count is not on the row (the pinned 25x25 width would clip it), it is in the tooltip.
     *
     * @param count the number of groups in the drawer
     */
    private void setChevronCount(int count) {
        JButton chevron = getChevronButton();
        chevron.setToolTipText(String.format("%d more group(s)", count));
        JIPipeDesktopAnchoredTooltip.install(chevron);
    }

    /**
     * Creates the group separator between row entries of the flat design: the 1 px vertical
     * line (the theme's control border color) inset by the mockup's 5 px horizontal margin
     * and a 4 px vertical inset, as a deterministic panel with a fixed width of
     * {@link #GROUP_SEPARATOR_WIDTH}. The maximum height is unbounded so the INLINE row layout
     * row stretches it to the row height. One instance per gap (the toolbar row never adds
     * the same component twice). Package-private: the presentation test pins the
     * solver-budget/separator coupling through it.
     *
     * @return the separator
     */
    static JComponent createGroupSeparator() {
        JPanel separator = new JPanel();
        separator.setOpaque(false);
        separator.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createEmptyBorder(4, SEPARATOR_MARGIN, 4, SEPARATOR_MARGIN),
                BorderFactory.createMatteBorder(0, 1, 0, 0, UIUtils.getControlBorderColor())));
        separator.setPreferredSize(new Dimension(GROUP_SEPARATOR_WIDTH, 1));
        separator.setMaximumSize(new Dimension(GROUP_SEPARATOR_WIDTH, Integer.MAX_VALUE));
        return separator;
    }

    /**
     * Shifts the right run of the right-aligned composition to the row's right edge. Called
     * after the row's layout manager laid the entries out (left-packed at their preferred
     * sizes): the shift moves every entry from {@link #rightRunStartIndex} onward (the right
     * run's entries and the chevron that follows them) right by the surplus between the
     * row's width and the laid-out content edge, so the right run ends flush at the right
     * edge at every width.
     * <p>
     * The mechanism is independent of the layout manager's surplus behavior: no entry has to
     * be horizontally rigid, because the shift is computed from the laid-out bounds - an
     * entry whose layout does absorb the surplus simply leaves less of it, and the row still
     * ends flush right. Runs outside the shift's scope (no right-aligned composition, PANEL
     * mode) do nothing.
     */
    private void shiftRightRun() {
        if (mode != Mode.INLINE || rightRunStartIndex < 0) {
            return;
        }
        int contentEdge = 0;
        boolean any = false;
        for (Component child : rowPanel.getComponents()) {
            if (child.isVisible()) {
                any = true;
                contentEdge = Math.max(contentEdge, child.getX() + child.getWidth());
            }
        }
        if (!any) {
            return;
        }
        int surplus = rowPanel.getWidth() - contentEdge;
        if (surplus <= 0) {
            return;
        }
        Component[] children = rowPanel.getComponents();
        for (int i = rightRunStartIndex; i < children.length; i++) {
            children[i].setLocation(children[i].getX() + surplus, children[i].getY());
        }
    }

    // ==================================================================
    // Item and group
    // ==================================================================

    /**
     * A single entry of the toolbar: one or more components plus an optional popup menu.
     * The components are instances owned by the consumer and are re-added on rebuild, never cloned.
     * <p>
     * The constructors are package-private: outside the toolbar package an item can only be
     * created by the managed factories of {@link JIPipeDesktopToolBarAction}, so the managed
     * types are the only way in.
     */
    public static class Item {
        private final List<Component> components;
        private JPopupMenu popupMenu;

        Item(Component component) {
            this.components = new ArrayList<>(List.of(component));
        }

        Item(List<Component> components) {
            this.components = new ArrayList<>(components);
        }

        /**
         * @return an unmodifiable view of the item's components; the item itself is the only
         * entry point for them (it hands them to the toolbar's layouts)
         */
        public List<Component> getComponents() {
            return List.copyOf(components);
        }

        public Component getFirstComponent() {
            return components.get(0);
        }

        public JPopupMenu getPopupMenu() {
            return popupMenu;
        }

        public void setPopupMenu(JPopupMenu popupMenu) {
            this.popupMenu = popupMenu;
        }
    }

    /**
     * A group of toolbar items that is laid out, collapsed, or drawn into the drawer as a unit.
     * Groups are created through {@link #getOrCreateGroup(String, String, Tier)} and ordered by
     * tier, then order, then insertion.
     */
    public static class Group {

        private final String id;
        private final Tier tier;
        private final int order;
        private String label;
        private boolean visible = true;
        private boolean menuOnly;
        private boolean rightAligned;
        private final List<Item> items = new ArrayList<>();
        private JButton collapsedMenuButton;

        private Group(String id, String label, Tier tier, int order) {
            this.id = id;
            this.label = label;
            this.tier = tier;
            this.order = order;
        }

        /**
         * @return the stable string literal ID of this group
         */
        public String getId() {
            return id;
        }

        /**
         * @return the group label
         */
        public String getLabel() {
            return label;
        }

        /**
         * Sets the group label (shown by the collapsed-menu presentation).
         *
         * @param label the label
         */
        public void setLabel(String label) {
            this.label = label;
            // The cached measurement button shows the label
            collapsedMenuButton = null;
        }

        /**
         * @return the tier of this group
         */
        public Tier getTier() {
            return tier;
        }

        /**
         * @return the order of this group within its tier
         */
        public int getOrder() {
            return order;
        }

        /**
         * @return true when the group participates in the layout
         */
        public boolean isVisible() {
            return visible;
        }

        /**
         * Sets whether the group participates in the layout. The change takes effect when the
         * consumer rebuilds the toolbar.
         *
         * @param visible the visibility
         */
        public void setVisible(boolean visible) {
            this.visible = visible;
        }

        /**
         * @return true when this group is menu-only: it is never presented expanded and
         * degrades to the drawer only. In INLINE mode the group shows the collapsed menu
         * button regardless of the available width; in PANEL mode the collapsed menu button
         * replaces the expanded row of items.
         */
        public boolean isMenuOnly() {
            return menuOnly;
        }

        /**
         * Sets whether this group is menu-only: it is never presented expanded and degrades
         * to the drawer only. The change takes effect when the consumer rebuilds the toolbar.
         *
         * @param menuOnly the menu-only flag
         */
        public void setMenuOnly(boolean menuOnly) {
            this.menuOnly = menuOnly;
        }

        /**
         * @return true when this group belongs to the right-aligned run of the row: INLINE
         * mode composes it after the left run (no boundary separator) and shifts it, with
         * everything that follows, to the row's right edge after the layout pass, so the
         * group stays at the right edge at every width. The shift is computed from the
         * laid-out bounds, so no rigidity is required of the entries; the solver is
         * unaffected (the shift adds no width). The change takes effect when the consumer
         * rebuilds the toolbar. PANEL mode ignores the flag (the wrap layout has no
         * right edge to hold).
         */
        public boolean isRightAligned() {
            return rightAligned;
        }

        /**
         * Sets whether this group belongs to the right-aligned run of the row. The change
         * takes effect when the consumer rebuilds the toolbar.
         *
         * @param rightAligned the right-aligned flag
         */
        public void setRightAligned(boolean rightAligned) {
            this.rightAligned = rightAligned;
        }

        /**
         * Adds items to the group. Package-private: the only public way to add an item is
         * {@link #addAction(JIPipeDesktopToolBarAction)}.
         *
         * @param items the items
         */
        void add(Item... items) {
            this.items.addAll(List.of(items));
        }

        /**
         * Adds an action item to the group.
         *
         * @param action the action item
         */
        public void addAction(JIPipeDesktopToolBarAction action) {
            items.add(action);
        }

        /**
         * @return the items of this group
         */
        public List<Item> getItems() {
            return List.copyOf(items);
        }

        /**
         * Removes all items from the group.
         */
        public void clear() {
            items.clear();
        }

        /**
         * Caches a reusable button that shows the collapsed-menu presentation: the unified
         * icon plus dropdown caret, or the group label text plus caret when no item carries a
         * base icon. The toolbar measures this button to decide how many groups fit the row;
         * it is never displayed.
         *
         * @return the cached measurement button
         */
        public JButton getCollapsedMenuButton() {
            if (collapsedMenuButton == null) {
                collapsedMenuButton = createCollapsedMenuButton();
            }
            return collapsedMenuButton;
        }

        private JButton createCollapsedMenuButton() {
            JButton button = new JButton();
            button.setOpaque(false);
            button.setToolTipText(label);
            JIPipeDesktopAnchoredTooltip.install(button);
            // The unified menu presentation: the group's first action icon plus the dropdown
            // caret, no label text inline. The group label survives as the tooltip and in the
            // popup rows.
            Icon baseIcon = firstBaseIcon();
            if (baseIcon != null) {
                button.setIcon(JIPipeDesktopToolBarAction.withCaret(baseIcon));
                button.setText(null);
            } else {
                // Text fallback: the group label with the dropdown caret to its left
                button.setText(label);
                Icon caret = JIPipe.RESOURCES.getIcon16("actions/menu-drop-down.png");
                if (caret != null && caret.getIconWidth() > 0) {
                    button.setIcon(caret);
                    button.setHorizontalTextPosition(SwingConstants.LEFT);
                } else {
                    button.setText(label + " \u25BE");
                }
            }
            button.setBorder(BorderFactory.createEmptyBorder(3, 3, 3, 3));
            JIPipeDesktopToolBarAction.normalizeHeight(button);
            return button;
        }

        /**
         * @return the base icon of the group's first action item that carries one, or null when
         * no item has a base icon (the collapsed button then falls back to the label text)
         */
        private Icon firstBaseIcon() {
            for (Item item : items) {
                if (item instanceof JIPipeDesktopToolBarAction action && action.getBaseIcon() != null) {
                    return action.getBaseIcon();
                }
            }
            return null;
        }
    }
}
