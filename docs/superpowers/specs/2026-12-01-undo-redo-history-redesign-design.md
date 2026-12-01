# Undo/redo and history redesign (#1332) - design

Date: 2026-12-01
Issue: https://asb-git.hki-jena.de/RGerst/jipipe/-/work_items/1332
Investigation: `docs/investigations/1332-undo-redo-history/investigation.md`
(branch `1332-undo-redo-history-investigation`)
Child tasks: #1420 (wave A), #1418 (wave C1), #1417 (wave C2), #1419 (wave D)

## Intent and why

Undo/redo must behave as "an action is applied, undo, and the action from the
user's side is undone". Today it does not: undo restores a whole-graph snapshot
taken earlier, so it silently reverts compartments the user cannot see, reverts
parameter changes made after the last snapshot, and every snapshot is a full
deep copy. On top of interactive undo, JIPipe needs a prominent, git-like
history of automatic snapshots (created e.g. on save) that persists with the
project, so users can go back to or extract older versions.

The investigation verified the problem inventory P1-P10 in code; this design
resolves the open questions it listed and specifies the replacement.

## Goals

- Undo/redo is scoped to what the user sees: undo in one editing context never
  changes state another context shows (P1, P6).
- An entry describes what changed; restoring an entry applies exactly that
  change in reverse (P5, structural fix for the #705/#760 bug class).
- Parameter changes are first-class undoable entries, coalesced per burst of
  work (P3).
- Snapshots stop being full graph copies; memory no longer scales with graph
  size per action (P2).
- Snapshots are captured consistently; no lost or torn snapshots (P4).
- A persistent, Photoshop-style document history lives inside the .jipx
  project file: automatic snapshots on save, browsable timeline, and a
  time-machine restore dialog with a selectable tree and preview (P8).
- Agent/automation mutations stay journal entries like user actions (#1376
  parity, P7).
- The subsystem is tested (P10).

## Non-goals

- Intent-based command journal with hand-written inverse operations
  (investigation option B). The state-diff model reaches the issue's goal
  without per-path inverse code; revisit if diff rendering proves
  insufficient.
- Persisting interactive undo stacks across sessions. Undo is session-scoped;
  the persistent axis is the document history.
- History in the legacy `.jip` format. `.jip` projects keep working unchanged;
  persistent history is a `.jipx` capability.
- Remote/cloud history, branching, or merging.
- Real-time collaborative editing.

## Anti-goals (a failure even if it technically works)

- Undo of an editing-context action that silently changes another context's
  visible state. Actions that visibly affect several contexts are tracked in
  each of them, and undoing them warns first (section 3).
- A history system that silently drops user work (restore must never destroy
  the pre-restore state without a snapshot of it).
- Bloating every save with megabytes of duplicated state (dedup is mandatory).
- Breaking saved keymaps: the shortcut action ids
  `org.hkijena.jipipe.graph.undo` / `...redo` and their bindings keep working.
- Breaking the node identity contract that `JIPipeDesktopFindPanel` relies on
  (remove and re-add of the SAME node instance).

## Constraints (from the investigation and repo policy)

- Registration/persisted ids are stable string literals, never code-derived.
- The .jipx manifest treats `history/` as a reserved round-trip slot: unknown
  entries must be preserved verbatim by the reader/writer contract, and
  history entries are not listed as crate entities (Workflow RO-Crate profile
  1.0: MAY).
- Deltas serialize `JIPipeGraphNode` via the existing Jackson machinery;
  node identity (UUID) is the diff key.
- No em/en dashes anywhere in code, Javadoc, or user-facing strings.
- No assumed text sizes in new UI; measure (FontMetrics/preferred size), or
  use fixed sizes only as gaps. Dialogs may use sensible fixed sizes.
- Swing UI structure is verified by the user by eye, not by tests. Tests cover
  the journal model: diff computation, apply/inverse, stack semantics,
  coalescing, serialization round-trips, container round-trips.
- Tests that touch live registries assert presence, not exact counts.
- The ImageJ legacy patcher test-order rules apply to any new test module.

## Approaches considered

The investigation's option space, condensed:

- **A. Correctness fixes in the current architecture.** Compartment-scoped
  restore, journal parameter events, fix the snapshot race, registry-rendered
  tooltips. Small diffs, removes today's brittleness; keeps O(graph) memory
  and the "restore an old world" model.
- **B. Intent-based command journal.** Every action records an inverse
  operation. Closest to "undo does exactly what I just did"; but every
  mutation path needs hand-written inverses, and composite tools (rewire,
  dissolve, group) are hard to compensate mid-flight.
- **C. State-diff journal.** Keep the snapshot model; store per-node/per-edge
  deltas keyed by node UUID instead of whole graphs; restore applies the
  entry's delta. Diff-sized memory, entries render as real diffs, restore is
  bulk and keeps consumer event patterns working.
- **D. Git-like persistent history.** Automatic snapshots on save persisted in
  the .jipx `history/` slot, content-addressed, with a timeline surface and
  restore/extract flows.

**Decision (user, 2026-12-01): full redesign.** Land A as a fast interim bug
wave, then C as the new core, then D as the persistent second axis. Deviation
from the investigation's staging: parameter journaling is NOT built in wave A
(it would be built twice); it lands as a first-class feature of the new
journal in wave C2.

## Design

### 1. Journal model

- The unit of history is an **entry**: id (stable string literal namespace,
  persisted nowhere initially), timestamp, label, description, icon, and a
  **delta** relative to the previous entry.
- A **delta** is a set of per-element changes keyed by node UUID (and edge
  identity for edges):
  - node added (serialized node state), node removed (serialized node state
    retained for re-add), node changed (per-aspect: parameter map keys with
    before/after, display name, position, z-order, slot layout, UI state)
  - edge added / edge removed (with edge metadata)
  - compartment-graph changes (compartment nodes) use the same machinery.
- **Editing contexts** each own a journal (one undo/redo stack per context).
  Every user-facing editing surface is a context; there is no project-wide
  stack:
  - each compartment's pipeline tab
  - the **Compartments** tab (compartment add/remove/move/rename and similar
    structure operations; user-decided 2026-12-01: these DO have a context)
  - **Project overview** and **Project settings** (metadata and settings
    changes are tracked there)
  - group editors (already have `JIPipeDedicatedGraphHistoryJournal`; it moves
    onto the same engine with a single-graph context)
  - `JIPipeDummyGraphHistoryJournal` stays a no-op for previews.
- An entry lands on the stack of the context where the action was initiated.
  When one action visibly affects several contexts, the same entry object is
  **cross-listed** into each affected context's stack (user-decided
  2026-12-01: e.g. disconnecting two compartments is tracked in the
  Compartments tab AND in the affected compartments' pipeline tabs, because it
  caused a visible change there). The delta exists once; undoing the entry
  from any member stack applies the inverse delta once and marks the entry
  applied in all member stacks.
- Entry ids are assigned by the engine (C1), are stable for the life of the
  session, and carry into the persistent manifest (wave D), so agents and UI
  can reference the same entry.
- The project journal is replaced by a **journal manager** that owns the
  per-context stacks and exposes the merged view used by the history dock.
  The existing `JIPipeHistoryJournal` interface is kept as the seam for the
  snapshot* helpers and undo/redo dispatch; its implementations change.

### 2. Diff/apply engine (wave C1, headless)

- Pure, UI-free classes: diff(stateA, stateB) -> delta; apply(state, delta)
  and applyInverse(state, delta). State is read from the live graph or a
  serialized base.
- **Delta granularity:** a changed element stores its whole serialized JSON
  (whole node tree per changed node, whole edge record per changed edge),
  compared and keyed by UUID/identity. Aspect-level fields (which parameter
  keys changed, position moved) are derived by comparing the stored trees and
  drive entry summaries and the agent diff output; the stored delta itself
  stays coarse and simple. Still diff-sized: unchanged nodes cost nothing.
- **Echo suppression lives in the engine:** applies are wrapped in an
  `isApplying()` scope; journal listeners (parameter events, graph events)
  ignore everything the journal itself applies, so a restore never journals
  its own effects, and a lazily-open entry is closed before an apply mutates
  the graph.
- The engine also exposes a general tree-diff between two serialized states
  (used for snapshot-vs-live and snapshot-vs-snapshot comparisons in the dock,
  the time-machine dialog, and the agent diff operation - one engine, no
  duplicate diff code in wave D).
- Entries store their delta plus a reference to the previous entry; the first
  entry of a session stores a full base state (serialized). Restore walks the
  chain only when jumping to an arbitrary entry; undo/redo applies the single
  entry's inverse/forward delta directly against the live graph.
- Node state serialization reuses the existing Jackson serialization of
  `JIPipeGraphNode` (same machinery the journal's deep copies use today).
- Restore of a node-removal re-registers the retained node instance when it
  still exists (identity contract), and falls back to deserialization for
  redo-of-remove or stale instances.
- Restore emits the same graph/node events the current `replaceWith` path
  emits, so panels (find panel, node finder) keep working; the remove/re-add
  handling of the find panel must keep passing its existing behavior.
- Retention: the existing `max-entries` application setting (default 50,
  0 disables, negative unlimited) applies per context stack.

### 3. Undo/redo semantics

- Undo undoes "the last operation the user had in mind": the newest entry of
  the acting context's stack, reverted by applying its inverse delta. Redo
  re-applies it.
- If the entry is cross-listed (its delta visibly affects other contexts),
  undoing it from the UI first shows a modern warning dialog with
  **OK / Cancel / Preview**, where Preview shows exactly what will change in
  which contexts (user-decided 2026-12-01). Apply-with-notification replaces
  the interim wave-A refusal once the diff journal lands; in wave A the
  refusal rule of section 9 still applies.
- Restoring an arbitrary entry (dock "restore", replacing "Go to") computes
  the chain from the current state to that entry and applies it as one bulk
  operation; the pre-restore state is recorded as an entry on the acting
  context's stack first (nothing is lost).
- Undo/redo buttons and shortcuts keep their ids and resolve against the
  active editing context's stack.

### 4. Parameter journaling and coalescing (wave C2)

- The journal listens to `JIPipeParameterCollection.ParameterChangedEvent` of
  every registered node (the events already exist; the find panel consumes
  them the same way).
- **Coalescing per what the user worked on**: per node, bursts of parameter
  events are coalesced with a short debounce window (~750 ms, constant,
  not user-facing) into one entry; flush also happens on commit points:
  focus loss in the parameter panel, dialog close, editor/tab switch, save,
  and immediately before any undo/redo/restore/manual snapshot.
- The entry stores first-before/last-after per changed key, labeled after the
  action ("Change parameters of node X"), so one spinner drag or one dialog
  session is exactly one undo step.
- Node renames are parameter changes (`jipipe:name`-equivalent key) and are
  captured by the same path.

### 5. Editor integration (wave C2)

- The ~45 `snapshotBefore*` call sites keep their call shape where practical:
  the helpers become begin-entry markers over the new engine, and the delta is
  computed lazily when the entry is closed (next begin, or flush at
  quiescence). New code records entries with explicit begin/end.
- The history dock lists the active context's stack with a scope selector
  (this tab / all contexts), renders each entry as a per-action diff summary
  ("Added node X", "Changed parameter Y on Z", "Moved 3 nodes"), and restores
  via the entry-scoped bulk restore of section 3.
- The race fix (P4) lands in wave A and carries over: capture is synchronous
  and consistent; the `cancelAll` + retry-swallow `CreateSnapshotRun` queue
  path is removed entirely.
- Tooltips route through `JIPipeShortcutRegistry.formatChord` +
  `TooltipUtils.createTooltipWithShortcutText` (P9, wave A).

### 6. Agent and MCP surface

- Agent/automation mutations keep landing as journal entries exactly like user
  actions (#1376, `AutomationHistoryParityTest` stays green; entries land on
  the context the operation mutates, via the automation context's graph
  override).
- Agents are additionally prompted to create a manual snapshot before starting
  a block of larger changes (wave D: `agents-block.md` guidance plus the
  snapshot operation's tool description).
- Agent mutations are not special-cased as non-undoable markers.

**Read access on history (read-only, allowed by default).** New automation
operations so an agent can compare and detect its own mistakes:

- `list_history`: the entries of the targeted editing context's journal
  (id, timestamp, label, description); from wave D on, also the persistent
  document history snapshots (metadata from the container manifest).
- A snapshot-diff operation: structured delta between a chosen snapshot (or
  history entry) and the live state, or between two snapshots - the same
  delta schema the journal uses, so an agent can see exactly what changed
  before deciding to undo.

**Permission-gated undo (write, default Ask).** Automation operations
`undo`/`redo` act on an editing context's stack with the same delta semantics
as the UI undo (section 3). Their schema takes an explicit, optional context
selector (compartment id, or a named context such as `compartments`,
`project-overview`, `project-settings`); the default is the agent's current
stage context (graph override) when one is set. There is deliberately **no
hard gate on editor focus** (user-decided 2026-12-01: agents are triggered
from different places); if no context is derivable, the operation fails with
an error naming the accepted selectors instead of guessing. They are not
read-only: the AutomationPermissionService resolves them to Ask by default
(allow-always grant per project, CLI `--mcp-permissions` overrides apply).

**Enriched Ask flow (user-decided 2026-12-01, applies to all Ask-gated
operations).** The Ask bubble gains a **Preview** button that opens a dialog
showing exactly what the operation would do, with the choices **allow once /
allow everything (this project) / deny** plus an optional free-text note the
user can attach ("don't touch that", "please verify"). The note travels back
to the agent in the MCP response envelope. Before the wait would time out,
the endpoint answers with a distinct **"User is afk"** status instead of a
deny, so the agent knows the user is absent rather than refusing. Exact
operation ids are stable snake_case literals (left to the builder, documented
in the tool catalog). Restore-from-history (section 8) stays UI-only for now;
exposing it to agents later would go through the same permission gate.

### 7. Persistent history: the .jipx `history/` slot (wave D)

- **Photoshop-style document history**: the history is part of the project
  file. Every save of a .jipx project appends a history snapshot to the
  container. History travels with the file; reopening a project restores the
  timeline.
- **A snapshot is a per-element, content-addressed state** (user-decided
  2026-12-01; not "project parts"): content-addressed objects hold individual
  node states, edge records, compartment records, layout/UI state, and the
  settings/dependencies documents. Selective restore therefore assembles its
  result from the selected elements' objects directly; a node re-added from a
  snapshot only gets its edges back if those edges are selected too, otherwise
  the dialog warns about dangling edges before applying. "Restore into new
  project" assembles a coherent project from the snapshot's full tree
  (dependencies and settings included).
- **Timing:** a snapshot is taken from the same materialization the save
  writes (keyed on the already-computed content, no second serialization) and
  is appended atomically with the save. History is only appended at save
  time; an unsaved project gets its first snapshot on its first successful
  save, and a restore-into-live on an unsaved (or unsaved-changes) project
  marks the project dirty and queues the pre-restore snapshot for the next
  save (so "never destroy the pre-restore state" holds even before saving).
- Layout inside the container (reserved slot, round-trip contract untouched;
  entries never listed as crate entities):

  ```
  history/
    manifest.json            ordered entries: id, timestamp, label,
                             description, tree hash
    objects/<sha256>         content-addressed objects (per-node states,
                             edge/compartment records, layout, settings
                             documents)
    trees/<sha256>           snapshot trees: {path -> object hash}
  ```

- A snapshot is a full logical state but stored content-addressed: unchanged
  objects are shared between snapshots, so repeated saves are cheap (P2's
  lesson applied to persistence). Objects are written on save; nothing is
  deserialized at load beyond the manifest (trees load on demand).
- Producers of snapshots: every successful save (automatic), the manual
  snapshot button, agent manual snapshots before larger change blocks. The
  timer-based backup system stays as-is and independent.
- **Retention: no age-based thinning.** History accumulates with the document;
  the user can clear history manually (timeline UI). One simple optional cap
  (max snapshots kept, default generous, e.g. 200) protects file size; this
  cap is my call and easy to change.
- `.jip` projects: no persistent history; the timeline surfaces are hidden for
  them. (Session undo still works everywhere.)

### 8. Time-machine restore dialog (wave D)

Replaces the dock's "Go to". Opened from the timeline/dock for a chosen
snapshot. Split pane, dialogs sized like every other app dialog:

```
+--------------------------------------+--------------------------------------+
| Restore "Before pipeline cleanup"    |  [preview of the selected state]     |
| from Dec 1, 14:32 (3 saves ago)      |                                      |
+--------------------------------------+  read-only rendering of the graph    |
| Things to restore:                   |  state at this snapshot (the whole   |
| [x] Compartment "Preprocess"         |  project, or the compartment(s)      |
|     [x] Node "Threshold" (changed    |  containing selected elements);      |
|         parameters: 2 keys)          |  falls back to a structured change   |
|     [ ] Node "Segment" (removed      |  list if canvas embedding is        |
|         since then)                  |  disproportionate                    |
| [x] Compartment "Analysis"           |                                      |
|     ...                              |                                      |
| [x] Edges (4 added, 1 removed)       |                                      |
| [ ] Compartment layout (renames)     |                                      |
+--------------------------------------+--------------------------------------+
| [Restore selection]  [Restore all]   |  [Restore into new project]  [Cancel]|
+--------------------------------------+--------------------------------------+
```

- Left: a detailed, selectable tree of what differs between the live state
  and the chosen snapshot (compartments, nodes with per-aspect changes, edges,
  compartment layout). The user chooses what to restore (default: all).
- Right: a preview of the state that would be restored.
- Actions: restore the selection, restore everything, or restore the snapshot
  **into a new project** (opens a fresh, unsaved project with that state; the
  current project is untouched).
- Safety: before any restore into the live project, the current state is
  written into the history stream (never destroy the pre-restore state), and a
  confirmation is shown when the project has unsaved changes. Restoring is a
  document-level jump: it starts a fresh editing session (undo stacks reset);
  the pre-restore state remains reachable one click away in the timeline.

### 9. Wave A interim fixes (land first, in the old architecture)

- Restore scoping: `goToSnapshot`/`Snapshot.restore()` respect the acting
  compartment; undo in one pipeline tab does not swap other compartments'
  state; the compartments editor and pipeline tabs stop silently reverting
  each other. Where a requested restore would visibly drop changes the user
  cannot see, the entry is refused with a status-bar explanation instead of
  being applied silently.
- Every snapshot capture is synchronous and consistent (`snapshotSync` becomes
  the only path; the async queue with `cancelAll` and the retry-swallow loop
  is deleted).
- Tooltips through the shortcut registry.
- Tests for stack semantics and restore scoping.

## MR / child-task breakdown

Each wave is one MR with its own child task (branch `<iid>-<name>`):

| Wave | Task | Content |
|---|---|---|
| A | #1420 | Interim correctness fixes (section 9) |
| C1 | #1418 | State-diff journal core, headless + tests (sections 1, 2, 3) |
| C2 | #1417 | Editor integration, parameter coalescing, dock rework, agent parity, permission-gated undo/redo operations, enriched Ask flow (sections 4, 5, 6) |
| D | #1419 | Persistent history, time-machine dialog, timeline, agent snapshot guidance, read-only history access for agents (sections 7, 8) |

Waves are sequential; each lands green on master.

## Testing

- Headless engine tests (C1): diff computation, apply/inverse, chain
  reconstruction, retention, serialization round-trips, node-identity
  contract, delta spanning compartments, echo suppression (`isApplying()`),
  cross-listing (one entry in several context stacks, applied once).
- Coalescing tests (C2): burst coalescing, flush triggers, first-before/
  last-after correctness; `AutomationHistoryParityTest` stays green; the
  permission gating of the undo/redo operations (Ask default, allow-always,
  CLI override), the context selector resolution, the response envelope with
  user note and the "User is afk" timeout status, and their input schemas.
- Container tests (D): manifest stability, round-trip through
  save/load/reopen, dedup (identical objects stored once), selective restore,
  restore-into-new-project, unknown-entry preservation.
- No Swing interaction/structure tests (user verifies UI by eye).

## Left to the builder

- The delta JSON shape around the decided whole-element granularity (ids as
  stable literals; document the envelope).
- Where the journal manager lives (project vs. workbench) and how contexts
  register/unregister on tab open/close; how the Compartments tab, Project
  overview and Project settings contexts are identified.
- The lazy entry-close mechanics for the legacy `snapshotBefore*` markers.
- The preview rendering choice in the restore dialog (canvas embedding vs.
  structured list fallback) and in the Ask preview dialog.
- Icon choices for new entries and timeline rows.
- Settings-page placement for the optional history cap.
- Exact ids of the new automation operations and the field names of their
  schemas; the MCP response envelope fields for the user note and afk status.
