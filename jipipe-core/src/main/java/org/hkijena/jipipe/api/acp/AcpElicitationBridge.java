package org.hkijena.jipipe.api.acp;

import com.agentclientprotocol.sdk.spec.AcpSchema.CreateElicitationRequest;
import com.agentclientprotocol.sdk.spec.AcpSchema.CreateElicitationResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/**
 * Turns the async {@link AcpElicitationPresenter} into the SDK's SYNCHRONOUS
 * elicitation handler. The SDK's {@code elicitation/create} handler runs on an
 * SDK delivery thread and must return the answer before it returns, but the
 * presenter is inherently async (it presents on the EDT and reports the
 * user's answer later). The bridge closes that gap with a per-request
 * {@link CountDownLatch}.
 * <p>
 * Flow: {@link #handle} calls {@code presenter.elicit(...)} from the handler
 * thread and blocks on a latch until the presenter invokes {@code answer}.
 * The bound is the same 300 s the MCP ask queue and the permission bridge use
 * ({@link #DEFAULT_ASK_TIMEOUT_MILLIS}): a paused or hidden UI cannot hold an
 * agent turn forever, so on timeout the request is answered {@code cancel}.
 * <p>
 * Fail-closed everywhere (the mirror of {@link AcpPermissionBridge}):
 * <ul>
 * <li>a request without a session id is answered {@code cancel} at once
 *     (request-scope elicitations have no session the UI could route to);</li>
 * <li>the presenter throws while presenting - answered {@code cancel} at
 *     once (there is no user to consult);</li>
 * <li>the presenter never answers and the bound elapses - {@code cancel};</li>
 * <li>the answer consumer is invoked with null - ignored (a null is not a
 *     valid response), the request then times out to cancel;</li>
 * <li>a second or later answer - no-op (first answer wins).</li>
 * </ul>
 * <p>
 * Engine-level (no Swing): the latch, the bound and the fail-closed answers
 * are all pure, so this is unit-testable with a fake presenter and no event
 * dispatch thread.
 */
public final class AcpElicitationBridge {

    private static final Logger logger = LoggerFactory.getLogger(AcpElicitationBridge.class);

    /**
     * The default bound on an elicitation ask: 300 s, the same bound and
     * rationale as the MCP ask queue and the permission bridge (a paused UI
     * cannot hold the caller forever).
     */
    static final long DEFAULT_ASK_TIMEOUT_MILLIS = 300_000L;

    private final AcpElicitationPresenter presenter;
    private final long askTimeoutMillis;

    /**
     * @param presenter the presenter to bridge, never null
     */
    public AcpElicitationBridge(AcpElicitationPresenter presenter) {
        this(presenter, DEFAULT_ASK_TIMEOUT_MILLIS);
    }

    /**
     * Package-visible seam so the bridge tests can inject a tiny bound instead
     * of waiting out the 300 s default.
     *
     * @param presenter        the presenter to bridge, never null
     * @param askTimeoutMillis the bound on a single ask, in milliseconds
     */
    AcpElicitationBridge(AcpElicitationPresenter presenter, long askTimeoutMillis) {
        this.presenter = presenter;
        this.askTimeoutMillis = askTimeoutMillis;
    }

    /**
     * Answers one elicitation request synchronously: presents it through the
     * presenter and blocks (up to the bound) for the user's answer. Always
     * returns a non-null response; a failure, timeout, or no answer yields
     * {@code cancel}.
     *
     * @param request the elicitation request from the agent
     * @return the response to send back, never null
     */
    public CreateElicitationResponse handle(CreateElicitationRequest request) {
        if (request == null || request.sessionId() == null || request.sessionId().isBlank()) {
            // Request-scope elicitations (no session) have no UI to route to.
            return cancelled();
        }
        CountDownLatch latch = new CountDownLatch(1);
        AtomicReference<CreateElicitationResponse> answer = new AtomicReference<>();
        AtomicBoolean answered = new AtomicBoolean(false);
        try {
            presenter.elicit(request.sessionId(), request, response -> {
                // First answer wins; a null answer is ignored (not a valid
                // response) and a late duplicate is a no-op.
                if (response != null && answered.compareAndSet(false, true)) {
                    answer.set(response);
                    latch.countDown();
                }
            });
        } catch (Throwable e) {
            // A presenter that cannot present offers no user to consult:
            // answer cancelled at once instead of blocking to the bound.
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
            // The UI did not answer in time (paused or hidden): a pending ask
            // cannot hold the agent turn forever. Fail-closed, and release the
            // presenter's pending ask (dropping its card) so a late answer
            // cannot hit a dead request.
            logger.warn("ACP elicitation for session {} was not answered within {} ms; cancelling",
                    request.sessionId(), askTimeoutMillis);
            try {
                presenter.cancelAll(request.sessionId());
            } catch (RuntimeException e) {
                logger.warn("ACP elicitation release for session {} failed: {}",
                        request.sessionId(), e.toString(), e);
            }
        }
        CreateElicitationResponse captured = answer.get();
        return captured != null ? captured : cancelled();
    }

    /**
     * Builds an {@code accept} response with the submitted form content, for
     * the desktop presenter.
     *
     * @param content the property names and the values the user entered
     * @return the accepted response
     */
    public static CreateElicitationResponse accepted(Map<String, Object> content) {
        return CreateElicitationResponse.accept(content);
    }

    /**
     * Builds a {@code decline} response, for the desktop presenter when the
     * user explicitly declines the question.
     *
     * @return the declined response
     */
    public static CreateElicitationResponse declined() {
        return CreateElicitationResponse.decline();
    }

    /**
     * Builds a {@code cancel} response, for the desktop presenter when a
     * pending elicitation is dismissed without an answer (the user closed the
     * card, the session closed, the turn was cancelled, or the bridge timed
     * out).
     *
     * @return the cancelled response
     */
    public static CreateElicitationResponse cancelled() {
        return CreateElicitationResponse.cancel();
    }
}
