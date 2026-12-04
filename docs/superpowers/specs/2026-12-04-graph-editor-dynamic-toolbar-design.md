# Graph editor toolbar on the dynamic toolbar

- Date: 2026-12-04
- Work item: [RGerst/jipipe#1433 "Dynamic toolbar for graph editor toolbar"](https://asb-git.hki-jena.de/RGerst/jipipe/-/work_items/1433)
- Status: design approved in brainstorming (flat design per user ruling); ready for planning
- Companion material: the toolbar component and its rulings live in
  `docs/superpowers/specs/2026-11-29-dynamic-toolbar-design.md` (work item #1400)

## Intent and why

The graph editor toolbar is the last toolbar host on a plain Swing `JToolBar`
(`JIPipeDesktopGraphEditorUI`, built once in `initialize()` with raw `add` calls and a
right-aligned glue segment). At narrow window widths the row clips at its right edge:
undo/redo, the layout menu, the snapshot menu, the map toggle, and the zoom control
disappear entirely (the work item's narrow-width screenshot). Every other toolbar host was
migrated to the adaptive toolbar in work item #1400; this change ports the graph editor
toolbar onto the same component so the row degrades per group and nothing becomes
unreachable.

## Goals

- The row adapts to the editor's width: groups degrade as units (collapsed menu button,
  then the drawer chevron); the row never silently clips its right side.
- The editor tools stay on the row at any width (ANCHOR tier, the established
  "selection tools stay visible" precedent of the image viewer panel toolbars).
- The zoom control stays on the row as long as possible: its own PRIMARY group, degrading
  only after every lower-tier group.
- The selection-dependent context buttons keep their dynamic behavior: visible only when
  the current selection matches at least one toolbar action, rebuilt on every selection
  change.
- Undo/redo, layout menu, snapshot menu, map toggle, zoom control, and every tool keep
  their exact behavior, icons, and shortcut-aware tooltips.
- Flat design (ruling 2026-12-04: island makes the design unbalanced here).

## Non-goals

- No island design on this host.
- No changes to the dormant `JIPipeDesktopGraphEditorToolBarButtonExtension` extension
  point (registered by no plugin, consumed by no call site since the ribbon removal; a
  separate effort if it is ever revived).
- No persistence of degrade state: per #1400 the layout decision is a deterministic
  function of width and content, recomputed on every resize.
- No changes to tool behavior, tool shortcuts, the context action set, or the floating
  map logic.
- No new permanent tests. The port is UI wiring verified by eye in the running app
  (UI test policy); the one non-trivial addition (the popup refill hook, below) is
  unit-tested.

## Approaches considered

1. **Island design** (rejected by ruling 2026-12-04): consistent with the data viewer
   window, but the graph editor toolbar sits directly above the canvas in the dock-card
   context; chips read unbalanced here.
2. **Flat design, single solver row** (chosen): reproduces today's look (transparent row,
   separator lines between groups) and gains the solver degradation for free.
3. **Keep the plain `JToolBar` and hand-roll an overflow** (rejected): reimplements the
   solver with none of its tested contracts.

## The design

### Component

`JIPipeDesktopGraphEditorUI.toolBar` becomes a `JIPipeDesktopToolBar` (INLINE mode; the
flat design is the default and stays). The field is private today with no accessor and
stays private. It remains `BorderLayout.NORTH` of the editor's main panel, outside the map
overlay.

### Groups and per-window ranking

Recorded per the #1400 rule (what is shown outranks how it is shown; frequent wins;
context-menu-reachable ranks lowest):

| id | label | tier, order | contents |
|----|-------|-------------|----------|
| `tools` | Tools | ANCHOR, 0 | every registered toggleable tool in category+priority order (No tool, Move nodes, Connect slots, Rewire, then the notes tools). Each toggle carries the tool name as label data and the shortcut-aware tooltip |
| `edit` | Edit | PRIMARY, 0 | undo, redo (the group exists only when a history journal is present, as today) |
| `zoom` | Zoom | PRIMARY, 1 | the existing `JIPipeDesktopZoomControlUI` wrapped via `zoomControl()`; the canvas binding, zoom menu rows, and shortcut-aware status tooltip are unchanged |
| `context` | Selection | SECONDARY, 0 | one button per `GraphInteractiveObjectUIContextAction` with `isDisplayedInToolbar()` that matches the current selection; the group is hidden when that set is empty |
| `view` | View | SECONDARY, 1 | layout menu button, snapshot (export) menu button, map toggle, center-view action tool |

Row order at ample width: tools | edit | zoom | context | view (the right-aligned segment
of today's row reflows next to the tools; that is the established convention of every
ported host). Under width pressure `view` and `context` collapse to menu buttons first,
then enter the drawer, then `edit`; `zoom` and `tools` stay on the row the longest.

### Mechanics

- `initialize()` builds the groups in place of the old add sequence;
  `contextToolbarInsertLocation`, the glue, and the manual separators are gone.
- `updateContextToolbar()` clears the `context` group (`Group.clear()`), adds fresh
  managed buttons for the matching actions, sets the group visible exactly when the set is
  non-empty, and calls `toolBar.rebuild()` (EDT, as today via `updateSelection()`).
- Tool toggles are created through `JIPipeDesktopToolBarAction.toggle(...)` with
  `selectTool` as the consumer; the live `JToggleButton` (the action's first component) is
  kept in `toolToggles`, so `selectTool`'s selection sync is unchanged.
- The map toggle is created the same way; its live button stays in the `mapToggle` field
  so `applyMapState`/`setMapVisible` sync unchanged.
- The layout and snapshot menus are `menuButton` actions inside the `view` group with
  their popups refilled on show via a `PopupMenuListener` (the established pattern of the
  table editor's "Apply function" menu).
- Buttons render icon-only at the app's 25x25 flat convention (today 32x3) like every
  ported host.

### One API addition: the popup refill hook

A collapsed-menu or drawer popup mirrors an item's popup rows by reading them at fill
time. A host that refills its popup only in a `PopupMenuListener` (fired when that popup
itself is shown) leaves a collapsed mirror stale: the layout menu's template list would
miss templates added through "Manage layouts" while the group is collapsed. The managed
action therefore gains an optional refill hook (`setPopupRefill(Runnable)`):
`JIPipeDesktopToolBarMenus` invokes it before reading an item's rows when mirroring into
a collapsed-menu or drawer popup, so the mirror is as fresh as the expanded popup. The
layout menu registers its existing refill there; the snapshot menu needs no refill.
Unit-tested: a group popup fill runs the hook and mirrors the refilled rows.

## What is left to the builder

- The `context` group label (proposal: "Selection"; it titles the collapsed popup).
- Order values within tiers if the eye pass reorders anything.
- Exact icons stay as today; no icon de-duplication is in scope.

## Verification

- `mvn -pl jipipe-core compile` plus the existing toolbar solver/menu tests pass.
- The new refill-hook test passes.
- The user verifies the running app by eye: ample width (all groups expanded), narrow
  width (view/context collapsed, then edit; zoom and tools on the row), collapsed-menu
  popups, drawer, selection changes, tool switching, map toggle, zoom.
