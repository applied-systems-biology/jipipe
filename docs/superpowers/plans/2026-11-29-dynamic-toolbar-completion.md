# Dynamic Toolbar Completion Plan (corrections + stages 3-5)

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Fold the eye-verification corrections into the pilot (combo disassembly, cache browser slimming, table bottom toolbar, table editor migration) and complete the migration end to end: every remaining ribbon consumer converts, plugin domain operation sets move into dock panel toolbars, and the ribbon package is deleted. After task 8 there is no ribbon code in the repository.

**Binding authority:** `docs/superpowers/specs/2026-11-29-dynamic-toolbar-design.md`, including the "Eye-verification rulings (2026-11-29)" section. The committed toolbar component (branch `1400-dynamic-toolbar`) is the API contract; where this plan's sketches disagree with committed code, the committed code wins.

**Global Constraints** (identical to the stage 1-2 plan): Java 21, offline Maven (`JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64 mvn -q -pl <modules> -o ...` from the repo root), no em/en dashes, no hardcoded text-derived sizes, no deprecated shims, no Swing structure tests (the human partner verifies by eye), stable string literal IDs, behavior parity for migrated operations (same actions, tooltips, icons, visibility conditions). Full reactor compile before each commit that touches plugins: `mvn -q -o compile -DskipTests` (repo root, timeout 600000 ms, never abort mid-run). Core suite: `mvn -q -pl jipipe-core -o test` (baseline 2332 run, 0 failures, 2 pre-existing skips).

**Popups in migrated code:** use `UIUtils.addPopupMenuToButton` plus per-show rebuild (the `addReloadablePopupMenuToButton` helper has a pre-existing pointer-outside bug and must not gain new callers; existing calls in migrated methods are replaced).

**UI screenshot pass (binding for every task that changes visible UI):** after implementation and before committing, the implementer extends `jipipe-core/src/test/java/org/hkijena/jipipe/desktop/UITestScreenshotDriver.java` (test-tree main-class dev tool; run under `xvfb-run -a` with the test classpath: `mvn -q -pl jipipe-core -o test-compile && mvn -q -pl jipipe-core -o dependency:build-classpath -Dmdep.outputFile=/tmp/opencode/jipipe-core-cp.txt && xvfb-run -a java -cp jipipe-core/target/classes:jipipe-core/target/test-classes:$(cat /tmp/opencode/jipipe-core-cp.txt) org.hkijena.jipipe.desktop.UITestScreenshotDriver <mode> <outDir>`), renders the migrated UI in its real theme at representative widths (wide + narrow) and with the relevant popups open, VIEWs each PNG, fixes anything a reasonable user would find broken (clipping, overlap, garbled layout, missing states), re-renders, and lists the PNG paths + judgments in the report. PNGs stay in the SDD workspace screenshots/ directory (uncommitted); the task reviewer receives the same paths and judges them too. This supplements, never replaces, the human partner's final by-eye pass.

## The two table families (binding for every task; never cross them)

JIPipe has two unrelated table worlds with different components, models, and actions. A
component, group builder, callback, or feature of one family must never be reused for the
other:

- **Data table family** (`JIPipeDataTable`, `JIPipeDataSlot`, `JIPipeDataTableInfo`):
  `JIPipeDesktopExtendedDataTableUI` and `JIPipeDesktopExtendedMultiDataTableUI` (they display
  a store of `JIPipeDataTable`), the cache browser (wraps the extended UI), the data viewer
  window's table viewer, and the result slot tables
  (`JIPipeDesktopResultDataSlotTableUI`, `JIPipeDesktopMergedResultDataSlotTableUI`; they
  display the `JIPipeDataTableInfo` of a `JIPipeDataSlot` and are their own component family
  with their own renderers - they are NOT the extended data table UI and have no
  open-as-tab/filter callbacks). Features of this family: data annotations, previews
  (`JIPipeDesktopDataPreviewControlUI`), string representations, export-as-files by
  annotations.
- **Excel-like family** (`ResultsTableData`): `JIPipeDesktopTableEditor` (JXTable over a
  `ResultsTableData` model, undo buffer, cell editing, From/To ImageJ), hosted by
  `ResultsTableDataViewer` and `TableColumnDataViewer` in the data viewer window and by the
  standalone editor window. No previews, no annotations, no data-slot semantics.
- **Parameter table editor window**: its own third domain (parameter sets over JXTable). It
  shares nothing with either family.

Concrete consequences: the bottom toolbar (task 2) exists only in the extended data table UIs
(the only family with previews and an info label). The result slot tables keep their preview
controls in their own toolbar groups (their SOUTH area hosts the selected-row form). The table
editor's file actions are never merged into the data viewer window's shared Export menu
(different data family, different scope); when a table-editor viewer is active, its `file`
group coexists with the window's `export` group. `JIPipeDesktopDataTableToolBarGroups` serves
only the extended data table UI family; `buildExportMenu` is family-agnostic (a toolbar-level
helper taking a supplier of menu items) and may be reused.

## Task list

| Task | Scope | Depends on |
|---|---|---|
| 1 | Combo disassembly in popups; cache browser slimming | - |
| 2 | Bottom toolbar under data tables (previews + size leave the row) | - |
| 3 | Table editor migration (+ results-table/table-column viewer shims removed) | B |
| 4 | Remaining core consumers: result slot tables, project overview, parameter table editor, flex panel flag | B |
| 5 | Dock panel toolbar rendering (PANEL mode toolbars become visible) | - |
| 6 | Legacy image viewer port (panel 2D groups, ImagePlus viewer, mask/ROI form datas) | E |
| 7 | Plugin managers into dock panel toolbars (ROI 2D/3D, Mask, Measurement, Filaments, Spots, Tracks) | E, F |
| 8 | Stage 5: delete the ribbon package and all references | A-G |

Tasks 1, 2, 5 are independent and can run in parallel; 3/4 need 2; 6 needs 5; 7 needs 5+6; 8 is last.

---

### Task 1: Combo disassembly and cache browser slimming

**Files:**
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/commons/components/toolbar/JIPipeDesktopToolBarMenus.java`
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/cache/JIPipeDesktopAlgorithmCacheBrowserUI.java`
- Test: `jipipe-core/src/test/java/org/hkijena/jipipe/desktop/commons/components/toolbar/JIPipeDesktopToolBarMenusTest.java` (new)

**Requirements:**

- [ ] **Step 1: Write the failing test** for combo disassembly: build a `JIPipeDesktopToolBar`, add a group with an item holding a `JComboBox` with three elements (one selected), call `JIPipeDesktopToolBarMenus.fillCollapsedMenu` on a fresh `JPopupMenu`, and assert: the popup contains one `JMenu` submenu; the submenu contains one selectable row per combo element; the row of the selected element is selected; the rows are `JRadioButtonMenuItem`-style exclusives (or checkbox rows that set the selection). Also assert the combo component itself is NOT a child of the popup. A second test covers `fillDrawer` the same way (one section, combo rows inside). Third test: a group with a combo AND a button renders both (submenu + button row).

- [ ] **Step 2: Run it** (`mvn -q -pl jipipe-core -o test -Dtest=JIPipeDesktopToolBarMenusTest`): must fail (combo currently renders as-is).

- [ ] **Step 3: Implement disassembly** in `JIPipeDesktopToolBarMenus.addMirroredRow`: before the generic as-is branch, handle `JComboBox`: create a `JMenu` titled from the combo's tooltip (or "Selection" if none, and if the combo has an accessible name use it), with one `JRadioButtonMenuItem` per combo element (display text: `String.valueOf(element)`, or if the element is null use the combo's tooltip; selecting a row calls `combo.setSelectedItem(element)` on the EDT, which fires the combo's action listeners; keep the rows in a `ButtonGroup`-like exclusivity by checking selection state at build time). Elements that are `null` (the cache browser's "All outputs" slot) render as a row labelled from the combo's `getToolTipText()` fallback "All". Document the contract on the class Javadoc. Non-combo component items keep today's as-is rendering (drawer rows). Never add the live combo itself to a popup.

- [ ] **Step 4: Cache browser slimming** in `JIPipeDesktopAlgorithmCacheBrowserUI.initializeDataTableAdditionalToolBar`: (1) remove the `JLabel("Data slot")` and the strut - the item is the combo alone (keep the combo, its model, renderer, and listener exactly as they are); (2) rename the flat buttons to "Import cache" ("Imports the whole cache from a directory") and "Export cache" ("Exports the whole cache into a directory"); (3) move "Clear all" and "Clear outdated" into a new group `cache-manage` (label "Manage", `Tier.TERTIARY`); the `cache` group keeps the combo, Attach to AI chat, and Update cache.

- [ ] **Step 5: Run** the new test + `JIPipeDesktopToolBarSolverTest`, `JIPipeDesktopToolBarGroupCompositionTest`, `JIPipeDesktopToolBarTierOrderTest`, `JIPipeDesktopDataTableRowJumperTest`, then the full core suite. Commit: `fix(#1400): disassemble combos in toolbar popups, slim the cache browser toolbar`.

---

### Task 2: Bottom toolbar under data tables

**Files:**
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/datatable/JIPipeDesktopExtendedDataTableUI.java`
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/datatable/JIPipeDesktopExtendedMultiDataTableUI.java`
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/datatable/JIPipeDesktopDataTableToolBarGroups.java`
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/cache/JIPipeDesktopAlgorithmCacheBrowserUI.java` (only if its toolbar groups reference removed parameters)

**Requirements:**

- [ ] **Step 1: Bottom toolbar** in `JIPipeDesktopExtendedDataTableUI` (data table family only): the SOUTH area (today the bare `infoLabel`) becomes a bottom toolbar: a single-row panel (`BorderLayout`: info label WEST, the state controls EAST, or a horizontal box info label + glue + controls - pick what matches existing status-bar patterns in the codebase, e.g. `JIPipeDesktopDataViewerWindow`'s status bar). Controls: the "Enable previews" toggle and the "Size" control (`JIPipeDesktopDataPreviewControlUI`), moved from the toolbar row. Both keep their exact current behavior (same setting reads/writes, same listeners). The bottom toolbar is always visible with the table (no collapse logic; it is a status bar, not an adaptive row). Same change in `JIPipeDesktopExtendedMultiDataTableUI` for its preview band items. The Excel-like family (table editor) and the result slot tables get NO bottom toolbar: the editor has no previews, and the result slot tables' SOUTH area hosts their selected-row form (they keep their preview controls in their own toolbar groups, task 4).

- [ ] **Step 2: Slim the Table group**: `installToolBarGroups` loses the `togglePreviews` parameter and no longer adds the Previews toggle or the Size row; it keeps Open as tab, Filter, Fit columns, Compact columns. Update the Javadoc and both callers.

- [ ] **Step 3: Verify**: full core suite + reactor compile. Commit: `feat(#1400): bottom toolbar under data tables hosts preview state controls`.

---

### Task 3: Table editor migration

**Files:**
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/tableeditor/JIPipeDesktopTableEditor.java`
- Modify: `plugins/jipipe-plugin-ij/src/main/java/org/hkijena/jipipe/plugins/imagejdatatypes/display/viewers/ResultsTableDataViewer.java`
- Modify: `plugins/jipipe-plugin-tables/src/main/java/org/hkijena/jipipe/plugins/tables/display/TableColumnDataViewer.java`

**Group mapping** (ribbon task -> toolbar group; same actions, tooltips, icons 32->16 per the established convention; large buttons become flat `JIPipeDesktopToolBarAction.button`):

| Ribbon task/band | Group id | Tier, order | Items |
|---|---|---|---|
| General/Edit + General/Data | `edit` | PRIMARY, 0 | Undo, Summarize, Apply function (menu, per-show rebuild), Plot |
| General/File + General/Import/Export | `file` | SECONDARY, 1 | Open, Save, Clone, From ImageJ, To ImageJ |
| Rows/Add/Delete | `rows` | PRIMARY, 2 | Add row, Delete selection |
| Columns/Add/Delete + Columns/Modify | `columns` | PRIMARY, 3 | New string column, New numeric column, Duplicate, Delete, Rename, To string column, To numeric column |
| Select/* | `select` | SECONDARY, 4 | Invert selection, Select whole row, Select equivalent rows, Select whole column |
| View/Columns | `view` | TERTIARY, 5 | Auto-size columns |

- [ ] **Step 1: Convert the editor**: field `JIPipeDesktopRibbon ribbon` -> `JIPipeDesktopToolBar toolBar = new JIPipeDesktopToolBar()`; `rebuildRibbon()` -> `rebuildToolBar()` filling the groups above; `getRibbon()` -> `getToolBar()`; `setRibbon` removed. `openWindow` swaps `editor.getRibbon()` for `editor.getToolBar()` at `BorderLayout.NORTH` of the content pane (the editor stays CENTER - the exact hosting the ribbon had; no wrapper panel needed in a bare JFrame). The Apply function button switches to `UIUtils.addPopupMenuToButton` + per-show rebuild.
- [ ] **Step 2: Convert the two viewers**: the editor exposes `buildToolBarGroups(JIPipeDesktopToolBar toolBar)` (adds its groups into a foreign toolbar, used by the viewers) and `rebuildToolBar()` (clear + fill + rebuild, used by the standalone window). `ResultsTableDataViewer.rebuildToolBar(toolBar)` calls `tableEditor.rebuildToolBar(); tableEditor.buildToolBarGroups(toolBar);`. The viewer's `rebuildDock` drops the interim wrapper (back to `dockPanel.setMainComponent(tableEditor)`); the interim ribbon fields are deleted. Same for `TableColumnDataViewer`. The editor's `file` group is NOT merged into the window's `export` group: it is the Excel-like family's own file handling (Open, Save, Clone, From/To ImageJ) and coexists with the window's data-table Export menu.
- [ ] **Step 3: Verify**: reactor compile (both plugin modules), core suite. Commit: `feat(#1400): table editor migrates to the toolbar`.

---

### Task 4: Remaining core consumers

**Files:**
- `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/resultanalysis/JIPipeDesktopResultDataSlotTableUI.java`
- `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/resultanalysis/JIPipeDesktopMergedResultDataSlotTableUI.java`
- `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/settings/JIPipeDesktopProjectOverviewUI.java`
- `jipipe-core/src/main/java/org/hkijena/jipipe/plugins/parameters/library/table/ParameterTableEditorWindow.java`
- `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/commons/components/panels/JIPipeDesktopFlexContentPanel.java`

**Requirements:**

- [ ] **Step 1: Result slot tables (plain + merged)**: these are their own component family in the data table world (they display the `JIPipeDataTableInfo` of a `JIPipeDataSlot` with their own renderers); they build their OWN groups from their own actions - do NOT reuse `JIPipeDesktopDataTableToolBarGroups.installToolBarGroups` (it is bound to the extended data table UI's callbacks). Reusable: the family-agnostic `buildExportMenu` helper for the single-Export convention (their export bands merge into one Export menu: As files, To CSV/Excel, Open as table). Their Table group (Fit columns, Compact columns, Enable previews, Size) and data group (Open directory) are built directly; the preview controls STAY in the toolbar group (their SOUTH area hosts the selected-row form - no bottom toolbar here). Both UIs keep their toolbar-in-`menuContainerPanel` hosting and their search toolbar.
- [ ] **Step 2: Project overview**: `userParametersRibbon` -> a `JIPipeDesktopToolBar` hosted where the ribbon was (NORTH of the user parameters container); groups `parameters` (PRIMARY: Modify band items) and `parameters-view` (SECONDARY: View band items), rebuilt in the same method that rebuilds today.
- [ ] **Step 3: Parameter table editor**: its own domain (parameter sets over JXTable; shares nothing with the two table families). `contentPanel.getRibbon()` goes away with the flex panel's ribbon (step 4): the window owns a `JIPipeDesktopToolBar` hosted NORTH of the content panel's content (flex-row pattern); groups `parameter-columns` (PRIMARY: Add custom, Add from node menu, Delete selected columns) and `parameter-rows` (PRIMARY: Add parameter set, Generate rows menu, Replace selected menu, Delete selected rows) and `parameter-select` (SECONDARY: Whole row, Whole column). The ribbon tab preselection (`setSelectedIndex(1)`) is deleted with the tabs: no replacement needed.
- [ ] **Step 4: FlexContentPanel**: remove the `ribbon` field, `WITH_RIBBON`, `getRibbon()`, and the ribbon arm of `rebuildLayout` (`topPanel` becomes just the tool bar panel). Verify no remaining callers (`grep -rn "WITH_RIBBON\|getRibbon()" --include=*.java` over all main trees returns nothing outside the ribbon package after this task and task 3).
- [ ] **Step 5: Verify**: reactor compile + core suite. Commit: `feat(#1400): remaining core windows migrate to the toolbar`.

---

### Task 5: Dock panel toolbar rendering

**Files:**
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/utils/ui/JIPipeDesktopDockPanel.java`

**Requirements:**

- [ ] **Step 1: Render `panelToolBars`**: when a panel is displayed (its component is shown in the dock content area), the panel's `JIPipeDesktopToolBar` (set via the existing storage-only `setPanelToolBar`) renders directly above the panel component (a wrapper panel: `boxVertical(panelToolBar, panelComponent)` or the equivalent NORTH/CENTER BorderLayout - match how the dock content assembles panel components today). A panel without a toolbar renders exactly as today. The toolbar must be in `Mode.PANEL` semantics: no collapsing, groups left to right (the component already implements this; `setPanelToolBar` callers create it with `new JIPipeDesktopToolBar(Mode.PANEL)`). Hiding: `hideToolbars` (focus view) hides the panel toolbar together with the panel content exactly as it hides the panel today (if the whole dock area collapses, nothing more is needed - verify in code and state it in the report).
- [ ] **Step 2: Verify**: core suite + reactor compile. Commit: `feat(#1400): dock panels render their panel toolbars`.

---

### Task 6: Legacy image viewer port

**Files:**
- `plugins/jipipe-plugin-ij/src/main/java/org/hkijena/jipipe/plugins/imageviewer/legacy/JIPipeDesktopLegacyImageViewer.java`
- `plugins/jipipe-plugin-ij/src/main/java/org/hkijena/jipipe/plugins/imageviewer/legacy/JIPipeDesktopLegacyImageViewerPanel2D.java`
- `plugins/jipipe-plugin-ij/src/main/java/org/hkijena/jipipe/plugins/imageviewer/legacy/api/JIPipeDesktopLegacyImageViewerPlugin.java` (+ the 2D variant)
- `plugins/jipipe-plugin-ij/src/main/java/org/hkijena/jipipe/plugins/imagejdatatypes/display/viewers/ImagePlusDataViewer.java`
- `plugins/jipipe-plugin-ij-algorithms/src/main/java/org/hkijena/jipipe/plugins/imagejalgorithms/nodes/forms/MaskDrawerFormData.java`, `ROIDrawerFormData.java`
- The six plugins2d classes' `buildRibbon` signatures (minimal: see G for their operation sets)

**Requirements:**

- [ ] **Step 1: Hook rename** on `JIPipeDesktopLegacyImageViewerPlugin(2D)`: `buildRibbon(JIPipeDesktopRibbon)` -> `buildToolBar(JIPipeDesktopToolBar)`. In this task the base panel 2D ports its own bands; the plugins' operation bodies move in task 7 (their `buildToolBar` bodies may temporarily add their groups to the main toolbar in this task, and task 7 moves them to panel toolbars - implementer's choice, but the END state after G is: plugin operation sets live in panel toolbars, not the main row).
- [ ] **Step 2: Panel 2D groups**: View band -> group `view` (PRIMARY: Fit, Center, Zoom in, zoom status menu button, Zoom out); Export bands (Image, Snapshot) + Animation band -> items merged into the shared `export` group as one menu (ImageJ raw/rendered, 3D viewer raw/rendered, Napari raw/rendered, Save TIFF raw/rendered, clipboard, PNG current/all, To movie + FPS control as a component row, "Export as displayed" checkbox) - component rows (FPS spinner, checkbox) render per the popup contract (non-combo components as-is in popups; the FPS spinner is acceptable as a row). Tier: SECONDARY.
- [ ] **Step 3: ImagePlusDataViewer**: interim ribbon deleted; `rebuildToolBar(toolBar)` delegates to `legacyImageViewer.buildToolBar(toolBar)` (which clears, fills view + export + plugin contributions, rebuilds); `rebuildDock` unchanged (buildDock).
- [ ] **Step 4: Form datas**: `MaskDrawerFormData`/`ROIDrawerFormData` replace their standalone `JIPipeDesktopRibbon` with a `JIPipeDesktopToolBar` (INLINE) hosted where the ribbon was (NORTH); `ribbon.selectTask("Mask")` is deleted (no tabs, no preselection); `imageViewerPanel.buildRibbon(ribbon)` becomes the toolbar equivalent.
- [ ] **Step 5: Verify**: `mvn -q -pl plugins/jipipe-plugin-ij,plugins/jipipe-plugin-ij-algorithms -am -o compile -DskipTests` + core suite. Commit: `feat(#1400): legacy image viewer ports to the toolbar`.

---

### Task 7: Plugin managers into dock panel toolbars

**Files:** `ROIManagerPlugin2D`, `MaskDrawerPlugin2D`, `MeasurementDrawerPlugin2D` (in `plugins/jipipe-plugin-ij`), `ROIManagerPlugin3D` (`plugins/jipipe-plugin-ij-3d`), `FilamentsManagerPlugin2D` (`plugins/jipipe-plugin-ij-filaments`), `SpotsManagerPlugin2D`, `TracksManagerPlugin2D` (`plugins/jipipe-plugin-ij-trackmate`).

**Requirements:**

- [ ] **Step 1: Per plugin**: the operation set that `buildRibbon` added to the main ribbon becomes a PANEL-mode toolbar on the plugin's own dock panel: in `buildDock` (or the panel setup path), create `JIPipeDesktopToolBar(Mode.PANEL)`, add the plugin's groups (keep the band grouping as group labels: Select, Modify, Measure, List, View, Import/Export, Tools - tiers: all PRIMARY unless the plugin has more than ~3 groups, in which case Select/View groups are SECONDARY), and register via `dockPanel.setPanelToolBar(panel, toolBar)`. The plugin's `buildToolBar` main-toolbar contribution from task 6 is emptied (plugins no longer add to the main row). List-panel actions (selection, measurement over listed items) stay with the panel; canvas-view actions (zoom, fit, overlay rendering) would stay in the main row's View group - per the spec's list-vs-canvas rule, but only where such actions exist.
- [ ] **Step 2: Placeholder items** (bare `new JPanel()` spacers in ribbon bands) are dropped; popup-bearing buttons keep their popups (per-show rebuild where they reload).
- [ ] **Step 3: Verify**: `mvn -q -pl plugins/jipipe-plugin-ij,plugins/jipipe-plugin-ij-3d,plugins/jipipe-plugin-ij-filaments,plugins/jipipe-plugin-ij-trackmate -am -o compile -DskipTests` + core suite. Commit: `feat(#1400): plugin manager operation sets move into dock panel toolbars`.

---

### Task 8: Delete the ribbon

**Files:** the 7 classes in `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/commons/components/ribbon/`; any remaining import.

**Requirements:**

- [ ] **Step 1: Gates** (all must be empty before deletion): `grep -rn "JIPipeDesktopRibbon\|components.ribbon\|WITH_RIBBON\|RibbonAction" --include='*.java' jipipe-core/src/main plugins/*/src/main | grep -v "components/ribbon/"` - every hit must be resolved (the known last holdouts: `toggleAutoRefreshFromCache` in `JIPipeDesktopDataViewerWindow` is a `JIPipeDesktopSmallToggleButtonRibbonAction` re-wrapped into the toolbar - convert it to a `JIPipeDesktopToolBarAction.toggle`).
- [ ] **Step 2: Delete** the ribbon package. Run the full reactor compile + core suite. Grep again: zero references repo-wide (src, test, resources).
- [ ] **Step 3: Docs**: update the inventory's "Proposed destination" notes only where the outcome differs (one short paragraph at the top: migration completed, see the spec's eye-verification rulings). Commit: `feat(#1400): delete the ribbon package`.

---

## Self-Review

- **Spec coverage:** eye-verification rulings 1 (task 1), 2 (task 1), 3 (task 2), 4 (task 3), 5 (tasks 4-8). Stage 3 remaining windows: tasks 3 + 4. Stage 4: tasks 6 + 7 (+ task 3 viewers). Stage 5: task 8. Dock panel toolbar rendering (stage-3 leftover): task 5.
- **Sequencing:** 5 before 6/7 (rendering must exist before plugins register toolbars); 2 before 3/4 (bottom toolbar pattern established); 8 strictly last.
- **Parity:** every migrated operation keeps action, tooltip, icon, and visibility condition; icons drop 32->16 per the established convention.
- **Known non-goals:** WI #1401 row navigation redesign; the new image viewer system; user-configurable priorities.
