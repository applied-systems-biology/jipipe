# Chat transcript redesign: entry-type renderers on a log architecture

Date: 2026-11-26
Status: design, pending approval
Branch: 1376-acp-client-and-ai-panel (joins MR !220)
Related: fixes the thought-expansion blank band, the disorganized tool-call
output, and adopts the OpenChamber row grammar the user showed.

## Intent and why

The chat transcript renders each entry with hand-assembled Swing code inside
one big UI class (`JIPipeDesktopAcpChatLogUI`, 1034 lines): tool calls appear
twice (a header line plus a duplicated body block), status is its own row,
empty "Agent" headers orphan single-line content, and the thought expander
leaves a blank band (a measure-with-MAX hack leaking a stale preferred size
into the scroll layout). The chat log is conceptually a log: an append-only
entry stream with coalesced batches - and the entry model already declares
per-type rendering metadata (`JIPipeDesktopAcpChatLogEntryContentType.Markdown`
for USER/AGENT, a collapsible strategy per type) that the UI ignores. The log
system's architecture (append-only store, coalesced batch events, windowed
rendering) is the shape to build on; per-entry-type CONTENT RENDERERS
(markdown, tool one-liners) are the chat adaptation.

## Goals

- One rendering path per entry type. The log UI becomes a dumb host:
  virtualization, coalesced batch application, scroll management, renderer
  lookup. No per-type Swing logic in the host.
- USER and AGENT messages render as markdown (flexmark to themed HTML, the
  `JIPipeDesktopMarkdownReader` pipeline), matching the model's declared
  content type.
- Tool calls are strict one-liners, OpenChamber-style: icon, tool name, key
  argument, status and duration inline on one row. A TOOL_CALL_UPDATE updates
  the matching line in place (by tool call id): the status flips to a check
  with the elapsed time. No group rows, no duplicated body, no separate
  status rows, no empty "Agent" header rows around tool rows.
- Thinking rows: a collapsed one-liner (icon, "Thought (2 s)"); expanding
  shows the accumulated text with correct measurement - no blank band, no
  measure-with-MAX. Expanded state survives window re-renders.
- The thought-expansion blank-band bug dies with the renderer contract:
  collapsed height is one line (constant); expanded height is measured with a
  width-aware text layout, never `setSize(width, MAX)`.
- Streaming merges stay: a streamed chunk updates the last row in place via
  the renderer's update contract.

## Non-goals

- No transcript-format change: the engine's entry types and persistence are
  untouched; this is a rendering-layer redesign.
- No change to the session manager, the composer, or the MCP wiring.
- No markdown editing in the composer.

## Approaches considered

- **Entry-type renderer registry (picked).** A renderer per
  `JIPipeDesktopAcpEntryType`, selected through the model's content-type and
  collapsible metadata; the host owns only log mechanics. Kills the
  duplication structurally: each type has exactly one rendering path.
- One mega-renderer with a branch per type (today's shape). Rejected: that is
  the defect being fixed - every new entry type grows the branch, and cross
  row concerns (expand, status) tangle together.
- Reuse the log panel's code literally. Rejected after recon: the log viewer
  is a thin JList plus a text pane; nothing there renders rich rows. What
  transfers is the architecture (append-only stream, coalesced batches,
  windowed rendering), not the code.

## Design decisions

- **Renderer contract.** A small interface (package `desktop.app.chat.ui`):
  `ChatRowRenderer` with `JComponent render(JIPipeDesktopAcpChatLogEntry
  entry)` and `void update(JComponent row, JIPipeDesktopAcpChatLogEntry
  entry)` (the streaming-merge path calls update on the last row). Renderers
  are stateless services; per-row state lives in the row component.
- **Registry.** A static map from entry type to renderer, driven by the
  entry model's declared content type; an unknown type falls back to the text
  renderer (never an unrenderable entry).
- **Markdown renderer.** USER/AGENT content goes through flexmark to HTML
  into a `JTextPane` carrying the `JIPipeDesktopMarkdownReader`'s themed CSS
  (the CSS rules and parser options are extracted so the reader and the chat
  renderer share one source). Streaming appends re-set the HTML (bounded by
  the coalesced batch cadence, as today's appendContent path is).
- **Tool one-liner.** Row = icon + tool name + one-line argument (truncated
  middle, full text in the tooltip) + status ("Running" / check "Completed" /
  error) + duration for finished calls. Duration is measured by the log UI
  between a TOOL_CALL and its terminal TOOL_CALL_UPDATE (by tool call id).
  The strict grammar (every call is a one-liner; no group collapse) is the
  user-approved OpenChamber shape.
- **Thinking rows.** Collapsed: icon + "Thought (x s)" one-liner. Expanded:
  the accumulated text in a plain, borderless text area at measured height
  (no inner scroll pane, no MAX hack); thought text is bounded, so no cap is
  needed. The collapse toggle keeps the caret icons.
- **Agent headers.** "Agent"/"You" headers render only for their own message
  rows; tool and thought rows never emit a header, and consecutive tool rows
  sit directly under the turn's last header. The orphaned-header artifact
  disappears by construction.
- **Notice / Error / Complete / Compa ction rows.** Keep the current block
  styles (they read fine); they become renderer-registered types like the
  rest.
- **The virtualization and "show earlier" control move into the host
  unchanged in behavior** (windowed rendering with the same caps), on top of
  the renderer lookup.

## Prototype-validated row grammar (2026-11-26, approved)

The user approved an HTML prototype of this grammar rendered with the real
"MCP lookup" session transcript (kept under `.superpowers/brainstorm/` for
the builder). The validated specifics:

- **Tool one-liner**: icon, tool name (semibold), argument (monospace,
  truncated at the start so the tail stays visible, full text in the
  tooltip), status at the right: green check + duration for finished calls
  ("✓ 0.3 s"), amber dot + "running · 3.1 s" while in flight, red cross +
  exit status on failure.
- **Thought rows**: collapsed by default ("Thought (2 s)", italic, violet
  caret); clicking expands in place to an italic muted block with a left
  accent border. A dim turn-start line ("Thought | turn started · agent
  name | 2 s") opens the turn.
- **Turn end**: a dim "Complete | turn finished | 14.6 s" line.
- **Agent messages**: markdown (lists, inline code chips), one "Agent"
  header per message; tool lines never carry a header.
- **Notices**: bordered info blocks at the top of the transcript.

## Constraints

- No Swing interaction tests; headless tests only for the pure pieces
  (renderer lookup, duration measurement, markdown-to-HTML sanity).
- No em dashes or en dashes anywhere.
- The change lands on `1376-acp-client-and-ai-panel` and joins MR !220.
- The user verifies the visuals by eye (project ruling).

## Left to the builder

- Exact per-row visuals (insets, fonts, icon sizes), matching the
  screenshots' OpenChamber reference.
- The streaming-update granularity per renderer (full re-set vs append).
- PLAN / STATUS rows' final treatment within the one-liner grammar.
- How much of `JIPipeDesktopAcpChatLogUI` survives as the host versus being
  rewritten (the batch queue and scroll logic are worth keeping; the row
  classes move out).

## Implementation record

Implemented on `1376-acp-client-and-ai-panel` (branch base `173539410f`, the
design commit; record written at `2d441d0f8c`):

- `81a85e0984` docs(#1376): record the approved chat row grammar from the
  prototype
- `edccc7ed72` docs(#1376): plan the chat transcript renderer redesign
- `3ff581d6f4` refactor(#1376): shared markdown-to-HTML pipeline
- `8e4f2a8349` fix(#1376): update the sdk chain test to the session
  manager's mcp supplier
- `e181c2c5ba` feat(#1376): chat row renderer contract and registry
- `cf34b1714a` docs(#1376): fix the inconsistent truncateMiddle example in
  the plan
- `a8932d37a1` feat(#1376): the chat row renderers
- `28a6098a23` fix(#1376): propagate re-measured row heights on resize
- `383856bff9` feat(#1376): the chat log renders through the row registry
- `2d441d0f8c` fix(#1376): separate tool-call status from the tool-name
  projection
- `057173c94a` docs(#1376): record the chat transcript renderer
  implementation
- `0c1d4c35be` fix(#1376): restore message links and expanded-thought
  persistence (the final-review fix wave: the ACTIVATED hyperlink listener
  back on the message pane, expanded-thought persistence per the Goal, and
  four doc/comment corrections)

The host keeps only the log mechanics (coalesced batch queue, windowed
rendering, scroll management, the working row) and delegates every entry to
the registry (`ChatRowRenderers`, one instance per entry type, a visible
plain-text fallback for unknown or null types). The old `ToolGroupRow`, the
inner `ThinkingRow`, and the plain-row branch are gone.

- **The routing-helper seam.** Live tool-call routing reduces to the
  package-private static `JIPipeDesktopAcpChatLogUI.routeToolCallUpdate`:
  given the window's rendered tool-call rows (keyed by tool call id), the
  TOOL_CALL_UPDATE entry, and the live flag, it finds the matching row
  (null-safe id match, so a null-id update finds the null-id row), applies
  the update in place, and returns the row; a non-matching update is
  dropped silently (no orphan row). It is headless-tested by
  `ChatToolCallRoutingTest`. The TOOL_CALL projection sets
  `secondaryTitle` to the tool name (the row's title is the ACP title) and
  keeps the status on its own carrier (`toolStatus` plus the glyph in
  `secondaryIcon`), so a call that opens with a status no longer clobbers
  the tool-name projection.
- **Restored sessions show no duration.** Measured durations (the `m:ss`
  suffix of a finished tool call, the "Thought (x s)" label) appear only
  for rows that saw the pending state through the live path: the live flag
  is forwarded to the row, which stamps its own start, and a terminal
  update appends the duration only when the row's start is a live
  observation. A transcript restored from history replays calls and
  updates, but the rows render non-live and carry no duration.
- **Expanded thinking survives window rebuilds.** The expand state is
  per-row, but the host keeps a UI-only, identity-keyed set of the entries
  whose thought/plan rows the user expanded. Windowed rendering re-creates
  the rows of the rendered window (collapsed by default) and the host
  re-expands a row whose entry is in the set, so a row the user expanded
  stays expanded across a rebuild (show-earlier, front trim). A session
  reload creates fresh entry objects and the set is cleared there, so a
  restored session starts collapsed.
- **Turn-line emission is deferred.** The turn-start and turn-complete
  lines of the approved grammar are not emitted yet: the host does not
  produce STATUS or COMPLETE entries, so `TurnLineRow` is registered for
  both types and stays inert until emission lands.

## Deferred minors

Riding items from the task and final reviews, deliberately postponed
(triage at the final review: the two doc fixes and the link/expansion
fixes were taken in `0c1d4c35be`; the rest ride):

- Reader HTML export is now live-themed (reads the current style at export
  time) instead of constructor-time; observable only if the theme changes
  while a reader dialog is open.
- `MarkdownText` (`plugins/parameters/library/markup`) keeps its own
  pre-existing flexmark OPTIONS copy, identical to
  `JIPipeDesktopMarkdownHtml.OPTIONS`; a future unification candidate.
- MessageRow re-parses the full HTML per row per width step while
  drag-resizing long transcripts; revisit if resize jank is reported.
- `ChatToolCallRoutingTest`'s update helper injects the status through the
  old carrier (`setSecondaryTitle`) instead of building the entry via
  `JIPipeDesktopAcpChatLogEntry.from`; routing does not read the status,
  so the tests stay valid; switch the helper when next touched.
- `TurnLineRow`'s class doc still carries the aspirational "live turn
  end's measured time" example; trim it when turn-line emission lands.
- Wildcard imports in the new chat UI files versus explicit imports in the
  package's older files; a project-wide import-style sweep is a separate
  decision.
- Turn-start and turn-complete emission (approved grammar): implement both
  through one busy-to-idle hook in the chat panel; `TurnLineRow` is ready
  and inert meanwhile.
- Prototype-grammar deltas to keep in view at eye-check: middle
  truncation of tool arguments (head+tail) versus the prototype's start
  truncation; the duration appears only on the terminal update (the
  prototype shows a live running duration); `m:ss` formatting versus the
  prototype's "0.3 s" style; no left accent border on the expanded thought
  body; no error text on failed calls (the status label alone).
- A tool argument longer than the 120-character cap can still widen the
  one-liner; eye-check a long call and lower the cap if it overflows.
- An empty `TextContent` block still produces an empty agent message row
  (pre-existing translator behavior, not a regression); a blank-content
  skip in the row or projection would close the "empty Agent header"
  artifact fully, but touches the streaming path, so it rides.
