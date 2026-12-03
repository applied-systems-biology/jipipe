# Toolbar UX Round 3 Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Implement the four round-3 UX rulings: 25x25 flat toolbar buttons, one unified icon-plus-caret menu presentation, the dedicated `menu-drop-down` dropdown icon, and a dedicated reusable zoom control as a new managed toolbar control type.

**Architecture:** Tasks 1-3 change the toolbar package (`org.hkijena.jipipe.desktop.commons.components.toolbar`) and add one new component (`JIPipeDesktopZoomControlUI`). Task 4 adopts the zoom control at every zoom surface (legacy image viewer, preview-size control, result slot tables, graph editor toolbar) and adds a zoom-changed event to the image canvas. Task 5 verifies and closes.

**Tech Stack:** Java 21, Swing, Maven multi-module, JUnit 5 (jipipe-core).

**Spec:** `docs/superpowers/specs/2026-11-29-dynamic-toolbar-design.md`, section "UX rulings round 3 (2026-12-01, work item feedback; binding amendments)". The plan argues from that section; executors read both.

## Global Constraints

- Java 21; offline Maven only: `JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64 mvn -q -o ...` (the "No Duplicate Classes Allowed!" enforcer output about ACP package-info classes is pre-existing and non-fatal)
- No em or en dashes anywhere (code, comments, Javadoc, strings); plain hyphens only
- Measured sizes, never text-derived sizes: 25 px is the app's fixed button convention (`UIUtils.makeButtonFlat25x25` / `makeButtonFlatWithSize(button, 25, 3)`), the vertical padding and caret gap are pure gaps; the bar height stays measured from the reference set
- No Swing structure tests: peer-free contracts only (preferred sizes, label data, popup content); the human verifies rendering by eye
- Registration IDs and icon resource paths are stable string literals
- Behavior parity for everything not covered by the rulings (tooltips, actions, visibility)
- Commit subjects carry `(#1400)`

## Review Focus

1. Fixed 25x25 width on a text-bearing button would clip the text: icon-bearing square buttons are fixed 25x25; text-fallback buttons, inline menu buttons (icon + caret composite), collapsed group buttons, and check boxes keep their natural width with a fixed 25 px height. Pinned by the Task 1 presentation test.
2. A collapsed group whose actions carry no icon must fall back to the label text presentation (today's look), not render an empty button. Pinned by the Task 1 in-package test.
3. Externally triggered zoom changes (mouse wheel, shortcuts) must refresh the zoom control's status text; a stale percentage is the failure a user sees first. Pinned by the Task 2 component test.
4. The zoom control's mirrored submenu must be titled from the control's tooltip (stable: "Zoom", "Preview size"), with the binding's menu rows inside, and the rows must run the live actions. Pinned by the Task 3 menus test.
5. Mixed control heights (25 px buttons next to taller combos and spinners): buttons stay 25 px and center; nothing clips. The presentation test pins the preferred-height arithmetic; centering is an eye-pass item.

---

### Task 1: 25x25 flat buttons, unified icon menus, dropdown icon swap

**Files:**
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/commons/components/toolbar/JIPipeDesktopToolBarAction.java`
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/commons/components/toolbar/JIPipeDesktopToolBar.java`
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/commons/components/SplitButton.java:48`
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/grapheditor/contextpanel/SelectionPanel.java:86`
- Modify: `jipipe-core/src/test/java/org/hkijena/jipipe/desktop/commons/components/toolbar/JIPipeDesktopToolBarActionPresentationTest.java`
- Modify: `jipipe-core/src/test/java/org/hkijena/jipipe/desktop/commons/components/toolbar/JIPipeDesktopToolBarMenusTest.java` (cosmetic: remove the dead `sibling` local in `menuOnlyPopupFlattensItemPopups`, fix the comment that references it)
- Modify: `jipipe-core/src/test/java/org/hkijena/jipipe/desktop/commons/components/toolbar/JIPipeDesktopToolBarSolverTest.java` (cosmetic: rename `deadEndReturnsSimulatedDrawerCountAndRevertsOutToExpanded` to `deadEndRevertsToInitialStates`; keep the generalized comment)

**Interfaces:**
- Consumes: `UIUtils.makeButtonFlatWithSize(button, 25, 3)` and `UIUtils.makeButtonFlat(button)` (existing); the icon resource `actions/menu-drop-down.png` (16, committed by the user).
- Produces (for Tasks 3-4):
  - `JIPipeDesktopToolBarAction` carries its base icon: `private Icon baseIcon`, package-private `Icon getBaseIcon()` (null for controls without an icon). Set by the `button`, `menuButton`, `toggle`, `iconToggle` factories; the existing-control and `checkBox` factories leave it null.
  - `Group.createCollapsedMenuButton()` renders the unified menu presentation (below).
  - `withCaret(Icon)` uses `actions/menu-drop-down.png`.

**Presentation rules (binding):**
- `styleFlatButton`: when `icon != null` apply `UIUtils.makeButtonFlatWithSize(button, 25, 3)` (fixed 25x25); when `icon == null` (text fallback, check box) apply the 3 px empty border and leave width natural, then the existing `normalizeHeight` applies. Menu buttons keep the caret composite (`withCaret`), so their preferred width grows past 25; do not fix their width.
- `Group.createCollapsedMenuButton()`: scan the group's items for the first `JIPipeDesktopToolBarAction` whose `getBaseIcon()` is non-null. If found: button icon = `JIPipeDesktopToolBarAction.withCaret(baseIcon)` (make `withCaret` package-private static if needed), text null, tooltip = group label, 3 px border, `normalizeHeight`, natural width. If none: today's presentation with the caret icon swapped to `actions/menu-drop-down.png` (text = label, caret at text position LEFT).
- Swap `actions/caret-down.png` to `actions/menu-drop-down.png` in: `withCaret`, the standard-height reference probe's caret icon, `createCollapsedMenuButton`'s text-fallback caret, the chevron button's icon (whatever resource it currently uses for the overflow chevron becomes `menu-drop-down` if it is `caret-down`; leave a different chevron resource alone), `SplitButton` arrow button, `SelectionPanel` typeButton. Every other `caret-down` usage in the codebase means expand/collapse, move-down, next, or spinner decrement and stays unchanged (audited: ModernSpinnerUI 34, ParameterFormPanel 414, DataViewerWindow 415 "Next", ThinkingRow 84, NodeBrowser 403, NodeFinderDetailRail 540, TemplateManagementDialog 678, RunSetsListEditor 120, PlotSeriesEditorUI 63, LegacyCacheDataViewerWindow 110, GraphNodeSlotEditorUI 118, NumberParameterEditorUI 288, ImageViewer2DCompositeLayerEditor 58).
- The chevron button joins the 25x25 convention: `makeButtonFlatWithSize(chevron, 25, 3)` (it currently normalizes height only).
- The reference set in `standardControlHeight` updates: the icon-button probe uses `makeButtonFlatWithSize(25, 3)`; the text menu-button probe uses border 3 + caret (natural width). Combo, spinner, check box probes unchanged.

- [ ] **Step 1: Write the failing presentation tests** in `JIPipeDesktopToolBarActionPresentationTest`:

```java
@Test
void iconButtonsAreFixed25x25() {
    JButton b = (JButton) JIPipeDesktopToolBarAction.button("Export",
            "Exports the data", JIPipe.RESOURCES.getIcon16("actions/document-export.png"), () -> { })
            .getFirstComponent();
    assertEquals(25, b.getPreferredSize().width);
    assertEquals(25, b.getPreferredSize().height);
    assertEquals(25, b.getMaximumSize().height);
}

@Test
void menuButtonKeepsNaturalWidthAt25Height() {
    JButton b = (JButton) JIPipeDesktopToolBarAction.menuButton("Export",
            "Exports the data", JIPipe.RESOURCES.getIcon16("actions/document-export.png"))
            .getFirstComponent();
    assertEquals(25, b.getPreferredSize().height);
    assertTrue(b.getPreferredSize().width > 25);
}

@Test
void collapsedGroupButtonPrefersFirstActionIcon() {
    JIPipeDesktopToolBar toolBar = new JIPipeDesktopToolBar(false);
    JIPipeDesktopToolBar.Group group = toolBar.getOrCreateGroup("export", "Export", Tier.SECONDARY, 2);
    group.setMenuOnly(true);
    group.addAction(JIPipeDesktopToolBarAction.menuButton("Export",
            "Exports the data", JIPipe.RESOURCES.getIcon16("actions/document-export.png")));
    JButton b = group.getCollapsedMenuButton();
    assertNull(b.getText());
    assertEquals("Export", b.getToolTipText());
    assertNotNull(b.getIcon());
}
```

Add to `JIPipeDesktopToolBarMenusTest` (in-package, raw path allowed there):

```java
@Test
void collapsedGroupButtonFallsBackToLabelWithoutAnyIcon() {
    JIPipeDesktopToolBar toolBar = new JIPipeDesktopToolBar(false);
    JIPipeDesktopToolBar.Group group = toolBar.getOrCreateGroup("plain", "Plain", Tier.PRIMARY, 0);
    group.add(new JIPipeDesktopToolBar.Item(new JLabel("x")));  // no icon anywhere
    JButton b = group.getCollapsedMenuButton();
    assertEquals("Plain", b.getText());
    assertNotNull(b.getIcon());  // the dropdown caret
}
```

Constructor facts: `new JIPipeDesktopToolBar(Mode mode)` or the no-arg overload (line 102/107 of `JIPipeDesktopToolBar.java`) - use whichever the existing tests use; `menuButton(label, tooltip, icon)` with zero menu items compiles only if the varargs allow none - if the existing factory requires items, pass one `new JMenuItem("x")`.

- [ ] **Step 2: Run the toolbar tests to verify the new ones fail**

Run: `JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64 mvn -q -pl jipipe-core -o test -Dtest='JIPipeDesktopToolBar*Test' -DfailIfNoTests=false`
Expected: the new tests fail (25x25 not applied yet, collapsed button still text-based)

- [ ] **Step 3: Implement the presentation rules** per the binding block above, swap the five caret-down sites, and apply the two cosmetic test fixes.

- [ ] **Step 4: Run the toolbar tests to verify they pass**

Run: `JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64 mvn -q -pl jipipe-core -o test -Dtest='JIPipeDesktopToolBar*Test' -DfailIfNoTests=false`
Expected: PASS (existing tests updated where they pinned the 2 px border or text-based collapsed buttons)

- [ ] **Step 5: Commit**

```bash
git add jipipe-core/src/main/java/org/hkijena/jipipe/desktop/commons/components/toolbar/ \
  jipipe-core/src/main/java/org/hkijena/jipipe/desktop/commons/components/SplitButton.java \
  jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/grapheditor/contextpanel/SelectionPanel.java \
  jipipe-core/src/test/java/org/hkijena/jipipe/desktop/commons/components/toolbar/
git commit -m "feat(#1400): 25x25 flat toolbar buttons, unified icon menus, dedicated dropdown icon"
```

---

### Task 2: Reusable zoom control component

**Files:**
- Create: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/commons/components/zoom/JIPipeDesktopZoomControlUI.java`
- Test: `jipipe-core/src/test/java/org/hkijena/jipipe/desktop/commons/components/zoom/JIPipeDesktopZoomControlUITest.java`

**Interfaces:**
- Consumes: `UIUtils.makeButtonFlat25x25`, `UIUtils.makeButtonBorderlessWithoutMargin`, `UIUtils.addPopupMenuToButton`, icons `actions/square-minus.png`, `actions/square-plus.png` (all existing, as used by the graph editor's zoom panel).
- Produces (for Tasks 3-4):

```java
public class JIPipeDesktopZoomControlUI extends JPanel {
    public interface Binding {
        double getZoom();
        void setZoom(double zoom);
        void zoomIn();
        void zoomOut();
        String getStatusText();                    // label text provider: "25%", "240 px"
        void populateMenu(JPopupMenu menu);        // menu content provider
        default String getZoomInTooltip() { return "Increases the zoom"; }
        default String getZoomOutTooltip() { return "Decreases the zoom"; }
        default void addZoomChangedListener(Runnable listener) { }
    }
    public JIPipeDesktopZoomControlUI(Binding binding) { ... }
    public JPopupMenu getZoomMenu() { ... }        // for popup mirroring (Task 3)
    public void refreshStatus() { ... }            // re-reads getStatusText()
}
```

- Layout: X_AXIS box: zoom-out button (`square-minus`, `makeButtonFlat25x25`, tooltip from binding), borderless status button (text = `getStatusText()`, popup attached via `addPopupMenuToButton`, filled once by `populateMenu`), zoom-in button (`square-plus`, `makeButtonFlat25x25`). Constructor calls `refreshStatus()`, builds the menu, and registers `binding.addZoomChangedListener(this::refreshStatus)`.
- Buttons call `binding.zoomIn()` / `binding.zoomOut()`; the binding implementations call back `setZoom` as today's buttons do.

- [ ] **Step 1: Write the failing test**

```java
@Test
void statusTextFollowsTheBindingAndRefreshesOnZoomChanged() {
    RecordingBinding binding = new RecordingBinding();   // local class: zoom=0.25, status "25%",
    JIPipeDesktopZoomControlUI control = new JIPipeDesktopZoomControlUI(binding);
    assertEquals("25%", ((JButton) control.getComponents()[1]).getText());
    binding.zoom = 0.5;
    binding.changeListener.run();                        // externally triggered zoom change
    assertEquals("50%", ((JButton) control.getComponents()[1]).getText());
    control.refreshStatus();                             // manual refresh re-reads the binding
    assertEquals("50%", ((JButton) control.getComponents()[1]).getText());
}

@Test
void plusAndMinusCallTheBindingAndMenuIsPopulated() {
    RecordingBinding binding = new RecordingBinding();
    JIPipeDesktopZoomControlUI control = new JIPipeDesktopZoomControlUI(binding);
    ((JButton) control.getComponents()[0]).doClick();
    ((JButton) control.getComponents()[2]).doClick();
    assertTrue(binding.zoomOutCalled);
    assertTrue(binding.zoomInCalled);
    assertTrue(control.getZoomMenu().getComponentCount() >= 3);
}
```

- [ ] **Step 2: Run the test to verify it fails**

Run: `JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64 mvn -q -pl jipipe-core -o test -Dtest=JIPipeDesktopZoomControlUITest`
Expected: FAIL (class does not exist)

- [ ] **Step 3: Implement `JIPipeDesktopZoomControlUI`** per the Interfaces block.

- [ ] **Step 4: Run the test to verify it passes**

Run: `JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64 mvn -q -pl jipipe-core -o test -Dtest=JIPipeDesktopZoomControlUITest`
Expected: PASS

- [ ] **Step 5: Commit**

```bash
git add jipipe-core/src/main/java/org/hkijena/jipipe/desktop/commons/components/zoom/ jipipe-core/src/test/java/org/hkijena/jipipe/desktop/commons/components/zoom/
git commit -m "feat(#1400): reusable zoom control component with binding, label and menu providers"
```

---

### Task 3: Managed toolbar zoom control type + popup mirroring

**Files:**
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/commons/components/toolbar/JIPipeDesktopToolBarAction.java`
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/commons/components/toolbar/JIPipeDesktopToolBarMenus.java`
- Test: `jipipe-core/src/test/java/org/hkijena/jipipe/desktop/commons/components/toolbar/JIPipeDesktopToolBarMenusTest.java` (new case), `JIPipeDesktopToolBarActionPresentationTest.java` (new case)

**Interfaces:**
- Consumes: `JIPipeDesktopZoomControlUI` with `getZoomMenu()` (Task 2); the existing `existingControl` wrap path and `copyRows` mirroring.
- Produces (for Task 4): `public static JIPipeDesktopToolBarAction zoomControl(JIPipeDesktopZoomControlUI control)` - wraps the live control like `existingControl` (label read via `controlLabel`, tooltip preserved, `normalizeHeight` applied); the wrapper's label stays blank so popup and drawer rows title from the control's tooltip.
- Mirroring rule: in `addMirroredRow`, a `JIPipeDesktopZoomControlUI` component renders as a `JMenu` titled by `displayText` (wrapper label blank, so the tooltip wins: "Zoom", "Preview size") whose rows are `copyRows` of `control.getZoomMenu()`; row clicks run the live menu items' actions (copyRow's existing wiring). This parallels the combo-box disassembly. A zoom control inside a menu-only group is not a planned combination and stays on the as-is branch.

- [ ] **Step 1: Write the failing tests**

In `JIPipeDesktopToolBarActionPresentationTest`:

```java
@Test
void zoomControlWrapsTheLiveComponentAndTitlesFromTooltip() {
    JIPipeDesktopZoomControlUI control = new JIPipeDesktopZoomControlUI(new FixedBinding());  // status "25%"
    control.setToolTipText("Zoom");
    JIPipeDesktopToolBarAction action = JIPipeDesktopToolBarAction.zoomControl(control);
    assertSame(control, action.getFirstComponent());
    assertEquals("Zoom", action.getLabel());  // blank text and accessible name, tooltip wins
}
```

In `JIPipeDesktopToolBarMenusTest` (follow `mixedGroupRendersSubmenuAndButtonRow`'s construction style):

```java
@Test
void zoomControlMirrorsAsTitledSubmenuWithBindingRows() {
    // group with one zoomControl action (tooltip "Zoom", binding menu with 2 preset rows)
    // fillCollapsedMenu-equivalent: build the group popup via JIPipeDesktopToolBarMenus like the
    // existing tests do; assert one JMenu child, title "Zoom", 2 rows, clicking a row invokes
    // the binding's setZoom (RecordingBinding-style local class from Task 2's test)
}
```

- [ ] **Step 2: Run the toolbar tests to verify the new ones fail**

Run: `JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64 mvn -q -pl jipipe-core -o test -Dtest='JIPipeDesktopToolBar*Test' -DfailIfNoTests=false`
Expected: FAIL (`zoomControl` does not exist)

- [ ] **Step 3: Implement the factory and the mirroring branch** per the Interfaces block.

- [ ] **Step 4: Run the toolbar tests to verify they pass**

Run: `JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64 mvn -q -pl jipipe-core -o test -Dtest='JIPipeDesktopToolBar*Test' -DfailIfNoTests=false`
Expected: PASS

- [ ] **Step 5: Commit**

```bash
git add jipipe-core/src/main/java/org/hkijena/jipipe/desktop/commons/components/toolbar/ jipipe-core/src/test/java/org/hkijena/jipipe/desktop/commons/components/toolbar/
git commit -m "feat(#1400): dedicated zoom control type on the toolbar API"
```

---

### Task 4: Zoom adoption at every zoom surface

**Files:**
- Modify: `plugins/jipipe-plugin-ij/src/main/java/org/hkijena/jipipe/plugins/imageviewer/utils/viewer2d/ImageViewerPanelCanvas2D.java` (zoom-changed event)
- Modify: `plugins/jipipe-plugin-ij/src/main/java/org/hkijena/jipipe/plugins/imageviewer/legacy/JIPipeDesktopLegacyImageViewerPanel2D.java`
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/commons/components/project/JIPipeDesktopDataPreviewControlUI.java`
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/resultanalysis/JIPipeDesktopResultDataSlotTableUI.java:188`
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/resultanalysis/JIPipeDesktopMergedResultDataSlotTableUI.java:199`
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/grapheditor/commons/JIPipeDesktopGraphEditorUI.java` (`initializeCommonToolbarZoom`, called at line 739)
- Modify: `jipipe-core/src/test/java/org/hkijena/jipipe/desktop/UITestScreenshotDriver.java:734`

**Interfaces:**
- Consumes: `JIPipeDesktopZoomControlUI` + `Binding` (Task 2), `JIPipeDesktopToolBarAction.zoomControl(...)` (Task 3).
- Produces: no new API outside the touched classes.

**Adoption rules (binding):**

a) `ImageViewerPanelCanvas2D` gains a zoom-changed event following its existing `ToolChangedEventEmitter` pattern: nested `ZoomChangedEvent extends AbstractJIPipeEvent` (source = the canvas), `ZoomChangedEventEmitter`, `getZoomChangedEventEmitter()`; `setZoom(...)` emits after updating `zoom`. Name the event types after the existing ones in the same file.

b) Legacy viewer `JIPipeDesktopLegacyImageViewerPanel2D`: delete the `zoomStatusButton` field, `createZoomStatusButton()`, `createZoomMenu(...)`, and `updateZoomStatus()` (remove every call site; `lastTimeZoomed` and the dummy-canvas fields stay untouched). In `buildViewToolBarGroup`, replace the "Zoom in" button action, the `indicator(zoomStatusButton)` action, and the "Zoom out" button action with one `view.addAction(JIPipeDesktopToolBarAction.zoomControl(zoomControl))` where `zoomControl` is a `JIPipeDesktopZoomControlUI` field built from a private binding class: `getZoom`/`setZoom` delegate to `canvas.getZoom()`/`canvas.setZoom(...)`; `zoomIn`/`zoomOut` delegate to the existing `increaseZoom()`/`decreaseZoom()`; `getStatusText()` = `(int) Math.round(canvas.getZoom() * 100) + "%"`; `populateMenu` recreates today's rows verbatim (presets 0.5 to 2 step 0.25 with the `actions/zoom.png` icon, separator, "Set zoom value ..." with the existing input dialog logic); `addZoomChangedListener` subscribes to the canvas's new `getZoomChangedEventEmitter()` and runs the listener on each event. Order in the group: Fit, Center, zoom control.

c) `JIPipeDesktopDataPreviewControlUI` becomes `JIPipeDesktopDataPreviewControlUI extends JIPipeDesktopZoomControlUI`: a no-arg constructor calling `super(new PreviewSizeBinding())` with an inner `PreviewSizeBinding implements Binding` carrying today's behavior verbatim - `getZoom`/`setZoom` on `preview-size` via `ParameterUtils`, `zoomIn`/`zoomOut` step 10 clamped to 40.., `getStatusText()` = `previewSize + "px"`, `populateMenu` = the px preset rows (32, 48, 64, 120, 180, 240, 350 with `actions/zoom.png`), separator, "Custom preview size ..." with the existing dialog; `addZoomChangedListener` subscribes weakly to the data settings' parameter-changed emitter, filters `"preview-size"`, and runs the listener. The constructor sets `setToolTipText("Preview size")` so mirrored rows title correctly. Delete the old body.

d) The two result slot tables: `JIPipeDesktopToolBarAction.labeledControl("Size", new JIPipeDesktopDataPreviewControlUI())` becomes `JIPipeDesktopToolBarAction.zoomControl(new JIPipeDesktopDataPreviewControlUI())` (the "Size" text label goes away; the tooltip names it).

e) `JIPipeDesktopSimpleDataBatchTableUI` adds the control to a plain JToolBar directly - no source change expected; verify it compiles and the tooltip titles the mirrored rows.

f) Graph editor `initializeCommonToolbarZoom`: replace the ad-hoc bordered panel (100x32 BorderLayout with three buttons) with one `JIPipeDesktopZoomControlUI` added to the same `toolBar` (a plain JToolBar, so the component goes in directly, no factory). The binding is an inner class in the editor: `getZoom`/`setZoom` delegate to `canvasUI`; `zoomIn`/`zoomOut` call `canvasUI.zoomIn()`/`zoomOut()`; `getStatusText()` = `(int) (canvasUI.getZoom() * 100) + "%"`; `populateMenu` recreates today's rows verbatim (presets 0.1 to 3 step 0.25, separator, "Reset zoom" with `actions/edit-reset.png`, "Set zoom value ..."); `getZoomInTooltip`/`getZoomOutTooltip` return the existing shortcut-aware tooltip strings; `addZoomChangedListener` subscribes to `canvasUI.getZoomChangedEventEmitter()`.

g) Screenshot driver line 734: same swap as (d) so the replica mirrors production.

- [ ] **Step 1: Implement (a) and (b)** (canvas event + legacy viewer).

- [ ] **Step 2: Implement (c), (d), (e), (g)** (preview control rewrite + table adoptions + driver).

- [ ] **Step 3: Implement (f)** (graph editor).

- [ ] **Step 4: Compile everything and run the core suite**

Run: `JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64 mvn -q -o compile -DskipTests` (timeout 600000 ms, never abort mid-run)
Expected: BUILD SUCCESS

Run: `JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64 mvn -q -pl jipipe-core -o test`
Expected: 0 failures, 2 pre-existing skips

- [ ] **Step 5: Commit**

```bash
git add -A jipipe-core/src/main plugins/jipipe-plugin-ij/src/main jipipe-core/src/test
git commit -m "feat(#1400): dedicated zoom control at every zoom surface"
```

---

### Task 5: Verification and close-out

**Files:** none (verification only). The controller handles the push and the work-item handoff note.

**Interfaces:** Consumes Tasks 1-4; produces verification evidence.

- [ ] **Step 1: Icon audit greps**

Run: `grep -rn "caret-down" --include="*.java" jipipe-core plugins`
Expected: only the audited keep-list (expand/collapse toggles, move-down, next, spinner decrement) plus none in `components/toolbar/` and none in `SplitButton`/`SelectionPanel`.

Run: `grep -rn "menu-drop-down" --include="*.java" jipipe-core | wc -l`
Expected: at least 5 (toolbar composites, reference probe, collapsed fallback, SplitButton, SelectionPanel).

- [ ] **Step 2: Full core suite** (re-run if anything changed since Task 4)

Run: `JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64 mvn -q -pl jipipe-core -o test`
Expected: 0 failures, 2 pre-existing skips

- [ ] **Step 3: Xvfb screenshot pass**

Run the `UITestScreenshotDriver` modes `toolbar` and `panel-toolbars` under `xvfb-run -a` as in round 2; write PNGs into `.superpowers/sdd/2026-12-01-toolbar-round-3-ux/screenshots/`. Inspect for: 25x25 buttons, icon-plus-caret menus (no text menus), the new dropdown glyph, the zoom control in the legacy-viewer replica. If Xvfb is unavailable, skip and note it for the eye pass.

- [ ] **Step 4: Report**

No commit. Report the grep outputs, suite numbers, and screenshot findings; the controller pushes and posts the handoff note.
