package org.hkijena.jipipe.api.acp;

import com.agentclientprotocol.sdk.spec.AcpSchema.CreateElicitationRequest;
import com.agentclientprotocol.sdk.spec.AcpSchema.CreateElicitationResponse;
import com.agentclientprotocol.sdk.spec.AcpSchema.ElicitationAction;
import com.agentclientprotocol.sdk.spec.AcpSchema.ElicitationSchema;
import com.agentclientprotocol.sdk.spec.AcpSchema.StringPropertySchema;
import com.agentclientprotocol.sdk.test.InMemoryTransportPair;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Engine-level tests for the elicitation wiring: the seam between the SDK's
 * {@code elicitation/create} handler on {@link AcpConnection}, the
 * {@link AcpElicitationBridge}, and the presenter installed on the
 * {@link AcpConnectionManager}. No transport I/O: a bare connection over an
 * in-memory transport answers through the handler seam directly.
 */
class AcpElicitationWiringTest {

    private static CreateElicitationRequest request(String sessionId) {
        ElicitationSchema schema = new ElicitationSchema(
                Map.of("strategy", new StringPropertySchema("string", "Strategy", null, "balanced",
                        null, null, null, null, null, null, null)),
                List.of("strategy"));
        return CreateElicitationRequest.form(sessionId, "Which strategy?", schema);
    }

    /** The fake presenter of the bridge tests, reused for the wiring paths. */
    static final class FakePresenter implements AcpElicitationPresenter {
        final AtomicReference<Consumer<CreateElicitationResponse>> answer = new AtomicReference<>();
        final CopyOnWriteArrayList<String> cancelledSessions = new CopyOnWriteArrayList<>();
        volatile boolean throwOnElicit;

        @Override
        public void elicit(String sessionId, CreateElicitationRequest request,
                           Consumer<CreateElicitationResponse> answer) {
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

    private static AcpConnection bareConnection() {
        return new AcpConnection("test:elicitation", InMemoryTransportPair.create().clientTransport());
    }

    private static void awaitConsumer(FakePresenter presenter) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 5_000;
        while (presenter.answer.get() == null && System.currentTimeMillis() < deadline) {
            Thread.sleep(5);
        }
        assertNotNull(presenter.answer.get(), "presenter was not called");
    }

    @Test
    void connectionWithoutHandlerAnswersCancelNotDecline() {
        AcpConnection connection = bareConnection();
        connection.setElicitationHandler(null);
        CreateElicitationResponse response = connection.handleElicitationForTest(request("s1"));
        // cancel, never decline: a fail-closed default must not read as the
        // user having said no.
        assertEquals(ElicitationAction.CANCEL, response.action());
    }

    @Test
    void connectionWithBridgeRoutesToPresenter() throws Exception {
        FakePresenter presenter = new FakePresenter();
        AcpConnection connection = bareConnection();
        connection.setElicitationHandler(new AcpElicitationBridge(presenter)::handle);
        AtomicReference<CreateElicitationResponse> result = new AtomicReference<>();
        Thread caller = new Thread(() -> result.set(connection.handleElicitationForTest(request("s2"))));
        caller.start();
        awaitConsumer(presenter);
        presenter.answer.get().accept(AcpElicitationBridge.accepted(Map.of("strategy", "balanced")));
        caller.join(5_000);
        assertEquals(ElicitationAction.ACCEPT, result.get().action());
        assertEquals(Map.of("strategy", "balanced"), result.get().content());
    }

    @Test
    void handlerThrowingIsAnsweredCancel() {
        FakePresenter presenter = new FakePresenter();
        presenter.throwOnElicit = true;
        AcpConnection connection = bareConnection();
        connection.setElicitationHandler(new AcpElicitationBridge(presenter)::handle);
        // No exception may escape the handler: the SDK turns one into a
        // protocol error instead of the fail-closed answer.
        assertDoesNotThrow(() -> {
            CreateElicitationResponse response = connection.handleElicitationForTest(request("s3"));
            assertEquals(ElicitationAction.CANCEL, response.action());
        });
    }

    @Test
    void nullBridgeResponseIsAnsweredCancel() {
        AcpConnection connection = bareConnection();
        // A handler that returns null (a broken bridge) must not NPE the SDK
        // dispatch thread.
        connection.setElicitationHandler(request1 -> null);
        CreateElicitationResponse response = connection.handleElicitationForTest(request("s4"));
        assertEquals(ElicitationAction.CANCEL, response.action());
    }

    @Test
    void cancelAsksAlsoCancelsPendingElicitations() {
        AcpConnectionManager manager = new AcpConnectionManager();
        FakePresenter presenter = new FakePresenter();
        manager.setElicitationPresenter(presenter);
        manager.cancelAsks("s5");
        assertEquals(List.of("s5"), List.copyOf(presenter.cancelledSessions));
        manager.shutdownAll();
    }

    @Test
    void cancelAsksWithoutPresenterIsANoOp() {
        AcpConnectionManager manager = new AcpConnectionManager();
        assertDoesNotThrow(() -> manager.cancelAsks("s6"));
        assertDoesNotThrow(() -> manager.setElicitationPresenter(null));
        manager.shutdownAll();
    }
}
