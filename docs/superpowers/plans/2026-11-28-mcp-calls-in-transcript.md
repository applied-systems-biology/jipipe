# MCP Calls in the AI Panel Transcript - Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Every MCP dispatch attempt appears as a collapsed one-line entry in the targeted project window's AI session transcript - live in the panel and in every export.

**Architecture:** `JIPipeDesktopMCPIntegration.onCall` fires a new payload event; the AI assistant panel of the matching project window appends an `MCP_CALL` engine entry to the currently selected session record through a new public door on `AcpSessionManager` (the same funnel the "Agent connection ended" notice uses). The panel maps the new engine type to a collapsed "MCP call" row; the exports serialize the transcript wholesale and get one markdown case each.

**Tech Stack:** Java 21, Swing (panel glue only), JUnit 5.

**Spec:** `docs/superpowers/specs/2026-11-28-mcp-calls-in-transcript-design.md`

## Global Constraints

- No em/en dashes anywhere (code, Javadoc, comments, strings) - plain hyphens.
- Registered/serialized IDs are stable: the new enum value `MCP_CALL` is persisted in session records (transcript JSON) - plain enum name, never code-derived.
- No Swing interaction/structure tests; the panel subscription is verified by eye in the app.
- Engine-level tests only, following `AcpSessionManagerInMemoryTest` / `AcpTranscriptExportFormatTest` patterns.
- Test command: `mvn -pl jipipe-core -am test -Dtest=<Class> -Dsurefire.failIfNoSpecifiedTests=false`.

## Review Focus

- A transcript restored from an older export (no `MCP_CALL` entries) must load unchanged - pinned by the existing restore tests staying green.
- `toUserMarkdown` (the user-facing export) must render `MCP_CALL` lines, not drop them - pinned in Task 4.
- The event fires for EVERY outcome including refused and unauthorized, from background threads - pinned in Task 2.
- A project key that matches no open window must not touch any panel - by construction (each panel filters); pinned in Task 2's listener contract test indirectly, verified by eye otherwise.
- Consecutive MCP entries must not merge or swallow each other (not mergeable) - pinned by the display-type contract in Task 4.

---

### Task 1: Engine entry type + session-manager door

**Files:**
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/api/acp/AcpTranscriptEntryType.java`
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/api/acp/AcpSessionManager.java` (public method next to the private `appendAndFanOut`, ~line 685; reuse the private `entry(messageId, type, text)` factory at ~line 1180)
- Test: `jipipe-core/src/test/java/org/hkijena/jipipe/api/acp/AcpSessionManagerInMemoryTest.java`

**Interfaces:**
- Produces: `AcpTranscriptEntryType.MCP_CALL`; `public void appendSystemEntry(AcpSessionRecord record, AcpTranscriptEntry entry)` (appends + bumps update time + fans out exactly once; same single-sink guarantee as `appendAndFanOut`).

- [ ] **Step 1: Write the failing test** in `AcpSessionManagerInMemoryTest`, following its existing setup style:

```java
@Test
void appendSystemEntryAddsToFansOutAndBumpsTheUpdateTime() {
    // record + manager from the existing test's fixtures; a probe consumer
    // registered via the manager's update-consumer API
    long before = record.getUpdatedAtEpochMs();
    manager.appendSystemEntry(record,
            new AcpTranscriptEntry(null, null, AcpTranscriptEntryType.MCP_CALL,
                    "add_node -> ok (120 ms)", null, null, "add_node", null, null, null, null, null));
    assertEquals(1, record.getTranscript().stream()
            .filter(e -> e.type() == AcpTranscriptEntryType.MCP_CALL).size());
    assertEquals(1, probeCount.get(), "the fan-out must deliver the entry exactly once");
    assertTrue(record.getUpdatedAtEpochMs() >= before);
}
```

- [ ] **Step 2: Run test to verify it fails** - `mvn -pl jipipe-core -am test -Dtest=AcpSessionManagerInMemoryTest -Dsurefire.failIfNoSpecifiedTests=false`; expected: compile error, no `appendSystemEntry` / no `MCP_CALL`.
- [ ] **Step 3: Implement** - add `MCP_CALL` to the enum (Javadoc: "One MCP operation dispatch attempt; the tool name carries the operation id, the text the outcome line."), add the public method delegating to `appendAndFanOut`.
- [ ] **Step 4: Run test to verify it passes** (same command).
- [ ] **Step 5: Commit** - `feat(#1376): MCP_CALL transcript entry and the session manager's system-entry door`.

### Task 2: The call event + firing it

**Files:**
- Create: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/automation/MCPCallEvent.java`
- Create: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/automation/MCPCallEventListener.java`
- Create: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/automation/MCPCallEventEmitter.java`
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/automation/JIPipeDesktopMCPIntegration.java` (`onCall`, ~line 991)
- Test: `jipipe-core/src/test/java/org/hkijena/jipipe/desktop/app/automation/JIPipeDesktopMCPCallEventTest.java` (new, modeled on `JIPipeDesktopMCPIntegrationAskPresenterTest`'s boot style: `JIPipe.ensureInstance()` in `@BeforeAll`)

**Interfaces:**
- Consumes: Task 1's `MCP_CALL` (not directly here).
- Produces: `record MCPCallEvent(JIPipeDesktopMCPIntegration source, String operationId, String projectKey, String outcome, long durationMs, long timestamp)` extending `AbstractJIPipeEvent`; `interface MCPCallEventListener { void onMCPCall(MCPCallEvent event); }`; `class MCPCallEventEmitter extends JIPipeEventEmitter<MCPCallEvent, MCPCallEventListener>`; static `MCPCallEventEmitter CALL_EVENTS` on the integration, emitted at the top of `onCall` for every outcome.

- [ ] **Step 1: Write the failing test** - register a listener on `JIPipeDesktopMCPIntegration.CALL_EVENTS`, call `integration.onCall("add_node", "project-key", "ok", 120)`, assert the payload fields (`operationId`, `projectKey`, `outcome`, `durationMs=120`, `timestamp > 0`); repeat with `outcome="refused"` to pin that every outcome fires.
- [ ] **Step 2: Run to verify it fails** (compile error, no `CALL_EVENTS`).
- [ ] **Step 3: Implement** the three small files + the field and the emit line at the top of `onCall` (before the operation log add; the emitter is thread-safe like `STATUS_EVENTS`, listeners marshal to the EDT themselves).
- [ ] **Step 4: Run to verify it passes** - `mvn -pl jipipe-core -am test -Dtest=JIPipeDesktopMCPCallEventTest -Dsurefire.failIfNoSpecifiedTests=false`.
- [ ] **Step 5: Commit** - `feat(#1376): the MCP integration fires a call event per dispatch attempt`.

### Task 3: The panel appends the entry to the active session

**Files:**
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/ai/assistant/JIPipeDesktopAIAssistantPanel.java` (constructor registration next to the existing `onMetadataChange` registration at ~line 290; uses the volatile `activeRecord` at ~line 179)

**Interfaces:**
- Consumes: Task 1's `appendSystemEntry` + `MCP_CALL`; Task 2's `CALL_EVENTS`. The panel's workbench gives the match key: `getDesktopProjectWorkbench().getWindow().getSessionId().toString()` compared to `event.projectKey()`.

- [ ] **Step 1: Implement** - subscribe weakly (`CALL_EVENTS.subscribeWeak(this::onMCPCall)` or a listener lambda, matching the file's existing subscription style); in the handler: return when the project key does not match, read `activeRecord`, return when null, and call `...getSessions().appendSystemEntry(record, new AcpTranscriptEntry(null, null, MCP_CALL, text, null, null, event.operationId(), null, null, null, null, null))` where `text` is `outcome + " (" + durationMs + " ms)"` for `ok` and `outcome + ": " + <detail if present>` otherwise (onCall has no detail; keep it to outcome + duration, e.g. `ok (120 ms)`, `refused (3 ms)`). No EDT marshalling needed: `appendSystemEntry` is thread-safe and the log's fan-out hops to the EDT (the `update` sink pattern).
- [ ] **Step 2: Verify by eye** - no test (Swing glue per the project's test policy); the engine paths are covered by Tasks 1-2.
- [ ] **Step 3: Commit** - `feat(#1376): the AI panel records MCP calls in the active session's transcript`.

### Task 4: Display mapping, row, and the markdown exports

**Files:**
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/chat/api/JIPipeDesktopAcpEntryType.java` (new display constant `MCP("MCP call", "actions/tools-wizard.png", Text, Default)` after `TOOL_CALL`; map `case MCP_CALL -> MCP;` in `from` at ~line 113)
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/chat/ui/ChatRowRenderers.java` (RENDERERS map at ~line 73: `Map.entry(JIPipeDesktopAcpEntryType.MCP, new ToolCallRow())`)
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/api/acp/AcpTranscriptExport.java` (`renderEntry` switch at ~line 110: `case MCP_CALL: -> "**MCP " + toolName + ":** " + text` following the tool-call case's null-safety; the `toUserMarkdown` switch at ~line 261 gets the same one-liner)
- Test: existing `ChatRowRenderersTest`, `AcpTranscriptExportFormatTest`, `AcpTranscriptExportUserTest` - extend each with one `MCP_CALL` case.

**Interfaces:**
- Consumes: Task 1's `MCP_CALL`.

- [ ] **Step 1: Write the failing tests** - in `ChatRowRenderersTest`: `forType(JIPipeDesktopAcpEntryType.MCP)` returns the `ToolCallRow` instance (assert via the test's existing resolution style); in `AcpTranscriptExportFormatTest`: an `MCP_CALL` entry with toolName `add_node` and text `ok (120 ms)` renders `**MCP add_node:** ok (120 ms)`; in `AcpTranscriptExportUserTest`: the same entry appears in the user-facing markdown.
- [ ] **Step 2: Run to verify they fail** - `mvn -pl jipipe-core -am test -Dtest='ChatRowRenderersTest,AcpTranscriptExportFormatTest,AcpTranscriptExportUserTest' -Dsurefire.failIfNoSpecifiedTests=false` (compile error or assertion failures).
- [ ] **Step 3: Implement** the three edits above.
- [ ] **Step 4: Run to verify they pass** (same command) - and `ChatRowRenderersTest`'s "every declared type is registered" pin stays green.
- [ ] **Step 5: Commit** - `feat(#1376): render and export MCP_CALL transcript entries`.

### Task 5: Full-suite verification

- [ ] **Step 1:** `mvn -pl jipipe-core -am test` - expected: BUILD SUCCESS, no new failures beyond the known assumption skips.
- [ ] **Step 2:** Commit any remaining stragglers; report.
