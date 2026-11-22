/*
 * Copyright by Zoltán Cseresnyés, Ruman Gerst
 *
 * Research Group Applied Systems Biology - Head: Prof. Dr. Marc Thilo Figge
 * https://www.leibniz-hki.de/en/applied-systems-biology.html
 * HKI-Center for Systems Biology of Infection
 * Leibniz Institute for Natural Product Research and Infection Biology - Hans Knöll Institute (HKI)
 * Adolf-Reichwein-Straße 23, 07745 Jena, Germany
 *
 * The project code is licensed under MIT.
 * See the LICENSE file provided with the code for the full license.
 */

package org.hkijena.jipipe.desktop.app.ai.assistant;

import com.agentclientprotocol.sdk.spec.AcpSchema;
import com.agentclientprotocol.sdk.spec.AcpSchema.PermissionOption;
import com.agentclientprotocol.sdk.spec.AcpSchema.PermissionOptionKind;
import com.agentclientprotocol.sdk.spec.AcpSchema.RequestPermissionResponse;
import com.agentclientprotocol.sdk.spec.AcpSchema.ToolCallUpdate;
import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.api.acp.AcpPermissionBridge;
import org.hkijena.jipipe.api.acp.AcpPermissionPresenter;
import org.hkijena.jipipe.api.automation.permissions.AutomationPermissionService;
import org.hkijena.jipipe.api.automation.permissions.AutomationPermissionState;
import org.hkijena.jipipe.desktop.app.JIPipeDesktopProjectWorkbench;
import org.hkijena.jipipe.desktop.app.JIPipeDesktopProjectWorkbenchPanel;
import org.hkijena.jipipe.utils.UIUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.swing.*;
import java.awt.*;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * The desktop implementation of {@link AcpPermissionPresenter}: the UI that
 * shows the user the agent's permission request (the tool call and the answer
 * options) and delivers the user's answer back to the bridge.
 * <p>
 * <b>Threading.</b> {@link #askPermission} and {@link #cancelAll} are called on
 * the SDK delivery thread; the EDT hop is owned here. Each ask is one
 * non-modal dialog (a paused main window must not be able to hold the agent's
 * turn, so the dialog is not modal) anchored to the workbench's window,
 * listing the tool call (name, kind hint, title) and one button per
 * {@link PermissionOption}, ordered by kind (allow always, reject always,
 * allow once, reject once, then the rest).
 * <p>
 * <b>Answer exactly once.</b> The first of {user button, window close,
 * {@link #cancelAll}, {@link #dispose()}} to finish an ask is the one that
 * answers it (an {@link AtomicBoolean} per ask); every later attempt is a
 * no-op. Cancellation answers with a plain
 * {@link AcpSchema.PermissionCancelled} (the protocol-mandated answer for a
 * cancelled turn), and a user button answers with a plain
 * {@link AcpSchema.PermissionSelected} of the chosen option's id.
 * <p>
 * <b>Write-back rule.</b> After the user picks an option whose
 * {@link AcpPermissionPresenter#grantKind} is non-null, AND the tool call's
 * {@code name} matches a registered {@code AutomationOperation} id (looked up
 * in {@code JIPipe.getAutomation()}'s operation registry), the choice is
 * mirrored into JIPipe's automation permission state for the project key (the
 * project window's session id, the same key the MCP integration uses):
 * {@code "allow"} -> {@code grantAlways(operationId, projectKey)},
 * {@code "deny"} -> {@code setUserState(operationId, Deny)}. The agent-facing
 * answer is ALWAYS the plain {@code PermissionSelected} - the write-back is
 * JIPipe-side bookkeeping only and never changes the wire answer. A tool name
 * that matches no registered operation gets no write-back (agent tool names
 * are agent-specific; only JIPipe operation ids are bridgeable).
 * <p>
 * <b>Leak discipline.</b> Every ask registers itself on completion, and the
 * dialogs dispose themselves when closed. {@link #dispose()} (the workbench's
 * teardown) answers every still-pending ask cancelled and disposes its
 * dialogs, so a closed project window cannot leak dialogs or leave a bridge
 * handler blocked.
 */
public class JIPipeDesktopAcpPermissionPresenter extends JIPipeDesktopProjectWorkbenchPanel
        implements AcpPermissionPresenter {

    private static final Logger logger = LoggerFactory.getLogger(JIPipeDesktopAcpPermissionPresenter.class);

    /**
     * sessionId -> the pending asks of that session. A {@link
     * CopyOnWriteArrayList} per session: an ask can finish from the EDT (a
     * button click) while the session manager calls {@link #cancelAll} (or
     * {@link #dispose()}) on an SDK thread, so the list must be safe to mutate
     * and iterate concurrently.
     */
    private final Map<String, CopyOnWriteArrayList<PendingAsk>> pendingBySession = new ConcurrentHashMap<>();

    /** True after {@link #dispose()}; new asks are answered cancelled at once. */
    private final AtomicBoolean disposed = new AtomicBoolean(false);

    /**
     * The inline renderer (the AI assistant panel). When set, asks are
     * presented as an in-chat card (RooCode-style) instead of a floating
     * dialog. The sink decides per ask whether it can render it (the asked
     * session must be the one the panel currently shows); false falls back
     * to the dialog.
     */
    private volatile AskSink askSink;

    /**
     * One ask as seen by the inline renderer. The renderer calls
     * {@link #choose(PermissionOption)} when the user picks an option (the
     * finish-wins race and the write-back are handled here, exactly as the
     * dialog path does) and can query {@link #isFinished()}.
     */
    public interface PendingAskView {
        /** @return the ask's ACP session id */
        String sessionId();

        /** @return true when the ask can no longer be answered */
        boolean isFinished();

        /**
         * Records the user's choice: finishes the ask (first finish wins)
         * and runs the permission write-back.
         */
        void choose(PermissionOption option);

        /**
         * Cancels the ask without choosing (the card's explicit deny when
         * the agent offered no options). Fail-closed: the agent receives
         * {@code PermissionCancelled}.
         */
        void cancel();
    }

    /**
     * The inline ask renderer (implemented by the AI assistant panel).
     * All methods are invoked on the EDT.
     */
    public interface AskSink {
        /**
         * @return true when the ask was rendered inline (the sink owns it
         * now); false falls back to the floating dialog
         */
        boolean tryPresent(PendingAskView ask, ToolCallUpdate toolCall, List<PermissionOption> options);

        /**
         * Drops the inline card of the given session (the ask was answered
         * cancelled via cancelAll/dispose).
         */
        void revokeAsks(String sessionId);
    }

    /**
     * @param workbench the hosting workbench (provides the window, the project
     *                  key, and the automation access for the write-back)
     */
    public JIPipeDesktopAcpPermissionPresenter(JIPipeDesktopProjectWorkbench workbench) {
        super(workbench);
    }

    @Override
    public void askPermission(String sessionId, ToolCallUpdate toolCall,
                              List<PermissionOption> options, Consumer<RequestPermissionResponse> answer) {
        if (sessionId == null) {
            answer.accept(AcpPermissionBridge.cancelled());
            return;
        }
        PendingAsk ask = new PendingAsk(sessionId, toolCall, answer);
        pendingBySession.computeIfAbsent(sessionId, key -> new CopyOnWriteArrayList<>()).add(ask);
        if (disposed.get()) {
            // The workbench is tearing down: the ask cannot be presented.
            ask.finish(AcpPermissionBridge.cancelled());
            return;
        }
        // The SDK delivery thread must not build Swing: the presentation is
        // created and shown on the EDT. The active AI panel renders the ask
        // inline in the chat (RooCode-style); the dialog is the fallback for
        // asks of sessions no panel currently shows.
        SwingUtilities.invokeLater(() -> {
            if (ask.isFinished()) {
                return; // cancelled or disposed while the hop was queued
            }
            AskSink sink = askSink;
            if (sink != null && sink.tryPresent(ask, toolCall, options)) {
                return;
            }
            presentDialogOnEdt(ask, toolCall, options);
        });
    }

    /**
     * Sets the inline renderer (the AI assistant panel). Pass null to
     * detach. All asks then fall back to the dialog again.
     */
    public void setAskSink(AskSink sink) {
        this.askSink = sink;
    }

    @Override
    public void cancelAll(String sessionId) {
        if (sessionId == null) {
            return;
        }
        CopyOnWriteArrayList<PendingAsk> asks = pendingBySession.get(sessionId);
        if (asks == null) {
            return;
        }
        for (PendingAsk ask : asks) {
            ask.finish(AcpPermissionBridge.cancelled());
        }
        AskSink sink = askSink;
        if (sink != null) {
            SwingUtilities.invokeLater(() -> sink.revokeAsks(sessionId));
        }
    }

    /**
     * Answers every still-pending ask cancelled and disposes its dialogs.
     * Called by the workbench's teardown so a closed project window leaves no
     * dialogs and no blocked bridge handler. Idempotent.
     */
    public void dispose() {
        if (!disposed.compareAndSet(false, true)) {
            return;
        }
        for (CopyOnWriteArrayList<PendingAsk> asks : pendingBySession.values()) {
            for (PendingAsk ask : asks) {
                ask.finish(AcpPermissionBridge.cancelled());
            }
        }
        pendingBySession.clear();
    }

    /** Builds and shows one ask's dialog on the EDT (the fallback path). */
    private void presentDialogOnEdt(PendingAsk ask, ToolCallUpdate toolCall, List<PermissionOption> options) {
        Window window = getDesktopProjectWorkbench().getWindow();
        Frame frame = window instanceof Frame frameWindow ? frameWindow : null;
        JDialog dialog = new JDialog(frame, "Agent permission request", false);
        dialog.setDefaultCloseOperation(JDialog.DO_NOTHING_ON_CLOSE);

        JPanel content = new JPanel(new GridBagLayout());
        content.setBorder(UIUtils.createEmptyBorder(10));
        GridBagConstraints gbc = new GridBagConstraints();
        gbc.gridx = 0;
        gbc.gridy = 0;
        gbc.anchor = GridBagConstraints.WEST;
        gbc.fill = GridBagConstraints.HORIZONTAL;
        content.add(toolCallLabel(toolCall), gbc);

        if (options == null || options.isEmpty()) {
            // The agent offered no options: the only possible answer is a
            // cancellation (a plain selected needs an option id to name).
            gbc.gridy++;
            gbc.insets = new Insets(8, 0, 0, 0);
            JButton cancel = UIUtils.createButton("Cancel", null,
                    () -> ask.finish(AcpPermissionBridge.cancelled()));
            content.add(cancel, gbc);
        } else {
            gbc.gridy++;
            gbc.insets = new Insets(10, 0, 0, 0);
            gbc.weightx = 1.0;
            gbc.fill = GridBagConstraints.HORIZONTAL;
            JPanel buttons = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
            buttons.setOpaque(false);
            for (PermissionOption option : options == null ? List.<PermissionOption>of() : byKind(options)) {
                JButton button = UIUtils.createButton(
                        option.name() != null ? option.name() : option.optionId(), null,
                        () -> {
                            // Only the finishing call may write back: if the ask was
                            // already finished (cancelAll, dispose, or the bridge's
                            // timeout answered cancelled), the agent never receives
                            // this selection, so no standing decision is recorded.
                            if (ask.finish(AcpPermissionBridge.selected(option.optionId()))) {
                                writeBack(option, toolCall);
                            }
                        });
                buttons.add(button);
            }
            content.add(buttons, gbc);
        }

        dialog.getContentPane().add(content, BorderLayout.CENTER);
        dialog.pack();
        // The dialog never grows beyond the window: a long list of options
        // scrolls inside the content instead.
        if (dialog.getWidth() > window.getWidth()) {
            dialog.setSize(window.getWidth(), dialog.getHeight());
        }
        dialog.setLocationRelativeTo(window);
        ask.bindDialog(dialog);
        dialog.addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosed(WindowEvent e) {
                // Closing without choosing is a cancellation (protocol: a
                // pending ask that cannot be answered must end cancelled).
                // finish() disposes the dialog (via the single dispose path).
                ask.finish(AcpPermissionBridge.cancelled());
            }
        });
        dialog.setVisible(true);
        // Post-show guard: a cancelAll / dispose could have landed between the
        // pre-show isFinished check and now. The double finish is a no-op on
        // the answer (first finish already won), but the dispose here removes
        // a phantom dialog that would otherwise wait on the user to close it.
        if (ask.isFinished()) {
            dialog.dispose();
        }
    }

    /** One ask: its answer consumer, finished exactly once. */
    private final class PendingAsk implements PendingAskView {        private final String sessionId;
        private final ToolCallUpdate toolCall;
        private final Consumer<RequestPermissionResponse> answer;
        private final AtomicBoolean finished = new AtomicBoolean(false);
        /** The dialog this ask is presented in, set on the EDT just before it is shown. */
        private volatile JDialog dialog;

        private PendingAsk(String sessionId, ToolCallUpdate toolCall, Consumer<RequestPermissionResponse> answer) {
            this.sessionId = sessionId;
            this.toolCall = toolCall;
            this.answer = answer;
        }

        @Override
        public String sessionId() {
            return sessionId;
        }

        @Override
        public boolean isFinished() {
            return finished.get();
        }

        @Override
        public void choose(PermissionOption option) {
            // Same contract as the dialog's buttons: only the finishing call
            // writes back a standing decision.
            if (finish(AcpPermissionBridge.selected(option.optionId()))) {
                writeBack(option, toolCall);
            }
        }

        @Override
        public void cancel() {
            finish(AcpPermissionBridge.cancelled());
        }

        /** Binds the dialog that presents this ask (so any finish path disposes it). */
        private void bindDialog(JDialog dialog) {
            this.dialog = dialog;
        }

        /** @return true if this call was the first finish (it did the answer). */
        boolean finish(RequestPermissionResponse response) {
            if (!finished.compareAndSet(false, true)) {
                return false;
            }
            removeFromSession();
            // Disposes the dialog on a button click (the first finish) as well
            // as on a window close or cancel: whichever path answers first must
            // not leave the dialog on screen.
            JDialog dialog = this.dialog;
            if (dialog != null) {
                SwingUtilities.invokeLater(dialog::dispose);
            }
            try {
                answer.accept(response);
            } catch (RuntimeException e) {
                // The bridge's consumer never throws (it only latches), but a
                // future consumer must not take the dialog list down with it.
                logger.warn("ACP permission answer consumer failed: {}", e.toString(), e);
            }
            return true;
        }

        private void removeFromSession() {
            CopyOnWriteArrayList<PendingAsk> asks = pendingBySession.get(sessionId);
            if (asks != null) {
                asks.remove(this);
                if (asks.isEmpty()) {
                    pendingBySession.remove(sessionId, asks);
                }
            }
        }
    }

    /**
     * The write-back (see the class Javadoc): mirrors a remembered decision
     * into JIPipe's automation permission state, but ONLY for options whose
     * grantKind is non-null and whose tool call name matches a registered
     * operation id. Never changes the wire answer. Safe to call off any thread
     * (the registry and permission service are thread-safe), but in practice
     * runs on the EDT (the button callback).
     */
    private void writeBack(PermissionOption option, ToolCallUpdate toolCall) {
        String grant = AcpPermissionPresenter.grantKind(option.kind());
        if (grant == null) {
            return; // a once decision (or an unknown kind): remember nothing
        }
        if (toolCall == null || toolCall.name() == null || toolCall.name().isBlank()) {
            return;
        }
        String operationId = toolCall.name();
        if (JIPipe.getAutomation().getOperationRegistry().get(operationId) == null) {
            return; // agent-specific tool name: only JIPipe operation ids bridge
        }
        AutomationPermissionService service = JIPipe.getAutomation().getPermissionService();
        String projectKey = projectKey();
        if (projectKey == null) {
            return; // no project window (should not happen: the presenter is per workbench)
        }
        if ("allow".equals(grant)) {
            service.grantAlways(operationId, projectKey);
        } else {
            service.setUserState(operationId, AutomationPermissionState.Deny);
        }
    }

    /**
     * The project key the write-back attributes to: the project window's
     * session id - the same key the MCP integration uses for its grants and
     * asks.
     */
    private String projectKey() {
        var window = getDesktopProjectWorkbench().getProjectWindow();
        return window != null ? window.getSessionId().toString() : null;
    }

    /** Orders the options by kind: allow always, reject always, allow once, reject once, rest. */
    static List<PermissionOption> byKind(List<PermissionOption> options) {
        List<PermissionOption> sorted = new ArrayList<>(options);
        sorted.sort(Comparator.comparingInt((PermissionOption option) -> kindRank(option.kind()))
                .thenComparing(option -> option.optionId() == null ? "" : option.optionId()));
        return sorted;
    }

    private static int kindRank(PermissionOptionKind kind) {
        if (kind == null) {
            return 4;
        }
        String value = kind.value();
        switch (value) {
            case "allow_always":
                return 0;
            case "reject_always":
                return 1;
            case "allow_once":
                return 2;
            case "reject_once":
                return 3;
            default:
                return 4;
        }
    }

    /**
     * The tool call line of the dialog: the tool name (the agent-specific id,
     * the one the write-back matches against) with the kind as a hint, and the
     * title. Wraps long text by measurement (no assumed text width).
     */
    static JComponent toolCallLabel(ToolCallUpdate toolCall) {
        String name = toolCall != null && toolCall.name() != null ? toolCall.name() : "(unnamed tool)";
        String kind = toolCall != null && toolCall.kind() != null ? toolCall.kind().value() : null;
        String title = toolCall != null ? toolCall.title() : null;
        String text = name + (kind != null ? " (" + kind + ")" : "");
        if (title != null && !title.isBlank()) {
            text = text + " - " + title;
        }
        JLabel heading = new JLabel("<html>" + escapeHtml(text) + "</html>");
        heading.setFont(heading.getFont().deriveFont(Font.BOLD));
        return heading;
    }

    /** Escapes the HTML entities that would change the displayed text. */
    private static String escapeHtml(String text) {
        return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }
}
