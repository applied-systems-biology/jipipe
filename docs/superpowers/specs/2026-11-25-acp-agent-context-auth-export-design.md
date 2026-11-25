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

- A new (or existing) agent working directory contains a JIPipe-managed context:
  `AGENTS.md`, `CLAUDE.md`, and a provisioned set of segment skills served to
  the agent through the MCP `list_skills` / `load_skill` operations.
- The agent loads only the skill that matches the task (progressive
  disclosure), never the whole set.
- The user can export the active session's transcript as JSON or Markdown.
- While a turn runs, the transcript shows an animated working indicator.
- `auth_required` leads the user through the advertised login methods and then
  into the session, for both agent-side and terminal-type methods.
- Agent-set session titles appear in the session list without a manual refresh;
  `session_info_update.updatedAt` lands on the record; unknown session updates
  are debug-logged.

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

## Approaches

### Agent context provisioning

Considered: (a) prompt-injection, (b) writing files only when absent,
(c) create-or-update with a managed marker block.

- (a) rejected: the context must also serve agents the user drives outside the
  first prompt, and prompt text costs context on every turn.
- (b) rejected: JIPipe updates would leave stale instructions forever.
- (c) picked: files in `<agent cwd>`; `AGENTS.md` and `CLAUDE.md` carry a
  marker-delimited managed block (`<!-- JIPipe:begin ... -->` /
  `<!-- JIPipe:end -->`). Missing file: created. File without markers: block
  appended, user content untouched. File with markers: block replaced in place.
  `CLAUDE.md` gets the same block content (byte-identical, no import tricks, so
  Claude Code works even if it ignores imports). The skill files are fully
  managed and always overwritten.

#### Skills segmentation (seven skills, progressive disclosure)

Users ask different kinds of JIPipe questions, and one skill for all of them
would be loaded whole for a question that needs one section. The split follows
user intent - which tool family the agent leans on, what "done" looks like,
which mistakes to preempt - and aligns with two taxonomies the product already
carries: the MCP operation categories (Query 40 / Modify 25 / Execute 9 /
Render 6) and the knowledge base domains. Skill names and descriptions are
stable identifiers: they are persisted in the provisioned skill files and are
the selection surface the agent sees.

| Skill | Covers | MCP lean, knowledge domains |
|---|---|---|
| `jipipe-pipelines` | Find nodes, set parameters, connect slots, arrange, templates | Query + Modify; core-semantics, parameters |
| `jipipe-data-sources` | File/folder/URL sources, formats, import/export, result writing | Query + Modify; data-management, file-formats |
| `jipipe-running` | Run, watch, fix: batch runs, cache, progress, logs, diagnostics | Execute + Diagnostics; running-pipelines, mistake entries |
| `jipipe-tables` | Tables, columns, statistics, grouping, table-to-image handoffs | Query + Modify; tables |
| `jipipe-quantification` | Segmentation, ROIs, objects, regions, filaments, tracking, measurement | Query + Modify; bioimage-analysis |
| `jipipe-expressions` | Expression language in nodes, rules, scripts, table expressions | Query; expressions, plugin-dev |
| `jipipe-gui` | The app itself: screenshots, viewer, panel state, selections | Render + UI operations |

Deliberate cuts: no skill per knowledge domain (eleven domains include
`plugin-dev` and `project-management`, different audiences folded into
`expressions` and `pipelines`); no skill for the MCP operation catalog itself
(the agent discovers tools through the protocol, not through a skill).

Progressive disclosure is the point of the split, so nothing loads eagerly:

- The `AGENTS.md` managed block issues NO skill list and no skill names. It
  states one rule: before a JIPipe task, call `list_skills` and load the
  matching skill with `load_skill`. Adding or renaming a skill therefore never
  changes `AGENTS.md` (no re-provisioning churn).
- `list_skills` and `load_skill` are NEW MCP operations (category Meta) that
  serve the provisioned skills that actually exist on disk: `list_skills`
  returns name + description + "when to use", `load_skill` returns the full
  body. The agent selects on the description and goes deeper through
  `search_knowledge`.
- Each skill ships behavior rules, not only facts: which operations to prefer,
  and which shortcuts to avoid. Example (`jipipe-pipelines`): the graph is read
  through `query_graph` / `query_node`; there is never a reason to unzip the
  project file to learn node ids or parameters (that shortcut is exactly what
  happened in live testing). Example (`jipipe-running`): never reimplement a
  node's logic in a script; run the pipeline and read diagnostics.

The skill bodies are separate classpath resources under
`org/hkijena/jipipe/api/acp/context/skills/<skill-id>/SKILL.md` (frontmatter:
name, description); the provisioner writes each into
`.opencode/skills/<skill-id>/SKILL.md` and `.claude/skills/<skill-id>/SKILL.md`.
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
installed JIPipe), and verify that the knowledge domains named in each skill
match `KdbDomain`.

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

1. Inventory quickies (small, independent).
2. Working spinner.
3. Transcript export.
4. Skill discovery operations (`list_skills`, `load_skill`).
5. Context provisioning (`AGENTS.md` / `CLAUDE.md` block + the seven skills).
6. Auth flow.

## Test plan

- Provisioner: headless JUnit (create, update-in-place, append-when-unmarked,
  user content preserved, byte-stable idempotent second run; ship-set pin: the
  seven skills, each with a matching directory name and non-empty frontmatter).
- Skill operations: `list_skills` returns the provisioned set for a temp context
  directory; `load_skill` round-trips a body and fails closed on an unknown id.
- Exporter: markdown chunk-merge rendering; JSON round-trip.
- Auth: debug-agent chain test (agent-method leg end to end); terminal runner
  test against the debug agent's login mode.
- Spinner, dialog, export buttons: user verifies by eye (no Swing tests).

## Deferred (with reasons)

- Client-side `terminal/*`: feature-sized subsystem, no current consumer.
- Attachment gating on `promptCapabilities`: nothing to gate; attachments are
  path references.
- Auth-state display in picker/settings.
