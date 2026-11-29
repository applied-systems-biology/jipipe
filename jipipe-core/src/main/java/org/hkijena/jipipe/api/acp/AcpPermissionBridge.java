package org.hkijena.jipipe.api.acp;

import com.agentclientprotocol.sdk.spec.AcpSchema;
import com.agentclientprotocol.sdk.spec.AcpSchema.PermissionCancelled;
import com.agentclientprotocol.sdk.spec.AcpSchema.PermissionSelected;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/**
 * Turns the async {@link AcpPermissionPresenter} into the SDK's SYNCHRONOUS
 * permission handler. The SDK's {@code session/request_permission} handler runs
 * on an SDK delivery thread and must return the answer before it returns, but
 * the presenter is inherently async (it presents on the EDT and reports the
 * user's choice later). The bridge closes that gap with a per-request
 * {@link CountDownLatch}.
 * <p>
 * Flow: {@link #handle} calls
 * {@code presenter.askPermission(sessionId, toolCall, options, answer -> ...)}
 * from the handler thread and blocks on a latch until the presenter invokes
 * {@code answer}. The bound is the same 300 s the MCP ask queue uses
 * ({@link #DEFAULT_ASK_TIMEOUT_MILLIS}): a paused or hidden UI cannot hold an
 * agent turn forever, so on timeout the request is answered
 * {@code PermissionCancelled}.
 * <p>
 * Fail-closed everywhere:
 * <ul>
 * <li>the presenter throws while presenting - answered {@code PermissionCancelled}
 *     at once (there is no user to consult);</li>
 * <li>the presenter never answers and the bound elapses -
 *     {@code PermissionCancelled};</li>
 * <li>the answer consumer is invoked with null - ignored (a null is not a
 *     valid response), the request then times out to cancelled;</li>
 * <li>a second or later answer - no-op (first answer wins).</li>
 * </ul>
 * <p>
 * Engine-level (no Swing): the latch, the bound and the fail-closed answers are
 * all pure, so this is unit-testable with a fake presenter and no event
 * dispatch thread.
 */
public final class AcpPermissionBridge {

    private static final Logger logger = LoggerFactory.getLogger(AcpPermissionBridge.class);

    /**
     * The default bound on a permission ask: 300 s, the same bound and rationale
     * as the MCP ask queue (a paused UI cannot hold the caller forever).
     */
    static final long DEFAULT_ASK_TIMEOUT_MILLIS = 300_000L;

    private final AcpPermissionPresenter presenter;
    private final long askTimeoutMillis;

    /**
     * @param presenter the presenter to bridge, never null
     */
    public AcpPermissionBridge(AcpPermissionPresenter presenter) {
        this(presenter, DEFAULT_ASK_TIMEOUT_MILLIS);
    }

    /**
     * Package-visible seam so the bridge tests can inject a tiny bound instead
     * of waiting out the 300 s default.
     *
     * @param presenter      the presenter to bridge, never null
     * @param askTimeoutMillis the bound on a single ask, in milliseconds
     */
    AcpPermissionBridge(AcpPermissionPresenter presenter, long askTimeoutMillis) {
        this.presenter = presenter;
        this.askTimeoutMillis = askTimeoutMillis;
    }

    /**
     * Answers one permission request synchronously: presents it through the
     * presenter and blocks (up to the bound) for the user's answer. Always
     * returns a non-null response; a failure, timeout, or no answer yields
     * {@code PermissionCancelled}.
     *
     * @param request the permission request from the agent
     * @return the response to send back, never null
     */
    public AcpSchema.RequestPermissionResponse handle(AcpSchema.RequestPermissionRequest request) {
        CountDownLatch latch = new CountDownLatch(1);
        AtomicReference<AcpSchema.RequestPermissionResponse> answer = new AtomicReference<>();
        AtomicBoolean answered = new AtomicBoolean(false);

        try {
            presenter.askPermission(
                    request.sessionId(),
                    request.toolCall(),
                    request.options(),
                    request.meta(),
                    response -> {
                        // First answer wins; a null answer is ignored (not a
                        // valid response) and a late duplicate is a no-op.
                        if (response != null && answered.compareAndSet(false, true)) {
                            answer.set(response);
                            latch.countDown();
                        }
                    });
        } catch (Throwable e) {
            // A presenter that cannot present offers no user to consult: answer
            // cancelled at once instead of blocking to the bound.
            logger.warn("ACP permission presenter failed to present; denying: {}",
                    e.toString(), e);
            return new AcpSchema.RequestPermissionResponse(new PermissionCancelled());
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
            logger.warn("ACP permission ask for session {} was not answered within {} ms; denying",
                    request.sessionId(), askTimeoutMillis);
            try {
                presenter.cancelAll(request.sessionId());
            } catch (RuntimeException e) {
                logger.warn("ACP permission release for session {} failed: {}",
                        request.sessionId(), e.toString(), e);
            }
        }

        AcpSchema.RequestPermissionResponse captured = answer.get();
        return captured != null
                ? captured
                : new AcpSchema.RequestPermissionResponse(new PermissionCancelled());
    }

    /**
     * Builds a {@code PermissionSelected} response for one option id, for the
     * desktop presenter (which answers the user's choice as a plain
     * {@code PermissionSelected}, the agent-facing wire answer).
     *
     * @param optionId the chosen option's id
     * @return the selected response
     */
    public static AcpSchema.RequestPermissionResponse selected(String optionId) {
        return new AcpSchema.RequestPermissionResponse(new PermissionSelected(optionId));
    }

    /**
     * Builds a {@code PermissionCancelled} response, for the desktop presenter
     * when a pending ask is superseded (the session closed or the turn
     * cancelled).
     *
     * @return the cancelled response
     */
    public static AcpSchema.RequestPermissionResponse cancelled() {
        return new AcpSchema.RequestPermissionResponse(new PermissionCancelled());
    }
}
