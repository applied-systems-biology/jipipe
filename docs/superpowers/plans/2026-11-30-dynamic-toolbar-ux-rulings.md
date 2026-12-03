# Dynamic toolbar UX round 2 Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Implement the four UX rulings from the 2026-11-30 work item comment on the existing adaptive toolbar: managed types only, icon-only inline actions, menu-only groups, and a definite bar height.

**Architecture:** All four rulings land in the toolbar package (`org.hkijena.jipipe.desktop.commons.components.toolbar`): the pure solver gains a menu-only concept (unit-tested), the toolbar component gains the managed-type API, label-as-data rendering, and height normalization. Consumers then migrate: first core windows, then plugins, and finally the raw-component path is closed. Behavior parity is kept everywhere: same actions, tooltips, icons, visibility conditions.

**Tech Stack:** Java 21, Swing, Maven multi-module, JUnit 5.

**Spec:** `docs/superpowers/specs/2026-11-29-dynamic-toolbar-design.md` (section "UX rulings round 2 (2026-11-30, binding amendments)"); mockups: `docs/superpowers/mockups/2026-11-30-dynamic-toolbar-ux/01-ux-rulings.html`; round-1 context: `docs/superpowers/plans/2026-11-29-dynamic-toolbar-completion.md`.

## Global Constraints

- Java 21; offline Maven from the repo root: `JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64 mvn -q -pl <modules> -o ...`
- Full reactor compile before each commit that touches plugins: `JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64 mvn -q -o compile -DskipTests` (timeout 600000 ms, never abort mid-run)
- Core suite baseline: `mvn -q -pl jipipe-core -o test` = 2337 run, 0 failures, 2 pre-existing skips; the enforcer output about ACP package-info classes is pre-existing and non-fatal
- No em or en dashes anywhere (code, comments, strings, docs); plain hyphens only
- Never hardcode text-derived sizes; heights derive from measurement (fixed pixel values are allowed only as pure gaps: padding, gaps, caret spacing)
- No Swing structure tests: the human partner verifies the rendered UI by eye. Tests cover the pure solver and the peer-free managed-presentation contracts only
- Stable string literal IDs (group IDs are already literals; do not derive new ones from code)
- Behavior parity: every migrated operation keeps action, tooltip, icon, and visibility condition
- Branch: `1400-dynamic-toolbar`; commit style `feat(#1400): ...` / `refactor(#1400): ...`

## Review Focus

The five failure modes most likely to bite a user, each pinned where a test can pin it:

1. **An action whose icon fails to load goes invisible.** Icon-only rendering must fall back to showing the label text when a factory call receives a null icon. Test in Task 3.
2. **A managed control taller than the reference set clips.** The standard control height must be the maximum over the reference set (combo box and spinner included), so normalization centers instead of clipping. Test in Task 3.
3. **A menu-only group expands, or an anchor menu-only group reaches the drawer.** Solver tests in Task 1.
4. **Popup rows lose their names.** Popup mirroring must prefer the wrapper label over the button text (which is now null for icon-only buttons); the drawer and collapsed menus keep labels. Eye-verified (no Swing structure test); reviewers check `JIPipeDesktopToolBarMenus.displayText` handling explicitly.
5. **The row jump menu on the Row N/M indicator breaks.** The managed indicator must stay a `JButton` so `JIPipeDesktopDataTableRowJumper` can attach its popup. Eye-verified; reviewers check `getRowButton()` still returns the live button.

---

### Task 1: Solver menu-only support

**Files:**
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/commons/components/toolbar/JIPipeDesktopToolBarSolver.java`
- Test: `jipipe-core/src/test/java/org/hkijena/jipipe/desktop/commons/components/toolbar/JIPipeDesktopToolBarSolverTest.java`

**Interfaces:**
- Consumes: nothing new.
- Produces: `DegradableGroup(Tier tier, int order, int expandedWidth, int collapsedMenuWidth, boolean menuOnly)` (record gains the fifth component; all existing constructions update). Menu-only semantics: a menu-only group starts at `COLLAPSED_MENU`, never becomes `EXPANDED`, and degrades to `DRAWER` under the existing victim selection; an `ANCHOR` menu-only group stays `COLLAPSED_MENU` even at overflow.

- [ ] **Step 1: Write the failing tests** in `JIPipeDesktopToolBarSolverTest` (match the file's existing style; the `groups(int...)` helper gains a menu-only variant):

```java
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
```

Update every existing `new DegradableGroup(` call in the test file to the five-argument form (`false` as the last argument).

- [ ] **Step 2: Run the tests to verify they fail**

Run: `JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64 mvn -q -pl jipipe-core -o test -Dtest=JIPipeDesktopToolBarSolverTest`
Expected: COMPILATION ERROR (record has four components) before the change, then assertion failures after adding the field but before the solve change.

- [ ] **Step 3: Implement menu-only in the solver**

Add `boolean menuOnly` as the fifth record component. In `solve`: initialize `out[i] = groups.get(i).menuOnly() ? GroupState.COLLAPSED_MENU : GroupState.EXPANDED`. `canDegrade` keeps its current logic (menu-only groups at `COLLAPSED_MENU` degrade to `DRAWER`; anchors never degrade). The dead-end revert restores the menu-only initial states instead of all-`EXPANDED` (a menu-only group reverts to `COLLAPSED_MENU`; the "reverts out to EXPANDED" javadoc wording updates accordingly). Update the class and record Javadoc.

- [ ] **Step 4: Run the tests to verify they pass**

Run: `JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64 mvn -q -pl jipipe-core -o test -Dtest=JIPipeDesktopToolBarSolverTest`
Expected: PASS (all tests, old and new)

- [ ] **Step 5: Commit**

```bash
git add jipipe-core/src/main/java/org/hkijena/jipipe/desktop/commons/components/toolbar/JIPipeDesktopToolBarSolver.java jipipe-core/src/test/java/org/hkijena/jipipe/desktop/commons/components/toolbar/JIPipeDesktopToolBarSolverTest.java
git commit -m "feat(#1400): solver supports menu-only groups"
```

### Task 2: Toolbar plumbing for menu-only groups

**Files:**
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/commons/components/toolbar/JIPipeDesktopToolBar.java`
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/commons/components/toolbar/JIPipeDesktopToolBarMenus.java`

**Interfaces:**
- Consumes: `DegradableGroup(..., boolean menuOnly)` from Task 1.
- Produces: `JIPipeDesktopToolBar.Group.setMenuOnly(boolean)` and `Group.isMenuOnly()`. In INLINE mode a menu-only group renders as the collapsed menu button regardless of width; in PANEL mode it renders as the same collapsed button (with its popup wired like INLINE's) instead of the expanded wrapper. Collapsed-menu popup of a menu-only group: an item that owns a popup menu contributes its rows directly (no nested submenu); sibling items mirror as rows; toggles keep check rows; combo boxes disassemble as today.

- [ ] **Step 1: Add the flag and the INLINE wiring**

In `Group`: add `private boolean menuOnly;`, `setMenuOnly(boolean)`, `isMenuOnly()` with Javadoc stating the contract (never expands; degrades to the drawer only). In `relayout()`: pass `group.isMenuOnly()` into the `DegradableGroup` construction. No solver call changes otherwise.

- [ ] **Step 2: PANEL mode renders the collapsed button**

In `rebuild()` (PANEL branch): when `group.isMenuOnly()`, add `getCollapsedButton(group)` instead of `getExpandedWrapper(group)`; measure the row height from the collapsed button for those groups. The separator logic stays.

- [ ] **Step 3: Flatten popups of menu-only groups**

In `JIPipeDesktopToolBarMenus.fillCollapsedMenu`: when `group.isMenuOnly()`, iterate the group's items; an item whose `getPopupMenu()` has rows contributes `copyRows` of that popup directly to the group popup (preserving separators), other items contribute `addMirroredRow` rows. Non-menu-only groups keep today's submenu behavior. Update the class Javadoc.

- [ ] **Step 4: Verify compile and commit**

Run: `JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64 mvn -q -pl jipipe-core -o compile`
Expected: BUILD SUCCESS

```bash
git add jipipe-core/src/main/java/org/hkijena/jipipe/desktop/commons/components/toolbar/JIPipeDesktopToolBar.java jipipe-core/src/main/java/org/hkijena/jipipe/desktop/commons/components/toolbar/JIPipeDesktopToolBarMenus.java
git commit -m "feat(#1400): toolbar renders menu-only groups as permanent menus"
```

### Task 3: Managed types, icon-only actions, height normalization

**Files:**
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/commons/components/toolbar/JIPipeDesktopToolBarAction.java`
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/commons/components/toolbar/JIPipeDesktopToolBar.java`
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/commons/components/toolbar/JIPipeDesktopToolBarMenus.java`
- Test: `jipipe-core/src/test/java/org/hkijena/jipipe/desktop/commons/components/toolbar/JIPipeDesktopToolBarActionPresentationTest.java` (create)

**Interfaces:**
- Consumes: nothing new.
- Produces (all on `JIPipeDesktopToolBarAction` unless stated):
  - Label as data: private `String label` field, package-private `getLabel()`. `button`, `menuButton`, `toggle` store the label and stop calling `setText` when an icon is present; when `icon == null` they keep `setText(label)` (fallback). `checkBox` keeps its inline label (calls `setText`). `iconToggle` unchanged. `styleFlatButton` gains no text when an icon exists.
  - Caret: `menuButton` renders `icon + small caret` as one composite icon (`private static Icon withCaret(Icon icon)`: paint the icon, then the `actions/caret-down.png` caret to its right, gap 2 px, height = max of both icon heights; sized from icons only).
  - New managed factories: `comboBox(JComboBox<?> existing)` (wraps the live combo, tooltip from the combo), `indicator(String text, String tooltip)` (creates a flat non-opaque `JButton`, text + tooltip, no action), `indicator(JButton existing)` (wraps a live status button such as the zoom status button), `toggle(JToggleButton existing)`, `checkBox(JCheckBox existing)`, `labeledControl(String label, JComponent control)` (builds `UIUtils.boxHorizontal(new JLabel(label), control)`; label stays visible inline). The existing-control factories read label/tooltip from the control (`label` field = the control's text, or its tooltip when the text is blank).
  - Height normalization: package-private static `normalizeHeight(JComponent control)` on `JIPipeDesktopToolBarAction`, called by every factory (created and existing-control variants) and by `Group.createCollapsedMenuButton` and the chevron button. It lazily computes one `STANDARD_CONTROL_HEIGHT` as the maximum preferred height over the reference set (flat icon button with the 2 px empty border, a text-bearing collapsed-menu button, `JComboBox`, `JSpinner`, `JCheckBox`), then raises the control's preferred height to the standard when it is shorter (width untouched). Package-private static accessor `standardControlHeight()` for the test probe.
  - The raw `Item` path is intentionally NOT closed in this task (the screenshot test driver still uses raw items and is migrated in Task 4; the closure lands in Task 6 when no caller remains).
- Produces (toolbar height contract): `JIPipeDesktopToolBar` overrides `getPreferredSize()`: INLINE returns height `STANDARD_CONTROL_HEIGHT + 2 * VERTICAL_PADDING` (new constant `VERTICAL_PADDING = 6`, replacing the 2 px top/bottom border values with `(VERTICAL_PADDING, 2, VERTICAL_PADDING, 2)`); PANEL returns the row panel's wrap-layout preferred height plus the same padding. The existing `doLayout` PANEL revalidation loop stays.
- Produces (popup labels): `JIPipeDesktopToolBarMenus.addMirroredRow` resolves the row text as: wrapper label (when the item is a `JIPipeDesktopToolBarAction` with a non-blank label), then button text, then tooltip. `copyRow` keeps today's behavior (popup rows carry their own text).

- [ ] **Step 1: Write the failing presentation test** (peer-free Swing components only, no windows):

```java
class JIPipeDesktopToolBarActionPresentationTest {

    @Test
    void factoryProductsWithIconsAreNormalizedToTheStandardHeight() {
        JIPipeDesktopToolBarAction button = JIPipeDesktopToolBarAction.button("Export", "Exports", testIcon16(), () -> { });
        JIPipeDesktopToolBarAction combo = JIPipeDesktopToolBarAction.comboBox(new JComboBox<String>());
        int standard = JIPipeDesktopToolBarAction.standardControlHeight();
        assertTrue(standard >= ((JComponent) combo.getFirstComponent()).getPreferredSize().height);
        assertEquals(standard, ((JComponent) button.getFirstComponent()).getPreferredSize().height);
    }

    @Test
    void iconOnlyActionsCarryTheLabelAsData() {
        JIPipeDesktopToolBarAction action = JIPipeDesktopToolBarAction.button("Export", "Exports the data", testIcon16(), () -> { });
        AbstractButton button = (AbstractButton) action.getFirstComponent();
        assertTrue(button.getText() == null || button.getText().isEmpty());
        assertEquals("Export", action.getLabel());
    }

    @Test
    void nullIconFallsBackToInlineText() {
        JIPipeDesktopToolBarAction action = JIPipeDesktopToolBarAction.button("Export", "Exports the data", null, () -> { });
        assertEquals("Export", ((AbstractButton) action.getFirstComponent()).getText());
    }

    @Test
    void checkBoxKeepsItsInlineLabel() {
        JIPipeDesktopToolBarAction action = JIPipeDesktopToolBarAction.checkBox("Measure on changes", "Tooltip", true, b -> { });
        assertEquals("Measure on changes", ((AbstractButton) action.getFirstComponent()).getText());
    }

    private static Icon testIcon16() {
        return new ImageIcon(new BufferedImage(16, 16, BufferedImage.TYPE_INT_ARGB));
    }
}
```

`standardControlHeight()` is the package-private static accessor of the lazily measured standard height (the same value `normalizeHeight` uses).

- [ ] **Step 2: Run the test to verify it fails**

Run: `JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64 mvn -q -pl jipipe-core -o test -Dtest=JIPipeDesktopToolBarActionPresentationTest`
Expected: COMPILATION ERROR (factories and accessors do not exist yet)

- [ ] **Step 3: Implement the action changes** per the Interfaces block: label field, factory text behavior, caret composite, new factories, `normalizeHeight` with the reference-set measurement.

- [ ] **Step 4: Implement the toolbar height contract and popup label preference** per the Interfaces block (`getPreferredSize` override, border constant, `displayText` order in `addMirroredRow`).

- [ ] **Step 5: Run the toolbar tests to verify they pass**

Run: `JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64 mvn -q -pl jipipe-core -o test -Dtest='JIPipeDesktopToolBar*Test' -DfailIfNoTests=false`
Expected: PASS (solver and presentation tests)

- [ ] **Step 6: Commit**

```bash
git add jipipe-core/src/main/java/org/hkijena/jipipe/desktop/commons/components/toolbar/ jipipe-core/src/test/java/org/hkijena/jipipe/desktop/commons/components/toolbar/JIPipeDesktopToolBarActionPresentationTest.java
git commit -m "feat(#1400): managed toolbar types, icon-only inline actions, normalized height"
```

### Task 4: Core consumers migrate

**Files:**
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/api/dataviewer/JIPipeDesktopDataViewerWindow.java` (lines 404-416 area: the Row indicator; and the `getRowButton()` accessor keeps returning the live `JButton`)
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/cache/JIPipeDesktopAlgorithmCacheBrowserUI.java` (line 172 combo; line 199 export group flag)
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/resultanalysis/JIPipeDesktopResultDataSlotTableUI.java` (line 188)
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/resultanalysis/JIPipeDesktopMergedResultDataSlotTableUI.java` (line 199)
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/datatable/JIPipeDesktopDataTableToolBarGroups.java` (`buildExportMenu`, after `getOrCreateGroup`)
- Modify: `jipipe-core/src/test/java/org/hkijena/jipipe/desktop/UITestScreenshotDriver.java` (lines 240, 732)

**Interfaces:**
- Consumes: `comboBox(JComboBox)`, `indicator(String, String)`, `labeledControl(String, JComponent)`, `Group.setMenuOnly(boolean)` from Task 3/2.
- Produces: no API changes; behavior parity.

- [ ] **Step 1: Data viewer window row indicator**

Replace the manual button construction (opaque/tooltip/border lines) with `JIPipeDesktopToolBarAction action = JIPipeDesktopToolBarAction.indicator(String.format("Row %d/%d", currentDataRow + 1, dataTableInfo.getRowCount()), "More options"); data.addAction(action); rowButton = (JButton) action.getFirstComponent();`. The field stays `JButton rowButton` so `getRowButton()` and `JIPipeDesktopDataTableRowJumper` work unchanged. The stale javadoc "hosts the row jump menu" stays correct (the jumper still installs the menu).

- [ ] **Step 2: Cache browser**

`cache.add(new JIPipeDesktopToolBar.Item(slotSelection))` becomes `cache.addAction(JIPipeDesktopToolBarAction.comboBox(slotSelection));`. In `initializeDataTableAdditionalToolBar`, after the export group is created: `export.setMenuOnly(true);` and update the javadoc (the Export group renders as one permanent menu containing the export items plus Import cache and Export cache).

- [ ] **Step 3: Result slot tables and the shared export group**

Both result slot table UIs: `tableGroup.add(new JIPipeDesktopToolBar.Item(UIUtils.boxHorizontal(new JLabel("Size"), new JIPipeDesktopDataPreviewControlUI())))` becomes `tableGroup.addAction(JIPipeDesktopToolBarAction.labeledControl("Size", new JIPipeDesktopDataPreviewControlUI()));`. In `JIPipeDesktopDataTableToolBarGroups.buildExportMenu`: mark the export group menu-only right after creation.

- [ ] **Step 4: Screenshot driver**

`UITestScreenshotDriver` line 240 becomes `cache.addAction(JIPipeDesktopToolBarAction.comboBox(slotSelection));`; line 732 becomes `table.addAction(JIPipeDesktopToolBarAction.labeledControl("Size", new JIPipeDesktopDataPreviewControlUI()));`.

- [ ] **Step 5: Compile and run the core suite**

Run: `JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64 mvn -q -pl jipipe-core -o test`
Expected: 0 failures (baseline skips unchanged)

- [ ] **Step 6: Commit**

```bash
git add -A jipipe-core/src
git commit -m "refactor(#1400): core toolbar consumers use managed types, export groups menu-only"
```

### Task 5: Plugin consumers migrate

**Files:**
- Modify: `plugins/jipipe-plugin-ij-filaments/src/main/java/org/hkijena/jipipe/plugins/ijfilaments/display/FilamentsManagerPlugin2D.java` (field line 60, group line 122, raw add line 117)
- Modify: `plugins/jipipe-plugin-ij-3d/src/main/java/org/hkijena/jipipe/plugins/ij3d/imageviewer/ROIManagerPlugin3D.java` (field, group line 260, raw add line 206)
- Modify: `plugins/jipipe-plugin-ij-trackmate/src/main/java/org/hkijena/jipipe/plugins/ijtrackmate/display/spots/SpotsManagerPlugin2D.java` (fields, group line 176, raw adds lines 123-124)
- Modify: `plugins/jipipe-plugin-ij-trackmate/src/main/java/org/hkijena/jipipe/plugins/ijtrackmate/display/tracks/TracksManagerPlugin2D.java` (field, group line 394, raw add line 340)
- Modify: `plugins/jipipe-plugin-ij/src/main/java/org/hkijena/jipipe/plugins/imageviewer/legacy/plugins2d/roimanager/ROIManagerPlugin2D.java` (field, group line 486, raw adds lines 477, 479)
- Modify: `plugins/jipipe-plugin-ij/src/main/java/org/hkijena/jipipe/plugins/imageviewer/legacy/plugins2d/maskdrawer/MeasurementDrawerPlugin2D.java` (field line 55, raw add line 110)
- Modify: `plugins/jipipe-plugin-ij/src/main/java/org/hkijena/jipipe/plugins/imageviewer/legacy/plugins2d/maskdrawer/MaskDrawerPlugin2D.java` (raw adds lines 649-652, group line 669)
- Modify: `plugins/jipipe-plugin-ij/src/main/java/org/hkijena/jipipe/plugins/imageviewer/legacy/JIPipeDesktopLegacyImageViewerPanel2D.java` (raw adds lines 409, 451, 452)

**Interfaces:**
- Consumes: `toggle(JToggleButton)`, `checkBox(JCheckBox)`, `indicator(JButton)`, `labeledControl(String, JComponent)` from Task 3.
- Produces: no API changes; behavior parity (fields keep their types where other code touches them).

- [ ] **Step 1: Plugin manager view toggles become managed items**

The view-toggle fields stay exactly as they are today (they are read and written in about ten places per plugin: settings sync, listeners, render guards) - only the toolbar entry point changes. At each raw add site, wrap the live control in the matching existing-control factory: `viewGroup.add(new JIPipeDesktopToolBar.Item(displayXViewMenuItem))` becomes `viewGroup.addAction(JIPipeDesktopToolBarAction.toggle(displayXViewMenuItem));`. This covers all seven sites: displayFilaments, displayROI (2D and 3D), displaySpots, displayLabels, displayTracks, renderROIAsOverlay. Every tooltip and icon stays verbatim (the factories read label/tooltip from the control).

- [ ] **Step 2: Plugin manager Import/Export groups become menu-only**

Add `group.setMenuOnly(true);` to the six Import/Export groups: `filaments.import-export`, `roi3d.import-export`, `spots.import-export`, `tracks.import-export`, `roi2d.import-export`, `mask.import-export`.

- [ ] **Step 3: Mask drawer and measurement drawer**

`MeasurementDrawerPlugin2D`: the `autoMeasureToggle` field (a `JCheckBox("Measure on changes")`) stays as-is (its state is polled in the measure path); `measureGroup.add(new Item(autoMeasureToggle))` becomes `measureGroup.addAction(JIPipeDesktopToolBarAction.checkBox(autoMeasureToggle));` (existing-control factory: label from the control's text, tooltip set to "Determines whether the mask is measured on every change"). `MaskDrawerPlugin2D` lines 649-650 become `colorsGroup.addAction(JIPipeDesktopToolBarAction.labeledControl("Mask color", maskColorButton));` and the highlight equivalent; line 652 `showGuidesToggle` (a `JCheckBox("Show guide lines")`) becomes `tweaksGroup.addAction(JIPipeDesktopToolBarAction.checkBox(showGuidesToggle));`. Line 669: `mask.import-export` group menu-only (covered in step 2).

- [ ] **Step 4: Legacy image viewer panel**

`JIPipeDesktopLegacyImageViewerPanel2D`: line 409 becomes `view.addAction(JIPipeDesktopToolBarAction.indicator(zoomStatusButton));`; line 451 becomes `export.addAction(JIPipeDesktopToolBarAction.checkBox(exportDisplayedScaleToggle));`; line 452 becomes `export.addAction(JIPipeDesktopToolBarAction.labeledControl("FPS", animationFPSControl));`. No field type changes (the zoom menu installation and the settings listeners keep working).

- [ ] **Step 5: Full reactor compile**

Run: `JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64 mvn -q -o compile -DskipTests` (timeout 600000 ms, never abort mid-run)
Expected: BUILD SUCCESS

- [ ] **Step 6: Commit**

```bash
git add plugins
git commit -m "refactor(#1400): plugin toolbar consumers use managed types, import/export groups menu-only"
```

### Task 6: Close the raw path and verify

**Files:**
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/commons/components/toolbar/JIPipeDesktopToolBar.java` (the `Item` constructors and `Group.add(Item...)`)
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/commons/components/toolbar/JIPipeDesktopToolBarAction.java` (the component-taking constructors)

**Interfaces:**
- Consumes: the migrations of Tasks 4 and 5; no caller outside the toolbar package constructs `Item` or `JIPipeDesktopToolBarAction` raw anymore (verify with the grep in Step 2 before committing).
- Produces: the closed API. Public entry points are `Group.addAction(JIPipeDesktopToolBarAction)` and the factories on `JIPipeDesktopToolBarAction`.

- [ ] **Step 1: Close the raw path**

`JIPipeDesktopToolBar.Item` constructors become package-private; `Group.add(Item...)` becomes private (keep `addAction` and `getItems` public). `JIPipeDesktopToolBarAction`'s component-taking constructors become package-private. Update the class Javadoc: the managed types are the only way in, and every toolbar control is rendered at the standard control height.

- [ ] **Step 2: Verify no raw path remains and everything compiles**

Run: `grep -rn "new JIPipeDesktopToolBar.Item\|new JIPipeDesktopToolBarAction(" --include='*.java' jipipe-core plugins | grep -v 'components/toolbar/'`
Expected: no output

Run: `JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64 mvn -q -o compile -DskipTests` (timeout 600000 ms)
Expected: BUILD SUCCESS (a raw caller surfacing here is a Task 4/5 miss - find it and migrate it before committing)

- [ ] **Step 3: Full core suite**

Run: `JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64 mvn -q -pl jipipe-core -o test`
Expected: 0 failures, 2 pre-existing skips

- [ ] **Step 4: Commit**

```bash
git add jipipe-core/src/main/java/org/hkijena/jipipe/desktop/commons/components/toolbar/
git commit -m "feat(#1400): close the raw toolbar item path, managed types only"
```

- [ ] **Step 5: Screenshot pass, if Xvfb is available**

Run the existing `UITestScreenshotDriver` modes `toolbar` and `panel-toolbars` under `xvfb-run -a` as the round-1 verification did, and inspect the screenshots for: icon-only rows, one Export menu, normalized heights, definite bar height. If Xvfb is unavailable, skip and note it for the human eye pass.

- [ ] **Step 6: Push and handoff note**

```bash
git push origin 1400-dynamic-toolbar
```

Post a short handoff comment on the work item: what changed (four rulings), what to verify by eye (icon-only rows in data viewer/table editor/cache browser/panel toolbars, Export and Import/Export menus, row jump menu, definite height), and that the merge request is next.
