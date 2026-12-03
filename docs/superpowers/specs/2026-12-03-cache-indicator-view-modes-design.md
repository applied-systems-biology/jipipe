# Cache indicator view modes (work item 1429) - design

Source: https://asb-git.hki-jena.de/RGerst/jipipe/-/work_items/1429 ("Improved cache display",
labels: Doing, UX) plus clarifications given in the planning session (2026-12-03).

## Problem

Node output slots currently display the cache state as a database icon plus a green bar.
Users cannot glance how many items are actually stored in the output.

## Requirement: cache indicator view modes

A new application setting (UI category, "Graph editor" sheet) selects one of three
indicator modes for output slot cache state:

### Icon mode

The legacy display: a database icon is drawn when the cache is present, nothing
otherwise. The 0-row rule below applies to every mode, so a cached output with 0
rows shows no green bar here either (before this change it did); for caches with
data the green bar behaves exactly as before.

### Compact count (new default)

A pre-sized badge replaces the icon. The count is abbreviated to a fixed-width form,
e.g. `1.3K`. The badge zone is reserved so that the node does not need to resize based
on the count: nodes always leave space for the badge, whether or not the slot is cached.

### Exact count

The badge shows the exact item count. Nodes may resize as needed to fit the badge.

### Grey badge for 0 rows (clarification)

Grey is displayed if there are 0 rows in the cached table: a badge with the count `0`
on a grey fill instead of the green fill. This applies to the count modes. The green
slot bar is only drawn for cached slots with more than 0 rows, in every mode
(matching the mockup, where the 0-row node has no green bar).

## Sizing contract (caution from the work item)

The badge is right-aligned inside the slot with minimum space to the node slot name.
Concretely, reserving the badge width plus a minimum gap in the slot's indicator zone
must guarantee that gap for every count. In compact mode the zone is a fixed value
independent of the count; in exact mode it follows the measured label.

## Implementation notes from the work item

- A new parameter type (enum) is registered.
- A new application setting under the UI category is created.

## Housekeeping (added during planning)

The currently hardcoded slot-state colors of `JIPipeDesktopGraphNodeUI` move into the
theming system (`JIPipeDesktopModernThemeStyle`), so themes can restyle them:

- the cached green (`COLOR_SLOT_CACHED`, `#95c2a8`; also used by the whole-node
  outline of run-set cached nodes),
- the disconnected red (`COLOR_SLOT_DISCONNECTED`, `#c36262`),
- the new cached-0-rows grey (mockup sample `#c8c8c8`).

Behavior-preserving: every bundled style ships the current values; per-theme retuning
is a deliberate non-goal of this change.

## Mockup reference

Three-node mockup (187x296 upload on the work item): the same node rendered with a
green `921` badge, a green `1.3K` badge, and a grey `0` badge; badges are rounded,
right-aligned pills with dark text.
