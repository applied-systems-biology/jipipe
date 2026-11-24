# Agent placement protocol: multi-step validated placement with capture guidance

**Date**: 2026-11-24
**Status**: approved (user, 2026-11-24)
**Author**: design discussion, Ruman Gerst + agent
**Evidence base**: `2026-11-23-mcp-session-log-analysis.md` (field session), queue item C of
`2026-11-23-desktop-fixes-queue.md`, and the wi1383 unit contract
(`2026-11-20-wi1383-node-movement-notes-design.md`: grid cells are already the wire unit
for add_node/move_node/create_note/query_notes).

## Intent and why

Agents building JIPipe pipelines through MCP place nodes badly, and the current tool
contract makes recovery expensive:

- They reason in screen coordinates as seen in captures; the tools take grid cells.
  Field sessions placed nodes 43,000-54,000 px off-canvas, twice in one session, even
  after the unit documentation fix (5352f74e57).
- They cannot predict good positions: a five-node chain was added as one bunched,
  overlapping row. Node widths are name-dependent (slot labels drive the width), so an
  agent cannot know a node's footprint from the type id alone.
- The tools write in one shot: `add_node` defaults to (0,0), `move_node` documents "no
  overlap checks". A wrong placement is discovered by the user looking at the canvas.

The fix is not smarter math inside the agent. It is a protocol: the server owns geometry
truth, placement is never written unseen, and every write is preceded by a validated test
with a visual receipt.

## Goals

- An agent cannot place a node onto another node (hard 1-cell border) or into negative
  space, through the MCP layer.
- An agent never NEEDS screen-to-grid math to succeed: a suggested position is part of
  every tester answer, and pixel math is exactly correct when the agent chooses to use it
  (zoom locked to 100%, origin receipt).
- Getting and setting a position are consistent: what a capture shows and what the agent
  may write are the same frame, and rounding is reported, never silent.
- Canvas notes follow the same protocol (their placement has the same failure modes).

## Non-goals

- No whole-graph auto-layout redesign; `arrange_nodes` keeps its topological layout.
- No server-side "smart layout" of the agent's graph; the agent keeps control node by node.
- No pixel-accurate drag simulation; placement is grid-based.

## Anti-goals (a failure even if everything works)

- Silently correcting the agent's coordinates. The agent must see `requested` vs `final`
  and decide.
- Auto-expanding the canvas without being asked.
- Requiring pixel math for success. It is an optional convenience, made exact by the
  zoom gate and the origin receipt.

## Constraints (code facts)

- Grid = 25 px cells (`JIPipeDesktopGraphCanvasGrid.GRID_WIDTH/HEIGHT`); conversions are
  zoom-aware (`gridToRealLocation`, `realLocationToGrid`). At 100% zoom, screen offset =
  grid coordinate x 25, relative to the same origin.
- Node footprint: width derives from a UI layout pass
  (`JIPipeDesktopGraphNodeUI.layoutSlots`: max of the main width and the summed input/
  output slot label widths, rounded up to whole cells); height is fixed at 3 cells
  (`getGridHeight()`). Text-box notes declare width/height themselves.
- Stored node positions are plain ints per compartment
  (`JIPipeGraphNode.setNodeUILocationWithin`). Negative values are writable but only the
  DRAG path rebases them (`JIPipeDesktopGraphCanvasUI.moveSelection` shifts all nodes,
  edge control points, and the cursor when a drag crosses the origin). The automation
  write path does not rebase: a negative write renders wrong.
- The drag path emits only the canvas-level update event
  (`graphCanvasUpdatedEventEmitter`), NOT `JIPipeGraph.GraphChangedEvent`; the
  automation write path and `crop` emit the graph-level event (builder-check finding).
  Invalidation hooks must cover BOTH event sources.
- `crop(boolean save)` already implements "crop to view": normalizes the minimum to a
  1-cell margin and shifts edge control points; resets `minDimensions`.
- Canvas notes and comment nodes are excluded from `arrange_nodes`; notes may sit under
  algorithm nodes by convention. Comment nodes are registered node types creatable via
  `add_node` (wi1383 ground).
- MCP error contract (78c09a368e): refusals must be THROWN exceptions; `{error}` payloads
  are wrapped as ok:true by the endpoint and are invisible to clients that check the
  exception path.
- `requiresEdt()` dispatch runs the whole operation on the EDT (see the I-d fix
  c3aa69d283); cheap preview-style work must stay off the EDT.
- Tool schemas persist in agents (ledger I-e): changing add_node/move_node parameters is
  a breaking change and gets the deprecation-window treatment.

## Approaches considered

- **A. Auto-place first**: x/y optional, server auto-places near connections, writes
  echo bounds and overlaps. Rejected as the sole model: it removes the one-shot hazard
  but enforces nothing before writing and leaves "place where I see it" unserved.
- **B. Dual coordinate spaces** (grid vs screen, converted server-side): rejected.
  Zoom/scroll are per-view state that headless contexts do not have, and pixel-perfect
  placement of bad layouts was still the outcome.
- **C. Anchor vocabulary only** (`{near, side}` as the only entry): rejected. It can only
  extend existing workflows, not start new ones (user decision).
- **Picked: the enforced multi-step protocol** (user's design, developed in discussion):
  placement is never written unseen; a validator owns geometry truth; captures give
  visual receipts; the zoom gate makes screen-derived math exact instead of fighting it.
  A's suggestion engine is absorbed into the tester; B's translation problem is dissolved
  by the zoom gate plus origin receipt; C's near-reference is one of two entry points.

## The protocol (normative)

### 1. Coordinate contract

- One frame: **grid cells at 100% zoom, 25 px per cell**. Never mix frames.
- **Zoom gate**: placement operations (`add_node`, `move_node`, `create_note`, note
  moves, canvas expand/crop) are refused unless the target compartment's open canvas
  view is at exactly 100% zoom. If no view is open for the compartment, the gate passes
  trivially: grid space rules, and captures render model-space at scale 1.0. A refusal
  is a thrown error carrying `current_zoom` and instructing the agent to set the view to
  100%. Rationale (clarified after the builder check): agents measure what they see, and
  what they see is usually a LIVE-view screenshot (`screenshot_canvas`), whose pixels
  depend on the live zoom - the gate makes that measurement source valid (screen =
  grid x 25). The placement capture itself is model-space and exact at any zoom (the
  existing render path already forces scale 1.0), so the gate is belt and suspenders,
  not a correctness requirement for the server. The gate applies at call time; a canvas
  tab opened by the capture itself does not retroactively subject the call to the gate.
- **Origin receipt**: every capture response carries `origin: {x, y}` (the grid
  coordinate of the image's top-left pixel), `cell_px: 25`, `scale` (1.0 unless the
  renderer downscaled), and the rendered region. A cropped or downscaled image is always
  interpretable: grid = origin + pixel offset / 25 / scale.
- **Rounding**: a placement response always reports `requested` and `final` grid
  positions, and `rounded: true` plus the delta when they differ. Agent-declared note
  sizes are the only fractional input.

### 2. Canvas space

- Negative coordinates are **hard-rejected** by the validator ("call expand_canvas
  first"): never clipped, never auto-expanded (user decision).
- `expand_canvas(side: left|top|both, cells)`: shifts ALL nodes, notes, edge control
  points, and the cursor by the overshoot (the same shift the drag path performs), emits
  exactly one GraphChangedEvent, marks the project modified (parity with the drag path),
  and returns `delta` so the agent converts its own cached coordinates:
  positions_after = positions_before + delta.
- `crop_canvas()`: the existing crop logic (minimum normalized to a 1-cell margin),
  returns `delta`, and keeps the existing crop() semantics of PRESERVING the modified
  flag (it is a coordinate normalization, not a content change). Destructive to
  coordinates; the agent re-tests placements afterwards.
- Both invalidate the validation ledger (section 5): coordinates moved under every
  previously tested spot.

### 3. The validator (server-side geometry truth)

- A **layout cache**: node type -> footprint in grid cells, computed once from a real
  layout pass of a hidden instance of that node's UI (width is name-dependent; height is
  3 cells). The cache covers ALL registered node types INCLUDING comment nodes (they are
  node types and have no size parameters of their own); per-node footprints resolve
  through the cache at validation time. The only exception is the text-box note, whose
  footprint is its declared grid-width/grid-height.
- **Occupied rects**: for the target compartment, every algorithm node's footprint rect
  expanded by a **1-cell border** (the hard gap the user specified).
- **Verdict** for a tested spot: `free`, or `collides` with the occupant list (node id +
  the exact overlapping rect).
- Notes (text boxes AND comment nodes) are validated only against OTHER NOTES: a note
  may sit under an algorithm node by convention. Text-box footprints are user-declared
  (width/height parameters); comment footprints come from the layout cache.

### 4. The tester (add_node / move_node without commit)

- `add_node {compartment-id, node-type-id, position: {x, y} | {near: nodeId, side},
  capture?: true}` creates NOTHING. It runs the validator for the new node's footprint
  and returns:
  - `status: free | collides` (+ occupants with conflict rects);
  - `position: {requested, final, rounded}`;
  - `suggestion: {x, y, reason}`: the next free spot walking a fixed order from the
    reference: predecessor -> left, successor -> right, else below the reference, else
    the nearest free spot on the next free row; without a reference, from the
    compartment content's free edge. The reason names the reference ("right of
    cellpose-4x, which feeds your inputs").
  - `capture: {uri, origin, cell_px, scale, region}`: default ON (user decision). A
    model-space render of the tested region: the proposed node drawn in its real
    footprint at the tested spot with a **red thick outline**, neighbors rendered
    normally. Region = tested spot + suggestion + margin, cropped so inference engines
    do not downscale it into uselessness; region and scale are reported.
- `move_node {node, position: {x, y} | {near, side}, capture?: true}`: the same, plus a
  **cyan tick outline** at the node's CURRENT position when it differs from the tested
  spot.
- The tester phase is mandatory and cheap; its response is self-sufficient so the agent
  can correct itself without a second round trip (verdict + suggestion + visual).

### 5. The write (commit: true)

- `add_node {..., commit: true}` / `move_node {..., commit: true}` write, but only if
  the spot was **validated first**: the server keeps a per-project validation ledger of
  recently tested (compartment, node type or node id, x, y) entries. A commit without a
  matching, non-stale entry is refused: "validate the position first (call without
  commit)". The (x, y, target) tuple IS the implicit token: no opaque tokens (agent
  round-trips lose them; user approved the re-validation model).
- A ledger entry goes stale after: the write itself (invalidated only AFTER the write
  completes), and any position- or footprint-affecting change in the compartment:
  a GraphChangedEvent from any source, a canvas-level move (a drag emits NO
  GraphChangedEvent, so the ledger also subscribes to the canvas update event), or a
  parameter change that affects a node name or a note size (both change footprints).
  Pure topology changes (add/remove connection) do NOT invalidate: they move nothing,
  and the commit-time re-validation is the safety net for everything the hooks miss.
- The commit re-runs the validator immediately before writing and refuses on collision:
  the ledger enforces the discipline, the re-run closes the time-of-check/time-of-write
  gap.
- `commit: true` marks the project modified. Today's add_node/move_node silently skip
  `setProjectModified`, which loses agent-made changes on close; the commit paths reach
  parity with the drag path. The tester marks nothing.
- MY PROPOSAL, pending approval: `add_node` may also carry optional `connect-from` /
  `connect-to` node ids to wire slots in the same call. The field log recorded
  add -> connect -> query-verify chains; this makes it one op. Purely additive. The
  connection runs AFTER the placement write inside the same operation; it changes no
  positions, so it does not invalidate other ledger entries.

### 6. Notes

- `create_note` and note moves go through the same tester/commit flow (validated against
  other notes only), same capture (red outline; cyan current for moves).
- `set_parameter` on a note's grid-width/grid-height runs the validator for the new
  footprint and refuses (thrown) if it would overlap another note.

### 7. Error contract

- All refusals are thrown exceptions (MCP tool errors), never `{error}` payloads.
- Verdicts (`free`/`collides`) are NOT errors: they are the normal response of the
  tester phase. Only commit-phase refusals (not validated, stale, collides-at-commit,
  zoom gate) are errors.

## Operation changes and breaking-change handling

- `add_node`: `position` becomes required as `{x, y} | {near, side}` (no default 0,0);
  `commit` flag added. BREAKING. Per the I-e deprecation rule: the old flat integer x/y
  arguments keep working for one release cycle as deprecated aliases that behave exactly
  like `{x, y}` (the response carries a deprecation notice).
- `move_node`: same treatment.
- New operations: `expand_canvas`, `crop_canvas`.
- `create_note`: gains the same tester/commit behavior; its position parameters keep
  flat aliases the same way.
- MY PROPOSALS, pending approval (both close holes a sibling operation would otherwise
  leave open):
  - `query_graph` gains per-node footprint fields (`gridWidth`, `gridHeight`). ADDITIVE
    (extra response fields do not break schema-pinning clients the way renames do), and
    it lets the agent reason about neighbor extents instead of guessing them.
  - `arrange_nodes` spacing adapts to the compartment's actual footprints plus the
    1-cell border (its fixed 380x160 cells spacing can overlap wide slot-heavy nodes
    today). It keeps its preview/commit contract and stays OUTSIDE the ledger protocol:
    it repositions everything by design, so there is nothing to "test first".

## What is left to the builder (explicit non-decisions)

- How to render a node UI off-view for the layout cache and the capture (hidden
  component instantiation vs model-space drawing). The capture MUST NOT disturb the live
  canvas and MUST be exact (model-space render, not a robot grab).
- The EDT split: the VERDICT path (cache lookup + rect arithmetic) must not require the
  EDT (the I-d lesson). The layout cache may be computed headlessly via BufferedImage
  font metrics if that reproduces the UI layout, else once on the EDT into the cache.
  The capture render may use the EDT (it is short) or render headless: builder's choice.
- Where the validation ledger and layout cache live (per AutomationContext project key,
  in-memory). The invalidation HOOKS are decided (see section 5); their wiring is not.
- Whether zoom control goes through the existing `fire_action` machinery or a dedicated
  op (check `list_ui_actions` for an existing zoom action).
- The fixed candidate-walk order implementation and tie-breaking (deterministic,
  alias-sorted like arrange_nodes).
- Edge control point handling inside expand_canvas (mirror crop()'s shift).
- Whether an on-demand opened editor tab (for capture) starts at 100% zoom; if not, the
  next placement call in that compartment is gated until the agent sets the zoom, which
  is the intended behavior.

## Relation to the ledger

- Resolves queue item C (x/y model, auto-placer, multi-phase flow) and the note-placement
  part of the note system.
- The capture's region render is a scoped-down sibling of the `export_graph_image` item
  (H ranked #5); that item stays open for whole-graph exports.
- I-e (schema stability) gets its first real application here.
- The guidance cluster (F + K + J) is a separate design round, next after this one.
