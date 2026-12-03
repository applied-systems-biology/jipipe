# MCP project initialization gate - design

Date: 2026-12-03
Work item: #1427
Milestone: JIPipe AI

## Intent and why

Users increasingly drive JIPipe with external agents (Codex, OpenCode, Claude Code)
over MCP instead of the internal ACP chat. The ACP system sets the agent up on
every session open: it provisions the managed JIPipe block into the agent's
instruction file and the seven skills into the agent's skill root, and the session
cwd is the project directory. An agent that connects over MCP gets none of this:
no instruction file, no skills on disk, no hint where to work. Based on how the
serena MCP gates features behind project activation, JIPipe's MCP layer redirects
agents to an initialization operation by default; the operation provisions the
same agent context the ACP session open would, and keeps it current.

Two minor fixes ride along in the same change (same work item): bulk buttons for
the MCP permission table, and removal of the noop "Auto-start" setting.

## Goals

- An agent connecting over MCP ends up with the same project context an ACP
  session would have: instruction file with the managed block, skills on disk,
  user paths, and the knowledge of where to work.
- Agent instructions are refreshed whenever initialization runs: the managed
  block upsert replaces stale content (recently added jipipe-side instructions
  reach agents that initialize again).
- The redirect is the default; a setting turns enforcement off for users who
  do not want it.
- Users who trust their agents can grant permissions in bulk.

## Non-goals

- No forcing of the agent's working directory: over MCP, JIPipe cannot chdir the
  agent; the initialization result tells the agent where to work instead.
- No provisioning of every agent's files at once (that ACP decision stands for
  known agents; over MCP the agent states its own convention).
- No persistent "initialized" flag: state dies with the JIPipe instance, so each
  instance lifetime re-initializes once and refreshes the instructions.
- No changes to the broker: routing and tool listing stay untouched.

## Approaches considered

1. **GENERIC-only provisioning** (initial proposal): `initialize_project` always
   provisions the generic convention (`AGENTS.md` + `.agents/skills`). Simple,
   but an agent with a native convention (Claude Code: `CLAUDE.md`,
   `.claude/skills`) silently gets files it may never read.
2. **Agent parameter plus lookup operation** (chosen, user decision): an
   additional read-only operation lists the supported agents (`generic` among
   them), and `initialize_project` takes the agent as a parameter and provisions
   that agent's conventions - the same per-agent files an ACP session open
   writes. The redirect plus the required parameter steer the agent through
   both calls.

Gate placement: the instance-side dispatch
(`JIPipeDesktopMCPIntegration.execute`) is the single point where the project
key is resolved and where a normal (non-error) result can be returned; the
broker only forwards. Enforcing there covers the endpoint path and direct
callers alike.

## Confirmed decisions

1. **New operation `initialize_project`** (Meta category, `readOnly = true`,
   registered in `AutomationPlugin`):
   - Input schema: required string parameter `agent`, enum of the supported
     ids. Required (user decision): some agents shortcut optional parameters,
     and a bare call must not silently provision the wrong convention; a
     missing `agent` fails schema validation before dispatch.
   - Resolves the project directory via
     `AcpAgentContextDirectories.contextDirectory(project)`, then provisions
     with the agent's conventions and the project's named user paths - the
     same `AcpAgentContextProvisioner` call the ACP session open makes. The
     managed block upsert is what keeps instructions current.
   - A project without a work directory (unsaved) returns an agent-readable
     error asking to save the project first (no interactive save dialog from
     the MCP path).
   - The result reports the applied convention: project path, instruction file
     path, skill root, provisioned skill ids, and agent-facing instructions
     (work from the project directory, read the instruction file, or use the
     `list_skills`/`load_skill` MCP route).
   - Read-only in the permission sense: it writes only managed content
     (block between markers, skill files), preserves user content, and is
     what ACP writes silently on session open; it defaults to Allow. The
     alternative (Ask default) was considered and dropped: it would put one
     manual confirmation in front of every first initialization per project,
     including unattended sessions.
2. **New operation `list_supported_agents`** (read-only, registry-global,
   ungated): returns id, display name, instruction file, and skill root for
   `opencode`, `claude`, `gemini`, `kiro`, `windsurf`, and `generic`. The id
   list is one static list (stable string literals) that feeds both this
   operation and the `agent` enum of `initialize_project`, so the two cannot
   drift. Agents whose client is not listed pass `generic` (codex, cursor,
   goose, copilot, and amp already resolve to the generic convention in
   `AcpAgentConventions`).
3. **Initialization gate** in `JIPipeDesktopMCPIntegration.execute`:
   - In-memory set of initialized project keys; dies with the instance.
   - When the new setting is on (default) and the operation is project-bound
     (a project window was resolved) and is not `initialize_project` and the
     key is uninitialized: return a normal result instead of dispatching:
     `{initialization-required: true, operation: "initialize_project",
     message: ...}`. The message names the required `agent` parameter and
     `list_supported_agents` as the lookup.
   - Registry-global operations (`list_projects`, `list_algorithms`,
     `get_node_docs`, `list_supported_agents`, ...) are never gated; they do
     not target a project.
   - A successful `initialize_project` dispatch marks the key initialized.
4. **New setting** `enforce-project-initialization` ("Enforce project
   initialization", default on) in `MCPApplicationSettings`.
5. **Permission table bulk actions** (`JIPipeDesktopMCPPermissionsEditorUI`):
   an "Allow all" / "Ask all" / "Reset" button row. Each writes every
   non-section row through the existing `apply()` path (model copy through the
   parameter access, live permission service update included).
6. **"Auto-start" setting removed** (user decision: it is a noop - launch
   already starts the layer when `enable` is set, and users prefer MCP up at
   start): delete the parameter and drop `isAutoStart()` from
   `isMcpStartRequested()`; launch behavior is unchanged (`--mcp` or `enable`).

## Left to the builder

- Exact agent-facing message texts (redirect, init result, unsaved-project
  error) and the display names of the supported agents.
- Where the static supported-agent list lives (in `AcpAgentConventions` or the
  operations file).
- Test selection per the project test policy: the init operation's
  provision-and-refresh contract headless (fresh provision, stale managed
  block replaced, unsaved-project error, schema shape with the required
  `agent` enum); no Swing tests for the buttons or the settings sheet.
