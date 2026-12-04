# Graph editor dynamic toolbar Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Port the graph editor toolbar onto the adaptive `JIPipeDesktopToolBar` (#1400 API) so it degrades per group at narrow widths, keeping the tools left and the zoom/edit/view cluster right-aligned via a new right-alignment API.

**Architecture:** Two small toolbar API additions (right-aligned groups with a glue run split; a popup refill hook for collapsed/drawer mirrors), then the port of `JIPipeDesktopGraphEditorUI` from the raw `JToolBar` to managed groups/actions. The solver is untouched.

**Tech Stack:** Java 21, Swing, JUnit 5 (jipipe-core), Maven.

**Spec:** `docs/superpowers/specs/2026-12-04-graph-editor-dynamic-toolbar-design.md` (implements work item #1433; toolbar component rules from `docs/superpowers/specs/2026-11-29-dynamic-toolbar-design.md`).

## Global Constraints

- Flat design stays (user ruling 2026-12-04); no island adoption on this host.
- Group IDs are stable string literals: `tools`, `context`, `zoom`, `edit`, `view`.
- Managed types only: the editor adds items exclusively via `JIPipeDesktopToolBarAction` factories; no raw `Item`/component adds.
- No em or en dashes anywhere (code, comments, copy).
- No hardcoded text-derived sizes; icons and the 25x25 flat convention come from the factories.
- `rebuild()` runs on the EDT only; the editor never observes toolbar children.
- No new Swing structure tests; the two API additions get pure/headless unit tests (test policy).
- Commits: `feat(#1433): ...`, `test(#1433): ...` on branch `1433-graph-editor-dynamic-toolbar`.
- Maven may exceed 120s on this workspace: run build/test commands with a generous timeout (300000 ms+) or in the background.

## Review Focus

Inputs the spec implies that no task's test exercises; a reasonable person expects the row to survive these:

1. **Editor without a history journal** (e.g. `JIPipeDesktopRunSingleAlgorithmSettingsPanelIOEditor`): no `edit` group exists; the row must compose and right-align without it. Verified by eye (construction-time conditional; pinned indirectly by the partition test's independence from group count).
2. **Selection changes while a popup is open**: `updateContextToolbar()` rebuilds; the toolbar's `openPopupMenu` tracking must close the popup before recomposition (existing contract, no reparent exception). Verified by eye.
3. **Compartments flavor**: `RewireGraphEditorTool.supports()` returns false there, so the `tools` group is smaller; right alignment and degrade order must not depend on the tool count. Verified by eye.
4. **Templates added via "Manage layouts" while the `view` group is collapsed**: the collapsed mirror must show the new template (pinned by the refill-hook test, Task 2).
5. **No selection at startup**: the `context` group is hidden; no empty menu button and no leading separator may appear (pinned by composition logic; verified by eye).

---

### Task 1: Right-aligned groups with the glue run split

**Files:**
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/commons/components/toolbar/JIPipeDesktopToolBar.java`
- Test: `jipipe-core/src/test/java/org/hkijena/jipipe/desktop/commons/components/toolbar/JIPipeDesktopToolBarRightAlignmentTest.java` (new)

**Interfaces:**
- Consumes: existing `Group`, `getVisibleGroups()` (flat `(tier, order, insertion)` sort), INLINE `relayout()` composition.
- Produces: `Group.setRightAligned(boolean)` / `isRightAligned()`; nested `record Runs(List<Group> left, List<Group> right)`; `static Runs partitionRuns(List<Group> onRowGroups)`; private static `Component createRowGlue()`. Task 3 consumes `setRightAligned`.

- [ ] **Step 1: Write the failing test**

```java
package org.hkijena.jipipe.desktop.commons.components.toolbar;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.hkijena.jipipe.desktop.commons.components.toolbar.JIPipeDesktopToolBarSolver.Tier;
import static org.junit.jupiter.api.Assertions.*;

/** Tests the right-aligned run split of the adaptive toolbar (work item #1433). */
class JIPipeDesktopToolBarRightAlignmentTest {

    @Test
    void partitionSplitsTheFlatOrderIntoTheTwoRuns() {
        JIPipeDesktopToolBar toolBar = new JIPipeDesktopToolBar(JIPipeDesktopToolBar.Mode.INLINE);
        toolBar.getOrCreateGroup("tools", "Tools", Tier.ANCHOR, 0);
        toolBar.getOrCreateGroup("context", "Selection", Tier.TERTIARY, 0);
        toolBar.getOrCreateGroup("zoom", "Zoom", Tier.PRIMARY, 0).setRightAligned(true);
        toolBar.getOrCreateGroup("edit", "Edit", Tier.PRIMARY, 1).setRightAligned(true);
        toolBar.getOrCreateGroup("view", "View", Tier.SECONDARY, 0).setRightAligned(true);

        List<JIPipeDesktopToolBar.Group> flat = toolBar.getVisibleGroups();
        assertEquals(List.of("tools", "zoom", "edit", "view", "context"),
                flat.stream().map(JIPipeDesktopToolBar.Group::getId).toList());

        JIPipeDesktopToolBar.Runs runs = JIPipeDesktopToolBar.partitionRuns(flat);
        assertEquals(List.of("tools", "context"), runs.left().stream().map(JIPipeDesktopToolBar.Group::getId).toList());
        assertEquals(List.of("zoom", "edit", "view"), runs.right().stream().map(JIPipeDesktopToolBar.Group::getId).toList());
    }

    @Test
    void partitionYieldsAnEmptyCounterpartForASingleRun() {
        JIPipeDesktopToolBar toolBar = new JIPipeDesktopToolBar(JIPipeDesktopToolBar.Mode.INLINE);
        toolBar.getOrCreateGroup("a", "A", Tier.PRIMARY).setRightAligned(true);
        toolBar.getOrCreateGroup("b", "B", Tier.SECONDARY).setRightAligned(true);

        JIPipeDesktopToolBar.Runs runs = JIPipeDesktopToolBar.partitionRuns(toolBar.getVisibleGroups());
        assertTrue(runs.left().isEmpty());
        assertEquals(List.of("a", "b"), runs.right().stream().map(JIPipeDesktopToolBar.Group::getId).toList());
    }
}
```

- [ ] **Step 2: Run the test to verify it fails**

Run: `mvn -pl jipipe-core test -Dtest=JIPipeDesktopToolBarRightAlignmentTest` (timeout 300000)
Expected: COMPILATION ERROR (`setRightAligned` / `partitionRuns` / `Runs` missing).

- [ ] **Step 3: Implement in `JIPipeDesktopToolBar.java`**

- `Group`: field `private boolean rightAligned;` with `isRightAligned()`/`setRightAligned(boolean)`; Javadoc states: right-aligned groups compose into the right run of the INLINE row (a glue is inserted between the runs), the flag takes effect on the next `rebuild()`, and PANEL mode ignores it.
- Nested `public record Runs(List<Group> left, List<Group> right) {}` and:

```java
/**
 * Partitions the on-row groups into the left and right runs of the right-aligned
 * composition, preserving the flat (tier, order, insertion) order within each run.
 * Pure: the solver is unaffected (the glue between the runs contributes no width).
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
```

- `relayout()`: replace the flat composition loop (the `switch (states[i])` block over `visibleGroups`) with: partition the on-row indexes into `leftRun`/`rightRun` via `partitionRuns` semantics; compose the left run, then the right run. Within a run, keep the existing per-entry spacing (`if (rowPanel.getComponentCount() > 0) add(design.createGroupSpacing(this))`). Insert the glue between the runs exactly when both runs are non-empty: track a `glueNext` flag set after the left run; when set, the next entry adds `createRowGlue()` instead of the spacing. Chevron logic unchanged (appended last).
- Add `private static Component createRowGlue()` returning `Box.createHorizontalGlue()` (zero preferred width, so the solver's fit math is unchanged; fresh instance per compose like the separators).

- [ ] **Step 4: Run the test to verify it passes**

Run: `mvn -pl jipipe-core test -Dtest=JIPipeDesktopToolBarRightAlignmentTest` (timeout 300000)
Expected: PASS (2 tests).

- [ ] **Step 5: Run the existing toolbar tests**

Run: `mvn -pl jipipe-core test -Dtest='JIPipeDesktopToolBar*'` (timeout 300000)
Expected: PASS (no regression in solver/menu/design/tier tests).

- [ ] **Step 6: Commit**

```bash
git add jipipe-core/src/main/java/org/hkijena/jipipe/desktop/commons/components/toolbar/JIPipeDesktopToolBar.java jipipe-core/src/test/java/org/hkijena/jipipe/desktop/commons/components/toolbar/JIPipeDesktopToolBarRightAlignmentTest.java
git commit -m "feat(#1433): right-aligned toolbar groups with the glue run split"
```

### Task 2: Popup refill hook for collapsed and drawer mirrors

**Files:**
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/commons/components/toolbar/JIPipeDesktopToolBarAction.java`
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/commons/components/toolbar/JIPipeDesktopToolBarMenus.java`
- Test: `jipipe-core/src/test/java/org/hkijena/jipipe/desktop/commons/components/toolbar/JIPipeDesktopToolBarMenusTest.java` (add one test)

**Interfaces:**
- Consumes: `JIPipeDesktopToolBarMenus.addGroupRows` (package-private, same package), `JIPipeDesktopToolBarAction.getPopupMenu()`.
- Produces: `JIPipeDesktopToolBarAction.setPopupRefill(Runnable)` (public) and package-private `runPopupRefill()`. Task 3 consumes `setPopupRefill` for the layout menu.

- [ ] **Step 1: Write the failing test** (append to `JIPipeDesktopToolBarMenusTest`)

```java
@Test
void collapsedMenuRunsThePopupRefillHookBeforeMirroring() {
    JIPipeDesktopToolBar toolBar = new JIPipeDesktopToolBar(JIPipeDesktopToolBar.Mode.INLINE);
    JIPipeDesktopToolBar.Group group = toolBar.getOrCreateGroup("layout", "Layout", Tier.SECONDARY);
    JIPipeDesktopToolBarAction action = JIPipeDesktopToolBarAction.menuButton("Layout", "Layout", null);
    group.addAction(action);

    AtomicInteger refills = new AtomicInteger();
    action.setPopupRefill(() -> {
        refills.incrementAndGet();
        action.getPopupMenu().add(new JMenuItem("Template " + refills.get()));
    });

    JPopupMenu menu = new JPopupMenu();
    JIPipeDesktopToolBarMenus.fillCollapsedMenu(menu, group);

    // The hook ran exactly once before the rows were read; the mirror is a submenu of the
    // refilled rows (without the hook an empty popup would mirror as a plain button row)
    assertEquals(1, refills.get());
    assertGroupHeader(menu, "Layout");
    assertEquals(2, menu.getComponentCount());
    JMenu subMenu = (JMenu) menu.getComponent(1);
    assertEquals(1, subMenu.getPopupMenu().getComponentCount());
    assertEquals("Template 1", ((JMenuItem) subMenu.getPopupMenu().getComponent(0)).getText());
}
```

- [ ] **Step 2: Run the test to verify it fails**

Run: `mvn -pl jipipe-core test -Dtest=JIPipeDesktopToolBarMenusTest#collapsedMenuRunsThePopupRefillHookBeforeMirroring` (timeout 300000)
Expected: COMPILATION ERROR (`setPopupRefill` missing).

- [ ] **Step 3: Implement**

- `JIPipeDesktopToolBarAction`: field `private Runnable popupRefill;` with public `setPopupRefill(Runnable)` (Javadoc: runs when the action's rows are mirrored into a collapsed-menu or drawer popup, so the mirror is as fresh as the expanded popup; the host's own show-time listener stays responsible for the expanded popup) and package-private `void runPopupRefill() { if (popupRefill != null) popupRefill.run(); }`.
- `JIPipeDesktopToolBarMenus.addGroupRows`: at the top of the item loop, before the `hasRows` check, run the hook:

```java
for (JIPipeDesktopToolBar.Item item : group.getItems()) {
    // The refill hook runs before the rows are read, so a collapsed-menu or drawer
    // mirror is as fresh as the expanded popup (the layout menu's template list)
    if (item instanceof JIPipeDesktopToolBarAction action) {
        action.runPopupRefill();
    }
    ...
}
```

- [ ] **Step 4: Run the test to verify it passes**

Run: `mvn -pl jipipe-core test -Dtest=JIPipeDesktopToolBarMenusTest` (timeout 300000)
Expected: PASS (new test and all existing menu tests).

- [ ] **Step 5: Commit**

```bash
git add jipipe-core/src/main/java/org/hkijena/jipipe/desktop/commons/components/toolbar/JIPipeDesktopToolBarAction.java jipipe-core/src/main/java/org/hkijena/jipipe/desktop/commons/components/toolbar/JIPipeDesktopToolBarMenus.java jipipe-core/src/test/java/org/hkijena/jipipe/desktop/commons/components/toolbar/JIPipeDesktopToolBarMenusTest.java
git commit -m "feat(#1433): popup refill hook for collapsed-menu and drawer mirrors"
```

### Task 3: Port `JIPipeDesktopGraphEditorUI` onto the dynamic toolbar

**Files:**
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/grapheditor/commons/JIPipeDesktopGraphEditorUI.java`

**Interfaces:**
- Consumes: Task 1 `Group.setRightAligned`, Task 2 `setPopupRefill`; existing `GraphCanvasZoomBinding`, `toolToggles`, `mapToggle`, `shortcutVariantsText`, `TOOL_SHORTCUT_IDS`, `getHistoryJournal()`.
- Produces: no API change (the `toolBar` field stays private with no accessor; flavors and tests do not touch it).

Pinned values (from the spec's group table):

| group id | label | tier, order | right-aligned | contents |
|---|---|---|---|---|
| `tools` | Tools | ANCHOR, 0 | no | toggleable tools, category+priority order |
| `context` | Selection | TERTIARY, 0 | no | context action buttons, group hidden when empty |
| `zoom` | Zoom | PRIMARY, 0 | yes | the existing zoom control |
| `edit` | Edit | PRIMARY, 1 | yes | undo, redo (only when `getHistoryJournal() != null`) |
| `view` | View | SECONDARY, 0 | yes | center-view action tool, layout menu, snapshot menu, map toggle |

- [ ] **Step 1: Swap the field and imports**

- Line 141: `private final JToolBar toolBar = new JToolBar();` becomes `private final JIPipeDesktopToolBar toolBar = new JIPipeDesktopToolBar();` (INLINE mode, flat design default).
- Add imports: `org.hkijena.jipipe.desktop.commons.components.toolbar.JIPipeDesktopToolBar`, `...toolbar.JIPipeDesktopToolBarAction`, static `...toolbar.JIPipeDesktopToolBarSolver.Tier`. Remove imports that become unused (e.g. `JToolBar` if nothing else in the file uses it; let the compiler list them).
- Delete line 606 `toolBar.setFloatable(false);` (the field is a `JPanel` now).

- [ ] **Step 2: Replace the toolbar construction in `initialize()`**

Replace lines 660-667 (`initializeEditingToolbar(...)` twice, the separators, `contextToolbarInsertLocation = ...`, the glue, `initializeCommonToolbar()`) with a single `initializeToolBar();` call at the same position (after the dock panel registration, so `floatingMapPanel` exists for the map toggle).

- [ ] **Step 3: Write the new methods (replacing the old ones)**

Delete `initializeCommonToolbar` (714-743), `initializeCommonToolbarLayout` (745-804), `initializeCommonToolbarExport` (886-902), `initializeCommonToolbarZoom` (904-908), `initializeEditingToolbar` (990-1029), and the fields `contextToolbarButtons` (143) and `contextToolbarInsertLocation` (225). Keep `GraphCanvasZoomBinding` as-is.

Add `collectTools` (the tool-collection half of the old `initializeEditingToolbar`, returning the sorted list instead of adding buttons):

```java
private List<JIPipeDesktopGraphEditorTool> collectTools(Class<? extends JIPipeDesktopGraphEditorTool> baseClass) {
    // identical body to initializeEditingToolbar lines 991-1003 up to and including
    // tools.addAll(newTools), ending with: return newTools;
}
```

Add `initializeToolBar()` - the body pins every value:

```java
private void initializeToolBar() {
    JIPipeDesktopToolBar.Group toolsGroup = toolBar.getOrCreateGroup("tools", "Tools", Tier.ANCHOR, 0);
    for (JIPipeDesktopGraphEditorTool tool : collectTools(JIPipeDesktopToggleableGraphEditorTool.class)) {
        JIPipeDesktopToolBarAction action = JIPipeDesktopToolBarAction.toggle(tool.getName(),
                TooltipUtils.createTooltipWithShortcutText(tool.getName(), tool.getTooltip(),
                        shortcutVariantsText(TOOL_SHORTCUT_IDS.get(tool.getClass()))),
                tool.getIcon(), false, button -> selectTool(tool));
        toolToggles.put((JIPipeDesktopToggleableGraphEditorTool) tool, (JToggleButton) action.getFirstComponent());
        toolsGroup.addAction(action);
    }

    JIPipeDesktopToolBar.Group contextGroup = toolBar.getOrCreateGroup("context", "Selection", Tier.TERTIARY, 0);
    contextGroup.setVisible(false); // rebuilt by updateContextToolbar() on selection changes

    JIPipeDesktopToolBar.Group zoomGroup = toolBar.getOrCreateGroup("zoom", "Zoom", Tier.PRIMARY, 0);
    zoomGroup.setRightAligned(true);
    zoomGroup.addAction(JIPipeDesktopToolBarAction.zoomControl(new JIPipeDesktopZoomControlUI(new GraphCanvasZoomBinding())));

    if (getHistoryJournal() != null) {
        JIPipeDesktopToolBar.Group editGroup = toolBar.getOrCreateGroup("edit", "Edit", Tier.PRIMARY, 1);
        editGroup.setRightAligned(true);
        editGroup.addAction(JIPipeDesktopToolBarAction.button("Undo",
                TooltipUtils.createTooltipWithShortcutText("Undo", null, shortcutVariantsText(JIPipeShortcutActions.EDITOR_UNDO.id())),
                JIPipe.RESOURCES.getIcon16("actions/undo.png"), this::undo));
        editGroup.addAction(JIPipeDesktopToolBarAction.button("Redo",
                TooltipUtils.createTooltipWithShortcutText("Redo", null, shortcutVariantsText(JIPipeShortcutActions.EDITOR_REDO.id())),
                JIPipe.RESOURCES.getIcon16("actions/edit-redo.png"), this::redo));
    }

    JIPipeDesktopToolBar.Group viewGroup = toolBar.getOrCreateGroup("view", "View", Tier.SECONDARY, 0);
    viewGroup.setRightAligned(true);
    for (JIPipeDesktopGraphEditorTool tool : collectTools(JIPipeDesktopActionGraphEditorTool.class)) {
        viewGroup.addAction(JIPipeDesktopToolBarAction.button(tool.getName(),
                TooltipUtils.createTooltipWithShortcutText(tool.getName(), tool.getTooltip(),
                        shortcutVariantsText(TOOL_SHORTCUT_IDS.get(tool.getClass()))),
                tool.getIcon(), () -> selectTool(tool)));
    }
    viewGroup.addAction(createLayoutMenuAction());
    viewGroup.addAction(createSnapshotMenuAction());
    JIPipeDesktopToolBarAction mapAction = JIPipeDesktopToolBarAction.toggle("Show map", "Show or hide the floating map",
            JIPipe.RESOURCES.getIcon16("actions/map.png"), false, button -> setMapVisible(button.isSelected()));
    mapToggle = (JToggleButton) mapAction.getFirstComponent();
    viewGroup.addAction(mapAction);

    toolBar.rebuild();
}
```

Add the two menu actions (labels "Layout"/"Snapshot" title their popup headers per UX round 8; both buttons had no tooltip before, the label doubles as it):

```java
private JIPipeDesktopToolBarAction createLayoutMenuAction() {
    JIPipeDesktopToolBarAction action = JIPipeDesktopToolBarAction.menuButton("Layout", "Layout",
            JIPipe.RESOURCES.getIcon16("actions/sidebar.png"));
    Runnable refill = () -> fillLayoutMenu(action.getPopupMenu());
    action.getPopupMenu().addPopupMenuListener(new PopupMenuListener() {
        @Override public void popupMenuWillBecomeVisible(PopupMenuEvent e) { refill.run(); }
        @Override public void popupMenuWillBecomeInvisible(PopupMenuEvent e) { }
        @Override public void popupMenuCanceled(PopupMenuEvent e) { }
    });
    action.setPopupRefill(refill);
    return action;
}

private void fillLayoutMenu(JPopupMenu layoutMenu) {
    // the exact body of the old reloadable supplier (initializeCommonToolbarLayout
    // lines 754-802): Reset layout, the dock state templates, Save/Manage layouts,
    // Auto-layout all nodes, and the two layout-on-connect checkboxes. Unchanged.
}

private JIPipeDesktopToolBarAction createSnapshotMenuAction() {
    return JIPipeDesktopToolBarAction.menuButton("Snapshot", "Snapshot",
            JIPipe.RESOURCES.getIcon16("actions/camera.png"),
            snapshotItem("Copy snapshot to clipboard", "actions/edit-copy.png", this::createScreenshotClipboard),
            snapshotItem("Export as *.png", "actions/viewimage.png", this::createScreenshotPNG),
            snapshotItem("Export as *.svg", "actions/viewimage.png", this::createScreenshotSVG));
}
```

(`snapshotItem` is a 3-line local helper building the `JMenuItem` exactly as the old `initializeCommonToolbarExport` did - text, icon, `addActionListener(e -> runnable.run())`; or inline the three items.)

- [ ] **Step 4: Rewrite `updateContextToolbar()`**

Replace lines 1354-1378:

```java
public void updateContextToolbar() {
    JIPipeDesktopToolBar.Group contextGroup = toolBar.getGroup("context");
    if (contextGroup == null) {
        return; // initializeToolBar() has not run yet
    }
    contextGroup.clear();
    Set<JIPipeDesktopGraphInteractiveObjectUI> selection = getSelectionManager().getSelection();
    boolean any = false;
    for (GraphInteractiveObjectUIContextAction contextAction : canvasUI.getContextActions()) {
        if (contextAction != null && contextAction.isDisplayedInToolbar() && contextAction.matches(selection)) {
            contextGroup.addAction(JIPipeDesktopToolBarAction.button(contextAction.getName(),
                    TooltipUtils.createTooltipWithShortcutText(contextAction.getName(), contextAction.getDescription(),
                            shortcutVariantsText(contextAction.getShortcutActionId())),
                    contextAction.getIcon(), () -> {
                        contextAction.run(canvasUI, selection);
                        if (contextAction.isDisplayedInToolbar()) {
                            updateContextToolbar();
                        }
                    }));
            any = true;
        }
    }
    contextGroup.setVisible(any);
    toolBar.rebuild();
}
```

- [ ] **Step 5: Compile**

Run: `mvn -pl jipipe-core compile` (timeout 300000; background if it exceeds the timeout)
Expected: BUILD SUCCESS; fix any unused-import or signature residue it reports.

- [ ] **Step 6: Commit**

```bash
git add jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/grapheditor/commons/JIPipeDesktopGraphEditorUI.java
git commit -m "feat(#1433): port the graph editor toolbar onto the dynamic toolbar"
```

### Task 4: Full verification and deferred-minors sweep

**Files:** none new; residue fixes only.

- [ ] **Step 1: Run the toolbar test suite and compile the module tree**

Run: `mvn -pl jipipe-core test -Dtest='JIPipeDesktopToolBar*'` (timeout 300000)
Expected: PASS (all toolbar tests including the two new ones).

Run: `mvn -pl jipipe-core compile` (timeout 300000)
Expected: BUILD SUCCESS.

- [ ] **Step 2: Deferred-minors check (mandatory before merge per policy 2026-12-04)**

Review the deferred-minors list maintained in this section during implementation; resolve every entry now or move it to a tracked issue with a stated reason.

**Deferred minors:** (none at plan time; append during implementation with a one-line status each)

- [ ] **Step 3: Report for the eye pass**

Hand the branch to the user for the by-eye verification listed in the spec (ample width two clusters with the right cluster at the right edge; narrow width degrade order context, view, edit, zoom; collapsed popups, drawer, selection changes, tool switching, map toggle, zoom). No merge before the eye pass.
