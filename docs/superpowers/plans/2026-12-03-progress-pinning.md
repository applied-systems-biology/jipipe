# Dedicated progress pinning with display modes (#1432) Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Replace the flickering scroll-follow pinning of the progress tree panel with a fixed pinned-progress zone (first N rows = active progress items), a remembered three-mode display setting, and a new nested-progress tester node.

**Architecture:** A small `JList` strip above the scrolling log list reuses the existing row renderer; the pin selection is a static pure function over the incremental RUNNING set; the display mode is an enum application setting read per refresh tick. The row model, publish diffing, and scroll anchoring are untouched.

**Tech Stack:** Java 21, Swing, Maven multi-module, JUnit 5.

**Spec:** `docs/superpowers/specs/2026-12-03-progress-pinning-design.md` (work item https://asb-git.hki-jena.de/RGerst/jipipe/-/work_items/1432)

## Global Constraints

- Branch `1432-progress-pinning-display-modes` off `master`; MR title ends `(#1432)`; MR description opens with `Closes #1432`.
- No em dashes (U+2014) or en dashes (U+2013) anywhere in code, comments, Javadoc, or strings.
- Registration/parameter IDs are stable string literals, exactly: node `debug-progress-tester`; enum parameter type `jipipe:ui:progress-display-mode`; setting parameter `progress-display-mode`; tester node parameters `levels`, `items-per-level`, `step-delay-ms`.
- Never assume text sizes: the strip height is row count x fixed cell height; the cell height uses the main list's existing formula `Math.max(22, getFontMetrics(list.getFont()).getHeight() + 9)` (count/font-derived, never text-derived).
- No Swing UI structure or interaction tests; the user verifies the UI by eye. Pure-logic tests only, in the `JIPipeDesktopProgressTreePanelNodeIndexTest` style (static method + JUnit, no store, no Swing).
- Build with JDK 21: `JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64 mvn ...` (system default is JDK 25). Maven steps can exceed 120 s: run them with a timeout of at least 600000 ms.
- Settings writes go through `JIPipeGeneralUIApplicationSettings.getInstance().set...(...)`; persistence is automatic (the `JIPipeDesktopGraphEditorUI` write-through is the precedent).
- Test policy: no tests for trivial code. The pin selection (filters, ordering) gets tests; the enum, the mode predicates, the overflow arithmetic, and the tester node's control flow do not.

## Review Focus

- Store switch while the strip shows rows (opening another log in the viewer): the strip must reset with the model, never showing the previous store's nodes. Owned by Task 3's reset step (by-eye check on the owner's harness).
- ProgressOnly mode with an active run whose visible nodes are all debug-hidden: empty strip, no log flash, no blank panel. Owned by Task 4's gating step (by-eye check).
- Nodes finishing between ticks (cancelled or failed runs): the pin selection re-derives every tick from the RUNNING set, so a finished node drops out; `NodeUiState` lookups must tolerate absent states. Owned by Task 2's test `filtersToRunningNonPartitionNonDebug`.
- The three hosts (log viewer, run queue logger, AI monitor embedding) open at once: a mode change in one must appear in the others within one refresh tick (per-tick read, no event plumbing). Owned by Task 4 (by-eye check).
- A run whose iteration creates and finishes nodes faster than the tick: pinned rows must still order deterministically (equal timestamps break by node id). Owned by Task 2's test `ordersNewestFirstAndBreaksTiesById`.

---

### Task 1: Branch, docs, display-mode enum and setting

**Files:**
- Create: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/commons/components/JIPipeProgressDisplayMode.java`
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/plugins/parameters/StandardParametersPlugin.java` (next to the `jipipe:ui:cache-indicator-view-mode` registration)
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/plugins/settings/application/JIPipeGeneralUIApplicationSettings.java`
- Commit (already in the working tree): `docs/superpowers/specs/2026-12-03-progress-pinning-design.md`, `docs/superpowers/plans/2026-12-03-progress-pinning.md`

**Interfaces:**
- Produces: `enum JIPipeProgressDisplayMode { Combined, ProgressOnly, LogOnly }` in `org.hkijena.jipipe.desktop.commons.components`; `JIPipeGeneralUIApplicationSettings.getInstance().getProgressDisplayMode()` / `.setProgressDisplayMode(JIPipeProgressDisplayMode)`; registered parameter type id `jipipe:ui:progress-display-mode`.

- [ ] **Step 1: Create the branch**

```bash
git -C /fastdata/src/jipipe-2 checkout -b 1432-progress-pinning-display-modes master
```

- [ ] **Step 2: Commit the design doc and this plan**

```bash
git -C /fastdata/src/jipipe-2 add docs/superpowers/specs/2026-12-03-progress-pinning-design.md docs/superpowers/plans/2026-12-03-progress-pinning.md
git -C /fastdata/src/jipipe-2 commit -m "docs(#1432): progress pinning design and implementation plan"
```

- [ ] **Step 3: Write the enum**

`JIPipeProgressDisplayMode`: three constants `Combined`, `ProgressOnly`, `LogOnly`, class Javadoc naming the three display modes from the spec (default `Combined`). No methods.

- [ ] **Step 4: Register the enum parameter type**

In `StandardParametersPlugin.register()`, directly after the `jipipe:ui:cache-indicator-view-mode` registration:

```java
registerEnumParameterType("jipipe:ui:progress-display-mode",
        JIPipeProgressDisplayMode.class,
        "Progress display mode",
        "Determines how the progress panel combines the pinned progress zone with the log");
```

- [ ] **Step 5: Add the setting field**

In `JIPipeGeneralUIApplicationSettings`: field `private JIPipeProgressDisplayMode progressDisplayMode = JIPipeProgressDisplayMode.Combined;` plus documented getter/setter pair annotated `@JIPipeParameter("progress-display-mode")`, with `@SetJIPipeDocumentation(name = "Progress display", description = "...")` following the `cacheIndicatorViewMode` pair in `JIPipeGraphEditorUIApplicationSettings` as the style reference. Description names the three modes: Combined (pinned zone above the log), ProgressOnly (pinned zone only while a run is active), LogOnly (no pinned zone).

- [ ] **Step 6: Compile**

Run: `JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64 mvn compile -pl jipipe-core` (timeout 600000)
Expected: `BUILD SUCCESS`

- [ ] **Step 7: Commit**

```bash
git -C /fastdata/src/jipipe-2 add -A jipipe-core/src/main/java
git -C /fastdata/src/jipipe-2 commit -m "feat(#1432): progress display mode enum and application setting"
```

---

### Task 2: Pin selection static function (TDD)

**Files:**
- Test: `jipipe-core/src/test/java/org/hkijena/jipipe/desktop/commons/components/JIPipeDesktopProgressTreePanelPinnedRowsTest.java`
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/commons/components/JIPipeDesktopProgressTreePanel.java` (new static method; no behavior change yet)

**Interfaces:**
- Produces: `static List<Integer> selectPinnedNodeIds(Set<Integer> runningIds, IntFunction<JIPipeProgressNodeState> stateOf, IntFunction<JIPipeProgressNodeKind> kindOf, IntFunction<JIPipeLogLevel> levelOf, IntFunction<Long> lastTsOf, boolean debugVisible, int rootNodeId)` on `JIPipeDesktopProgressTreePanel`. Returns the eligible node ids, newest activity first (ties by ascending node id), uncapped. Eligible: state RUNNING, kind not PARTITION, level not DEBUG while `debugVisible` is false, id not `rootNodeId`.

- [ ] **Step 1: Write the failing test**

```java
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

    private static final IntFunction<JIPipeProgressNodeState> NO_STATES = id -> null;

    private static IntFunction<JIPipeProgressNodeKind> kinds(JIPipeProgressNodeKind single) {
        return id -> single;
    }

    private static IntFunction<JIPipeLogLevel> levels(JIPipeLogLevel single) {
        return id -> single;
    }

    private static IntFunction<Long> timestamps(Map<Integer, Long> ts) {
        return id -> ts.getOrDefault(id, 0L);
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
                id -> levelMap.getOrDefault(id, JIPipeLogLevel.INFO), timestamps(Map.of(2, 10L, 3, 20L, 4, 30L, 5, 40L)),
                false, 1));
        // With the debug toggle on, the DEBUG-level node pins again
        assertEquals(List.of(4, 2), JIPipeDesktopProgressTreePanel.selectPinnedNodeIds(running,
                stateOf, id -> kindMap.getOrDefault(id, JIPipeProgressNodeKind.ITEM),
                id -> levelMap.getOrDefault(id, JIPipeLogLevel.INFO), timestamps(Map.of(2, 10L, 3, 20L, 4, 30L, 5, 40L)),
                true, 1));
    }

    @Test
    void ordersNewestFirstAndBreaksTiesById() {
        Set<Integer> running = Set.of(5, 7, 9);
        assertEquals(List.of(9, 7, 5), JIPipeDesktopProgressTreePanel.selectPinnedNodeIds(running,
                NO_STATES, kinds(JIPipeProgressNodeKind.ITEM), levels(JIPipeLogLevel.INFO),
                timestamps(Map.of(5, 10L, 7, 20L, 9, 30L)), true, 1));
        // Equal timestamps break by ascending node id
        assertEquals(List.of(5, 7, 9), JIPipeDesktopProgressTreePanel.selectPinnedNodeIds(running,
                NO_STATES, kinds(JIPipeProgressNodeKind.ITEM), levels(JIPipeLogLevel.INFO),
                timestamps(Map.of()), true, 1));
    }

    @Test
    void rootIsNeverPinned() {
        assertEquals(List.of(), JIPipeDesktopProgressTreePanel.selectPinnedNodeIds(Set.of(1),
                NO_STATES, kinds(JIPipeProgressNodeKind.ITEM), levels(JIPipeLogLevel.INFO),
                timestamps(Map.of(1, 50L)), true, 1));
    }

    @Test
    void emptyRunningSetIsEmpty() {
        assertEquals(List.of(), JIPipeDesktopProgressTreePanel.selectPinnedNodeIds(Set.of(),
                NO_STATES, kinds(JIPipeProgressNodeKind.ITEM), levels(JIPipeLogLevel.INFO),
                timestamps(Map.of()), true, 1));
    }
}
```

- [ ] **Step 2: Run the test to verify it fails**

Run: `JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64 mvn test -pl jipipe-core -Dtest=JIPipeDesktopProgressTreePanelPinnedRowsTest` (timeout 600000)
Expected: COMPILATION ERROR (`selectPinnedNodeIds` does not exist)

- [ ] **Step 3: Implement `selectPinnedNodeIds` in the panel**

Place it near the other static helpers of `JIPipeDesktopProgressTreePanel` (next to `selectionKey`). Filter and sort exactly per the Interfaces block; the sort comparator is `Comparator.comparingLong(lastTs).reversed()` composed with `.thenComparing(id)` so ties break ascending, and a null node state (`stateOf` returning null, i.e. the store dropped the node) excludes the id. Javadoc states the cap is applied by the caller (Task 3).

- [ ] **Step 4: Run the test to verify it passes**

Run: `JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64 mvn test -pl jipipe-core -Dtest=JIPipeDesktopProgressTreePanelPinnedRowsTest` (timeout 600000)
Expected: `Tests run: 4, Failures: 0, Errors: 0`

- [ ] **Step 5: Commit**

```bash
git -C /fastdata/src/jipipe-2 add jipipe-core/src/test/java/org/hkijena/jipipe/desktop/commons/components/JIPipeDesktopProgressTreePanelPinnedRowsTest.java jipipe-core/src/main/java/org/hkijena/jipipe/desktop/commons/components/JIPipeDesktopProgressTreePanel.java
git -C /fastdata/src/jipipe-2 commit -m "feat(#1432): pinned-row selection over the incremental RUNNING set"
```

---

### Task 3: Pinned strip (Combined-mode display, overflow row, click navigation)

**Files:**
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/commons/components/JIPipeDesktopProgressTreeRowRenderer.java` (new `PinnedOverflowRow` + dispatch branch)
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/commons/components/JIPipeDesktopProgressTreePanel.java` (strip components, per-tick publish, click navigation)

**Interfaces:**
- Consumes: `selectPinnedNodeIds(...)` (Task 2).
- Produces: renderer row `record PinnedOverflowRow(int hiddenCount) implements Row` (added to the `Row` seal), rendered dim via the existing `configureActionRow(formatCount(hiddenCount) + " more running", colorFaint, ...)`; panel fields `pinnedList` (JList), `pinnedListModel`, `pinnedRenderer`, `pinnedSpinner`, `pinnedStripPanel` (its container), constant `PINNED_MAX_ROWS = 6`.

- [ ] **Step 1: Renderer: add the overflow row**

Add `PinnedOverflowRow(int hiddenCount)` to the `Row` seal's permits list, as a record next to `FinishedItemsGateRow`; in `getListCellRendererComponent` add one branch rendering it through the existing `configureActionRow` with `colorFaint` and the text `formatCount(row.hiddenCount()) + " more running"`. No new component tree.

- [ ] **Step 2: Panel: strip fields and layout**

In `JIPipeDesktopProgressTreePanel`:
- Fields: `private static final int PINNED_MAX_ROWS = 6;`, `private final PinnedListModel pinnedListModel = new PinnedListModel();`, `private final JList<JIPipeDesktopProgressTreeRowRenderer.Row> pinnedList`, `private final JIPipeDesktopProgressTreeRowRenderer pinnedRenderer`, `private final SpinnerIcon pinnedSpinner`, `private final JPanel pinnedStripPanel = new JPanel(new BorderLayout());`
- Constructor order: `pinnedList = new JList<>(pinnedListModel);` then `pinnedSpinner = new SpinnerIcon(pinnedList, 14);` then `pinnedRenderer = new JIPipeDesktopProgressTreeRowRenderer(pinnedSpinner);` (a second renderer instance so its spinner repaints the strip, not the main list).
- Layout: the center `JPanel centerPanel = new JPanel(new BorderLayout());` holds `pinnedStripPanel` at `NORTH` and the existing `listScrollPane` at `CENTER`; `add(centerPanel, BorderLayout.CENTER)` replaces the direct `listScrollPane` add. `pinnedStripPanel` gets `pinnedList`; `pinnedStripPanel` is not opaque and starts invisible.
- `pinnedList`: `setCellRenderer(pinnedRenderer)`, same background as the list, `setFixedCellHeight` with the same formula the main list uses in `initialize()` (reuse the same computation, not a new one), `setSelectionMode(SINGLE_SELECTION)`, `setFocusable(false)`, not opaque, a bottom hairline border on `pinnedStripPanel` (`MatteBorder(0, 0, 1, 0, style.getBorderColor())`) so the strip reads as separated from the log.
- Strip height: `pinnedList.setVisibleRowCount(pinnedListModel.getSize())` + `pinnedStripPanel.revalidate()` whenever the row count changes (count-derived; no text measurement).

- [ ] **Step 3: Panel: the per-tick publish**

- New private method `buildPinnedRows(JIPipeProgressLog s, Set<Integer> runningIds, boolean debugVisible, int rootNodeId)`: calls `selectPinnedNodeIds`, caps at `PINNED_MAX_ROWS`, and builds one `NodeRow` per id (depth 0, no partition chip, label and uuid suffix via two extracted static helpers `displayLabel(node)` / `uuidSuffixOf(node)` refactored out of `appendNodeRow` so both sites share them, state RUNNING, `expandable`/`expanded` false, badge 0, debug chip 0, progress values `node.getMaxProgress() > 0 ? node.getProgress() : -1` and `... : -1`, `showProgressBar = kind != PHASE`, `phaseText(node, firstTs, lastTs)` with the node's state timestamps) plus, when more ids than the cap exist, one trailing `PinnedOverflowRow(ids.size() - PINNED_MAX_ROWS)`.
- New private inner class `PinnedListModel extends AbstractListModel<JIPipeDesktopProgressTreeRowRenderer.Row>` with `publish(List<Row> nextRows)`: at most `PINNED_MAX_ROWS + 1` rows, so the minimal correct diff is: same size and same node ids per row (guard via `NodeRow`/`PinnedOverflowRow` instanceof checks) means silent swap plus `repaintRows`-style full strip repaint; otherwise fire one interval-removed + interval-added over the whole strip and update `setVisibleRowCount`/revalidate. No key machinery.
- `updateTreeModel` calls `buildPinnedRows` with the already-computed `runningIds`/`debugVisible`/`rootNodeId` and publishes; the strip is shown when the pinned row list is non-empty (Combined mode behavior; the mode wiring comes in Task 4, so until then the strip simply shows whenever items are pinned).
- Label/uuid extraction: `appendNodeRow`'s inline label fallback (`"(unnamed)"`) and `node://` suffix parsing move into the two static helpers; behavior identical.

- [ ] **Step 4: Panel: strip click navigation**

Mouse listener on `pinnedList`: on click, resolve the row under the point; a `NodeRow` navigates: `expandActiveNodeChain(store, nodeId)` (existing method, idempotent expand-only), then `refreshNow()`, then `ensureVisibleRow(rowPositions.getOrDefault(nodeId, -1))`. `PinnedOverflowRow` clicks do nothing. Keep the hand cursor over node rows.

- [ ] **Step 5: Panel: reset paths**

Where the model resets on store switch and dispose (the `ProgressListModel.reset` call sites: store switch at ~line 694 area and the catch-up/dispose paths that clear `revealedGateNodeIds`), also `pinnedListModel.publish(List.of())` and hide the strip. The strip must never survive a store switch.

- [ ] **Step 6: Compile and run the logic tests**

Run: `JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64 mvn test -pl jipipe-core -Dtest='JIPipeDesktopProgressTreePanelPinnedRowsTest,JIPipeDesktopProgressTreePanelNodeIndexTest'` (timeout 600000)
Expected: `Tests run: 9, Failures: 0, Errors: 0` (4 + 5)

- [ ] **Step 7: Commit**

```bash
git -C /fastdata/src/jipipe-2 add jipipe-core/src/main/java/org/hkijena/jipipe/desktop/commons/components
git -C /fastdata/src/jipipe-2 commit -m "feat(#1432): pinned progress zone above the log"
```

---

### Task 4: Display modes and follow removals

**Files:**
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/commons/components/JIPipeDesktopProgressTreePanel.java`
- Test: `jipipe-core/src/test/java/org/hkijena/jipipe/desktop/commons/components/JIPipeDesktopProgressTreePanelDisplayModeTest.java`

**Interfaces:**
- Consumes: `JIPipeProgressDisplayMode`, `JIPipeGeneralUIApplicationSettings.getInstance().get/setProgressDisplayMode` (Task 1).
- Produces: header combo `displayModeComboBox`; static predicates `static boolean isPinnedZoneVisible(JIPipeProgressDisplayMode mode, boolean runActive, boolean hasRows)` and `static boolean isLogListVisible(JIPipeProgressDisplayMode mode, boolean runActive, boolean showLogSelected)` on the panel (the mode contract the design doc's Tests section pins); private helper `displayMode()` (reads the settings sheet per call) and `updateCenterVisibility(boolean stripHasRows)` (single place applying both predicates). Removed: `followActiveNode()`, `autoScroll()`, field `lastScrolledActiveNodeId`, and the R53 detail auto-open block inside `expandActiveNodeChain`.

- [ ] **Step 1: Write the failing mode-contract test**

```java
package org.hkijena.jipipe.desktop.commons.components;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests the display-mode contract of {@link JIPipeDesktopProgressTreePanel} (work item 1432):
 * when the pinned zone and the log list are visible per mode and run state. Pure predicates,
 * no Swing, no store.
 */
class JIPipeDesktopProgressTreePanelDisplayModeTest {

    @Test
    void pinnedZoneVisibilityPerMode() {
        // Combined: the zone shows only while items are pinned
        assertTrue(JIPipeDesktopProgressTreePanel.isPinnedZoneVisible(JIPipeProgressDisplayMode.Combined, true, true));
        assertFalse(JIPipeDesktopProgressTreePanel.isPinnedZoneVisible(JIPipeProgressDisplayMode.Combined, true, false));
        // ProgressOnly: the zone shows while the run is active, with or without pinned rows
        assertTrue(JIPipeDesktopProgressTreePanel.isPinnedZoneVisible(JIPipeProgressDisplayMode.ProgressOnly, true, false));
        assertFalse(JIPipeDesktopProgressTreePanel.isPinnedZoneVisible(JIPipeProgressDisplayMode.ProgressOnly, false, true));
        // LogOnly: never
        assertFalse(JIPipeDesktopProgressTreePanel.isPinnedZoneVisible(JIPipeProgressDisplayMode.LogOnly, true, true));
    }

    @Test
    void logListVisibilityPerMode() {
        // ProgressOnly hides the log while the run is active (the end-of-run flip restores it)
        assertFalse(JIPipeDesktopProgressTreePanel.isLogListVisible(JIPipeProgressDisplayMode.ProgressOnly, true, true));
        assertTrue(JIPipeDesktopProgressTreePanel.isLogListVisible(JIPipeProgressDisplayMode.ProgressOnly, false, true));
        // Otherwise the log follows the existing Show log switch
        assertTrue(JIPipeDesktopProgressTreePanel.isLogListVisible(JIPipeProgressDisplayMode.Combined, true, true));
        assertFalse(JIPipeDesktopProgressTreePanel.isLogListVisible(JIPipeProgressDisplayMode.Combined, true, false));
        assertTrue(JIPipeDesktopProgressTreePanel.isLogListVisible(JIPipeProgressDisplayMode.LogOnly, true, true));
    }
}
```

- [ ] **Step 2: Run the test to verify it fails**

Run: `JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64 mvn test -pl jipipe-core -Dtest=JIPipeDesktopProgressTreePanelDisplayModeTest` (timeout 600000)
Expected: COMPILATION ERROR (the predicates do not exist)

- [ ] **Step 3: The mode combo**

Header left group gains the combo after `autoViewResultsCheckBox`: `displayModeComboBox = new JComboBox<>(JIPipeProgressDisplayMode.values())` with `setSelectedItem(JIPipeGeneralUIApplicationSettings.getInstance().getProgressDisplayMode())` in `initialize()`; the action listener writes `JIPipeGeneralUIApplicationSettings.getInstance().setProgressDisplayMode((JIPipeProgressDisplayMode) displayModeComboBox.getSelectedItem())` and calls `refreshNow()`. A `JLabel` "Progress:" precedes it.

- [ ] **Step 4: Static predicates, per-tick mode read, visibility gating**

- The two static predicates from the Interfaces block, next to `selectPinnedNodeIds`, Javadoc carrying the mode contract.
- `private JIPipeProgressDisplayMode displayMode() { return JIPipeGeneralUIApplicationSettings.getInstance().getProgressDisplayMode(); }` (read per refresh tick, so all open panels converge without events).
- `private void updateCenterVisibility(boolean stripHasRows)`: `pinnedStripPanel.setVisible(isPinnedZoneVisible(displayMode(), runActive, stripHasRows))`; the list-visibility line of `updateShowLogVisibility()` becomes `listScrollPane.setVisible(isLogListVisible(displayMode(), runActive, showLogCheckBox.isSelected()))`; both revalidate.
- `updateTreeModel` calls `updateCenterVisibility(!pinnedRows.isEmpty())` after publishing; the combo and checkbox listeners call `refreshNow()` so the next tick applies everything.

- [ ] **Step 5: Remove the scroll-follows**

- Delete `followActiveNode()` (its only call is `refreshTick` line 926) and `autoScroll()` (only call line 934).
- Delete the field `lastScrolledActiveNodeId` and its two reset assignments (lines ~717 and ~1404).
- In `expandActiveNodeChain`, delete the R53 block that engages the detail tail-follow for the active node (`state.virtual = new VirtualDetailState(); detailAutoscroll = true; autoscrollNodeId = id; scrollToDetailEndNodeId = id; detailAutoscrollButton.setSelected(true);`): chain expansion stays, the auto-opened detail with its viewport-owning follow goes. The manual paths (`engageDetailAutoscroll`, go-to-end, Follow button) are untouched.
- Update the `autoShowProgressCheckBox` tooltip: "Automatically expand the chain of the currently running node" (it no longer scrolls).
- Update the R44/R53 references in the touched Javadoc so no comment claims scrolling that no longer happens (the class header's follow description, `expandActiveNodeChain`'s Javadoc).

- [ ] **Step 6: Run the logic tests to verify they pass**

Run: `JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64 mvn test -pl jipipe-core -Dtest='JIPipeDesktopProgressTreePanelPinnedRowsTest,JIPipeDesktopProgressTreePanelDisplayModeTest,JIPipeDesktopProgressTreePanelNodeIndexTest'` (timeout 600000)
Expected: `Tests run: 11, Failures: 0, Errors: 0` (4 + 2 + 5)

- [ ] **Step 7: Commit**

```bash
git -C /fastdata/src/jipipe-2 add jipipe-core/src/main/java/org/hkijena/jipipe/desktop/commons/components/JIPipeDesktopProgressTreePanel.java jipipe-core/src/test/java/org/hkijena/jipipe/desktop/commons/components/JIPipeDesktopProgressTreePanelDisplayModeTest.java
git -C /fastdata/src/jipipe-2 commit -m "feat(#1432): progress display modes, drop the automatic scroll follows"
```

---

### Task 5: Progress tester node

**Files:**
- Create: `plugins/jipipe-plugin-utils/src/main/java/org/hkijena/jipipe/plugins/utils/algorithms/debug/ProgressTesterAlgorithm.java`
- Modify: `plugins/jipipe-plugin-utils/src/main/java/org/hkijena/jipipe/plugins/utils/UtilitiesPlugin.java` (registration next to `debug-log-hammer`)

**Interfaces:**
- Consumes: `JIPipeProgressInfo.resolve(String, int, int)`, `setProgress(int, int)`, `finishNode(JIPipeProgressNodeState)` (R48 idempotent finish, FAILED in `finally`), the `SleepAlgorithm`/`LogHammerAlgorithm` class pattern.
- Produces: node registration id `debug-progress-tester`, display name "Progress tester", taxonomy function `DebuggingFunction`, pass-through `JIPipeData` input/output.

- [ ] **Step 1: Write the node**

Class `ProgressTesterAlgorithm extends JIPipeParameterSlotAlgorithm` in the `debug` package, modeled on `SleepAlgorithm` (same slots, same copy constructor shape). Parameters with kebab ids and documented getters/setters: `levels` (int, default 3, minimum 1), `items-per-level` (int, default 4, minimum 1), `step-delay-ms` (int, default 250, minimum 0).

Run logic (the one algorithm body this plan fixes):

```java
@Override
public void runParameterSet(JIPipeGraphNodeRunContext runContext, JIPipeProgressInfo progressInfo, List<JIPipeTextAnnotation> parameterAnnotations) {
    runLevel(0, progressInfo);
    getFirstOutputSlot().addDataFromSlot(getFirstInputSlot(), progressInfo);
}

private void runLevel(int depth, JIPipeProgressInfo progressInfo) {
    progressInfo.setMaxProgress(itemsPerLevel);
    for (int i = 0; i < itemsPerLevel; i++) {
        if (progressInfo.isCancelled()) {
            return;
        }
        JIPipeProgressInfo child = progressInfo.resolve("Level " + (depth + 1), i, itemsPerLevel);
        // R48: finish at operation end (OK after the work, FAILED in the finally; idempotent)
        try {
            if (depth + 1 < levels) {
                runLevel(depth + 1, child);
            } else if (stepDelayMs > 0) {
                Thread.sleep(stepDelayMs);
            }
            child.finishNode(JIPipeProgressNodeState.OK);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RuntimeException(e);
        } finally {
            child.finishNode(JIPipeProgressNodeState.FAILED);
        }
        progressInfo.setProgress(i + 1, itemsPerLevel);
    }
}
```

Class Javadoc states the test purpose: N levels of nested progress with determinate bars at every level (several ancestors RUNNING at once with live bars), finished branches collapsing into the R47 gates, and the Levels=1 wide-row case as the #1381 stress vehicle. No test (test vehicle with trivial control flow, per the test policy).

- [ ] **Step 2: Register the node**

In `UtilitiesPlugin.register()` directly after the `debug-log-hammer` line:

```java
registerNodeType("debug-progress-tester", ProgressTesterAlgorithm.class, JIPipe.RESOURCES.getIcon16URL("actions/preview.png"));
```

(icon: any existing stock 16px action icon that reads as "run/test"; pick from the resources tree if `actions/preview.png` does not exist and say which one you picked)

- [ ] **Step 3: Compile both modules**

Run: `JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64 mvn compile -pl jipipe-core,plugins/jipipe-plugin-utils` (timeout 600000)
Expected: `BUILD SUCCESS`

- [ ] **Step 4: Commit**

```bash
git -C /fastdata/src/jipipe-2 add plugins/jipipe-plugin-utils/src/main/java
git -C /fastdata/src/jipipe-2 commit -m "feat(#1432): progress tester node with N levels of nested progress"
```

---

### Task 6: Push and open the MR

**Files:** none (GitLab operations)

- [ ] **Step 1: Verify the branch is clean and push**

Run: `git -C /fastdata/src/jipipe-2 status --short && git -C /fastdata/src/jipipe-2 push -u origin 1432-progress-pinning-display-modes`
Expected: no uncommitted changes; push succeeds.

- [ ] **Step 2: Open the MR**

Title: `feat(#1432): dedicated progress pinning with display modes (#1432)`. Description opens with `Closes #1432`, then: one-paragraph summary of the pinned zone and the three modes; the removed scroll-follows named explicitly (R44 scroll, latest-node autoscroll, R53 detail tail-follow) so the reviewer sees the behavior change; the new `debug-progress-tester` node and its parameters; the verification split (compiled and pure-logic tests on Linux; the owner runs the #1380 JFR harness and by-eye mode checks on Windows); spec and plan links.

- [ ] **Step 3: Report the MR URL to the owner**

The owner verifies the UI by eye on their harness before merge (per the UI-verification policy).
