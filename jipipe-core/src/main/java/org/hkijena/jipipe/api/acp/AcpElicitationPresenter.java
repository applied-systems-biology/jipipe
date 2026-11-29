package org.hkijena.jipipe.api.acp;

import com.agentclientprotocol.sdk.spec.AcpSchema.CreateElicitationRequest;
import com.agentclientprotocol.sdk.spec.AcpSchema.CreateElicitationResponse;

import java.util.function.Consumer;

/**
 * The presentation half of an ACP elicitation request: the UI that shows the
 * user the agent's {@code elicitation/create} (the question and its form
 * schema) and delivers the user's answer back.
 * <p>
 * <b>Threading.</b> {@link #elicit} and {@link #cancelAll} are called on the
 * SDK's delivery thread, NOT the event dispatch thread: the implementor owns
 * the hop to the EDT (see the desktop presenter). The {@code answer} consumer
 * is the completion callback: the bridge that invoked the presenter waits on
 * it. The presenter MUST invoke {@code answer} exactly once per request, with
 * the response the user chose (or a cancelled outcome when the request is
 * superseded by {@link #cancelAll}). Failing to answer leaves the SDK handler
 * blocked until its bounded timeout, which then answers {@code cancel}
 * (fail-closed), but a well behaved presenter always answers itself so the
 * user does not wait.
 * <p>
 * <b>Distinct outcomes.</b> The three ACP elicitation actions are distinct on
 * the wire and MUST stay distinct here: {@code accept} (the user submitted the
 * form, with content), {@code decline} (the user explicitly said no), and
 * {@code cancel} (the user dismissed the request without choosing). Closing
 * the question without answering is a cancel, never a decline.
 * <p>
 * <b>Separation from permissions.</b> Elicitation gathers information; it is
 * never a permission decision and never writes back into JIPipe's automation
 * permission state (unlike {@link AcpPermissionPresenter}).
 * <p>
 * This interface is engine-level (no Swing): the bridge
 * ({@link AcpElicitationBridge}) turns this async presentation into the SDK's
 * synchronous handler, and a desktop presenter supplies the UI.
 */
public interface AcpElicitationPresenter {

    /**
     * Presents one elicitation request to the user and reports the answer
     * through {@code answer}.
     *
     * @param sessionId the ACP session that owns the request (null for a
     *                  request-scope elicitation, which the bridge answers
     *                  cancelled without asking)
     * @param request   the agent's elicitation request (message, mode, schema)
     * @param answer    the completion callback: invoke exactly once with the
     *                  user's outcome
     */
    void elicit(String sessionId, CreateElicitationRequest request,
                Consumer<CreateElicitationResponse> answer);

    /**
     * Supersedes every pending elicitation of one session: each must be
     * answered with a cancelled outcome through the {@code answer} callback
     * the presenter received. Called when the session closes (user close,
     * cancel, or the connection died) so the blocked SDK handler does not
     * wait out its timeout. A no-op when the session has no pending
     * elicitation.
     *
     * @param sessionId the ACP session
     */
    void cancelAll(String sessionId);
}
