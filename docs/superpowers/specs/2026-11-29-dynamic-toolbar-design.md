# Dynamic toolbar (replaces the ribbon)

- Date: 2026-11-29
- Work item: [RGerst/jipipe#1400 "Replace ribbon with dynamic toolbar"](https://asb-git.hki-jena.de/RGerst/jipipe/-/work_items/1400)
- Status: design approved in brainstorming; ready for planning
- Companion material:
  - Mockups (approved as layout authority): `docs/superpowers/mockups/2026-11-29-dynamic-toolbar/01-shape-options.html`, `02-adaptive-policies.html`, `03-grading-ranking.html`
  - Ribbon inventory and destination map: `docs/investigations/1400-dynamic-toolbar/inventory.md`

## Intent and why

JIPipe's ribbon (`JIPipeDesktopRibbon`, tab strip plus 2 to 3 button rows plus band captions,
roughly 110 px of chrome) is space-inefficient, bunches operations on the left of each tab, and
has no width awareness. This change replaces it with a single adaptive toolbar in the style of
the Google Docs toolbar: one slim row of grouped operations that adapts to the window width,
with an overflow drawer for what does not fit. Roughly 190 actions across 30 ribbon tabs are
redistributed onto three surfaces (adaptive row, dock panel toolbars, menus/drawer/command bar)
so that the row stays a budget instead of a warehouse.

The data table viewers are the pilot because WI #1401 (cache viewer / data table UI overhaul)
builds directly on the result.

## Goals

- One adaptive toolbar row (approximately 36 px) replaces the ribbon everywhere the ribbon is
  used today.
- Whole-group collapsing with an overflow drawer; behavior is deterministic per width.
- Domain-heavy operation sets move into dedicated dock panel toolbars (ROI, Mask, Filaments,
  Spots, Tracks, 3D ROI, Results/cache browser).
- Plugin extensibility is preserved: anything that contributes ribbon groups today
  (`rebuildRibbon` hook, direct construction) must be able to contribute toolbar groups.
- Agent-facing texts stay correct: the automation operations no longer point at a ribbon.
- WI #1401 is unblocked: the data viewer window and the data table UIs are migrated first.

## Non-goals

- Replacing the legacy image viewer with the new image viewer system (separate effort). The
  legacy viewer receives only a minimal port to stay usable.
- User-configurable group priorities or customizable toolbars. Rankings are fixed product
  decisions per window, recorded next to the group definitions.
- Changes to the command bar (#1346), the search toolbars under table UIs, or any theming
  system.
- The feature work of WI #1401 itself (filtering, sorting, view profiles).
- Redesigning row navigation in the data viewer: the Row N/M control migrates as the plain
  indicator it is today (the caret shown for it in the mockups was dropped by decision), and
  WI #1401 owns any redesign of how row navigation works.

## Anti-goals (would make this a failure)

- Any hardcoded text-derived size in the new component (see the repo rule: measure, never
  assume).
- Reintroducing tabs, or horizontal-flow layout conventions anywhere in the component.
- Breaking plugin-contributed viewer UI: a plugin that today adds a ribbon group must keep a
  documented way to add a toolbar group.
- Rows whose contents change position on every resize (no item-level trimming; groups degrade
  as units).

## Constraints

- Java 21, Swing, FlatLaf-style theming via `ThemeUtils`/`UIUtils`; no new dependencies.
- Repo rules: no em or en dashes in code or prose; stable string literal IDs for anything
  persisted (group IDs are developer-facing only, but follow the same discipline); no Swing
  structure tests (the user verifies UI by eye); tests cover non-trivial logic only.
- The vertical layout convention for workflows is unaffected (this is window chrome).
- Dialog sizing rules are unaffected; the toolbar itself is a control inside a layout, so all
  of its dimensions derive from measurement.

## Approaches considered

### Shape of the toolbar (mockup 01)

- **A: single adaptive row, no tabs (chosen).** Approximately 36 px, closest to the work
  item's Google Docs model. Cost: every group competes for one row, so per-group grading
  carries the design, and the drawer plus the command bar carry discoverability.
- B: tabs stay, each tab becomes an adaptive row. Safest migration, but keeps the tab strip
  (approximately 62 px) and contradicts the work item's own argument that ribbons are often
  not needed.
- C: persistent primary row plus a context row. Stable positions, but approximately 74 px,
  and the window/context boundary blurs in viewers whose operations are both (the string
  viewer's external editor).

### Collapse policy (mockup 02)

- **P1: whole groups collapse, lowest tier first (chosen).** A group is expanded, collapsed
  to one labelled menu button, or in the drawer; it never sheds single items. Reads as
  deliberate, one rule to learn, easy to grade per window.
- P2: one ordered list, trim the tail item by item. Most content visible, but rows end
  mid-group and action locations shift with window size.
- P3: P1 plus one promoted primary button per collapsed group. Helpful until narrow widths
  force a second trimming rule; two-level grading is the most configuration to maintain.

### Where operations live (inventory)

- Single row for everything (rejected by arithmetic: 190 actions, maybe 14 row slots).
- **Three surfaces (chosen):** the adaptive row for window-level and primary viewer
  operations; dock panel toolbars for domain-heavy sets; menus (Export), the drawer, and the
  existing command bar for the rest.

## The design

### Component

New package `org.hkijena.jipipe.desktop.commons.components.toolbar` (my call on naming,
mirroring the ribbon package):

- `JIPipeDesktopToolBar`: the component. Same lifecycle as the ribbon: consumers call
  `clear()`, add groups and items, then `rebuild()`; the toolbar re-lays out from scratch.
- `JIPipeDesktopToolBar.Group`: stable string `id`, `label`, `Tier`, and an optional order
  value for ties within a tier. Group visibility is conditional (`setVisible(boolean)` plus a
  rebuild), which replaces both the ribbon's conditional tasks and its tab preselection
  (`selectTask`, `setSelectedIndex`): in a single-row toolbar every group is either visible,
  collapsed, or in the drawer, so "preselect a tab" has no equivalent and no longer needs one.
  Group IDs are unique per toolbar instance; where band labels collided across ribbon tasks
  (a "Data" band existed under both the General and the Export tasks), the migrating consumer
  prefixes with the former task name (for example `export.data`).
- `JIPipeDesktopToolBar.Item`: one or more `Component`s plus optional `JPopupMenu`, with the
  same convenience factories the ribbon's `Band` had: `addButton`, `addMenuButton`,
  `addToggle`, `addCheckBox`, `addComponent`. Item components are instances owned by the
  consumer and are re-added on rebuild (never cloned), so toggle state survives rebuilds
  exactly as it does today.

Tiers (my call, replacing raw integers): `ANCHOR`, `PRIMARY`, `SECONDARY`, `TERTIARY`.
`ANCHOR` never leaves the row. Collapse order is `TERTIARY` first, then `SECONDARY`, then
`PRIMARY`; ties within a tier degrade in reverse insertion order (my call; consumers can
override with the order value).

### Collapsing algorithm (P1, mockup 02/03)

Each group has three presentation states: `EXPANDED` (items on the row), `COLLAPSED_MENU`
(one button labelled with the group label plus a caret; the popup lists the group's items,
toggle state inline, submenus preserved), and `DRAWER` (listed in the overflow drawer under
the chevron; the group is not on the row at all).

The layout decision is a pure function, separated from Swing so it can be unit-tested:

- Input: available row width; ordered groups, each with tier, anchor flag, and measured
  widths for `EXPANDED` and `COLLAPSED_MENU` presentation.
- Output: per-group state plus whether the chevron is visible.
- Algorithm: start with all groups `EXPANDED`. While the row overflows and any group can
  degrade, degrade the lowest-tier, least-degraded group one step (`EXPANDED` becomes
  `COLLAPSED_MENU`; a `COLLAPSED_MENU` group of that tier becomes `DRAWER` before a higher
  tier expands anything), re-measure, repeat. `ANCHOR` groups never degrade. If nothing can
  degrade and the row still overflows, the row clips (same failure mode as today's ribbon;
  acceptable at pathologically small widths).
- Measurement uses real component preferred sizes (never assumed text sizes). Layout
  recomputes on resize (coalesced with a short debouncer, as the ribbon repaints today), on
  `rebuild()`, and on group visibility changes. The decision is not persisted; it is a
  deterministic function of width and content, so the same width always yields the same row.

A group whose expanded form is a single menu button (the "Export" pattern) is just an item of
kind menu button inside a normally-laid-out group; no special group state is needed.

### Drawer

The chevron sits at the right end of the row and only appears when at least one group is in
`DRAWER` state. It opens a popup panel below the row: one section per drawer group, headed by
the group label, items as rows with icon and label, toggles with visible check state,
submenus as submenus. Component items (combo boxes and similar) render as rows. Click-outside
and Escape close it. Keyboard access to these operations remains the command bar's job
(Ctrl+P); the drawer is mouse-first by design.

### Ribbon concept mapping

Every ribbon `Band` becomes a toolbar `Group`. The ribbon `Task` level dissolves: it was a
tab container, and tabs are gone. Consumers that used tasks as conditional contexts express
that with conditional group visibility instead. Consumers that used `selectTask` or
`setSelectedIndex` to preselect a tab (the parameter table editor, the ROI and mask drawer
node forms) lose that need with the tabs: their operation sets are all on one row, ordered by
tier, and mode-specific groups are shown or hidden by condition.

### Dock panel toolbars

Dock panels host domain-heavy operation sets in their own compact toolbar. Placement (my
call): the panel toolbar slots into the dock panel's existing toolbar area, the one
`setHideToolbars` already controls, not a new strip inside the panel content. Focus view and
panel collapse therefore keep their current semantics without extra coordination.

One panel toolbar per dock panel, composed: every plugin contributing to that panel merges
its groups via `getOrCreateGroup`, the same mechanism the cache browser uses with the wrapped
table UI. The rule for where an action lands during the plugin migration: actions that
operate on the list or settings panel (selection, measurement over listed items) go to the
panel toolbar; actions that operate on the image canvas view (zoom, fit, overlay rendering)
stay in the main row's View group. Placeholder items in the ribbon (bare `new JPanel()`
spacers) are dropped or realized into real items during migration, per item (builder
latitude).

Panels affected, from the inventory: ROI 2D and 3D, Mask drawer and Measurement drawer,
Filaments, Spots, Tracks, and the graph editor's Results (cache browser) panel. The dock
panel API keeps its `buildDock` contributions; a small addition exposes the panel toolbar
slot.

### Data viewer window assembly

- `BorderLayout.NORTH`: the `JIPipeDesktopToolBar` where the ribbon was.
- Status bar: **Agent control moves here** as an icon-only flat toggle (tooltip text
  unchanged in meaning: allow connected AI agents to navigate and close this window), placed
  with the other status toggles (focus view, always on top). State semantics unchanged:
  per-window, never persisted.
- Focus view continues to hide the toolbar row and dock toolbars together with the dock
  panels.
- Viewer hook: `JIPipeDesktopDataViewer.rebuildRibbon(JIPipeDesktopRibbon)` becomes
  `rebuildToolBar(JIPipeDesktopToolBar)`. All in-repo implementations migrate in the same
  change; no deprecated shim (consistent with the 6.0.0 approach of removing superseded APIs
  outright in this monorepo).
- Rebuild contract: the toolbar never observes child component visibility. Any condition that
  changes a group's contents or visibility (cached data appearing, a viewer switching, the
  preview size control appearing) is followed by an explicit `rebuild()` from the consumer,
  exactly the pattern `rebuildUI()` uses today. All measurement and layout run on the EDT;
  the layout solver stays pure arithmetic, fed measured widths by a small adapter.
- Standard groups of the data viewer window (from the inventory): Data (anchor: Previous,
  Row N/M as the plain indicator it is today, Next), Cache (priority 1: Update cache
  menu, Trace, Auto-refresh, Refresh; only when locally cached), Export (priority 2, one menu
  button: As files, Into directory, table ZIP, table directory, CSV/Excel, annotations as
  table), plus the active viewer's groups (table: Open as tab, Filter, Fit columns, Compact
  columns, Previews, Size; image: Fit, Center, zoom cluster; string: Undo, Redo, Prettify,
  External editor; and so on).

### Per-window rankings

Recorded in `docs/investigations/1400-dynamic-toolbar/inventory.md` and mockup 03, derived by
the rule: actions that change what is displayed outrank actions that change how it is
displayed; among equals, more frequently used wins; groups whose actions are reachable from a
context menu rank lowest. Each window's ranking is written next to its group definitions
during its migration. The table editor maps as: Rows and Columns visible, Select and View
collapse first.

### Composition and extension points

- Hosts merge groups from embedded components with stable group identities (the cache browser
  merges the wrapped table UI's Table and Export groups next to its own Cache and
  Import/Export groups; the data viewer window merges viewer groups next to its own). The
  toolbar API must make `getOrCreateGroup(id, label, tier)` idempotent for this.
- Plugin-facing: the ribbon's extension surface (`rebuildRibbon(ribbon)` on viewers, direct
  ribbon construction in plugins such as the legacy image viewer plugins) becomes the
  equivalent toolbar surface. Third-party code that used the ribbon classes gets a compile
  break with a clear replacement, not a silent behavior change.

### Agent-facing text updates (same change as the Agent control move)

- `api/automation/operations/ViewerOperations.java`: roughly five descriptions referencing
  "the window's ribbon (Data band)" or "the 'Agent control' toggle in the ribbon" are reworded
  to the status bar toggle.
- `api/automation/operations/DataOperations.java`: roughly two descriptions likewise.
- The cache browser's "Attach to AI chat" stays in the Results panel toolbar (icon already
  fixed to `mail-attachment.png`).

### Eye-verification rulings (2026-11-29, binding amendments)

The first by-eye pass on the pilot produced these rulings; they amend everything above:

1. **Selection components disassemble in popups.** A `JComboBox` item never renders as-is
   inside a collapsed-menu popup or the drawer (the combo's own dropdown floats detached and
   is unusable). It renders as a submenu headed by its accessible purpose, with one
   selectable row per combo element mirroring the current selection; picking a row sets the
   combo's selected item and fires its listeners. This applies everywhere popups mirror live
   components.
2. **Cache browser slimming.** The "Data slot" label before the slot combo is removed (the
   combo and its functionality stay). The flat cache import/export buttons are named
   "Import cache" and "Export cache" so they cannot be mistaken for a second "Export" of the
   shared menu. "Clear all" and "Clear outdated" move into their own low-tier group so the
   slot combo survives narrowing longer.
3. **Bottom toolbar under data tables.** The extended data table UI's bottom info row (the
   "N rows" label) becomes a bottom toolbar: the info label plus the preview state controls
   ("Enable previews" toggle, "Size" control) and other table-state controls. These leave the
   main row's Table group, which keeps the actions (Open as tab, Filter, Fit columns,
   Compact columns).
4. **The table editor migrates in this change** (pulled forward from stage 3): its ribbon
   tasks become toolbar groups, the data viewer window hosts them on the main row, the
   standalone editor window hosts its own toolbar, and the interim visible ribbons of the
   results-table and table-column viewers are removed.
5. **Stages 3, 4, and 5 land in this same change.** No intermediate state ships: the ribbon
   package is deleted, the remaining core windows and plugin viewers migrate, and plugin
   domain operation sets move into dock panel toolbars before this branch is considered for
   merge.

### Migration order (staged; every stage compiles and runs)

1. New component, pure layout solver, solver unit tests. No consumer changes yet.
2. Pilot, converted together because the window and the embedded table UIs share one
   composing toolbar instance: data viewer window (toolbar + status bar Agent control +
   automation texts), viewer hook rename, and the data table UIs (`ExtendedDataTableUI`,
   `ExtendedMultiDataTableUI`) with their viewers. After this stage the data viewer window is
   ribbon-free and demoable, and WI #1401 is unblocked.
3. Remaining core windows: table editor, result data slot tables (plain and merged), plot
   editor and plot display component, string viewer already covered by the hook, project
   overview parameters ribbon, parameter table editor window, `JIPipeDesktopFlexContentPanel`
   (`WITH_RIBBON` becomes `WITH_TOOLBAR`), cache browser as the Results panel toolbar.
4. Plugin viewers: legacy image viewer minimal port (View group on the row, Export menu,
   plugin operation sets into dock panel toolbars: ROI 2D/3D, Mask, Filaments, Spots,
   Tracks), path viewer, OMERO viewer, table column viewer. This includes the two node forms
   that embed their own legacy viewer assembly, `MaskDrawerFormData` and `ROIDrawerFormData`
   (they build a standalone ribbon today and preselect the Mask tab; with tabs gone the
   preselection need dissolves, and their mask/ROI tool groups come from the same plugin
   definitions as the image viewer's).
5. Delete the ribbon package and the `WITH_RIBBON` flag once no consumer remains. Public
   ribbon accessors (`getRibbon()` on the windows and UIs) are removed outright in the stages
   that convert their owners, with the toolbar accessor replacing them; the plugin extension
   surface is the `rebuildToolBar` hook and the toolbar API, so the compile break has a clear
   replacement path.

### Testing

- The layout solver is pure and unit-tested in jipipe-core: tier order, anchor immutability,
  expanded to menu to drawer transitions, tie-breaks, determinism at fixed width, and
  termination at tiny widths. These are the non-trivial contracts; per the test policy there
  are no Swing structure tests, and the user verifies the rendered row by eye in the running
  app.

### UX rulings round 2 (2026-11-30, work item comment; binding amendments)

Source: the work item comment of 2026-11-30 00:27. These rulings amend everything above. The
icon-only scope (dock panel toolbars included) was confirmed by the human partner on 2026-11-30.

1. **Managed types only.** Every control on a toolbar is a managed type created through the
   toolbar API; arbitrary components can no longer be added (the `Item` raw-component
   constructors become internal, closing that path). The managed set: button, menu button,
   toggle, check box, icon toggle (existing), plus combo box, indicator (non-interactive
   status text, e.g. Row N/M), and labelled control (an inline label plus one control, e.g.
   Size, FPS, Mask color, Highlight color; the label names a control, not an action, so it
   stays inline). Rendering normalizes all managed controls to one control height (measured,
   never assumed) and centers them vertically, so the row height is uniform regardless of
   content. All raw-item call sites (20 today: 18 in main sources, 2 in the screenshot
   test driver) migrate to the managed factories.

2. **Icon-only inline actions, system-wide.** Action buttons render icon-only on every
   surface, INLINE and PANEL rows alike. Labels appear only in menu mode: the collapsed group
   button (label plus caret), collapsed-menu popup rows, and drawer rows. The action carries
   its label as data on the wrapper (the live button no longer displays text); popup
   mirroring prefers the wrapper label, then button text, then tooltip. An action created
   without an icon falls back to inline text (safety net; no current call site needs it).
   Inline menu buttons render icon plus a small caret so their menu nature stays visible.
   Check boxes keep their inline label (a bare check box is unreadable; the factory currently
   has no call site).

3. **Menu-only groups.** A group can be marked menu-only: its only row presentation is the
   collapsed menu button (label plus caret); it never expands, and under width pressure it
   degrades to the drawer like any other group. PANEL mode renders a menu-only group as the
   same menu button. The solver receives the flag, starts such groups at COLLAPSED_MENU, and
   the new transitions are unit-tested with the rest of the pure solver. Applied at migration
   (product decisions, extendable after an eye pass): the cache browser's Export group
   (Import cache and Export cache live under the shared Export menu) and every plugin
   manager's Import/Export group (ROI 2D/3D, Mask, Filaments, Spots, Tracks).

4. **Definite bar height.** Every toolbar has one definite height: the standard control
   height (measured once from the managed types against the current font and look and feel)
   plus a fixed vertical padding (a pure gap, not a text-derived size). Row height never
   varies with content; controls are centered; PANEL mode applies the same standard to every
   wrapped row.

### UX rulings round 3 (2026-12-01, work item feedback; binding amendments)

Source: the human partner's feedback of 2026-12-01 with a screenshot of the running data viewer.
These rulings amend everything above, including round 2.

1. **Buttons at the app convention: 25x25 flat.** Every toolbar action button (button, toggle,
   icon toggle, inline menu button, collapsed group button, chevron) renders at the fixed flat
   25x25 size the rest of the app uses (`UIUtils.makeButtonFlat25x25` presentation: 3 px empty
   border, fixed 25x25 preferred/min/max). The definite-height contract of round 2 stays: the
   standard control height is measured from the reference set (which now contains 25x25
   buttons), shorter controls are raised to it and centered, and the bar height is the standard
   plus the vertical padding.

2. **One menu presentation: icon plus dropdown caret.** All dropdown menus render identically,
   regardless of whether they are inline menu buttons or collapsed menu-only groups: icon plus
   dropdown caret, no label text inline. Collapsed group buttons switch from label text to the
   group's menu icon (the first action in the group that carries a non-null icon; groups whose
   actions have no icon fall back to the label text). The group label survives as the button
   tooltip and in the popup rows, so nothing is lost. Confirmed by the human partner
   (option A) on 2026-12-01.

3. **Dedicated dropdown icon.** The new `actions/menu-drop-down.png` resource (16/24/32, dark
   and light) replaces `actions/caret-down.png` everywhere the caret marks a dropdown arrow
   (toolbar carets and composites, split buttons, popup triggers). Sites where caret-down means
   "move down", "next", or a spinner decrement keep caret-down. Every usage is audited and the
   classification is recorded in the implementation plan.

4. **Dedicated zoom control (new managed control type).** The three ad-hoc zoom presentations
   (the graph editor canvas panel with minus, percentage, and plus; the legacy image viewer's
   zoom-in, status, and zoom-out trio; the data preview "Size" control of the results panel
   tables) generalize into one reusable zoom control component with:
   - a binding interface: read and set the zoom, zoom in and out, and a zoom-changed
     notification so externally triggered zoom changes (shortcuts, wheel) update the status
     text;
   - a label text provider: the status text ("25%", "240 px");
   - a menu content provider: the preset rows and the custom-value entry per surface.
   The toolbar API gains a dedicated managed control type that renders the component inline,
   mirrors the menu rows in popups (titled submenu like a combo box), and reports the live
   label text as its popup and drawer label (the percentage changes at runtime, so the label
   is read from the control, not snapshotted). Adoption: the legacy image viewer (the zoom
   trio becomes one control; Fit and Center stay buttons), the results panel tables and the
   data batch table (replacing the "Size" preview control), and the graph editor toolbar
   (replacing the ad-hoc zoom panel). The Fluent 2 toolbar guidance (logical groupings,
   dividers, overflow rows with icon and text, brief tooltips) describes the target the
   toolbar already implements; drawer rows already carry icon plus text.

   Implemented-contract notes (final review of round 3, 2026-12-01): the binding carries a
   default-null {@code getStatusTooltip()} slot for the status button (the graph editor
   overrides it with its shortcut-aware tooltip), and when a group's zoom control is mirrored
   into a collapsed-menu or drawer popup, it renders as a titled submenu (the control is
   never reparented into the popup; its menu would otherwise float detached from the popup).

### UX rulings round 4 (2026-12-01, eye-pass feedback; binding amendments)

Source: the human partner's eye-pass feedback of 2026-12-01 (two screenshots). These rulings
amend everything above, including rounds 2 and 3.

1. **Wrapped existing icon-only buttons join the 25x25 convention.** Round 3 fixed the size of
   factory-created buttons, but the existing-control wrap path (for example `toggle(existing)`,
   `indicator(existing)`) kept the live control's old, smaller size - so toolbar toggles were
   ~20 px wide, their selected-state highlight painted as a small rounded square, and the
   pressed-state highlight of the 25x25 neighbors looked inconsistent. The wrap path applies the
   same fixed flat sizing (25x25, 3 px border) to wrapped icon-only buttons (blank text, icon
   present). Text-bearing controls and check boxes keep their natural width with height-only
   normalization. Pressed and toggled states already paint the identical rounded rect
   (the theme's toggle UI routes both states through one painter); with equal button sizes the
   highlights are identical too.

2. **The zoom control regains its border.** The old canvas zoom panel grouped `[-] status [+]`
   inside the app's control border; the reusable component dropped it. The component itself
   carries `UIUtils.createControlBorder()` plus a small inner padding (2 px vertical, 3 px
   horizontal), so every adoption surface (graph editor toolbar, legacy viewer, result panel
   tables, data batch table) shows the grouped look.

3. **Separator padding per the approved mockup.** The mockup spaces the group separator
   `margin: 0 5px` (11 px total); the implementation shipped a bare 1 px line with no padding
   (INLINE) and only the wrap-layout 4 px gaps (PANEL), which reads cramped. The separator
   carries a 5 px horizontal and 4 px vertical empty border, and the solver budget's separator
   constant becomes 11 (1 px line + 2 x 5 px) so width budgeting stays exact. PANEL wrap-layout
   gaps are unchanged.

## What is left to the builder

- Exact measuring implementation (preferred-size probes versus `FontMetrics`), the resize
  debouncer, and popup styling within the existing theme utilities.
- The dock panel toolbar slot API shape.
- Drawer rendering details (section headers, component-item rows) within the approved mockup.
- Tie-break order values per window where insertion order is not the natural order.
- The wording of reworded automation texts (keep the meaning: where the toggle lives and what
  it does).

### UX rulings round 5 (2026-12-01, second eye pass; binding amendments)

Source: the human partner's second eye pass (two screenshots plus one approved mockup,
`jipipe-dynamic-toolbar.png`) and two ruling answers given in the round-5 discussion. These
rulings amend everything above, including rounds 2-4.

1. **Toolbar designs.** The toolbar's visual presentation becomes a design, chosen per host and
   independent of the layout mode (the INLINE solver and the PANEL wrap stay as they are). Two
   designs:
   - **Flat design** (the current look; the default): transparent toolbar that shows the host's
     background, groups separated by the 11 px separator line. It stays for dock panel toolbars
     and every panel-hosted toolbar ("the current one is perfect for panels").
   - **Island design** (new; for main window toolbars): the toolbar paints the theme window
     background (`ThemeUtils.getCurrentStyle().getWindowBackground()`); every group renders as
     one rounded chip, a `RoundedLineBorder` in the theme border color (arc 5, the control
     border's rounded line) around the group's items with a small inner padding; chips are
     separated by a fixed gap instead of separator lines. A group that hosts a zoom control
     directly does not also show the zoom control's own control border there (the chip is the
     border; the component's default border is unchanged for every other host). The collapsed
     group menu button and every other group representation render inside the same chip shape;
     the drawer chevron stays unboxed. Left and right paddings (the approved mockup's
     "Invis. Spacer" regions) come from a width supplier with a change listener: in the data
     viewer they are derived from the dock panel's left/right column widths so the island row
     spans the content area, hosts without docks hardcode them. The supplier is read on every
     layout pass, and the listener covers changes that do not resize the toolbar (dock divider
     drag). The solver's available width subtracts the paddings, and the solver's inter-group
     budget input becomes design-specific (flat: the 11 px separator; island: the chip gap).
     Row height stays definite, per design. The measurement reads the decorated wrappers, so
     chip borders fold into the budget automatically.
   - Adoption this round: the data viewer window's main toolbar. Every other host keeps the
     flat design until ruled otherwise.

2. **Dock panel toolbars collapse into one line.** The multi-row wrap of the legacy image
   viewer's panel toolbars wastes space and reads badly. The plugins' panel toolbars switch
   from PANEL mode (wrap) to INLINE (solver): one row. The plugins' primary tool/selection
   groups are re-tiered to ANCHOR (never collapse; "selection tools stay visible"); every other
   group degrades through the solver's usual steps (expanded, collapsed menu, drawer). PANEL
   mode stays a mode of the component (its tests keep pinning it), but no dock panel toolbar
   uses it anymore.

3. **Icon centering in fixed-size buttons.** The "off-center toggled backgrounds" root cause is
   the factory button layout, not the painter (the toggle UI's highlight painter was already
   symmetric): `styleFlatButton` pins `SwingConstants.LEFT`, which shifts the 16 px icon left
   of center inside the fixed 25x25 box, so the rounded highlight reads off-center around the
   icon. Factory icon buttons center their content. Text-bearing buttons keep their natural
   width, where the alignment has no visual effect.

4. **The Size label goes.** The preview size control itself implies "size": the data table
   bottom toolbar's preview state controls keep the Enable previews toggle and the zoom
   control, without the Size label in front of it (the control's tooltip "Preview size" names
   it).

### UX rulings round 6 (2026-12-01, third eye pass; binding amendments)

Source: the human partner's third eye pass (screenshot of the island main toolbar in the real
app) plus the simplification order "just get rid of the dock-based spacing for now. Just
regular padding". These rulings amend round-5 ruling 1 (the island design); everything else
stands.

1. **Regular fixed padding instead of dock-based spacing.** The island design's side paddings
   are fixed regular padding (a design constant, default 8 px; eye-pass constant). The
   supplier-with-listener API and the data viewer's dock-derived wiring are removed: no host
   needs dynamic padding today, and the mechanism was the round's only source of stale or
   zero paddings (the real window rendered without the left padding). Reintroduce a dynamic
   supplier only if a host later needs one.

2. **The chips are filled with the theme panel color (white).** The strip keeps the gray
   window background (the dock-card surroundings), and every chip - expanded group and
   collapsed menu button - is filled with the theme's panel color, the white the dock cards
   show. Careful with the rounded rects: the chip fill is a plain rounded rectangle, and
   nothing may paint outside it (a naive implementation tends to flow out at the edges).

3. **Chips stretch to one consistent height.** Every chip (expanded wrapper and collapsed
   menu button) stretches vertically to the strip's inner height, so all chips share one
   height per row instead of their per-content preferred heights. The strip keeps its vertical
   padding so the chips' rounded corners stay fully inside the strip: the stretch must never
   push a rounded rect against or over the strip edge (the same "flows out" caution as above).
   The chevron stays unboxed and vertically centered. Row height stays definite.

4. **Eye-pass amendment (2026-12-02): the chip border line uses the panel color.** The chip
   border line color changes from the theme border color to the theme panel color, the same
   color the chip fill uses: the chip reads as a borderless white card instead of an outlined
   one. Made by the human partner during the eye pass of the running app and confirmed as
   binding.

### UX rulings round 7 (2026-12-02, icon de-duplication sweep; binding)

Source: the human partner's order to "sweep uses for same icons for different functions"
(screenshot: the data table toolbar's Fit columns and Compact columns sharing
zoom-fit-width.png), the codebase-wide audit (3,225 static icon references across 4,811 Java
files; 420 icons used more than once), and the human partner's visual approval of the
proposed replacements (before/after mockups). Classes deliberately left unchanged: node
family icons shared by design (all threshold nodes share one icon, and so on), generic CRUD
icons across dialogs (edit, copy, export, delete), and same-function reuse across windows
(the five Measure buttons sharing statistics.png).

1. **Icon-only controls that sit side by side must be distinguishable.** The approved
   replacements:
   - Data table toolbar (shared builder installToolBarGroups, the two result table UI
     copies, and the screenshot driver): Fit columns keeps zoom-fit-width.png; Compact
     columns becomes view-compact.png.
   - Selection groups of the ROI 2D, ROI 3D, Spots, Tracks and Filaments managers: Clear
     selection keeps edit-select-none.png; Invert selection becomes
     edit-select-invert.png.
   - Import/Export groups of the same five managers: Save settings keeps filesave.png;
     Export to file becomes document-export.png. MeasurementDrawerPlugin2D's lone Export
     to file joins the same icon (same function, same icon across windows).
   - Table editor Columns group: New string column becomes draw-text.png; New numeric
     column becomes format-number-percent.png.
   - Spots manager View group: Color by ... keeps colors-rgb.png; Set label to ...
     becomes draw-text.png. (Tracks has no Set label to button; its View group keeps
     Color by ... unchanged.)
   - ROI 2D and ROI 3D managers: Select all keeps edit-select-all.png; the "Only
     selection" list filter becomes object-select.png.
   - Project workbench cache browser: Clear all keeps clear-brush.png; Clear outdated
     becomes document-open-recent.png (matches the node cache browser).
   - Mask drawer Modify group: Process ... becomes morphology.png. configure.png stays
     the Settings icon everywhere.
   - DotSlideshow: the slide radios drop the xfce-wm-unstick/xfce-wm-stick icons and use
     the default radio presentation.
2. **Node registration icons fixed (copy-paste errors):** ij1-labels-merge-labels-to-thickness
   and ij1-labels-merge-labels-to-bins become merge.png (were insert-math-expression.png);
   ij1-labels-remove-border-labels becomes delete.png (was filter.png). The pre-change values
   were corrected during implementation: the multi-line registration calls made the sweep
   audit misattribute the icons.

**Eye-pass finding (2026-12-02, copy-paste residue):** the Spots and Tracks managers' Export
to file tooltips read "Exports ROI to a file"; their commands export spots and tracks,
respectively. The tooltips are corrected to name their own data type (the ROI manager keeps
its ROI wording, Filaments keeps its filaments wording).

3. **Table editor From/To ImageJ amendment (human ruling):** the two adjacent buttons are
   replaced by one menu-only "Import/Export" group, the established pattern of the cache
   browser's and mask drawer's import/export menus: item "From ImageJ" with
   document-import.png and item "To ImageJ" with document-export.png; the collapsed menu
   button shows the first item's icon plus caret (the established menu-only presentation).

4. **Verification re-run findings (2026-12-02, human rulings):** the audit re-run after the
   approved fixes caught two further conflicts of the same class, ruled by the human partner:
   - Data viewer window, Cache group: the "Auto-refresh" toggle becomes
     `actions/quickopen.png`; "Refresh" keeps `actions/view-refresh.png`.
   - Tracks manager, Measure group: "Measure edges" and "Measure tracks" are replaced by
     one menu button with `actions/kruler-west.png` (the established menuButton pattern),
     containing the two items with their existing actions and tooltips; the "Measure edges"
     tooltip (which read "Measures the tracks...") is corrected to name edges.

### UX rulings round 8 (2026-12-02, popup titles; binding)

Source: the human partner's order - the menus opened from dropdown buttons should carry a
title "like in the overflow menu - more consistent and user sees what the commands are
grouped by". Approved via question: the full scope, button menus titled by the button's
label.

1. **Every popup opened from a toolbar dropdown button carries a title header in the
   overflow menu's section-header style** (the bold label of the drawer's
   createSectionHeader):
   - Group menus (menu-only groups and groups degraded to their collapsed menu button):
     the title is the group's label.
   - Button menus (any toolbar action whose popup is shown: menuButton actions and plain
     buttons with an attached popup): the title is the action's label. For icon-only
     buttons the popup title is the only place the button's name exists.
   - Composite controls' own dropdowns route through the same seam as any button menu: the
     zoom control's zoom menu (the status button's dropdown) is attached to the zoomControl
     action's popup, so it is titled by the action's label (read from the control's
     tooltip) like a menuButton.
2. **The header is a plain bold label, not a selectable item**, inserted as the first
   component of the popup at show time, with an idempotent guard so per-show refills of the
   popup content stay clean (the header is re-inserted after a refill by the show-time
   check). Callers keep building their popups exactly as they do; the injection lives in
   the toolbar layer.
3. **Already-titled surfaces stay as they are:** the drawer keeps its per-group section
   headers; the combo-box and zoom submenus inside mirrored popups keep their existing
   titles; nested submenus are JMenus with their own visible titles and get no extra
   header.
4. **The popup is repacked when the header is inserted at show time**, so the header is
   inside the popup's bounds: the popup never opens shorter than its content, on first
   show, on re-shows, and on hosts that refill the popup every show. (The JDK popup paths
   pack the container before the contents become showing, so without a repack after the
   show-time insert the popup opens one header-height too short and its last row paints
   outside the bounds.)


