package org.hkijena.jipipe.api.acp;

import com.agentclientprotocol.sdk.spec.AcpSchema;
import com.agentclientprotocol.sdk.spec.AcpSchema.PermissionOption;
import com.agentclientprotocol.sdk.spec.AcpSchema.PermissionOptionKind;
import com.agentclientprotocol.sdk.spec.AcpSchema.RequestPermissionResponse;
import com.agentclientprotocol.sdk.spec.AcpSchema.ToolCallUpdate;

import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * The presentation half of an ACP permission request: the UI that shows the
 * user the agent's {@code session/request_permission} (the tool call and the
 * answer options) and delivers the user's answer back.
 * <p>
 * <b>Threading.</b> {@link #askPermission} and {@link #cancelAll} are called on
 * the SDK's delivery thread, NOT the event dispatch thread: the implementor
 * owns the hop to the EDT (see
 * {@code JIPipeDesktopAcpPermissionPresenter}). The {@code answer} consumer is
 * the completion callback: the bridge that invoked the presenter waits on it.
 * The presenter MUST invoke {@code answer} exactly once per ask - with the
 * option the user chose, or a cancelled outcome when the ask is superseded by
 * {@link #cancelAll} (the session closed, or the prompt turn was cancelled).
 * Failing to answer leaves the SDK handler blocked until its bounded timeout,
 * which then answers {@code PermissionCancelled} (fail-closed) - but a well
 * behaved presenter always answers itself so the user does not wait.
 * <p>
 * This interface is engine-level (no Swing): the bridge
 * ({@link AcpPermissionBridge}) turns this async presentation into the SDK's
 * synchronous permission handler, and a desktop presenter supplies the UI.
 */
public interface AcpPermissionPresenter {

    /**
     * Presents one permission request to the user and reports the answer
     * through {@code answer}.
     *
     * @param sessionId the ACP session that owns the request
     * @param toolCall  the tool call the agent wants to run (name, kind, title)
     * @param options   the answer options the agent offers
     * @param meta      the request's {@code _meta} extension map (client-side
     *                  display hints, for example the ask kind), or null
     * @param answer    the completion callback: invoke exactly once with the
     *                  user's {@link com.agentclientprotocol.sdk.spec.AcpSchema.PermissionSelected}
     *                  outcome (or a cancelled outcome if the ask is superseded)
     */
    void askPermission(String sessionId, ToolCallUpdate toolCall,
                       List<PermissionOption> options, Map<String, Object> meta,
                       Consumer<RequestPermissionResponse> answer);

    /**
     * Supersedes every pending ask of one session: each must be answered with a
     * cancelled outcome through the {@code answer} callback the presenter
     * received. Called when the session closes (user close, cancel, or the
     * connection died) so the blocked SDK handler does not wait out its
     * timeout. A no-op when the session has no pending ask.
     *
     * @param sessionId the ACP session
     */
    void cancelAll(String sessionId);

    /**
     * The direction of the JIPipe permission-state write-back a given option
     * kind implies, or null when the kind implies no write-back:
     * <ul>
     * <li>{@code "allow"} for {@code allow_always} (a standing grant);</li>
     * <li>{@code "deny"} for {@code reject_always} (a standing rejection);</li>
     * <li>otherwise (both {@code *_once} kinds, and {@code null}) no
     *     write-back.</li>
     * </ul>
     * This refines {@link AcpPermissionDecision#allowAlwaysWritesBack} with a
     * DIRECTION: that method answers the boolean "is this a remembered
     * decision" (true for both {@code *_always} kinds); this method answers
     * "which side does the remembered decision land on". The desktop presenter
     * uses it to pick {@code grantAlways} (allow) vs
     * {@code setUserState(Deny)} (deny); a null here means "ask once, remember
     * nothing". Null kind is fail-closed (no write-back), consistent with
     * {@code allowAlwaysWritesBack}.
     *
     * @param kind the kind the user chose, or null
     * @return "allow", "deny", or null
     */
    static String grantKind(PermissionOptionKind kind) {
        if (kind == null) {
            return null;
        }
        // Compare on the wire value, not object identity: a kind may arrive as
        // a freshly constructed instance (the SDK's own idiom is value comparison).
        String value = kind.value();
        if ("allow_always".equals(value)) {
            return "allow";
        }
        if ("reject_always".equals(value)) {
            return "deny";
        }
        return null;
    }
}
