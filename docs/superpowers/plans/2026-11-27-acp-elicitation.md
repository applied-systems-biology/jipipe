# ACP Form Elicitation Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Make agents' `elicitation/create` requests reach the user as a form card and return `accept`/`decline`/`cancel`, so OpenCode's `question` tool (and any other ACP agent's structured question) works instead of failing with "The user dismissed this question".

**Architecture:** Mirror the existing permission flow exactly: an engine-level presenter interface plus a bridge that turns the async presenter into the SDK's synchronous handler (latch, 300 s bound, fail-closed `cancel`), wired through `AcpConnectionManager` into every connection; a desktop presenter that renders inline in the AI panel or in a fallback dialog; a dedicated form card that renders the restricted JSON Schema with Submit/Decline/Discard mapped to the three distinct ACP actions.

**Tech Stack:** Java 21, ACP SDK `com.agentclientprotocol:acp-core:0.81.0` (already a dependency), Swing/FlatLaf, Jackson (SDK-internal), JUnit 5.

**Spec:** `docs/superpowers/specs/` has no elicitation spec; the normative source is the ACP elicitation RFD (`agent-client-protocol/docs/rfds/elicitation.mdx`, status Completed 2026-07-22) and the SDK javadoc in `AcpSchema.CreateElicitationRequest` / `CreateElicitationResponse` / `ElicitationSchema`. The design decisions are recorded in this plan.

## Global Constraints

- **No em dashes or en dashes** in code, Javadoc, comments or user-facing strings (AGENTS.md).
- **`api/acp` stays Swing-free.** The presenter interface and the bridge may not reference any `javax.swing` type; the desktop presenter lives in `desktop/app/ai/assistant`.
- **Do not test trivial things and do not write Swing structure tests** (AGENTS.md test policy). Engine-level tests only: bridge contract, response mapping, routing/cancel contract.
- **Never assume text sizes.** The form card measures text via `preferredSize`/layout; no `setPreferredSize` on text-bearing labels.
- Registration-style identifiers are string literals; nothing here introduces a persisted ID.
- The three ACP actions are distinct on the wire: `accept` (with content), `decline`, `cancel`. Never collapse them.
- Do not advertise URL-mode elicitation. `ElicitationCapabilities.formOnly()` stays; URL requests are refused by the SDK with `-32602`.
- Build/test command: `mvn -q -pl jipipe-core test -Dtest=<TestClass> -o` (offline works in this repo), full module compile: `mvn -q -pl jipipe-core compile`.

## Review Focus

- **A background session's question** (a second AI session is running while the user reads another one): the request must never be auto-answered just because no panel currently displays it. It falls back to a dialog, and stays pending until the user acts.
- **User closes/dismisses the card without choosing** (Escape, window close, workbench teardown): must answer `cancel`, never `accept` or `decline`, and the agent must resume or end the turn rather than hang.
- **Schema features we do not render** (`pattern`, `format`, unknown property types, `anyOf`/`oneOf` shapes we do not recognise): must not crash and must not send an answer that violates the schema; unknown types are preserved and excluded from rendering, required-but-unrenderable fields force `decline` with a visible explanation instead of a malformed `accept`.
- **Required fields left empty / out of range** (min/max, minLength/maxLength, minItems/maxItems): Submit stays disabled with an inline reason; no invalid `accept` is ever sent.
- **Agent dies mid-question** (transport terminated while the form is open): the pending request must be released (cancel) so the card disappears and no latch leaks.

---

### Task 1: Engine presenter interface and synchronous bridge

**Files:**
- Create: `jipipe-core/src/main/java/org/hkijena/jipipe/api/acp/AcpElicitationPresenter.java`
- Create: `jipipe-core/src/main/java/org/hkijena/jipipe/api/acp/AcpElicitationBridge.java`
- Test: `jipipe-core/src/test/java/org/hkijena/jipipe/api/acp/AcpElicitationBridgeTest.java`

**Interfaces:**
- Consumes: `AcpSchema.CreateElicitationRequest`, `AcpSchema.CreateElicitationResponse` (SDK).
- Produces:
  - `interface AcpElicitationPresenter { void elicit(String sessionId, AcpSchema.CreateElicitationRequest request, Consumer<AcpSchema.CreateElicitationResponse> answer); void cancelAll(String sessionId); }`
  - `final class AcpElicitationBridge { AcpElicitationBridge(AcpElicitationPresenter presenter); AcpSchema.CreateElicitationResponse handle(AcpSchema.CreateElicitationRequest request); static AcpSchema.CreateElicitationResponse accepted(Map<String,Object> content); static AcpSchema.CreateElicitationResponse declined(); static AcpSchema.CreateElicitationResponse cancelled(); }`

- [ ] **Step 1: Write the failing test**

`AcpElicitationBridgeTest` (engine-level, no Swing), mirroring `AcpPermissionPresenterBridgeTest`:

```java
package org.hkijena.jipipe.api.acp;

import com.agentclientprotocol.sdk.spec.AcpSchema;
import com.agentclientprotocol.sdk.spec.AcpSchema.CreateElicitationRequest;
import com.agentclientprotocol.sdk.spec.AcpSchema.CreateElicitationResponse;
import com.agentclientprotocol.sdk.spec.AcpSchema.ElicitationAction;
import com.agentclientprotocol.sdk.spec.AcpSchema.ElicitationSchema;
import com.agentclientprotocol.sdk.spec.AcpSchema.StringPropertySchema;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;

class AcpElicitationBridgeTest {

    private static CreateElicitationRequest request(String sessionId) {
        ElicitationSchema schema = new ElicitationSchema(
                Map.of("strategy", new StringPropertySchema("string", "Strategy", null, "balanced",
                        null, null, null, null, null, null, null)),
                List.of("strategy"));
        return CreateElicitationRequest.form(sessionId, "Which strategy?", schema);
    }

    private static final class FakePresenter implements AcpElicitationPresenter {
        final AtomicReference<Consumer<CreateElicitationResponse>> answer = new AtomicReference<>();
        volatile boolean throwOnElicit;
        volatile String lastSessionId;

        @Override
        public void elicit(String sessionId, CreateElicitationRequest request,
                           Consumer<CreateElicitationResponse> answer) {
            this.lastSessionId = sessionId;
            this.answer.set(answer);
            if (throwOnElicit) {
                throw new IllegalStateException("presenter exploded");
            }
        }

        @Override
        public void cancelAll(String sessionId) {
            Consumer<CreateElicitationResponse> consumer = answer.get();
            if (consumer != null) {
                consumer.accept(AcpElicitationBridge.cancelled());
            }
        }
    }

    // The handler blocks until answered: every delivery test answers from the
    // fake presenter after the calling thread has entered handle().
    @Test
    void acceptCarriesTheSubmittedContent() throws Exception {
        FakePresenter presenter = new FakePresenter();
        AcpElicitationBridge bridge = new AcpElicitationBridge(presenter);
        AtomicReference<CreateElicitationResponse> result = new AtomicReference<>();
        Thread caller = new Thread(() -> result.set(bridge.handle(request("s1"))));
        caller.start();
        awaitConsumer(presenter);
        presenter.answer.get().accept(AcpElicitationBridge.accepted(Map.of("strategy", "balanced")));
        caller.join(5_000);
        assertEquals(ElicitationAction.ACCEPT, result.get().action());
        assertEquals(Map.of("strategy", "balanced"), result.get().content());
        assertEquals("s1", presenter.lastSessionId);
    }

    @Test
    void declineAndCancelStayDistinct() throws Exception {
        for (CreateElicitationResponse answer : List.of(AcpElicitationBridge.declined(),
                AcpElicitationBridge.cancelled())) {
            FakePresenter presenter = new FakePresenter();
            AtomicReference<CreateElicitationResponse> result = new AtomicReference<>();
            Thread caller = new Thread(() -> result.set(new AcpElicitationBridge(presenter).handle(request("s2"))));
            caller.start();
            awaitConsumer(presenter);
            presenter.answer.get().accept(answer);
            caller.join(5_000);
            assertEquals(answer.action(), result.get().action());
            assertNull(result.get().content());
        }
    }

    @Test
    void throwingPresenterFailsClosedToCancel() {
        FakePresenter presenter = new FakePresenter();
        presenter.throwOnElicit = true;
        CreateElicitationResponse response = new AcpElicitationBridge(presenter).handle(request("s3"));
        assertEquals(ElicitationAction.CANCEL, response.action());
    }

    @Test
    void nullAnswerFromPresenterIsIgnoredAndTimesOutToCancel() {
        // use the package-visible seam constructor with a tiny bound
        FakePresenter presenter = new FakePresenter();
        AcpElicitationBridge bridge = new AcpElicitationBridge(presenter, 50L);
        AtomicReference<CreateElicitationResponse> result = new AtomicReference<>();
        Thread caller = new Thread(() -> result.set(bridge.handle(request("s4"))));
        caller.start();
        awaitConsumer(presenter);
        presenter.answer.get().accept(null);
        joinQuietly(caller, 5_000);
        assertEquals(ElicitationAction.CANCEL, result.get().action());
    }

    @Test
    void secondAnswerIsIgnoredFirstWins() throws Exception {
        FakePresenter presenter = new FakePresenter();
        AtomicReference<CreateElicitationResponse> result = new AtomicReference<>();
        Thread caller = new Thread(() -> result.set(new AcpElicitationBridge(presenter).handle(request("s5"))));
        caller.start();
        awaitConsumer(presenter);
        presenter.answer.get().accept(AcpElicitationBridge.declined());
        presenter.answer.get().accept(AcpElicitationBridge.accepted(Map.of("strategy", "x")));
        caller.join(5_000);
        assertEquals(ElicitationAction.DECLINE, result.get().action());
    }

    @Test
    void nullRequestSessionIsAnsweredCancelWithoutAsking() {
        FakePresenter presenter = new FakePresenter();
        ElicitationSchema schema = new ElicitationSchema(Map.of(), null);
        CreateElicitationResponse response = new AcpElicitationBridge(presenter)
                .handle(CreateElicitationRequest.form(null, "no session", schema));
        assertEquals(ElicitationAction.CANCEL, response.action());
        assertNull(presenter.answer.get());
    }

    private static void awaitConsumer(FakePresenter presenter) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 5_000;
        while (presenter.answer.get() == null && System.currentTimeMillis() < deadline) {
            Thread.sleep(5);
        }
        assertNotNull(presenter.answer.get(), "presenter was not called");
    }

    private static void joinQuietly(Thread thread, long millis) {
        try {
            thread.join(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `mvn -q -pl jipipe-core test -Dtest=AcpElicitationBridgeTest -o`
Expected: compile failure, `AcpElicitationBridge` / `AcpElicitationPresenter` do not exist.

- [ ] **Step 3: Implement the interface and the bridge**

`AcpElicitationPresenter`: Javadoc states the contract precisely (called on the SDK delivery thread, implementor owns the EDT hop, must answer exactly once, `cancelAll` answers every pending request of the session with `cancel`, a null `sessionId` is answered `cancel` by the bridge without asking).

`AcpElicitationBridge`: copy the structure of `AcpPermissionBridge` (`CountDownLatch`, `AtomicReference`, `AtomicBoolean answered`, `DEFAULT_ASK_TIMEOUT_MILLIS = 300_000L`, package-visible `(presenter, timeoutMillis)` seam). `handle`:

```java
public AcpSchema.CreateElicitationResponse handle(AcpSchema.CreateElicitationRequest request) {
    if (request == null || request.sessionId() == null || request.sessionId().isBlank()) {
        return cancelled();
    }
    CountDownLatch latch = new CountDownLatch(1);
    AtomicReference<AcpSchema.CreateElicitationResponse> answer = new AtomicReference<>();
    AtomicBoolean answered = new AtomicBoolean(false);
    try {
        presenter.elicit(request.sessionId(), request, response -> {
            if (response != null && answered.compareAndSet(false, true)) {
                answer.set(response);
                latch.countDown();
            }
        });
    } catch (Throwable e) {
        logger.warn("ACP elicitation presenter failed to present; cancelling: {}", e.toString(), e);
        return cancelled();
    }
    boolean completed;
    try {
        completed = latch.await(askTimeoutMillis, TimeUnit.MILLISECONDS);
    } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        completed = false;
    }
    if (!completed) {
        logger.warn("ACP elicitation for session {} was not answered within {} ms; cancelling",
                request.sessionId(), askTimeoutMillis);
    }
    AcpSchema.CreateElicitationResponse captured = answer.get();
    return captured != null ? captured : cancelled();
}
```

Static helpers delegate to the SDK factories (`CreateElicitationResponse.accept(content)`, `.decline()`, `.cancel()`).

- [ ] **Step 4: Run test to verify it passes**

Run: `mvn -q -pl jipipe-core test -Dtest=AcpElicitationBridgeTest -o`
Expected: six tests pass.

- [ ] **Step 5: Commit**

```bash
git add jipipe-core/src/main/java/org/hkijena/jipipe/api/acp/AcpElicitationPresenter.java \
        jipipe-core/src/main/java/org/hkijena/jipipe/api/acp/AcpElicitationBridge.java \
        jipipe-core/src/test/java/org/hkijena/jipipe/api/acp/AcpElicitationBridgeTest.java
git commit -m "feat(#1376): ACP elicitation presenter contract and synchronous bridge"
```

---

### Task 2: Wire the bridge into connections, sessions and cancellation

**Files:**
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/api/acp/AcpConnection.java` (replace the stub at ~line 344-352; add `setElicitationHandler`)
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/api/acp/AcpConnectionManager.java` (`setElicitationPresenter`, `cancelElicitations`, install into live connections, cancel on connection death)
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/api/acp/AcpSessionManager.java` (call `cancelElicitations` next to `cancelAsks` at line ~1121)
- Test: `jipipe-core/src/test/java/org/hkijena/jipipe/api/acp/AcpElicitationWiringTest.java`

**Interfaces:**
- Consumes: `AcpElicitationPresenter`, `AcpElicitationBridge` (Task 1).
- Produces: `AcpConnection.setElicitationHandler(AcpElicitationBridge bridge)` (null reverts to fail-closed cancel), `AcpConnectionManager.setElicitationPresenter(AcpElicitationPresenter)`, `AcpConnectionManager.cancelElicitations(String sessionId)`.

- [ ] **Step 1: Write the failing test**

`AcpElicitationWiringTest` (engine-level; no transport, call the handler directly):

```java
package org.hkijena.jipipe.api.acp;

// Build a bare AcpConnection via its package-visible constructor with a stub transport is
// not needed: assert the wiring seam only.
class AcpElicitationWiringTest {

    @Test
    void noPresenterIsFailClosedCancel() {
        AcpConnectionManager manager = new AcpConnectionManager(/* existing test constructor args */);
        // with no presenter set, cancelElicitations is a no-op and never throws
        assertDoesNotThrow(() -> manager.cancelElicitations("s1"));
    }

    @Test
    void connectionWithoutHandlerAnswersCancelNotDecline() {
        FakeConnection connection = new FakeConnection();
        connection.setElicitationHandler(null);
        AcpSchema.CreateElicitationResponse response = connection.handleElicitationForTest(request("s1"));
        assertEquals(AcpSchema.ElicitationAction.CANCEL, response.action());
    }

    @Test
    void connectionWithBridgeRoutesToPresenter() { /* answer via the fake presenter, assert ACCEPT content */ }

    @Test
    void handlerThrowingIsAnsweredCancel() { /* bridge whose presenter throws; assert CANCEL, no exception escapes */ }

    @Test
    void sessionCloseCancelsPendingElicitations() { /* AcpSessionManager.cancelAsks path also calls cancelElicitations */ }
}
```

Fill the two sketched bodies from the real signatures found at implementation time (`AcpConnectionManagerTest` already shows how the manager is constructed in tests; reuse that setup). The load-bearing assertions are: **cancel, not decline**, when no presenter answers; and **no exception escapes** the handler.

- [ ] **Step 2: Run test to verify it fails**

Run: `mvn -q -pl jipipe-core test -Dtest=AcpElicitationWiringTest -o`
Expected: compile failure (`setElicitationPresenter` / `cancelElicitations` missing); after adding the stubs, the "cancel not decline" test must fail against today's `decline()` stub.

- [ ] **Step 3: Implement**

`AcpConnection`:

```java
/** Answers elicitation requests; null answers every request with cancel (fail-closed). */
private volatile AcpElicitationBridge elicitationBridge;

public void setElicitationHandler(AcpElicitationBridge bridge) { this.elicitationBridge = bridge; }

private AcpSchema.CreateElicitationResponse handleCreateElicitation(AcpSchema.CreateElicitationRequest request) {
    AcpElicitationBridge bridge = elicitationBridge;
    if (bridge == null) {
        return AcpElicitationBridge.cancelled();
    }
    try {
        AcpSchema.CreateElicitationResponse response = bridge.handle(request);
        return response != null ? response : AcpElicitationBridge.cancelled();
    } catch (Throwable e) {
        logger.warn("Elicitation handler for connection '{}' failed, cancelling: {}", launchConfigId, e.toString(), e);
        return AcpElicitationBridge.cancelled();
    }
}
```

Delete the old stub body and its Javadoc ("the form UI is not wired in yet (task 13)"). `setPermissionHandler` gets a sibling `setElicitationHandler`, and `buildClient()` keeps `.createElicitationHandler(this::handleCreateElicitation)` unchanged. Add a package-visible `handleElicitationForTest(request)` test seam (calls `handleCreateElicitation` directly) so wiring is testable without a transport.

`AcpConnectionManager`: add `private volatile AcpElicitationPresenter elicitationPresenter;` plus `private final AtomicReference<AcpElicitationBridge> elicitationBridge = new AtomicReference<>();`, and mirror `setPermissionPresenter`/`cancelAsks`/`installPermissionHandler` exactly:

```java
public void setElicitationPresenter(AcpElicitationPresenter presenter) {
    this.elicitationPresenter = presenter;
    this.elicitationBridge.set(presenter == null ? null : new AcpElicitationBridge(presenter));
    for (AcpConnection connection : List.copyOf(connections.values())) {
        installElicitationHandler(connection);
    }
}

public void cancelElicitations(String sessionId) {
    AcpElicitationPresenter presenter = this.elicitationPresenter;
    if (presenter != null && sessionId != null) {
        presenter.cancelAll(sessionId);
    }
}
```

Call `installElicitationHandler(connection)` next to `installPermissionHandler(connection)` in the connection creation path, and add `cancelElicitations(sessionId)` to the connection-death cleanup so a dead agent releases open forms.

`AcpSessionManager` line ~1121: after `connections.cancelAsks(sessionId);` add `connections.cancelElicitations(sessionId);` and extend the class Javadoc paragraph on cancel semantics.

- [ ] **Step 4: Run the tests**

Run: `mvn -q -pl jipipe-core test -Dtest='AcpElicitationWiringTest,AcpConnectionManagerTest,AcpSessionManagerInMemoryTest' -o`
Expected: all pass; no existing permission tests regress.

- [ ] **Step 5: Commit**

```bash
git add jipipe-core/src/main/java/org/hkijena/jipipe/api/acp/AcpConnection.java \
        jipipe-core/src/main/java/org/hkijena/jipipe/api/acp/AcpConnectionManager.java \
        jipipe-core/src/main/java/org/hkijena/jipipe/api/acp/AcpSessionManager.java \
        jipipe-core/src/test/java/org/hkijena/jipipe/api/acp/AcpElicitationWiringTest.java
git commit -m "feat(#1376): route ACP elicitation/create to a presenter instead of declining"
```

---

### Task 3: Schema-driven answer mapping (pure, engine-level)

**Files:**
- Create: `jipipe-core/src/main/java/org/hkijena/jipipe/api/acp/AcpElicitationForm.java`
- Test: `jipipe-core/src/test/java/org/hkijena/jipipe/api/acp/AcpElicitationFormTest.java`

**Interfaces:**
- Consumes: `AcpSchema.ElicitationSchema`, `ElicitationPropertySchema` variants (`StringPropertySchema` incl. `enum`/`oneOf`, `NumberPropertySchema`, `IntegerPropertySchema`, `BooleanPropertySchema`, `MultiSelectPropertySchema`, `UnknownElicitationPropertySchema`).
- Produces:
  - `record AcpElicitationField(String name, String title, String description, Kind kind, List<String> choices, List<String> choiceLabels, Object defaultValue, boolean required, boolean renderable)`
  - `final class AcpElicitationForm { static AcpElicitationForm of(AcpSchema.ElicitationSchema schema); List<AcpElicitationField> fields(); List<String> requiredUnrenderableFields(); boolean isSubmittable(Map<String,Object> raw); Map<String,Object> validate(Map<String,Object> raw); }` where `validate` either returns the typed content map (String/Boolean/Long/Double/List<String>) or throws `IllegalArgumentException` with a user-facing message naming the field.

- [ ] **Step 1: Write the failing test** (`AcpElicitationFormTest`)

Pin, at minimum:
- a `oneOf` single select yields `Kind.SINGLE_CHOICE` with labels from `title` and values from `const`, default pre-selected;
- an `enum`-only string yields choices with label == value;
- a plain string yields `Kind.TEXT`;
- a free-text value that meets `minLength`/`maxLength` validates to a `String`; an empty required field is rejected with a message containing the field title;
- `integer` accepts `"42"` and produces `Long 42`; `"4.2"` is rejected; out-of-`minimum` is rejected;
- `boolean` produces a `Boolean`;
- a multi select produces `List<String>` and respects `minItems`;
- an `UnknownElicitationPropertySchema` is `renderable == false` and, when required, appears in `requiredUnrenderableFields()` so the presenter must decline;
- a `pattern` on a plain string is validated with a bounded regex (`Pattern.compile` inside a `try` and a length cap; pathological patterns fail the field, never hang).

- [ ] **Step 2: Run to verify failure** - `mvn -q -pl jipipe-core test -Dtest=AcpElicitationFormTest -o`, expected compile failure.

- [ ] **Step 3: Implement** `AcpElicitationForm` as a pure mapper plus validator. Rendering decisions live here, not in the card, so the card only lays out widgets. Pattern evaluation: `if (pattern.length() > 512) reject; try { Pattern p = Pattern.compile(pattern); ... } catch (PatternSyntaxException e) { reject }`.

- [ ] **Step 4: Run to verify pass** - same command, all green.

- [ ] **Step 5: Commit** - `feat(#1376): map ACP elicitation JSON schema to validated form answers`.

---

### Task 4: Desktop elicitation presenter and form card

**Files:**
- Create: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/ai/assistant/JIPipeDesktopAcpElicitationPresenter.java`
- Create: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/ai/assistant/JIPipeDesktopAcpElicitationCard.java`
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/JIPipeDesktopProjectWorkbench.java` (create the presenter beside `acpPermissionPresenter` in `getAcpAgentRuntime()`, wire with `setElicitationPresenter`, expose `getAcpElicitationPresenter()`, dispose it in teardown)
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/ai/assistant/JIPipeDesktopAIAssistantPanel.java` (implement the same `AskSink`-style inline routing for elicitations; detach/attach with the panel like the permission sink)
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/JIPipeDesktopProjectWorkbench.java` (`getAcpActivitySnapshot`: a pending elicitation counts as `AWAITING_PERMISSION`-class activity, same set)

**Interfaces:**
- Consumes: `AcpElicitationPresenter`, `AcpElicitationForm`, `AcpElicitationField` (Tasks 1, 3); `JIPipeDesktopAcpChatUI.showPermissionCard(JComponent)` / `clearPermissionCard()`.
- Produces: `JIPipeDesktopAcpElicitationPresenter implements AcpElicitationPresenter` with `setAskSink(Sink sink)` and `Set<String> pendingAcpSessionIds()`; `JIPipeDesktopAcpElicitationCard(CreateElicitationRequest request, AcpElicitationForm form, Consumer<Map<String,Object>> accept, Runnable decline, Runnable cancel)`.

- [ ] **Step 1: Implement the card** (Swing, no unit test per the project test policy; the user verifies by eye)

Layout mirrors `JIPipeDesktopAcpPermissionCard`: header with the question icon and "Question" title, the request `message` as bold heading, one row per renderable field (title, description, widget, inline validation reason), footer with **Discard** left (`cancel`), **Decline** and **Submit** right (Submit primary, enabled only when `form.validate(currentValues)` succeeds). Fields: text -> `JTextField` (or `JTextArea` for long descriptions), single choice -> radio rows, multi choice -> checkboxes, boolean -> checkbox, number/integer -> `JFormattedTextField`. If `requiredUnrenderableFields()` is non-empty, disable Submit, show a muted line naming them and instructing Decline, so an invalid accept can never be sent. All sizes come from layout/`preferredSize`; the dialog wrapper (below) is sized proportionally to the window, never from measured text.

- [ ] **Step 2: Implement the presenter**

Mirror `JIPipeDesktopAcpPermissionPresenter` structurally: a `PendingElicitation` per request registered in `pendingBySession`, answered exactly once (AtomicBoolean), presented on the EDT via the sink when the sink's displayed record matches `request.sessionId()`, otherwise in a non-modal `JDialog` anchored to the workbench window. **The dialog's close handler answers `cancel`; the card's Decline answers `decline`; the card's Submit answers `accept(content)`.** On the first answer, `chatUI.clearPermissionCard()` (via the sink) and dispose the dialog. `cancelAll(sessionId)` answers every pending elicitation of the session with `cancel` and revokes the inline card. `dispose()` (workbench teardown) cancels everything. A presenter-side failure to present must still answer `cancel` (never leave the latch to the timeout silently).

- [ ] **Step 3: Wire the workbench and panel**

In `getAcpAgentRuntime()`, right after the permission presenter wiring:

```java
acpElicitationPresenter = new JIPipeDesktopAcpElicitationPresenter(this);
acpAgentRuntime.getConnections().setElicitationPresenter(acpElicitationPresenter);
```

In `JIPipeDesktopAIAssistantPanel`, beside the existing `presenter.setAskSink(this)` calls at lines ~280, ~1153 and ~1169, do the same for the elicitation presenter. The panel's sink `tryPresent` reuses the same rule: adopt only when `record.getAgentSideSessionId().equals(request.sessionId())`; otherwise return false so the dialog fallback takes it (this is the Review Focus case "a background session's question").

In `getAcpActivitySnapshot`, union `presenter.pendingAcpSessionIds()` from the elicitation presenter with the permission one.

- [ ] **Step 4: Compile and run the AI assistant panel**

Run: `mvn -q -pl jipipe-core -am compile -o`
Expected: clean compile. Then start the desktop app, open the project whose agent is OpenCode, and ask the agent something that triggers its `question` tool (for example: "Before building anything, ask me which histogram type I want"). Expected: a Question card appears in the chat with the agent's options, Submit is enabled by default, and after Submit the agent's turn continues (no "The user dismissed this question").

- [ ] **Step 5: Commit** - `feat(#1376): render ACP elicitation questions as a form card in the AI panel`.

---

### Task 5: Transcript notice and end-to-end repro

**Files:**
- Modify: `jipipe-core/src/main/java/org/hkijena/jipipe/desktop/app/ai/assistant/JIPipeDesktopAIAssistantPanel.java` (append a NOTICE transcript line when an elicitation ends: `accept` -> "Question answered", `decline` -> "Question declined", `cancel` -> "Question cancelled (no answer sent)"; these are UI-side `appendUiEntry(JIPipeDesktopAcpEntryType.NOTICE, ...)` calls so they persist in the transcript export)
- Test: none (Swing text only); verify by eye in the running app.

- [ ] **Step 1:** Add the three notices at the presenter's answer points (the presenter calls a panel callback after answering).
- [ ] **Step 2:** Re-run the manual repro from Task 4 Step 4 three times: Submit, Decline, Discard. Expected: the agent sees accept with the chosen value, decline, and cancel respectively; the transcript shows the matching notice.
- [ ] **Step 3:** Commit - `feat(#1376): report elicitation outcomes in the transcript`.

---

## Execution notes

- Tasks 1, 2, 3 are engine-level and independent enough to run in order with one reviewer gate; Task 4 depends on 1 and 3; Task 5 on 4.
- The deep-scan findings run alongside; any BREAKING finding reachable from the ACP path gets its own task before Task 4 is considered done.