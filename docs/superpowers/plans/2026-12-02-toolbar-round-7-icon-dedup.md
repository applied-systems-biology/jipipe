# Toolbar UX Round 7 (Icon De-duplication Sweep) Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Resolve every approved same-icon-different-function conflict from the round-7 sweep: distinct icons for icon-only controls that sit side by side, two node registration icon fixes, and the table editor's From/To ImageJ re-presented as an Import/Export menu.

**Architecture:** Three implementation tasks on disjoint file sets (shared core toolbars; table editor; image viewer plugin), then a verification task. One structural change (the table editor's menu-only Import/Export group); everything else is icon-string swaps plus one icon removal.

**Tech Stack:** Java 21, Swing, Maven multi-module, JUnit 5 (jipipe-core).

**Spec:** `docs/superpowers/specs/2026-11-29-dynamic-toolbar-design.md`, section "UX rulings round 7 (2026-12-02, icon de-duplication sweep; binding)". The plan argues from that section; executors read both. The approved replacements are binding; alternatives named in the spec discussion are NOT to be used unless the human partner says so.

## Global Constraints

- Java 21; offline Maven only: `JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64 mvn -q ...` (the "No Duplicate Classes Allowed!" enforcer output about ACP package-info classes is pre-existing and non-fatal)
- No em or en dashes anywhere (code, comments, Javadoc, strings); plain hyphens only
- Only the icon paths named in the spec section; no other icons change; tooltips and action semantics stay exactly as they are (except the table editor structural change, which preserves tooltips verbatim)
- Node registration IDs are stable string literals and stay untouched - only their icon arguments change
- No Swing structure tests (the human verifies rendering by eye); the one new test is a peer-free duplicate-guard pin on the shared builder
- Commit subjects carry `(#1400)`

## Review Focus

1. **Exactly the approved mapping, nothing else:** each task's diff must change only the icon arguments (and the DotSlideshow icon removal, and the table editor group structure) named in the spec section - no drive-by tooltip or behavior edits.
2. **The table editor group structure:** the new menu-only group must reproduce the established pattern (menu-only flag, first item's icon + caret presentation, items keep their tooltips) and must not disturb the File group's Open/Save/Clone.
3. **Completeness:** all five manager plugins for the selection/export fixes, all three code sites plus the driver for Fit/Compact, both node fixes.

---

### Task 1: Shared core toolbars (Fit/Compact x3 + driver, cache browser, DotSlideshow)

**Files:**
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/datatable/JIPipeDesktopDataTableToolBarGroups.java` (Compact columns -> `actions/view-compact.png`)
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/resultanalysis/JIPipeDesktopResultDataSlotTableUI.java` (same)
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/resultanalysis/JIPipeDesktopMergedResultDataSlotTableUI.java` (same)
- Modify: `jipipe-core/src/test/java/org/hkijena/jipipe/desktop/UITestScreenshotDriver.java` (the driver mirrors the data table toolbar: Fit/Compact -> view-compact for Compact)
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/cache/JIPipeDesktopCacheBrowserUI.java` (Clear outdated -> `actions/document-open-recent.png`)
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/utils/ui/DotSlideshow.java` (remove the `setIcon`/`setSelectedIcon` calls with the xfce-wm icons; drop now-unused imports)
- Test: `jipipe-core/src/test/java/org/hkijena/jipipe/desktop/app/datatable/JIPipeDesktopDataTableToolBarGroupsTest.java` (new, small)

**Interfaces:**
- Produces: a peer-free duplicate-guard pin - build a `JIPipeDesktopToolBar`, call `installToolBarGroups`, and assert that no two adjacent actions within the `table` group share the same base icon (guards the exact regression class of this round on the shared builder).

- [ ] **Step 1: Write the duplicate-guard pin first** (RED: it fails while Compact columns still uses zoom-fit-width.png).
- [ ] **Step 2: Implement the four icon swaps and the DotSlideshow icon removal.**
- [ ] **Step 3: Run the focused tests to GREEN**: `mvn -q -pl jipipe-core -o test -Dtest='JIPipeDesktopDataTableToolBarGroupsTest,JIPipeDesktopToolBar*Test' -DfailIfNoTests=false`.
- [ ] **Step 4: Commit** `fix(#1400): distinct icons for Fit/Compact columns, Clear outdated, slideshow radios`

### Task 2: Table editor (column icons + Import/Export menu group)

**Files:**
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/tableeditor/JIPipeDesktopTableEditor.java`

**Interfaces:**
- Columns group: New string column -> `actions/draw-text.png`; New numeric column -> `actions/format-number-percent.png`.
- File group: remove the "From ImageJ" and "To ImageJ" buttons; add group id `import-export`, label "Import/Export", `Tier.SECONDARY`, order after the file group, `setMenuOnly(true)`, items "From ImageJ" (`actions/document-import.png`, tooltip verbatim "Imports a table from ImageJ") and "To ImageJ" (`actions/document-export.png`, tooltip verbatim "Exports the table to ImageJ"). The collapsed menu button presentation (first item's icon + caret) comes from the toolbar automatically - do not build a custom button. Check the group id is unique within this toolbar (grep the file's getOrCreateGroup ids).
- The screenshot driver's table editor mode (if any mirror exists): report only, do not edit - the controller follows up.

- [ ] **Step 1: Implement** the icon swaps and the menu-only group (TDD where a peer-free seam exists; the group structure change is verified by the existing toolbar tests building groups - add no new test for the structure itself per the no-trivial-tests policy).
- [ ] **Step 2: Run the focused tests**: `mvn -q -pl jipipe-core -o test -Dtest='JIPipeDesktopToolBar*Test' -DfailIfNoTests=false`.
- [ ] **Step 3: Commit** `fix(#1400): table editor column icons, From/To ImageJ as Import/Export menu`

### Task 3: Image viewer plugin (managers + node registration icons)

**Files:**
- Modify: `plugins/jipipe-plugin-ij/src/main/java/org/hkijena/jipipe/plugins/imageviewer/legacy/plugins2d/roimanager/ROIManagerPlugin2D.java` (Invert selection -> edit-select-invert.png; Export to file -> document-export.png; Only selection -> object-select.png)
- Modify: `plugins/jipipe-plugin-ij/src/main/java/org/hkijena/jipipe/plugins/imageviewer/legacy/plugins3d/roimanager/ROIManagerPlugin3D.java` (same three)
- Modify: `plugins/jipipe-plugin-ij/src/main/java/org/hkijena/jipipe/plugins/imageviewer/legacy/plugins2d/spotsmanager/SpotsManagerPlugin2D.java` (Invert selection, Export to file, Set label to -> draw-text.png)
- Modify: `plugins/jipipe-plugin-ij/src/main/java/org/hkijena/jipipe/plugins/imageviewer/legacy/plugins2d/tracksmanager/TracksManagerPlugin2D.java` (same as spots)
- Modify: `plugins/jipipe-plugin-ij/src/main/java/org/hkijena/jipipe/plugins/imageviewer/legacy/plugins2d/filamentsmanager/FilamentsManagerPlugin2D.java` (Invert selection, Export to file)
- Modify: `plugins/jipipe-plugin-ij/src/main/java/org/hkijena/jipipe/plugins/imageviewer/legacy/plugins2d/measurementdrawer/MeasurementDrawerPlugin2D.java` (Export to file -> document-export.png)
- Modify: `plugins/jipipe-plugin-ij/src/main/java/org/hkijena/jipipe/plugins/imageviewer/legacy/plugins2d/maskdrawer/MaskDrawerPlugin2D.java` (Process ... -> morphology.png)
- Modify: `plugins/jipipe-plugin-ij/src/main/java/org/hkijena/jipipe/plugins/imagej/ImageJAlgorithmsPlugin.java` (merge-labels-to-thickness + merge-labels-to-bins -> merge.png; remove-border-labels -> delete.png) - verify the actual package path with glob; only the three icon arguments change

- [ ] **Step 1: Implement** the icon swaps (grep each file first; only the named actions change).
- [ ] **Step 2: Compile the plugin module**: `mvn -q -pl plugins/jipipe-plugin-ij -o compile` (plus `-am` if needed).
- [ ] **Step 3: Commit** `fix(#1400): manager toolbar icons de-duplicated, merge/remove node icons fixed`

### Task 4: Verification and close-out

**Files:** none (verification only). The controller pushes and posts the handoff note.

- [ ] **Step 1: Full core suite**: `mvn -q -pl jipipe-core -o test` -> 0 failures (baseline 2366 run / 2 pre-existing skips). Full reactor: `mvn -q -o compile -DskipTests` (timeout 600000 ms, never abort mid-run).
- [ ] **Step 2: Re-run the sweep audit** (the controller's ToolBarAction icon-grouping script) and confirm no adjacent same-icon pair with different functions remains in the approved list; report the residual same-icon uses (expected: same-function reuse and family icons only).
- [ ] **Step 3: Report** (no commit): suite numbers, compile result, audit findings; the controller pushes and posts the handoff note.
