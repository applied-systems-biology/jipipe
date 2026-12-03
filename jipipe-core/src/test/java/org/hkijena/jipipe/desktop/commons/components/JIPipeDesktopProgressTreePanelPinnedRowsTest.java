package org.hkijena.jipipe.desktop.commons.components;

import org.hkijena.jipipe.api.progress.JIPipeLogLevel;
import org.hkijena.jipipe.api.progress.JIPipeProgressNodeKind;
import org.hkijena.jipipe.api.progress.JIPipeProgressNodeState;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.IntFunction;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Tests the pinned-row selection of {@link JIPipeDesktopProgressTreePanel} (the progress pinning
 * zone, work item 1432): which RUNNING nodes pin, in which order. Pure data structures, no Swing,
 * no store.
 */
class JIPipeDesktopProgressTreePanelPinnedRowsTest {

    /**
     * A state lookup where every node is RUNNING (the id-exclusion rules under test - root,
     * partition, debug level, staleness - are exercised by the other lookups).
     */
    private static final IntFunction<JIPipeProgressNodeState> RUNNING_STATES = id -> JIPipeProgressNodeState.RUNNING;

    private static IntFunction<JIPipeProgressNodeKind> kinds(JIPipeProgressNodeKind single) {
        return id -> single;
    }

    private static IntFunction<JIPipeLogLevel> levels(JIPipeLogLevel single) {
        return id -> single;
    }

    private static IntFunction<Long> timestamps(Map<Integer, Long> ts) {
        return id -> ts.getOrDefault(id, 0L);
    }

    private static IntFunction<Integer> maxProgress(Map<Integer, Integer> mx) {
        return id -> mx.getOrDefault(id, 0);
    }

    @Test
    void filtersToRunningNonPartitionNonDebug() {
        Set<Integer> running = Set.of(2, 3, 4, 5);
        Map<Integer, JIPipeProgressNodeState> states = new HashMap<>(Map.of(
                2, JIPipeProgressNodeState.RUNNING,
                3, JIPipeProgressNodeState.RUNNING,
                4, JIPipeProgressNodeState.RUNNING));
        IntFunction<JIPipeProgressNodeState> stateOf = id -> states.get(id);
        // 3 is a partition (squashed away), 4 is DEBUG-level, 5 is not RUNNING anymore
        Map<Integer, JIPipeProgressNodeKind> kindMap = new HashMap<>(Map.of(3, JIPipeProgressNodeKind.PARTITION));
        Map<Integer, JIPipeLogLevel> levelMap = new HashMap<>(Map.of(4, JIPipeLogLevel.DEBUG));
        assertEquals(List.of(2), JIPipeDesktopProgressTreePanel.selectPinnedNodeIds(running,
                stateOf, id -> kindMap.getOrDefault(id, JIPipeProgressNodeKind.ITEM),
                id -> levelMap.getOrDefault(id, JIPipeLogLevel.INFO),
                maxProgress(Map.of(2, 200, 4, 200)),
                timestamps(Map.of(2, 10L, 3, 20L, 4, 30L, 5, 40L)),
                false, 1));
        // With the debug toggle on, the DEBUG-level node pins again
        assertEquals(List.of(4, 2), JIPipeDesktopProgressTreePanel.selectPinnedNodeIds(running,
                stateOf, id -> kindMap.getOrDefault(id, JIPipeProgressNodeKind.ITEM),
                id -> levelMap.getOrDefault(id, JIPipeLogLevel.INFO),
                maxProgress(Map.of(2, 200, 4, 200)),
                timestamps(Map.of(2, 10L, 3, 20L, 4, 30L, 5, 40L)),
                true, 1));
    }

    @Test
    void onlyDeterminateProgressPins() {
        // The pinned zone is for progress bars (owner correction, 2026-12-03): a RUNNING node
        // without determinate progress (spinner-only, e.g. a squashed iteration wrapper) never
        // pins, even when it is the most recently active one
        Set<Integer> running = Set.of(2, 3);
        assertEquals(List.of(3), JIPipeDesktopProgressTreePanel.selectPinnedNodeIds(running,
                RUNNING_STATES, kinds(JIPipeProgressNodeKind.ITEM), levels(JIPipeLogLevel.INFO),
                maxProgress(Map.of(2, 0, 3, 200)),
                timestamps(Map.of(2, 100L, 3, 10L)), true, 1));
        // No determinate progress anywhere: nothing pins
        assertEquals(List.of(), JIPipeDesktopProgressTreePanel.selectPinnedNodeIds(running,
                RUNNING_STATES, kinds(JIPipeProgressNodeKind.ITEM), levels(JIPipeLogLevel.INFO),
                maxProgress(Map.of()),
                timestamps(Map.of(2, 100L, 3, 10L)), true, 1));
    }

    @Test
    void ordersNewestFirstAndBreaksTiesById() {
        Set<Integer> running = Set.of(5, 7, 9);
        assertEquals(List.of(9, 7, 5), JIPipeDesktopProgressTreePanel.selectPinnedNodeIds(running,
                RUNNING_STATES, kinds(JIPipeProgressNodeKind.ITEM), levels(JIPipeLogLevel.INFO),
                maxProgress(Map.of(5, 10, 7, 10, 9, 10)),
                timestamps(Map.of(5, 10L, 7, 20L, 9, 30L)), true, 1));
        // Equal timestamps break by ascending node id
        assertEquals(List.of(5, 7, 9), JIPipeDesktopProgressTreePanel.selectPinnedNodeIds(running,
                RUNNING_STATES, kinds(JIPipeProgressNodeKind.ITEM), levels(JIPipeLogLevel.INFO),
                maxProgress(Map.of(5, 10, 7, 10, 9, 10)),
                timestamps(Map.of()), true, 1));
    }

    @Test
    void rootIsNeverPinned() {
        assertEquals(List.of(), JIPipeDesktopProgressTreePanel.selectPinnedNodeIds(Set.of(1),
                RUNNING_STATES, kinds(JIPipeProgressNodeKind.ITEM), levels(JIPipeLogLevel.INFO),
                maxProgress(Map.of(1, 50)),
                timestamps(Map.of(1, 50L)), true, 1));
    }

    @Test
    void emptyRunningSetIsEmpty() {
        assertEquals(List.of(), JIPipeDesktopProgressTreePanel.selectPinnedNodeIds(Set.of(),
                RUNNING_STATES, kinds(JIPipeProgressNodeKind.ITEM), levels(JIPipeLogLevel.INFO),
                maxProgress(Map.of()),
                timestamps(Map.of()), true, 1));
    }
}
