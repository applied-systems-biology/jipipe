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
- The zoom control sits at the row's right edge: its own right-aligned PRIMARY group,
  ordered last in the right run (eye-pass ruling 2026-12-04; the position wins over the
  earlier "degrades last" intent, see the groups section).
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
  (the right-aligned on-row groups, in that order). The runs compose like one row
  (separators within each run), and the row's layout pass ends with a shift: the toolbar
  moves the right run, with everything that follows it (the chevron), right by the surplus
  between the row's width and the laid-out content edge, so the right run ends flush at
  the right edge at every width.
- The shift is computed from the laid-out bounds, so it is independent of the row layout
  manager's surplus behavior: no rigidity is required of the entries (a flexible entry
  that absorbs the surplus leaves less of it, and the row still ends flush right), and no
  flexible filler component is on the row (the solver's fit math is untouched; the shift
  adds no width). Amended by final-review ruling 2026-12-04: the first implementation
  used a BoxLayout glue component, which silently stopped right-aligning under a
  left-packed row layout (the parallel work item #1432 replaces the row's BoxLayout with
  exactly such a layout); the shift mechanism replaced it before merge.
- The run split is a pure partition of the on-row groups by the flag, preserving the flat
  order within each run (`partitionRuns`); the compose loop and the shift are its
  semantic counterpart. Unit-tested without Swing (the solver itself is unchanged: it
  sees the flat list, and the shift adds no width).
- PANEL mode ignores the flag (the wrap layout has no right edge to hold); no PANEL host
  sets it today.
- The drawer chevron follows the right run, so it sits at the right edge as today; when
  the right run is entirely in the drawer it follows the left run and no shift happens
  (the row is left-packed with trailing surplus, as any plain solver row).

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
| `edit` | Edit | PRIMARY, 0 | yes | undo, redo (the group exists only when a history journal is present, as today) |
| `view` | View | PRIMARY, 1 | yes | center-view action tool, layout menu button, snapshot (export) menu button, map toggle |
| `zoom` | Zoom | PRIMARY, 2 | yes | the existing `JIPipeDesktopZoomControlUI` wrapped via `zoomControl()`; the canvas binding, zoom menu rows, and shortcut-aware status tooltip are unchanged |

Flat sort (left to right): tools, edit, view, zoom, context. Partitioned by the flag into
the left run `tools`, `context` and the right run `edit`, `view`, `zoom`.

Row at ample width: `tools` | `context` | **gap** | `edit` | `view` | `zoom` - the same
two clusters as today, with the zoom control right-most as it was before the port (the
right cluster carries its leading group separator, as the old row did).

Degradation order (highest tier first, larger order within a tier first): `context`
collapses to its menu button first, then `zoom`, then `view`, then `edit`; `tools`
(ANCHOR) never degrades. Amended by eye-pass ruling 2026-12-04: the user ruled the zoom
control's position (right-most, as before the port) outweighs its inline persistence
under width pressure - within the P1 coupling, position and degrade order are the same
axis, so the zoom group is the first right-cluster group to collapse; its zoom menu
mirrors into the collapsed presentation (the round-3 titled submenu), keeping the zoom
rows one click away.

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

1. **Right-aligned groups** (above): `Group.setRightAligned(boolean)` plus the run split
   and the post-layout right-edge shift in INLINE mode. Unit-tested via the pure
   partition helper: a mixed flag set partitions into the two runs preserving flat order,
   and a single-run input yields an empty counterpart. Hidden groups never reach the
   partition (the caller composes the on-row groups only, the pre-existing
   `getVisibleGroups` filter); the shift itself is layout machinery and is verified by eye
   per the UI test policy.
2. **The popup refill hook.** A collapsed-menu or drawer popup mirrors an item's popup
   rows by reading them at fill time. A host that refills its popup only in a
   `PopupMenuListener` (fired when that popup itself is shown) leaves a collapsed mirror
   stale: the layout menu's template list would miss templates added through "Manage
   layouts" while the group is collapsed. The managed action therefore gains an optional
   refill hook (`setPopupRefill(Runnable)`): `JIPipeDesktopToolBarMenus` invokes it before
   reading an item's rows when mirroring into a collapsed-menu or drawer popup, so the
   mirror is as fresh as the expanded popup. The layout menu registers its existing refill
   there; the snapshot menu needs no refill. Unit-tested: a collapsed-menu popup fill runs
   the hook and mirrors the refilled rows (the drawer path shares the same fill code).

## What is left to the builder

- The `context` group label (proposal: "Selection"; it titles the collapsed popup).
- Order values within tiers if the eye pass reorders anything.
- Exact icons stay as today; no icon de-duplication is in scope.

## Verification

- `mvn -pl jipipe-core compile` plus the existing toolbar solver/menu tests pass.
- The new unit tests pass: the right-alignment partition helper and the popup refill
  hook.
- The user verifies the running app by eye: ample width (two clusters with the
  zoom control at the right edge of the right cluster), narrow width (context collapses,
  then zoom, then view, then edit; tools stay on the row; the right cluster keeps its
  right alignment), collapsed-menu
  popups, drawer, selection changes, tool switching, map toggle, zoom.
- Eye-pass checklist from the final review (adjudicate explicitly, they are conscious
  deltas from the old row):
  - The tools group no longer draws separators between tool categories (the old row
    separated the core tools from the notes tools inside the left cluster).
  - The row's right padding is the flat design's 2 px instead of the old trailing
    8 px strut, so the right cluster sits closer to the window edge.
