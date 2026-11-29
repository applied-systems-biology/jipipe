# Transcript 8 round: AI panel polish

Source: the user's five observations from the first successful agent run
(transcript 8, zero failed MCP calls) plus screenshots.

## Tasks

1. Log panel keeps spinners and "running" rows after everything finished
   (fast operations): the per-row state does not reflect the finished run.
   Engine-level progress display bug - fix and pin.
2. Model selector: a checkbox menu that outgrows the screen with OpenCode's
   model count; replace with the searchable panel pattern (add-nodes tag
   filters).
3. Commands: same searchable-panel treatment.
4. Session title: the AI sessions list shows the user-message prefix while
   OpenCode names the session ("Blob count and size histograms workflow");
   adopt the agent's session title over ACP.
5. Send/stop: the send button turns into stop and messages cannot be
   enqueued; check what ACP supports and answer, implement client-side
   enqueueing if the protocol does not carry it.

## Outcome (2026-11-29)

1. Root cause: `JIPipeRunnableWorker.done()` unsubscribed its batch
   forwarding BEFORE finishing the attached store, so the guaranteed final
   batch (which carries the finish sweep's `NodeFinished` records for
   resolve-created nodes) was emitted to nobody. A fast run (shorter than
   the 100 ms coalesce interval) emits no intermediate batch, so the panel
   never learns the rows ended. Fix: finish the store first, then
   unsubscribe. Pinned by `JIPipeRunnableWorkerTest` (the final batch must
   carry the swept terminal state).
2. + 3. `showModelMenu` / `showModeMenu` / `showCommandsMenu` replaced with
   `JIPipeDesktopRichSelectionBox` instances (single-select, searchable,
   option tooltips from the agent's descriptions; the current value is
   preselected via `setSelectedValues` + `refreshDisplay`). Commands are an
   action, not a state: the pick inserts and the button returns to its
   label.
4. OpenCode never pushes its session title through
   `session_info_update` (verified in the binary: titles travel only on
   OpenCode's internal bus and `session/list`). The handle gained
   `refreshTitleFromAgent()` (paginated `session/list`, adopts the matching
   entry's title, fans out metadata); the panel calls it on turn end
   (background thread) and marks the project modified when the title
   changed. The first-prompt prefix remains the fallback until the agent
   names the session.
5. ACP has no protocol-level prompt queueing (a second `session/prompt` is
   rejected: "Rejected concurrent prompt request"); OpenCode's own TUI
   queues client-side, so JIPipe does the same. While a turn runs, the
   composer stays enabled, the send button stays visible next to stop, a
   sent message queues as a NOTICE chat entry ("Message queued - it is
   sent when the current turn finishes."), and the turn-end callback
   delivers the queue one message per ended turn. Cancel clears the queue
   (a queued message belongs to the turn the user just stopped). The input
   is disabled only when no session handle is active (opening, list card,
   closed session).

Verification: core suite 2285 tests green, launcher suite 202 tests green,
dash check clean.