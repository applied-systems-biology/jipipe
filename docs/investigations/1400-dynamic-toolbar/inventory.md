# WI #1400: Ribbon inventory and destination map

Investigation of every ribbon consumer, in preparation of the dynamic toolbar design.
Written 2026-11-29. Companion mockups live in `docs/superpowers/mockups/2026-11-29-dynamic-toolbar/`.

**Migration completed 2026-11-29:** every consumer of this inventory is migrated to the
toolbar API and the ribbon package is deleted (work item #1400, plan
`docs/superpowers/plans/2026-11-29-dynamic-toolbar-completion.md`). The "Proposed
destination" notes below describe the intent at investigation time; where the final
placement differs, the binding record is the spec's "Eye-verification rulings (2026-11-29)"
section in `docs/superpowers/specs/2026-11-29-dynamic-toolbar-design.md`.

Sources: code (all files importing `components.ribbon`), plus screenshots of the ImageJ image
data viewer taken 2026-11-29 (all five tabs).

## Decisions recorded so far

1. **Shape: A** (single adaptive row, no tab strip). Groups side by side, P1 collapsing
   (whole groups collapse, least important first, collapsed group becomes one labelled menu
   button, drawer as the final fallback).
2. **Agent control** moves out of the toolbar row into the data viewer window's **bottom
   toolbar (status bar) as an icon-only toggle**.
3. **The image viewer system will be replaced by a new one.** The legacy viewer's ribbon
   content is transient: the port into the new toolbar must stay minimal, and the new image
   viewer will be built against the new toolbar API directly.
4. **Domain-heavy operation sets move into dedicated dock panels** rather than onto the single
   row: for example, ROI list operations live in their own small toolbar inside the "ROI"
   dock panel. The dock panel system (`JIPipeDesktopDockPanel`, with per-plugin
   `buildDock` contributions) already exists and is the natural home for these.

## The inventory

Item counts are action widgets (buttons, toggles, checkboxes, component actions) per group.
"Window" rows are contributed by `JIPipeDesktopDataViewerWindow` and are shared by every
data viewer; the remaining rows are per-viewer or per-plugin contributions merged into the
same ribbon instance.

### Shared by all data viewer windows

| Source | Task | Band | Items | Proposed destination |
|---|---|---|---|---|
| Window | General | Data | 4 (Previous, "Row N/M", Next, Agent control) | Row: nav cluster (anchor). Agent control: status bar icon toggle (decision 2). "Row N/M" gets the row-jump menu it currently lacks |
| Window | General | Cache | 4 (Update cache menu, Trace, Auto-refresh, Refresh), only when cached | Row (priority 1) |
| Window | Export | Data | 2 (As files, Into directory) | Collapses into one "Export" menu button (priority 2) |
| Window | Export | Data table | 2 (As ZIP, Into directory), table data only | Merges into the same "Export" menu |
| Viewer: table | Table | General, Previews | 6 (Open as tab, Filter, Fit columns, Compact columns, Previews toggle, Size control) | Row (priority 3); also reachable from table context menu |
| Viewer: table | Export | Metadata, Table | 4 (To CSV/Excel, Open as table, As ZIP, As directory) | Merges into "Export" menu |
| Viewer: string | General | Edit, Tools | 4 (Undo, Redo, Prettify, External editor) | Row |
| Viewer: plot | General + Export | View, Plot | 5 (Refresh, As image menu, Copy menu) | Row |
| Viewer: parameters | (none) | (none) | 0 | - |
| Viewer: path | General | Path | 2 | Row |
| Viewer: OMERO | General | OMERO | 2 | Row |

### Legacy ImageJ image viewer (replacement pending, decision 3)

The viewer is a plugin composition: `JIPipeDesktopLegacyImageViewerPanel2D` contributes the
base groups, and six `plugins2d` contribute their own tasks or dock panels
(`DEFAULT_PLUGINS`: Calibration, PixelInfo, LUTManager, CompositeManager, ROIManager,
MeasurementDrawer; plus MaskDrawer where applicable).

| Source | Task | Band | Items | Proposed destination |
|---|---|---|---|---|
| Panel2D | General | View | 5 (Fit, Center, Zoom in, zoom % button, Zoom out) | Row (this is the viewer's primary interaction set) |
| Panel2D | Export | Image | 4 (ImageJ, 3D viewer, Napari, Save TIFF, each partly a menu) | "Export" menu |
| Panel2D | Export | Snapshot | 4 (To clipboard, To PNG current/all, To movie, "Export as displayed" checkbox) | "Export" menu |
| Panel2D | Animation | Export | 2 (To movie, FPS spinner) | "Export" menu (FPS as submenu item) |
| ROIManagerPlugin2D | 2D ROI | Select, Modify, Measure, List, View, Import/Export | 21 | ROI dock panel toolbar (decision 4); panel already exists via `buildDock` |
| MaskDrawerPlugin2D | Mask | Tools, Colors, Tweaks, Modify, Import/Export, Measure | 19 | Mask drawer dock panel toolbar; tool selection (pencil, flood fill, shapes) may stay as a compact row group while a mask drawing session is active |
| MeasurementDrawerPlugin2D | (mask-like) | (similar) | (similar) | Same as MaskDrawer |
| LUTManager / Calibration / PixelInfo / Composite | (none) | (none) | 0 (dock panels only) | Unaffected |
| ROIManagerPlugin3D | 3D ROI | Rendering, List, Selection, Modify, Measure, Import/Export | ~15 | 3D ROI dock panel toolbar |
| FilamentsManagerPlugin2D | Filaments | General, Modify, Measure, View, Visualization, Import/Export | ~15 | Filaments dock panel toolbar |
| SpotsManagerPlugin2D | Spots | General, Modify, Measure, View, Visualization, Import/Export | ~15 | Spots dock panel toolbar |
| TracksManagerPlugin2D | Tracks | Select, Modify, Measure, View, Visualization, Import/Export, Tools | ~18 | Tracks dock panel toolbar |

### Standalone windows (not data viewers)

| Window | Tasks | Items | Notes |
|---|---|---|---|
| Table editor (`JIPipeDesktopTableEditor`) | Rows, Select, View, Columns, General | ~15 | Single-toolbar window; P1 groups collapse within the window's own priority list (Rows and Columns before Select and View) |
| Data table UIs (extended single + multi) | Table, Export | ~11 each | Same groups as the viewer table rows above, plus the search toolbar that already exists below the ribbon |
| Result data slot tables (plain + merged) | Table, Export | ~6 each | Same mapping as table UIs |
| Cache browser (`JIPipeDesktopAlgorithmCacheBrowserUI`) | Cache, Import/Export, plus the embedded table UI's Table and Export groups | ~11 | Hosted as the graph editor's "Results" dock panel (and in the compartment editor's results panel, and as a standalone window via the node context action). Its groups become the Results panel's own toolbar, never the main row. Exact structure: "Displayed results" band (Data slot combo, Attach to AI chat), "Update" band (Update cache menu), "Data" band (Clear all, Clear outdated), "Import/Export" band (Import cache, Export cache) |
| Plot editor (`JFreeChartPlotEditor`) | (viewer-contributed) | ~5 | Row |
| Parameter table editor window | Targeted parameters (columns), Parameter sets (rows) | ~12 | Two groups; both can collapse independently |
| Project overview (user parameters) | Parameters | ~2 | Row |

## What the inventory changes about the design

1. **The single row is a budget, not a warehouse.** Total inventory is roughly 190 actions
   across ~30 task tabs. A one-row toolbar can hold perhaps 8 to 14 items at typical widths.
   The only way the arithmetic works is the split already recorded: high-frequency
   window/viewer operations on the row, domain-heavy sets in dock panels, everything else in
   the drawer and the command bar.
2. **The dock panel is the third pillar**, not an afterthought. The design must give dock
   panels a first-class "panel toolbar" concept (a compact toolbar rendered inside the dock
   panel header or top edge), because ROI, mask, filaments, spots, and tracks operations all
   land there. These panel toolbars can use the same item model as the main toolbar without
   needing the adaptive collapsing (panels have their own width, and their operation sets are
   small).
3. **The legacy image viewer is a migration special case.** Its five tabs dissolve into:
   View group on the row (Fit, Center, zoom), an Export menu, and plugin dock panels for
   ROI/mask/filaments/spots/tracks. The port should do the minimum that keeps the viewer
   usable, because the replacement viewer supersedes it.
4. **Plugin extensibility is a hard requirement.** `plugins2d` and any `JIPipeJavaPlugin`
   can contribute groups today via `rebuildRibbon(ribbon)`. The new toolbar API must expose
   the same extension point (contribute groups with priorities), or plugins lose their UI.
5. **Group composition must survive.** The cache browser demonstrates the second embedding
   pattern besides the viewer hook: it wraps a data table UI and merges that UI's groups
   (Table, Export) into the same ribbon next to its own (Cache, Import/Export). The new
   toolbar API needs the equivalent: a host merges groups contributed by an embedded
   component, with stable group identities.
6. **Agent-facing text.** The automation operations describe "the 'Agent control' toggle in
   the window's ribbon (Data band)". With the move to the status bar, these texts must be
   updated in the same change (`ViewerOperations`, `DataOperations`). The cache browser's
   "Attach to AI chat" button is a second agent-facing control; it stays in the Results
   panel toolbar, where it already lives.
