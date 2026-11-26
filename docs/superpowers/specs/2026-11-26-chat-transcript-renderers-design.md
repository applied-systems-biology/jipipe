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
