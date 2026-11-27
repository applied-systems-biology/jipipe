package org.hkijena.jipipe.api.acp;

import com.agentclientprotocol.sdk.spec.AcpSchema;
import com.agentclientprotocol.sdk.spec.AcpSchema.PermissionOption;
import com.agentclientprotocol.sdk.spec.AcpSchema.PermissionOptionKind;
import com.agentclientprotocol.sdk.spec.AcpSchema.PermissionSelected;
import com.agentclientprotocol.sdk.spec.AcpSchema.RequestPermissionResponse;
import com.agentclientprotocol.sdk.spec.AcpSchema.ToolCallUpdate;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Engine-level tests for the ACP permission bridge (task 13): the adapter that
 * turns the ASYNC {@link AcpPermissionPresenter} into the SDK's SYNCHRONOUS
 * permission handler. No Swing: a fake presenter stands in for the desktop UI.
 */
class AcpPermissionPresenterBridgeTest {

    // ==================== grantKind (the brief's verbatim test) ====================

    @Test
    void allowAlwaysMapsToGrantAndRejectToDeny() {
        assertEquals("allow", AcpPermissionPresenter.grantKind(PermissionOptionKind.ALLOW_ALWAYS));
        assertEquals("deny", AcpPermissionPresenter.grantKind(PermissionOptionKind.REJECT_ALWAYS));
        assertNull(AcpPermissionPresenter.grantKind(PermissionOptionKind.ALLOW_ONCE));
    }

    @Test
    void grantKindIsFailClosedForNullAndOnceKinds() {
        assertNull(AcpPermissionPresenter.grantKind(null));
        assertNull(AcpPermissionPresenter.grantKind(PermissionOptionKind.REJECT_ONCE));
    }

    // ==================== the bridged handler ====================

    private static AcpSchema.RequestPermissionRequest request(String sessionId, String optionId) {
        ToolCallUpdate toolCall = new ToolCallUpdate("tc-1", "Run tool",
                AcpSchema.ToolKind.EXECUTE, AcpSchema.ToolCallStatus.PENDING);
        List<PermissionOption> options = List.of(
                new PermissionOption(optionId, "Allow always", PermissionOptionKind.ALLOW_ALWAYS));
        return new AcpSchema.RequestPermissionRequest(sessionId, toolCall, options);
    }

    private static RequestPermissionResponse cancelled() {
        return new RequestPermissionResponse(new AcpSchema.PermissionCancelled());
    }

    /**
     * A fake presenter: records the answer consumer handed to it by the bridge
     * and (in the cancel path) invokes it with a cancelled outcome, exactly the
     * contract the desktop presenter honours when a session closes.
     */
    private static final class FakePresenter implements AcpPermissionPresenter {
        final java.util.concurrent.CopyOnWriteArrayList<String> cancelledSessions =
                new java.util.concurrent.CopyOnWriteArrayList<>();
        final AtomicReference<Consumer<RequestPermissionResponse>> answerConsumer = new AtomicReference<>();
        volatile boolean throwOnAsk;

        @Override
        public void askPermission(String sessionId, ToolCallUpdate toolCall,
                                  List<PermissionOption> options, java.util.Map<String, Object> meta,
                                  Consumer<RequestPermissionResponse> answer) {
            this.answerConsumer.set(answer);
            if (throwOnAsk) {
                throw new IllegalStateException("presenter exploded");
            }
        }

        @Override
        public void cancelAll(String sessionId) {
            this.cancelledSessions.add(sessionId);
            Consumer<RequestPermissionResponse> answer = answerConsumer.get();
            if (answer != null) {
                answer.accept(cancelled());
            }
        }
    }

    /**
     * A handler invocation on a background thread, returned so the caller can
     * drive the presenter (answer / cancel) while it is still in flight, then
     * await the response.
     */
    private record Running(AtomicReference<RequestPermissionResponse> out, CountDownLatch done) {
        RequestPermissionResponse await() throws Exception {
            assertTrue(done.await(10, TimeUnit.SECONDS), "handler should return in time");
            return out.get();
        }
    }

    /** Starts {@code bridge.handle(request)} on a background thread. */
    private static Running startHandler(AcpPermissionBridge bridge,
                                        AcpSchema.RequestPermissionRequest request) {
        AtomicReference<RequestPermissionResponse> out = new AtomicReference<>();
        CountDownLatch done = new CountDownLatch(1);
        Thread t = new Thread(() -> {
            try {
                out.set(bridge.handle(request));
            } finally {
                done.countDown();
            }
        });
        t.start();
        return new Running(out, done);
    }

    @Test
    void bridgedHandlerReturnsSelectedOnAnswer() throws Exception {
        FakePresenter presenter = new FakePresenter();
        AcpPermissionBridge bridge = new AcpPermissionBridge(presenter, 5_000L);

        Running running = startHandler(bridge, request("sess-1", "opt-allow"));
        // The handler hands its answer consumer to the presenter, then blocks.
        awaitTrue(() -> presenter.answerConsumer.get() != null);
        presenter.answerConsumer.get().accept(
                new RequestPermissionResponse(new PermissionSelected("opt-allow")));

        RequestPermissionResponse response = running.await();
        assertNotNull(response);
        assertTrue(response.outcome() instanceof PermissionSelected,
                "expected selected, got " + response.outcome());
        assertEquals("opt-allow", ((PermissionSelected) response.outcome()).optionId());
    }

    @Test
    void bridgedHandlerAnswersCancelledOnTimeout() throws Exception {
        FakePresenter presenter = new FakePresenter(); // never answers
        // Tiny injectable timeout so the test does not wait 300 s.
        AcpPermissionBridge bridge = new AcpPermissionBridge(presenter, 150L);

        long start = System.nanoTime();
        Running running = startHandler(bridge, request("sess-1", "opt-allow"));
        RequestPermissionResponse response = running.await();
        long elapsedMillis = (System.nanoTime() - start) / 1_000_000L;

        assertTrue(response.outcome() instanceof AcpSchema.PermissionCancelled,
                "expected cancelled on timeout, got " + response.outcome());
        assertTrue(elapsedMillis >= 150, "should have waited out the bound, was " + elapsedMillis + " ms");
        // The timeout must also release the presenter's pending ask (the UI
        // card is dropped), not leave it armed for a late, ignored answer.
        assertEquals(List.of("sess-1"), List.copyOf(presenter.cancelledSessions));
    }

    @Test
    void cancelAllReleasesPendingAskWithCancelled() throws Exception {
        FakePresenter presenter = new FakePresenter();
        AcpPermissionBridge bridge = new AcpPermissionBridge(presenter, 5_000L);

        Running running = startHandler(bridge, request("sess-1", "opt-allow"));
        awaitTrue(() -> presenter.answerConsumer.get() != null);
        // The session closes while the ask is pending: the presenter's cancelAll
        // invokes the answer consumer with cancelled (the desktop contract).
        presenter.cancelAll("sess-1");

        RequestPermissionResponse response = running.await();
        assertTrue(response.outcome() instanceof AcpSchema.PermissionCancelled,
                "expected cancelled after cancelAll, got " + response.outcome());
    }

    @Test
    void presenterExceptionAnswersCancelled() throws Exception {
        FakePresenter presenter = new FakePresenter();
        presenter.throwOnAsk = true;
        AcpPermissionBridge bridge = new AcpPermissionBridge(presenter, 5_000L);

        // Must not hang or throw: a presenter that cannot present is fail-closed.
        Running running = startHandler(bridge, request("sess-1", "opt-allow"));
        RequestPermissionResponse response = running.await();

        assertTrue(response.outcome() instanceof AcpSchema.PermissionCancelled,
                "expected cancelled on presenter exception, got " + response.outcome());
    }

    /** Polls until the condition holds or the bound passes (no sleep). */
    private static void awaitTrue(java.util.function.BooleanSupplier condition) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > deadline) {
                fail("condition did not hold in time");
            }
            Thread.sleep(1);
        }
    }
}
