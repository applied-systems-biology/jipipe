# ACP project-wide session and AI status redesign Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Make the AI agent session a project-wide current session that every editor tab's AI panel adopts (with dock reveal), and redesign the AI status overlay to latest-status line + feature badge list (LLM / MCP / ACP).

**Architecture:** The workbench (which already owns the single shared `AcpAgentRuntime`) gains the "current session" pointer; panels publish to it on open and adopt from it on creation and front-tab activation; `AcpSessionManager.peekSession` lets an adopting panel attach to the live handle without re-opening. The session manager becomes the single source of per-record ACP activity state (opening / working / awaiting permission / idle), which the workbench composes into a snapshot the status graph renders as line 1 (latest status) and line 2 (badge chips).

**Tech Stack:** Java 21, Maven multi-module, Swing, JUnit 5 (headless, in-memory ACP transport).

**Spec:** `docs/superpowers/specs/2026-11-27-acp-shared-session-and-ai-status-design.md`

## Global Constraints

- Registered ids are stable string literals, never code-derived: `"show-ai-dock-for-active-session"`, `"ai:acp-client"` (use the same literal/constant the capability registration in `AutomationPlugin` uses).
- No em dashes (U+2014) or en dashes (U+2013) anywhere in code, javadoc, comments, or user-facing strings. Plain hyphen, colon, comma, or period instead.
- Tests are headless JUnit 5 in `jipipe-core/src/test/java`; no Swing interaction tests; UI behavior is verified by the owner in the running app.
- Text-bearing UI derives sizes from measurement (FontMetrics / preferred size); padding around text is a pure gap and may be fixed. No `setPreferredSize` on text-bearing components.
- Long-running work stays on the runtime's dedicated ACP executor (unchanged; this plan adds no executor changes).
- TDD: failing test first for every task where a headless test is possible (Task 1 and the Task 5 selector). Swing wiring tasks verify by compile + suite + the owner's eyeball round.
- Verification commands: `mvn compile -pl jipipe-core -q`; targeted `mvn test -pl jipipe-core -Dtest=<Class> -q`; full `mvn test -pl jipipe-core` at the end (baseline ~2169 tests, 0 failures, 0 errors, 2-6 environment-conditional skips; judge on 0 failures / 0 errors).
- Commit message prefix: `feat(#1376): ...` / `fix(#1376): ...`.
- Phantom `NoSuchMethodError` gotcha: if a stale compiled class shadows a change, delete the affected `jipipe-core/target` subpackage and rerun.

## Review Focus

The five inputs most likely to bite a real user, with the owning test or eyeball check:

1. **An in-flight agent turn must survive a tab switch** (the adopting panel attaches to the live handle; the restore ladder must not run again). Test: Task 1's `turnInFlightDrivesTheWorkingStateInTheSnapshot` + `peekSessionReturnsTheLiveHandleAndNullAfterClose`; the adopt branch wiring is Task 2 (eyeball: switch tabs mid-turn, the turn keeps streaming).
2. **A permission ask surfaces where the user is looking** (front tab's panel inline; floating dialog when the front tab has no AI panel). Eyeball: Task 4's sink routing. Structural pin: Task 2's dispose guard (a closed tab must not detach a newer panel's registration).
3. **A deleted current session degrades cleanly** (pointer resolves null, no dock reveal, adopting panels keep their view, next open moves on). Test: Task 1's snapshot/peek behavior on closed records; Task 2's resolution (eyeball: delete the current session in the list).
4. **The status overlay with AI off or no runtime** shows no badges and "AI idle", never an NPE. Test: Task 5's `latestStatusLine` selector with empty input; suppliers are null-safe by construction.
5. **SDK-thread writes vs EDT reads of the activity state** (turn flag, per-record activity) must be volatile/concurrent. Test: Task 1's cross-thread `waitUntil` assertions exercise exactly this.

---

### Task 1: Session manager activity state, peekSession, and the activity snapshot

**Files:**
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/api/acp/AcpSessionManager.java` (`peekSession`, per-record activity tracking in `open()` and `appendAndFanOut(...)`, `activitySnapshot(...)`)
- Modify: the nested `AcpSessionManager.AcpSession` (turn flag around the blocking prompt send)
- Create: `jipipe-core/src/main/java/org/hkijena/jipipe/api/acp/AcpSessionActivity.java`
- Create: `jipipe-core/src/main/java/org/hkijena/jipipe/api/acp/AcpSessionActivityState.java`
- Test: `jipipe-core/src/test/java/org/hkijena/jipipe/api/acp/AcpSessionManagerInMemoryTest.java` (extend)

**Interfaces:**
- Consumes: the existing `sessions` map (`ConcurrentHashMap<String, AcpSession>`), `appendAndFanOut(AcpSessionRecord, AcpTranscriptEntry)` (the single funnel every entry passes through, line ~543), `AcpTranscriptEntry.type()/toolName()`, `AcpSessionRecord.getAgentSideSessionId()`, the in-memory test harness with its `waitUntil(BooleanSupplier)` helper.
- Produces (Tasks 2 and 5 consume these exact names):
  - `public AcpSession peekSession(String recordId)` - the live handle or null (close() removes from the map, so a returned handle is always live).
  - `public java.util.List<AcpSessionActivity> activitySnapshot(java.util.Set<String> acpSessionIdsWithPendingAsks)` - one entry per OPEN record.
  - `public record AcpSessionActivity(String recordId, String agentName, AcpSessionActivityState state, String toolName, long lastActivityMs)`
  - `public enum AcpSessionActivityState { OPENING, WORKING, AWAITING_PERMISSION, IDLE }`
  - `AcpSession.isTurnInFlight()` (public read; the flag itself is private volatile).

- [ ] **Step 1: Write the failing tests**

Append to `AcpSessionManagerInMemoryTest` (reuse the existing open/prompt helpers and the in-memory mock agent; gate the mock's prompt response on a `CountDownLatch` test-side so a turn is observably in flight):

```java
@Test
void peekSessionReturnsTheLiveHandleAndNullAfterClose(@TempDir Path cwd) {
    // open a session via the existing helper
    // assertEquals(handle, manager.peekSession(record.getId()))
    // handle.close();
    // assertNull(manager.peekSession(record.getId()))
}

@Test
void turnInFlightDrivesTheWorkingStateInTheSnapshot(@TempDir Path cwd) throws Exception {
    // open; start handle.sendPrompt(...) on a background thread; the mock's
    // response is held on a latch
    // waitUntil(handle.isTurnInFlight())
    // snapshot = manager.activitySnapshot(Set.of());
    // assert the record's entry state == WORKING
    // release the latch; join the thread
    // waitUntil(!handle.isTurnInFlight())
    // assert the entry state == IDLE and lastActivityMs > 0
}

@Test
void pendingAsksUpgradeTheStateToAwaitingPermission(@TempDir Path cwd) {
    // open a session; String acpId = record.getAgentSideSessionId();
    // assert activitySnapshot(Set.of(acpId)) entry state == AWAITING_PERMISSION
    // assert activitySnapshot(Set.of()) entry state != AWAITING_PERMISSION
}
```

- [ ] **Step 2: Run tests to verify they fail**

Run: `mvn test -pl jipipe-core -Dtest='AcpSessionManagerInMemoryTest' -q`
Expected: FAIL at compile time (`peekSession` / `activitySnapshot` / `isTurnInFlight` missing).

- [ ] **Step 3: Implement**

`AcpSession`: private `volatile boolean turnInFlight`; `public boolean isTurnInFlight()`; set true / finally false around the blocking protocol send in the `sendPrompt` overload that performs it (check which overload blocks; wrap exactly that one).

`AcpSessionManager`:
- `private final java.util.concurrent.ConcurrentHashMap<String, RecordActivity> recordActivity = new ConcurrentHashMap<>();` with a private static holder `RecordActivity { volatile boolean opening; volatile AcpTranscriptEntryType lastKind; volatile String lastToolName; volatile long lastActivityMs; }`.
- `open(AcpSessionRecord)`: `RecordActivity ra = recordActivity.computeIfAbsent(record.getId(), k -> new RecordActivity()); ra.opening = true; try { ...existing body... } finally { ra.opening = false; }`.
- `appendAndFanOut(record, entry)`: update the record's holder (`lastKind = entry.type()`, `lastToolName = entry.toolName()`, `lastActivityMs = System.currentTimeMillis()`).
- `peekSession(String recordId)`: `return recordId != null ? sessions.get(recordId) : null;`
- `activitySnapshot(Set<String> acpSessionIdsWithPendingAsks)`: iterate `sessions`; per handle resolve the state with the priority AWAITING_PERMISSION (record's `getAgentSideSessionId()` in the pending set) > WORKING (`handle.isTurnInFlight()`) > OPENING (holder flag) > IDLE; `agentName` from `resolveConfig(record.getLaunchConfigId())`'s name with a null-safe `"agent"` fallback; `toolName` only for WORKING (from the holder); javadoc: one entry per open record, thread-safe for EDT reads.

- [ ] **Step 4: Run tests to verify they pass**

Run: `mvn test -pl jipipe-core -Dtest='AcpSessionManagerInMemoryTest' -q`
Expected: PASS (new tests + all existing in-memory tests).

- [ ] **Step 5: Commit**

```bash
git add jipipe-core/src/main/java/org/hkijena/jipipe/api/acp/AcpSessionManager.java \
  jipipe-core/src/main/java/org/hkijena/jipipe/api/acp/AcpSessionActivity.java \
  jipipe-core/src/main/java/org/hkijena/jipipe/api/acp/AcpSessionActivityState.java \
  jipipe-core/src/test/java/org/hkijena/jipipe/api/acp/AcpSessionManagerInMemoryTest.java
git commit -m "feat(#1376): the session manager tracks per-record ACP activity and exposes live handles"
```

---

### Task 2: Workbench current-session pointer and panel adoption

**Files:**
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/JIPipeDesktopProjectWorkbench.java` (pointer field + accessors near the ACP runtime block ~line 797; dispose clears it in the ACP teardown block ~line 1965)
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/ai/assistant/JIPipeDesktopAIAssistantPanel.java` (`openSession` publish + peek/adopt restructure ~lines 558-614; `adoptCurrentSession`, `onFrontTabActivated`, `hasCurrentSession`; dispose guard ~line 1013)
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/ai/assistant/JIPipeDesktopAcpPermissionPresenter.java` (`getAskSink()`)

**Interfaces:**
- Consumes: Task 1's `peekSession(String)`; the existing `registerPermissionSink()`, `showSessionList()`, `openSession(AcpSessionRecord)`.
- Produces (Tasks 4 and 5 consume):
  - `JIPipeDesktopProjectWorkbench.getCurrentAcpSessionRecord()` -> `AcpSessionRecord` or null (resolves the stored id against `getProject().getAiSessions()`; null clears the stored id lazily)
  - `JIPipeDesktopProjectWorkbench.setCurrentAcpSession(AcpSessionRecord)` (null clears)
  - `JIPipeDesktopAIAssistantPanel.adoptCurrentSession()` / `onFrontTabActivated()` / `hasCurrentSession()` -> boolean
  - `JIPipeDesktopAcpPermissionPresenter.getAskSink()` -> `AskSink` or null

- [ ] **Step 1: Workbench pointer**

Field `private volatile String currentAcpSessionId;` next to `acpAgentRuntime`. Methods (javadoc: the project's current agent session, published by any AI panel's open, adopted by panels on creation and front-tab activation; "back to session list" is a view action and does not clear it):

```java
public AcpSessionRecord getCurrentAcpSessionRecord() {
    String id = currentAcpSessionId;
    if (id == null || getProject() == null || getProject().getAiSessions() == null) {
        return null;
    }
    // getAiSessions() is a plain List<AcpSessionRecord> (JIPipeProject line 1067)
    AcpSessionRecord record = getProject().getAiSessions().stream()
            .filter(r -> id.equals(r.getId()))
            .findFirst().orElse(null);
    if (record == null) {
        currentAcpSessionId = null; // the record was deleted
    }
    return record;
}

public void setCurrentAcpSession(AcpSessionRecord record) {
    currentAcpSessionId = record != null ? record.getId() : null;
}
```

In the dispose block's ACP teardown (`if (acpAgentRuntime != null)`, ~line 1965): add `currentAcpSessionId = null;`.

- [ ] **Step 2: Panel publishes and adopts**

In `openSession(AcpSessionRecord record)`, after the null-check/showSessionList early return and `activeRecord = record;`: add `workbench.setCurrentAcpSession(record);` (idempotent when this panel is the adopter).

Restructure the middle of `openSession` - replace the block from `activeHandle.set(null); promptInFlight.set(false);` through `startOpenJob(record, generation);` with:

```java
activeHandle.set(null);
promptInFlight.set(false);
AcpSessionManager.AcpSession existing = ensureRuntime().getSessions().peekSession(record.getId());
boolean adopt = existing != null;
if (!adopt) {
    openCount.incrementAndGet();
}
chatUI.setBusySupplier(this::isBusy);
showCard(CARD_CHAT);
backToSessionListButton.setVisible(true);
chatUI.getChatLog().setEntries(transcriptEntries(record));
// (keep the existing empty-transcript guidance notice and the usage indicator lines here, unchanged)
if (adopt) {
    // Another AI panel (another document tab) already has this session open
    // on the shared runtime: adopt the live handle instead of re-opening
    // (re-opening would close the other panel's handle and restart the
    // restore ladder). No open job runs, so the busy state is untouched.
    openGeneration.incrementAndGet();
    authRetryUsed = false;
    activeHandle.set(existing);
    chatUI.setSessionControls(existing);
    updateActiveTitle(record, existing.getRestoreResult());
} else {
    updateActiveTitle(record, null);
    authRetryUsed = false;
    int generation = openGeneration.incrementAndGet();
    startOpenJob(record, generation);
}
```

New methods (public, EDT, javadoc per the spec's D2):

```java
public void adoptCurrentSession() {
    AcpSessionRecord current = workbench.getCurrentAcpSessionRecord();
    if (current == null || current == activeRecord) {
        return;
    }
    openSession(current);
}

public void onFrontTabActivated() {
    adoptCurrentSession();
    registerPermissionSink();
}

public boolean hasCurrentSession() {
    return workbench.getCurrentAcpSessionRecord() != null;
}
```

Creation-time adoption (spec D2): the last line of `initialize()` becomes

```java
sessionListPanel.refresh();
showCard(CARD_LIST);
adoptCurrentSession(); // a panel created after a session exists shows the conversation, not the list
```

Dispose guard (replace the unconditional null at ~line 1013):

```java
JIPipeDesktopAcpPermissionPresenter presenter = workbench.getAcpPermissionPresenter();
if (presenter != null && presenter.getAskSink() == this) {
    presenter.setAskSink(null);
}
```

- [ ] **Step 3: Presenter accessor**

`JIPipeDesktopAcpPermissionPresenter`:

```java
/** @return the current inline ask sink, or null when asks fall back to the dialog. */
public synchronized AskSink getAskSink() { // match the field's actual synchronization; a plain getter is fine if the field is volatile
    return askSink;
}
```

- [ ] **Step 4: Verify compile and suite spot**

Run: `mvn compile -pl jipipe-core -q` then `mvn test -pl jipipe-core -Dtest='AcpSessionManagerInMemoryTest' -q`
Expected: compile clean; tests pass. (Adoption/pointer flows are eyeball-verified by the owner: start a session in one tab, switch tabs, the same conversation shows; delete the session, the pointer degrades.)

- [ ] **Step 5: Commit**

```bash
git add jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/JIPipeDesktopProjectWorkbench.java \
  jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/ai/assistant/JIPipeDesktopAIAssistantPanel.java \
  jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/ai/assistant/JIPipeDesktopAcpPermissionPresenter.java
git commit -m "feat(#1376): the current agent session is project-wide and adopted by every AI panel"
```

---

### Task 3: The dock-reveal setting and its store page checkbox

**Files:**
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/plugins/ai/AIApplicationSettings.java`
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/settings/ai/JIPipeDesktopAISettingsStorePage.java` (the enable-AI checkbox block, ~line 160)

**Interfaces:**
- Produces (Task 4 consumes): `AIApplicationSettings.isShowAiDockForActiveSession()` / `setShowAiDockForActiveSession(boolean)`, parameter id `"show-ai-dock-for-active-session"`, default TRUE.

- [ ] **Step 1: Add the parameter pair**

Field `private boolean showAiDockForActiveSession = true;` plus the getter/setter pair annotated exactly like the existing `agent-terms-accepted` pair (`@SetJIPipeDocumentation(name = "Show AI dock for active session", description = "...")` + `@JIPipeParameter("show-ai-dock-for-active-session")` on both). Javadoc description: whether bringing an editor tab to the front reveals its AI dock when a session is active project-wide.

- [ ] **Step 2: Store page checkbox**

In `JIPipeDesktopAISettingsStorePage`, directly after the existing enable-AI checkbox block (~line 160-163, same binding pattern):

```java
JCheckBox showDock = new JCheckBox("Show AI dock when a session is active");
showDock.setSelected(AIApplicationSettings.getInstance().isShowAiDockForActiveSession());
showDock.addActionListener(e -> AIApplicationSettings.getInstance().setShowAiDockForActiveSession(showDock.isSelected()));
```

(Adapt the listener to the page's exact binding idiom - the enable-AI checkbox shows it.)

- [ ] **Step 3: Verify compile**

Run: `mvn compile -pl jipipe-core -q`
Expected: clean. (Checkbox rendering is eyeball-verified by the owner.)

- [ ] **Step 4: Commit**

```bash
git add jipipe-core/src/main/java/org/hkijena/jipipe/plugins/ai/AIApplicationSettings.java \
  jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/settings/ai/JIPipeDesktopAISettingsStorePage.java
git commit -m "feat(#1376): the AI dock reveal for active sessions is a setting, default on"
```

---

### Task 4: Front-tab activation wiring (adoption, sink routing, dock reveal)

**Files:**
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/JIPipeDesktopProjectWorkbench.java` (change listener where `documentTabPane` is created, ~line 507; new `onDocumentTabSelectionChanged()`)
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/grapheditor/flavors/pipeline/JIPipeDesktopPipelineGraphEditorUI.java` (accessor; field at line 116, panel created at line 324)
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/grapheditor/flavors/compartments/JIPipeDesktopCompartmentsGraphEditorUI.java` (accessor; field at line 109, panel created at line 220)
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/settings/JIPipeDesktopProjectOverviewUI.java` (accessor; field `aiAssistantPanel`, dock field `dockPanel` with an existing getter, line 171)

**Interfaces:**
- Consumes: Task 2's `adoptCurrentSession()` / `onFrontTabActivated()` / `hasCurrentSession()`; Task 3's `isShowAiDockForActiveSession()`; the existing `JIPipeDesktopDockPanel.activatePanel(String, boolean)`; `JIPipeDesktopGraphEditorUI.DOCK_AI_ASSISTANT`; `documentTabPane.getCurrentContent()`.
- Produces: `getAiAssistantPanel()` on all three UIs (returns the panel or null when AI was disabled at build time).

- [ ] **Step 1: Accessors on the three hosting UIs**

Each gets:

```java
public JIPipeDesktopAIAssistantPanel getAiAssistantPanel() {
    return aiAssistantPanel;
}
```

- [ ] **Step 2: Workbench tab-change listener**

In `initialize()` directly after `documentTabPane` is created:

```java
documentTabPane.getTabbedPane().addChangeListener(e -> onDocumentTabSelectionChanged());
```

New private method (EDT; javadoc: the front tab's AI panel adopts the current session and becomes the permission ask sink; a front tab without an AI panel detaches the sink so asks fall back to the floating dialog; the dock reveals when the setting is on and a session is current):

```java
private void onDocumentTabSelectionChanged() {
    Component content = documentTabPane.getCurrentContent();
    JIPipeDesktopAIAssistantPanel panel = null;
    JIPipeDesktopDockPanel dock = null;
    if (content instanceof JIPipeDesktopPipelineGraphEditorUI ui) {
        panel = ui.getAiAssistantPanel();
        dock = ui.getDockPanel();
    } else if (content instanceof JIPipeDesktopCompartmentsGraphEditorUI ui) {
        panel = ui.getAiAssistantPanel();
        dock = ui.getDockPanel();
    } else if (content instanceof JIPipeDesktopProjectOverviewUI ui) {
        panel = ui.getAiAssistantPanel();
        dock = ui.getDockPanel();
    }
    JIPipeDesktopAcpPermissionPresenter presenter = getAcpPermissionPresenter();
    if (panel == null) {
        if (presenter != null) {
            presenter.setAskSink(null);
        }
        return;
    }
    panel.onFrontTabActivated();
    if (dock != null
            && AIApplicationSettings.getInstance().isShowAiDockForActiveSession()
            && panel.hasCurrentSession()) {
        dock.activatePanel(JIPipeDesktopGraphEditorUI.DOCK_AI_ASSISTANT, true);
    }
}
```

Add the imports the workbench is missing (the three UI classes are partially imported already; `AIApplicationSettings` may be new here).

- [ ] **Step 3: Verify compile and suite spot**

Run: `mvn compile -pl jipipe-core -q` then `mvn test -pl jipipe-core -Dtest='AcpSessionManagerInMemoryTest' -q`
Expected: clean / pass. (Tab-switch flows are eyeball-verified: session started in Compartments, switch to Analysis, same conversation and the dock reveals; switch to a non-AI tab, a permission ask falls back to the dialog.)

- [ ] **Step 4: Commit**

```bash
git add jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/JIPipeDesktopProjectWorkbench.java \
  jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/grapheditor/flavors/pipeline/JIPipeDesktopPipelineGraphEditorUI.java \
  jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/grapheditor/flavors/compartments/JIPipeDesktopCompartmentsGraphEditorUI.java \
  jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/settings/JIPipeDesktopProjectOverviewUI.java
git commit -m "feat(#1376): front-tab activation adopts the current session, routes asks, reveals the dock"
```

---

### Task 5: ACP snapshot composer and the status overlay redesign

**Files:**
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/ai/assistant/JIPipeDesktopAcpPermissionPresenter.java` (`pendingAcpSessionIds()`)
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/JIPipeDesktopProjectWorkbench.java` (`getAcpActivitySnapshot()`)
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/commons/components/ai/statusbar/JIPipeDesktopAIStatusGraph.java` (ACP supplier, latest-status line, badge chips)
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/commons/components/ai/statusbar/JIPipeDesktopAIManager.java` (pass the supplier, ~line 84)
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/commons/components/ai/monitor/JIPipeDesktopAIMonitorOverviewPage.java` (pass the supplier, ~line 96)
- Test: `jipipe-core/src/test/java/org/hkijena/jipipe/desktop/commons/components/ai/statusbar/JIPipeDesktopAIStatusGraphTest.java` (create; tests the static selector only - no Swing)

**Interfaces:**
- Consumes: Task 1's `activitySnapshot(Set<String>)` and `AcpSessionActivity`/`AcpSessionActivityState`; the existing tracker read at graph line ~247 (`JIPipe.getInstance().getAiService()` -> `getLLMActivityTracker()`); the existing MCP status snapshot the graph already keeps from `STATUS_EVENTS`; `JIPipeAIServiceComponent.getEmbeddingModelStatus()` (`MicroserviceState`); the capability registry (`JIPipe.getCapabilities().getStatus("ai:acp-client")` - use the literal/constant `AutomationPlugin` registers).
- Produces: `JIPipeDesktopProjectWorkbench.getAcpActivitySnapshot()` -> `List<AcpSessionActivity>` (empty when the runtime was never created); `JIPipeDesktopAcpPermissionPresenter.pendingAcpSessionIds()` -> `Set<String>`; `JIPipeDesktopAIStatusGraph.setAcpActivitySupplier(Supplier<List<AcpSessionActivity>>)`.

- [ ] **Step 1: Presenter pending ids and the workbench composer**

```java
// JIPipeDesktopAcpPermissionPresenter
/** @return the ACP session ids that currently have pending permission asks. */
public Set<String> pendingAcpSessionIds() {
    return Set.copyOf(pendingBySession.keySet());
}
```

```java
// JIPipeDesktopProjectWorkbench (next to the ACP runtime block)
/**
 * The ACP activity snapshot for the status overlay: the session manager's
 * per-record states with pending permission asks upgraded to
 * AWAITING_PERMISSION. Empty when the runtime was never created (AI off or
 * no AI panel used yet); never null.
 */
public List<AcpSessionActivity> getAcpActivitySnapshot() {
    AcpAgentRuntime runtime = peekAcpAgentRuntime();
    if (runtime == null) {
        return List.of();
    }
    JIPipeDesktopAcpPermissionPresenter presenter = getAcpPermissionPresenter();
    Set<String> pending = presenter != null ? presenter.pendingAcpSessionIds() : Set.of();
    return runtime.getSessions().activitySnapshot(pending);
}
```

- [ ] **Step 2: Write the failing selector test**

Create `JIPipeDesktopAIStatusGraphTest` (headless; the selector is static and Swing-free):

```java
package org.hkijena.jipipe.desktop.commons.components.ai.statusbar;

import org.junit.jupiter.api.Test;
import java.util.List;
import static org.junit.jupiter.api.Assertions.assertEquals;

class JIPipeDesktopAIStatusGraphTest {

    @Test
    void emptyCandidatesYieldIdle() {
        assertEquals("AI idle", JIPipeDesktopAIStatusGraph.latestStatusLine(List.of()));
    }

    @Test
    void inProgressBeatsFinishedRegardlessOfRecency() {
        // finished entry newer than an in-progress one: the in-progress one wins
    }

    @Test
    void latestInProgressWins() {
        // two in-progress candidates: the larger recency timestamp wins
    }

    @Test
    void latestFinishedWinsWhenNothingIsInProgress() {
        // two finished candidates: the larger recency timestamp wins
    }
}
```

- [ ] **Step 3: Run the test to verify it fails**

Run: `mvn test -pl jipipe-core -Dtest='JIPipeDesktopAIStatusGraphTest' -q`
Expected: FAIL at compile time (`latestStatusLine` missing).

- [ ] **Step 4: Implement the overlay redesign in the graph**

- Candidate record + static selector (package-private static, javadoc: in-progress beats finished, latest recency wins, "AI idle" when empty):

```java
record StatusCandidate(boolean inProgress, long recencyMs, String text) {}

static String latestStatusLine(List<StatusCandidate> candidates) { ... }
```

- New supplier field `private Supplier<List<AcpSessionActivity>> acpActivitySupplier;` + `public void setAcpActivitySupplier(Supplier<List<AcpSessionActivity>> supplier)` (null-safe: null supplier or null list = no ACP candidates).
- Line 1 rework: build candidates from the existing tracker read (in-progress = current phase != Idle, recency = the phase's start ms, text = the existing phase format) and from the ACP snapshot (OPENING/WORKING/AWAITING_PERMISSION are in-progress with recency = lastActivityMs and the spec's wording "ACP <agent>: working", "ACP <agent>: working: <tool>", "ACP <agent>: awaiting your answer"; IDLE is a finished candidate "ACP <agent>: idle"); render `latestStatusLine(candidates)` where the old phase line went.
- Line 2 rework: replace the MCP text line with measured badge chips in fixed order LLM, MCP, ACP, painted in `paintComponent` (rounded rect border, theme colors, chip width = measured label width + fixed padding, height = font height + padding):
  - LLM: shown when `aiService != null` and `getEmbeddingModelStatus()` is Ready or Loading; active highlight while the tracker's current phase is Embedding.
  - MCP: shown for the existing STATUS_EVENTS states other than off (starting / ready / paused); active highlight while the tracker's current phase is ToolCall.
  - ACP: shown when the `ai:acp-client` capability status resolves AVAILABLE; active highlight when the snapshot has any entry whose state is not IDLE.
- The timeline rows and legend are unchanged.

- [ ] **Step 5: Wire the suppliers**

`JIPipeDesktopAIManager` (~line 84, after constructing the graph):

```java
aiStatusGraph.setAcpActivitySupplier(() -> getDesktopProjectWorkbench().getAcpActivitySnapshot());
```

`JIPipeDesktopAIMonitorOverviewPage` (~line 96): same call guarded by `getDesktopWorkbench() instanceof JIPipeDesktopProjectWorkbench projectWorkbench` (no supplier for a non-project workbench).

- [ ] **Step 6: Run tests and compile**

Run: `mvn test -pl jipipe-core -Dtest='JIPipeDesktopAIStatusGraphTest,AcpSessionManagerInMemoryTest' -q` then `mvn compile -pl jipipe-core -q`
Expected: PASS / clean. (Overlay rendering, badge states, and line wording are eyeball-verified by the owner.)

- [ ] **Step 7: Commit**

```bash
git add jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/ai/assistant/JIPipeDesktopAcpPermissionPresenter.java \
  jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/JIPipeDesktopProjectWorkbench.java \
  jipipe-core/src/main/java/org/hkijena/jipipe/desktop/commons/components/ai/statusbar/JIPipeDesktopAIStatusGraph.java \
  jipipe-core/src/main/java/org/hkijena/jipipe/desktop/commons/components/ai/statusbar/JIPipeDesktopAIManager.java \
  jipipe-core/src/main/java/org/hkijena/jipipe/desktop/commons/components/ai/monitor/JIPipeDesktopAIMonitorOverviewPage.java \
  jipipe-core/src/test/java/org/hkijena/jipipe/desktop/commons/components/ai/statusbar/JIPipeDesktopAIStatusGraphTest.java
git commit -m "feat(#1376): the AI status overlay shows the latest ACP status and feature badges"
```

---

### Task 6: Full suite and cleanup

**Files:** none new.

- [ ] **Step 1: Full suite**

Run: `mvn test -pl jipipe-core 2>&1 | grep -E "Tests run: [0-9]+, Failures.*Skipped: [0-9]+$|BUILD SUCCESS|BUILD FAILURE" | tail -3`
Expected: BUILD SUCCESS, 0 failures, 0 errors.

- [ ] **Step 2: Cross-module compile**

Run: `mvn compile -pl jipipe-core,jipipe-launcher -q`
Expected: clean (no launcher code depends on the changed signatures, but verify).

- [ ] **Step 3: Commit any stragglers**

If the working tree is clean, skip. Otherwise commit with `fix(#1376): ...`.
