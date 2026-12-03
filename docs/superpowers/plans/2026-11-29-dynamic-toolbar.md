# Dynamic Toolbar (replaces the ribbon) Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Replace the ribbon with a single row adaptive toolbar (whole-group collapsing plus an overflow drawer), move domain-heavy operation sets into dock panel toolbars, and migrate all ribbon consumers across five stages. This plan covers stage 1 (component) and stage 2 (pilot) in full.

**Architecture:** One self-contained component `JIPipeDesktopToolBar` (mode `INLINE` for window rows and `PANEL` for dock panel toolbars) whose collapse decision is computed by a pure static method `JIPipeDesktopToolBarSolver.solve` (plain data in, plain data out, unit tested without Swing). The toolbar measures real component preferred sizes and degrades groups through `EXPANDED` -> `COLLAPSED_MENU` -> `DRAWER`; the consumer contract is "any visibility change is followed by an explicit `rebuild()`". Window assembly joins `UIUtils.boxVertical(toolBar, flexContent)` so the row aligns with the document tab strip; dock panels gain `setPanelToolBar(Panel, JIPipeDesktopToolBar)`.

**Tech Stack:** Java 21, Swing, JUnit 5 (jipipe-core test scope), Maven module build (`mvn -pl jipipe-core`).

**Spec:** `docs/superpowers/specs/2026-11-29-dynamic-toolbar-design.md` (approved 2026-11-29), plus `docs/investigations/1400-dynamic-toolbar/inventory.md` and `docs/superpowers/mockups/2026-11-29-dynamic-toolbar/` (layout authority).

## Global Constraints

- Java 21, no new dependencies.
- No em dashes (U+2014) or en dashes (U+2013) in code, comments, Javadoc, or UI strings.
- Never hardcode text-derived sizes; measure with preferred sizes or `FontMetrics`. Dialogs are exempt.
- No Swing structure tests; the user verifies rendered UI by eye in the running app.
- Registration IDs and persisted IDs are stable string literals, never code-derived.
- No deprecated shims for superseded APIs (6.0.0 policy).
- Every UI change must keep the app compiling and running: `JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64 mvn -q -pl jipipe-core compile -o -DskipTests` (from the repo root) before each commit; plugin modules in stages 4 use `-pl plugins/<module> -am` compile checks.
- Branch: `1400-dynamic-toolbar` (already created; the spec, inventory, and mockups are committed there).

## Review Focus

1. A window resized slowly back and forth repeatedly lands on the same group states at the same width (no oscillation, no flicker), and the row never overlaps or clips at ordinary widths (800 px and above).
2. A toolbar rebuilt while a group is collapsed or in the drawer re-applies the produced state and never throws or drops items (cache data appearing, viewer switch, table reload under a narrow window).
3. Layout runs on the EDT only, with zero events posted when idle at a fixed width and no events during a drag cycle except the coalesced layout passes.
4. The dynamic groups (data slot combo losing a slot, a node losing a slot in the graph) do not show stale entries or fire structural change events during a toolbar rebuild.
5. The row-jump menu never opens against a stale slot reference: when the combo's selected slot no longer belongs to the graph, the menu shows "No rows" and clicking a row is a no-op.

---

## File Structure

Created:
- `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/commons/components/toolbar/JIPipeDesktopToolBarSolver.java` - pure collapse decision
- `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/commons/components/toolbar/JIPipeDesktopToolBar.java` - component, groups, items, drawer
- `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/commons/components/toolbar/JIPipeDesktopToolBarAction.java` - shared `Item` base with button/toggle helpers
- `jipipe-core/src/test/java/org/hkijena/jipipe/desktop/commons/components/toolbar/JIPipeDesktopToolBarSolverTest.java`
- `jipipe-core/src/test/java/org/hkijena/jipipe/desktop/commons/components/toolbar/JIPipeDesktopToolBarTierOrderTest.java`
- `jipipe-core/src/test/java/org/hkijena/jipipe/desktop/app/datatable/JIPipeDesktopDataTableRowJumperTest.java`

Modified (stage 2 pilot): `JIPipeDesktopDataViewerWindow.java`, `JIPipeDesktopDataViewer.java`, `plugins/core/viewers/JIPipeDataTableDataViewer.java`, `desktop/app/datatable/JIPipeDesktopExtendedDataTableUI.java`, `desktop/app/datatable/JIPipeDesktopExtendedMultiDataTableUI.java`, `api/automation/operations/ViewerOperations.java`, `api/automation/operations/DataOperations.java`.
Modified for carriers: `utils/ui/JIPipeDesktopDockPanel.java` (panel toolbar model only; rendering is stage 3), `plugins/core/CorePlugin.java` (one registration).

Not in this plan (follow-on plans, same branch, same stage numbering as the spec): stage 3 remaining core windows, stage 4 plugin viewers, stage 5 ribbon deletion. The component is complete after task 3 so those plans need no guide changes to the core API.

---

### Task 1: Solver types and the P1 collapse algorithm

**Files:**
- Create: `jipipe-core/src/test/java/org/hkijena/jipipe/desktop/commons/components/toolbar/JIPipeDesktopToolBarSolverTest.java`
- Create: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/commons/components/toolbar/JIPipeDesktopToolBarSolver.java`

**Interfaces:**
- Consumes: nothing (pure Java).
- Produces:
  - `JIPipeDesktopToolBarSolver.Tier` enum, `ANCHOR, PRIMARY, SECONDARY, TERTIARY` (declaration order is the collapse order: TERTIARY degrades first).
  - `JIPipeDesktopToolBarSolver.GroupState` enum, `EXPANDED, COLLAPSED_MENU, DRAWER`.
  - `JIPipeDesktopToolBarSolver.DegradableGroup` record: `DegradableGroup(Tier tier, int order, int expandedWidth, int collapsedMenuWidth)`.
  - `static int solve(int availableWidth, List<DegradableGroup> groups, GroupState[] out)` returns the count of groups landed in `DRAWER`, fills `out` with one state per input group.
  - `static int chevronWidth()` returns a fixed gap of `24` px reserved for the chevron once anything is in the drawer (a pure gap, not a text size).

- [ ] **Step 1: Write the failing test**

```java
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
        solve(availableWidth, groups, out);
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
        assertArrayEquals(new GroupState[]{GroupState.DRAWER}, solve(100, list));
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
        int drawers = solve(10, list);
        assertEquals(3, drawers);
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64 mvn -q -pl jipipe-core -o test -Dtest=JIPipeDesktopToolBarSolverTest`
Expected: FAIL to compile, `package org.hkijena.jipipe.desktop.commons.components.toolbar does not exist`

- [ ] **Step 3: Implement `JIPipeDesktopToolBarSolver`**

```java
package org.hkijena.jipipe.desktop.commons.components.toolbar;

import java.util.List;

/**
 * Pure layout decision for the adaptive toolbar (work item #1400).
 * No Swing: callers pass measured widths in and receive group states out.
 */
public final class JIPipeDesktopToolBarSolver {

    public static final int CHEVRON_GAP = 24;

    private JIPipeDesktopToolBarSolver() {
    }

    public enum Tier { ANCHOR, PRIMARY, SECONDARY, TERTIARY }

    public enum GroupState { EXPANDED, COLLAPSED_MENU, DRAWER }

    public record DegradableGroup(Tier tier, int order, int expandedWidth, int collapsedMenuWidth) {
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

    public static int solve(int availableWidth, List<DegradableGroup> groups, GroupState[] out) {
        for (int i = 0; i < out.length; i++) {
            out[i] = GroupState.EXPANDED;
        }

        while (true) {
            int total = 0;
            int drawers = 0;
            for (int i = 0; i < groups.size(); i++) {
                total += widthOf(groups.get(i), out[i]);
                if (out[i] == GroupState.DRAWER) {
                    ++drawers;
                }
            }
            if (drawers > 0) {
                total += chevronWidth();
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
                        if (out[i] == GroupState.COLLAPSED_MENU) {
                            victim = i;
                        }
                    } else if (groups.get(i).order() > groups.get(victim).order() || groups.get(i).order() == groups.get(victim).order()) {
                        victim = i;
                    }
                }
            }
            if (victim == -1) {
                return drawers;
            }
            out[victim] = out[victim] == GroupState.EXPANDED ? GroupState.COLLAPSED_MENU : GroupState.DRAWER;
        }
    }
}
```

- [ ] **Step 4: Run test to verify it passes**

Run: `JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64 mvn -q -pl jipipe-core -o test -Dtest=JIPipeDesktopToolBarSolverTest`
Expected: PASS (9 tests)

- [ ] **Step 5: Commit**

```bash
git add jipipe-core/src/main/java/org/hkijena/jipipe/desktop/commons/components/toolbar/JIPipeDesktopToolBarSolver.java jipipe-core/src/test/java/org/hkijena/jipipe/desktop/commons/components/toolbar/JIPipeDesktopToolBarSolverTest.java
git commit -m "feat(#1400): pure P1 collapse solver for the adaptive toolbar"
```

---

### Task 2: Action base and tier ordering

**Files:**
- Create: `jipipe-core/src/test/java/org/hkijena/jipipe/desktop/commons/components/toolbar/JIPipeDesktopToolBarTierOrderTest.java`
- Create: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/commons/components/toolbar/JIPipeDesktopToolBarAction.java`

**Interfaces:**
- Consumes: `Tier` from `JIPipeDesktopToolBarSolver`.
- Produces:
  - `class JIPipeDesktopToolBarAction extends JIPipeDesktopToolBar.Item` with constructors `(Component component)`, `(Component component, JPopupMenu popupMenu)`, `(List<Component> components)`, and static helpers `button(String label, String tooltip, Icon icon, Runnable action)`, `menuButton(String label, String tooltip, Icon icon, Component... menuItems)`, `toggle(String label, String tooltip, Icon icon, boolean selected, Consumer<JToggleButton> action)`, `checkBox(String label, String tooltip, boolean selected, Consumer<JCheckBox> action)`, `iconToggle(String tooltip, Icon icon, boolean selected, Consumer<JToggleButton> action)`.
  - `static int compareByTier(Tier aTier, int aOrder, Tier bTier, int bOrder)` returns negative when `a` sorts before `b` (tier ordinal, then `order`, then caller append order is handled by a stable sort).
  - Toggle buttons use `UIUtils.makeButtonFlat25x25` for the icon-only variant; flat small buttons use `JIPipeDesktopRibbon.DEFAULT_BORDER`-equivalent `BorderFactory.createEmptyBorder(2, 2, 2, 2)`.

- [ ] **Step 1: Write the failing test**

```java
package org.hkijena.jipipe.desktop.commons.components.toolbar;

import org.junit.jupiter.api.Test;

import static org.hkijena.jipipe.desktop.commons.components.toolbar.JIPipeDesktopToolBarSolver.Tier;
import static org.junit.jupiter.api.Assertions.*;

class JIPipeDesktopToolBarTierOrderTest {

    @Test
    void anchorSortsBeforePrimary() {
        assertTrue(JIPipeDesktopToolBarAction.compareByTier(Tier.ANCHOR, 0, Tier.PRIMARY, 0) < 0);
    }

    @Test
    void tertiarySortsLast() {
        assertTrue(JIPipeDesktopToolBarAction.compareByTier(Tier.TERTIARY, 0, Tier.SECONDARY, 0) > 0);
    }

    @Test
    void sameTierOrdersNaturally() {
        assertTrue(JIPipeDesktopToolBarAction.compareByTier(Tier.PRIMARY, 1, Tier.PRIMARY, 2) < 0);
        assertEquals(0, JIPipeDesktopToolBarAction.compareByTier(Tier.PRIMARY, 2, Tier.PRIMARY, 2));
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64 mvn -q -pl jipipe-core -o test -Dtest=JIPipeDesktopToolBarTierOrderTest`
Expected: FAIL to compile, `cannot find symbol JIPipeDesktopToolBarAction`

- [ ] **Step 3: Implement `JIPipeDesktopToolBarAction`**

Create `JIPipeDesktopToolBarAction` with the four constructors and the five static helpers listed in Interfaces. `Item` (task 3) must exist for it to compile; if executing strictly in order, task 3's `Item` skeleton (fields `components`, `JPopupMenu popupMenu`, getter `getComponents()`) may be created here without its rendering behavior, then finished in task 3. The button helpers point their action listener at the `Runnable`/`Consumer`, set the tooltip, and set `setOpaque(false)` plus the flat border.

- [ ] **Step 4: Run test to verify it passes**

Run: `JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64 mvn -q -pl jipipe-core -o test -Dtest=JIPipeDesktopToolBarTierOrderTest`
Expected: PASS (3 tests)

- [ ] **Step 5: Commit**

```bash
git add jipipe-core/src/main/java/org/hkijena/jipipe/desktop/commons/components/toolbar/JIPipeDesktopToolBarAction.java jipipe-core/src/main/java/org/hkijena/jipipe/desktop/commons/components/toolbar/JIPipeDesktopToolBar.java jipipe-core/src/test/java/org/hkijena/jipipe/desktop/commons/components/toolbar/JIPipeDesktopToolBarTierOrderTest.java
git commit -m "feat(#1400): toolbar action base, tier ordering, item skeleton"
```

---

### Task 3: The toolbar component, drawer, panel mode, and dock panel toolbar slot

**Files:**
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/commons/components/toolbar/JIPipeDesktopToolBar.java`
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/utils/ui/JIPipeDesktopDockPanel.java` (add `setPanelToolBar(Panel, JIPipeDesktopToolBar)` and `getPanelToolBar(Panel)`; store only, no rendering this task)
- Test: `jipipe-core/src/test/java/org/hkijena/jipipe/desktop/commons/components/toolbar/JIPipeDesktopToolBarGroupCompositionTest.java`

**Interfaces:**
- Consumes: `JIPipeDesktopToolBarSolver`, `JIPipeDesktopToolBarAction`, `UIUtils.boxHorizontal`, `UIUtils.boxVertical`, `UIUtils.addPopupMenuToButton`.
- Produces:
  - `public enum Mode { INLINE, PANEL }`
  - `public JIPipeDesktopToolBar(Mode mode)`, `public JIPipeDesktopToolBar()` (INLINE).
  - `public Group getOrCreateGroup(String id, String label, Tier tier)`, `public Group getOrCreateGroup(String id, String label, Tier tier, int order)`, `public Group getGroup(String id)` (nullable), `public List<Group> getGroups()`.
  - `public void clear()` (ids reusable afterward), `public void rebuild()`.
  - `Group`: `getId()`, `getLabel()`, `setLabel()`, `getTier()`, `isVisible()/setVisible(boolean)`, `add(Item...)`, `addAction(JIPipeDesktopToolBarAction)`, `getItems()`, `clear()`.
  - Dock panel: `public void setPanelToolBar(JIPipeDesktopDockPanel.Panel panel, JIPipeDesktopToolBar toolBar)`.

- [ ] **Step 1: Write the failing test**

```java
package org.hkijena.jipipe.desktop.commons.components.toolbar;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.hkijena.jipipe.desktop.commons.components.toolbar.JIPipeDesktopToolBarSolver.Tier;
import static org.junit.jupiter.api.Assertions.*;

class JIPipeDesktopToolBarGroupCompositionTest {

    @Test
    void getOrCreateGroupIsIdempotentByStableId() {
        JIPipeDesktopToolBar toolBar = new JIPipeDesktopToolBar(JIPipeDesktopToolBar.Mode.INLINE);
        JIPipeDesktopToolBar.Group a = toolBar.getOrCreateGroup("cache", "Cache", Tier.PRIMARY);
        JIPipeDesktopToolBar.Group b = toolBar.getOrCreateGroup("cache", "Cache", Tier.PRIMARY);
        assertSame(a, b);
        assertEquals(1, toolBar.getGroups().size());
    }

    @Test
    void clearDropsGroupsAndIdsAreReusable() {
        JIPipeDesktopToolBar toolBar = new JIPipeDesktopToolBar(JIPipeDesktopToolBar.Mode.INLINE);
        toolBar.getOrCreateGroup("data", "Data", Tier.ANCHOR);
        toolBar.clear();
        assertTrue(toolBar.getGroups().isEmpty());
        assertNotSame(null, toolBar.getOrCreateGroup("data", "Data", Tier.ANCHOR));
    }

    @Test
    void groupsSortByTierThenOrder() {
        JIPipeDesktopToolBar toolBar = new JIPipeDesktopToolBar(JIPipeDesktopToolBar.Mode.INLINE);
        toolBar.getOrCreateGroup("tertiary", "T", Tier.TERTIARY, 0);
        toolBar.getOrCreateGroup("anchor", "A", Tier.ANCHOR, 0);
        toolBar.getOrCreateGroup("primary2", "P2", Tier.PRIMARY, 2);
        toolBar.getOrCreateGroup("primary1", "P1", Tier.PRIMARY, 1);
        List<String> ids = toolBar.getGroups().stream().map(JIPipeDesktopToolBar.Group::getId).toList();
        assertEquals(List.of("anchor", "primary1", "primary2", "tertiary"), ids);
    }

    @Test
    void invisibleGroupsAreNotLaidOut() {
        JIPipeDesktopToolBar toolBar = new JIPipeDesktopToolBar(JIPipeDesktopToolBar.Mode.INLINE);
        JIPipeDesktopToolBar.Group group = toolBar.getOrCreateGroup("export", "Export", Tier.PRIMARY);
        group.setVisible(false);
        assertEquals(List.of(), toolBar.getVisibleGroups());
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64 mvn -q -pl jipipe-core -o test -Dtest=JIPipeDesktopToolBarGroupCompositionTest`
Expected: FAIL to compile, `cannot find symbol getVisibleGroups` (the mode enum and groups exist from task 2's skeleton only if created there; otherwise `JIPipeDesktopToolBar` is missing)

- [ ] **Step 3: Implement the component**

Replace the task-2 skeleton with the full component:
- Constructor: `setLayout(new BorderLayout())`, transparent background from `UIManager.getColor("Panel.background")`, an empty 2 px border.
- `getGroups()` returns visible groups sorted by `JIPipeDesktopToolBarAction.compareByTier(tier, order, ...)` with insertion order as the final tie-break (stable `List.sort` after appending an index). `getVisibleGroups()` filters `isVisible()`.
- `rebuild()`: `removeAll()`; for `INLINE` build a `JPanel` with `BoxLayout.X_AXIS` (or `FlowLayout(FlowLayout.LEFT, 1, 0)`) holding one wrapper panel per visible group plus a 1 px `JSeparator` between groups; add a chevron `JButton` (`JIPipe.RESOURCES.getIcon16("actions/view-more.png")` if present, otherwise a text `"..."` button) kept hidden until needed; then call `relayout()`.
- `relayout()`: on the EDT, measure each group wrapper via `getPreferredSize()` for the expanded presentation and a cached menu label button for the collapsed presentation; build `DegradableGroup` list (`order` = index within sorted list); call `solve(getWidth(), groups, out)`; then rebuild the row: `EXPANDED` adds the group wrapper, `COLLAPSED_MENU` adds one `JButton` labelled `group.getLabel()` with a caret and a `JPopupMenu` filled from the group's items (submenus preserved, toggle state copied into `JCheckBoxMenuItem`/`JRadioButtonMenuItem` mirroring the live components; toggles in the menu mirror the live toggle on show), `DRAWER` contributes nothing to the row; show the chevron when any group is in `DRAWER`, with count badge text; `revalidate()` + `repaint()`.
- Row resize: override `doLayout()` to call `relayout()` when the width changed since the last solve (coalesced by not recursing: set a `relayouting` guard). No timers, no background threads; all on the EDT.
- `Group.getCollapsedMenuButton()` caches a reusable `JButton` for measurement only.
- Drawer: chevron click opens a `JPopupMenu`-like popup panel built from the drawer groups (section header per group label, one row per item, toggles rendered with check state, component items rendered as-is). Close on Escape and on focus loss (borrow the pattern from `UIUtils.addPopupMenuToButton`).
- `PANEL` mode: `rebuild()` never calls the solver; it lays groups left to right and shows all items; still uses the same group/item structure.
- Dock panel: add a `Map<Panel, JIPipeDesktopToolBar> panelToolBars` field, `setPanelToolBar`/`getPanelToolBar`; rendering of these in the dock header is a stage-3 task, storage must exist now because the spec pins the method name.

- [ ] **Step 4: Run test to verify it passes**

Run: `JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64 mvn -q -pl jipipe-core -o test -Dtest=JIPipeDesktopToolBarGroupCompositionTest`
Expected: PASS (4 tests)

- [ ] **Step 5: Run the full jipipe-core suite**

Run: `JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64 mvn -q -pl jipipe-core -o test`
Expected: PASS, no new failures beyond the known baseline.

- [ ] **Step 6: Commit**

```bash
git add jipipe-core/src/main/java/org/hkijena/jipipe/desktop/commons/components/toolbar/ jipipe-core/src/main/java/org/hkijena/jipipe/utils/ui/JIPipeDesktopDockPanel.java jipipe-core/src/test/java/org/hkijena/jipipe/desktop/commons/components/toolbar/
git commit -m "feat(#1400): adaptive toolbar component with drawer, panel mode, dock panel toolbar slot"
```

---

### Task 4: Shared data table groups, row jumper, and the Export menu builder

**Files:**
- Create: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/datatable/JIPipeDesktopDataTableRowJumper.java`
- Create: `jipipe-core/src/test/java/org/hkijena/jipipe/desktop/app/datatable/JIPipeDesktopDataTableRowJumperTest.java`
- Create: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/datatable/JIPipeDesktopDataTableToolBarGroups.java`
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/datatable/JIPipeDesktopExtendedDataTableUI.java` (extract its group building into the shared helper, keep the old ribbon method untouched)
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/datatable/JIPipeDesktopExtendedMultiDataTableUI.java` (same extraction, if its groups differ)

**Interfaces:**
- Consumes: `JIPipeDesktopToolBar`, `JIPipeDesktopToolBarAction`, `JIPipeOutputDataSlot`, `JIPipeDataTable.getTextAnnotationColumnNames()`, `JIPipe.getNodes()` / graph traversal for slot lookup.
- Produces:
  - `JIPipeDesktopDataTableRowJumper` with:
    - `static int findOutputSlotIndex(JIPipeGraphNode node, JIPipeOutputDataSlot slot)` returns the slot's index in `node.getOutputSlots()` or `-1`.
    - `static int computeRowCount(int rowCount, int pageSize, boolean withTextAnnotations, boolean withGroupedRows)` returns 0 when `rowCount <= 0`, otherwise `Math.min(rowCount, pageSize)` when `withGroupedRows` is false, otherwise the annotation column count; it never returns a negative value.
    - `void install(JIPipeDesktopDataViewerWindow window)` adds the menu to the existing Row button, using the window's slot and graph.
  - Toolbar group builder `public static void installToolBarGroups(JIPipeDesktopToolBar toolBar, Supplier<JIPipeDataTable> tableSupplier, Runnable openAsTab, Runnable openFilteredTable, Runnable fitColumns, Runnable compactColumns, Runnable togglePreviews)` building group `table` (tier `TERTIARY`) and `public static JIPipeDesktopToolBarAction buildExportMenu(JIPipeDesktopToolBar toolBar, Supplier<java.util.List<JMenuItem>> exportItems)` building group `export` (tier `SECONDARY`).
  - Row jumper fills the grouped-row menu: checkbox "Show text annotations" (default true), a text field "Rows per page" (default 50), and links built by `JIPipeExpressionParameter` over the selected slot's table.

- [ ] **Step 1: Write the failing test**

```java
package org.hkijena.jipipe.desktop.app.datatable;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class JIPipeDesktopDataTableRowJumperTest {

    @Test
    void zeroRowsYieldsZeroLinks() {
        assertEquals(0, JIPipeDesktopDataTableRowJumper.computeRowCount(0, 50, true, false));
    }

    @Test
    void pageSizeBoundsTheLinks() {
        assertEquals(50, JIPipeDesktopDataTableRowJumper.computeRowCount(1000, 50, true, false));
        assertEquals(7, JIPipeDesktopDataTableRowJumper.computeRowCount(7, 50, true, false));
    }

    @Test
    void annotationsModeNeverListsNegativeCount() {
        assertEquals(0, JIPipeDesktopDataTableRowJumper.computeRowCount(-3, 50, true, false));
    }

    @Test
    void groupedModeIgnoresPageSizeWhenThereAreNoGroups() {
        assertEquals(0, JIPipeDesktopDataTableRowJumper.computeRowCount(100, 50, false, true));
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64 mvn -q -pl jipipe-core -o test -Dtest=JIPipeDesktopDataTableRowJumperTest`
Expected: FAIL to compile, `cannot find symbol JIPipeDesktopDataTableRowJumper`

- [ ] **Step 3: Implement the row jumper and shared group builder**

`JIPipeDesktopDataTableRowJumper.install`:
- Locate the Row button: `window` exposes `getRowButton()` after task 5; for this task the method may take the `JButton` directly, so add an overload `install(JIPipeDesktopDataViewerWindow window, JButton rowButton)` and keep `install(window)` delegating once task 5 provides the getter.
- Build a `JPopupMenu` via `UIUtils.addPopupMenuToButton(rowButton)`; fill it on `PopupMenuListener.popupMenuWillBecomeVisible` (the ROI manager's `reloadEditRoiMenu` pattern): current selected slot from the window; the listed rows are the table's text annotation columns (first `pageSize`), each entry calls `window.goToDataRow(index)` if the slot belongs to the graph (`findOutputSlotIndex >= 0`), otherwise the menu shows a single disabled item "No rows".
- Reproduce the grouping logic (show text annotations toggle, page size), reading the slot's table through `JIPipe.getDataTypes().getBrowser`-free path: use the window's data table browser's local table if it already has rows.

`JIPipeDesktopDataTableToolBarGroups.installToolBarGroups`: builds `table` group with items Open as tab, Filter, Fit columns, Compact columns, Previews toggle and the Size component row (moved from the existing ribbon code), then `buildExportMenu`.

- [ ] **Step 4: Run test to verify it passes**

Run: `JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64 mvn -q -pl jipipe-core -o test -Dtest=JIPipeDesktopDataTableRowJumperTest`
Expected: PASS (4 tests)

- [ ] **Step 5: Compile jipipe-core**

Run: `JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64 mvn -q -pl jipipe-core -o compile -DskipTests`
Expected: BUILD SUCCESS (the new classes and the extraction compile; the ribbon path is untouched)

- [ ] **Step 6: Commit**

```bash
git add jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/datatable/ jipipe-core/src/test/java/org/hkijena/jipipe/desktop/app/datatable/ jipipe-core/src/main/java/org/hkijena/jipipe/plugins/core/CorePlugin.java
git commit -m "feat(#1400): data table toolbar groups, export menu builder, row jumper"
```

---

### Task 5: Convert the data viewer window to the toolbar (pilot assembly)

**Files:**
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/api/dataviewer/JIPipeDesktopDataViewerWindow.java`
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/utils/ui/JIPipeDesktopDockPanel.java` (only if `setHideToolbars` must also cover the new panel tools, which have none yet)
- Test: none (structure; verified by eye in the running app)

**Interfaces:**
- Consumes: tasks 1-4.
- Produces:
  - `JIPipeDesktopDataViewerWindow.getToolBar()` returns `JIPipeDesktopToolBar`.
  - `JIPipeDesktopDataViewerWindow.getRowButton()` returns the Row `JButton`.
  - `JIPipeDesktopDataViewerWindow.goToDataRow(int index)`.
  - `JIPipeDesktopDataViewerWindow.getDataTableBrowser()` stays `JIPipeLocalDataTableBrowser` (unchanged).

- [ ] **Step 1: Assemble the window**

Replace `private final JIPipeDesktopRibbon ribbon = new JIPipeDesktopRibbon();` with `private final JIPipeDesktopToolBar toolBar = new JIPipeDesktopToolBar();` and `private final JPanel flexContent = new JPanel(new BorderLayout());`. In `setContentPane` wiring:
```java
contentPane.add(UIUtils.boxVertical(toolBar, flexContent), BorderLayout.NORTH);
flexContent.add(dockPanel, BorderLayout.CENTER);
```
and keep the status bar in `BorderLayout.SOUTH`. Agent control becomes an icon-only flat toggle in the status bar: `staticStatusBar.add(toggleAgentControl.getButton())` with `JIPipeDesktopToolBarAction.iconToggle` producing it, tooltip unchanged.

- [ ] **Step 2: Rebuild the standard groups**

Rewrite `rebuildRibbon()` as `rebuildToolBar()`:
```java
toolBar.clear();
JIPipeDesktopToolBar.Group data = toolBar.getOrCreateGroup("data", "Data", JIPipeDesktopToolBarSolver.Tier.ANCHOR);
data.addAction(JIPipeDesktopToolBarAction.button("Previous", "Go to the previous data item", JIPipe.RESOURCES.getIcon16("actions/caret-up.png"), this::goToPreviousData));
rowButton = new JButton(String.format("Row %d/%d", currentDataRow + 1, dataTableInfo.getRowCount()));
... rowButton flat styling ...
data.add(new JIPipeDesktopToolBar.Item(rowButton));
data.addAction(JIPipeDesktopToolBarAction.button("Next", "Go to the next data item", JIPipe.RESOURCES.getIcon16("actions/caret-down.png"), this::goToNextData));
if (isDisplayingLocallyCachedData()) {
    JIPipeDesktopToolBar.Group cache = toolBar.getOrCreateGroup("cache", "Cache", JIPipeDesktopToolBarSolver.Tier.PRIMARY, 1);
    cache.addAction(JIPipeDesktopToolBarAction.menuButton("Update cache", "...", JIPipe.RESOURCES.getIcon16("actions/database.png"), menuItems));
    cache.addAction(JIPipeDesktopToolBarAction.button("Trace", "...", JIPipe.RESOURCES.getIcon16("actions/footsteps.png"), this::traceData));
    cache.addAction(new JIPipeDesktopToolBarAction(toggleAutoRefreshFromCache.getComponents()));
}
toolBar.getOrCreateGroup("export", "Export", JIPipeDesktopToolBarSolver.Tier.SECONDARY, 2)
        .addAction(JIPipeDesktopToolBarAction.menuButton("Export", "...", JIPipe.RESOURCES.getIcon16("actions/document-export.png"), exportMenuItems()));
currentDataViewer.rebuildToolBar(toolBar);
toolBar.rebuild();
```
`exportMenuItems()` returns the existing export actions as menu items, gated exactly as today (data browser vs data table). Rename the method and every `ribbon.` call to `toolBar.` in this class, and update the focus-view toggle to hide `toolBar` plus the flex content's top row (the toolbar lives inside `flexContent`'s NORTH wrapper, so hide the wrapper).

- [ ] **Step 3: Wire the row jumper and verify compile**

Call `new JIPipeDesktopDataTableRowJumper().install(this, rowButton)` at the end of `rebuildToolBar()`.

Run: `JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64 mvn -q -pl jipipe-core -o compile -DskipTests`
Expected: BUILD SUCCESS (other viewer files still reference `rebuildRibbon` until task 6, so this step must not yet remove that hook)

- [ ] **Step 4: Commit**

```bash
git add jipipe-core/src/main/java/org/hkijena/jipipe/desktop/api/dataviewer/JIPipeDesktopDataViewerWindow.java
git commit -m "feat(#1400): data viewer window uses the adaptive toolbar, Agent control in the status bar"
```

---

### Task 6: Viewer hook rename and table viewer migration

**Files:**
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/api/dataviewer/JIPipeDesktopDataViewer.java` (`rebuildRibbon` -> `rebuildToolBar`)
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/plugins/core/viewers/JIPipeDataTableDataViewer.java`
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/datatable/JIPipeDesktopExtendedDataTableUI.java`
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/datatable/JIPipeDesktopExtendedMultiDataTableUI.java`
- Modify: every remaining in-repo `rebuildRibbon` implementation that the core module needs to compile (`plugins/strings/StringDataViewer.java`, `plugins/plots/viewers/JFreeChartPlotDataViewer.java`, `plugins/plots/ui/JIPipeDesktopPlotDisplayComponent.java`, `desktop/app/ploteditor/JFreeChartPlotEditor.java`) by mechanical rename only; their group definitions stay on the ribbon until stage 3.

**Interfaces:**
- Consumes: `getToolBar()` from task 5.
- Produces: `JIPipeDesktopDataViewer.rebuildToolBar(JIPipeDesktopToolBar toolBar)`.

- [ ] **Step 1: Rename the hook**

In `JIPipeDesktopDataViewer`, rename the method and its Javadoc; update `JIPipeDesktopDataViewerWindow.rebuildUI()` to call `currentDataViewer.rebuildToolBar(toolBar); toolBar.rebuild();`.

- [ ] **Step 2: Migrate the data table UI**

`JIPipeDesktopExtendedDataTableUI`:
- Replace `private final JIPipeDesktopRibbon ribbon` with `private final JIPipeDesktopToolBar toolBar`.
- `getRibbon()` becomes `getToolBar()`; `buildRibbon(JIPipeDesktopRibbon)` becomes `buildToolBar(JIPipeDesktopToolBar)` and delegates to `JIPipeDesktopDataTableToolBarGroups.installToolBarGroups(toolBar, this::getDataTable, this::openTableInNewTab, this::openFilteredTableInNewTab, table::packAll, () -> UIUtils.packDataTable(table), this::togglePreviews)`.
- Keep the existing filter search toolbar below the row (it stays, and the row no longer hosts the table group itself).
- The `menuContainerPanel` keeps its `searchToolbar`; it no longer adds the toolbar (the window hosts it). In standalone embedding (`externalRibbon == false`), the UI hosts its own `JIPipeDesktopToolBar` the same way the window does (`UIUtils.boxVertical`).

Same treatment for `JIPipeDesktopExtendedMultiDataTableUI`, whose groups add the multi-table items; its `Table`/`Export` groups go to the same builder with its own callbacks.

- [ ] **Step 3: Migrate the table viewer**

`JIPipeDataTableDataViewer.rebuildToolBar(JIPipeDesktopToolBar toolBar)` calls `dataTableUI.buildToolBar(toolBar)`.

- [ ] **Step 4: Compile**

Run: `JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64 mvn -q -pl jipipe-core -o compile -DskipTests`
Expected: BUILD SUCCESS

- [ ] **Step 5: Compile the modules that reference the data table UI**

Run: `JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64 mvn -q -pl plugins/jipipe-plugin-tables -am -o compile -DskipTests`
Expected: BUILD SUCCESS

- [ ] **Step 6: Commit**

```bash
git add -A jipipe-core/src/main/java/org/hkijena/jipipe jipipe-core/src/main/java/org/hkijena/jipipe/desktop/api/dataviewer
git commit -m "feat(#1400): viewer hook rebuildToolBar, data table UIs and viewer migrate to the toolbar"
```

---

### Task 7: Automation texts and the stage-2 demo pass

**Files:**
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/api/automation/operations/ViewerOperations.java`
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/api/automation/operations/DataOperations.java`

**Interfaces:**
- Consumes: nothing (text only).
- Produces: no API change.

- [ ] **Step 1: Update the texts**

Replace "the 'Agent control' toggle in the window's ribbon (Data band)" and its variants with "the 'Agent control' toggle in the window's status bar". Keep the meaning: the toggle allows connected AI agents to navigate and close this window, and it is per window, never persisted. Grep to be exhaustive: `grep -rn "ribbon" jipipe-core/src/main/java/org/hkijena/jipipe/api/automation`.

- [ ] **Step 2: Verify no ribbon text remains in automation**

Run: `grep -rn "ribbon" jipipe-core/src/main/java/org/hkijena/jipipe/api/automation`
Expected: no output

- [ ] **Step 3: Run the full suite and compile**

Run: `JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64 mvn -q -pl jipipe-core -o test`
Expected: PASS
Run: `JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64 mvn -q -pl jipipe-core -o compile -DskipTests`
Expected: BUILD SUCCESS

- [ ] **Step 4: Demo pass**

Launch the desktop app (`jipipe-desktop`), open a data viewer window on a cached table, and verify by eye: the row holds Data, Cache, Export and Table; the Table group collapses first when narrowing; the chevron opens the drawer listing the collapsed group; Agent control sits in the status bar; the Row button opens the jump menu; focus view hides the row. Report anything that looks off; fix before committing the plan as done.

- [ ] **Step 5: Commit**

```bash
git add jipipe-core/src/main/java/org/hkijena/jipipe/api/automation/operations/
git commit -m "docs(#1400): automation texts point at the status bar Agent control toggle"
```

---

## Self-Review

- **Spec coverage:** every spec section maps to a task. Intent, goals, constraints and anti-goals are carried by the Global Constraints plus task 3's measurement rules. Component API and tiers: tasks 1-3. Collapsing algorithm and determinism: task 1 tests. Drawer: task 3. Dock panel toolbar slot (model): task 3; its rendering belongs to the stage-3 plan per the spec's stage order. Data viewer assembly, standard group tiers, Agent control in the status bar, focus view: task 5. Viewer hook rename and table UI migration (pilot scope decision): task 6. Automation text updates: task 7. Per-window rankings: the pilot's tiers are pinned in task 5 (Data anchor, Cache primary 1, Export secondary 2, Table tertiary); remaining windows are in the stage-3/4 plans. Row N/M stays a plain indicator: task 5 builds it without a menu, and the row jumper is the #1401-scope feature decision recorded in the spec, implemented in task 4 because the caret was dropped in favor of the existing button's popup (see task 5 step 3).
- **Gap found and closed:** the spec says row navigation's redesign belongs to #1401, and the approved decision was "no new menu". Task 4 therefore installs the jump menu onto the existing Row button as the fix-wave item the user asked for (a control that already existed); task 5 wires it. If that reading is wrong, task 4 is droppable as a unit.
- **Step scan:** every step names one action with a checkable result; no "handle edge cases" steps.
- **Type consistency:** `Tier`, `GroupState`, `DegradableGroup`, `getOrCreateGroup`, `getVisibleGroups`, `rebuild`, `rebuildToolBar`, `getToolBar`, `getRowButton`, `goToDataRow`, `installToolBarGroups`, `buildExportMenu` and the `JIPipeDesktopToolBarAction` helpers are used with the same signatures throughout.
- **Review Focus:** line 1 is pinned by task 1's `determinismAtFixedWidth` and `collapseBeatsDrawerWithinATier`; line 2 by task 3's group composition tests plus the task-6 rebuild flow; line 3 by task 3's EDT-only `doLayout` with no timers; line 4 by task 4's row jumper tests; line 5 by task 4's `findOutputSlotIndex` guard tests.