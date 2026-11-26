# Chat Transcript Renderer Redesign Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Rebuild the chat transcript rendering as an entry-type renderer registry (markdown messages, OpenChamber-style tool one-liners, fixed-measurement thinking rows), killing the duplicated tool-call output, the empty "Agent" header rows, and the thought-expansion blank band.

**Architecture:** The entry model already declares per-type rendering metadata; a new `ChatRowRenderer` contract plus a static registry makes that metadata real: one rendering path per `JIPipeDesktopAcpEntryType`. `JIPipeDesktopAcpChatLogUI` stops assembling rows and becomes a dumb host (windowed rendering, coalesced batches, scroll pinning, working-row placement, live tool-call routing). Markdown rendering extracts from `JIPipeDesktopMarkdownReader` into a shared headless helper so the reader and the chat share one CSS/parser source.

**Tech Stack:** Java 21, Swing, flexmark (already a dependency), JUnit 5.

**Spec:** `docs/superpowers/specs/2026-11-26-chat-transcript-renderers-design.md` (section "Prototype-validated row grammar" carries the approved visuals; the HTML prototype lives under `.superpowers/brainstorm/` as the visual reference - it is git-ignored scratch, never commit it).

## Global Constraints

- No em dashes (U+2014) or en dashes (U+2013) anywhere: code, comments, Javadoc, row texts.
- No Swing interaction tests. Headless tests only for pure pieces (renderer lookup, status/duration/truncation formatting, markdown-to-HTML). Do not instantiate the row components in tests.
- Stable string literals; nothing code-derived.
- Commits: `type(#1376): subject`, lowercase imperative, explicit `git add`.
- The engine entry model (`JIPipeDesktopAcpChatLogEntry`) gains NO new persisted state: durations are measured live by the row, never stored.
- `mvn -q compile -pl jipipe-core` before claiming any Java step done.
- Branch: `1376-acp-client-and-ai-panel` (joins MR !220). Push when the wave completes (established flow).

## Review Focus

1. **Streaming merge**: a streamed AGENT chunk must update the LAST message row in place via the renderer's update contract - never spawn a new row, never re-render the whole window per token batch. Pinned by a host-level test? No - host is Swing; pinned by review of the merge path plus the existing `appendStreaming` merge tests (they cover the model; the review verifies the UI consumes `update` not `render`).
2. **TOOL_CALL_UPDATE whose row is gone** (scrolled out of the window, after a clear, or for an unknown id): the host must drop it silently - no orphan row, no NPE. Pinned by a headless test on the host-side routing helper (a pure `ToolCallRouter`-style map owned by the host, extracted for testability).
3. **Restored history must not show bogus durations**: rows only show a duration when they saw the pending state through the LIVE path. Pinned by a headless test on the duration formatting helper (a row that never started live formats no duration).
4. **Thought expansion must not use `setSize(width, MAX)`** or any measure-with-max hack - the blank-band bug's root. The review inspects `ThinkingRow`'s measurement; the eye check confirms no blank band.
5. **Unknown or future entry types** must fall back to a plain text renderer, never a null renderer or NPE. Pinned by a headless registry test that every enum constant resolves and an unknown type resolves to the fallback.

---

### Task 1: The shared markdown-to-HTML pipeline

**Files:**
- Create: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/commons/components/markup/JIPipeDesktopMarkdownHtml.java`
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/commons/components/markup/JIPipeDesktopMarkdownReader.java` (delegate its parsing/CSS to the new helper; behavior unchanged)
- Test: `jipipe-core/src/test/java/org/hkijena/jipipe/desktop/commons/components/markup/JIPipeDesktopMarkdownHtmlTest.java`

**Interfaces:**
- Produces: `public static String toHtml(String markdown)` (flexmark with the reader's exact extensions: Tables, Autolink, Toc), `public static String themeCss()` (the reader's current default CSS rules, one string), `public static JTextPane createThemedPane()` (a text pane with HTML editor kit + theme CSS applied, no toolbar, transparent background). `JIPipeDesktopMarkdownReader` keeps its public API and behavior; its private `initializeDefaultCSSRules` and inline parsing move to the helper.

- [ ] **Step 1: Write the failing tests**

```java
@Test
void toHtmlRendersListAndCode() {
    String html = JIPipeDesktopMarkdownHtml.toHtml("- a\n- b\n\n`code`");
    assertTrue(html.contains("<li>a</li>"));
    assertTrue(html.contains("<li>b</li>"));
    assertTrue(html.contains("<code>code</code>") || html.contains("<p><code>code</code>"));
}

@Test
void themeCssStylesBodyAndPre() {
    String css = JIPipeDesktopMarkdownHtml.themeCss();
    assertTrue(css.contains("body {"));
    assertTrue(css.contains("pre {"));
}
```

(Exact HTML shapes follow flexmark's output; loosen the assertions only if the parser's real output differs, and record the real shapes in the test.)

- [ ] **Step 2: Run, confirm failure** (class missing).

- [ ] **Step 3: Implement** the helper; refactor `JIPipeDesktopMarkdownReader` to delegate (`OPTIONS` may stay as a constant or move - the reader's public behavior and its dialog must be unchanged).

- [ ] **Step 4: Run the class green** plus compile.

- [ ] **Step 5: Commit**

```bash
git add jipipe-core/src/main/java/org/hkijena/jipipe/desktop/commons/components/markup/JIPipeDesktopMarkdownHtml.java \
        jipipe-core/src/main/java/org/hkijena/jipipe/desktop/commons/components/markup/JIPipeDesktopMarkdownReader.java \
        jipipe-core/src/test/java/org/hkijena/jipipe/desktop/commons/components/markup/JIPipeDesktopMarkdownHtmlTest.java
git commit -m "refactor(#1376): shared markdown-to-HTML pipeline"
```

---

### Task 2: The renderer contract, registry, and pure formatting helpers

**Files:**
- Create: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/chat/ui/ChatRowRenderer.java`
- Create: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/chat/ui/ChatRowRenderers.java`
- Test: `jipipe-core/src/test/java/org/hkijena/jipipe/desktop/app/chat/ui/ChatRowRenderersTest.java`

**Interfaces:**
- Produces:
  - `public interface ChatRowRenderer { JComponent render(JIPipeDesktopAcpChatLogEntry entry, boolean live); default void update(JComponent row, JIPipeDesktopAcpChatLogEntry entry, boolean live) {} }`
  - `public final class ChatRowRenderers { public static ChatRowRenderer forType(JIPipeDesktopAcpEntryType type); public static ChatRowRenderer fallback(); }` - every enum constant resolves; unknown/null resolves to the fallback text renderer.
  - Headless formatting helpers (used by Task 3's rows, pure static, testable):
    `public static String truncateMiddle(String text, int maxChars)` (keeps head and tail, ellipsis in the middle; no truncation when short enough),
    `public static String formatDuration(long millis)` (m:ss, like the current working row),
    `public static String formatToolStatus(String rawStatus, Long durationMillis, boolean sawPendingLive)` ("Running" while pending; check + duration only when `sawPendingLive`; status-only otherwise; error text for failed/cancelled).

- [ ] **Step 1: Write the failing tests**

```java
@Test
void everyEntryTypeResolvesToARenderer() {
    for (JIPipeDesktopAcpEntryType type : JIPipeDesktopAcpEntryType.values()) {
        assertNotNull(ChatRowRenderers.forType(type), type.name());
    }
}

@Test
void unknownTypeResolvesToTheFallback() {
    assertSame(ChatRowRenderers.fallback(), ChatRowRenderers.forType(null));
}

@Test
void truncateMiddleKeepsHeadAndTail() {
    // The original brief example ("abcdefghijk", 10 -> "abc...xyz") was
    // internally inconsistent (the tail was not in the input); the
    // implemented contract was pinned on a consistent input in
    // ChatRowRenderersTest (head + ellipsis + tail, exactly maxChars).
    assertEquals("short", ChatRowRenderers.truncateMiddle("short", 10));
    assertTrue(ChatRowRenderers.truncateMiddle("abcdefghijk", 10).contains("…"));
}

@Test
void durationOnlyWhenSeenLive() {
    assertEquals("Running", ChatRowRenderers.formatToolStatus("in_progress", null, true));
    assertEquals("Completed", ChatRowRenderers.formatToolStatus("completed", null, false));
    assertEquals("0:03", ChatRowRenderers.formatDuration(3500L));
    assertTrue(ChatRowRenderers.formatToolStatus("completed", 3500L, true).contains("0:03"));
}
```

(The third assertion pins only that a live-completed row carries a duration; write it precisely against `formatDuration`'s chosen output, e.g. `0:03`.)

- [ ] **Step 2: Run, confirm failure.**

- [ ] **Step 3: Implement** the interface, registry (one renderer instance per type; the concrete renderer classes arrive in Task 3 - for this task the registry may return lightweight placeholder instances for types whose renderers are Task 3 deliverables, as long as `forType` never returns null and the fallback exists), and the three static helpers.

- [ ] **Step 4: Run the class green** plus compile.

- [ ] **Step 5: Commit**

```bash
git add jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/chat/ui/ChatRowRenderer.java \
        jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/chat/ui/ChatRowRenderers.java \
        jipipe-core/src/test/java/org/hkijena/jipipe/desktop/app/chat/ui/ChatRowRenderersTest.java
git commit -m "feat(#1376): chat row renderer contract and registry"
```

---

### Task 3: The concrete row renderers

**Files:**
- Create: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/chat/ui/MessageRow.java` (USER/AGENT markdown)
- Create: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/chat/ui/NoticeRow.java` (NOTICE/ERROR/COMPACTION blocks)
- Create: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/chat/ui/ToolCallRow.java` (the one-liner)
- Create: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/chat/ui/ThinkingRow.java` (replacement for the log UI's inner class; new measurement)
- Create: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/chat/ui/TurnLineRow.java` (dim turn-start / complete lines)
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/chat/ui/ChatRowRenderers.java` (replace placeholders with the real renderers)

**Interfaces:**
- Consumes: `ChatRowRenderer` + `ChatRowRenderers` helpers (Task 2), `JIPipeDesktopMarkdownHtml.createThemedPane()` (Task 1), the entry model (`getType`, `getTitle`, `getIcon`, `getContent`, `getToolCallId`, `isToolCallUpdate`, `getSecondaryTitle`).
- Produces: the concrete renderer classes registered in `ChatRowRenderers`; `ToolCallRow` exposes `void applyUpdate(JIPipeDesktopAcpChatLogEntry update, boolean live)` and `boolean matches(String toolCallId)` (the host's routing targets); `ThinkingRow` exposes `void setExpanded(boolean)`; all rows are `JComponent`s.

Row grammar (from the spec's "Prototype-validated row grammar"):
- **MessageRow**: header (icon + "You"/"Agent" title) above a themed markdown pane; streaming `update` re-sets the pane's HTML from the entry's full content.
- **ToolCallRow**: one line - icon, tool name (semibold), argument (monospace, `truncateMiddle`, tooltip = full argument), status right-aligned via `formatToolStatus`. The row stamps its start time when first rendered `live`; `applyUpdate` with a terminal status flips to check + duration (only when it saw pending live); error statuses render red.
- **ThinkingRow**: collapsed = one line (italic label + elapsed seconds, violet caret icon); expanded = the accumulated text in a borderless, non-scrolling text area whose preferred height comes from a width-aware layout at the CURRENT width, re-measured on resize (`ComponentListener`), never `setSize(width, MAX)`.
- **TurnLineRow**: dim one-liner (turn start / complete with duration).
- **NoticeRow**: the current notice block style.

- [ ] **Step 1: No new tests beyond Task 2's helpers** (rows are Swing; the formatting math is already pinned). Implement the five rows and register them.

- [ ] **Step 2: Verify** `mvn -q compile -pl jipipe-core` and `mvn test -pl jipipe-core -Dtest='ChatRowRenderersTest,JIPipeDesktopMarkdownHtmlTest' -Dsurefire.failIfNoSpecifiedTests=false` (the registry now returns the real classes).

- [ ] **Step 3: Commit**

```bash
git add jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/chat/ui/MessageRow.java \
        jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/chat/ui/NoticeRow.java \
        jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/chat/ui/ToolCallRow.java \
        jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/chat/ui/ThinkingRow.java \
        jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/chat/ui/TurnLineRow.java \
        jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/chat/ui/ChatRowRenderers.java
git commit -m "feat(#1376): the chat row renderers"
```

---

### Task 4: The host rewiring

**Files:**
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/chat/ui/JIPipeDesktopAcpChatLogUI.java` (major: remove `ToolGroupRow`, `ThinkingRow`, the plain-row assembly and all per-type Swing branches; route through `ChatRowRenderers`; keep the event queue/batching, windowed rendering + "show earlier", scroll pinning, working-row placement)
- Test: `jipipe-core/src/test/java/org/hkijena/jipipe/desktop/app/chat/ui/ChatToolCallRoutingTest.java`

**Interfaces:**
- Consumes: `ChatRowRenderers.forType` (Tasks 2-3), `ToolCallRow.matches`/`applyUpdate` (Task 3).
- Produces: the host's live tool-call routing as a package-private static helper for testability:
  `static ToolCallRow routeToolCallUpdate(Map<String, ToolCallRow> liveRows, JIPipeDesktopAcpChatLogEntry update, boolean live)` - returns the row whose id matches (applying the update) or null when none matches (silently dropped). The host owns the `Map<String, ToolCallRow>` for the current window; `renderWindow` clears it.

- [ ] **Step 1: Write the failing tests**

```java
@Test
void updateRoutesToTheRowWithTheSameId() {
    // Build the map with a live ToolCallRow for "tc-1" (the row class is
    // instantiated here; this is construction, not interaction).
    ...
    ToolCallRow routed = JIPipeDesktopAcpChatLogUI.routeToolCallUpdate(rows, update("tc-1", "completed"), true);
    assertSame(row, routed);
}

@Test
void updateForAnUnknownIdIsDropped() {
    assertNull(JIPipeDesktopAcpChatLogUI.routeToolCallUpdate(new HashMap<>(), update("tc-x", "completed"), true));
}
```

(Construct `ToolCallRow` directly - creating components headless is fine; the tests assert routing, not painting.)

- [ ] **Step 2: Run, confirm failure** (helper missing).

- [ ] **Step 3: Implement** the host rewiring:
  - `renderEntry` becomes: look up the renderer by type, render with `live=false` on history paths and `live=true` on the streaming path.
  - TOOL_CALL (not update) on the live path: render + register in `liveRows` by `getToolCallId()`.
  - TOOL_CALL_UPDATE: `routeToolCallUpdate` (drop when unmatched).
  - Streaming merge: the existing `lastRenderedEntry`/`lastContentHolder` merge path now calls the row renderer's `update` instead of re-rendering.
  - Delete `ToolGroupRow`, the old inner `ThinkingRow`, the duplicated tool-call body rendering, and the separate status-row branch. The guidance-entry path (UI-only NOTICE) uses `ChatRowRenderers.forType(NOTICE)`.
  - The working row (the SpinnerIcon row) stays as is.
- [ ] **Step 4: Run the class green** plus `mvn test -pl jipipe-core -Dtest='ChatToolCallRoutingTest,ChatRowRenderersTest' -Dsurefire.failIfNoSpecifiedTests=false`.

- [ ] **Step 5: Commit**

```bash
git add jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/chat/ui/JIPipeDesktopAcpChatLogUI.java \
        jipipe-core/src/test/java/org/hkijena/jipipe/desktop/app/chat/ui/ChatToolCallRoutingTest.java
git commit -m "feat(#1376): the chat log renders through the row registry"
```

---

### Task 5: Spec record and full verification

**Files:**
- Modify: `docs/superpowers/specs/2026-11-26-chat-transcript-renderers-design.md` (implementation record)

- [ ] **Step 1: Append the implementation record** (commit list, the routing-helper seam, the restored-sessions-no-duration rule, the expanded-state-resets-on-window-rebuild note).

- [ ] **Step 2: Run the full core suite once** (`mvn clean test -pl jipipe-core`; baseline 2072 run, 0 failures, 2 known env-conditional skips) and the launcher suite (`mvn test -pl jipipe-launcher -am`; 173, 0 failures); revert the launcher's regenerated side-effect files before committing anything.

- [ ] **Step 3: Commit**

```bash
git add docs/superpowers/specs/2026-11-26-chat-transcript-renderers-design.md
git commit -m "docs(#1376): record the chat transcript renderer implementation"
```
