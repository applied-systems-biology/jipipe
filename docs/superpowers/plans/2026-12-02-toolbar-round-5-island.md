# Toolbar UX Round 5 (Second Eye Pass) Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Implement the four round-5 rulings: toolbar designs (flat + new island design, adopted by the data viewer main toolbar), one-line collapsing dock panel toolbars with ANCHOR selection groups, centered icons in fixed-size buttons, and the Size label removal.

**Architecture:** Two code tasks are independent (presentation fixes vs design concept); the dock collapse is a third; verification is fourth. The design concept is the only structural change: a design object owns background, inter-group spacing, group decoration, and side paddings; the solver consumes the design's spacing as its budget input.

**Tech Stack:** Java 21, Swing, Maven multi-module, JUnit 5 (jipipe-core).

**Spec:** `docs/superpowers/specs/2026-11-29-dynamic-toolbar-design.md`, section "UX rulings round 5 (2026-12-01, second eye pass; binding amendments)". The plan argues from that section; executors read both. Ruling context: the approved mockup `jipipe-dynamic-toolbar.png` (island chips, invisible side spacers) and the user's ruling answers (selection tools stay visible via ANCHOR; island for main window toolbars).

## Global Constraints

- Java 21; offline Maven only: `JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64 mvn -q ...` (the "No Duplicate Classes Allowed!" enforcer output about ACP package-info classes is pre-existing and non-fatal)
- No em or en dashes anywhere (code, comments, Javadoc, strings); plain hyphens only
- Measured sizes, never text-derived sizes; the chip gap (6 px), chip inner padding (3 px), and 25 px are fixed convention/mockup constants
- No Swing structure tests: peer-free contracts only; the human verifies rendering by eye
- The flat design is the default: every existing host and every existing test behaves exactly as before
- Behavior parity for everything not covered by the rulings
- Commit subjects carry `(#1400)`

## Review Focus

1. **Measurement order in the island design:** the expanded wrappers must be decorated (chip border) BEFORE the solver measurement reads their preferred widths, so chip borders fold into the budget; the solver's available width subtracts the island side paddings. A wrong order budgets undecorated widths and overflows by 8 px per group.
2. **The zoom-border shed must not leak:** the island chip composition suppresses the control border of a zoom control hosted directly in an island group only; every other host (flat toolbars, popups, the mirrored submenu path) keeps the component's default border. No zoom control instance is shared between toolbars of different designs (verify the adoption sites).
3. **Flat default invariant:** with no `setDesign` call, every toolbar renders exactly as before (transparent background, 11 px separators, height contract). All existing tests pass unmodified.
4. **ANCHOR semantics:** the solver already refuses to degrade ANCHOR groups (`canDegrade`); Task 3 changes tiers only, no solver logic. The dead-end contract (ANCHOR wider than the dock) stays revert-and-overflow.

---

### Task 1: Icon centering + Size label removal

**Files:**
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/commons/components/toolbar/JIPipeDesktopToolBarAction.java` (`styleFlatButton`, ~line 349)
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/datatable/JIPipeDesktopDataTableToolBarGroups.java` (`createSizeControl` ~line 247, `createPreviewStateControls` ~line 111)
- Test: `jipipe-core/src/test/java/org/hkijena/jipipe/desktop/commons/components/toolbar/JIPipeDesktopToolBarActionPresentationTest.java`

**Interfaces:**
- Produces: factory icon buttons with centered content (the contract the presentation test pins).

**Presentation rules (binding):**

- `styleFlatButton`: when the icon is non-null, the button's horizontal alignment becomes `SwingConstants.CENTER` (the passed alignment still applies to text-bearing buttons, where it has no visual effect at natural width). Javadoc the rule: centered icons in the fixed 25x25 box so the rounded selected/pressed highlight reads centered around the icon (round-5 ruling 3; the painter was already symmetric).
- `createSizeControl()`: returns `new JIPipeDesktopDataPreviewControlUI()` directly (no `JLabel("Size")`, no box). Update its Javadoc and the `createPreviewStateControls` Javadoc ("the Enable previews toggle followed by the preview size control"). The control's tooltip "Preview size" names it. Clean up the `JLabel` import only if the file has no other use.

- [ ] **Step 1: Write the failing test** in `JIPipeDesktopToolBarActionPresentationTest`:

```java
@Test
void factoryIconButtonsCenterTheirContent() {
    Icon icon = JIPipe.RESOURCES.getIcon16("actions/zoom.png");
    JToggleButton toggle = (JToggleButton) JIPipeDesktopToolBarAction.toggle("Display ROI", "tooltip", icon, false, b -> {}).getFirstComponent();
    assertEquals(SwingConstants.CENTER, toggle.getHorizontalAlignment());
    JButton button = (JButton) JIPipeDesktopToolBarAction.button("Export", "tooltip", icon, () -> {}).getFirstComponent();
    assertEquals(SwingConstants.CENTER, button.getHorizontalAlignment());
}
```

- [ ] **Step 2: Run the focused tests to verify the new one fails**

Run: `JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64 mvn -q -pl jipipe-core -o test -Dtest='JIPipeDesktopToolBarActionPresentationTest' -DfailIfNoTests=false`
Expected: the new test fails (LEFT today)

- [ ] **Step 3: Implement both rules** (alignment + Size label removal).

- [ ] **Step 4: Run the toolbar tests to verify green**

Run: `JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64 mvn -q -pl jipipe-core -o test -Dtest='JIPipeDesktopToolBar*Test,JIPipeDesktopZoomControlUITest' -DfailIfNoTests=false`
Expected: PASS (no existing test pins LEFT)

- [ ] **Step 5: Commit**

```bash
git add jipipe-core/src/main/java/org/hkijena/jipipe/desktop/commons/components/toolbar/JIPipeDesktopToolBarAction.java \
  jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/datatable/JIPipeDesktopDataTableToolBarGroups.java \
  jipipe-core/src/test/java/org/hkijena/jipipe/desktop/commons/components/toolbar/JIPipeDesktopToolBarActionPresentationTest.java
git commit -m "fix(#1400): centered icons in fixed-size factory buttons, Size label removed"
```

---

### Task 2: Toolbar designs (flat default + island) and data viewer adoption

**Files:**
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/commons/components/toolbar/JIPipeDesktopToolBar.java` (initialize, getPreferredSize, measurement ~lines 304-330, row assembly ~lines 340-360)
- Create: design classes in the same package (`...toolbar`), names at the implementer's discretion (for example `JIPipeDesktopToolBarDesign` with `FlatDesign` / `IslandDesign`, or an enum plus renderer methods on the toolbar)
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/api/dataviewer/JIPipeDesktopDataViewerWindow.java` (toolbar field ~line 86, initialize ~line 207)
- Test: `jipipe-core/src/test/java/org/hkijena/jipipe/desktop/commons/components/toolbar/` (presentation test class or a new peer-free test class)

**Interfaces:**
- Consumes: `ThemeUtils.getCurrentStyle().getWindowBackground()`, `UIUtils.createControlBorder()`'s rounded line (`RoundedLineBorder(ThemeUtils.getCurrentStyle().getBorderColor(), 1, 5)`), the dock panel's `getLeftPanelWidth()` / `getRightPanelWidth()`.
- Produces: `JIPipeDesktopToolBar.setDesign(...)` (island adoption API); the design owns background, inter-group spacing (the solver budget input), group container decoration, and left/right paddings from an `IntSupplier` plus a change listener (re-layout on change; the supplier is also read on every layout pass).

**Presentation rules (binding):**

- The flat design is the default and reproduces today's rendering exactly: transparent background, 11 px group separator, height contract, no side paddings.
- The island design:
  - Paints the theme window background (opaque; `ThemeUtils.getCurrentStyle().getWindowBackground()`).
  - Renders every group (expanded wrapper, collapsed menu button) as one chip: `RoundedLineBorder(theme border color, 1, arc 5)` plus a 3 px inner empty border. Chips are separated by a 6 px gap; no separator lines. The drawer chevron stays unboxed.
  - Row height is definite: chip height 25 + 2 x (1 border + 3 padding) = 34, plus the toolbar's 2 x 6 vertical padding = 46.
  - Left/right paddings come from `IntSupplier`s (default 0) with a change listener that triggers a re-layout; the solver's available width subtracts them.
  - A zoom control hosted directly in an island group renders without its own control border there (the chip is the border). The component's default border is untouched for every other host. Suppress it at chip composition time, not on the component class.
  - The solver budget input becomes design-specific: flat feeds the 11 px separator, island feeds the 6 px gap. Measurement reads the DECORATED wrappers (decorate first, then measure).
- `JIPipeDesktopDataViewerWindow`: the main toolbar adopts the island design; the padding suppliers derive from the dock panel's left/right column widths (a side that is not showing contributes no padding - derive from the dock's current visible geometry); the change listener wires the dock divider drag so the island row re-aligns without a window resize (the dock's `updateSizes()` path re-lays the toolbar subtree; add the explicit listener hook the ruling demands - smallest correct wiring, implementer's choice, document it).

- [ ] **Step 1: Write the peer-free tests** (new test class or extend the presentation test):
  - Island coupling pin: the island gap constant equals the spacing value the toolbar feeds into the solver measurement for the island design (mirror of the `GROUP_SEPARATOR_WIDTH` pin; both constants visible package-private).
  - Flat default pin: a fresh `JIPipeDesktopToolBar` reports the flat inter-group spacing (11) and the flat preferred height contract (unchanged assertion, must keep passing unmodified).
  - Supplier pin: the toolbar re-reads the padding supplier on a layout pass (set the supplier to a mutable value, change it, `doLayout`, assert the solver's available width or the border insets reflect the new value - peer-free via the toolbar's insets).
- [ ] **Step 2: Run the toolbar tests to verify the new ones fail** (same command pattern as Task 1).
- [ ] **Step 3: Implement the design concept and the island renderer**, then the data viewer adoption.
- [ ] **Step 4: Run the toolbar tests to verify green**: `mvn -q -pl jipipe-core -o test -Dtest='JIPipeDesktopToolBar*Test,JIPipeDesktopZoomControlUITest' -DfailIfNoTests=false`. All pre-existing tests pass unmodified (Review Focus 3).
- [ ] **Step 5: Commit**

```bash
git add jipipe-core/src/main/java/org/hkijena/jipipe/desktop/commons/components/toolbar/ \
  jipipe-core/src/main/java/org/hkijena/jipipe/desktop/api/dataviewer/JIPipeDesktopDataViewerWindow.java \
  jipipe-core/src/test/java/org/hkijena/jipipe/desktop/commons/components/toolbar/
git commit -m "feat(#1400): toolbar designs - island design for the data viewer main toolbar"
```

---

### Task 3: Dock panel toolbars collapse into one line

**Files:**
- Modify: `plugins/jipipe-plugin-ij/src/main/java/org/hkijena/jipipe/plugins/imageviewer/legacy/api/JIPipeDesktopLegacyImageViewerPlugin.java` (`getPanelToolBar` ~line 169, Javadoc ~lines 147-165)
- Modify: `plugins/jipipe-plugin-ij/src/main/java/org/hkijena/jipipe/plugins/imageviewer/legacy/plugins2d/roimanager/ROIManagerPlugin2D.java` (~line 400: `roi2d.select` to `Tier.ANCHOR`)
- Modify: `plugins/jipipe-plugin-ij/src/main/java/org/hkijena/jipipe/plugins/imageviewer/legacy/plugins2d/maskdrawer/MaskDrawerPlugin2D.java` (~line 630: `mask.tools` to `Tier.ANCHOR`)
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/utils/ui/JIPipeDesktopDockPanel.java` (`setPanelToolBar` Javadoc ~lines 1270-1286)
- Modify (Javadoc only if it references PANEL/wrap): `plugins/jipipe-plugin-ij/src/main/java/org/hkijena/jipipe/plugins/imageviewer/legacy/JIPipeDesktopLegacyImageViewerPanel2D.java` (~lines 876-890)

**Interfaces:**
- Consumes: the solver's ANCHOR tier (never degrades - no solver change).
- Produces: dock panel toolbars that render one line and collapse by tier.

**Presentation rules (binding):**

- `getPanelToolBar()` creates `new JIPipeDesktopToolBar(Mode.INLINE)`; Javadoc updated (the panel toolbar is one line, collapsing by tier; the dock renders it above the panel). `MeasurementDrawerPlugin2D` has no tool/selection group: unchanged.
- ANCHOR retiering ("selection tools stay visible"): `roi2d.select` and `mask.tools` become `Tier.ANCHOR` (order unchanged). Every other group keeps its tier and degrades through the solver's usual steps.
- The dock panel's `setPanelToolBar` Javadoc: the "create with Mode.PANEL, no collapsing" sentence becomes the INLINE + solver semantics. PANEL mode stays a component mode (its tests keep pinning it); no dock panel toolbar uses it.
- Verify `wrapWithPanelToolBar`'s `toolBar.rebuild()` path drives the INLINE solver (it does; confirm while editing).

- [ ] **Step 1: Implement** (mode switch, tier changes, Javadoc updates). No test: the solver behavior is pinned, the mode choice is configuration.
- [ ] **Step 2: Compile the plugin module offline**: `JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64 mvn -q -o -pl plugins/jipipe-plugin-ij -am compile -DskipTests` (exit 0; `-am` builds the reactor dependencies; if offline resolution of a dependency fails, fall back to the full reactor `mvn -q -o compile -DskipTests`, timeout 600000 ms).
- [ ] **Step 3: Commit**

```bash
git add plugins/jipipe-plugin-ij/src/main/java/org/hkijena/jipipe/plugins/imageviewer/legacy/ \
  jipipe-core/src/main/java/org/hkijena/jipipe/utils/ui/JIPipeDesktopDockPanel.java
git commit -m "feat(#1400): dock panel toolbars collapse into one line with ANCHOR selection groups"
```

---

### Task 4: Verification and close-out

**Files:** none (verification only). The controller handles the push and the work-item handoff note.

**Interfaces:** Consumes Tasks 1-3; produces verification evidence.

- [ ] **Step 1: Full core suite**: `JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64 mvn -q -pl jipipe-core -o test` -> 0 failures. Full reactor: `mvn -q -o compile -DskipTests` (timeout 600000 ms, never abort mid-run).
- [ ] **Step 2: Xvfb screenshot pass** under `xvfb-run -a` with the `UITestScreenshotDriver` modes `toolbar`, `panel-toolbars`, AND `result-slot-table` (the round-4 parked INLINE zoom-border eye item; invocation documented in `.superpowers/sdd/2026-12-01-toolbar-round-3-ux/task-5-report.md`; PNGs to `.superpowers/sdd/2026-12-02-toolbar-round-5/screenshots/`). Inspect for: island chips on window background with side paddings in the data viewer main toolbar, one-line dock panel toolbars (selection tools expanded, others collapsed), centered icons in 25x25 buttons, no Size label. If Xvfb is unavailable, skip and note it.
- [ ] **Step 3: Report** (no commit): suite numbers, compile result, screenshot findings; the controller pushes and posts the handoff note.
