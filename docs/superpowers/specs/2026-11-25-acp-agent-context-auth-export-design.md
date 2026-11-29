# ACP agent context, auth, transcript export, working spinner (2026-11-25)

Branch `1376-acp-client-and-ai-panel`, issue #1376. Fix/feature wave driven by live
testing with opencode (see the screenshots in the session: the agent had to
reverse-engineer a `.jipx` by unzipping it, and a running turn shows no progress
beyond the stop button).

## Intent and why

Live testing showed four gaps between what the ACP GUI offers and what a real
agent session needs:

1. The agent gets no JIPipe context. opencode reads `AGENTS.md` from its working
   directory (the project directory, via `resolveAcpCwd`) and skills from
   `.opencode/skills/` (+ `.claude/skills/`). JIPipe writes neither, so every
   session starts with the agent spelunking through the project file format.
2. A running turn gives no positive feedback. The busy state only disables the
   input and swaps send for stop.
3. Transcripts cannot leave the app. There is no export.
4. Unauthenticated agents fail `session/new` with `auth_required` and the user
   sees a raw error with no path to log in, although the initialize response
   advertises `authMethods` and the protocol has `session/authenticate`.

Additionally, the leftovers of the unpresented-info inventory from the commands
fix wave get picked up where they are still real (see "Inventory quickies").

## Goals

- A new (or existing) agent working directory contains a JIPipe-managed context
  written for THAT agent's conventions (instruction file, skill directory), plus
  a provisioned set of segment skills always reachable through the MCP
  `list_skills` / `load_skill` operations as the fallback.
- The agent loads only the skill that matches the task (progressive
  disclosure), never the whole set.
- The user can export the active session's transcript as JSON or Markdown.
- While a turn runs, the transcript shows an animated working indicator.
- `auth_required` leads the user through the advertised login methods and then
  into the session, for both agent-side and terminal-type methods.
- Agent-set session titles appear in the session list without a manual refresh;
  `session_info_update.updatedAt` lands on the record; unknown session updates
  are debug-logged.
- The agent picker's search field uses the same dedicated search control as the
  settings agent page (`JIPipeDesktopSearchTextField`), for consistency.
- Compartment removal from MCP asks for its own permission (default Ask) and
  refreshes the open UI and connected agents.
- Compartment disconnect through MCP runs the real cascade (visibility,
  forced disconnects, IO-interface transfer) behind its own Ask permission, and
  the generic connection-removal path no longer bypasses it at a live boundary.

## Non-goals and anti-goals

- No client-side `terminal/*` support (agents running commands in client
  terminals). Feature-sized, no agent needs it from us today. Deferred.
- No attachment gating on `promptCapabilities`. Recon showed attachments travel
  as path references, not embedded content blocks, so capabilities do not
  constrain anything we send today. Deferred until embedded-context sending
  exists. This corrects the earlier inventory item.
- No auth-state display in the picker or settings ("is this agent logged in?").
  Only the `auth_required` flow is built.
- The provisioning never destroys user content: outside the managed markers,
  user files are untouched.

## Constraints

- Repo rules: no em/en dashes; stable string literals for anything persisted;
  commits `type(#1376): subject`; no Swing interaction tests (the user
  verifies UI by eye); tests only for non-trivial logic.
- The provisioning and exporters are engine-level (`api/acp`, no Swing).
- Secrets discipline: no tokens in written files (the AGENTS.md block names the
  AI settings page, never a token or endpoint).
- **Agent capability parity (user principle, 2026-11-25): the agent can only do
  things the user can do.** Every automation operation must have a UI
  counterpart, mutations must pass the same guards the UI applies
  (extraction rules, validation gates, permission asks), and - the part the
  audit found missing - an agent mutation must land in the same undo history a
  user action lands in. An action the user cannot see in the history journal
  and cannot undo is not a user action.

## Approaches

### Agent context provisioning

Considered: (a) prompt-injection, (b) writing files only when absent,
(c) create-or-update with a managed marker block.

- (a) rejected: the context must also serve agents the user drives outside the
  first prompt, and prompt text costs context on every turn.
- (b) rejected: JIPipe updates would leave stale instructions forever.
- (c) picked: files in `<agent cwd>`. **Which instruction files, which skill
  directories, and which skill-discovery mechanism are per-agent** (see
  "Per-agent injection" below); each written file carries a marker-delimited
  managed block (`<!-- JIPipe:begin ... -->` / `<!-- JIPipe:end -->`). Missing
  file: created. File without markers: block appended, user content untouched.
  File with markers: block replaced in place. The skill files are fully
  managed and always overwritten.

#### Per-agent injection (user requirement, 2026-11-26)

The earlier design wrote the union of conventions for every agent (both
`AGENTS.md` and `CLAUDE.md`, both `.opencode/skills/` and `.claude/skills/`),
which is "always opencode plus company": an opencode session gets a
`CLAUDE.md` it never reads, a Claude session gets `.opencode/skills/`. ACP knows
which agent is being launched, so provisioning must target that agent.

Facts the design rests on (verified 2026-11-26):

- The ACP registry document carries no skill-convention field (id, name,
  version, description, authors, license, distribution, icon only), so the
  mapping is JIPipe's.
- MCP-provided skills (MCP extension `io.modelcontextprotocol/skills`) are not
  usable as the primary path: the official client matrix lists only ChatGPT,
  fast-agent and MCP Inspector, all partial, and no registry agent. It stays
  the documented fallback.
- Agent Skills (agentskills.io) is the open format JIPipe ship-set already
  follows (`SKILL.md` + frontmatter). Interop directory: `.agents/skills/`
  (Gemini discovers it as a first-class alias; other clients vary).
- Claude Code reads project skills from `.claude/skills/` and instructions from
  `CLAUDE.md`; Gemini CLI from `.agents/skills/` (or `.gemini/skills/`) and
  `GEMINI.md` (it also reads agent context files); opencode from
  `.opencode/skills` (+ `.claude/skills`, `.agents/skills`) and `AGENTS.md`.
- The agent is known at provisioning time: `AcpSessionManager.open()` resolves
  `cwdPath(record)` and has the launch config (registry agent id when the
  session was started from the picker; command basename otherwise).

Mapping (a JIPipe-side table, not derived from code names):

| Agent (registry id, command basename) | Instructions | Skills | Discovery |
|---|---|---|---|
| `opencode`, `opencode` | `AGENTS.md` | `.opencode/skills/<id>/SKILL.md` | native `skill` tool |
| `claude-acp`, `claude-agent-acp` | `CLAUDE.md` | `.claude/skills/<id>/SKILL.md` | native skills |
| `gemini`, `gemini` | `AGENTS.md` | `.agents/skills/<id>/SKILL.md` | native `activate_skill` |
| any other agent | `AGENTS.md` (generic fallback) | `.agents/skills/` (interop path) | whatever the agent supports, else MCP |
| the debug agent | `AGENTS.md` | `.agents/skills/` | MCP (`list_skills`) |

Rules:

- One table entry per agent: instruction file name(s), skill root, and a short
  discovery description used in the skill bodies ("your client lists skills
  from `.claude/skills`; if it does not, use the MCP `list_skills` tool").
- Unknown agents get the generic fallback (AGENTS.md + interop path) and the
  MCP route; no CLAUDE.md, no `.opencode/` unless the agent is opencode.
- The mapping is data (a small constants class), so adding an agent is one row
  and a test, never a code path. Stable string literals for the ids.
- The routing index in `AGENTS.md`/`CLAUDE.md` and the seven skill bodies stay
  shared; only the file names and directories differ per agent.
- Rewards are reaped, not left behind: when a session's agent convention
  changes (e.g. the user switches from opencode to Claude in the same project),
  the previous agent's managed files stay (they are the user's to delete) but
  are never re-written by the new agent's provisioning.
- The ship-set tests gain a per-agent matrix test: for each row, provisioning
  writes exactly that row's files and no others (this is what would have
  caught the "always opencode" shape).

#### Skills segmentation (taxonomy-anchored, progressive disclosure)

Users ask different kinds of JIPipe questions, and one skill for all of them
would be loaded whole for a question that needs one section. The split follows
**user intent - which tool family the agent leans on** - and is anchored on two
taxonomies the product already carries: the 13 top-level function branches
(`jipipe:function:*`) and the six `HueCategory` hue families. Both are stable
identifiers, both are verifiable (the function ids are stable literals, the
hue families are an enum), and both are already how the node picker groups
nodes.

The segmentation was checked against the 60 real workflows in
`/data/JIPipe/Example workflows` (10,236 nodes, 319 distinct node types):

- EVERY workflow (60/60) reads data in, segments or thresholds, and writes
  tables out. A cut that made "data in / science / tables out" separate skills
  would force three loads for one question and defeat progressive disclosure.
  Hence the cross-cutting rules (data in, export out, tables, annotations)
  live in ONE shared skill.
- Segmentation, ROIs, and classification dominate real usage (`ij1-threshold-auto2d`
  250 uses, `ij1-analyze-find-particles2d` 117, `annotate-split-by-annotation`
  125), which justifies a dedicated analysis skill.
- ML appears in 41/60 workflows and scripting in 21/60 - real but thematic, so
  they get a skill of their own.

| Skill | Hue family / function branches | Covers | MCP lean |
|---|---|---|---|
| `jipipe-pipelines` | graph, templates, misc | Graph structure, compartments, parameters, templates, arranging | Query + Modify |
| `jipipe-data-tables` | DATA + EXCHANGE | Sources/import, annotations, tables, statistics, export | Query + Modify |
| `jipipe-image-analysis` | GEOMETRY + ANALYSIS | Filtering, thresholding, segmentation, ROIs, particles, measurement, tracking | Query + Modify |
| `jipipe-machine-learning` | INTELLIGENCE | Cellpose, ONNX, model training, prediction, classification | Query + Modify |
| `jipipe-scripting` | INTELLIGENCE + TEXT & MARKUP | Expressions, scripts, rules, text/markup nodes | Query + Modify |
| `jipipe-visualization` | VISUALIZATION | Plots, figures, tables-to-plots | Query + Render + Modify |
| `jipipe-app` | (none) | The GUI itself: screenshots, viewer, panels, selections, operations discovery | Render + UI |

Seven skills, each with a clearly stated "when to use" in its description, and
a **routing index** in `AGENTS.md`: a five-line table mapping a user request to
the skill(s) to load. Because real questions cross skills (whole pipeline
builds), the index explicitly says "load the 2-3 skills your request touches."

**Knowledge-base pointers (the user's point).** The knowledge base is not
visible to the agent by default; a skill is only useful if it says what depth
is available. Every skill body opens with a "Deeper knowledge" line naming the
`KdbDomain` domains it draws on and the `KdbEntryKind` kinds to expect for that
domain (concepts, patterns, mistakes, decision trees), and instructs the agent
to call `search_knowledge` with the domain before answering a non-trivial
question. The index in `AGENTS.md` repeats this once: "your skills point at
knowledge-base domains; search them, do not guess." The builder verifies the
domain names against `KdbDomain` and the kinds against `KdbEntryKind`.

**Real workflows as evidence, not content.** `/data/JIPipe/Example workflows`
is a machine outside the repo and must not be a runtime dependency. It is a
BUILD-TIME source: the builder mines it once to write each skill's "typical
pipeline shape" section (the node chains that recur, e.g. `import-file-list`
to threshold to particles to measure to `table-*` to `iji-export-table`), and
cites the workflow names the shape came from. The provisioned skill contains
only the distilled shapes; a stale example directory changes nothing at
runtime.

Deliberate cuts: no skill per knowledge domain (eleven domains include
`plugin-dev` and `project-management`, different audiences folded into
`pipelines` and `data-tables`); no skill per function branch (13 branches, but
five of them are always loaded together in practice - see the 60/60 finding);
no skill for the MCP operation catalog itself (the agent discovers tools
through the protocol; `jipipe-app` covers finding them).

Progressive disclosure is the point of the split, so nothing loads eagerly:

- `AGENTS.md` names no skill bodies. It carries the routing index (scenario to
  skill name) and one rule: load the matching skill before starting a JIPipe
  task. Adding a skill later is an index edit plus a new file, not a rewrite.
- opencode discovers skills through its `skill` tool (`.opencode/skills/*/SKILL.md`
  is listed in the tool description), so listing seven is cheap and expected.
- To ALSO serve agents whose ACP client does not do skill discovery, the same
  set is reachable through the MCP `list_skills` / `load_skill` operations
  (below), and each skill body states that fallback.
- Each skill ships behavior rules, not only facts: which operations to prefer,
  and which shortcuts to avoid. Example (`jipipe-pipelines`): the graph is read
  through `query_graph` / `query_node`; there is never a reason to unzip the
  project file to learn node ids or parameters (that shortcut is exactly what
  happened in live testing: `unzip ... .jipx` then `json.load`). Example
  (`jipipe-image-analysis`): never reimplement a node's logic in a script; run
  the pipeline and read diagnostics.

**Validation by visualization (user requirement from a colleague's procedure).**
An agent result the user cannot see is not validated. The analysis-carrying
skills (`jipipe-image-analysis`, `jipipe-data-tables`,
`jipipe-machine-learning`) each carry a mandatory "Validate visually" section:
after each analysis stage, the agent adds or points to a visual artifact - a
plot node on the measured table, an overlay/export of the segmentation on the
input image, a histogram of the result distribution - and names the concrete
mechanics (the plotting nodes, the Render/Viewer/Screenshot MCP operations) so
both the agent and the user can check what the pipeline actually produces,
before the agent declares the task done. `jipipe-visualization` is the
mechanics home (HOW to plot well); the rule of WHEN (always, at validation
points) lives in the analysis skills. The `AGENTS.md` managed block states the
culture once, generically: prefer pipelines whose intermediate and final
results are visible (plots, overlays, exports); numbers without a view are not
validation. The ship-set test pins the section's presence in the three
analysis skills.

The skill bodies are separate classpath resources under
`org/hkijena/jipipe/api/acp/context/skills/<skill-id>/SKILL.md` (frontmatter:
name, description); the provisioner writes each into the skill root of the
launched agent's convention (see "Per-agent injection").
Tests pin the ship set: every skill has non-empty frontmatter name/description,
name matches its directory, and the set is the seven above (a generated ship
set with one owner, so an exact-count pin is correct here).

When: on every session open (fresh and restore), before the ACP `session/new`
/ `session/load` exchange, in `AcpSessionManager` through a new
`AcpAgentContextProvisioner`. Idempotent and cheap; write failures are logged
(WARN) and never block the session.

The `AGENTS.md` block and the skill bodies live as classpath resources under
`org/hkijena/jipipe/api/acp/context/`. The builder must verify the project file
facts against a real `.jipx` before finalizing the text (the screenshot shows
`project/graph.json` and `project/dependencies.json` inside the zip; confirm the
JSON keys, the node id field name, and the offline docs location in an
installed JIPipe), verify the knowledge domains named in each skill against
`KdbDomain`, and mine the example workflows for the recurring node chains.

### Transcript export

Considered: (a) export in the session list per row, (b) export button in the
chat's bottom toolbar.

- (a) rejected: the session list has no per-row actions today; adding a menu
  there is a bigger UI change than the item needs.
- (b) picked: an icon-only "Export transcript" button in the chat toolbar's
  left cluster (next to attach and commands), with a popup offering
  "Export as JSON" and "Export as Markdown", saving through the desktop file
  chooser wrappers.

`AcpTranscriptExporter` (engine-level): a user-facing export mode added to the
existing `AcpTranscriptExport` class (same class, separate methods: the
restore/re-injection primer format and its `AcpTranscriptRestoreTest` pins stay
untouched - the primer format is prompt content, not a user-facing render).
`toJson` wraps `{formatVersion: 1, exportedAt: ISO-8601 UTC, session: {id, title,
launchConfigId, agentSideSessionId, cwd, createdAt, updatedAt}, transcript:
[entries]}` (entries are the persisted Jackson model, round-trippable).
`toMarkdown` (user-facing variant) merges consecutive chunk entries of the same
type and messageId into one flowing text block (chunks arrive split), renders
thoughts as quoted italic blocks, tool calls as one line each
(`- (status) tool: text`), and usage as a footer. File name suggestion:
`<title or session id>-<yyyyMMdd-HHmm>`.

### Working spinner

Considered: (a) status strip above the composer, (b) transient row at the
transcript end.

- (b) picked (matches where the user drew the missing piece): the chat log
  renders an extra transient last row while busy: an animated spinner
  (self-painted rotating arc, Swing Timer; no font-dependent glyphs), the label
  "<agent> is working..." and elapsed m:ss. Transcript batches insert before
  it, so it stays last; it is render-only and never persisted; it disappears
  when the busy supplier goes false. The chat UI already owns the busy
  supplier; the log UI gets the same supplier.

### Auth

Considered: (a) showing the login command as text for the user to run,
(b) running the terminal login inside JIPipe.

- (b) picked (the user's choice): mirrors Zed. Agent-type methods call
  `session/authenticate` directly; terminal-type methods spawn the agent
  program (launch command + method args, method env added) in a modal dialog
  with a live output pane, wait for exit, treat 0 as success, then reconnect
  and retry the open once.

Flow: `AcpConnection` captures `authMethods` from the initialize result
(currently dropped) and advertises the `auth.terminal` client capability: the
protocol only lets a conformant agent offer terminal-type methods to a client
that advertises it, and with the visible-login flow built the capability is
truthful. This is a wire-visible change to the connection's capability set
(which was deliberately the closed v1 set) - accepted because the alternative
is that no conformant agent ever offers terminal login to us.

`AcpSessionManager.open()` maps the `AUTHENTICATION_REQUIRED` protocol error
from the session/open ladder to a new typed `AcpAuthenticationRequiredException`
carrying the methods. `auth_required` is non-fallbackable: a failure on the
`session/load` rung raises the typed exception immediately instead of falling
back to the re-injection rung (which would fail with the same error). The open
job ends with the exception; the threading model keeps the executor free: the
assistant panel catches it on the EDT, shows the dialog, and a successful login
starts a fresh open job (the one automatic retry). Closing the dialog or the
panel cancels; nothing blocks a worker thread on the dialog.

`JIPipeDesktopAcpAuthDialog`: radio list of methods (name, description), OK
runs the method as above (agent-type: `session/authenticate` on the live
connection; terminal-type: spawn the agent program, launch command + method
args, method env added, in the dialog's output pane; exit 0 = success), then
the panel restarts the connection and retries the open once. A non-zero login
exit keeps the dialog open for retry or cancel.

Reconnection after terminal login: the manager evicts the cached connection for
the launch config and creates a fresh `AcpConnection` (the start-once contract
of `AcpConnection.start()` stays intact; no state reset on the live instance).
Concurrent live sessions on the same agent (rare: an unauthenticated agent
normally has none) get the standard connection-death notice; that tradeoff is
accepted and documented on the restart method.

Test leg without opencode: the debug agent grows an auth mode
(env `JIPIPE_DEBUG_AGENT_AUTH_METHOD=<id>`: initialize advertises an agent-type
method, `session/new` and `session/load` answer `auth_required` until
`authenticate` was called; env `JIPIPE_DEBUG_AGENT_LOGIN=1`: the process exits 0
immediately, exercising the terminal runner). The chain test pins the
agent-method leg end to end; the terminal runner gets its own test.

### Skill discovery operations (`list_skills`, `load_skill`)

Without them the seven skills are inert: `AGENTS.md` names no skill, so the
agent could not find one. Both are MCP operations in the `Meta` category,
because they describe the JIPipe context rather than act on the project:

- `list_skills` (read-only): no parameters; returns one entry per provisioned
  skill of the current project window's agent context directory (the skills
  that exist on disk right now), with `id`, `name`, `description`, and the
  "when to use" line. Fail-closed: a missing context directory returns an empty
  list, never an error.
- `load_skill` (read-only): parameter `id` (string, required); returns the
  skill's full body text. An unknown id is an `invalid` error naming the
  available ids.

Both read from the same provisioner that wrote the files, so the served set and
the on-disk set cannot diverge. Registered in `AutomationPlugin` like every
other operation; they appear in the MCP tool catalog automatically
(`docs/superpowers/specs/2026-11-16-mcp-server-design.md` catalog list grows).

This item lands BEFORE the provisioning item in build order, so the skills have
a transport when they first ship.

### Compartment disconnect: dedicated permission, the real cascade, and the boundary guard (user-reported, severity raised by the user)

Compartment DISCONNECT is not compartment removal. Users sever a
compartment-to-compartment connection (the compartment graph edge from the
source compartment's output to the target compartment), which cascades:
the output node's visibility is recomputed, main-graph edges that are no longer
valid are force-disconnected, and an `IOInterfaceAlgorithm` node is inserted at
the affected boundary (the transfer to IO interface). This cascade lives in
`JIPipeProject.updateCompartmentVisibility()`, driven by every compartment
graph change. Because it restructures OTHER compartments, disconnect is a
higher-severity operation than a plain node disconnect.

Two defects on the MCP path:

1. **No dedicated operation or permission.** External MCP always operates on
   the main graph (`AutomationContext.getGraph()`; the graph override is
   internal-only), so an agent disconnects compartments by severing a
   `JIPipeProjectCompartmentOutput` boundary edge with the generic connection
   operation. That end-run skips the cascade entirely: no visibility update, no
   IO interface transfer, no compartment events - the pipeline is left in the
   broken half-state the user reported. Fix, two parts:
   - a dedicated operation `graph.disconnect_compartment` (stable literal,
     default **Ask**) that performs the disconnect the UI way: sever the
     compartment graph edge, let `updateCompartmentVisibility()` run the
     cascade, and publish one
     `ConnectionChangedEvent(projectId, sourceCompartment, sourceSlotName,
     targetCompartment, targetSlotName, "removed")` per severed connection
     (the existing bus event vocabulary; no new class);
   - a guard on the generic connection-removal operation: when the edge's
     source node is a `JIPipeProjectCompartmentOutput` (a live compartment
     boundary; after a disconnect the boundary is a plain `IOInterfaceAlgorithm`
     and stays freely editable), refuse with an error directing the agent to
     `graph.disconnect_compartment`. UI behavior is unchanged: this governs the
     agent path only.
2. **Event discipline (the deja lesson from the move_node fix):** automation
   mutations must leave the graph-event state such that open canvases refresh.
   The compartment graph disconnect fires its own `GraphChangedEvent` (the
   project listener cascades), and the cascade's final main-graph
   `GraphChangedEvent` refreshes the pipeline canvas. The new task pins both
   with tests: after `graph.disconnect_compartment`, the target compartment
   contains an `IOInterfaceAlgorithm` where the boundary was, the invalidated
   main-graph edges are gone, and both graph-changed events fired.

Ruling (user-confirmed): compartment REMOVAL keeps its own dedicated
permission (`graph.remove_compartment`, Task 2) and is unaffected by this
item; disconnect gets its own operation, its own permission, and the boundary
guard.

### Compartment removal: dedicated permission + missing events (user-reported)

Two confirmed defects on the compartment removal path:

1. **No dedicated permission.** `AutomationPermissionService` derives the state
   purely from `isReadOnly()` (read-only Allow, everything else Ask), with
   per-operation overrides in the settings map. Compartment removal has no
   operation of its own today and, on the paths where it is reachable, inherits
   a generic Modify grant. Fix: a dedicated operation id
   `graph.remove_compartment` (stable literal, appended to the permission
   settings), default **Ask** even when the user granted broad Modify access.
2. **It does not emit the events the UI listens to.** Removing nodes through
   MCP publishes `NodeRemovedEvent`, but compartment removal publishes nothing
   on `ctx.getEventBus()` and does not raise the project's
   `compartmentRemovedEventEmitter`, so the open workbench (which subscribes at
   `JIPipeDesktopProjectWorkbench:308` / `:668`) is never told. Fix: the new
   operation raises both - one `CompartmentRemovedEvent` on the project
   emitter (client-side UI refresh, the same path the project's own
   `removeCompartment` takes) per removed compartment, and one
   `CompartmentRemovedEvent` (automation event, new) on the event bus for
   connected agents.

Also verify the existing `removeNode` MCP path: `JIPipeAutomationAPI.removeNode`
calls `graph.removeNode(node, true)`, which returns early WITHOUT removing
anything when `TaxonomyView.behaviorFlags(...).canExtract()` is false, yet it
publishes `NodeRemovedEvent` unconditionally. The operation must report a
`failed`/`denied` error instead of a false success. This is a contract bug
found while tracing the compartment path and rides with this item.

### Inventory quickies

- `session_info_update.updatedAt`: parsed (ISO-8601) into the record's updated
  time in `captureProtocolState`; parse failures ignored.
- `UnknownSessionUpdate`: one debug log line in the translator.
- Agent-set titles: `AcpSessionManager` grows a metadata listener channel
  (mirroring `onUpdate`); `captureProtocolState` fires it on a title change;
  the session list panel subscribes and re-renders.

## What is left to the builder

- Exact ACP error-code constant and exception propagation path for
  `auth_required` (verify how `AcpProtocolException` surfaces through the open
  ladder).
- Spinner row insertion mechanics inside the chat log's batched layout (the row
  must stay last and never enter the persisted transcript).
- The `AGENTS.md` block text and the seven skill bodies (verify facts against a
  real `.jipx` and an installed JIPipe first; each body states its tool family
  and its avoid-the-shortcut rules).
- Save-chooser wrapper for the export (the desktop open wrappers exist; use the
  matching save path).

## Build order

1. Inventory quickies + picker search control (small, independent).
2. Compartment removal permission and events (engine + operation + tests).
2b. Compartment disconnect: dedicated operation + permission, boundary guard, cascade pinned by tests.
2c. History-journal parity: every agent mutation lands in the undo history (approved 2026-11-25; dispatches after Task 3's review since only one implementer runs at a time).
3. Working spinner.
4. Transcript export.
5. Skill discovery operations (`list_skills`, `load_skill`).
6. Context provisioning (`AGENTS.md` / `CLAUDE.md` block + the seven skills).
7. Auth flow.

## Test plan

- Provisioner: headless JUnit (create, update-in-place, append-when-unmarked,
  user content preserved, byte-stable idempotent second run; ship-set pin: the
  seven skills, each with a matching directory name and non-empty frontmatter).
- Skill operations: `list_skills` returns the provisioned set for a temp context
  directory; `load_skill` round-trips a body and fails closed on an unknown id.
- Compartment removal: the permission resolves to Ask by default even with a
  broad Modify grant; removal raises the project emitter event and the bus
  event; `removeNode` on a non-extractable node reports an error, not success.
- Exporter: markdown chunk-merge rendering; JSON round-trip.
- Auth: debug-agent chain test (agent-method leg end to end); terminal runner
  test against the debug agent's login mode.
- Spinner, dialog, export buttons: user verifies by eye (no Swing tests).

## Deferred (with reasons)

- Client-side `terminal/*`: feature-sized subsystem, no current consumer.
- Attachment gating on `promptCapabilities`: nothing to gate; attachments are path references.
- Auth-state display in picker/settings.

## Wave record (2026-11-25; amended 2026-11-26)

All nine tasks shipped; final whole-wave review returned "with fixes", and the fix wave (63baee1dd0) closed every finding (re-review: all addressed, no new Critical/Important). Suites at close: core 2047 run / 0 failures (2 known env-conditional skips), launcher 173 / 0 failures. Commits: d046db225a..63baee1dd0 (20 + the fix wave).

Shipped: picker search control; live session metadata (titles, updatedAt) with sink disposal; unknown-update debug log; compartment removal and disconnect as dedicated Ask-permission operations with real events and the boundary guard; history-journal parity (`snapshotSync`, "Agent: <op>" entries, rapid-fire safe); the working spinner; transcript export (JSON/Markdown with suggested file name); the skill read-back operations (`list_skills`, `load_skill`) and traversal-safe catalog; provisioning of AGENTS.md/CLAUDE.md plus the seven skills (content facts pinned against the registry dump and the knowledge enums); the auth flow (`authMethods`, `auth.terminal`, non-fallbackable typed exception, visible terminal login with an interactive stdin row, connection restart) with the debug agent's two simulated legs.

Accepted deviations from "user files are untouched" (documented, pinned by tests): the upsert normalizes AGENTS.md/CLAUDE.md line endings to LF (text preserved; CRLF pinned by test), and a stray begin marker without its end marker causes the NEXT run to treat everything from the stray marker to the end marker as managed (documented; keep marker pairs balanced). The upsert writes only when content differs.

Eye-test list for the project owner (the standing no-Swing-tests ruling): live opencode session (seven skills listed by the agent, `AGENTS.md`/`CLAUDE.md`/`.opencode/skills/` appear in the project directory, the blob-images prompt uses `query_graph` instead of unzipping); the working spinner under `/slow`; the export dialog with its suggested file name; the auth dialog walkthrough with opencode logged out (agent-type and, if available, terminal-type login; the interactive input row); session titles updating live in the session list.

Deferred at wave close (the ledger in .superpowers/sdd holds the full per-task list; highlights): the UI's own async undo race (pre-existing, needs the owner's decision on the Feb 2025 perf tradeoff); interactive TUI logins via the dialog (token/URL/device-code flows work; full TUI needs the agent's own terminal); the auth timeout diagnostic wording and the EDT pipe-write nit; catalog symlink containment is lexical; the arrange/metadata/rot-check precision nits.

Sub-wave 2026-11-26 (per-agent injection, user requirement): the shipped
provisioning wrote the union of conventions for every agent. Replaced by a
per-agent table (see "Per-agent injection"): opencode gets `AGENTS.md` +
`.opencode/skills/`, Claude gets `CLAUDE.md` + `.claude/skills/`, Gemini gets
`AGENTS.md` + `.agents/skills/`, unknown agents get the generic fallback
(`AGENTS.md` + `.agents/skills/`), and the MCP `list_skills`/`load_skill` route
stays the always-available fallback (the MCP skills extension has no registry
agent support today). The ship-set test gains a per-agent matrix pin: each row
writes exactly its own files and no others.

Sub-wave implemented: commits a18c3cefbc (the conventions table), b30368d4e2
(every-convention-root skill read-back), 77da530952 (provisioning only the
launched agent's files), d0215eb6ce (sessions passing their launch config's
conventions), plus the final commit of the wave, which appends each
convention's discovery note to every written skill body as a final
`Discovery: ` line (the classpath resources stay convention-neutral) and
pins the per-agent matrix: for each of the four conventions, a fresh
provisioning writes exactly its instruction file plus the seven skill
directories, nothing else.

Final review and fix wave: the whole-wave review (boulder) returned "with
fixes", zero Critical/Important; fix commit b0fc1ef485 pinned the three
contracts the sub-wave created (the catalog's first-well-formed-root rule in
Javadoc plus a malformed-earlier-root fall-through test, and a
cross-convention never-re-written/never-deleted test) and reworded the stale
union prose (conventions class Javadoc, agents-block routing sentence, now
convention-neutral). Scoped re-review: all findings addressed, no new
breakage. Verification: core suite 2067 run, 0 failures, 2 known
env-conditional skips; launcher suite 173 run, 0 failures.

Deferred minors riding after this sub-wave (cosmetic; fold into the next
change touching the same file):

- AcpAgentContextProvisionerTest: the new cross-convention test's comment
  "so no test covered this today" is stale the moment the test exists.
- AcpAgentSkillCatalogTest class Javadoc: "resolved to the first root" is one
  word behind the documented "first root whose SKILL.md parses well-formed"
  rule.
- AcpSessionManagerInMemoryTest: the two-arg config helper's command parameter
  never reaches the code under test (id decides resolution); delete the
  overload or point the resolver at it on the next touch.
- AcpAgentContextShipSetTest: the matrix test's deleteOnExit cannot clean
  non-empty temp dirs (four /tmp leaks per run); a @ParameterizedTest with
  @TempDir is the clean shape on the next touch.
- ProvisionedSkillsServedOverMcpTest: provisionedBody Javadoc could name "the
  generic convention's discovery line" for precision.
- AcpAgentConventions.commandBasename: a hand-installed Windows agent whose
  command carries .exe/.cmd/.bat resolves to GENERIC (graceful degradation,
  registry agents unaffected because id resolution wins first); strip the
  extension only if hand-installed Windows agents prove a real audience.
