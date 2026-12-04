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
- The port itself is UI wiring, verified by eye in the running app (UI test policy). The
  two non-trivial toolbar API additions (the right-alignment run split and the popup
  refill hook, below) are pure logic and are unit-tested.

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

### Right alignment (new toolbar API; ruling 2026-12-04)

Today's row is two clusters: the tools (plus the selection context buttons) on the left,
and the view/edit/zoom cluster pushed to the right edge by a glue. A plain solver row is
left-packed, so the toolbar gains a right-alignment concept:

- A group can be marked right-aligned (`Group.setRightAligned(boolean)`; takes effect on
  the next `rebuild()`, as every group property does).
- INLINE mode composes the row from the usual flat `(tier, order, insertion)` order, split
  into a left run (the non-right-aligned on-row groups, in that order) and a right run
  (the right-aligned on-row groups, in that order). When both runs are non-empty, a
  horizontal glue is inserted between them instead of a group separator; the glue absorbs
  all surplus width, so the right run stays at the right edge at every width.
- The glue is a row component, not a group: it is never measured by the solver (zero
  preferred width, unbounded maximum - it does not change the fit math), never collapsed,
  never drawn into the drawer, and carries no chip in the island design. It is dropped on
  `clear()` with the row.
- The run split is a pure partition of the on-row groups by the flag, preserving the flat
  order within each run. It is factored into a small package-private helper so it can be
  unit-tested without Swing (the solver itself is unchanged: it sees the flat list and
  the glue contributes no width).
- PANEL mode ignores the flag (the wrap layout has no surplus to absorb); no PANEL host
  sets it today.
- The drawer chevron is appended after the right run, so it sits at the right edge as
  today; when the right run is entirely in the drawer it follows the left run.

### Groups and per-window ranking

Recorded per the #1400 rule (what is shown outranks how it is shown; frequent wins;
context-menu-reachable ranks lowest). In P1 the flat sort order is both the row order and
the degradation order (higher tier degrades first), so tiers and the right-align flag are
chosen jointly to give today's two clusters and a sensible give-way order. Right-aligned
groups: `zoom`, `edit`, `view`.

| id | label | tier, order | right-aligned | contents |
|----|-------|-------------|---------------|----------|
| `tools` | Tools | ANCHOR, 0 | no | every registered toggleable tool in category+priority order (No tool, Move nodes, Connect slots, Rewire, then the notes tools). Each toggle carries the tool name as label data and the shortcut-aware tooltip |
| `context` | Selection | TERTIARY, 0 | no | one button per `GraphInteractiveObjectUIContextAction` with `isDisplayedInToolbar()` that matches the current selection; the group is hidden when that set is empty |
| `zoom` | Zoom | PRIMARY, 0 | yes | the existing `JIPipeDesktopZoomControlUI` wrapped via `zoomControl()`; the canvas binding, zoom menu rows, and shortcut-aware status tooltip are unchanged |
| `edit` | Edit | PRIMARY, 1 | yes | undo, redo (the group exists only when a history journal is present, as today) |
| `view` | View | SECONDARY, 0 | yes | center-view action tool, layout menu button, snapshot (export) menu button, map toggle |

Flat sort (left to right): tools, zoom, edit, view, context. Partitioned by the flag into
the left run `tools`, `context` and the right run `zoom`, `edit`, `view`.

Row at ample width: `tools` | `context` | **glue** | `zoom` | `edit` | `view` - the same
two clusters as today.

Degradation order (highest tier first, larger order within a tier first): `context`
collapses to its menu button first, then `view`, then `edit`, then `zoom`; `tools`
(ANCHOR) never degrades. This keeps the ephemeral selection buttons and the view menus as
the first to give way, holds undo/redo, and lets the zoom control persist longest - the
most-used control of the right cluster.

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

### The two toolbar API additions

1. **Right-aligned groups** (above): `Group.setRightAligned(boolean)` plus the glue
   composition in INLINE mode. Unit-tested via the pure partition helper: a mixed flag
   set partitions into the two runs preserving flat order, single-run inputs yield no
   glue, hidden groups participate in neither run.
2. **The popup refill hook.** A collapsed-menu or drawer popup mirrors an item's popup
   rows by reading them at fill time. A host that refills its popup only in a
   `PopupMenuListener` (fired when that popup itself is shown) leaves a collapsed mirror
   stale: the layout menu's template list would miss templates added through "Manage
   layouts" while the group is collapsed. The managed action therefore gains an optional
   refill hook (`setPopupRefill(Runnable)`): `JIPipeDesktopToolBarMenus` invokes it before
   reading an item's rows when mirroring into a collapsed-menu or drawer popup, so the
   mirror is as fresh as the expanded popup. The layout menu registers its existing refill
   there; the snapshot menu needs no refill. Unit-tested: a group popup fill runs the
   hook and mirrors the refilled rows.

## What is left to the builder

- The `context` group label (proposal: "Selection"; it titles the collapsed popup).
- Order values within tiers if the eye pass reorders anything.
- Exact icons stay as today; no icon de-duplication is in scope.

## Verification

- `mvn -pl jipipe-core compile` plus the existing toolbar solver/menu tests pass.
- The new unit tests pass: the right-alignment partition helper and the popup refill
  hook.
- The user verifies the running app by eye: ample width (two clusters with the
  right cluster at the right edge), narrow width (context/view collapse, then edit; zoom
  and tools stay on the row; the right cluster keeps its right alignment), collapsed-menu
  popups, drawer, selection changes, tool switching, map toggle, zoom.
