# Dedicated progress pinning with display modes (work item 1432) - design

Source: https://asb-git.hki-jena.de/RGerst/jipipe/-/work_items/1432 (split out of
#1381), owner decisions in the planning session (2026-12-03). Follow-up to #1380
/MR !199.

## Problem

The progress tree panel keeps progress bars in view by scrolling: whenever the
newest RUNNING node changes, `followActiveNode()` scrolls its row into view, an
`autoScroll()` pass follows the newest node, and the auto-opened detail of the
active node engages a tail-follow that owns the viewport. While a run iterates,
these fire on every tick: the viewport jumps, rows shift, and progress bars
flicker in and out of view.

## Requirement (owner, 2026-12-03)

Progress bars are pinned by a dedicated zone instead of scroll-follows: the N
first displayed rows are occupied by active progress items; the remaining
visible slots run the log items just as before. A remembered application
setting selects the display mode:

1. **Combined** (default): pinned progress zone on top, log below.
2. **Progress only during the run**: while the run root is RUNNING, only the
   pinned progress items are shown; the log returns when the run ends.
3. **Log only**: no pinned zone.

## Approaches considered

- **Scroll-follow tuning (keep the current mechanism)**: debounce or clamp the
  scroll-follows. Rejected: any automatic scroll still fights the user's own
  scrolling and re-renders the whole viewport per jump; the awkward methodology
  itself is what the owner rejected.
- **Pinned rows inside the list model** (frozen first rows of the `JList`):
  rejected: it entangles the pinned zone with the publish diffing, selection
  keys, and scroll anchoring of the row model - high regression risk in the
  code that #1380 just stabilized, for no user-visible gain over a strip.
- **Fixed pinned strip above the scrolling list (chosen)**: a separate
  fixed-height strip between the header and the log list, reusing the existing
  row renderer. The row model, publish diffing, and scrolling stay untouched;
  the strip updates in place, so nothing in the viewport jumps.

## Design

### Pinned items (pure logic, testable)

A node is pinned while it reports determinate progress (its maximum progress is above 0 -
the zone is for progress bars; a spinner-only running node never pins, owner correction
2026-12-03 after the first by-eye run) and passes the level filters (the same visibility
rules the tree rows use: partition kinds are squashed away, a DEBUG-level node is hidden
with its subtree while the debug toggle is off, R27). Order: newest activity first
(`NodeUiState.lastTs`, descending; ties by node id for determinism). Cap: 6 item rows; when
more items are active, one additional non-interactive `+N more running` row closes the strip.
The selection is a static function over the RUNNING set, the node states, and the filter
state - the same inputs `updateTreeModel` already computes - so it is testable without a
store or Swing (the `JIPipeDesktopProgressTreePanelNodeIndexTest` style).

### The strip

- A small `JList` with its own model of `NodeRow` snapshots (every pinned row reports
  determinate progress and renders its bar), rendered by a
  second `JIPipeDesktopProgressTreeRowRenderer` instance whose
  `SpinnerIcon` repaint-parent is the strip (the main renderer's spinner
  repaints the main list).
- Row height: the same `Math.max(22, fontMetrics.getHeight() + 9)` formula the
  main list uses, re-derived on font changes.
- The strip is visible in mode Combined when at least one item is pinned, and
  in mode Progress-only while the run root is RUNNING. Its height is exactly
  its row count x row height (no empty space, no scrolling).
- Updates ride the existing 250 ms refresh tick: the pinned set is recomputed
  per tick, rows swap silently (same keys, changed content = repaint only);
  structural events fire only when the pinned set itself changes. The strip
  never scrolls and never steals focus.
- A pinned row is clickable: it expands the node's ancestor chain and scrolls
  the node into view in the log list (the same side effects a user expansion
  has). Navigation is user-initiated only - nothing scrolls by itself.

### Mode gating

- `Combined`: strip visible iff the pinned set is non-empty; log list always
  visible (subject to the existing "Show log" host switch, which keeps its
  meaning).
- `ProgressOnly`: while the run root is RUNNING the log list is hidden and the
  strip shows the pinned items; after the run ends the log list returns (the
  same `runActive` flip that dissolves the R50 collapse). With nothing pinned
  and the run active, the strip area shows the existing footer-level
  information only (empty strip, no log) - a run that reports no visible node
  state still must not flash the log.
- `LogOnly`: the strip is never shown; the panel behaves like today minus the
  scroll-follows.

### Follow behavior (owner decision (a), 2026-12-03)

- `followActiveNode()` and the `latestNodeId` autoscroll are removed: the
  viewport no longer moves on its own. The R44 chain auto-expansion stays
  under "Auto show progress" (the tree still reveals the running chain in
  place); the auto-opened detail tail-follow of the active node (R53) is
  dropped with the scroll - the Follow button and go-to-end stay for manual
  detail following.
- The footer keeps its current running-state summary (it already prefers the
  most recent determinate-progress node).

### Setting

- Enum `JIPipeProgressDisplayMode` (`Combined`, `ProgressOnly`, `LogOnly`),
  registered as enum parameter type `jipipe:ui:progress-display-mode` in
  `StandardParametersPlugin` (stable string literal, the #1429 pattern).
- Field in `JIPipeGeneralUIApplicationSettings` with documentation; default
  `Combined`. Persistence comes with the settings system.
- The panel header gains a combo bound to the setting (write-through on
  change). The panel reads the mode from the settings sheet on every refresh
  tick, so multiple simultaneously open panels converge within one tick
  without event plumbing.

## Progress tester node (test vehicle, owner request 2026-12-03)

A new debug node in `jipipe-plugin-utils` (next to Wait and Log hammer) that
drives N levels of nested progress, so the pinned zone (and #1381's
virtualization) can be exercised deterministically:

- Class `ProgressTesterAlgorithm` in
  `org.hkijena.jipipe.plugins.utils.algorithms.debug`, registration id
  `debug-progress-tester` (stable string literal), `DebuggingFunction` taxonomy
  function, pass-through `JIPipeData` input/output like Wait.
- Parameters: `Levels` (default 3), `Items per level` (default 4),
  `Step delay ms` (default 250).
- Run: each level's node resolves `items per level` child handles
  (`resolve(text, i, size)`, ITEM kind); a child either recurses into the next
  level or sleeps `step delay ms` at the leaf. Every level reports determinate
  progress over its items (`setProgress(i + 1, items)`), so several ancestors
  are RUNNING at once with live bars - the exact multi-item scenario the
  pinned zone must render, and the finished branches collapse into the R47
  gates. Node termination follows the R48 finish-at-operation-end pattern
  (idempotent `finishNode(OK)` on success, `finishNode(FAILED)` in the
  `finally`), including on cancellation.
- With `Levels = 1` and a large item count it doubles as the wide-row stress
  case for #1381's node-row virtualization.

## Non-goals

- No change to the record virtualization, publish diffing, or node-row model
  (that is #1381's scope).
- No per-project or per-panel override of the mode: one application-wide
  setting.
- No auto-navigation, auto-expansion of pinned items beyond the existing
  "Auto show progress" chain expansion, and no new keyboard bindings.

## Tests (pure logic only; the user verifies the UI by eye)

- Pin selection: RUNNING + filter visibility (debug hidden, partitions
  squashed), ordering by last activity with deterministic ties, the cap of 6
  and the `+N more` remainder.
- Mode gating: strip visibility and log-list visibility per mode and
  run-active state (including the ProgressOnly end-of-run flip).
- No Swing interaction tests, no component structure assertions.

## Verification split

- This machine (Linux): `mvn compile` (JDK 21) + the pure-logic tests.
- The owner's Windows harness (from #1380): the real-pipeline JFR EDT sampling
  must not regress (baseline 0.16 / 0.29 / 0.20 percent, zero panel frames);
  by-eye check of the three modes and the calm viewport during an iterating
  run.
