# MCP calls in the AI panel transcript - design

Date: 2026-11-28
Status: approved (user, 2026-11-28)

## Intent and why

The field debugging of 2026-11-27/28 needed the broker's `/control/logs` to
see what the MCP layer actually executed: the AI panel transcript (and its
export) shows the agent's `execute` tool calls with empty payloads, so the
add_node commits, their outcomes, and the refusals were invisible where the
session is actually read back. The MCP operation calls should be part of the
transcript itself.

## Goals

- Every MCP dispatch attempt (operation id, project key, outcome, duration)
  appears as a transcript entry of the currently selected AI session of the
  targeted project window, live in the panel and in every export
  (`AcpTranscriptExport.toJson` serializes the record's transcript wholesale;
  the markdown exporters get a line).
- One line per call, collapsed by default like thoughts, so a 24-call batch
  stays quiet but is expandable.

## Non-goals

- No rewriting of past transcripts; entries start when the feature ships.
- No new storage: the session record's transcript list is the store.
- No ask-balloon or permission changes (the ask flow already surfaces there).

## Approaches considered

1. **UI-only chat entry (panel only).** Cheapest, but the entries never reach
   the export, which is exactly where the debugging needs them. Rejected.
2. **Engine-side transcript entries (chosen).** The session manager already
   appends system-side entries to the record's transcript (the "Agent
   connection ended" notice) and fans them out to the panel; the export
   serializes the whole list. Riding this funnel gives panel + export for
   free and keeps one transcript as the single source of truth.
3. **Broker-side mirror file.** A parallel log outside the session; another
   artifact to correlate, the problem the request wants to end. Rejected.

## The design

- `AcpTranscriptEntryType.MCP_CALL`: one engine entry per dispatch attempt;
  `toolName` carries the operation id, the text is the one-line outcome
  (`add_node -> ok (120 ms)`, `add_node -> refused: ...`).
- `AcpSessionManager.appendSystemEntry(record, entry)`: public door onto the
  existing private append-and-fan-out funnel (same single-sink guarantee).
- `JIPipeDesktopMCPIntegration` fires a new payload event
  (`CALL_EVENTS`, `MCPCallEvent(operationId, projectKey, outcome, durationMs,
  timestamp)`) from `onCall`, next to the existing payload-less
  `STATUS_EVENTS` (whose "no payload" contract stays untouched).
- `JIPipeDesktopAIAssistantPanel` subscribes weakly, matches the event's
  project key against its own window's session id, and appends the entry to
  the currently selected session record via the new manager door. Skipped
  silently when no session is selected.
- `JIPipeDesktopAcpEntryType` maps the new engine type to a new compact
  display type `MCP` ("MCP call", collapsed by default, not mergeable);
  the markdown exporters render the one-liner.

## Accepted trade-offs

- Calls made while no AI session is selected stay in the MCP operation log
  and the broker log only (the panel cannot know which record they belong to).

## Left to the builder

- Exact row rendering reuses the existing compact row machinery
  (`ChatRowRenderers`); the entry carries a tool name, so the tool-call row
  is the closest model.
- The markdown export line for `MCP_CALL` follows the existing notice line's
  shape.
