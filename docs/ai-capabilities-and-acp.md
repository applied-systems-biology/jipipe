# AI capabilities and ACP client

Technical reference for the two systems behind JIPipe's AI features: the
domain-agnostic **capability system** that gates AI features and drives the AI
settings store, and the **ACP client** that lets users connect external AI
coding agents, chat with them in a project-bound panel, and have the agent
drive JIPipe through MCP.

Cross-references (same tree):

- Design spec: `docs/superpowers/specs/2026-11-21-1376-acp-capabilities-design.md`
- Capability system plan: `docs/superpowers/plans/2026-11-21-capability-system.md`
- ACP client and AI panel plan: `docs/superpowers/plans/2026-11-21-acp-client-panel.md`
- Work-item index: `docs/superpowers/plans/2026-11-21-wi1376-index.md`
- Investigation: `docs/investigations/1376-acp/investigation.md`

Work item: https://asb-git.hki-jena.de/RGerst/jipipe/-/work_items/1376

---

## 1. The capability system

### 1.1 What it is

A domain-agnostic registry of **capabilities** (named, string-literal, stable
features such as "an embedding model" or "an ACP agent") and the **providers**
that can satisfy them. The registry answers, on demand and without a restart,
whether a capability is available, what it is blocked on, and how to set it up.
It is domain-agnostic by design so the Python/R overhaul and a possible
ImageJ-plugin domain reuse the same machinery.

Core package: `org.hkijena.jipipe.api.capabilities`.

### 1.2 Stable string-literal IDs

Capability IDs, provider kinds, and domain IDs are **registration IDs** and are
persisted (they appear in saved projects, the settings store, and the MCP
`get_capability_status` / `list_capabilities` / `install_capability`
operations). They must be stable string literals, never code-derived values
(the same rule as node/data-type IDs). A rename would silently break saved
state.

### 1.3 Domains

A capability belongs to a domain (a category in the settings tree). The
shipped domains:

| id    | display name | purpose                                        |
|-------|--------------|------------------------------------------------|
| `ai`  | AI           | AI capabilities and helper services            |
| `acp` | Agents       | External AI agents connected through ACP       |

Registered in `StandardSettingsPlugin`.

### 1.4 Capabilities as shipped

Registered in `StandardSettingsPlugin` (the definitions live there; only the
providers that satisfy them are registered by plugins):

| id             | domain | name       | description                                            | requires     |
|----------------|--------|------------|--------------------------------------------------------|--------------|
| `ai:embedding` | `ai`   | Embedding  | Embedding model for semantic search                    | (none)       |
| `ai:mcp`       | `ai`   | MCP        | MCP service exposing JIPipe operations to agents       | `ai:embedding` |
| `ai:acp-client`| `ai`   | ACP client | JIPipe acting as an ACP client for external agents     | `ai:mcp`     |
| `acp:agent`    | `acp`  | Agent      | An external AI agent connected through ACP             | (none)       |

The `requires` list is the dependency edge: a capability is only meaningful
when its requirements are themselves satisfied. `ai:mcp` needs the embedding
model (MCP knowledge search uses it), and `ai:acp-client` needs MCP (the agent
uses JIPipe's operations through it). This is the fix for the old problem of
hidden AI dependencies failing only at runtime.

### 1.5 Providers and probes

A **provider** is one concrete way to obtain a capability. It is built with
`JIPipeCapabilityProvider.builder(probe).kind(kind).provides(id).installHint(hint)
.build()` and registered by a plugin through `registerCapabilityProvider`.

- **kind** - `JIPipeProviderKind` (`SERVICE`, `EXECUTABLE`, ...). It names the
  nature of the backing source and contributes the provider id prefix.
- **probes** - a `Supplier<JIPipeCapabilityStatus.State>`. The probe is
  consulted on **every** status query (potentially on the EDT), so it must be
  cheap, fresh, and never touch the network.

The shipped providers:

| capability     | kind        | probe                                                                  |
|----------------|-------------|------------------------------------------------------------------------|
| `ai:embedding` | (artifact)  | the embedding model's artifact is present                              |
| `ai:mcp`       | `SERVICE`   | the MCP application setting `enable` is on                             |
| `ai:acp-client`| `SERVICE`   | the AI feature setting `enable-ai` is on                               |
| `acp:agent`    | `EXECUTABLE`| at least one launchable agent (catalog-installed binary, or an npx/uvx package whose CLI is on the PATH) |

The `acp:agent` probe is deliberately **cache-only and offline**: it reads the
agent catalog's cache file (`<userDir>/ai/acp-registry.json`) and checks
disk/PATH, never the network, so it stays cheap on every status query. The
agent picker's background refresh is what fills the cache.

### 1.6 States, requirement plans, install prompts

`JIPipeCapabilityStatus` resolves a capability's state from the live probes of
its providers and its `requires` chain:

- `AVAILABLE` - at least one provider is present.
- `NEEDS_SETUP` - a provider is present but needs the user's setup step.
- `BLOCKED` - a requirement deeper in the `requires` chain is missing; the
  status carries `blockedBy`, the deepest missing requirements.
- `MISSING` - no provider at all (no artifact, no executable).
- `UNAVAILABLE` - present in the registry but no provider can satisfy it now.

`JIPipeCapabilityRequirementPlan` walks the `requires` chain and produces an
ordered plan of what to install to unblock a capability; `JIPipeInstallHint`
describes the setup an individual provider needs. The AI settings store page
(`desktop/app/settings/ai`) renders one card per capability from a live query,
and the MCP operations `get_capability_status`, `list_capabilities`, and
`install_capability` expose the same answers to a connected agent.

---

## 2. The ACP client

Core package: `org.hkijena.jipipe.api.acp`. The client is engine-level (no
Swing); the UI layer is `desktop/app/ai/assistant` and `desktop/app/chat`.

### 2.1 Launch configs

`AcpLaunchConfig` is the persisted, engine-side description of how to start an
agent: an `id`, a `command`, `args`, and `env`. Catalog agents get their launch
config resolved by `AcpAgentInstaller.launchConfigFor`: a binary agent's command
is the installed binary path, an `npx`/`uvx` agent's command is the CLI (with
the package name as the first arg). The launch config id for a catalog agent is
`acp:agent:<registry-id>` (`AcpAgentInstaller.LAUNCH_CONFIG_ID_PREFIX`).

### 2.2 Connection manager lifecycle

`AcpConnectionManager` owns exactly one shared `AcpConnection` per launch
config, lazily started on first use and reused by every session on that agent.
Connection lifecycle is `NEW -> STARTING -> READY -> CLOSED`, with `FAILED`
reachable from `STARTING` (a failed start) or `READY` (the agent process
ended). A failed startup is cached as `FAILED` (no retry storm) until
`remove` / `shutdownAll`; a dead connection is evicted and reported to
`onConnectionDied` listeners. Callers must start connections from a background
thread, never the EDT.

### 2.3 File-system sandbox

The client advertises the ACP `fs.readTextFile` / `fs.writeTextFile`
capability and enforces it: each session is registered with an
`AcpFileSystemSandbox` rooted at the session's working directory plus its
additional directories. A request for a path the sandbox rejects is answered
with JSON-RPC `-32602` (invalid params); a request for an unknown session is
also refused. The agent's file access is therefore bounded to what the session
was rooted at.

### 2.4 Session records

`AcpSessionRecord` is JIPipe's persistence-facing model of one AI session:
which agent launched it (`launchConfigId`), where it worked (`cwd`), and the
normalized transcript (`AcpTranscriptEntry`). The record's `id` is JIPipe's own
stable identifier; `agentSideSessionId` and `cwd` are machine-specific hints
used by the restore ladder (allowed to be stale on a reopened project). Records
live in the project model (`project.getAiSessions()`) and are persisted as the
JIPX `ai-sessions` part (section 4).

### 2.5 The restore ladder

`AcpSessionManager.open(record)` restores a session with one of three rungs,
recorded as an `AcpRestoreResult` (shown as a badge in the panel):

- **fresh** (`MODE_FRESH`) - the transcript is empty, so a brand-new agent
  session is started (`session/new`); no primer, no native attempt.
- **native** (`MODE_NATIVE`) - the record carries an agent-side session id, the
  working directory still exists, and the agent advertises `loadSession`: the
  client calls `session/load`. This is the "the agent still knows the session"
  test; any failure falls back to reinject.
- **reinject** (`MODE_REINJECT`) - the transcript is written to a file under
  the session root (`AcpTranscriptRestore.writeTranscript`) and primed into the
  first prompt of a fresh `session/new` session. The primer picks the inline
  resource or the file-instruction shape from the agent's embedded-context
  capability. This is the reinject contract: the history is replayed into a new
  session because the agent no longer knows it (or never did).

### 2.6 Permission presenter and the JIPipe permission bridge

The agent asks permission per tool call (`session/request_permission`). The
SDK handler is synchronous, but presentation is inherently async (it shows on
the EDT and reports later). `AcpPermissionBridge` closes the gap with a
per-request latch, bounded at 300 s, and fail-closed: a presenter that throws,
a timeout, or no answer all resolve to `PermissionCancelled`.

`JIPipeDesktopAcpPermissionPresenter` presents the tool call and the options on
the EDT. When the user picks an option whose `grantKind` is non-null
(`allow_always` -> "allow", `reject_always` -> "deny"; both `*_once` kinds and
null are no write-back) AND the tool call's name matches a registered
`AutomationOperation` id, the choice is mirrored into
`AutomationPermissionService` for the project key (the project window's session
id, the same key the MCP integration uses): "allow" -> `grantAlways(operationId,
projectKey)`, "deny" -> `setUserState(operationId, Deny)`. The agent-facing
answer is always the plain `PermissionSelected(optionId)`; the write-back is
JIPipe-side bookkeeping only and never changes the wire answer.

When a session closes (user close/cancel, a replaced handle, or the connection
died), `AcpConnectionManager.cancelAsks(sessionId)` answers every pending ask of
that session with `PermissionCancelled` - the protocol requirement that a
cancelled turn's pending permission requests are answered cancelled, so the
blocked bridge handler does not wait out its full bound.

---

## 3. The AI panel and agent catalog

### 3.1 Agent catalog

The catalog is the ACP agent registry document
(`AcpAgentCatalog.REGISTRY_URI`), cached at `<userDir>/ai/acp-registry.json`.
The AI store's agent list and the picker read the cache on the EDT (a file
read); the network fetch runs on a background job and refreshes the cache. Each
catalog entry carries a `distribution` map keyed by kind (`binary`, `npx`,
`uvx`); `distributionKind()` prefers `binary`, then `npx`, then `uvx`.

### 3.2 Installer verification

Binary agents install under `<userDir>/ai/acp-agents/<id>/<version>/` and the
download is verified before extraction: `verifySha256` is fail-closed (a blank
digest is a mismatch, and an unverified binary is refused). Supported archive
formats are `.zip`, `.tar.gz`, `.tgz`; the `cmd` binary must be a bare file name
inside the archive (a path or an absolute path is refused). Package agents
(`npx`/`uvx`) require the CLI on the PATH (`AcpAgentInstaller.cliAvailable`).

### 3.3 Chat UI streaming

`desktop/app/chat` hosts the chat UI. The log model
(`JIPipeDesktopAcpChatLog`) implements the **streaming merge**: when an incoming
engine entry's message id equals the last entry's message id and the display
type is mergeable, its text appends to the last entry instead of adding a new
row - so consecutive agent chunks that share a message id read as one growing
message. Rendering hops to the EDT; a reloaded session replays its transcript
through the same merge so it shows the same merged rows the live stream did.

---

## 4. Persistence: JIPX format version 2

The `.jipx` container format bumped to `format-version: 2`
(`JIPipeXManifest.FORMAT_VERSION`) to carry one new part: `ai-sessions`.

### 4.1 The `ai-sessions` part

`JIPipeAISessionsPart` (part key `ai-sessions`) serializes the project's
`AcpSessionRecord` list as a JSON array document. Key semantics:

- **Written only when there are sessions.** A project with no AI sessions
  emits no `ai-sessions` part, so it keeps the v1 part set byte-for-byte.
- **Write order.** It is a container-level part (not a slice of the monolith,
  which has no `ai-sessions` field), emitted in `JIPipeProjectParts.PART_KEYS`
  order: directly after `compartments` and directly before
  `jipipe:doc:parameters`.
- **Absent vs corrupt.** On read, a missing `ai-sessions` part (v1 containers,
  or a project without sessions) is tolerated as an empty list. A part that is
  present but malformed is treated as corruption and reported with a
  user-facing context (the container may be corrupt or written by an
  incompatible tool).
- **JIPX-only.** The `.jip` legacy monolith has no `ai-sessions` field, so a
  project saved as `.jip` drops its AI sessions. Sessions persist only in the
  JIPX container format.
- **Own mapper.** The part serializes its own type graph through a plain
  `ObjectMapper` (not the global `JsonUtils` monolith mapper), because the
  global mapper disables property auto-detection and would serialize the
  annotation-free `AcpTranscriptEntry` record to an empty object.

### 4.2 Example excerpt

The part document is a JSON array of session records. With one session holding
one transcript entry (a user message), the part reads like this (example;
fields shown in the
serialized order, including the nulls a plain mapper emits):

```json
[
  {
    "id" : "f47ac10b-58cc-4372-a567-0e02b2c3d479",
    "title" : "OpenCode v2",
    "launchConfigId" : "acp:agent:opencode-v2",
    "agentSideSessionId" : "ses_04cf9f4a26c4",
    "cwd" : "/home/user/projects/my-analysis",
    "additionalDirectories" : [ ],
    "modeId" : null,
    "createdAtEpochMs" : 1763900000000,
    "updatedAtEpochMs" : 1763900120000,
    "transcript" : [ {
      "id" : "a1b2c3d4-e5f6-4890-abcd-ef1234567890",
      "messageId" : "msg-1",
      "type" : "USER_MESSAGE",
      "text" : "Count the cells in this image",
      "toolCallId" : null,
      "toolCallStatus" : null,
      "toolName" : null,
      "locations" : [ ],
      "usageUsed" : null,
      "usageSize" : null,
      "costAmount" : null,
      "costCurrency" : null
    } ]
  }
]
```

The transcript entry `type` is one of the `AcpTranscriptEntryType` constants:
`USER_MESSAGE`, `AGENT_MESSAGE`, `TOOL_CALL`, `TOOL_CALL_UPDATE`, `NOTICE`.

---

## 5. The MCP stdio proxy fallback

Most ACP agents attach MCP servers over streamable HTTP. Some can only attach
MCP servers as **stdio** child processes. For those, JIPipe ships a small
stdio-to-HTTP bridge: `org.hkijena.jipipe.servers.mcp.MCPStdioProxyMain`. It
reads newline-delimited JSON-RPC from the agent's stdin, POSTs each line to the
local streamable-HTTP endpoint (`http://127.0.0.1:<port>/mcp`), and writes the
reply back to stdout (unwrapping an SSE response to its `data:` payloads, and
echoing the `Mcp-Session-Id` learned from the initialize response). stdout is
exclusively protocol lines; every diagnostic goes to stderr.

When to use it: an agent that cannot attach the HTTP endpoint directly. The AI
store's MCP card offers two copy actions built from the current MCP settings
(the port, and the bearer token only when `require-token` is on - read from the
shared token file, never invented):

- **Copy instructions for agent** - the streamable-HTTP prompt (preferred).
- **Copy stdio fallback instructions** - the proxy launch command as a JSON
  `{"command": ..., "args": [...]}` object (the huge classpath is a config
  array element, sidestepping shell quoting), plus `--token-file <path>` when a
  token file exists.

Token preference: the proxy's `--token-file <path>` (the trimmed file content
is the bearer token, read at startup) wins over an inline `--token <value>`;
the stdio prompt passes the token by file so the raw secret never appears in
the configuration.
