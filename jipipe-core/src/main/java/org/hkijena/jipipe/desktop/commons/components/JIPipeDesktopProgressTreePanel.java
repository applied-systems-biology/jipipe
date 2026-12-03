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

package org.hkijena.jipipe.desktop.commons.components;

import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.api.progress.JIPipeLogLevel;
import org.hkijena.jipipe.api.progress.JIPipeProgressLog;
import org.hkijena.jipipe.api.progress.JIPipeProgressNode;
import org.hkijena.jipipe.api.progress.JIPipeProgressNodeKind;
import org.hkijena.jipipe.api.progress.JIPipeProgressNodeState;
import org.hkijena.jipipe.api.progress.JIPipeProgressRecord;
import org.hkijena.jipipe.desktop.JIPipeDesktop;
import org.hkijena.jipipe.desktop.app.JIPipeDesktopWorkbench;
import org.hkijena.jipipe.desktop.commons.components.icons.SpinnerIcon;
import org.hkijena.jipipe.desktop.commons.components.toolbar.JIPipeDesktopToolBar;
import org.hkijena.jipipe.desktop.commons.components.toolbar.JIPipeDesktopToolBarAction;
import org.hkijena.jipipe.plugins.parameters.library.markup.HTMLText;
import org.hkijena.jipipe.plugins.settings.application.JIPipeFileChooserApplicationSettings;
import org.hkijena.jipipe.plugins.settings.application.JIPipeGeneralUIApplicationSettings;
import org.hkijena.jipipe.utils.PathUtils;
import org.hkijena.jipipe.utils.StringUtils;
import org.hkijena.jipipe.utils.ThemeUtils;
import org.hkijena.jipipe.utils.UIUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.swing.*;
import java.awt.*;
import java.awt.datatransfer.StringSelection;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.text.NumberFormat;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Deque;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.IntFunction;

import static org.hkijena.jipipe.desktop.commons.components.toolbar.JIPipeDesktopToolBarSolver.Tier;

/**
 * The v2 progress tree panel - the Swing implementation of the approved design contract
 * ({@code docs/superpowers/specs/2026-11-04-progress-system-overhaul/ui/v2-progress-panel.html}).
 * Replaces the flat log everywhere: run window, Tools &gt; Logs viewer, editor dock, and the
 * AI monitor.
 * <p>
 * <b>Update driver:</b> batch events ({@link #onProgressBatch}) arrive on the store's writer thread
 * and only mark the model dirty (they read the batch's records once to maintain the per-node
 * timestamp/debug counters - the same bounded batch reads the previous flat panels did, but no
 * rendering). A 250 ms {@link Timer} rebuilds the visible rows from the store's node index
 * (in-memory {@code getNode} reads) and schedules bounded record reads for expanded rows on a
 * background executor; results are applied on the EDT. No per-record work happens on the EDT.
 * <p>
 * <b>Row model:</b> a flat, virtualized {@link JList} of {@link Row} snapshots - node rows and
 * phase rows sit directly in the list; {@code PARTITION}-kind nodes are squashed into the dim
 * {@code P0} chip of their descendants (never rendered as rows). Expanded nodes show their records
 * in one of two detail modes (R30):
 * <ul>
 * <li><b>Virtual mode</b> (all of the node's own records pass the category toggles): the detail
 * block maps the node's renderable records ({@code l}/{@code e}) contiguously - detail slot k is
 * the k-th renderable record of the node, ordered by line (R36; the list extent equals the
 * renderable count, so the scrollbar is proportional to the real content and structural records
 * never occupy rows). Chunks of {@value #VIRTUAL_CHUNK_SLOTS} slots load around the viewport off
 * the EDT: a chunk is filled by a forward scan from the nearest cached slot-to-line boundary (or
 * the node's first line), and the newest slots load from the node's last line window with a
 * growing margin; unloaded slots render as {@code …} placeholder rows; the chunk and boundary
 * caches are pruned beyond the viewport window, so memory stays bounded regardless of the record
 * count. The tail grows live: the view follows it while the detail autoscroll is engaged
 * (scroll-up disengages, the go-to-end button re-engages).</li>
 * <li><b>Paged mode</b> (the node has records hidden by the toggles): the last
 * {@value #DETAIL_PAGE_SIZE} records plus the {@code Show N older records from run data…} row,
 * re-read on demand.</li>
 * </ul>
 */
public class JIPipeDesktopProgressTreePanel extends JPanel {

    private static final Logger log = LoggerFactory.getLogger(JIPipeDesktopProgressTreePanel.class);

    public static final String ICON_STATUS_OK = "actions/circle-check.png";
    public static final String ICON_STATUS_ERROR = "emblems/vcs-conflicting.png";
    public static final String ICON_STATUS_CANCELLED = "emblems/emblem-unavailable.png";

    private static final int REFRESH_INTERVAL_MILLIS = 250;
    private static final int DETAIL_PAGE_SIZE = 1000;
    private static final int COPY_LINE_LIMIT = 8192;
    private static final int CATCH_UP_PAGE_SIZE = 10_000;
    /**
     * The pinned progress zone's display cap (work item 1432): at most this many active progress
     * item rows materialize in the strip; further active items collapse into one
     * {@code PinnedOverflowRow} that reports the hidden count.
     */
    private static final int PINNED_MAX_ROWS = 6;
    /**
     * Above this many content-changed rows, the silent-swap tier repaints the whole list once
     * instead of querying per-row bounds.
     */
    private static final int REPAINT_ROW_LIMIT = 256;

    /**
     * R36 chunked virtual detail loading over slot space. A chunk covers
     * {@value #VIRTUAL_CHUNK_SLOTS} renderable records (detail slots; structural records occupy
     * no slots). Around the viewport's slot span, {@value #VIRTUAL_PREFETCH_CHUNKS} chunks toward
     * each side are loaded, and {@value #VIRTUAL_CACHED_CHUNKS} chunks toward each side are kept
     * - everything outside is pruned (chunks and slot-to-line boundaries alike). The cache bound
     * is therefore about {@code (2 * VIRTUAL_CACHED_CHUNKS + 2) * VIRTUAL_CHUNK_SLOTS ≈ 13 × 512
     * ≈ 6,700} records plus the boundaries per expanded node (the +2 covers the chunks the
     * viewport span itself straddles), independent of the node's record count.
     */
    private static final int VIRTUAL_CHUNK_SLOTS = 512;
    private static final int VIRTUAL_PREFETCH_CHUNKS = 2;
    private static final int VIRTUAL_CACHED_CHUNKS = 2 * VIRTUAL_PREFETCH_CHUNKS + 1;
    /**
     * Chunks whose slot range reaches the newest slots load from the node's last line window
     * (a growing margin) instead of a forward scan: a forward scan from the node's start would
     * traverse the whole node once it is under a few thousand renderable records.
     */
    private static final int VIRTUAL_TAIL_WINDOW_SLOTS = 4 * VIRTUAL_CHUNK_SLOTS;

    /**
     * The record categories of the toggle-button filter (R22): debug = {@code l}@DEBUG, info =
     * {@code l}@INFO, warning = {@code l}@WARN + notification ({@code w}) records, error =
     * {@code l}@ERROR + error ({@code e}) records.
     */
    private enum RecordCategory {
        DEBUG,
        INFO,
        WARNING,
        ERROR
    }

    private final JIPipeDesktopWorkbench workbench;

    // --- Header ---
    private final JCheckBox showLogCheckBox = new JCheckBox("Show log");
    private final JCheckBox autoShowProgressCheckBox = new JCheckBox("Auto show progress");
    private final JCheckBox autoViewResultsCheckBox = new JCheckBox("Auto view results");
    private final JComboBox<JIPipeProgressDisplayMode> displayModeComboBox = new JComboBox<>(JIPipeProgressDisplayMode.values());
    private final JToggleButton debugToggleButton = new JToggleButton("debug");
    private final JToggleButton infoToggleButton = new JToggleButton("info");
    private final JToggleButton warningToggleButton = new JToggleButton("warning");
    private final JToggleButton errorToggleButton = new JToggleButton("error");
    private final JToggleButton detailAutoscrollButton = new JToggleButton("Follow");
    /**
     * The go-to-end button of the header toolbar's record group: created by the toolbar's
     * managed button factory and resolved from the group's item after the build (the managed
     * types are the toolbar's only way in), so the panel can drive its enabled state.
     */
    private JButton detailGoToEndButton;
    /**
     * The header's Export menu button: created by the toolbar's managed menu-button factory
     * (the popup carries the export and the copy actions) and resolved from the group's item
     * after the build, so the panel can drive its enabled state.
     */
    private JButton exportButton;

    // --- Center (the flat row list) ---
    private final ProgressListModel listModel = new ProgressListModel();
    private final ProgressTreeList list;
    private final JScrollPane listScrollPane;
    private final JIPipeDesktopProgressTreeRowRenderer renderer;
    private final SpinnerIcon rowSpinner;

    // --- The pinned progress zone (work item 1432): a fixed strip above the log list ---
    private final PinnedListModel pinnedListModel = new PinnedListModel();
    private final JList<JIPipeDesktopProgressTreeRowRenderer.Row> pinnedList;
    private final JIPipeDesktopProgressTreeRowRenderer pinnedRenderer;
    private final SpinnerIcon pinnedSpinner;
    private final JPanel pinnedStripPanel = new JPanel(new BorderLayout());
    /**
     * The inputs of the last {@link #updateCenterVisibility} application (EDT-only): the
     * non-dirty tick path re-applies the visibility from this cache when the display mode
     * changed, so a mode change in one panel converges in every open panel within one refresh
     * tick even while no records arrive.
     */
    private boolean lastStripHasRows;
    private JIPipeProgressDisplayMode lastAppliedDisplayMode;

    // --- Header (the adaptive toolbar row, work item #1400): groups degrade to labelled menus
    // and finally into the chevron's drawer when the window is too narrow, instead of clipping ---
    private final JIPipeDesktopToolBar headerToolBar = new JIPipeDesktopToolBar();

    // --- Footer ---
    private final SpinnerIcon footerSpinner;
    private final JLabel footerStateLabel = new JLabel();
    /**
     * The single footer info line: the status narration, the record count, and the data file
     * joined into one label that gives way (ellipsis) when the footer is too narrow. Owner
     * report 2026-12-04 (work item 1432): three separate labels overlapped on narrow windows
     * because a BorderLayout side always takes its preferred width.
     */
    private final JLabel footerInfoLabel = new EllipsizingLabel();
    private final JPanel footerButtons = UIUtils.boxHorizontal();

    // The info segments of footerInfoLabel; recomposeFooterInfo() joins them
    private String footerStatusText = "Ready ...";
    private String footerRecordsText = "";
    private String footerFileText;
    private String footerFileTooltipText;

    // --- Store state (batch listeners run on the store's writer thread; the EDT consumes) ---
    private final Object storeLock = new Object();
    private volatile JIPipeProgressLog store;
    private final AtomicInteger generation = new AtomicInteger();
    private final Map<Integer, NodeUiState> nodeStates = new ConcurrentHashMap<>();
    private final Map<Integer, String> partitionChips = new ConcurrentHashMap<>();
    private final Set<String> openStacks = ConcurrentHashMap.newKeySet();
    private final Set<Integer> pendingNodeIds = ConcurrentHashMap.newKeySet();
    /**
     * The currently expanded nodes (mirrors {@link NodeUiState#expanded} for the writer thread,
     * which re-reads running expanded nodes on every batch so that run-level notification records
     * appear in their detail windows).
     */
    private final Set<Integer> expandedNodeIds = ConcurrentHashMap.newKeySet();
    private final AtomicBoolean catchUpScheduled = new AtomicBoolean();
    private volatile boolean dirty;
    private volatile int latestNodeId;
    /**
     * The most recent node that reported determinate progress ({@code mx > 0}); the running
     * footer prefers it over the newest node, because the newest node during an iteration is the
     * freshly resolved slice/item row whose own counters stay at zero (R41).
     */
    private volatile int footerProgressNodeId;
    /**
     * The active node (R44): the newest RUNNING node that passes the level filters, recomputed
     * per model rebuild. 0 while no node runs.
     */
    private int activeNodeId;
    /**
     * R47: true while the run root's state is RUNNING (recomputed per model rebuild) - the
     * condition under which the finished children of RUNNING nodes collapse into "Finished
     * items" gate rows. After the run all gates dissolve.
     */
    private boolean runActive;
    /**
     * R47: the parents whose gate is currently REVEALED (double-clicked). EDT-only; cleared on
     * store switch. The gate itself always renders while its parent runs; this set only decides
     * whether the grouped children render with it.
     */
    private final Set<Integer> revealedGateNodeIds = new HashSet<>();
    /**
     * The active node that the auto-expand last acted on (R44): a change - or the active
     * row disappearing from the model - re-arms the chain expansion.
     */
    private int lastFollowedActiveNodeId;
    /**
     * The active node that the row scroll last followed: a separate marker from
     * {@link #lastFollowedActiveNodeId} because the expansion runs before the row build
     * (follow-before-build) while the scroll must still only follow a NEWLY active node -
     * re-scrolling on every tick would fight the user's own scrolling (R44). Restored by
     * owner feedback 2026-12-03 (work item 1432): the pinned progress zone shows the
     * progress bars, but the log list itself must keep following the active step.
     */
    private int lastScrolledActiveNodeId;
    private volatile long latestNodeTs;
    private volatile long lastKnownLine;
    /**
     * True while one scheduler pass is queued behind a chunk apply (EDT-only): a chained scan's
     * discovered boundary can make a successor chunk schedulable that the previous pass could
     * not fill - the passes coalesce so a burst of applies queues one pass, not one per chunk.
     */
    private boolean chunkApplyPassQueued;
    private volatile long fileSize;

    /**
     * The visible record categories of the toggle-button filter (R22). Replaced - never mutated -
     * on the EDT (button clicks); read on background threads (detail page filtering).
     */
    private volatile EnumSet<RecordCategory> visibleCategories = EnumSet.of(RecordCategory.INFO, RecordCategory.WARNING, RecordCategory.ERROR);

    /**
     * Live per-category record counts (the toggle buttons' glanceable volumes). Incremented by the
     * batch/catch-up record accumulation (off the EDT); read on the EDT (button labels).
     */
    private final AtomicLong[] categoryCounts = new AtomicLong[RecordCategory.values().length];

    // EDT-only
    private final Map<Integer, Integer> rowPositions = new HashMap<>();
    /**
     * The virtual detail blocks emitted by the current rebuild pass (R21) - passed to the row
     * model's reset. EDT-only, valid only during {@code updateTreeModel}.
     */
    private final List<VirtualBlock> rebuildBlocks = new ArrayList<>();
    private int rebuildBlockShift;
    /**
     * Per-rebuild memo of {@link #countRenderedSubtreeNodes} (the R29 badge numbers). The badge
     * count of each rendered node walks the subtree twice and shares its recursion shape with its
     * ancestors' walks, which made a plain rebuild O(N x depth); the memo makes the counting one
     * pass over the renderable node set. Cleared at the start of every rebuild (it depends on the
     * filters and the state, which the rebuild re-reads).
     */
    private final Map<Integer, Integer> renderedSubtreeCountMemo = new HashMap<>();

    // --- Virtual detail scroll state (R30; all EDT-only) ---
    /**
     * The node whose detail tail the view follows while {@link #detailAutoscroll} is engaged
     * (the most recently expanded node, re-targeted by the go-to-end button).
     */
    private int autoscrollNodeId;
    private boolean detailAutoscroll;
    /**
     * Pending scroll-to-detail-end request (expansion and the go-to-end button set it; the next
     * refresh tick applies it once the row positions are known).
     */
    private int scrollToDetailEndNodeId;
    /**
     * The most recently expanded node (the go-to-end/autoscroll target when the viewport is
     * outside any detail block).
     */
    private int lastExpandedNodeId;
    /**
     * True while a programmatic scroll runs - the adjustment listener must not interpret it as a
     * manual scroll-up (which disengages the detail autoscroll).
     */
    private boolean scrollProgrammatic;
    private int lastScrollValue;
    /**
     * The model size at the last adjustment event: a model shrink (a closed stack trace, an
     * eroded parent window over a growing descendant) clamps the scrollbar value while the
     * viewport stays pinned - that decrease is not a user scroll-up.
     */
    private int lastScrollModelSize;

    private final Timer refreshTimer;
    private final ExecutorService backgroundExecutor = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "JIPipe-Progress-Tree-Read");
        thread.setDaemon(true);
        return thread;
    });

    /**
     * Scaling limit 1 - incremental node index. The rebuild used to walk every node of the store
     * on every dirty tick (O(N) per tick: the child map, the per-node state touch, and the
     * newest-RUNNING scan), which is fine at ~100k nodes and a wall beyond. The child map and the
     * RUNNING set are now maintained incrementally: {@link #accumulate} records the deltas of
     * every accumulated record (both constant-time per record), and the rebuild folds them in
     * with {@link #applyNodeIndexDeltas} and drops the nodes of a store change with
     * {@link #resetNodeIndex}.
     *
     * <p>Both structures are rebuilt-side state: mutated on the EDT (the rebuild folds the
     * deltas into the tick's snapshot), replaced wholesale on a store switch. The volatile swap
     * keeps a concurrent switch (the batch handler's {@link #switchStore} runs on the store's
     * writer thread) from corrupting an in-flight rebuild iteration - a tick that already
     * snapshotted the old map renders it once, the next tick sees the fresh one (the same
     * one-stale-tick tolerance as the {@code store} snapshot in {@link #refreshTick}).</p>
     */
    private volatile Map<Integer, List<Integer>> childMap = new HashMap<>();

    /**
     * The nodes currently RUNNING (execution state, not the level filter): created by a node
     * delta, removed by its terminal delta. The rebuild's active-node pick (R44) reads the
     * candidates' {@link NodeUiState#lastTs} from here instead of walking every node of the
     * store; a final per-candidate state check against the store heals divergence (the
     * read-only reopen's finish sweep fixes index states without records). Volatile-swapped on
     * a store switch, see {@link #childMap}.
     */
    private volatile Set<Integer> runningNodeIds = new HashSet<>();

    /**
     * The parent of every indexed node (the normalized creation parent): lets a work-start delta
     * mark the ancestor chains whose sibling sort keys can change (R49: a node's sort key is its
     * subtree-activity start, so a descendant starting work can change the keys of every
     * ancestor above it whose own start is still unset). Volatile-swapped on a store switch,
     * see {@link #childMap}.
     */
    private volatile Map<Integer, Integer> parentOfNode = new HashMap<>();

    /**
     * The parents whose child lists must be re-sorted at the next rebuild: a creation delta adds
     * the parent, a work-start delta adds every ancestor on the started node's parent chain
     * (once per node per run, so the amortized cost is trivial). Cleared by the rebuild after
     * the re-sort; volatile-swapped on a store switch, see {@link #childMap}.
     */
    private volatile Set<Integer> dirtySortParents = new HashSet<>();

    /**
     * Record deltas observed by {@link #accumulate} since the last rebuild, tagged with the
     * {@link #generation} of their store: node creations ({@code int[0] = generation},
     * {@code int[1] = id}, {@code int[2] = parent &gt;= 1}), terminal transitions
     * ({@code int[2] = -1}) and work starts ({@code int[2] = -2}, the node's first work record
     * stamped its {@link NodeUiState#workFirstTs}). A node is RUNNING from its creation delta
     * until its terminal delta. The generation tag lets the EDT drop deltas of a store that was
     * switched away mid catch-up - the scan stops at its next generation check, but its last
     * page can land after {@link #resetNodeIndex} cleared the queue. Drained on the EDT in
     * {@link #applyNodeIndexDeltas}.
     */
    private final ConcurrentLinkedQueue<int[]> nodeIndexDeltas = new ConcurrentLinkedQueue<>();

    /**
     * Creates a new progress tree panel.
     *
     * @param workbench the desktop workbench (used by the Export action; may be null - Export stays disabled)
     */
    public JIPipeDesktopProgressTreePanel(JIPipeDesktopWorkbench workbench) {
        this.workbench = workbench;
        for (RecordCategory category : RecordCategory.values()) {
            categoryCounts[category.ordinal()] = new AtomicLong();
        }
        this.list = new ProgressTreeList();
        this.rowSpinner = new SpinnerIcon(list, 14);
        this.renderer = new JIPipeDesktopProgressTreeRowRenderer(rowSpinner);
        this.footerSpinner = new SpinnerIcon(footerStateLabel, 14);
        this.pinnedList = new JList<>(pinnedListModel);
        this.pinnedSpinner = new SpinnerIcon(pinnedList, 14);
        this.pinnedRenderer = new JIPipeDesktopProgressTreeRowRenderer(pinnedSpinner);
        this.listScrollPane = new JScrollPane(list);
        initialize();
        this.refreshTimer = new Timer(REFRESH_INTERVAL_MILLIS, e -> refreshTick());
        refreshTimer.start();
    }

    private void initialize() {
        setLayout(new BorderLayout());

        // Flat chrome on the panel background: the panel fills its host edge-to-edge, with the
        // header/footer as flat strips separated by hairlines (mockup: no rounded island, no rim)
        var style = ThemeUtils.getCurrentStyle();
        setOpaque(true);
        setBackground(style.getPanelBackground());

        // Header: one adaptive toolbar row (the #1400 dynamic toolbar). Groups degrade in tier
        // order when the row is too narrow: the view switches fold first (the widest and least
        // glanceable controls; they mirror as checkable rows of the collapsed menu or the
        // drawer), then the display mode and the export menu collapse into labelled menus, and
        // the record and filter groups last. Owner report 2026-12-03: the fixed BorderLayout
        // header clipped its right half on narrow windows. Owner report 2026-12-04: the view
        // switches must not sit in the anchor tier - they were always on the row and clipped
        // everything else on narrow windows.
        headerToolBar.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createEmptyBorder(2, 12, 2, 12),
                BorderFactory.createMatteBorder(0, 0, 1, 0, style.getBorderColor())));
        JIPipeDesktopToolBar.Group viewGroup = headerToolBar.getOrCreateGroup("view", "View", Tier.SECONDARY, 2);
        viewGroup.addAction(JIPipeDesktopToolBarAction.checkBox(showLogCheckBox));
        viewGroup.addAction(JIPipeDesktopToolBarAction.checkBox(autoShowProgressCheckBox));
        viewGroup.addAction(JIPipeDesktopToolBarAction.checkBox(autoViewResultsCheckBox));
        JIPipeDesktopToolBar.Group detailGroup = headerToolBar.getOrCreateGroup("records", "Records", Tier.PRIMARY);
        detailGroup.addAction(JIPipeDesktopToolBarAction.toggle(detailAutoscrollButton));
        detailGroup.addAction(JIPipeDesktopToolBarAction.button("Jump to newest record",
                "Jump to the newest record of the expanded node", JIPipe.RESOURCES.getIcon16("actions/go-bottom.png"),
                this::goToNewestRecords));
        this.detailGoToEndButton = (JButton) detailGroup.getItems().get(detailGroup.getItems().size() - 1).getFirstComponent();
        JIPipeDesktopToolBar.Group filterGroup = headerToolBar.getOrCreateGroup("filter", "Records filter", Tier.PRIMARY, 1);
        filterGroup.addAction(JIPipeDesktopToolBarAction.toggle(debugToggleButton));
        filterGroup.addAction(JIPipeDesktopToolBarAction.toggle(infoToggleButton));
        filterGroup.addAction(JIPipeDesktopToolBarAction.toggle(warningToggleButton));
        filterGroup.addAction(JIPipeDesktopToolBarAction.toggle(errorToggleButton));
        JIPipeDesktopToolBar.Group displayGroup = headerToolBar.getOrCreateGroup("display", "Progress display", Tier.SECONDARY);
        displayGroup.addAction(JIPipeDesktopToolBarAction.comboBox(displayModeComboBox));
        JIPipeDesktopToolBar.Group exportGroup = headerToolBar.getOrCreateGroup("export", "Export", Tier.SECONDARY, 1);
        JMenuItem copySelectedRowsItem = UIUtils.createMenuItem("Copy selected rows", "Copies the selected rows",
                JIPipe.RESOURCES.getIcon16("actions/copy.png"), this::copySelectedRows);
        JIPipeDesktopToolBarAction exportAction = JIPipeDesktopToolBarAction.menuButton("Export",
                "Export the underlying run data file, or copy the log",
                JIPipe.RESOURCES.getIcon16("actions/document-export.png"),
                UIUtils.createMenuItem("Export", "Exports the underlying run data file",
                        JIPipe.RESOURCES.getIcon16("actions/document-export.png"), this::exportDataFile),
                null,
                copySelectedRowsItem,
                UIUtils.createMenuItem("Copy whole log", "Copies the whole rendered log (last "
                        + NumberFormat.getIntegerInstance().format(COPY_LINE_LIMIT) + " lines)",
                        JIPipe.RESOURCES.getIcon16("actions/copy.png"), this::copyToClipboard));
        exportGroup.addAction(exportAction);
        exportAction.getPopupMenu().addPopupMenuListener(new javax.swing.event.PopupMenuListener() {
            @Override
            public void popupMenuWillBecomeVisible(javax.swing.event.PopupMenuEvent e) {
                copySelectedRowsItem.setEnabled(list.getSelectedIndices().length > 0);
            }

            @Override
            public void popupMenuWillBecomeInvisible(javax.swing.event.PopupMenuEvent e) {
            }

            @Override
            public void popupMenuCanceled(javax.swing.event.PopupMenuEvent e) {
            }
        });
        this.exportButton = (JButton) exportGroup.getItems().get(exportGroup.getItems().size() - 1).getFirstComponent();
        exportButton.setEnabled(false);
        add(headerToolBar, BorderLayout.NORTH);

        // Center: the flat, virtualized row list, with the pinned progress zone (work item 1432)
        // as a fixed strip above it - the strip shows the active progress items while the log
        // scrolls independently below
        list.setBackground(style.getPanelBackground());
        list.setCellRenderer(renderer);
        list.setFont(list.getFont().deriveFont(12.0f));
        list.setFixedCellHeight(Math.max(22, getFontMetrics(list.getFont()).getHeight() + 9));
        list.setLayoutOrientation(JList.VERTICAL);
        listScrollPane.setVerticalScrollBarPolicy(ScrollPaneConstants.VERTICAL_SCROLLBAR_ALWAYS);
        listScrollPane.getViewport().setBackground(style.getPanelBackground());
        listScrollPane.setBorder(BorderFactory.createEmptyBorder(4, 0, 4, 0));
        pinnedStripPanel.setOpaque(false);
        pinnedStripPanel.setVisible(false);
        pinnedStripPanel.setBorder(BorderFactory.createMatteBorder(0, 0, 1, 0, style.getBorderColor()));
        pinnedStripPanel.add(pinnedList, BorderLayout.CENTER);
        pinnedList.setBackground(style.getPanelBackground());
        pinnedList.setCellRenderer(pinnedRenderer);
        pinnedList.setFont(list.getFont());
        pinnedList.setFixedCellHeight(list.getFixedCellHeight());
        pinnedList.setLayoutOrientation(JList.VERTICAL);
        pinnedList.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        pinnedList.setFocusable(false);
        pinnedList.setOpaque(true);
        JPanel centerPanel = new JPanel(new BorderLayout());
        centerPanel.setOpaque(false);
        centerPanel.add(pinnedStripPanel, BorderLayout.NORTH);
        centerPanel.add(listScrollPane, BorderLayout.CENTER);
        add(centerPanel, BorderLayout.CENTER);
        // Clicking a pinned row navigates to the node in the tree (user-initiated, the only
        // remaining scroll trigger): it expands the node's chain and scrolls the row into view
        pinnedList.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent e) {
                int index = pinnedList.locationToIndex(e.getPoint());
                if (index < 0) {
                    return;
                }
                JIPipeDesktopProgressTreeRowRenderer.Row row = pinnedListModel.getElementAt(index);
                if (row instanceof JIPipeDesktopProgressTreeRowRenderer.NodeRow nodeRow) {
                    navigateToNode(nodeRow.getNodeId());
                }
            }
        });
        pinnedList.addMouseMotionListener(new MouseAdapter() {
            @Override
            public void mouseMoved(MouseEvent e) {
                int index = pinnedList.locationToIndex(e.getPoint());
                JIPipeDesktopProgressTreeRowRenderer.Row row = index >= 0 ? pinnedListModel.getElementAt(index) : null;
                boolean interactive = row instanceof JIPipeDesktopProgressTreeRowRenderer.NodeRow;
                pinnedList.setCursor(Cursor.getPredefinedCursor(interactive ? Cursor.HAND_CURSOR : Cursor.DEFAULT_CURSOR));
            }
        });

        // Scroll tracking (R30): a manual scroll-up pauses the detail tail follow; every scroll
        // position change loads the chunks of the surrounding viewport
        listScrollPane.getVerticalScrollBar().addAdjustmentListener(e -> {
            int value = e.getAdjustable().getValue();
            int modelSize = listModel.getSize();
            boolean scrolledUp = value < lastScrollValue;
            // A model shrink clamps the scrollbar value while the viewport stays pinned at the
            // bottom - that decrease is not a user scroll-up (the follow re-asserts the tail
            // position right after the rebuild)
            boolean modelShrank = modelSize < lastScrollModelSize;
            lastScrollValue = value;
            lastScrollModelSize = modelSize;
            if (scrolledUp && !modelShrank && detailAutoscroll && !scrollProgrammatic) {
                detailAutoscroll = false;
                autoscrollNodeId = 0;
                detailAutoscrollButton.setSelected(false);
            }
            JIPipeProgressLog s = store;
            if (s != null) {
                scheduleVirtualChunkLoads(s);
            }
        });

        // Footer: state icon | info line (status · records · data file, ellipsized) | buttons
        JPanel footerPanel = new JPanel(new BorderLayout(8, 0));
        footerPanel.setOpaque(false);
        footerPanel.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(1, 0, 0, 0, style.getBorderColor()),
                BorderFactory.createEmptyBorder(8, 12, 8, 12)));
        footerStateLabel.setIcon(footerSpinner);
        footerStateLabel.setFont(footerStateLabel.getFont().deriveFont(12.0f));
        footerStateLabel.setAlignmentY(0.5f);
        footerInfoLabel.setFont(footerInfoLabel.getFont().deriveFont(12.0f));
        footerInfoLabel.setForeground(style.getTextMuted());
        footerInfoLabel.setAlignmentY(0.5f);

        // Detail scroll controls (R30, rendered in the header toolbar's record group): tail
        // follow + go-to-end. Independent of the header's "Auto show progress" (which governs
        // the row list, not the expanded details). The go-to-end button is toolbar-managed (its
        // listener went with the factory); the panel only drives its enabled state.
        detailAutoscrollButton.setEnabled(false);
        detailAutoscrollButton.setToolTipText("Follow the tail of the expanded records (scrolling up pauses it)");
        detailAutoscrollButton.addActionListener(e -> {
            if (detailAutoscrollButton.isSelected()) {
                int nodeId = currentDetailNodeId();
                if (nodeId > 0) {
                    engageDetailAutoscroll(nodeId);
                } else {
                    detailAutoscrollButton.setSelected(false);
                }
            } else {
                detailAutoscroll = false;
                autoscrollNodeId = 0;
            }
        });
        // The info line sits in CENTER: it is the only region that gives way when the footer is
        // too narrow (the label paints itself ellipsized), so it can never overlap its
        // neighbors again. The state icon (WEST) and the buttons with the Cancel action (EAST)
        // keep their preferred widths
        footerButtons.setOpaque(false);
        footerPanel.add(footerStateLabel, BorderLayout.WEST);
        footerPanel.add(footerInfoLabel, BorderLayout.CENTER);
        footerPanel.add(footerButtons, BorderLayout.EAST);
        add(footerPanel, BorderLayout.SOUTH);

        showLogCheckBox.setSelected(true);
        showLogCheckBox.addActionListener(e -> updateShowLogVisibility());
        autoShowProgressCheckBox.setSelected(true);
        autoShowProgressCheckBox.setToolTipText("Automatically expand the chain of the currently running node");
        // The display mode (work item 1432): write-through to the remembered application setting;
        // the per-tick read applies it (also to every other open panel) within one refresh tick
        // Select before attaching the listener: the programmatic select fires an action event
        displayModeComboBox.setSelectedItem(JIPipeGeneralUIApplicationSettings.getInstance().getProgressDisplayMode());
        displayModeComboBox.addActionListener(e -> {
            Object selected = displayModeComboBox.getSelectedItem();
            if (selected instanceof JIPipeProgressDisplayMode mode) {
                JIPipeGeneralUIApplicationSettings.getInstance().setProgressDisplayMode(mode);
                refreshNow();
            }
        });
        // Toggle-button filter (R22): each button toggles its category's visibility and carries a
        // live per-category record count. Default: debug off, info/warning/error on.
        debugToggleButton.setSelected(false);
        debugToggleButton.setToolTipText("Toggle DEBUG records (per-item/per-pair logging)");
        infoToggleButton.setSelected(true);
        infoToggleButton.setToolTipText("Toggle INFO records");
        warningToggleButton.setSelected(true);
        warningToggleButton.setToolTipText("Toggle warnings (including run-level notifications)");
        errorToggleButton.setSelected(true);
        errorToggleButton.setToolTipText("Toggle errors");
        debugToggleButton.addActionListener(e -> toggleCategory(RecordCategory.DEBUG, debugToggleButton.isSelected()));
        infoToggleButton.addActionListener(e -> toggleCategory(RecordCategory.INFO, infoToggleButton.isSelected()));
        warningToggleButton.addActionListener(e -> toggleCategory(RecordCategory.WARNING, warningToggleButton.isSelected()));
        errorToggleButton.addActionListener(e -> toggleCategory(RecordCategory.ERROR, errorToggleButton.isSelected()));
        updateCategoryButtons();

        // Apply the initial visibility: the host applies the restored RUN_QUEUE_SHOW_LOG setting
        // via setShowLogSelected BEFORE this line (a programmatic setSelected fires no ActionEvent,
        // so the visibility must not rely on the action listener alone)
        headerToolBar.rebuild();
        updateDetailControls();
        updateShowLogVisibility();
    }

    /**
     * Applies the Show log checkbox's state to the list's visibility (both the constructor-time
     * programmatic restore and user clicks go through this path). Delegates to the single
     * visibility writer with the cached strip state (the strip's own inputs did not change).
     */
    private void updateShowLogVisibility() {
        updateCenterVisibility(lastStripHasRows);
    }

    /**
     * The display mode of the current build: read from the settings sheet on every use, so all
     * simultaneously open panels converge on a mode change within one refresh tick (no event
     * plumbing).
     */
    private JIPipeProgressDisplayMode displayMode() {
        return JIPipeGeneralUIApplicationSettings.getInstance().getProgressDisplayMode();
    }

    /**
     * The single writer of the center area's visibility (work item 1432): the pinned zone's and
     * the log list's visibility per {@link #isPinnedZoneVisible} / {@link #isLogListVisible}.
     * Caches its inputs for {@link #applyModeIfChanged}.
     *
     * @param stripHasRows whether the current pinned row list is non-empty
     */
    private void updateCenterVisibility(boolean stripHasRows) {
        lastStripHasRows = stripHasRows;
        lastAppliedDisplayMode = displayMode();
        pinnedStripPanel.setVisible(isPinnedZoneVisible(displayMode(), runActive, stripHasRows));
        listScrollPane.setVisible(isLogListVisible(displayMode(), runActive, showLogCheckBox.isSelected()));
        revalidate();
        repaint();
    }

    /**
     * Re-applies the center visibility when the display mode changed since the last application
     * (the per-tick convergence: a mode change in another open panel lands here even while no
     * records arrive and the tick is not dirty).
     */
    private void applyModeIfChanged() {
        if (displayMode() != lastAppliedDisplayMode) {
            updateCenterVisibility(lastStripHasRows);
        }
    }

    // -------------------------------------------------------------------------
    // Public API
    // -------------------------------------------------------------------------

    /**
     * Shows the progress of the given store (called with the run's current store - a graph run may
     * adopt a new store mid-flight; the first batch of the new store switches the view).
     *
     * @param newStore the store (may be null to clear)
     */
    public void setProgressStore(JIPipeProgressLog newStore) {
        if (!SwingUtilities.isEventDispatchThread()) {
            SwingUtilities.invokeLater(() -> setProgressStore(newStore));
            return;
        }
        if (newStore == store) {
            return;
        }
        switchStore(newStore);
        // A store attached while its run already finished will not emit batches anymore, and
        // silent/stdout stores never emit: read their existing records once. Active file-backed
        // stores schedule the same catch-up from their first batch (covering only the pre-attach
        // lines - batches cover the rest without double-counting).
        JIPipeProgressNode root = newStore != null ? newStore.getNode(newStore.getRootNodeId()) : null;
        if (newStore != null && (root == null || root.getState() != JIPipeProgressNodeState.RUNNING || newStore.getFile() == null)
                && catchUpScheduled.compareAndSet(false, true)) {
            scheduleCatchUp(1, Integer.MAX_VALUE);
        }
        refreshNow();
    }

    /**
     * Clears the view (a new run starts).
     */
    public void reset() {
        setProgressStore(null);
    }

    /**
     * Handles ONE coalesced batch of the monitored store. Runs on the store's writer thread: reads
     * the batch's records once to maintain the per-node timestamp/debug counters (bounded by the
     * coalesce interval), marks the model dirty, and hops everything else to the EDT.
     * The empty final batch (fromLine &gt; toLine) only triggers a refresh - the run's
     * Finished/Interrupted events own the terminal state.
     *
     * @param batch the coalesced batch
     */
    public void onProgressBatch(JIPipeProgressLog.ProgressBatchEvent batch) {
        JIPipeProgressLog batchStore = (JIPipeProgressLog) batch.getSource();
        if (batchStore != store) {
            switchStore(batchStore);
        }
        if (batch.fromLine() <= batch.toLine()) {
            // The accumulated prefix as this batch sees it: the gap check below must judge
            // contiguity against the value before this batch, not after its own advance
            long prevLastKnown = lastKnownLine;
            // Read the batch's records once (the same bounded reads the previous flat panels did)
            // to maintain the timestamps and hidden-debug counters; no rendering, no EDT work
            accumulate(batchStore, batchStore.readRecords(batch.fromLine(), batch.toLine() - batch.fromLine() + 1));
            if (batch.toLine() > lastKnownLine) {
                lastKnownLine = batch.toLine();
            }
            // A catch-up is needed only for lines that no batch fed yet: fromLine beyond the
            // already-accumulated prefix. The first batch of a live run starts at line 1 and
            // every later batch continues contiguously, so a fromLine > 1 on its own is normal,
            // not a gap. Triggering the catch-up on fromLine > 1 re-accumulated the covered
            // prefix and counted its records twice: the inflated extents made every tail read
            // come up short, so the expanded nodes' placeholders never resolved (V6-1).
            if (batch.fromLine() > prevLastKnown + 1) {
                scheduleCatchUp((int) Math.min(prevLastKnown + 1, batch.fromLine() - 1L), batch.fromLine() - 1);
            }
            // Run-level records (notifications) change no node: re-read expanded RUNNING nodes so
            // new notifications surface in their detail windows
            for (Integer expandedId : expandedNodeIds) {
                JIPipeProgressNode expandedNode = batchStore.getNode(expandedId);
                if (expandedNode != null && expandedNode.getState() == JIPipeProgressNodeState.RUNNING) {
                    pendingNodeIds.add(expandedId);
                }
            }
        }
        pendingNodeIds.addAll(batch.changedNodes());
        dirty = true;
    }

    public boolean isShowLogSelected() {
        return showLogCheckBox.isSelected();
    }

    public void setShowLogSelected(boolean selected) {
        showLogCheckBox.setSelected(selected);
        // A programmatic setSelected fires no ActionEvent - the host restores the stored
        // RUN_QUEUE_SHOW_LOG setting through this setter, so the visibility must be applied here
        updateShowLogVisibility();
    }

    public JCheckBox getShowLogCheckBox() {
        return showLogCheckBox;
    }

    /**
     * Whether to automatically scroll to the running row. In the graph editor the same toggle also
     * drives the dock behavior of the run manager (exposed via the hosting panels).
     */
    public boolean isAutoShowProgress() {
        return autoShowProgressCheckBox.isSelected();
    }

    public void setAutoShowProgressSelected(boolean selected) {
        autoShowProgressCheckBox.setSelected(selected);
    }

    /**
     * Semantic passthrough for run managers (auto-open results). The tree panel itself does not
     * act on this toggle.
     */
    public boolean isAutoViewResults() {
        return autoViewResultsCheckBox.isSelected();
    }

    public void setAutoViewResultsSelected(boolean selected) {
        autoViewResultsCheckBox.setSelected(selected);
    }

    /**
     * Adds a component to the header toolbar's custom group (the owner's extension slot). The
     * group degrades like every toolbar group: it collapses into a labelled menu and finally
     * into the chevron's drawer when the row is too narrow.
     *
     * @param component the component
     */
    public void addHeaderComponent(Component component) {
        JIPipeDesktopToolBar.Group custom = headerToolBar.getOrCreateGroup("custom", "Custom", Tier.TERTIARY);
        custom.addAction(JIPipeDesktopToolBarAction.labeledControl("", (JComponent) component));
        headerToolBar.rebuild();
    }

    /**
     * Adds a component to the footer (typically the Cancel/Close buttons of the hosting window).
     *
     * @param component the component
     */
    public void addFooterComponent(Component component) {
        footerButtons.add(component);
        footerButtons.revalidate();
        footerButtons.repaint();
    }

    /**
     * Stops the refresh timer and the background reads. Called by the hosting panel when disposed.
     */
    public void dispose() {
        refreshTimer.stop();
        backgroundExecutor.shutdownNow();
        rowSpinner.stop();
        footerSpinner.stop();
        pinnedSpinner.stop();
    }

    // -------------------------------------------------------------------------
    // Store switching and batch accumulation (writer thread + EDT)
    // -------------------------------------------------------------------------

    private void switchStore(JIPipeProgressLog newStore) {
        synchronized (storeLock) {
            store = newStore;
            generation.incrementAndGet();
            nodeStates.clear();
            partitionChips.clear();
            openStacks.clear();
            pendingNodeIds.clear();
            expandedNodeIds.clear();
            latestNodeId = 0;
            footerProgressNodeId = 0;
            activeNodeId = 0;
            runActive = false;
            revealedGateNodeIds.clear();
            lastFollowedActiveNodeId = 0;
            lastScrolledActiveNodeId = 0;
            latestNodeTs = 0;
            lastKnownLine = 0;
            fileSize = 0;
            for (AtomicLong count : categoryCounts) {
                count.set(0);
            }
            catchUpScheduled.set(false);
            // Scaling limit 1: the incremental child map and RUNNING set belong to the old store
            resetNodeIndex();
        }
        dirty = true;
        SwingUtilities.invokeLater(() -> {
            listModel.reset(List.of(), List.of());
            rowPositions.clear();
            pinnedListModel.reset();
            updateFooter();
        });
    }

    /**
     * Accumulates the per-node counters (first/last timestamp, hidden-debug count, renderable
     * record count) and the per-category record counts (the toggle buttons' volumes) from records.
     * Called on the writer thread (per batch) and on the background executor (catch-up scan); all
     * state is atomic. Batch deltas plus the catch-up scan partition the record lines exactly once,
     * so the counts are exact for the observed range.
     */
    private void accumulate(JIPipeProgressLog s, List<JIPipeProgressRecord> records) {
        int rootNodeId = s.getRootNodeId();
        for (JIPipeProgressRecord record : records) {
            // R41: remember the newest determinate-progress node for the running footer (the
            // catch-up scan feeds the same records, so a mid-run attach heals it too). The footer
            // read filters root and phase nodes out (fix round 1, F6).
            if (record instanceof JIPipeProgressRecord.Progress progressRecord && progressRecord.mx() > 0) {
                footerProgressNodeId = progressRecord.id();
            }
            RecordCategory category = categoryOf(record);
            if (category != null) {
                categoryCounts[category.ordinal()].incrementAndGet();
            }
            int nodeId = recordNodeId(record);
            if (nodeId <= 0) {
                continue;
            }
            // Scaling limit 1: feed the incremental node index. Node records create the node
            // (RUNNING from creation, JIPipeProgressLog applies the terminal state when the
            // NodeFinished record drains); NodeFinished records terminate it. The delta triple
            // carries both cases: p >= 1 creates with that parent, the -1-sentinel terminates.
            // The record stream is complete: the store's finish sweep emits a NodeFinished for
            // every node still RUNNING at run end, and the read-only reopen applies the same
            // sweep to the reconstructed index. The generation tag lets the rebuild drop the
            // deltas of a store that was switched away mid catch-up.
            if (record instanceof JIPipeProgressRecord.Node nodeRecord) {
                int parent = nodeRecord.p() > 0 ? nodeRecord.p() : rootNodeId;
                nodeIndexDeltas.add(new int[]{generation.get(), nodeId, parent});
            } else if (record instanceof JIPipeProgressRecord.NodeFinished) {
                nodeIndexDeltas.add(new int[]{generation.get(), nodeId, -1});
            }
            NodeUiState state = nodeState(nodeId);
            long ts = recordTs(record);
            if (ts > 0) {
                state.firstTs.compareAndExchange(0, ts);
                state.lastTs.accumulateAndGet(ts, Math::max);
                // R49/R52: the activity start excludes the node's own creation record (a
                // pipeline-setup created algorithm would otherwise carry its creation time as
                // its activity start and the sibling sort would degenerate to creation order)
                // and DEBUG-level log records (the +I/+O slot narration and the Storage records
                // are debug - they stamp data arrival, not work start; a never-executed node
                // keeps no stamp and sorts into the never-started group). Non-Log records
                // always stamp.
                if (!(record instanceof JIPipeProgressRecord.Node)
                        && !(record instanceof JIPipeProgressRecord.Log logRecord
                        && logRecord.lv() == JIPipeLogLevel.DEBUG.value())) {
                    // Scaling limit 1: the transition from never-started to started changes the
                    // node's R49 sibling sort key, so the rebuild must re-sort the ancestor
                    // chains (the -2 delta marks them at drain time). The CAS result is the
                    // transition detector: exactly one record wins the 0 -> ts race.
                    if (state.workFirstTs.compareAndExchange(0, ts) == 0) {
                        nodeIndexDeltas.add(new int[]{generation.get(), nodeId, -2});
                    }
                }
            }
            if (record instanceof JIPipeProgressRecord.Log logRecord) {
                RecordCategory logCategory = categoryOfLevel(logRecord.lv());
                switch (logCategory) {
                    case DEBUG -> state.debugCount.incrementAndGet();
                    case INFO -> state.infoCount.incrementAndGet();
                    case WARNING -> state.warnCount.incrementAndGet();
                    case ERROR -> state.errorCount.incrementAndGet();
                }
            } else if (record instanceof JIPipeProgressRecord.Error) {
                state.errorCount.incrementAndGet();
            }
            // R38 machinery progress lands on the run root; a root p record is run-level noise,
            // not a step - it must not capture the footer's latest-node narration (fix round 1, F6)
            if (nodeId == rootNodeId && record instanceof JIPipeProgressRecord.Progress) {
                continue;
            }
            if (ts >= latestNodeTs) {
                latestNodeTs = ts;
                latestNodeId = nodeId;
            }
        }
    }

    /**
     * Returns the record's filter category ({@code null} for records that render nothing:
     * progress, node, node-finished, head, and run-status records).
     */
    private static RecordCategory categoryOf(JIPipeProgressRecord record) {
        if (record instanceof JIPipeProgressRecord.Log logRecord) {
            return categoryOfLevel(logRecord.lv());
        } else if (record instanceof JIPipeProgressRecord.Error) {
            return RecordCategory.ERROR;
        } else if (record instanceof JIPipeProgressRecord.Notification) {
            return RecordCategory.WARNING;
        }
        return null;
    }

    private static RecordCategory categoryOfLevel(int levelValue) {
        if (levelValue <= JIPipeLogLevel.DEBUG.value()) {
            return RecordCategory.DEBUG;
        } else if (levelValue <= JIPipeLogLevel.INFO.value()) {
            return RecordCategory.INFO;
        } else if (levelValue <= JIPipeLogLevel.WARN.value()) {
            return RecordCategory.WARNING;
        } else {
            return RecordCategory.ERROR;
        }
    }

    private NodeUiState nodeState(int nodeId) {
        return nodeStates.computeIfAbsent(nodeId, NodeUiState::new);
    }

    /**
     * Reads all records in the given line range once - covers the records that were written
     * before the panel attached to the store (full scan at attach time) or that sit in a gap
     * between the accumulated prefix and a later batch (bounded scan) - and applies them to the
     * counters. Ranges scheduled from the batch handler never overlap: each starts after the
     * accumulated prefix of its triggering batch, which is monotonically ahead of every earlier
     * scheduling point, so every covered line is counted exactly once.
     *
     * @param fromLine          the first line to read
     * @param upToLineExclusive the last line to stop before ({@link Integer#MAX_VALUE} = until the end)
     */
    private void scheduleCatchUp(int fromLine, int upToLineExclusive) {
        int gen = generation.get();
        JIPipeProgressLog storeSnapshot = store;
        backgroundExecutor.submit(() -> {
            int from = fromLine;
            while (from < upToLineExclusive && gen == generation.get() && !Thread.currentThread().isInterrupted()) {
                int limit = Math.min(CATCH_UP_PAGE_SIZE, upToLineExclusive - from);
                List<JIPipeProgressRecord> page = storeSnapshot.readRecords(from, limit);
                if (page.isEmpty()) {
                    break;
                }
                accumulate(storeSnapshot, page);
                if (upToLineExclusive == Integer.MAX_VALUE || page.size() < limit) {
                    // Reached the end (or the requested bound): the scanned lines are the full record count
                    lastKnownLine = Math.max(lastKnownLine, from + page.size() - 1);
                }
                if (page.size() < limit) {
                    break;
                }
                from += page.size();
            }
            if (upToLineExclusive != Integer.MAX_VALUE) {
                lastKnownLine = Math.max(lastKnownLine, upToLineExclusive - 1);
            }
            SwingUtilities.invokeLater(() -> {
                if (gen == generation.get()) {
                    refreshNow();
                }
            });
        });
    }

    // -------------------------------------------------------------------------
    // Refresh cycle (EDT)
    // -------------------------------------------------------------------------

    private void refreshNow() {
        dirty = true;
        refreshTick();
    }

    private void refreshTick() {
        if (!SwingUtilities.isEventDispatchThread()) {
            return;
        }
        JIPipeProgressLog s = store;
        // The chunk scheduler runs on EVERY tick (R37), not only on dirty ones: after the run's
        // last batch nothing sets dirty, and expansion's single pass starves whenever its reads
        // come up short or fail - in a finished run there are no batches and (without scrolling)
        // no further scheduling events, so placeholders would persist forever. The scheduler is
        // an async-load-completion concern; the model rebuild below stays batch-driven (R21).
        if (s != null) {
            scheduleVirtualChunkLoads(s);
        }
        // The display mode is read per tick (no event plumbing): a mode change in another open
        // panel must converge here within one tick even while no records arrive
        applyModeIfChanged();
        if (!dirty) {
            return;
        }
        dirty = false;
        if (s == null) {
            updateFooter();
            return;
        }
        updateTreeModel(s);
        followActiveNode();
        scheduleDetailReloads(s);
        updateFooter();
        updateCategoryButtons();
        scheduleFileSizeUpdate(s);
        updateSpinners(s);
        followDetailTail();
        updateDetailControls();
        autoScroll();
    }

    /**
     * The pinned-row selection of the progress pinning zone (work item 1432): the RUNNING nodes
     * that report determinate progress (the zone is for progress bars - a spinner-only running
     * node never pins, owner correction 2026-12-03) and pass the same visibility rules the tree
     * rows use (partitions are squashed away, a DEBUG-level node is hidden with its subtree
     * while the debug toggle is off, R27), ordered newest activity first ({@code lastTsOf}
     * descending; equal timestamps break by ascending node id, so concurrent iterations render
     * deterministically). The run root never pins (its state is the footer's business), and an
     * id whose state lookup returns null is dropped (the store dropped the node - the same
     * staleness guard the active-node pick applies). Returns the ids UNCAPPED: the caller
     * applies the display cap and derives the overflow count.
     *
     * @param runningIds    the incremental RUNNING set (already folded from the record deltas)
     * @param stateOf       the node state per id, or null when the index dropped the node
     * @param kindOf        the node kind per id
     * @param levelOf       the node level per id
     * @param maxProgressOf the node's maximum progress per id (only values above 0 pin)
     * @param lastTsOf      the node's last activity timestamp per id (0 when unknown)
     * @param debugVisible  whether the debug category toggle is on
     * @param rootNodeId    the store's root node id (excluded from pinning)
     * @return the eligible node ids, newest activity first, uncapped
     */
    static List<Integer> selectPinnedNodeIds(Set<Integer> runningIds,
                                             IntFunction<JIPipeProgressNodeState> stateOf,
                                             IntFunction<JIPipeProgressNodeKind> kindOf,
                                             IntFunction<JIPipeLogLevel> levelOf,
                                             IntFunction<Integer> maxProgressOf,
                                             IntFunction<Long> lastTsOf,
                                             boolean debugVisible,
                                             int rootNodeId) {
        List<Integer> result = new ArrayList<>(runningIds.size());
        for (Integer id : runningIds) {
            if (id == rootNodeId) {
                continue;
            }
            JIPipeProgressNodeState state = stateOf.apply(id);
            if (state != JIPipeProgressNodeState.RUNNING) {
                continue;
            }
            if (kindOf.apply(id) == JIPipeProgressNodeKind.PARTITION) {
                continue;
            }
            if (!debugVisible && levelOf.apply(id) == JIPipeLogLevel.DEBUG) {
                continue;
            }
            if (maxProgressOf.apply(id) <= 0) {
                continue;
            }
            result.add(id);
        }
        result.sort(Comparator.comparingLong((Integer id) -> lastTsOf.apply(id)).reversed()
                .thenComparing(id -> id));
        return result;
    }

    /**
     * The pinned zone's visibility per display mode (work item 1432): Combined shows it while
     * rows are pinned, ProgressOnly shows it while the run is active (with or without pinned
     * rows - a run whose visible nodes are all hidden still must not flash the log), LogOnly
     * never shows it.
     */
    static boolean isPinnedZoneVisible(JIPipeProgressDisplayMode mode, boolean runActive, boolean hasRows) {
        return switch (mode) {
            case Combined -> hasRows;
            case ProgressOnly -> runActive;
            case LogOnly -> false;
        };
    }

    /**
     * The log list's visibility per display mode (work item 1432): ProgressOnly hides it while
     * the run is active (the end-of-run flip restores it); otherwise it follows the Show log
     * switch as before.
     */
    static boolean isLogListVisible(JIPipeProgressDisplayMode mode, boolean runActive, boolean showLogSelected) {
        if (mode == JIPipeProgressDisplayMode.ProgressOnly && runActive) {
            return false;
        }
        return showLogSelected;
    }

    /**
     * The display label of a node row: the node's label, or {@code (unnamed)} when it is blank.
     * Shared by the tree rows and the pinned zone's rows.
     */
    private static String displayLabel(JIPipeProgressNode node) {
        String label = node.getLabel();
        if (label == null || label.isBlank()) {
            label = "(unnamed)";
        }
        return label;
    }

    /**
     * The faint {@code [uuid]} suffix derived from a {@code node://} location URI (R23); other or
     * absent locations render no suffix. Shared by the tree rows and the pinned zone's rows.
     */
    private static String uuidSuffixOf(JIPipeProgressNode node) {
        String location = node.getLocation();
        if (location != null && location.startsWith("node://")) {
            String uuid = location.substring("node://".length());
            if (!uuid.isBlank()) {
                return "[" + uuid + "]";
            }
        }
        return null;
    }

    /**
     * Builds the pinned zone's rows for one rebuild tick (work item 1432): the first
     * {@link #PINNED_MAX_ROWS} selected ids render as running {@code NodeRow}s (determinate
     * progress bar, phase text, no tree affordances - the strip is not a tree), further active
     * items collapse into one trailing {@code PinnedOverflowRow} that reports the hidden count.
     *
     * @param s            the store (in-memory node reads only)
     * @param runningIds   the incremental RUNNING set of the current tick
     * @param debugVisible whether the debug category toggle is on
     * @param rootNodeId   the store's root node id
     * @return the rows to publish into {@link #pinnedListModel}
     */
    private List<JIPipeDesktopProgressTreeRowRenderer.Row> buildPinnedRows(JIPipeProgressLog s,
                                                                           Set<Integer> runningIds,
                                                                           boolean debugVisible,
                                                                           int rootNodeId) {
        List<Integer> pinnedIds = selectPinnedNodeIds(runningIds,
                id -> {
                    JIPipeProgressNode node = s.getNode(id);
                    return node != null ? node.getState() : null;
                },
                id -> {
                    JIPipeProgressNode node = s.getNode(id);
                    return node != null ? node.getKind() : JIPipeProgressNodeKind.ITEM;
                },
                id -> {
                    JIPipeProgressNode node = s.getNode(id);
                    return node != null ? node.getLevel() : JIPipeLogLevel.INFO;
                },
                id -> {
                    JIPipeProgressNode node = s.getNode(id);
                    return node != null ? node.getMaxProgress() : 0;
                },
                id -> {
                    NodeUiState state = nodeStates.get(id);
                    return state != null ? state.lastTs.get() : 0L;
                },
                debugVisible, rootNodeId);
        List<JIPipeDesktopProgressTreeRowRenderer.Row> rows = new ArrayList<>();
        int rowCount = Math.min(pinnedIds.size(), PINNED_MAX_ROWS);
        for (int i = 0; i < rowCount; i++) {
            int id = pinnedIds.get(i);
            JIPipeProgressNode node = s.getNode(id);
            if (node == null) {
                continue;
            }
            NodeUiState state = nodeStates.get(id);
            long firstTs = state != null ? state.firstTs.get() : 0;
            long lastTs = state != null ? state.lastTs.get() : 0;
            rows.add(new JIPipeDesktopProgressTreeRowRenderer.NodeRow(
                    id,
                    0,
                    null,
                    displayLabel(node),
                    uuidSuffixOf(node),
                    JIPipeProgressNodeState.RUNNING,
                    false,
                    false,
                    0,
                    0,
                    node.getMaxProgress() > 0 ? node.getProgress() : -1,
                    node.getMaxProgress() > 0 ? node.getMaxProgress() : -1,
                    // R38: phase rows render no bar (machinery progress lives on the run root)
                    node.getKind() != JIPipeProgressNodeKind.PHASE,
                    phaseText(node, firstTs, lastTs)));
        }
        if (pinnedIds.size() > rowCount) {
            rows.add(new JIPipeDesktopProgressTreeRowRenderer.PinnedOverflowRow(pinnedIds.size() - rowCount));
        }
        return rows;
    }

    /**
     * The rebuild-stable identity of a row (fix round 1, R46): the shape of the former
     * tooltip-era row key derivation. Node rows key by node id, detail rows by node id + detail
     * slot, stack rows by node id + line, more/loading rows by their identity fields, gate rows
     * by parent node id. A row inside a virtual block (detail or placeholder) is keyed by node
     * id + slot instead (the "v" prefix) - the capture derives the slot from the containing
     * block, since the row object alone cannot distinguish the slots of a placeholder.
     */
    private static String selectionKey(JIPipeDesktopProgressTreeRowRenderer.Row row) {
        if (row instanceof JIPipeDesktopProgressTreeRowRenderer.NodeRow nodeRow) {
            return "n" + nodeRow.getNodeId();
        }
        if (row instanceof JIPipeDesktopProgressTreeRowRenderer.DetailRow detailRow) {
            if (detailRow.slot() >= 0) {
                return "d" + detailRow.nodeId() + ":" + detailRow.slot();
            }
            // A paged detail row has no slot (the page is a sliding window over the node's
            // records): the record's own content keys it, so the selection follows the record
            // until the record falls off the page
            return "d" + detailRow.nodeId() + ":r" + recordKey(detailRow.record());
        }
        if (row instanceof JIPipeDesktopProgressTreeRowRenderer.StackRow stackRow) {
            return "s" + stackRow.nodeId() + ":" + stackRow.line();
        }
        if (row instanceof JIPipeDesktopProgressTreeRowRenderer.MoreRow moreRow) {
            return "m" + moreRow.nodeId() + ":" + moreRow.olderCount();
        }
        if (row instanceof JIPipeDesktopProgressTreeRowRenderer.LoadingRow loadingRow) {
            return "l" + loadingRow.nodeId();
        }
        if (row instanceof JIPipeDesktopProgressTreeRowRenderer.FinishedItemsGateRow gateRow) {
            return "g" + gateRow.parentNodeId();
        }
        if (row instanceof JIPipeDesktopProgressTreeRowRenderer.PlaceholderRow placeholderRow) {
            // Without the block context (never the case on a real capture) the node id is all
            // the row carries
            return "p" + placeholderRow.nodeId();
        }
        return String.valueOf(row);
    }

    /**
     * The content identity of a record (paged detail rows have no slot to key by): the record
     * type, its timestamp, and its message fields.
     */
    private static String recordKey(JIPipeProgressRecord record) {
        if (record instanceof JIPipeProgressRecord.Log logRecord) {
            return logRecord.ts() + ":" + logRecord.lv() + ":" + logRecord.m();
        }
        if (record instanceof JIPipeProgressRecord.Error errorRecord) {
            return errorRecord.ts() + ":e:" + errorRecord.c() + ":" + errorRecord.m();
        }
        if (record instanceof JIPipeProgressRecord.Notification notificationRecord) {
            return notificationRecord.ts() + ":w:" + notificationRecord.h() + ":" + notificationRecord.d();
        }
        return String.valueOf(record);
    }

    /**
     * Whether two rows render the same content. The rebuild produces fresh row objects per tick,
     * so identity never holds; the display comparison drives the silent-swap tier of the row
     * model's {@code publish} (same key, same kind, same rendered values - only then can the
     * snapshot change without a list event). Rows compared here always share their
     * {@code selectionKey}, hence their kind.
     */
    private static boolean rowsDisplayEqual(JIPipeDesktopProgressTreeRowRenderer.Row a,
                                            JIPipeDesktopProgressTreeRowRenderer.Row b) {
        if (a == b) {
            return true;
        }
        if (a == null || b == null || a.getClass() != b.getClass()) {
            return false;
        }
        if (a instanceof JIPipeDesktopProgressTreeRowRenderer.NodeRow x) {
            JIPipeDesktopProgressTreeRowRenderer.NodeRow y = (JIPipeDesktopProgressTreeRowRenderer.NodeRow) b;
            return x.getNodeId() == y.getNodeId()
                    && x.getDepth() == y.getDepth()
                    && Objects.equals(x.getPartitionChip(), y.getPartitionChip())
                    && Objects.equals(x.getLabel(), y.getLabel())
                    && Objects.equals(x.getUuidSuffix(), y.getUuidSuffix())
                    && x.getState() == y.getState()
                    && x.isExpandable() == y.isExpandable()
                    && x.isExpanded() == y.isExpanded()
                    && x.getBadgeCount() == y.getBadgeCount()
                    && x.getDebugCount() == y.getDebugCount()
                    && x.getProgressValue() == y.getProgressValue()
                    && x.getProgressMax() == y.getProgressMax()
                    && x.isShowProgressBar() == y.isShowProgressBar()
                    && Objects.equals(x.getPhaseText(), y.getPhaseText());
        }
        if (a instanceof JIPipeDesktopProgressTreeRowRenderer.DetailRow x) {
            JIPipeDesktopProgressTreeRowRenderer.DetailRow y = (JIPipeDesktopProgressTreeRowRenderer.DetailRow) b;
            return x.nodeId() == y.nodeId()
                    && x.slot() == y.slot()
                    && x.hasStack() == y.hasStack()
                    && x.stackOpen() == y.stackOpen()
                    && recordKey(x.record()).equals(recordKey(y.record()));
        }
        if (a instanceof JIPipeDesktopProgressTreeRowRenderer.StackRow x) {
            JIPipeDesktopProgressTreeRowRenderer.StackRow y = (JIPipeDesktopProgressTreeRowRenderer.StackRow) b;
            return x.nodeId() == y.nodeId() && x.line().equals(y.line());
        }
        if (a instanceof JIPipeDesktopProgressTreeRowRenderer.MoreRow x) {
            JIPipeDesktopProgressTreeRowRenderer.MoreRow y = (JIPipeDesktopProgressTreeRowRenderer.MoreRow) b;
            return x.nodeId() == y.nodeId() && x.olderCount() == y.olderCount();
        }
        if (a instanceof JIPipeDesktopProgressTreeRowRenderer.LoadingRow x) {
            JIPipeDesktopProgressTreeRowRenderer.LoadingRow y = (JIPipeDesktopProgressTreeRowRenderer.LoadingRow) b;
            return x.nodeId() == y.nodeId();
        }
        if (a instanceof JIPipeDesktopProgressTreeRowRenderer.PlaceholderRow x) {
            JIPipeDesktopProgressTreeRowRenderer.PlaceholderRow y = (JIPipeDesktopProgressTreeRowRenderer.PlaceholderRow) b;
            return x.nodeId() == y.nodeId();
        }
        if (a instanceof JIPipeDesktopProgressTreeRowRenderer.FinishedItemsGateRow x) {
            JIPipeDesktopProgressTreeRowRenderer.FinishedItemsGateRow y = (JIPipeDesktopProgressTreeRowRenderer.FinishedItemsGateRow) b;
            return x.parentNodeId() == y.parentNodeId()
                    && x.depth() == y.depth()
                    && x.count() == y.count()
                    && x.firstTs() == y.firstTs()
                    && x.lastTs() == y.lastTs()
                    && x.revealed() == y.revealed();
        }
        return false;
    }

    /**
     * Bounded repaint of specific materialized rows after a silent snapshot swap: the model fired
     * no event, so the changed rows' flat bounds are repainted directly. Above the row limit the
     * whole list repaints once (cheaper than per-row bounds queries).
     */
    private void repaintRows(List<Integer> materializedIndices) {
        if (materializedIndices.isEmpty()) {
            return;
        }
        if (materializedIndices.size() > REPAINT_ROW_LIMIT) {
            list.repaint();
            return;
        }
        for (int materializedIndex : materializedIndices) {
            int flat = materializedIndex;
            for (VirtualBlock block : listModel.blocks) {
                if (block.rowsBefore <= materializedIndex) {
                    flat += block.extent;
                } else {
                    break;
                }
            }
            Rectangle bounds = list.getCellBounds(flat, flat);
            if (bounds != null) {
                list.repaint(bounds);
            }
        }
    }

    /**
     * Captures the current selection as rebuild-stable row keys (fix round 1, R46). Runs on the
     * EDT before a model reset.
     */
    private List<String> captureSelectionKeys() {
        int[] selected = list.getSelectedIndices();
        if (selected.length == 0) {
            return List.of();
        }
        List<String> keys = new ArrayList<>(selected.length);
        for (int index : selected) {
            JIPipeDesktopProgressTreeRowRenderer.Row row = listModel.getElementAt(index);
            VirtualBlock block = listModel.blockAt(index);
            if (block != null && !(row instanceof JIPipeDesktopProgressTreeRowRenderer.StackRow)) {
                int slot = block.flatOfRow(index - block.startIndex);
                if (slot >= 0) {
                    // The block context refines the key: detail and placeholder rows are
                    // distinct per slot (the row objects alone are not)
                    keys.add("v" + block.nodeId + ":" + slot);
                    continue;
                }
            }
            keys.add(selectionKey(row));
        }
        return keys;
    }

    /**
     * Restores the selection captured before a model reset (fix round 1, R46): the keys resolve
     * against the REBUILT model - materialized rows by a direct walk, virtual rows by their slot
     * within the node's block. Keys that no longer resolve are simply dropped.
     */
    private void restoreSelection(List<String> keys) {
        if (keys.isEmpty() || listModel.getSize() == 0) {
            return;
        }
        Set<String> wanted = new HashSet<>(keys);
        List<Integer> indices = new ArrayList<>();
        // Materialized rows: the flat index of materialized row i is i plus the extents of the
        // virtual blocks starting at or before it (the inverse of getElementAt's shift walk)
        for (int i = 0; i < listModel.materialized.size() && !wanted.isEmpty(); i++) {
            JIPipeDesktopProgressTreeRowRenderer.Row row = listModel.materialized.get(i);
            int flat = i;
            for (VirtualBlock block : listModel.blocks) {
                if (block.startIndex <= flat) {
                    flat += block.extent;
                } else {
                    break;
                }
            }
            if (wanted.remove(selectionKey(row))) {
                indices.add(flat);
            }
        }
        // Virtual rows: the key names the node and the slot (or the stack line); the node's
        // block maps it to the local row (rows after an OPEN stack trace shift by the trace's
        // line count - the inverse of flatOfRow)
        Iterator<String> wantedIterator = wanted.iterator();
        while (wantedIterator.hasNext()) {
            String key = wantedIterator.next();
            if (!(key.startsWith("v") || key.startsWith("s"))) {
                continue;
            }
            int colon = key.indexOf(':', 1);
            if (colon < 0) {
                continue;
            }
            int nodeId;
            try {
                nodeId = Integer.parseInt(key.substring(1, colon));
            } catch (NumberFormatException e) {
                continue;
            }
            VirtualBlock block = null;
            for (VirtualBlock candidate : listModel.blocks) {
                if (candidate.nodeId == nodeId) {
                    block = candidate;
                    break;
                }
            }
            if (block == null) {
                continue;
            }
            int local;
            if (key.startsWith("v")) {
                int slot;
                try {
                    slot = Integer.parseInt(key.substring(colon + 1));
                } catch (NumberFormatException e) {
                    continue;
                }
                if (slot >= block.slotCount) {
                    continue;
                }
                local = slot;
                for (int i = 0; i < block.anchorSlots.length; i++) {
                    if (block.anchorSlots[i] < slot) {
                        local += block.anchorLengths[i];
                    }
                }
            } else {
                // A stack line inside the block: find the anchor carrying the line
                String line = key.substring(colon + 1);
                local = -1;
                for (int i = 0; i < block.anchors.size() && local < 0; i++) {
                    String[] lines = block.anchors.get(i).lines();
                    for (int k = 0; k < lines.length; k++) {
                        if (lines[k].equals(line)) {
                            local = block.anchorSlots[i] + 1 + k;
                            for (int j = 0; j < i; j++) {
                                local += block.anchorLengths[j];
                            }
                            break;
                        }
                    }
                }
                if (local < 0) {
                    continue;
                }
            }
            indices.add(block.startIndex + local);
            wantedIterator.remove();
        }
        if (!indices.isEmpty()) {
            int[] restored = new int[indices.size()];
            for (int i = 0; i < indices.size(); i++) {
                restored[i] = indices.get(i);
            }
            list.setSelectedIndices(restored);
        }
    }

    /**
     * Scaling limit 1: folds the node index deltas accumulated since the last rebuild into the
     * tick's child map and RUNNING set. Constant-time per delta, so a tick costs O(new records)
     * instead of the former O(store nodes) walk - the walk (and with it the per-node
     * {@code nodeState} touch and the full RUNNING scan) is gone. Deltas of an older generation
     * (a store switched away mid catch-up) are dropped.
     *
     * <p>Creation deltas append to the parent's child list and mark it for the sibling re-sort;
     * work-start deltas (-2) mark every ancestor on the node's parent chain, since a descendant
     * starting work can change each ancestor's R49 sort key (the subtree-activity start).
     * Terminal deltas only leave the RUNNING set - the sort keys never read the execution
     * state.</p>
     *
     * <p>Called on the EDT only. The delta stream is complete and duplicate-free: the batch and
     * catch-up ranges never overlap (every covered line is accumulated exactly once), and the
     * store writes one creation record per node. Out-of-order accumulate (a mid-run attach
     * accumulates the first batch before the catch-up scan delivers the earlier creations) is
     * order-safe: a terminal delta for a not-yet-created node removes nothing, and the later
     * creation/terminal pair converges; the active-node pick re-checks each candidate against
     * the store regardless.</p>
     */
    static void foldNodeIndexDeltas(Queue<int[]> deltas,
                                    int currentGeneration,
                                    Map<Integer, List<Integer>> tickChildMap,
                                    Set<Integer> tickRunningIds,
                                    Map<Integer, Integer> tickParentOf,
                                    Set<Integer> tickDirtyParents) {
        int[] delta;
        while ((delta = deltas.poll()) != null) {
            if (delta[0] != currentGeneration) {
                continue;
            }
            int id = delta[1];
            int marker = delta[2];
            if (marker < 0) {
                if (marker == -2) {
                    // Work started: the node's key changed, and with it the key of every
                    // ancestor whose own start is still unset (their key is the min over their
                    // children). Walking the whole chain marks a superset - the extra lists
                    // re-sort to the order they already have.
                    Integer current = id;
                    while (current != null) {
                        Integer parent = tickParentOf.get(current);
                        if (parent == null) {
                            break;
                        }
                        tickDirtyParents.add(parent);
                        current = parent;
                    }
                } else {
                    tickRunningIds.remove(id);
                }
            } else {
                tickChildMap.computeIfAbsent(marker, k -> new ArrayList<>()).add(id);
                tickRunningIds.add(id);
                tickParentOf.put(id, marker);
                tickDirtyParents.add(marker);
            }
        }
    }

    private void applyNodeIndexDeltas(Map<Integer, List<Integer>> tickChildMap,
                                      Set<Integer> tickRunningIds,
                                      Map<Integer, Integer> tickParentOf,
                                      Set<Integer> tickDirtyParents) {
        if (!nodeIndexDeltas.isEmpty()) {
            foldNodeIndexDeltas(nodeIndexDeltas, generation.get(), tickChildMap, tickRunningIds, tickParentOf, tickDirtyParents);
        }
    }

    /**
     * Scaling limit 1: drops the incremental node index (a store switch - the new store's nodes
     * re-accumulate through the catch-up scan, whose {@link #accumulate} calls re-emit the
     * deltas). Replaces the structures wholesale instead of clearing them: the switch can run on
     * the store's writer thread while the EDT rebuild iterates its snapshot (see
     * {@link #childMap}). Deltas queued by the old store's in-flight scan carry the old
     * generation and are dropped by the next {@link #applyNodeIndexDeltas}.
     */
    private void resetNodeIndex() {
        childMap = new HashMap<>();
        runningNodeIds = new HashSet<>();
        parentOfNode = new HashMap<>();
        dirtySortParents = new HashSet<>();
        nodeIndexDeltas.clear();
    }

    /**
     * Rebuilds the flat row list from the store's node index (in-memory {@code getNode} reads only).
     * The root node renders as a row only when it holds visible records (R33): non-graph runs
     * keep their narration root row, while graph runs (V3-1: a recordless root, narration in the
     * "Pipeline setup"/"Pipeline finished" phase rows) show their node and phase rows directly at
     * the top level with no "Pipeline run" grouping row.
     */
    private void updateTreeModel(JIPipeProgressLog s) {
        List<JIPipeDesktopProgressTreeRowRenderer.Row> rows = new ArrayList<>();
        rowPositions.clear();
        rebuildBlocks.clear();
        rebuildBlockShift = 0;
        renderedSubtreeCountMemo.clear();
        // Scaling limit 1: the child map and the RUNNING set are maintained incrementally (the
        // deltas accumulate() emits per record). The former per-tick walk over every store node
        // (child map rebuild, per-node state touch, newest-RUNNING scan) is gone: a tick now
        // costs O(new records) plus O(running nodes) for the active-node pick. The tick works on
        // its snapshot of the volatile structures - a store switch that lands mid-tick swaps the
        // fields, the snapshot renders once more, the next tick picks the fresh ones up.
        Map<Integer, List<Integer>> childMap = this.childMap;
        Set<Integer> runningIds = this.runningNodeIds;
        Map<Integer, Integer> parentOf = this.parentOfNode;
        Set<Integer> dirtyParents = this.dirtySortParents;
        applyNodeIndexDeltas(childMap, runningIds, parentOf, dirtyParents);
        // R44: the active node is the newest RUNNING node that passes the level filters (its row
        // renders - R42 keeps RUNNING leaves); "newest" by the node's last record timestamp.
        // The candidates are the incremental RUNNING set (small), each re-checked against the
        // store: the read-only reopen's finish sweep fixes index states without records, so a
        // stale set entry must not win. The level filter reads the store node too (the debug
        // toggle can flip between ticks).
        boolean debugVisible = visibleCategories.contains(RecordCategory.DEBUG);
        int newestRunningId = 0;
        long newestRunningTs = Long.MIN_VALUE;
        for (Integer candidateId : runningIds) {
            JIPipeProgressNode node = s.getNode(candidateId);
            if (node == null || node.getState() != JIPipeProgressNodeState.RUNNING) {
                continue;
            }
            if (node.getLevel() == JIPipeLogLevel.DEBUG && !debugVisible) {
                continue;
            }
            NodeUiState candidateState = nodeStates.get(candidateId);
            long ts = candidateState != null ? candidateState.lastTs.get() : 0;
            if (ts >= newestRunningTs) {
                newestRunningTs = ts;
                newestRunningId = candidateId;
            }
        }
        // R49: siblings render in execution chronology - creation order reads as pipeline order
        // (all algorithm rows are created at pipeline setup), so the running branch would render
        // ABOVE chains that already executed. The sort key is the child's subtree-activity start
        // (memoized bottom-up, no per-child subtree flatten), never-started rows render last,
        // ties break by node id (deterministic; keeps creation order within a timestamp group).
        // Scaling limit 1: only the lists a delta touched are re-sorted - a list that gained no
        // child and holds no node whose subtree-activity start changed already IS in the order
        // the sort would produce (the comparator is total, the sort stable), so re-sorting every
        // list on every tick was pure O(N log N) overhead. The memo stays per-tick fresh; the
        // recursion stays confined to the dirty lists' subtrees.
        if (!dirtyParents.isEmpty()) {
            Map<Integer, Long> subtreeStartMemo = new HashMap<>();
            for (Integer parentId : dirtyParents) {
                List<Integer> children = childMap.get(parentId);
                if (children != null && children.size() > 1) {
                    children.sort(Comparator.comparingLong((Integer child) -> subtreeActivityStart(childMap, child, subtreeStartMemo))
                            .thenComparing(child -> child));
                }
            }
            dirtyParents.clear();
        }
        activeNodeId = newestRunningId;
        nodeState(s.getRootNodeId());
        int rootNodeId = s.getRootNodeId();
        JIPipeProgressNode rootNode = s.getNode(rootNodeId);
        // R50: the root's RUNNING -> terminal transition collapses the whole tree (one pass,
        // BEFORE the rows are built, so a single rebuild renders the collapsed tree). The flag
        // flip is the guard: a later rebuild sees runActive already false and does nothing.
        // Unconditional (not gated on the auto-show checkbox). Post-finish the log starts
        // compact; the user re-expands what they want.
        boolean previousRunActive = runActive;
        // R47: the gates exist only while the run root is RUNNING
        runActive = rootNode != null && rootNode.getState() == JIPipeProgressNodeState.RUNNING;
        if (previousRunActive && !runActive) {
            expandedNodeIds.clear();
            for (NodeUiState state : nodeStates.values()) {
                state.expanded = false;
                state.virtual = null;
            }
            revealedGateNodeIds.clear();
            openStacks.clear();
            // Disengage the detail follows (symmetric with the user's own detail engagement)
            detailAutoscroll = false;
            autoscrollNodeId = 0;
            scrollToDetailEndNodeId = 0;
            lastFollowedActiveNodeId = 0;
            lastScrolledActiveNodeId = 0;
            detailAutoscrollButton.setSelected(false);
        }
        // Follow-before-build: the auto-follow's chain expansion runs BEFORE the rows are
        // built, so a newly active node renders its expanded chain in THIS rebuild, instead of
        // the old order (build, then expand, then a second full rebuild from a refreshNow)
        // that rebuilt the whole row list twice per tick while a run iterates.
        // expandActiveNodeChain is idempotent (it only sets flags that are not already set).
        if (autoShowProgressCheckBox.isSelected() && activeNodeId > 0
                && activeNodeId != lastFollowedActiveNodeId) {
            lastFollowedActiveNodeId = activeNodeId;
            expandActiveNodeChain(s, activeNodeId);
        }
        NodeUiState rootState = nodeStates.get(rootNodeId);
        if (rootState != null && visibleRecordCount(rootState) > 0) {
            // Non-graph run: the root's own records render under the root row, as before (R26)
            appendNodeRow(s, childMap, s.getNode(rootNodeId), 0, null, rows, false);
        } else {
            // Graph run (or a root whose records are all hidden by the toggles): no grouping row;
            // the top-level children start at depth 0. A recordless root also has no detail area.
            walkChildren(s, childMap, rootNodeId, 0, null, rows);
        }
        // Fix round 1 (R46): the reset's range events make the list UI re-sync its selection
        // model, which would wipe the selection on EVERY rebuild - and the panel rebuilds on
        // every dirty tick of a live run. The selection is captured as rebuild-stable row keys
        // and restored after the reset (rows that no longer exist are dropped).
        List<String> selectionKeys = captureSelectionKeys();
        listModel.publish(rows, new ArrayList<>(rebuildBlocks));
        restoreSelection(selectionKeys);
        // The pinned progress zone (work item 1432): the active progress items of this tick,
        // gated by the display mode (read per tick, so all open panels converge)
        List<JIPipeDesktopProgressTreeRowRenderer.Row> pinnedRows = buildPinnedRows(s, runningIds, debugVisible, rootNodeId);
        pinnedListModel.publish(pinnedRows);
        updateCenterVisibility(!pinnedRows.isEmpty());
    }

    /**
     * R49: the subtree-activity start of a node - the timestamp its subtree first did any work:
     * the node's own first work-record timestamp (workFirstTs, which excludes the node's own
     * creation record - firstTs carries the creation time of nodes created before their work and
     * would degenerate the sort to creation order - and the DEBUG-level log records, whose
     * arrival is not work: a never-executed node keeps no stamp and sorts into the never-started
     * group, R52), else the earliest started descendant's, else
     * {@link Long#MAX_VALUE} for a subtree where nothing started yet (such rows render after all
     * started ones). Memoized bottom-up over the child map (each node computed once per rebuild),
     * so the sibling sort stays O(n log n) without per-child subtree flattens. The min over
     * children is order-insensitive, so the recursion tolerates sibling lists being sorted
     * concurrently.
     */
    private long subtreeActivityStart(Map<Integer, List<Integer>> childMap, int nodeId, Map<Integer, Long> memo) {
        Long cached = memo.get(nodeId);
        if (cached != null) {
            return cached;
        }
        NodeUiState state = nodeStates.get(nodeId);
        long own = state != null ? state.workFirstTs.get() : 0;
        long result;
        if (own > 0) {
            result = own;
        } else {
            long earliest = Long.MAX_VALUE;
            for (int child : childMap.getOrDefault(nodeId, List.of())) {
                earliest = Math.min(earliest, subtreeActivityStart(childMap, child, memo));
            }
            result = earliest;
        }
        memo.put(nodeId, result);
        return result;
    }

    /**
     * Emits one node row (with its detail rows when expanded) and recurses into its visible
     * children. All visibility/expandability/badge numbers are computed under the CURRENT filter
     * state (R27/R29) - the full-row-snapshot rebuild (R21) recomputes them on every dirty tick
     * and on toggle flips without any accounting changes.
     */
    private void appendNodeRow(JIPipeProgressLog s, Map<Integer, List<Integer>> childMap,
                               JIPipeProgressNode node, int depth, String inheritedChip,
                               List<JIPipeDesktopProgressTreeRowRenderer.Row> rows,
                               boolean revealedGateChild) {
        int id = node.getId();
        NodeUiState state = nodeStates.get(id);
        // R29: the +N badge is the hidden CHILD NODE count only (visible under the current
        // filters, never records); the triangle needs visible children or visible records
        int visibleDescendantNodes = countVisibleDescendantNodes(s, childMap, id);
        long visibleRecords = state != null ? visibleRecordCount(state) : 0;
        boolean expandable = visibleDescendantNodes > 0 || visibleRecords > 0;
        // R42: a finished node that is not expandable under the current filters renders nothing -
        // its row would be an empty stub (e.g. a Storage node whose only record is the hidden
        // debug "NOT storing" line). A RUNNING leaf always keeps its row (spinner, active step).
        // Exception (fix round 1): a REVEALED gate's grouped children render regardless of R42 -
        // the gate's badge counts all finished children of the running parent, so the reveal
        // must deliver exactly that count (no silent R42 skips inside a revealed gate). R42
        // still applies everywhere else (children of finished nodes, after the run).
        if (!revealedGateChild && !expandable && node.getState() != JIPipeProgressNodeState.RUNNING) {
            return;
        }
        String label = displayLabel(node);
        // The faint [uuid] suffix is derived from a node:// location URI (R23); other/absent
        // locations render no suffix
        String uuidSuffix = uuidSuffixOf(node);
        int debugChipCount = 0;
        long firstTs = 0;
        long lastTs = 0;
        if (state != null) {
            debugChipCount = visibleCategories.contains(RecordCategory.DEBUG)
                    ? 0
                    : (int) Math.min(Integer.MAX_VALUE, state.debugCount.get());
            firstTs = state.firstTs.get();
            lastTs = state.lastTs.get();
        }
        rows.add(new JIPipeDesktopProgressTreeRowRenderer.NodeRow(
                id,
                depth,
                inheritedChip,
                label,
                uuidSuffix,
                node.getState(),
                expandable,
                state != null && state.expanded,
                visibleDescendantNodes,
                debugChipCount,
                node.getMaxProgress() > 0 ? node.getProgress() : -1,
                node.getMaxProgress() > 0 ? node.getMaxProgress() : -1,
                // R38: phase rows render no bar (machinery progress lives on the run root)
                node.getKind() != JIPipeProgressNodeKind.PHASE,
                phaseText(node, firstTs, lastTs)));
        rowPositions.put(id, rows.size() - 1 + rebuildBlockShift);
        if (state != null && state.expanded) {
            if (state.virtual != null) {
                // R30 virtual mode: the node's own records all pass the current toggles - the
                // detail area becomes a contiguous virtual block (row ↔ own record line) whose
                // rows are served from the chunk cache; a late batch that brings records hidden
                // by the toggles demotes the node back to the paged mode
                if (ownHiddenRecordCount(state) > 0) {
                    state.virtual = null;
                    clearOpenStacks(id);
                    if (!state.loading) {
                        loadDetailPage(s, id, false);
                    }
                    appendDetailRows(rows, id, state, node);
                } else {
                    VirtualBlock block = buildVirtualBlock(id, rows.size(), state);
                    if (block != null) {
                        rebuildBlocks.add(block);
                        rebuildBlockShift += block.extent;
                    }
                }
            } else {
                appendDetailRows(rows, id, state, node);
            }
            walkChildren(s, childMap, id, depth + 1, inheritedChip, rows);
        }
    }

    private void walkChildren(JIPipeProgressLog s, Map<Integer, List<Integer>> childMap, int parentId, int depth,
                              String inheritedChip, List<JIPipeDesktopProgressTreeRowRenderer.Row> rows) {
        walkChildren(s, childMap, parentId, depth, inheritedChip, rows, null);
    }

    /**
     * The gate collector of one RUNNING parent (R47): the finished, non-phase children collapse
     * into ONE synthetic gate row rendered at the first grouped child's store position. The
     * collector persists through partition squashes (a partition's children are the parent's
     * children at the same depth).
     */
    private static final class GateCollector {
        final List<Integer> ids = new ArrayList<>();
        final int parentId;
        final int depth;
        final String inheritedChip;
        long firstTs = Long.MAX_VALUE;
        long lastTs = Long.MIN_VALUE;
        boolean emitted;

        GateCollector(int parentId, int depth, String inheritedChip) {
            this.parentId = parentId;
            this.depth = depth;
            this.inheritedChip = inheritedChip;
        }
    }

    private void walkChildren(JIPipeProgressLog s, Map<Integer, List<Integer>> childMap, int parentId, int depth,
                              String inheritedChip, List<JIPipeDesktopProgressTreeRowRenderer.Row> rows,
                              GateCollector inheritedGate) {
        List<Integer> children = childMap.get(parentId);
        if (children == null) {
            return;
        }
        JIPipeProgressNode parentNode = s.getNode(parentId);
        GateCollector gate = inheritedGate;
        if (gate == null && runActive && parentNode != null
                && parentNode.getState() == JIPipeProgressNodeState.RUNNING
                && parentNode.getKind() != JIPipeProgressNodeKind.PARTITION
                && parentId != s.getRootNodeId()) {
            // R47 (amended): only the finished children of RUNNING work nodes gate - finished
            // TOP items stay fully visible and explorable while something else runs. A
            // PARTITION is structural (squashed; its children ARE the top-level rows) and
            // never hosts a gate.
            gate = new GateCollector(parentId, depth, inheritedChip);
        }
        for (int id : children) {
            JIPipeProgressNode node = s.getNode(id);
            if (node == null) {
                continue;
            }
            if (node.getKind() == JIPipeProgressNodeKind.PARTITION) {
                // v2 decision: partitions squash into the dim chip of their descendants - no row,
                // same depth (the data model still records them; the UI spends no tree level)
                walkChildren(s, childMap, id, depth, partitionChipFor(id), rows, gate);
                continue;
            }
            if (node.getLevel() == JIPipeLogLevel.DEBUG && !visibleCategories.contains(RecordCategory.DEBUG)) {
                // R27: DEBUG-level nodes hide with their whole subtree while the debug toggle is
                // off (graph-run debug content: GC nodes and their records)
                continue;
            }
            if (gate != null && node.getState() != JIPipeProgressNodeState.RUNNING
                    && node.getKind() != JIPipeProgressNodeKind.PHASE) {
                // R47: the finished child joins the parent's gate (PHASE children always render;
                // RUNNING children render as the active work)
                NodeUiState childState = nodeStates.get(id);
                long firstTs = childState != null ? childState.firstTs.get() : 0;
                long lastTs = childState != null ? childState.lastTs.get() : 0;
                if (firstTs > 0) {
                    gate.firstTs = Math.min(gate.firstTs, firstTs);
                }
                gate.lastTs = Math.max(gate.lastTs, lastTs);
                gate.ids.add(id);
                continue;
            }
            flushGate(s, childMap, gate, rows);
            appendNodeRow(s, childMap, node, depth, inheritedChip, rows, false);
        }
        flushGate(s, childMap, gate, rows);
    }

    /**
     * Renders the pending gate row of a RUNNING parent (lazily: the gate renders at the first
     * grouped child's store position with the FULL group; revealed, the grouped children render
     * in place at their normal child depth, in store order).
     */
    private void flushGate(JIPipeProgressLog s, Map<Integer, List<Integer>> childMap, GateCollector gate,
                           List<JIPipeDesktopProgressTreeRowRenderer.Row> rows) {
        if (gate == null || gate.emitted || gate.ids.isEmpty()) {
            return;
        }
        gate.emitted = true;
        boolean revealed = revealedGateNodeIds.contains(gate.parentId);
        rows.add(new JIPipeDesktopProgressTreeRowRenderer.FinishedItemsGateRow(
                gate.parentId, gate.depth, gate.ids.size(), gate.firstTs, gate.lastTs, revealed));
        if (revealed) {
            for (int id : gate.ids) {
                JIPipeProgressNode node = s.getNode(id);
                if (node != null) {
                    // Revealed gate children bypass R42 (fix round 1): the reveal delivers
                    // exactly the gate badge's count
                    appendNodeRow(s, childMap, node, gate.depth, gate.inheritedChip, rows, true);
                }
            }
        }
    }

    /**
     * The phase tag of a node row: duration, {@code running Ns}, {@code failed}, or {@code cancelled}.
     * A finished row with records always shows its duration - also {@code 0.0s} when all records
     * share one millisecond (an empty tag reads as "no duration measured", which was the
     * inconsistency the user flagged on same-millisecond rows like the Storage rows, R37).
     */
    private static String phaseText(JIPipeProgressNode node, long firstTs, long lastTs) {
        return switch (node.getState()) {
            case FAILED -> "failed";
            case CANCELLED -> "cancelled";
            case RUNNING -> firstTs > 0 ? "running " + Math.max(1, (System.currentTimeMillis() - firstTs) / 1000) + "s" : "running";
            case OK -> firstTs > 0 ? formatDuration(Math.max(0, lastTs - firstTs)) : "";
        };
    }

    /**
     * Counts the descendant NODES of a node that are visible under the current filters (the R29
     * badge number). Squashed partition nodes contribute no row and are not counted, but their
     * children are; DEBUG-level nodes count as hidden - together with their whole subtree - while
     * the debug toggle is off (R27). Walks the child map built in this cycle.
     */
    private int countVisibleDescendantNodes(JIPipeProgressLog s, Map<Integer, List<Integer>> childMap, int nodeId) {
        // R47: this node's children gate iff this node is a RUNNING non-root work node while the
        // run is active (the same predicate walkChildren uses)
        JIPipeProgressNode parentNode = s.getNode(nodeId);
        boolean parentRunning = runActive && parentNode != null
                && parentNode.getState() == JIPipeProgressNodeState.RUNNING
                && parentNode.getKind() != JIPipeProgressNodeKind.PARTITION
                && nodeId != s.getRootNodeId();
        return countChildRows(s, childMap, nodeId, parentRunning);
    }

    /**
     * The rows contributed by the children of {@code parentId} under the current filters - the
     * +N badge aggregate of the parent's expansion. Squashed partitions flatten (their children
     * render at this level, the gate context continues through them), debug-hidden children
     * contribute nothing (R27), and a RUNNING parent's finished non-phase children collapse into
     * the parent's gate row (R47): the gate counts ONCE, regardless of its grouped count (the
     * grouped count lives on the gate's own badge).
     */
    private int countChildRows(JIPipeProgressLog s, Map<Integer, List<Integer>> childMap, int parentId,
                               boolean parentRunning) {
        boolean debugVisible = visibleCategories.contains(RecordCategory.DEBUG);
        int total = 0;
        int gated = 0;
        for (int child : childMap.getOrDefault(parentId, List.of())) {
            JIPipeProgressNode childNode = s.getNode(child);
            if (childNode == null) {
                continue;
            }
            if (childNode.getKind() == JIPipeProgressNodeKind.PARTITION) {
                // Squashed: not a row - its children render at this level, the gate continues
                total += countChildRows(s, childMap, child, parentRunning);
                continue;
            }
            if (childNode.getLevel() == JIPipeLogLevel.DEBUG && !debugVisible) {
                // Hidden with its whole subtree (R27)
                continue;
            }
            if (parentRunning && childNode.getState() != JIPipeProgressNodeState.RUNNING
                    && childNode.getKind() != JIPipeProgressNodeKind.PHASE) {
                // R47: joins the parent's gate row - aggregated as ONE below
                gated++;
                continue;
            }
            total += countRenderedSubtreeNodes(s, childMap, child);
        }
        return gated > 0 ? total + 1 : total;
    }

    /**
     * R29/R42: the number of rendered rows in the subtree rooted at {@code nodeId} - the value
     * the {@code +N} badge aggregates. The walk visits ALL descendants (the badge stays "how
     * many hidden descendant nodes are here", not a direct-children count); partition nodes are
     * squashed (not a row, their children are), and debug-hidden nodes hide their whole subtree
     * (R27). Per node, the R42 skip applies: a finished node with no visible records and no
     * rendering descendants renders no row and contributes nothing to its ancestors' counts
     * (its subtree contributes nothing through it - by the skip condition it has none). Gated
     * children (the R47 collapse) never reach this walk: countChildRows filters them out and
     * aggregates them into the gate's ONE row.
     */
    private int countRenderedSubtreeNodes(JIPipeProgressLog s, Map<Integer, List<Integer>> childMap, int nodeId) {
        // Memoized per rebuild (the value is a pure function of the store snapshot, the filters,
        // and the node states - all fixed within one rebuild): the badge walk re-enters the same
        // subtrees through every rendered ancestor, which made a plain rebuild O(N x depth)
        Integer memoized = renderedSubtreeCountMemo.get(nodeId);
        if (memoized != null) {
            return memoized;
        }
        JIPipeProgressNode node = s.getNode(nodeId);
        if (node == null) {
            return 0;
        }
        if (node.getLevel() == JIPipeLogLevel.DEBUG && !visibleCategories.contains(RecordCategory.DEBUG)) {
            // Hidden with its whole subtree (R27)
            return 0;
        }
        // The node's own children aggregate through countChildRows with the node's own gate
        // predicate (a RUNNING node hosts a gate, a finished one does not); a squashed partition
        // renders no row of its own (its children are the rows, the gate continues through it).
        // runActive is part of the gate predicate (the same predicate walkChildren uses), though
        // the caller only reaches this walk while a model rebuild ran with the current runActive.
        // Invariant: countChildRows filters gated children out BEFORE delegating here - this
        // method is never reached with a gated (finished, non-phase) child of a RUNNING parent.
        boolean selfRunning = node.getState() == JIPipeProgressNodeState.RUNNING;
        boolean hostsGate = runActive && selfRunning
                && node.getKind() != JIPipeProgressNodeKind.PARTITION
                && nodeId != s.getRootNodeId();
        int childTotal = countChildRows(s, childMap, nodeId, hostsGate);
        int result;
        if (node.getKind() == JIPipeProgressNodeKind.PARTITION) {
            result = childTotal;
        } else {
            NodeUiState state = nodeStates.get(nodeId);
            boolean selfRenders = selfRunning || (state != null && visibleRecordCount(state) > 0);
            if (!selfRenders && childTotal == 0) {
                // R42: a finished node with no visible records and no rendering descendants is
                // skipped by appendNodeRow - counting it would promise a +N that reveals nothing
                result = 0;
            } else {
                result = 1 + childTotal;
            }
        }
        renderedSubtreeCountMemo.put(nodeId, result);
        return result;
    }

    /**
     * The node's own record count under the current category filter (the R29 triangle check:
     * visible records &gt; 0 makes a records-only node expandable).
     */
    private long visibleRecordCount(NodeUiState state) {
        EnumSet<RecordCategory> visible = visibleCategories;
        long total = 0;
        if (visible.contains(RecordCategory.DEBUG)) {
            total += state.debugCount.get();
        }
        if (visible.contains(RecordCategory.INFO)) {
            total += state.infoCount.get();
        }
        if (visible.contains(RecordCategory.WARNING)) {
            total += state.warnCount.get();
        }
        if (visible.contains(RecordCategory.ERROR)) {
            total += state.errorCount.get();
        }
        return total;
    }

    private String partitionChipFor(int partitionNodeId) {
        return partitionChips.computeIfAbsent(partitionNodeId, k -> "P" + partitionChips.size());
    }

    /**
     * Appends the detail rows of an expanded node: its records (last page; run-level notification
     * records render where they fall), and the "show older" action.
     */
    private void appendDetailRows(List<JIPipeDesktopProgressTreeRowRenderer.Row> rows, int nodeId,
                                  NodeUiState state, JIPipeProgressNode node) {
        if (!state.loaded) {
            if (state.loading) {
                rows.add(new JIPipeDesktopProgressTreeRowRenderer.LoadingRow(nodeId));
            }
            return;
        }
        for (JIPipeProgressRecord record : state.detailPage) {
            boolean isLog = record instanceof JIPipeProgressRecord.Log;
            boolean isError = record instanceof JIPipeProgressRecord.Error;
            boolean isNotification = record instanceof JIPipeProgressRecord.Notification;
            if (!isLog && !isError && !isNotification) {
                // Progress (p), node (n), and node-finished (N) records render nothing
                continue;
            }
            boolean hasStack = isError && ((JIPipeProgressRecord.Error) record).st() != null
                    && !((JIPipeProgressRecord.Error) record).st().isBlank();
            boolean stackOpen = hasStack && openStacks.contains(errorKey(nodeId, (JIPipeProgressRecord.Error) record));
            rows.add(new JIPipeDesktopProgressTreeRowRenderer.DetailRow(nodeId, record, hasStack, stackOpen, -1));
            if (stackOpen) {
                for (String line : ((JIPipeProgressRecord.Error) record).st().split("\n")) {
                    rows.add(new JIPipeDesktopProgressTreeRowRenderer.StackRow(nodeId, line));
                }
            }
        }
        if (state.hasOlder) {
            rows.add(new JIPipeDesktopProgressTreeRowRenderer.MoreRow(nodeId,
                    Math.max(1, Math.min(DETAIL_PAGE_SIZE, state.pageFromLine - node.getFirstLine()))));
        }
    }

    /**
     * Schedules page re-reads for expanded nodes that received new records.
     */
    private void scheduleDetailReloads(JIPipeProgressLog s) {
        for (Integer nodeId : pendingNodeIds) {
            NodeUiState state = nodeStates.get(nodeId);
            // Remove per id (not clear()) - a batch concurrently adding ids must not lose them
            pendingNodeIds.remove(nodeId);
            if (state == null || !state.expanded || state.loading) {
                continue;
            }
            if (state.virtual != null) {
                // Virtual mode: the block extent follows the node's line range on the next
                // rebuild; only the paged mode re-reads pages
                continue;
            }
            loadDetailPage(s, nodeId, false);
        }
    }

    /**
     * Reads a page of a node's records from the store (off the EDT - checkpointed seek + bounded
     * parse) and applies it on the EDT.
     * <ul>
     * <li>Default (refresh/expand): the node's last page (up to {@value #DETAIL_PAGE_SIZE} records),
     * extended upwards by any older pages the user loaded before.</li>
     * <li>{@code older}: the page before the currently loaded history, prepended to it
     * ("Show N older records from run data…" - the shown records accumulate).</li>
     * </ul>
     *
     * @param nodeId the node
     * @param older  true to load the page before the currently shown history
     */
    private void loadDetailPage(JIPipeProgressLog s, int nodeId, boolean older) {
        NodeUiState state = nodeStates.get(nodeId);
        if (state == null || state.virtual != null) {
            // Virtual nodes render from the chunk cache, not from pages
            return;
        }
        state.loading = true;
        int gen = generation.get();
        boolean mergeOlder = older;
        int prevFrom = state.pageFromLine;
        int fromHint = older ? prevFrom - DETAIL_PAGE_SIZE : -1;
        backgroundExecutor.submit(() -> {
            try {
                if (gen != generation.get() || store != s) {
                    return;
                }
                JIPipeProgressNode node = s.getNode(nodeId);
                List<JIPipeProgressRecord> page = List.of();
                int from = 0;
                boolean hasOlder = false;
                if (node != null && node.getLastLine() > 0) {
                    int firstLine = node.getFirstLine();
                    int lastLine = node.getLastLine();
                    if (mergeOlder) {
                        // The window before the loaded history (exactly one page wide)
                        from = Math.max(firstLine, fromHint);
                        List<JIPipeProgressRecord> raw = s.readRecords(from, Math.max(1, prevFrom - from));
                        page = filterPage(raw, nodeId);
                        hasOlder = from > firstLine;
                    } else {
                        int tailStart = Math.max(firstLine, lastLine - DETAIL_PAGE_SIZE + 1);
                        // Keep the history pages the user already loaded
                        from = state.loaded ? Math.min(state.pageFromLine, tailStart) : tailStart;
                        List<JIPipeProgressRecord> raw = s.readRecords(from, Math.max(1, lastLine - from + 1));
                        page = filterPage(raw, nodeId);
                        hasOlder = from > firstLine;
                    }
                }
                List<JIPipeProgressRecord> finalPage = page;
                int finalFrom = from;
                boolean finalHasOlder = hasOlder;
                SwingUtilities.invokeLater(() -> applyDetailPage(gen, s, nodeId, finalPage, finalFrom, finalHasOlder, mergeOlder));
            } catch (Exception e) {
                log.error("Failed to read progress records of node {}", nodeId, e);
                SwingUtilities.invokeLater(() -> {
                    NodeUiState failed = nodeStates.get(nodeId);
                    if (failed != null) {
                        failed.loading = false;
                    }
                });
            }
        });
    }

    /**
     * Filters one read window down to the detail rows of a node: renderable records of the node
     * itself that pass the category filter (R22), plus run-level notification records ({@code w},
     * warning category) that fall into the window - they render inside the node whose range covers
     * them. Progress/node/node-finished records render nothing and are dropped here.
     */
    private List<JIPipeProgressRecord> filterPage(List<JIPipeProgressRecord> raw, int nodeId) {
        EnumSet<RecordCategory> visible = visibleCategories;
        List<JIPipeProgressRecord> filtered = new ArrayList<>();
        for (JIPipeProgressRecord record : raw) {
            RecordCategory category = categoryOf(record);
            if (category == null || !visible.contains(category)) {
                continue;
            }
            int id = recordNodeId(record);
            if (id != nodeId && !(record instanceof JIPipeProgressRecord.Notification)) {
                continue;
            }
            filtered.add(record);
        }
        return filtered;
    }

    private void applyDetailPage(int gen, JIPipeProgressLog s, int nodeId,
                                 List<JIPipeProgressRecord> page, int from, boolean hasOlder, boolean mergeOlder) {
        NodeUiState state = nodeStates.get(nodeId);
        if (state == null) {
            return;
        }
        state.loading = false;
        if (gen != generation.get() || store != s || !state.expanded) {
            return;
        }
        if (mergeOlder) {
            // Prepend the older records to the shown history
            List<JIPipeProgressRecord> merged = new ArrayList<>(page.size() + state.detailPage.size());
            merged.addAll(page);
            merged.addAll(state.detailPage);
            state.detailPage = merged;
            state.pageFromLine = from;
            state.hasOlder = hasOlder;
        } else {
            if (state.pageFromLine > 0 && state.pageFromLine < from) {
                // An older-page merge happened since this read was scheduled - it stays visible;
                // the next batch refresh re-reads from its (earlier) start
                return;
            }
            state.detailPage = page;
            state.pageFromLine = from;
            state.hasOlder = hasOlder;
        }
        state.loaded = true;
        refreshNow();
    }

    /**
     * Applies a category toggle (R22): updates the visible set, re-reads the detail pages of the
     * expanded nodes (the filter changes what they show), and refreshes the row list (the debug
     * chips depend on the visibility).
     *
     * @param category the category
     * @param visible  whether the category's records are shown
     */
    private void toggleCategory(RecordCategory category, boolean visible) {
        EnumSet<RecordCategory> next = EnumSet.copyOf(visibleCategories);
        if (visible) {
            next.add(category);
        } else {
            next.remove(category);
        }
        visibleCategories = next;
        JIPipeProgressLog s = store;
        if (s != null) {
            for (NodeUiState state : nodeStates.values()) {
                if (!state.expanded) {
                    continue;
                }
                // Mode re-evaluation (R30): a node whose own records are now (or no longer)
                // hidden by the toggles switches between the virtual and the paged detail mode
                if (state.virtual != null) {
                    if (ownHiddenRecordCount(state) > 0) {
                        // Demote to paged
                        state.virtual = null;
                        clearOpenStacks(state.nodeId);
                        state.loaded = false;
                        state.loading = false;
                        loadDetailPage(s, state.nodeId, false);
                    }
                } else if (!state.loading && state.loaded) {
                    if (ownHiddenRecordCount(state) == 0) {
                        // Promote to virtual; a previous chunk cache is still valid (it holds
                        // unfiltered records - the category filter applies per rendered row)
                        state.loaded = false;
                        state.pageFromLine = 0;
                        state.detailPage = List.of();
                        state.hasOlder = false;
                        clearOpenStacks(state.nodeId);
                        state.virtual = new VirtualDetailState();
                    } else {
                        // Stay paged: re-read so the new filter applies
                        loadDetailPage(s, state.nodeId, false);
                    }
                }
            }
        }
        refreshNow();
    }

    // -------------------------------------------------------------------------
    // Virtual detail mode (R30)
    // -------------------------------------------------------------------------

    /**
     * The node's own record count that the current category toggles hide (Log records per level
     * plus Error records - all ERROR-category). Notifications are not attributed to nodes and
     * are filtered per rendered row instead.
     */
    private long ownHiddenRecordCount(NodeUiState state) {
        EnumSet<RecordCategory> visible = visibleCategories;
        long hidden = 0;
        if (!visible.contains(RecordCategory.DEBUG)) {
            hidden += state.debugCount.get();
        }
        if (!visible.contains(RecordCategory.INFO)) {
            hidden += state.infoCount.get();
        }
        if (!visible.contains(RecordCategory.WARNING)) {
            hidden += state.warnCount.get();
        }
        if (!visible.contains(RecordCategory.ERROR)) {
            hidden += state.errorCount.get();
        }
        return hidden;
    }

    /**
     * The node's renderable record count: the sum of its per-category counters (the exact number
     * of own {@code l}/{@code e} records - the same source the R29 visibility checks use). This
     * is the virtual detail's slot count (R36).
     */
    private static int renderableRecordCount(NodeUiState state) {
        long total = state.debugCount.get() + state.infoCount.get()
                + state.warnCount.get() + state.errorCount.get();
        return (int) Math.min(Integer.MAX_VALUE, total);
    }

    /**
     * Builds the virtual block of an expanded unfiltered node: one row per renderable record
     * (detail slot; R36) plus its open stack anchors. Structural records (child {@code n}/{@code
     * N}, own {@code p}) and other nodes' records occupy no slots and never render. Returns
     * {@code null} when the node has nothing to show (an empty block is not added).
     */
    private VirtualBlock buildVirtualBlock(int nodeId, int rowsBefore, NodeUiState state) {
        if (renderableRecordCount(state) == 0 && state.virtual.stackAnchors.isEmpty()) {
            return null;
        }
        return new VirtualBlock(nodeId, rowsBefore, renderableRecordCount(state), state.virtual.stackAnchors);
    }

    /**
     * The current viewport's slot span within the block ({@code {minSlot, maxSlot}}), or
     * {@code null} when the block is not visible (or the layout cannot measure it yet). Stack
     * rows carry no slots and are skipped.
     */
    private long[] visibleSlotSpan(VirtualBlock block) {
        int first = list.getFirstVisibleIndex();
        int last = list.getLastVisibleIndex();
        if (first < 0 || last < 0 || block.startIndex + block.extent <= first || block.startIndex > last) {
            return null;
        }
        int j0 = Math.max(0, first - block.startIndex);
        int j1 = Math.min(block.extent - 1, last - block.startIndex);
        long slot0 = Long.MAX_VALUE;
        long slot1 = Long.MIN_VALUE;
        for (int j = j0; j <= j1; j++) {
            int slot = block.flatOfRow(j);
            if (slot >= 0) {
                slot0 = Math.min(slot0, slot);
                slot1 = Math.max(slot1, slot);
            }
        }
        return slot1 < slot0 ? null : new long[]{slot0, slot1};
    }

    /**
     * Prunes the node's chunk and boundary caches to the currently visible viewport's keep
     * window. Called on the EDT apply path: a queued read can land long after its scheduling
     * event (a fast fling across a huge block queues a read per traversed chunk), so the bound
     * is re-enforced when each read lands. A block that is currently not visible keeps nothing -
     * its chunks are re-read on the next viewport change.
     */
    private void pruneChunkCache(int nodeId, VirtualDetailState virtual) {
        VirtualBlock block = blockOfNode(nodeId);
        long[] span = block != null ? visibleSlotSpan(block) : null;
        if (span == null) {
            virtual.chunks.clear();
            virtual.boundaries.clear();
            return;
        }
        long keepLo = span[0] - (long) VIRTUAL_CACHED_CHUNKS * VIRTUAL_CHUNK_SLOTS;
        long keepHi = span[1] + (long) VIRTUAL_CACHED_CHUNKS * VIRTUAL_CHUNK_SLOTS;
        virtual.chunks.keySet().removeIf(base -> base + VIRTUAL_CHUNK_SLOTS - 1 < keepLo || base > keepHi);
        virtual.boundaries.keySet().removeIf(base -> base + VIRTUAL_CHUNK_SLOTS - 1 < keepLo || base > keepHi);
    }

    /**
     * Ensures the chunks around the viewport of every visible virtual block are loaded (R30/R36)
     * and prunes the caches outside the viewport window (≈13 chunks per expanded node - see the
     * {@code VIRTUAL_*} constants).
     */
    private void scheduleVirtualChunkLoads(JIPipeProgressLog s) {
        List<VirtualBlock> blocks = listModel.blocks();
        if (blocks.isEmpty()) {
            return;
        }
        int gen = generation.get();
        for (VirtualBlock block : blocks) {
            NodeUiState state = nodeStates.get(block.nodeId);
            VirtualDetailState virtual = state != null ? state.virtual : null;
            if (virtual == null) {
                continue;
            }
            long[] visibleSpan = visibleSlotSpan(block);
            if (visibleSpan == null) {
                continue;
            }
            JIPipeProgressNode node = s.getNode(block.nodeId);
            if (node == null || node.getFirstLine() <= 0) {
                continue;
            }
            long slot0 = visibleSpan[0];
            long slot1 = visibleSpan[1];
            long keepLo = slot0 - (long) VIRTUAL_CACHED_CHUNKS * VIRTUAL_CHUNK_SLOTS;
            long keepHi = slot1 + (long) VIRTUAL_CACHED_CHUNKS * VIRTUAL_CHUNK_SLOTS;
            long loadLo = Math.max(0, slot0 - (long) VIRTUAL_PREFETCH_CHUNKS * VIRTUAL_CHUNK_SLOTS);
            long loadHi = Math.min(block.slotCount - 1L, slot1 + (long) VIRTUAL_PREFETCH_CHUNKS * VIRTUAL_CHUNK_SLOTS);
            for (long base = loadLo - loadLo % VIRTUAL_CHUNK_SLOTS; base <= loadHi; base += VIRTUAL_CHUNK_SLOTS) {
                int key = (int) base;
                // A cached chunk may be STALE: its span was computed from the extent when it
                // loaded, and the last chunk's span grows with the tail (slotCount - base).
                // Serve-from-cache only when the chunk covers the slots the current extent
                // expects; a stale chunk re-loads like a missing one (its size is always the
                // complete span of an earlier extent, so the re-read converges).
                List<JIPipeProgressRecord> cached = virtual.chunks.get(key);
                int expected = (int) Math.min(VIRTUAL_CHUNK_SLOTS, block.slotCount - base);
                if ((cached == null || cached.size() < expected) && virtual.loadingChunks.add(key)) {
                    int span = (int) Math.min(VIRTUAL_CHUNK_SLOTS, block.slotCount - base);
                    // Chain the scan from the nearest cached slot-to-line boundary at or before
                    // the chunk; the implied slot 0 starts at the node's first record line
                    int chainSlot = 0;
                    int chainLine = node.getFirstLine();
                    for (Map.Entry<Integer, Integer> boundary : virtual.boundaries.entrySet()) {
                        if (boundary.getKey() <= key && boundary.getKey() > chainSlot) {
                            chainSlot = boundary.getKey();
                            chainLine = boundary.getValue();
                        }
                    }
                    submitChunkRead(s, gen, block.nodeId, key, span, chainSlot, chainLine);
                }
            }
            virtual.chunks.keySet().removeIf(base -> base + VIRTUAL_CHUNK_SLOTS - 1 < keepLo || base > keepHi);
            virtual.boundaries.keySet().removeIf(base -> base + VIRTUAL_CHUNK_SLOTS - 1 < keepLo || base > keepHi);
        }
    }

    /**
     * Queues ONE scheduler pass after a chunk apply (R37): the fresh chunk may have crossed
     * chunk boundaries whose discovery makes a successor chunk schedulable that the previous
     * pass could not fill (and in a finished run no tick-triggering event may follow). The
     * pass runs on the EDT after the apply settles; concurrent applies coalesce into one pass.
     */
    private void scheduleVirtualChunkLoadsAfterApply() {
        if (chunkApplyPassQueued) {
            return;
        }
        chunkApplyPassQueued = true;
        SwingUtilities.invokeLater(() -> {
            chunkApplyPassQueued = false;
            JIPipeProgressLog s = store;
            if (s != null) {
                scheduleVirtualChunkLoads(s);
            }
        });
    }

    /**
     * Whether the record is a renderable record of the node (own {@code l}/{@code e}; R36 slots).
     * Run-level notifications ({@code w}) are root-scoped and never belong to a node's slots -
     * post-V3-1 they land in the phase rows' ranges.
     */
    private static boolean isOwnRenderable(JIPipeProgressRecord record, int nodeId) {
        if (record instanceof JIPipeProgressRecord.Log logRecord) {
            return logRecord.id() == nodeId;
        }
        return record instanceof JIPipeProgressRecord.Error errorRecord && errorRecord.id() == nodeId;
    }

    /**
     * Forward slot scan (R36): reads the node's record lines from the chained boundary, counting
     * own renderable records until the chunk's slots are collected. Structural records and other
     * nodes' records are skipped, never cached, never rendered. Bounded by the node's record
     * range; every crossed chunk boundary is discovered so later loads chain closer.
     */
    private List<JIPipeProgressRecord> scanForwardChunks(JIPipeProgressLog s, JIPipeProgressNode node, int nodeId,
                                                         int slotBase, int span, int chainSlot, int chainLine,
                                                         Map<Integer, Integer> discovered) {
        List<JIPipeProgressRecord> slice = new ArrayList<>(span);
        int slot = chainSlot;
        int line = chainLine;
        int lastLine = node.getLastLine();
        while (slice.size() < span && line <= lastLine) {
            List<JIPipeProgressRecord> page = s.readRecords(line, 512);
            if (page.isEmpty()) {
                break;
            }
            for (int i = 0; i < page.size() && slice.size() < span; i++) {
                JIPipeProgressRecord record = page.get(i);
                if (!isOwnRenderable(record, nodeId)) {
                    continue;
                }
                if (slot % VIRTUAL_CHUNK_SLOTS == 0) {
                    discovered.put(slot, line + i);
                }
                if (slot >= slotBase) {
                    slice.add(record);
                }
                slot++;
            }
            line += page.size();
        }
        return slice.size() == span ? slice : null;
    }

    /**
     * Tail window scan (R36): reads the node's last line window with a growing margin, collects
     * own renderable records, and keeps the last {@code span} of the requested range. Used for
     * the newest slots, where a forward scan would have to traverse the whole node; a short
     * collect (the writer still lags the counters) is retried with a doubled margin, bounded by
     * the node's record range.
     * <p>
     * The window ends at the panel's own accumulated line (the counter-consistent prefix), not
     * at the drain-time node index: the index can be ahead of the counters, and anchoring at its
     * end would label not-yet-counted records with the top slots - producing a chunk that fills
     * exactly, passes the stale check, and keeps shifted content until viewport pruning (fix
     * round 1, finding 1).
     */
    private List<JIPipeProgressRecord> scanTailWindow(JIPipeProgressLog s, JIPipeProgressNode node, int nodeId,
                                                      int slotBase, int span, int extent,
                                                      Map<Integer, Integer> discovered) {
        int needed = extent - slotBase;
        if (needed <= 0) {
            // The extent moved past this chunk between schedule and read: nothing to fill
            return null;
        }
        int firstLine = node.getFirstLine();
        int countedLast = (int) Math.min(node.getLastLine(), lastKnownLine);
        if (countedLast < firstLine) {
            // No counted record of the node yet - retry on a later scheduling event
            return null;
        }
        int rangeLines = countedLast - firstLine + 1;
        int margin = Math.min(rangeLines, Math.max(1024, needed * 4));
        List<JIPipeProgressRecord> collected = new ArrayList<>();
        List<Integer> lines = new ArrayList<>();
        while (true) {
            int from = Math.max(firstLine, countedLast - margin + 1);
            collected.clear();
            lines.clear();
            List<JIPipeProgressRecord> window = s.readRecords(from, countedLast - from + 1);
            for (int i = 0; i < window.size(); i++) {
                JIPipeProgressRecord record = window.get(i);
                if (isOwnRenderable(record, nodeId)) {
                    collected.add(record);
                    lines.add(from + i);
                }
            }
            if (collected.size() >= needed || from <= firstLine) {
                break;
            }
            margin = Math.min(rangeLines, margin * 2);
        }
        if (collected.size() < needed) {
            return null;
        }
        int offset = collected.size() - needed;
        List<JIPipeProgressRecord> slice = new ArrayList<>(span);
        for (int j = 0; j < span; j++) {
            int index = offset + j;
            slice.add(collected.get(index));
            int slot = extent - collected.size() + index;
            if (slot % VIRTUAL_CHUNK_SLOTS == 0) {
                discovered.put(slot, lines.get(index));
            }
        }
        return slice;
    }

    /**
     * Loads one detail chunk off the EDT (R36 slot space) and applies it on the EDT in O(chunk).
     * The newest slots load from the node's last line window; everything else loads by a forward
     * scan chained from the nearest cached slot-to-line boundary. The chunk applies only when it
     * filled completely: a short fill means the buffered writer still lags the counters at the
     * live tail, and caching it would strand the remaining slots as permanent placeholders - it
     * stays uncached and retries on the next scheduling event (bounded by the event rate). The
     * keep-window bound is re-enforced when the read lands: a fling can have moved the viewport
     * far away while the read was in flight.
     */
    private void submitChunkRead(JIPipeProgressLog s, int gen, int nodeId, int slotBase, int span, int chainSlot, int chainLine) {
        backgroundExecutor.submit(() -> {
            List<JIPipeProgressRecord> slice = null;
            Map<Integer, Integer> discovered = new HashMap<>();
            try {
                if (gen != generation.get() || store != s) {
                    return;
                }
                JIPipeProgressNode node = s.getNode(nodeId);
                NodeUiState readState = nodeStates.get(nodeId);
                if (node != null && node.getFirstLine() > 0 && node.getLastLine() >= node.getFirstLine() && readState != null) {
                    int extent = renderableRecordCount(readState);
                    if (extent - slotBase <= VIRTUAL_TAIL_WINDOW_SLOTS) {
                        slice = scanTailWindow(s, node, nodeId, slotBase, span, extent, discovered);
                    } else {
                        slice = scanForwardChunks(s, node, nodeId, slotBase, span, chainSlot, chainLine, discovered);
                    }
                }
            } catch (Exception e) {
                log.error("Failed to read progress records of node {} at slot {}", nodeId, slotBase, e);
                slice = null;
            }
            List<JIPipeProgressRecord> read = slice;
            Map<Integer, Integer> foundBoundaries = discovered;
            SwingUtilities.invokeLater(() -> {
                NodeUiState state = nodeStates.get(nodeId);
                VirtualDetailState virtual = state != null ? state.virtual : null;
                if (virtual != null) {
                    // The in-flight marker is ALWAYS cleaned while the state exists (also when
                    // the apply is stale): a key left behind would make every future scheduler
                    // pass skip this chunk - placeholders forever (R37)
                    virtual.loadingChunks.remove(slotBase);
                    if (read != null && read.size() == span && gen == generation.get()) {
                        virtual.chunks.put(slotBase, read);
                        virtual.boundaries.putAll(foundBoundaries);
                        pruneChunkCache(nodeId, virtual);
                    }
                }
                list.repaint();
                scheduleVirtualChunkLoadsAfterApply();
            });
        });
    }

    /**
     * Resolves a block-local row to its content: a stack-trace line of an open anchor, the
     * detail record of its slot from the chunk cache, or a placeholder for an unloaded chunk.
     */
    private JIPipeDesktopProgressTreeRowRenderer.Row virtualRowOf(VirtualBlock block, int row) {
        NodeUiState state = nodeStates.get(block.nodeId);
        VirtualDetailState virtual = state != null ? state.virtual : null;
        if (virtual == null) {
            // The block is stale (the mode changed since this rebuild) - replaced on the next tick
            return new JIPipeDesktopProgressTreeRowRenderer.PlaceholderRow(block.nodeId);
        }
        // Open stack traces insert their lines after their error row (anchored by slot)
        int adjusted = row;
        for (int i = 0; i < block.anchors.size(); i++) {
            int anchorRow = block.anchorRows[i];
            if (adjusted <= anchorRow) {
                break;
            }
            if (adjusted <= anchorRow + block.anchorLengths[i]) {
                return new JIPipeDesktopProgressTreeRowRenderer.StackRow(block.nodeId,
                        block.anchors.get(i).lines()[adjusted - anchorRow - 1]);
            }
            adjusted -= block.anchorLengths[i];
        }
        int slot = adjusted;
        int chunkBase = slot - slot % VIRTUAL_CHUNK_SLOTS;
        List<JIPipeProgressRecord> chunk = virtual.chunks.get(chunkBase);
        if (chunk == null || slot - chunkBase >= chunk.size()) {
            // Unloaded chunk, or the file has not caught up with the counters yet
            return new JIPipeDesktopProgressTreeRowRenderer.PlaceholderRow(block.nodeId);
        }
        JIPipeProgressRecord record = chunk.get(slot - chunkBase);
        if (record instanceof JIPipeProgressRecord.Error errorRecord) {
            boolean hasStack = errorRecord.st() != null && !errorRecord.st().isBlank();
            boolean stackOpen = hasStack && openStacks.contains(errorKey(block.nodeId, errorRecord));
            return new JIPipeDesktopProgressTreeRowRenderer.DetailRow(block.nodeId, record, hasStack, stackOpen, slot);
        }
        // Own log record (the chunk holds only the node's own renderable records; virtual mode
        // implies all of them pass the toggles)
        return new JIPipeDesktopProgressTreeRowRenderer.DetailRow(block.nodeId, record, false, false, slot);
    }

    /**
     * Applies the pending scroll-to-detail-end request and, while the detail autoscroll is
     * engaged, keeps the followed node's detail tail visible as it grows.
     */
    private void followDetailTail() {
        if (scrollToDetailEndNodeId > 0) {
            int nodeId = scrollToDetailEndNodeId;
            NodeUiState state = nodeStates.get(nodeId);
            if (state == null || !state.expanded) {
                scrollToDetailEndNodeId = 0;
            } else if (state.virtual != null) {
                VirtualBlock block = blockOfNode(nodeId);
                if (block != null) {
                    scrollToDetailEndNodeId = 0;
                    ensureVisibleRow(block.startIndex + block.extent - 1);
                }
            } else if (state.loaded && !state.loading) {
                // Paged go-to-end: land on the LAST row of the detail block (the newest record -
                // the page's rows have replaced the old ones here). While a page load is in
                // flight the request stays pending; applyDetailPage's refresh re-issues it.
                scrollToDetailEndNodeId = 0;
                ensureVisibleRow(lastDetailRowIndex(nodeId));
            }
            // else: a paged page load is in flight - the request is consumed once its rows apply
        }
        if (!detailAutoscroll || autoscrollNodeId <= 0) {
            return;
        }
        NodeUiState state = nodeStates.get(autoscrollNodeId);
        if (state == null || !state.expanded || state.virtual == null) {
            detailAutoscroll = false;
            autoscrollNodeId = 0;
            detailAutoscrollButton.setSelected(false);
            return;
        }
        VirtualBlock block = blockOfNode(autoscrollNodeId);
        if (block != null && block.extent > 0) {
            ensureVisibleRow(block.startIndex + block.extent - 1);
        }
    }

    /**
     * The row index of the last row of a node's detail block: the rows between the node's row
     * and the next node row (its first visible child, or the next sibling - whichever follows).
     * Returns -1 when the node's row is not in the current model (an ancestor is collapsed).
     */
    private int lastDetailRowIndex(int nodeId) {
        Integer nodeIndex = rowPositions.get(nodeId);
        if (nodeIndex == null) {
            return -1;
        }
        int next = listModel.getSize();
        for (int other : rowPositions.values()) {
            if (other > nodeIndex && other < next) {
                next = other;
            }
        }
        return next - 1;
    }

    /**
     * Engages the detail tail follow for the node (the expansion and go-to-end paths): the next
     * ticks scroll to its detail end and keep it visible while records arrive.
     */
    private void engageDetailAutoscroll(int nodeId) {
        detailAutoscroll = true;
        autoscrollNodeId = nodeId;
        scrollToDetailEndNodeId = nodeId;
        detailAutoscrollButton.setSelected(true);
        refreshNow();
    }

    /**
     * The node whose detail the scroll controls act on: the block at the viewport's center, else
     * the most recently expanded node, else any expanded node.
     */
    private int currentDetailNodeId() {
        int center = (list.getFirstVisibleIndex() + list.getLastVisibleIndex()) / 2;
        if (center >= 0) {
            VirtualBlock block = listModel.blockAt(center);
            if (block != null) {
                return block.nodeId;
            }
        }
        NodeUiState state = nodeStates.get(lastExpandedNodeId);
        if (state != null && state.expanded) {
            return lastExpandedNodeId;
        }
        for (int id : expandedNodeIds) {
            return id;
        }
        return -1;
    }

    /**
     * The go-to-end action: virtual nodes jump to their detail tail (re-engaging the follow);
     * paged nodes drop any loaded older history and show the newest page.
     */
    private void goToNewestRecords() {
        int nodeId = currentDetailNodeId();
        if (nodeId <= 0) {
            return;
        }
        NodeUiState state = nodeStates.get(nodeId);
        JIPipeProgressLog s = store;
        if (state == null || !state.expanded || s == null) {
            return;
        }
        if (state.virtual != null) {
            engageDetailAutoscroll(nodeId);
        } else {
            state.pageFromLine = 0;
            if (!state.loading) {
                loadDetailPage(s, nodeId, false);
            }
            scrollToDetailEndNodeId = nodeId;
            refreshNow();
        }
    }

    private void updateDetailControls() {
        boolean anyExpanded = store != null && !expandedNodeIds.isEmpty();
        detailAutoscrollButton.setEnabled(anyExpanded);
        detailGoToEndButton.setEnabled(anyExpanded);
        // The disabled look is the theme's own treatment (the outline plus the flat disabled
        // text color, the same for every modern toggle): the per-component colors the panel
        // used to set here only fed the engraved disabled text of the Basic toggle UI with a
        // near-black background (owner report 2026-12-03: the unreadable Follow button)
        if (detailAutoscrollButton.isSelected() != detailAutoscroll) {
            detailAutoscrollButton.setSelected(detailAutoscroll);
        }
    }

    private VirtualBlock blockOfNode(int nodeId) {
        for (VirtualBlock block : listModel.blocks()) {
            if (block.nodeId == nodeId) {
                return block;
            }
        }
        return null;
    }

    private void ensureVisibleRow(int index) {
        if (index < 0 || index >= listModel.getSize()) {
            return;
        }
        scrollProgrammatic = true;
        try {
            list.ensureIndexIsVisible(index);
        } finally {
            scrollProgrammatic = false;
        }
    }

    /**
     * Navigates to a node from the pinned zone (work item 1432): expands the node's ancestor
     * chain (idempotent expand-only) and scrolls the node's row into view once the rebuild that
     * reflects the expansion ran. A no-op while no store is attached.
     *
     * @param nodeId the node to navigate to
     */
    private void navigateToNode(int nodeId) {
        JIPipeProgressLog s = store;
        if (s == null || nodeId <= 0) {
            return;
        }
        expandActiveNodeChain(s, nodeId);
        refreshNow();
        ensureVisibleRow(rowPositions.getOrDefault(nodeId, -1));
    }

    // -------------------------------------------------------------------------
    // Footer, filter buttons, spinners, auto-scroll
    // -------------------------------------------------------------------------

    /**
     * EDT: updates the warning/error toggle buttons' labels with the live record counts (the
     * glanceable volumes; counts are accumulated off the EDT). The debug/info buttons carry plain
     * labels per the literal R22 design.
     */
    private void updateCategoryButtons() {
        setCategoryCountText(warningToggleButton, "warning", categoryCounts[RecordCategory.WARNING.ordinal()].get());
        setCategoryCountText(errorToggleButton, "error", categoryCounts[RecordCategory.ERROR.ordinal()].get());
    }

    /**
     * Updates a level toggle's count label. The text only re-sets when it changed: the row
     * layout re-reads the preferred sizes on every validation (the wider label applies
     * without clipping), and the toolbar's re-solve (the wider row can force a group to
     * degrade) must not run on ticks that changed nothing.
     */
    private void setCategoryCountText(JToggleButton button, String label, long count) {
        String text = label + " (" + formatCount(count) + ")";
        if (text.equals(button.getText())) {
            return;
        }
        button.setText(text);
        headerToolBar.refresh();
    }

    private static String formatCount(long count) {
        return NumberFormat.getIntegerInstance().format(count);
    }

    private void updateFooter() {
        JIPipeProgressLog s = store;
        if (s == null) {
            footerStateLabel.setIcon(footerSpinner);
            footerSpinner.stop();
            footerStatusText = "Ready ...";
            footerRecordsText = "";
            footerFileText = null;
            footerFileTooltipText = null;
            recomposeFooterInfo();
            exportButton.setEnabled(false);
            return;
        }
        JIPipeProgressNode root = s.getNode(s.getRootNodeId());
        JIPipeProgressNodeState rootState = root != null ? root.getState() : JIPipeProgressNodeState.RUNNING;
        boolean running = rootState == JIPipeProgressNodeState.RUNNING;
        footerStateLabel.setText("");
        if (running) {
            footerStateLabel.setIcon(footerSpinner);
        } else {
            // Finished states show a resource icon (16px, the same icons the rest of the run UI uses) -
            // no UTF-8 glyphs, which rendered inconsistently across fonts
            switch (rootState) {
                case OK -> footerStateLabel.setIcon(JIPipe.RESOURCES.getIcon16(ICON_STATUS_OK));
                case FAILED -> footerStateLabel.setIcon(JIPipe.RESOURCES.getIcon16(ICON_STATUS_ERROR));
                case CANCELLED -> footerStateLabel.setIcon(JIPipe.RESOURCES.getIcon16(ICON_STATUS_CANCELLED));
                default -> footerStateLabel.setIcon(null);
            }
        }

        String status;
        // R41: while the run is running, the footer prefers the most recent node with determinate
        // progress over the newest node - during an iteration the newest node is the freshly
        // resolved slice/item row (no counters), which would hide the "5/200 (2%)" narration.
        // Fix round 1 (F6): the preference excludes root and phase nodes - root machinery
        // progress (R38) narrates the run level, not the step the run is in, so during a
        // counterless node the newest node's label chain is the better narration
        JIPipeProgressNode footerNode = null;
        if (running) {
            int progressNodeId = footerProgressNodeId;
            JIPipeProgressNode progressNode = progressNodeId > 0 ? s.getNode(progressNodeId) : null;
            if (progressNode != null && progressNodeId != s.getRootNodeId()
                    && progressNode.getKind() != JIPipeProgressNodeKind.PHASE
                    && progressNode.getMaxProgress() > 0) {
                footerNode = progressNode;
            } else {
                footerNode = latestNodeId > 0 ? s.getNode(latestNodeId) : null;
            }
        }
        if (running && footerNode != null) {
            String chain = labelPath(s, footerNode);
            String progress = progressText(footerNode);
            // No chain for a root-level progress record (V5-2): use the progress text alone
            // instead of a leading separator (would render as " - 3/7 (43%)")
            status = chain + (progress.isEmpty() ? "" : (chain.isEmpty() ? "" : " - ") + progress);
            if (status.isBlank()) {
                status = "Running ...";
            }
        } else {
            NodeUiState rootState2 = nodeStates.get(s.getRootNodeId());
            String duration = rootState2 != null && rootState2.firstTs.get() > 0 && rootState2.lastTs.get() > rootState2.firstTs.get()
                    ? " · required " + formatDuration(rootState2.lastTs.get() - rootState2.firstTs.get())
                    : "";
            status = switch (rootState) {
                case OK -> "Run finished" + duration;
                case FAILED -> "Run ended with errors" + duration;
                case CANCELLED -> "Run cancelled" + duration;
                default -> "Running ...";
            };
        }
        footerStatusText = status;

        if (lastKnownLine > 0) {
            String records = NumberFormat.getIntegerInstance().format(lastKnownLine) + " records";
            footerRecordsText = fileSize > 0 ? records + " · " + StringUtils.formatBytes(fileSize) : records;
        } else {
            footerRecordsText = "";
        }
        Path file = s.getFile();
        if (file != null) {
            footerFileText = "data file: " + abbreviatePath(file, 64);
            footerFileTooltipText = "data file: " + file;
        } else {
            footerFileText = null;
            footerFileTooltipText = null;
        }
        recomposeFooterInfo();
        exportButton.setEnabled(workbench != null && file != null);
    }

    /**
     * Joins the footer info segments into {@link #footerInfoLabel}. The status comes first (it
     * survives an ellipsis the longest), then the record count, then the data file - the
     * truncated reading order matches the importance order. The tooltip always carries the
     * full data file path, so an ellipsized path stays retrievable.
     */
    private void recomposeFooterInfo() {
        StringBuilder info = new StringBuilder(footerStatusText);
        appendFooterSegment(info, footerRecordsText);
        appendFooterSegment(info, footerFileText);
        footerInfoLabel.setText(info.toString());
        footerInfoLabel.setToolTipText(footerFileTooltipText);
    }

    private static void appendFooterSegment(StringBuilder builder, String segment) {
        if (segment != null && !segment.isEmpty()) {
            if (!builder.isEmpty()) {
                builder.append(" · ");
            }
            builder.append(segment);
        }
    }

    /**
     * A label that gives way: it paints its text ellipsized ("...") into the width the layout
     * assigned instead of overflowing into its neighbors (owner report 2026-12-04, work item
     * 1432: the footer's BorderLayout sides overlapped because every side takes its preferred
     * width). The preferred size still reports the full text, so a layout with room reserves
     * the natural width; only the painted result is truncated. The cut point is found with a
     * binary search over the prefix length, so a repaint costs a handful of width probes.
     */
    private static class EllipsizingLabel extends JLabel {

        EllipsizingLabel() {
            setHorizontalAlignment(SwingConstants.LEFT);
        }

        @Override
        protected void paintComponent(Graphics g) {
            String text = getText();
            if (text == null || text.isEmpty()) {
                return;
            }
            Insets insets = getInsets();
            FontMetrics metrics = getFontMetrics(getFont());
            int available = Math.max(0, getWidth() - insets.left - insets.right);
            String display = ellipsize(text, metrics, available);
            Graphics2D g2 = (Graphics2D) g.create();
            try {
                g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
                g2.setColor(getForeground());
                int x = insets.left;
                int y = insets.top + (getHeight() - insets.top - insets.bottom - metrics.getHeight()) / 2 + metrics.getAscent();
                g2.drawString(display, x, y);
            } finally {
                g2.dispose();
            }
        }

        /**
         * @return the longest prefix of the text (plus the ellipsis) that fits the width, or
         * the bare ellipsis when even it does not fit
         */
        private String ellipsize(String text, FontMetrics metrics, int maxWidth) {
            String ellipsis = "...";
            if (metrics.stringWidth(text) <= maxWidth) {
                return text;
            }
            if (metrics.stringWidth(ellipsis) > maxWidth) {
                return "";
            }
            int low = 0;
            int high = text.length();
            while (low < high - 1) {
                int mid = (low + high) / 2;
                if (metrics.stringWidth(text.substring(0, mid) + ellipsis) <= maxWidth) {
                    low = mid;
                } else {
                    high = mid;
                }
            }
            return text.substring(0, low) + ellipsis;
        }
    }

    /**
     * Stats the data file size in the background and updates the footer's {@code N records · size}.
     */
    private void scheduleFileSizeUpdate(JIPipeProgressLog s) {
        Path file = s.getFile();
        if (file == null) {
            return;
        }
        int gen = generation.get();
        backgroundExecutor.submit(() -> {
            try {
                long size = Files.size(file);
                SwingUtilities.invokeLater(() -> {
                    if (gen != generation.get()) {
                        return;
                    }
                    fileSize = size;
                    if (lastKnownLine > 0) {
                        footerRecordsText = NumberFormat.getIntegerInstance().format(lastKnownLine)
                                + " records · " + StringUtils.formatBytes(size);
                        recomposeFooterInfo();
                    }
                });
            } catch (IOException ignored) {
                // The file may not exist yet (nothing flushed) - keep the current footer
            }
        });
    }

    private void updateSpinners(JIPipeProgressLog s) {
        JIPipeProgressNode root = s.getNode(s.getRootNodeId());
        boolean running = root != null && root.getState() == JIPipeProgressNodeState.RUNNING;
        if (running) {
            rowSpinner.start();
            footerSpinner.start();
            pinnedSpinner.start();
        } else {
            rowSpinner.stop();
            footerSpinner.stop();
            pinnedSpinner.stop();
        }
    }

    /**
     * R44: keeps the active node visible. The chain expansion (mirroring toggleNode's expansion
     * semantics, including the detail tail follow for the RUNNING node itself) happens before the
     * row build (follow-before-build, see {@link #updateTreeModel}); this method only scrolls the
     * row into view, and only when the active node changed or its row appeared. Unrelated
     * collapsed subtrees are never touched, and nothing is ever collapsed. No-op when
     * "Auto show progress" is off. Restored by owner feedback 2026-12-03 (work item 1432):
     * the pinned progress zone shows the progress bars, but the log list itself must keep
     * following the active step.
     */
    private void followActiveNode() {
        if (!autoShowProgressCheckBox.isSelected() || activeNodeId <= 0) {
            return;
        }
        // The chain expansion ran before the build (follow-before-build). The scroll only
        // follows a NEWLY active node: re-scrolling on every tick would fight the user's own
        // scrolling (R44: a scrolled-out active row is the user's scroll, not a lost follow).
        // A changed node whose row does not exist yet retries on the next tick.
        if (activeNodeId == lastScrolledActiveNodeId) {
            return;
        }
        int target = rowPositions.getOrDefault(activeNodeId, -1);
        if (target >= 0) {
            lastScrolledActiveNodeId = activeNodeId;
            list.ensureIndexIsVisible(target);
        }
    }

    private void autoScroll() {
        if (!autoShowProgressCheckBox.isSelected() || latestNodeId <= 0) {
            return;
        }
        if (detailAutoscroll) {
            // The engaged detail tail follow owns the viewport while it runs (the two scrolls
            // would fight); it disengages on scroll-up, handing control back to this row follow
            return;
        }
        JIPipeProgressLog s = store;
        JIPipeProgressNode root = s != null ? s.getNode(s.getRootNodeId()) : null;
        if (root == null || root.getState() != JIPipeProgressNodeState.RUNNING) {
            return;
        }
        int index = rowPositions.getOrDefault(latestNodeId, -1);
        if (index < 0) {
            index = nearestVisibleAncestorRow(s, latestNodeId);
        }
        if (index >= 0) {
            list.ensureIndexIsVisible(index);
        }
    }

    /**
     * Finds the nearest visible ancestor row of a node (its own row may be hidden under a collapsed parent).
     */
    private int nearestVisibleAncestorRow(JIPipeProgressLog s, int nodeId) {
        JIPipeProgressNode node = s.getNode(nodeId);
        while (node != null && node.getId() != s.getRootNodeId()) {
            int index = rowPositions.getOrDefault(node.getId(), -1);
            if (index >= 0) {
                return index;
            }
            int parentId = node.getParentId();
            if (parentId <= 0) {
                break;
            }
            node = s.getNode(parentId);
        }
        return -1;
    }

    /**
     * R44: expands the node and every ancestor on its chain (the node itself, if running, with
     * the detail tail follow engaged - the same side effects a user's expansion has). Only sets
     * flags that are not already set; returns whether anything changed (a rebuild is needed).
     */
    private boolean expandActiveNodeChain(JIPipeProgressLog s, int nodeId) {
        boolean changed = false;
        JIPipeProgressNode node = s.getNode(nodeId);
        while (node != null && node.getId() != s.getRootNodeId()) {
            int id = node.getId();
            NodeUiState state = nodeStates.get(id);
            if (state != null && !state.expanded) {
                state.expanded = true;
                expandedNodeIds.add(id);
                // Not lastExpandedNodeId: the auto-expansion must not retarget the scroll
                // controls (currentDetailNodeId) away from the user's last manual expansion
                changed = true;
                if (node.getState() == JIPipeProgressNodeState.RUNNING && ownHiddenRecordCount(state) == 0
                        && state.virtual == null && id == nodeId) {
                    // The active node's detail opens at the tail with the follow engaged. The
                    // ancestors above it are expanded (so the active row stays visible) but do
                    // NOT retarget the detail follow - that must point at the active node
                    // itself, the deepest RUNNING node that is streaming records (R53).
                    state.virtual = new VirtualDetailState();
                    detailAutoscroll = true;
                    autoscrollNodeId = id;
                    scrollToDetailEndNodeId = id;
                    detailAutoscrollButton.setSelected(true);
                }
            }
            int parentId = node.getParentId();
            if (parentId <= 0) {
                break;
            }
            node = s.getNode(parentId);
        }
        return changed;
    }

    // -------------------------------------------------------------------------
    // Row interaction
    // -------------------------------------------------------------------------

    /**
     * R47: reveals or re-hides the "Finished items" gate of a RUNNING parent (double-click on
     * the gate row). The rebuild applies the reveal state.
     */
    private void toggleFinishedItemsGate(int parentNodeId) {
        if (!revealedGateNodeIds.remove(parentNodeId)) {
            revealedGateNodeIds.add(parentNodeId);
        }
        refreshNow();
    }

    private void toggleNode(int nodeId) {
        NodeUiState state = nodeState(nodeId);
        state.expanded = !state.expanded;
        if (state.expanded) {
            expandedNodeIds.add(nodeId);
            lastExpandedNodeId = nodeId;
        } else {
            expandedNodeIds.remove(nodeId);
            // Collapse frees the chunk cache (the virtual state is rebuilt on the next expansion)
            state.virtual = null;
            clearOpenStacks(nodeId);
            if (autoscrollNodeId == nodeId) {
                detailAutoscroll = false;
                autoscrollNodeId = 0;
                detailAutoscrollButton.setSelected(false);
            }
        }
        JIPipeProgressLog s = store;
        if (state.expanded && s != null) {
            if (ownHiddenRecordCount(state) == 0) {
                // R30 virtual mode: expansion opens at the tail with the follow engaged
                if (state.virtual == null) {
                    state.virtual = new VirtualDetailState();
                }
                engageDetailAutoscroll(nodeId);
            } else if (!state.loaded && !state.loading) {
                loadDetailPage(s, nodeId, false);
            }
        }
        refreshNow();
    }

    private void toggleStack(int nodeId, JIPipeProgressRecord.Error error, int slot) {
        String key = errorKey(nodeId, error);
        NodeUiState state = nodeStates.get(nodeId);
        if (!openStacks.remove(key)) {
            openStacks.add(key);
            if (state != null && state.virtual != null && slot >= 0 && error.st() != null) {
                // Virtual mode: the open stack inserts its lines after the error row - the block
                // snapshot carries the anchor (rebuilt by the refresh below)
                state.virtual.stackAnchors.add(new StackAnchor(slot, key, error.st().split("\n")));
            }
        } else if (state != null && state.virtual != null) {
            state.virtual.stackAnchors.removeIf(anchor -> anchor.key().equals(key));
        }
        refreshNow();
    }

    private void showOlderRecords(int nodeId) {
        JIPipeProgressLog s = store;
        NodeUiState state = nodeStates.get(nodeId);
        if (s != null && state != null && !state.loading) {
            loadDetailPage(s, nodeId, true);
        }
    }

    private static String errorKey(int nodeId, JIPipeProgressRecord.Error error) {
        // Records carry no sequence number - the stable identity of an error across page re-reads
        // is its node, timestamp, and class (identical errors at the same millisecond merge)
        return nodeId + "@" + error.ts() + "@" + error.c();
    }

    /**
     * Drops the node's open-stack flags when its detail state is rebuilt (collapse, paged↔virtual
     * mode switch): a stale flag would render an error row as "stack open" with no stack rows
     * behind it until it is clicked twice.
     */
    private void clearOpenStacks(int nodeId) {
        openStacks.removeIf(key -> key.startsWith(nodeId + "@"));
    }

    // -------------------------------------------------------------------------
    // Copy / Export
    // -------------------------------------------------------------------------

    private void copyToClipboard() {
        JIPipeProgressLog s = store;
        if (s == null) {
            return;
        }
        int gen = generation.get();
        backgroundExecutor.submit(() -> {
            try {
                // Bounded render from the store's tail (a full render of a huge log must not be
                // copied into the clipboard); the compat text render keeps its INFO-minLevel
                // behavior regardless of the category filter (R22)
                List<JIPipeProgressRecord> recent = s.readRecent(COPY_LINE_LIMIT);
                StringBuilder builder = new StringBuilder();
                s.renderRecords(recent, JIPipeLogLevel.INFO, line -> builder.append(line).append('\n'));
                String text = builder.toString();
                SwingUtilities.invokeLater(() -> {
                    if (gen == generation.get()) {
                        Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(text), null);
                    }
                });
            } catch (Exception e) {
                log.error("Failed to copy the progress log", e);
            }
        });
    }

    /**
     * R46: copies the selected rows in list order, or - with an empty selection - the whole
     * rendered log ({@link #copyToClipboard}). Shared by Ctrl+C on the list and the copy button.
     */
    private void copySelectionOrWholeLog() {
        if (list.getSelectedIndices().length > 0) {
            copySelectedRows();
        } else {
            copyToClipboard();
        }
    }

    /**
     * R46: copies the selected rows. The rows and their virtual-block slot context are captured
     * on the EDT (the model is an EDT-rebuilt snapshot; the captured rows are immutable); the
     * store reads (detail records, uncached virtual chunks) run on the background executor.
     * Bound by {@link #COPY_LINE_LIMIT} with a trailing truncation note.
     */
    private void copySelectedRows() {
        // EDT capture: row + (for virtual detail rows) the containing block and the detail slot
        record SelectedRow(JIPipeDesktopProgressTreeRowRenderer.Row row, VirtualBlock block, Integer slot) {
        }
        List<SelectedRow> selected = new ArrayList<>();
        for (int index : list.getSelectedIndices()) {
            VirtualBlock block = listModel.blockAt(index);
            Integer slot = null;
            if (block != null) {
                int flat = block.flatOfRow(index - block.startIndex);
                if (flat >= 0) {
                    slot = flat;
                }
            }
            selected.add(new SelectedRow(listModel.getElementAt(index), block, slot));
        }
        // Snapshots of the virtual caches (plain maps mutated on the EDT - copied for the
        // background read)
        Map<Integer, Map<Integer, List<JIPipeProgressRecord>>> chunkSnapshots = new HashMap<>();
        Map<Integer, Map<Integer, Integer>> boundarySnapshots = new HashMap<>();
        for (SelectedRow entry : selected) {
            if (entry.block() != null && !chunkSnapshots.containsKey(entry.block().nodeId)) {
                NodeUiState state = nodeStates.get(entry.block().nodeId);
                if (state != null && state.virtual != null) {
                    chunkSnapshots.put(entry.block().nodeId, Map.copyOf(state.virtual.chunks));
                    boundarySnapshots.put(entry.block().nodeId, Map.copyOf(state.virtual.boundaries));
                }
            }
        }
        int gen = generation.get();
        backgroundExecutor.submit(() -> {
            try {
                JIPipeProgressLog s = store;
                if (s == null) {
                    return;
                }
                StringBuilder builder = new StringBuilder();
                int lines = 0;
                boolean truncated = false;
                int i = 0;
                while (i < selected.size() && !truncated) {
                    SelectedRow entry = selected.get(i);
                    if (entry.row() instanceof JIPipeDesktopProgressTreeRowRenderer.PlaceholderRow
                            && entry.block() != null && entry.slot() != null) {
                        // A contiguous run of unloaded virtual rows is read in one scan
                        int j = i;
                        Integer lastSlot = entry.slot();
                        while (j + 1 < selected.size()
                                && selected.get(j + 1).row() instanceof JIPipeDesktopProgressTreeRowRenderer.PlaceholderRow
                                && selected.get(j + 1).block() == entry.block()
                                && selected.get(j + 1).slot() != null
                                && selected.get(j + 1).slot() == lastSlot + 1) {
                            j++;
                            lastSlot = selected.get(j).slot();
                        }
                        List<JIPipeProgressRecord> records = virtualSlotRecords(s, entry.block(),
                                chunkSnapshots.get(entry.block().nodeId),
                                boundarySnapshots.get(entry.block().nodeId),
                                entry.slot(), lastSlot);
                        if (records != null) {
                            for (JIPipeProgressRecord record : records) {
                                if (lines >= COPY_LINE_LIMIT) {
                                    truncated = true;
                                    break;
                                }
                                lines += appendRecordLines(s, record, builder, lines);
                            }
                        }
                        i = j + 1;
                        continue;
                    }
                    if (lines >= COPY_LINE_LIMIT) {
                        truncated = true;
                        break;
                    }
                    lines += appendRowCopyLines(s, entry.row(), builder, lines);
                    i++;
                }
                if (truncated) {
                    builder.append("... (truncated at ").append(COPY_LINE_LIMIT).append(" lines)\n");
                }
                String text = builder.toString();
                SwingUtilities.invokeLater(() -> {
                    if (gen == generation.get()) {
                        Toolkit.getDefaultToolkit().getSystemClipboard()
                                .setContents(new StringSelection(text), null);
                    }
                });
            } catch (Exception e) {
                log.error("Failed to copy the selected progress rows", e);
            }
        });
    }

    /**
     * Appends the copy lines of one row (R46); returns the number of lines appended. Node rows
     * carry their full snapshot information (label, chip, progress, state, duration, location);
     * detail rows render like the whole-log copy; stack lines carry the whole-log copy's two
     * space indent.
     */
    private int appendRowCopyLines(JIPipeProgressLog s, JIPipeDesktopProgressTreeRowRenderer.Row row,
                                   StringBuilder builder, int existingLines) {
        if (row instanceof JIPipeDesktopProgressTreeRowRenderer.NodeRow nodeRow) {
            String text = list.nodeCopyText(nodeRow);
            int lines = 1 + (text.length() - text.replace("\n", "").length());
            builder.append(text).append('\n');
            return lines;
        }
        if (row instanceof JIPipeDesktopProgressTreeRowRenderer.DetailRow detailRow) {
            return appendRecordLines(s, detailRow.record(), builder, existingLines);
        }
        if (row instanceof JIPipeDesktopProgressTreeRowRenderer.StackRow stackRow) {
            // The whole-log copy renders stack lines indented two spaces
            builder.append("  ").append(stackRow.line()).append('\n');
            return 1;
        }
        if (row instanceof JIPipeDesktopProgressTreeRowRenderer.FinishedItemsGateRow gateRow) {
            builder.append("Finished items (").append(gateRow.count()).append(")\n");
            return 1;
        }
        if (row instanceof JIPipeDesktopProgressTreeRowRenderer.MoreRow moreRow) {
            builder.append("Show ").append(moreRow.olderCount()).append(" older records from run data...\n");
            return 1;
        }
        if (row instanceof JIPipeDesktopProgressTreeRowRenderer.LoadingRow) {
            builder.append("Loading records...\n");
            return 1;
        }
        return 0;
    }

    /**
     * Appends the whole-log-format lines of one record (the same rendering
     * {@link #copyToClipboard} uses); returns the number of lines appended. The record renders
     * at its OWN level (fix round 1): the selection copy delivers what the user sees - a visible
     * DEBUG row must not vanish from the copy (the whole-log copy keeps its INFO-minLevel
     * behavior, R22).
     */
    private int appendRecordLines(JIPipeProgressLog s, JIPipeProgressRecord record,
                                  StringBuilder builder, int existingLines) {
        int[] before = {builder.length()};
        JIPipeLogLevel minLevel = record instanceof JIPipeProgressRecord.Log logRecord
                ? levelOfValue(logRecord.lv())
                : JIPipeLogLevel.INFO;
        s.renderRecords(List.of(record), minLevel, line -> builder.append(line).append('\n'));
        int appended = builder.length() - before[0];
        // The line count: the rendered text minus its trailing newline, split on newlines
        return Math.max(1, appended <= 1 ? 1 : (int) builder.substring(before[0]).chars().filter(c -> c == '\n').count());
    }

    /**
     * The log level of a wire {@code lv} value (unknown values fall down to the nearest known
     * level at or below).
     */
    private static JIPipeLogLevel levelOfValue(int value) {
        JIPipeLogLevel best = JIPipeLogLevel.DEBUG;
        for (JIPipeLogLevel level : JIPipeLogLevel.values()) {
            if (level.value() == value) {
                return level;
            }
            if (level.value() < value) {
                best = level;
            }
        }
        return best;
    }

    /**
     * Reads the records of a virtual detail's slot range (R46 copy): served from the chunk cache
     * snapshot where cached, else one synchronous forward scan chained from the nearest cached
     * boundary (the same scan the async chunk loader runs). Returns null when the scan comes up
     * short (the writer still lags) - the copy omits those rows.
     */
    private List<JIPipeProgressRecord> virtualSlotRecords(JIPipeProgressLog s, VirtualBlock block,
                                                          Map<Integer, List<JIPipeProgressRecord>> chunks,
                                                          Map<Integer, Integer> boundaries,
                                                          int slotLo, int slotHi) {
        int span = slotHi - slotLo + 1;
        // Serve the cached chunks first
        List<JIPipeProgressRecord> cached = new ArrayList<>(span);
        boolean allCached = true;
        for (int slot = slotLo; slot <= slotHi; slot++) {
            int base = slot - slot % VIRTUAL_CHUNK_SLOTS;
            List<JIPipeProgressRecord> chunk = chunks != null ? chunks.get(base) : null;
            if (chunk != null && slot - base < chunk.size()) {
                cached.add(chunk.get(slot - base));
            } else {
                allCached = false;
                break;
            }
        }
        if (allCached) {
            return cached;
        }
        // Synchronous scan for the uncached range
        JIPipeProgressNode node = s.getNode(block.nodeId);
        if (node == null) {
            return null;
        }
        int chainSlot = 0;
        int chainLine = node.getFirstLine();
        if (boundaries != null) {
            for (Map.Entry<Integer, Integer> boundary : boundaries.entrySet()) {
                if (boundary.getKey() <= slotLo && boundary.getKey() >= chainSlot) {
                    chainSlot = boundary.getKey();
                    chainLine = boundary.getValue();
                }
            }
        }
        return scanForwardChunks(s, node, block.nodeId, slotLo, span, chainSlot, chainLine, new HashMap<>());
    }

    private void exportDataFile() {
        JIPipeProgressLog s = store;
        if (s == null || s.getFile() == null || workbench == null) {
            return;
        }
        Path target = JIPipeDesktop.saveFile(this, workbench,
                JIPipeFileChooserApplicationSettings.LastDirectoryKey.Data,
                "Export progress data file", HTMLText.EMPTY, PathUtils.EXTENSION_FILTER_NDJSON);
        if (target != null) {
            try {
                Files.copy(s.getFile(), target, StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException e) {
                throw new RuntimeException(e);
            }
        }
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    private static int recordNodeId(JIPipeProgressRecord record) {
        if (record instanceof JIPipeProgressRecord.Node nodeRecord) {
            return nodeRecord.id();
        } else if (record instanceof JIPipeProgressRecord.NodeFinished finishRecord) {
            return finishRecord.id();
        } else if (record instanceof JIPipeProgressRecord.Log logRecord) {
            return logRecord.id();
        } else if (record instanceof JIPipeProgressRecord.Progress progressRecord) {
            return progressRecord.id();
        } else if (record instanceof JIPipeProgressRecord.Error errorRecord) {
            return errorRecord.id();
        }
        return 0;
    }

    private static long recordTs(JIPipeProgressRecord record) {
        if (record instanceof JIPipeProgressRecord.Node nodeRecord) {
            return nodeRecord.ts();
        } else if (record instanceof JIPipeProgressRecord.NodeFinished finishRecord) {
            return finishRecord.ts();
        } else if (record instanceof JIPipeProgressRecord.Log logRecord) {
            return logRecord.ts();
        } else if (record instanceof JIPipeProgressRecord.Progress progressRecord) {
            return progressRecord.ts();
        } else if (record instanceof JIPipeProgressRecord.Error errorRecord) {
            return errorRecord.ts();
        } else if (record instanceof JIPipeProgressRecord.Notification notificationRecord) {
            return notificationRecord.ts();
        } else if (record instanceof JIPipeProgressRecord.Status statusRecord) {
            return statusRecord.ts();
        } else if (record instanceof JIPipeProgressRecord.Head headRecord) {
            return headRecord.ts();
        }
        return 0;
    }

    /**
     * Joins the labels of all ancestors of the node up to the root with {@code ›} (the mockup's
     * footer breadcrumb).
     */
    private static String labelPath(JIPipeProgressLog store, JIPipeProgressNode node) {
        Deque<String> labels = new ArrayDeque<>();
        JIPipeProgressNode current = node;
        while (current != null && current.getId() != store.getRootNodeId()) {
            if (current.getLabel() != null && !current.getLabel().isBlank()) {
                labels.addFirst(current.getLabel());
            }
            int parentId = current.getParentId();
            if (parentId <= 0 || parentId == store.getRootNodeId()) {
                break;
            }
            current = store.getNode(parentId);
        }
        return String.join(" › ", labels);
    }

    /**
     * The {@code v/mx (pct%)} progress text, or "" for indeterminate progress.
     */
    private static String progressText(JIPipeProgressNode node) {
        if (node.getMaxProgress() <= 0) {
            return "";
        }
        // Truncated like the mockup ("5/200 (2%)" for 2.5%), never rounded
        int percent = Math.max(0, Math.min(100, (int) (100.0 * node.getProgress() / node.getMaxProgress())));
        return node.getProgress() + "/" + node.getMaxProgress() + " (" + percent + "%)";
    }

    private static String formatDuration(long millis) {
        Duration duration = Duration.ofMillis(millis);
        long seconds = duration.getSeconds();
        if (seconds < 60) {
            return String.format("%.1fs", millis / 1000.0);
        }
        return String.format("%d:%02d", seconds / 60, seconds % 60);
    }

    private static String abbreviatePath(Path path, int maxLength) {
        String text = path.toString();
        if (text.length() <= maxLength) {
            return text;
        }
        return text.substring(0, maxLength / 2 - 1) + "…" + text.substring(text.length() - maxLength / 2);
    }

    /**
     * Per-node UI state. Created lazily by batch listeners (writer thread), the catch-up task
     * (background), and the EDT refresh cycle; counters are atomic. Display state (expansion,
     * detail pages) is only written on the EDT. The per-category counters feed the R29
     * visibility checks (expandability, visible records) and the debug chip.
     */
    private static final class NodeUiState {
        final int nodeId;
        final AtomicLong firstTs = new AtomicLong();
        /**
         * R49: the first WORK-record timestamp of the node - every record except the node's own
         * creation ('n') record. NodeUiState.firstTs is set from the creation record too, so it
         * carries the node's creation time for nodes created before their work (pipeline-setup
         * created algorithms); the sibling sort needs the activity start, not the creation time.
         */
        final AtomicLong workFirstTs = new AtomicLong();
        final AtomicLong lastTs = new AtomicLong();
        final AtomicLong debugCount = new AtomicLong();
        final AtomicLong infoCount = new AtomicLong();
        final AtomicLong warnCount = new AtomicLong();
        final AtomicLong errorCount = new AtomicLong();
        volatile boolean expanded;
        volatile boolean loading;
        volatile boolean loaded;
        volatile boolean hasOlder;
        volatile int pageFromLine;
        volatile List<JIPipeProgressRecord> detailPage = List.of();
        /**
         * The virtual detail state (R30 unfiltered mode); {@code null} while the node is
         * collapsed or in the paged mode. Mutated on the EDT only.
         */
        volatile VirtualDetailState virtual;

        private NodeUiState(int nodeId) {
            this.nodeId = nodeId;
        }
    }

    /**
     * The virtual detail state of one expanded node (R30 unfiltered mode; created on expansion,
     * freed on collapse and on mode switches). The chunk cache is pruned to the viewport window
     * on every tick and on every chunk apply - the bound is about 13 chunks × 512 ≈ 6,700
     * records per node (see the {@code VIRTUAL_*} constants), independent of the node's record
     * count. Mutated on the EDT only.
     */
    private static final class VirtualDetailState {
        /** Loaded chunks keyed by their first detail slot. */
        final Map<Integer, List<JIPipeProgressRecord>> chunks = new HashMap<>();
        /**
         * Discovered slot-to-line boundaries keyed by chunk-base slots: the line that holds the
         * chunk's first record. Lets a chunk's forward scan chain from the nearest cached
         * boundary instead of rescanning from the node's first record.
         */
        final Map<Integer, Integer> boundaries = new HashMap<>();
        /** Chunk reads in flight (deduplication between viewport changes). */
        final Set<Integer> loadingChunks = new HashSet<>();
        /** Open stack traces, anchored at their error record's slot (drives the block mapping). */
        final List<StackAnchor> stackAnchors = new ArrayList<>();
    }

    /**
     * An opened stack trace of a virtual detail: its lines render as extra rows after the error
     * row; the anchor keeps them alive even when the error's chunk is pruned from the cache.
     */
    private record StackAnchor(int errorSlot, String key, String[] lines) {
    }

    /**
     * One virtual detail block in the row space (rebuilt per dirty tick with the rest of the row
     * snapshot, R21): the node's renderable records ({@code l}/{@code e}, R36) mapped flat and
     * contiguous as detail slots. Row {@code startIndex + j} resolves to a detail slot, or to a
     * line of an open stack trace (which inserts extra rows after its error row). Structural
     * records (child {@code n}/{@code N}, own {@code p}) and run-level notifications occupy no
     * slots and never render here. Chunk loads change row content, never indices: the extent is
     * stable while loading.
     */
    private final class VirtualBlock {
        final int nodeId;
        final int rowsBefore;
        final int slotCount;
        final List<StackAnchor> anchors;
        final int[] anchorSlots;
        final int[] anchorRows;
        final int[] anchorLengths;
        final int extent;
        int startIndex;

        VirtualBlock(int nodeId, int rowsBefore, int slotCount, List<StackAnchor> stackAnchors) {
            this.nodeId = nodeId;
            this.rowsBefore = rowsBefore;
            this.slotCount = slotCount;
            // Open stacks sorted by their error slot; each anchor's row is its error slot
            // shifted by the lengths of the anchors before it. Anchors outside the current slot
            // range (a stale remnant) cannot be mapped and are dropped.
            List<StackAnchor> sorted = new ArrayList<>(stackAnchors);
            sorted.removeIf(anchor -> anchor.errorSlot() < 0 || anchor.errorSlot() >= slotCount);
            sorted.sort(Comparator.comparingInt(StackAnchor::errorSlot));
            this.anchors = sorted;
            this.anchorSlots = new int[sorted.size()];
            this.anchorRows = new int[sorted.size()];
            this.anchorLengths = new int[sorted.size()];
            int shift = 0;
            for (int i = 0; i < sorted.size(); i++) {
                anchorSlots[i] = sorted.get(i).errorSlot();
                anchorLengths[i] = sorted.get(i).lines().length;
                // anchorRows are the anchor positions in UNSHIFTED slot space: the row walk
                // (flatOfRow / virtualRowOf) strips the PREVIOUS anchors' stack rows from the
                // block-local row before comparing, so comparing against a fully-shifted
                // position would misplace every anchor after the first (fix round 1, finding 2)
                anchorRows[i] = anchorSlots[i];
                shift += anchorLengths[i];
            }
            this.extent = slotCount + shift;
        }

        /**
         * De-adjusts a block-local row into a detail slot, or -1 when the row is a line of an
         * open stack trace.
         */
        int flatOfRow(int row) {
            int adjusted = row;
            for (int i = 0; i < anchorRows.length; i++) {
                if (adjusted <= anchorRows[i]) {
                    break;
                }
                if (adjusted <= anchorRows[i] + anchorLengths[i]) {
                    return -1;
                }
                adjusted -= anchorLengths[i];
            }
            return adjusted;
        }
    }

    /**
     * The flat row list's model: the materialized row snapshot (rebuilt per dirty tick, R21)
     * plus the virtual detail blocks (R30). A block occupies a contiguous index range; its rows
     * are computed on demand from the chunk cache - the {@link JList} asks only for the visible
     * indices, so a node with millions of records costs O(viewport) per paint while the
     * scrollbar is proportional to the real content (the virtual scrollbar).
     */
    private class ProgressListModel extends AbstractListModel<JIPipeDesktopProgressTreeRowRenderer.Row> {
        private List<JIPipeDesktopProgressTreeRowRenderer.Row> materialized = List.of();
        private List<VirtualBlock> blocks = List.of();
        private int size;

        /**
         * Replaces the whole row space (the R21 full-row rebuild). Block start indices are
         * assigned here: a block starts at its materialized row position plus the extents of all
         * earlier blocks.
         */
        void reset(List<JIPipeDesktopProgressTreeRowRenderer.Row> materialized, List<VirtualBlock> blocks) {
            int oldSize = size;
            int shifted = 0;
            for (VirtualBlock block : blocks) {
                block.startIndex = block.rowsBefore + shifted;
                shifted += block.extent;
            }
            this.materialized = materialized;
            this.blocks = blocks;
            this.size = materialized.size() + shifted;
            if (oldSize > 0) {
                fireIntervalRemoved(this, 0, oldSize - 1);
            }
            if (size > 0) {
                fireIntervalAdded(this, 0, size - 1);
            }
        }

        /**
         * Publishes a fresh rebuild of the whole row space with the MINIMAL list events the
         * snapshot allows. The R21 rebuild produces fresh row objects on every dirty tick; firing
         * a full remove+add for that (the old reset) made the list UI discard and re-measure its
         * whole layout on every progress batch of a live run. Instead, rows are matched by their
         * rebuild-stable keys ({@code selectionKey}) and display content:
         * <ul>
         * <li>Identical rows and blocks: nothing is fired.</li>
         * <li>Same keys and block layout, some row contents changed (a streaming node's counters,
         * phase text): the snapshot is swapped silently - paints read it fresh, row heights are
         * constant per row kind so the layout stays valid - and only the changed rows' bounds are
         * repainted.</li>
         * <li>Identity changes: one interval removal + interval addition over the divergent flat
         * tail. The divergence point also covers blocks anchored inside the key prefix whose
         * extent or anchors changed (their flat positions precede the first divergent row).</li>
         * </ul>
         * {@link #reset} remains for full model switches (store change, dispose).
         */
        void publish(List<JIPipeDesktopProgressTreeRowRenderer.Row> nextMaterialized, List<VirtualBlock> nextBlocks) {
            List<JIPipeDesktopProgressTreeRowRenderer.Row> oldRows = materialized;
            List<VirtualBlock> oldBlocks = blocks;
            int oldSize = oldRows.size();
            int newSize = nextMaterialized.size();
            int common = Math.min(oldSize, newSize);
            int prefix = 0;
            while (prefix < common
                    && selectionKey(oldRows.get(prefix)).equals(selectionKey(nextMaterialized.get(prefix)))) {
                prefix++;
            }
            // Blocks anchored inside the key prefix belong to prefix rows (a block's owner is the
            // materialized row rowsBefore - 1): their extent or anchors can change while every
            // row key matches, and their flat positions precede the first divergent row. The
            // boundary is the first such difference, or the key divergence, whichever is first.
            int boundary = prefix;
            boolean blockDiverged = false;
            int oi = 0;
            int ni = 0;
            while (oi < oldBlocks.size() && ni < nextBlocks.size()) {
                VirtualBlock oldBlock = oldBlocks.get(oi);
                VirtualBlock newBlock = nextBlocks.get(ni);
                if (oldBlock.rowsBefore != newBlock.rowsBefore) {
                    boundary = Math.min(boundary, Math.min(oldBlock.rowsBefore, newBlock.rowsBefore));
                    blockDiverged = true;
                    break;
                }
                if (oldBlock.nodeId != newBlock.nodeId || oldBlock.extent != newBlock.extent
                        || !anchorsEquivalent(oldBlock, newBlock)) {
                    boundary = Math.min(boundary, oldBlock.rowsBefore);
                    blockDiverged = true;
                    break;
                }
                oi++;
                ni++;
            }
            // A block list longer than the other: a block was added or removed (inside the key
            // prefix that is a structural change; beyond it the flag changes nothing)
            if (!blockDiverged && (oi < oldBlocks.size() || ni < nextBlocks.size())) {
                VirtualBlock firstLeft = oi < oldBlocks.size() ? oldBlocks.get(oi) : nextBlocks.get(ni);
                boundary = Math.min(boundary, firstLeft.rowsBefore);
                blockDiverged = true;
            }
            boolean allKeysMatch = prefix == oldSize && prefix == newSize;
            if (allKeysMatch && !blockDiverged) {
                // Every row key matches and no block diverged: content-only territory
                List<Integer> changed = changedRowIndices(oldRows, nextMaterialized);
                this.materialized = nextMaterialized;
                assignStartIndices(nextBlocks);
                this.blocks = nextBlocks;
                if (changed.isEmpty()) {
                    return;
                }
                repaintRows(changed);
                return;
            }
            // Structural: swap, then remove+add the divergent flat tail. All blocks with
            // rowsBefore < boundary match pairwise (the boundary walk stopped at the first
            // difference), so the flat span start is identical on both sides.
            int spanStart = boundary;
            for (VirtualBlock block : oldBlocks) {
                if (block.rowsBefore >= boundary) {
                    break;
                }
                spanStart += block.extent;
            }
            this.materialized = nextMaterialized;
            this.blocks = nextBlocks;
            int shifted = 0;
            for (VirtualBlock block : nextBlocks) {
                block.startIndex = block.rowsBefore + shifted;
                shifted += block.extent;
            }
            size = nextMaterialized.size() + shifted;
            int oldFlatSize = oldSize;
            for (VirtualBlock block : oldBlocks) {
                oldFlatSize += block.extent;
            }
            if (oldFlatSize > spanStart) {
                fireIntervalRemoved(this, spanStart, oldFlatSize - 1);
            }
            if (size > spanStart) {
                fireIntervalAdded(this, spanStart, size - 1);
            }
        }

        private void assignStartIndices(List<VirtualBlock> blockList) {
            int shifted = 0;
            for (VirtualBlock block : blockList) {
                block.startIndex = block.rowsBefore + shifted;
                shifted += block.extent;
            }
        }

        /**
         * The materialized indices whose row content differs between the previous and the fresh
         * snapshot (the silent-swap tier's repaint targets). Keys already match positionally at
         * this point, so a difference is always a pure value change.
         */
        private List<Integer> changedRowIndices(List<JIPipeDesktopProgressTreeRowRenderer.Row> oldRows,
                                                List<JIPipeDesktopProgressTreeRowRenderer.Row> nextRows) {
            List<Integer> changed = new ArrayList<>();
            for (int i = 0; i < nextRows.size(); i++) {
                if (!rowsDisplayEqual(oldRows.get(i), nextRows.get(i))) {
                    changed.add(i);
                }
            }
            return changed;
        }

        private static boolean anchorsEquivalent(VirtualBlock a, VirtualBlock b) {
            if (a.anchors.size() != b.anchors.size()) {
                return false;
            }
            for (int i = 0; i < a.anchors.size(); i++) {
                StackAnchor x = a.anchors.get(i);
                StackAnchor y = b.anchors.get(i);
                // The lines content is owned by the error record the key names: the same key
                // renders the same lines, so the slot and key identify the anchor
                if (x.errorSlot() != y.errorSlot() || !x.key().equals(y.key())) {
                    return false;
                }
            }
            return true;
        }

        List<VirtualBlock> blocks() {
            return blocks;
        }

        VirtualBlock blockAt(int index) {
            int lo = 0;
            int hi = blocks.size() - 1;
            int found = -1;
            while (lo <= hi) {
                int mid = (lo + hi) >>> 1;
                if (blocks.get(mid).startIndex <= index) {
                    found = mid;
                    lo = mid + 1;
                } else {
                    hi = mid - 1;
                }
            }
            if (found < 0) {
                return null;
            }
            VirtualBlock block = blocks.get(found);
            return index < block.startIndex + block.extent ? block : null;
        }

        @Override
        public int getSize() {
            return size;
        }

        @Override
        public JIPipeDesktopProgressTreeRowRenderer.Row getElementAt(int index) {
            if (index < 0 || index >= size) {
                return new JIPipeDesktopProgressTreeRowRenderer.PlaceholderRow(-1);
            }
            VirtualBlock block = blockAt(index);
            if (block == null) {
                // A materialized row: the flat index includes the extents of the virtual blocks
                // emitted before it - subtract them (blocks are few; the walk is trivial)
                int shift = 0;
                for (VirtualBlock earlier : blocks) {
                    if (earlier.startIndex >= index) {
                        break;
                    }
                    shift += earlier.extent;
                }
                int materializedIndex = index - shift;
                // Clamped defensively: the Swing UI may query indices from a stale layout state
                // while the model is being reset
                return materializedIndex >= 0 && materializedIndex < materialized.size()
                        ? materialized.get(materializedIndex)
                        : new JIPipeDesktopProgressTreeRowRenderer.PlaceholderRow(-1);
            }
            return virtualRowOf(block, index - block.startIndex);
        }
    }

    /**
     * The pinned progress zone's model (work item 1432): at most {@link #PINNED_MAX_ROWS} item
     * rows plus the overflow row, so the minimal correct diff is a whole-strip compare - rows
     * with the same node ids (or the same overflow count) swap silently with a repaint;
     * everything else fires one interval-removed + interval-added over the strip. No key
     * machinery: the strip never grows beyond the cap.
     */
    private class PinnedListModel extends AbstractListModel<JIPipeDesktopProgressTreeRowRenderer.Row> {
        private List<JIPipeDesktopProgressTreeRowRenderer.Row> rows = List.of();

        void publish(List<JIPipeDesktopProgressTreeRowRenderer.Row> nextRows) {
            boolean sameLayout = rows.size() == nextRows.size();
            if (sameLayout) {
                for (int i = 0; i < nextRows.size(); i++) {
                    JIPipeDesktopProgressTreeRowRenderer.Row next = nextRows.get(i);
                    if (next instanceof JIPipeDesktopProgressTreeRowRenderer.NodeRow nextNodeRow) {
                        if (!(rows.get(i) instanceof JIPipeDesktopProgressTreeRowRenderer.NodeRow oldNodeRow)
                                || oldNodeRow.getNodeId() != nextNodeRow.getNodeId()) {
                            sameLayout = false;
                            break;
                        }
                    } else if (next instanceof JIPipeDesktopProgressTreeRowRenderer.PinnedOverflowRow nextOverflow) {
                        if (!(rows.get(i) instanceof JIPipeDesktopProgressTreeRowRenderer.PinnedOverflowRow oldOverflow)
                                || oldOverflow.hiddenCount() != nextOverflow.hiddenCount()) {
                            sameLayout = false;
                            break;
                        }
                    } else {
                        sameLayout = false;
                        break;
                    }
                }
            }
            rows = List.copyOf(nextRows);
            if (sameLayout) {
                if (!nextRows.isEmpty()) {
                    pinnedList.repaint();
                }
            } else {
                int oldSize = getSize();
                if (oldSize > 0) {
                    fireIntervalRemoved(this, 0, oldSize - 1);
                }
                if (!rows.isEmpty()) {
                    fireIntervalAdded(this, 0, rows.size() - 1);
                }
            }
            pinnedList.setVisibleRowCount(rows.size());
            pinnedStripPanel.revalidate();
        }

        void reset() {
            List<JIPipeDesktopProgressTreeRowRenderer.Row> oldRows = rows;
            rows = List.of();
            if (!oldRows.isEmpty()) {
                fireIntervalRemoved(this, 0, oldRows.size() - 1);
            }
            pinnedList.setVisibleRowCount(0);
            pinnedStripPanel.setVisible(false);
            pinnedStripPanel.revalidate();
        }

        @Override
        public int getSize() {
            return rows.size();
        }

        @Override
        public JIPipeDesktopProgressTreeRowRenderer.Row getElementAt(int index) {
            return index >= 0 && index < rows.size() ? rows.get(index)
                    : new JIPipeDesktopProgressTreeRowRenderer.PlaceholderRow(-1);
        }
    }

    /**
     * The row list: hand cursor over interactive rows, selection, and click routing (expander
     * toggles, stack trace toggles, paging, and the level-filter shortcut). Row tooltips were
     * removed (R46): the information need is served by row selection + copy.
     */
    private class ProgressTreeList extends JList<JIPipeDesktopProgressTreeRowRenderer.Row> {

        private ProgressTreeList() {
            super(listModel);
            MouseAdapter mouseAdapter = new MouseAdapter() {
                private Point pressPoint;

                @Override
                public void mousePressed(MouseEvent e) {
                    pressPoint = e.getPoint();
                }

                @Override
                public void mouseClicked(MouseEvent e) {
                    // R46: ctrl/shift-click and drag extend the selection without toggling - the
                    // toggle is a plain single click's action only (a gate's reveal is a
                    // double-click's action, R47)
                    boolean selectionModifiers = e.isControlDown() || e.isShiftDown();
                    boolean drag = pressPoint != null
                            && pressPoint.distance(e.getPoint()) > 4;
                    if (!selectionModifiers && !drag) {
                        handleClick(rowAtPoint(e), e.getClickCount());
                    }
                }

                @Override
                public void mouseMoved(MouseEvent e) {
                    JIPipeDesktopProgressTreeRowRenderer.Row row = rowAtPoint(e);
                    boolean interactive = row instanceof JIPipeDesktopProgressTreeRowRenderer.NodeRow nodeRow && nodeRow.isExpandable()
                            || row instanceof JIPipeDesktopProgressTreeRowRenderer.DetailRow detailRow && detailRow.hasStack()
                            || row instanceof JIPipeDesktopProgressTreeRowRenderer.StackRow
                            || row instanceof JIPipeDesktopProgressTreeRowRenderer.MoreRow;
                    setCursor(Cursor.getPredefinedCursor(interactive ? Cursor.HAND_CURSOR : Cursor.DEFAULT_CURSOR));
                }
            };
            addMouseListener(mouseAdapter);
            addMouseMotionListener(mouseAdapter);
            // R46: the list is selectable; Ctrl+C copies the selection (or the whole log when
            // nothing is selected)
            setFocusable(true);
            setSelectionMode(ListSelectionModel.MULTIPLE_INTERVAL_SELECTION);
            getInputMap(WHEN_FOCUSED).put(KeyStroke.getKeyStroke("control C"), "copy-rows");
            getActionMap().put("copy-rows", new AbstractAction() {
                @Override
                public void actionPerformed(java.awt.event.ActionEvent e) {
                    copySelectionOrWholeLog();
                }
            });
            JMenuItem copySelectedItem = new JMenuItem("Copy selected rows");
            copySelectedItem.addActionListener(e -> copySelectedRows());
            JMenuItem copyWholeItem = new JMenuItem("Copy whole log");
            copyWholeItem.addActionListener(e -> copyToClipboard());
            JPopupMenu copyMenu = new JPopupMenu();
            copyMenu.add(copySelectedItem);
            copyMenu.add(copyWholeItem);
            copyMenu.addPopupMenuListener(new javax.swing.event.PopupMenuListener() {
                @Override
                public void popupMenuWillBecomeVisible(javax.swing.event.PopupMenuEvent e) {
                    copySelectedItem.setEnabled(list.getSelectedIndices().length > 0);
                }

                @Override
                public void popupMenuWillBecomeInvisible(javax.swing.event.PopupMenuEvent e) {
                }

                @Override
                public void popupMenuCanceled(javax.swing.event.PopupMenuEvent e) {
                }
            });
            setComponentPopupMenu(copyMenu);
        }

        private JIPipeDesktopProgressTreeRowRenderer.Row rowAtPoint(MouseEvent e) {
            return rowAtPoint(e.getPoint());
        }

        private JIPipeDesktopProgressTreeRowRenderer.Row rowAtPoint(Point point) {
            int index = locationToIndex(point);
            if (index < 0 || index >= listModel.getSize()) {
                return null;
            }
            Rectangle bounds = getCellBounds(index, index);
            if (bounds == null || !bounds.contains(point)) {
                return null;
            }
            return listModel.getElementAt(index);
        }

        private void handleClick(JIPipeDesktopProgressTreeRowRenderer.Row row, int clickCount) {
            if (row instanceof JIPipeDesktopProgressTreeRowRenderer.FinishedItemsGateRow gateRow) {
                // R47: the gate's reveal is double-click-only; a single click only selects
                if (clickCount >= 2) {
                    toggleFinishedItemsGate(gateRow.parentNodeId());
                }
            } else if (row instanceof JIPipeDesktopProgressTreeRowRenderer.NodeRow nodeRow) {
                if (nodeRow.isExpandable()) {
                    toggleNode(nodeRow.getNodeId());
                }
            } else if (row instanceof JIPipeDesktopProgressTreeRowRenderer.DetailRow detailRow) {
                if (detailRow.hasStack() && detailRow.record() instanceof JIPipeProgressRecord.Error error) {
                    toggleStack(detailRow.nodeId(), error, detailRow.slot());
                }
            } else if (row instanceof JIPipeDesktopProgressTreeRowRenderer.StackRow stackRow) {
                // Clicking anywhere in an opened stack block closes it
                NodeUiState state = nodeStates.get(stackRow.nodeId());
                if (state != null && state.virtual != null) {
                    // Virtual mode: find the open anchor that carries this line
                    StackAnchor matched = null;
                    for (StackAnchor anchor : state.virtual.stackAnchors) {
                        if (Arrays.asList(anchor.lines()).contains(stackRow.line())) {
                            matched = anchor;
                            break;
                        }
                    }
                    if (matched != null) {
                        openStacks.remove(matched.key());
                        state.virtual.stackAnchors.remove(matched);
                    }
                } else if (state != null) {
                    for (JIPipeProgressRecord record : state.detailPage) {
                        if (record instanceof JIPipeProgressRecord.Error error
                                && error.st() != null && error.st().contains(stackRow.line())) {
                            openStacks.remove(errorKey(stackRow.nodeId(), error));
                            break;
                        }
                    }
                }
                refreshNow();
            } else if (row instanceof JIPipeDesktopProgressTreeRowRenderer.MoreRow moreRow) {
                showOlderRecords(moreRow.nodeId());
            }
        }

        /**
         * The rows fill the viewport width (no horizontal scrolling: long detail messages clip,
         * the selection copy carries the full text). This also keeps the Swing list's layout
         * state O(1): without a fixed cell width, the UI walks EVERY model index to find the
         * widest row - catastrophic with virtual detail extents of millions of rows.
         */
        @Override
        public boolean getScrollableTracksViewportWidth() {
            return true;
        }

        @Override
        public void doLayout() {
            super.doLayout();
            Integer current = getFixedCellWidth();
            if (getWidth() > 0 && (current == null || current != getWidth())) {
                setFixedCellWidth(getWidth());
            }
        }

        @Override
        public void addNotify() {
            super.addNotify();
            Integer current = getFixedCellWidth();
            if (getWidth() > 0 && (current == null || current != getWidth())) {
                setFixedCellWidth(getWidth());
            }
        }

        /**
         * The copy text of a row (R46 - formerly the row tooltip): the row's full information as
         * one line - node rows carry label, partition chip, progress, state and the node://
         * location; detail rows carry the record's message. Null for rows without text (stack
         * lines, more-rows, placeholders, loading rows).
         */
        /**
         * The copy text of a node row (R46): the row's full information as one line - label,
         * partition chip, progress, state, duration - plus the node:// location line. Detail
         * rows copy through {@code appendRecordLines} (the whole-log format); the other row
         * kinds carry their rendered action text (appendRowCopyLines).
         */
        private String nodeCopyText(JIPipeDesktopProgressTreeRowRenderer.NodeRow nodeRow) {
            StringBuilder builder = new StringBuilder(nodeRow.getLabel());
            if (nodeRow.getPartitionChip() != null) {
                builder.append(" (").append(nodeRow.getPartitionChip()).append(")");
            }
            if (nodeRow.getProgressMax() > 0) {
                // Truncated like the row's bar text ("5/200 (2%)"), never rounded
                int percent = Math.max(0, Math.min(100,
                        (int) (100.0 * nodeRow.getProgressValue() / nodeRow.getProgressMax())));
                builder.append(" - ").append(nodeRow.getProgressValue()).append('/')
                        .append(nodeRow.getProgressMax()).append(" (").append(percent).append("%)");
            }
            builder.append(" [").append(nodeRow.getState()).append(']');
            if (nodeRow.getPhaseText() != null && !nodeRow.getPhaseText().isBlank()) {
                builder.append(' ').append(nodeRow.getPhaseText());
            }
            if (nodeRow.getUuidSuffix() != null) {
                String uuid = nodeRow.getUuidSuffix();
                builder.append('\n').append("node://")
                        .append(uuid, 1, uuid.length() - 1);
            }
            return builder.toString();
        }

    }
}
