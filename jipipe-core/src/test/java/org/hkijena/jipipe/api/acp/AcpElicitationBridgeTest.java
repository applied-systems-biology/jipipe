package org.hkijena.jipipe.api.acp;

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

/**
 * Engine-level tests for the ACP elicitation bridge: the adapter that turns
 * the ASYNC {@link AcpElicitationPresenter} into the SDK's SYNCHRONOUS
 * {@code elicitation/create} handler. No Swing: a fake presenter stands in
 * for the desktop UI.
 */
class AcpElicitationBridgeTest {

    private static CreateElicitationRequest request(String sessionId) {
        ElicitationSchema schema = new ElicitationSchema(
                Map.of("strategy", new StringPropertySchema("string", "Strategy", null, "balanced",
                        null, null, null, null, null, null, null)),
                List.of("strategy"));
        return CreateElicitationRequest.form(sessionId, "Which strategy?", schema);
    }

    /**
     * A fake presenter: records the answer consumer handed to it by the
     * bridge and optionally throws, exactly the contract the desktop
     * presenter honours when a session closes.
     */
    private static final class FakePresenter implements AcpElicitationPresenter {
        final AtomicReference<Consumer<CreateElicitationResponse>> answer = new AtomicReference<>();
        final List<String> cancelledSessions = new java.util.concurrent.CopyOnWriteArrayList<>();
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
            cancelledSessions.add(sessionId);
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
    void nullAnswerFromPresenterIsIgnoredAndTimesOutToCancel() throws Exception {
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
    void timeoutReleasesThePendingAskThroughCancelAll() {
        // The bound elapsing must also release the presenter's pending ask
        // (the UI card is dropped), not leave it armed for a late, ignored
        // answer: the bridge tells the presenter on its way out.
        FakePresenter presenter = new FakePresenter(); // never answers
        AcpElicitationBridge bridge = new AcpElicitationBridge(presenter, 50L);
        CreateElicitationResponse response = bridge.handle(request("s-timeout"));
        assertEquals(ElicitationAction.CANCEL, response.action());
        assertEquals(List.of("s-timeout"), presenter.cancelledSessions);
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
