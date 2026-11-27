# ACP project-wide session and AI status redesign - design

Date: 2026-11-27
Status: approved direction, pending builder check
Branch: `1376-acp-client-and-ai-panel`

## Intent and why

Two owner reports from the eyeball round of the AI capability work:

1. "The agent is to be shared in the whole project. I.e. User starts the session in
   'Compartments' tab. Switches to 'Analysis' workflow tab. There the agent is still the
   same." Today the session IS shared at the runtime level, but the view is not: each
   editor tab instantiates its own AI assistant panel, and the panel-local
   "which session am I showing" state starts empty, so a tab switch lands on the session
   list card instead of the ongoing conversation.
2. "By default, it should show the AI dock in the other docks if it's active. This
   behavior can be toggled in the settings." The reveal must be on by default and
   toggleable.
3. "The AI monitor in the status bar definitively should give status regarding ACP and
   what it's doing." The status item's text overlay currently shows the LLM phase line
   and the MCP line; ACP sessions are invisible there. The owner then reshaped the
   overlay: keep TWO lines - line 1 is the latest status (whatever is most recent across
   features), line 2 becomes a badge list of which features are available/active
   (MCP / ACP / LLM). No third line.

## Verified current state

- One `JIPipeDesktopProjectWorkbench` per project window owns ONE shared
  `AcpAgentRuntime` (`getAcpAgentRuntime()`, lazy, EDT): shared `AcpConnectionManager`
  + `AcpSessionManager`. Session records live in `project.getAiSessions()` (persisted).
  The agent process, the handles, and the transcripts are already project-wide.
- Each editor view instantiates its own `JIPipeDesktopAIAssistantPanel`:
  - `JIPipeDesktopPipelineGraphEditorUI` (one per pipeline editor tab), field
    `aiAssistantPanel`, created in `initialize()` when AI is enabled, disposed in
    `dispose()`.
  - `JIPipeDesktopCompartmentsGraphEditorUI` (the "Compartments" singleton tab), same
    pattern.
  - `JIPipeDesktopProjectOverviewUI` (the "Project Overview" singleton tab), same
    pattern, dock registered with the same `DOCK_AI_ASSISTANT` id.
- The panel's `activeRecord` (volatile) + `activeHandle` (AtomicReference) are
  panel-local. `initialize()` always ends on the session-list card. Nothing ties a
  fresh panel to the session another panel opened.
- `AcpSessionManager.open(record)` is idempotent per record id in effect: it replaces
  the map entry and CLOSES the replaced handle ("Reopening a record whose previous
  handle is still open replaces it"). So a naive "re-open on tab switch" would
  interrupt the live session. There is no public accessor for an existing handle
  (`openSessions()` returns id+title snapshots only; `sessions` is private).
- Transcript fan-out: the workbench registers ONE `onUpdate` sink on the shared session
  manager and fans entries out to registered panel sinks; each panel's
  `update(AcpTranscriptEntry)` renders only entries of its own `activeRecord` (tail
  identity check). A panel that adopts a record automatically renders its ongoing
  transcript.
- Permission asks: `JIPipeDesktopAcpPermissionPresenter` (one per workbench, created
  with the runtime) holds a SINGLE volatile `AskSink`; `tryPresent` renders inline only
  when the asked session is the sink panel's `activeRecord`, else the floating dialog
  is the fallback. Panels register via `openSession` -> `registerPermissionSink()` and
  the constructor (when the presenter already exists); `dispose()` nulls the sink
  unconditionally. With per-tab panels the sink is "whoever opened a session last", so
  an ask can render into a background tab's panel.
- The AI status item (`JIPipeDesktopAIManager`, one per project workbench) embeds
  `JIPipeDesktopAIStatusGraph` (compact variant); the AI monitor's overview page embeds
  the large variant of the same component. The overlay draws two measured text lines:
  line 1 the current tracker phase (`LLMActivityTracker`), line 2 the MCP indicator
  ("MCP off/starting/paused/ready" or "MCP: <operation id>"). The MCP line is driven by
  a weak subscription to `JIPipeDesktopMCPIntegration.STATUS_EVENTS` plus a 1000 ms
  repaint timer.
- Tracker writers today: ONLY `JIPipeDesktopMCPIntegration` (`ToolCall` around MCP
  dispatches) and `JIPipeAIServiceComponent` (`Embedding`). No code writes
  `Thinking`/`Response` - the tracker's LLM phases are currently unwired.
- `AcpSession.sendPrompt` is the blocking turn call (run on the runtime's dedicated ACP
  executor by the panel). The manager does not track "a turn is in flight" or "what the
  agent is doing" - that knowledge is panel-local (`promptInFlight`) and transient.
- Dock reveal API: `JIPipeDesktopDockPanel.activatePanel(String id, boolean)` exists
  (used by the overview's context-help dock); each editor owns its dock panel instance.

## Requirements (owner)

1. One current session per project: starting or opening a session in any tab makes it
   THE session; every AI panel adopts it (on creation and when its tab comes to the
   front). Switching tabs shows the same conversation, agent, and in-flight work.
2. When a tab with the AI dock comes to the front while a session is current, the AI
   dock reveals there by default. A settings toggle (default on) disables the reveal.
3. The status bar AI item (and the monitor's overview page) shows what ACP is doing:
   line 1 = the latest status across features, line 2 = a badge list of available/active
   features (MCP / ACP / LLM). Two lines, no third line.

## Goals, non-goals, anti-goals

Goals:

- The current session is workbench state; panels are views that adopt it.
- No re-open/interruption of a live session when another panel adopts it.
- Permission asks surface where the user is looking (front tab's panel inline, else the
  floating dialog).
- The dock reveal is a setting, default on, rendered on the AI store page.
- The status overlay's two lines carry ACP; the badge list replaces the MCP text line.

Non-goals:

- Per-tab independent sessions (the owner rejected this explicitly).
- Feeding ACP activity into the `LLMActivityTracker` timeline bars (single global
  "current phase" shared with MCP/embedding would make features erase each other's
  in-progress bar; the line 1 status carries ACP instead).
- Session sharing across different project windows (the runtime is per workbench; a
  second window keeps its own sessions).
- Changes to the transcript format, the restore ladder, or the agent protocol.

Anti-goals (failure even if it technically works):

- A tab switch that closes or re-creates the live agent session (interrupted turns).
- A permission ask rendered into a panel the user cannot see with no dialog fallback.
- A status bar that shows "MCP ready" but nothing about a running ACP agent.

## Design decisions

### D1. The workbench owns the "current session" pointer

`JIPipeDesktopProjectWorkbench` gains:

- `private volatile String currentAcpSessionId` - the id of the project's current
  session record, or null.
- `getCurrentAcpSessionRecord()` - resolves the id against
  `getProject().getAiSessions()`; null when unset or the record no longer exists (a
  deleted session clears the pointer lazily at resolution).
- `setCurrentAcpSession(AcpSessionRecord)` - stores the id; called by the panel's
  `openSession` (every session-opening path funnels there: new session, hand-over,
  session-list click, workbench entry).
- Teardown: cleared in the workbench dispose next to the ACP runtime shutdown.

PULL, not push: panels read the pointer at their adoption moments (D2). No change
listener machinery, no listener lifecycle on repeatedly created/disposed panels.
"Back to session list" stays panel-local (a view action; it does not move or clear the
pointer). Known limitation (accepted): a DETACHED tab (float window) does not re-adopt
on the other tabs' switches - adoption is activation-driven; the detached panel keeps
its own view until the user acts in it.

### D2. Panels adopt the current session (creation + front-tab activation)

- `JIPipeDesktopAIAssistantPanel.adoptCurrentSession()`: resolve the workbench pointer;
  null or already-shown record -> no-op; else `openSession(record)`.
- On creation: `initialize()` ends with `adoptCurrentSession()` - a panel created after
  a session exists (lazy singleton tab, first pipeline tab open) shows the conversation,
  not the list.
- On tab activation: the workbench subscribes to its `documentTabPane.getTabbedPane()`
  change events (EDT) and calls `onFrontTabActivated()` on the selected tab's AI panel
  (or detaches the ask sink when the tab has none, D3). `onFrontTabActivated()` =
  `adoptCurrentSession()` + `registerPermissionSink()` + dock reveal per D4.
- The three hosting UIs expose their panel: `getAiAssistantPanel()` on
  `JIPipeDesktopPipelineGraphEditorUI`, `JIPipeDesktopCompartmentsGraphEditorUI`,
  `JIPipeDesktopProjectOverviewUI` (the fields already exist).
- No re-open of a live session: `AcpSessionManager` gains
  `public AcpSession peekSession(String recordId)` (map lookup, null when absent).
  In `openSession`, after the card/entry setup and BEFORE the busy/open path: when
  `peekSession` returns a handle, adopt it - `activeHandle.set(handle)`,
  `chatUI.setSessionControls(handle)`, `updateActiveTitle(record,
  handle.getRestoreResult())`, `authRetryUsed = false`,
  `openGeneration.incrementAndGet()` (drop any in-flight open job's UI effects) - and
  skip `startOpenJob` entirely (no busy window, no restore ladder, no close of the
  other panel's handle). When null, the normal open path runs once.
- Known edge (accepted, ledgered): adopting while ANOTHER panel's open job for the same
  record is still in flight - the adopter takes the pre-replacement handle and the
  finishing open replaces it (the manager's documented replace-and-close). The window
  is the restore ladder's duration; the transcript stays correct; the next prompt
  re-opens via the normal path if the handle went stale.

### D3. Permission asks follow the front panel

- The presenter keeps its single `AskSink`. The FRONT tab's AI panel is the sink:
  `onFrontTabActivated()` registers it. When the newly selected tab has NO AI panel,
  the workbench's tab listener calls `presenter.setAskSink(null)` so asks fall back to
  the floating dialog instead of rendering into a hidden panel.
- `JIPipeDesktopAcpPermissionPresenter` gains `getAskSink()`; the panel's `dispose()`
  nulls the sink ONLY when it is still the current sink (`getAskSink() == this`), so a
  closed tab cannot detach a newer panel's registration.
- `tryPresent`'s session-match and the dialog fallback are unchanged.

### D4. Dock reveal on front-tab activation, default on, toggleable

- New parameter on `AIApplicationSettings`: id `"show-ai-dock-for-active-session"`
  (stable string literal), default TRUE, javadoc: whether bringing a tab to the front
  reveals its AI dock when a session is active project-wide.
- Rendered as a checkbox on the AI store settings page (`JIPipeDesktopAISettingsStorePage`),
  next to the enable-AI toggle (the page is a custom form; the builder binds the
  checkbox to the setting in the page's existing style).
- Reveal behavior in `onFrontTabActivated()`: only when the current-session pointer
  resolves to a record (an empty dock must not pop open on every tab switch) and the
  setting is on: reveal the AI dock in that tab via the hosting dock panel's activate
  API (`activatePanel(DOCK_AI_ASSISTANT, true)` - the builder verifies the exact call
  against the dock API). Never proactively in background tabs.

### D5. ACP activity snapshot (what is the agent doing)

State source: the `AcpSessionManager` (the single owner that sees every turn and every
transcript entry).

- `AcpSession` gains a volatile `turnInFlight` flag set around the blocking
  `sendPrompt` (try/finally).
- The manager tracks per record: an `opening` marker while `open(record)` runs
  (try/finally), and the latest activity (entry kind, tool-call name when the entry is
  a tool call, timestamp) recorded where entries are appended/fanned out.
- Snapshot shape (new small record, api side): per open record - recordId, agent
  display name, state in {OPENING, WORKING, WORKING_TOOL(toolName), IDLE}, last activity
  timestamp; plus the most recent entry kind for line-1 wording.
- Pending permission asks: the presenter (desktop) knows its `pendingBySession` map.
  The WORKBENCH composes the full snapshot:
  `getAcpActivitySnapshot()` = manager per-record states, upgraded to
  AWAITING_PERMISSION for records with pending asks. Null-safe and empty when the
  runtime was never created (AI off / no panel used yet).
- Threading: the manager's per-record state is volatile/concurrent (writes on SDK
  delivery + executor threads, reads on the EDT repaint tick). The snapshot is built
  fresh per read; no listener needed (the graph already repaints on a 1000 ms timer).

### D6. Status overlay redesign: latest-status line + feature badge list

`JIPipeDesktopAIStatusGraph` (both variants) keeps the two timeline rows and redraws
the two text lines:

- Line 1 - LATEST STATUS: the most recent thing across features, in-progress preferred.
  Candidates: the tracker's current phase (MCP dispatch / embedding, existing formats:
  "MCP: <operation id> 3.4s", "Embedding...") and the ACP snapshot's most recent
  non-idle entry ("ACP <agent>: working", "ACP <agent>: working: <tool>",
  "ACP <agent>: awaiting your answer"; idle entries show as
  "ACP <agent>: idle <age>"). Priority: an in-progress candidate beats a finished one;
  among in-progress ones the latest start wins; when nothing is in progress the latest
  finished activity with its age; "AI idle" when neither has anything.
- Line 2 - BADGE LIST: measured chips in fixed order LLM, MCP, ACP, each rendered only
  when its feature is available or active:
  - LLM: the AI service's LLM availability (the builder pins the exact readiness
    predicate against the service component's API; if no distinct user-facing LLM
    readiness exists, the badge reflects the AI feature toggle).
  - MCP: the layer state from the existing STATUS_EVENTS source - starting / ready /
    paused render the badge (active highlight when a dispatch runs); "off" renders
    nothing (the monitor's MCP page remains the detailed surface).
  - ACP: the `ai:acp-client` capability status (registry lookup, in-memory) - badge
    when the capability is available; active highlight while a session is open or a
    turn/ask is in flight.
- Both lines stay measured (font metrics, ellipsize to width) - no third line, no
  fixed pixel sizes. The compact and large variants share the logic.
- The tracker timeline bars and the legend are unchanged. ACP does NOT feed the tracker
  (single global current-phase collision, see non-goals).

## Approaches considered

- Shared-session via push notifications to all panels: rejected - listener lifecycle on
  repeatedly created/disposed panels for no user-visible gain over pull-on-activation.
- Always re-open on adoption (no `peekSession`): rejected - the manager's open closes
  the replaced handle, interrupting in-flight turns on every tab switch.
- One panel instance physically re-parented across tabs' docks: rejected - fights the
  per-editor dock ownership, much larger surface for the same UX.
- ACP phases into the `LLMActivityTracker`: rejected - single global current phase
  shared with MCP/embedding; features would erase each other's in-progress bar. The
  line-1 status carries ACP instead; timeline bars stay as they are.
- Three overlay lines (original proposal): superseded by the owner's two-line reshape
  (latest status + badge list).

## Constraints (house rules)

- Registered ids are stable string literals (`"show-ai-dock-for-active-session"`,
  `"ai:acp-client"`, `"ai:embedding"`, ...).
- No em/en dashes in code, javadoc, comments, or user-facing strings.
- Tests are headless JUnit 5; no Swing interaction tests; the owner verifies UI by eye.
- Text-bearing UI derives sizes from measurement; the badge chips and the two overlay
  lines follow the existing measured-line pattern.
- TDD where a headless test is possible; commit prefix `feat(#1376):` / `fix(#1376):`.
- Phantom `NoSuchMethodError` gotcha: delete the affected `jipipe-core/target`
  subpackage and rerun when stale classes shadow a change.

## Testing plan (headless only)

1. `AcpSessionManager` activity state (D5): extend the existing in-memory ACP tests
   (the manager's test hooks are package-private for exactly this): open a session via
   the in-memory transport, assert the snapshot transitions opening -> working during a
   prompt turn -> idle after; a tool-call entry records the tool name; `peekSession`
   returns the handle while open and null after close. These are real behavior
   contracts (turn lifecycle, state machine), not restatements.
2. Snapshot composition (D5): the workbench-level upgrade to AWAITING_PERMISSION is
   desktop wiring over the presenter's map - if it can be lifted into a headless-testable
   pure function (states + pending-ask ids in, states out), pin it; otherwise eyeball.
3. Everything else (adoption, reveal, badges, line priority rendering) is Swing flow:
   owner eyeball round, per policy. No tests that restate getters.

## Deferred minors (ledger, none blocking)

- Detached (floated) tabs do not re-adopt on other tabs' switches (D1 limitation).
- The adopt-during-in-flight-open window (D2 edge): the adopter may briefly hold a
  handle that the finishing open replaces; recovery is one re-open.
- Badge visuals (exact chip styling, active-highlight treatment) - owner eyeball round.
- Line-1 tie-breaks between a tracker phase and an ACP entry starting in the same
  millisecond - deterministic order (tracker first) is fine; polish only.
- The `Thinking`/`Response` tracker phases remain unwired (pre-existing; out of scope).

## Files touched (projection)

- `jipipe-core/src/main/java/org/hkijena/jipipe/api/acp/AcpSessionManager.java`
  (D2 peekSession; D5 opening marker, per-record activity, snapshot records)
- `jipipe-core/src/main/java/org/hkijena/jipipe/api/acp/AcpSession.java`
  (D5 turn flag)
- `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/JIPipeDesktopProjectWorkbench.java`
  (D1 pointer + resolution; D2 tab-pane activation listener; D3 sink detach for
  non-AI tabs; D5 snapshot composer; dispose clears)
- `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/ai/assistant/JIPipeDesktopAIAssistantPanel.java`
  (D1 pointer publish in openSession; D2 adoptCurrentSession, peek/adopt branch,
  onFrontTabActivated; D3 sink register; D4 reveal call)
- `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/grapheditor/flavors/pipeline/JIPipeDesktopPipelineGraphEditorUI.java`,
  `.../flavors/compartments/JIPipeDesktopCompartmentsGraphEditorUI.java`,
  `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/settings/JIPipeDesktopProjectOverviewUI.java`
  (D2 `getAiAssistantPanel()` accessors)
- `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/ai/assistant/JIPipeDesktopAcpPermissionPresenter.java`
  (D3 getAskSink)
- `jipipe-core/src/main/java/org/hkijena/jipipe/plugins/ai/AIApplicationSettings.java`
  (D4 reveal setting)
- `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/settings/ai/JIPipeDesktopAISettingsStorePage.java`
  (D4 checkbox)
- `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/commons/components/ai/statusbar/JIPipeDesktopAIStatusGraph.java`
  (D6 overlay redesign + snapshot supplier)
- `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/commons/components/ai/statusbar/JIPipeDesktopAIManager.java`,
  `.../ai/monitor/JIPipeDesktopAIMonitorOverviewPage.java`
  (D6 pass the workbench snapshot supplier)
- Tests: the AcpSessionManager in-memory test class (D5 additions)

## Left to the builder

- The exact per-feature badge predicates (D6): the LLM readiness source on the service
  component; whether ACP availability reads the capability registry or the runtime;
  the MCP state-to-badge mapping from STATUS_EVENTS.
- The dock reveal call (D4): the hosting dock panel's activate API and how the panel
  reaches its dock (`activatePanel` signature verify).
- The snapshot's exact record types and where they live (api vs desktop) so the
  composer stays testable.
- The store page checkbox placement and binding style (match the page's existing
  custom-form pattern).
- Line-1 wording details (ages, ellipsization) within the measured-line pattern.
