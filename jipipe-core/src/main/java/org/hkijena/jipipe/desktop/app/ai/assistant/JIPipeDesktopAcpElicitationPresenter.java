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
import com.agentclientprotocol.sdk.spec.AcpSchema.CreateElicitationRequest;
import com.agentclientprotocol.sdk.spec.AcpSchema.CreateElicitationResponse;
import org.hkijena.jipipe.api.acp.AcpElicitationBridge;
import org.hkijena.jipipe.api.acp.AcpElicitationPresenter;
import org.hkijena.jipipe.desktop.app.JIPipeDesktopProjectWorkbench;
import org.hkijena.jipipe.desktop.app.JIPipeDesktopProjectWorkbenchPanel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.swing.*;
import java.awt.*;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/**
 * The desktop implementation of {@link AcpElicitationPresenter}: the UI that
 * shows the user the agent's {@code elicitation/create} question (the message
 * and its form schema) and delivers the user's answer back to the bridge.
 * <p>
 * <b>Threading.</b> {@link #elicit} and {@link #cancelAll} are called on the
 * SDK delivery thread; the EDT hop is owned here. Each request is one
 * non-modal dialog (a paused main window must not be able to hold the agent's
 * turn, so the dialog is not modal) anchored to the workbench's window, or an
 * inline card in the AI assistant panel when that panel currently displays
 * the asked session.
 * <p>
 * <b>Answer exactly once.</b> The first of {user button, window close,
 * {@link #cancelAll}, {@link #dispose()}} to finish a request is the one that
 * answers it (an {@link AtomicBoolean} per request); every later attempt is a
 * no-op. The three ACP actions stay distinct: the card's Submit answers with
 * the submitted content ({@code accept}), its Decline answers
 * {@code decline}, and a window close, a discard, or any superseding
 * cancellation answers {@code cancel}.
 * <p>
 * <b>Fail-visible.</b> Unlike a silent deny, an elicitation that cannot be
 * presented is answered {@code cancel} (the agent treats it as "no answer")
 * and the bridge's timeout bounds how long a paused UI can hold the turn.
 * <p>
 * <b>No permission write-back.</b> An elicitation gathers information; it is
 * never a permission decision and never touches JIPipe's automation
 * permission state.
 * <p>
 * <b>Leak discipline.</b> Every request registers itself on completion, and
 * the dialogs dispose themselves when closed. {@link #dispose()} (the
 * workbench's teardown) answers every still-pending request cancelled and
 * disposes its dialogs, so a closed project window cannot leak dialogs or
 * leave a bridge handler blocked.
 */
public class JIPipeDesktopAcpElicitationPresenter extends JIPipeDesktopProjectWorkbenchPanel
        implements AcpElicitationPresenter {

    private static final Logger logger = LoggerFactory.getLogger(JIPipeDesktopAcpElicitationPresenter.class);

    /** sessionId -> the pending requests of that session. */
    private final Map<String, CopyOnWriteArrayList<PendingElicitation>> pendingBySession = new ConcurrentHashMap<>();

    /** True after {@link #dispose()}; new requests are answered cancelled at once. */
    private final AtomicBoolean disposed = new AtomicBoolean(false);

    /**
     * The outcome listener (the AI assistant panel): fired once per finished
     * request with the session id and a human-readable outcome, so the
     * transcript records the question's end whichever presentation path
     * answered it (inline card or fallback dialog). Fired on the finishing
     * thread (EDT for button answers, SDK threads for cancellations); the
     * listener must not block.
     */
    private volatile BiConsumer<String, String> outcomeListener;

    /**
     * The inline renderer (the AI assistant panel). When set, requests are
     * presented as an in-chat card instead of a floating dialog. The sink
     * decides per request whether it can render it (the asked session must be
     * the one the panel currently shows); false falls back to the dialog.
     */
    private volatile ElicitationSink elicitationSink;

    /**
     * The inline ask renderer (implemented by the AI assistant panel). All
     * methods are invoked on the EDT.
     */
    public interface ElicitationSink {
        /**
         * @param ask     the pending request (answered through its methods)
         * @param request the agent's elicitation request
         * @return true when the request was rendered inline (the sink owns it
         *         now); false falls back to the floating dialog
         */
        boolean tryPresentElicitation(PendingElicitationView ask, CreateElicitationRequest request);

        /**
         * Drops the inline card of the given session (the request was answered
         * cancelled via cancelAll/dispose).
         */
        void revokeElicitations(String sessionId);
    }

    /**
     * One pending request as seen by the inline renderer. The renderer calls
     * the answer methods when the user acts; the finish-wins race is handled
     * here, exactly as the dialog path does.
     */
    public interface PendingElicitationView {
        /** @return the request's ACP session id */
        String sessionId();

        /** @return true when the request can no longer be answered */
        boolean isFinished();

        /**
         * Records the user's submitted form: finishes the request (first
         * finish wins) with the {@code accept} outcome and the given content.
         */
        void choose(Map<String, Object> content);

        /** Records the user's explicit decline ({@code decline} outcome). */
        void decline();

        /**
         * Cancels the request without an answer ({@code cancel} outcome): the
         * card's discard or a window close.
         */
        void cancel();
    }

    /**
     * @param workbench the hosting workbench (provides the window)
     */
    public JIPipeDesktopAcpElicitationPresenter(JIPipeDesktopProjectWorkbench workbench) {
        super(workbench);
    }

    @Override
    public void elicit(String sessionId, CreateElicitationRequest request,
                       Consumer<CreateElicitationResponse> answer) {
        if (sessionId == null || sessionId.isBlank()) {
            answer.accept(AcpElicitationBridge.cancelled());
            return;
        }
        PendingElicitation pending = new PendingElicitation(sessionId, request, answer);
        pendingBySession.computeIfAbsent(sessionId, key -> new CopyOnWriteArrayList<>()).add(pending);
        if (disposed.get()) {
            // The workbench is tearing down: the request cannot be presented.
            pending.finish(AcpElicitationBridge.cancelled());
            return;
        }
        // The SDK delivery thread must not build Swing: the presentation is
        // created and shown on the EDT. The active AI panel renders the
        // request inline in the chat; the dialog is the fallback for requests
        // of sessions no panel currently shows.
        SwingUtilities.invokeLater(() -> {
            if (pending.isFinished()) {
                return; // cancelled or disposed while the hop was queued
            }
            ElicitationSink sink = elicitationSink;
            if (sink != null && sink.tryPresentElicitation(pending, request)) {
                return;
            }
            presentDialogOnEdt(pending, request);
        });
    }

    /**
     * Sets the inline renderer (the AI assistant panel). Pass null to detach.
     * All requests then fall back to the dialog again.
     */
    public void setElicitationSink(ElicitationSink sink) {
        this.elicitationSink = sink;
    }

    /** @return the current inline ask sink, or null when requests fall back to the dialog. */
    public ElicitationSink getElicitationSink() {
        return elicitationSink;
    }

    /**
     * Sets the outcome listener: fired once per finished request with the
     * session id and a human-readable outcome ("Question answered" /
     * "Question declined (no answer sent)" / "Question cancelled (no answer
     * sent)"). Pass null to detach. The panel uses this to append the notice
     * to the session's transcript, whichever presentation path answered.
     *
     * @param listener the outcome listener, or null
     */
    public void setOutcomeListener(java.util.function.BiConsumer<String, String> listener) {
        this.outcomeListener = listener;
    }

    /**
     * The ACP session ids that currently have pending elicitations, in the
     * same id space as the permission presenter's pending set (the activity
     * snapshot unions both). A copy: the map is mutated concurrently from the
     * SDK delivery threads.
     *
     * @return an immutable set of the pending session ids, never null
     */
    public Set<String> pendingAcpSessionIds() {
        return Set.copyOf(pendingBySession.keySet());
    }

    @Override
    public void cancelAll(String sessionId) {
        if (sessionId == null) {
            return;
        }
        CopyOnWriteArrayList<PendingElicitation> pendings = pendingBySession.get(sessionId);
        if (pendings == null) {
            return;
        }
        for (PendingElicitation pending : pendings) {
            pending.finish(AcpElicitationBridge.cancelled());
        }
        ElicitationSink sink = elicitationSink;
        if (sink != null) {
            SwingUtilities.invokeLater(() -> sink.revokeElicitations(sessionId));
        }
    }

    /**
     * Answers every still-pending request cancelled and disposes its dialogs.
     * Called by the workbench's teardown so a closed project window leaves no
     * dialogs and no blocked bridge handler. Idempotent.
     */
    public void dispose() {
        if (!disposed.compareAndSet(false, true)) {
            return;
        }
        for (CopyOnWriteArrayList<PendingElicitation> pendings : pendingBySession.values()) {
            for (PendingElicitation pending : pendings) {
                pending.finish(AcpElicitationBridge.cancelled());
            }
        }
        pendingBySession.clear();
    }

    /** Builds and shows one request's dialog on the EDT (the fallback path). */
    private void presentDialogOnEdt(PendingElicitation pending, CreateElicitationRequest request) {
        Window window = getDesktopProjectWorkbench().getWindow();
        Frame frame = window instanceof Frame frameWindow ? frameWindow : null;
        JDialog dialog = new JDialog(frame, "Agent question", false);
        dialog.setDefaultCloseOperation(JDialog.DO_NOTHING_ON_CLOSE);
        JIPipeDesktopAcpElicitationCard card = new JIPipeDesktopAcpElicitationCard(
                request,
                content -> {
                    // Only the finishing call may deliver the answer: if the
                    // request was already finished (cancelAll, dispose, or the
                    // bridge's timeout answered cancelled), the agent never
                    // receives this selection.
                    pending.finish(AcpElicitationBridge.accepted(content));
                },
                () -> pending.finish(AcpElicitationBridge.declined()),
                () -> pending.finish(AcpElicitationBridge.cancelled()));
        // A long form must scroll inside the dialog: the footer stays reachable
        // even when the fields exceed the window height.
        JScrollPane scrollPane = new JScrollPane(card);
        scrollPane.setBorder(null);
        scrollPane.getVerticalScrollBar().setUnitIncrement(16);
        dialog.getContentPane().add(scrollPane, BorderLayout.CENTER);
        dialog.pack();
        // The dialog never grows beyond the window: the form scrolls inside
        // the clamped height instead.
        if (window != null) {
            if (dialog.getWidth() > window.getWidth()) {
                dialog.setSize(window.getWidth(), dialog.getHeight());
            }
            int maxHeight = (int) (window.getHeight() * 0.9);
            if (maxHeight > 0 && dialog.getHeight() > maxHeight) {
                dialog.setSize(dialog.getWidth(), maxHeight);
            }
            dialog.setLocationRelativeTo(window);
        }
        pending.bindDialog(dialog);
        dialog.addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosing(WindowEvent e) {
                // Closing without choosing is a cancellation (protocol: the
                // user dismissed the request without an explicit choice).
                // finish() disposes the dialog (via the single dispose path).
                pending.finish(AcpElicitationBridge.cancelled());
            }
        });
        dialog.setVisible(true);
        // Post-show guard: a cancelAll / dispose could have landed between the
        // pre-show isFinished check and now. The double finish is a no-op on
        // the answer (first finish already won), but the dispose here removes
        // a phantom dialog that would otherwise wait on the user to close it.
        if (pending.isFinished()) {
            dialog.dispose();
        }
    }

    /** One request: its answer consumer, finished exactly once. */
    private final class PendingElicitation implements PendingElicitationView {
        private final String sessionId;
        private final CreateElicitationRequest request;
        private final Consumer<CreateElicitationResponse> answer;
        private final AtomicBoolean finished = new AtomicBoolean(false);
        /** The dialog this request is presented in, set on the EDT just before it is shown. */
        private volatile JDialog dialog;

        private PendingElicitation(String sessionId, CreateElicitationRequest request,
                                   Consumer<CreateElicitationResponse> answer) {
            this.sessionId = sessionId;
            this.request = request;
            this.answer = answer;
        }

        @Override
        public String sessionId() {
            return sessionId;
        }

        /** @return the agent's request this pending ask presents */
        public CreateElicitationRequest request() {
            return request;
        }

        @Override
        public boolean isFinished() {
            return finished.get();
        }

        @Override
        public void choose(Map<String, Object> content) {
            finish(AcpElicitationBridge.accepted(content));
        }

        @Override
        public void decline() {
            finish(AcpElicitationBridge.declined());
        }

        @Override
        public void cancel() {
            finish(AcpElicitationBridge.cancelled());
        }

        /** Binds the dialog that presents this request (so any finish path disposes it). */
        private void bindDialog(JDialog dialog) {
            this.dialog = dialog;
        }

        /** @return true if this call was the first finish (it did the answer). */
        boolean finish(CreateElicitationResponse response) {
            if (!finished.compareAndSet(false, true)) {
                return false;
            }
            removeFromSession();
            // Disposes the dialog on a button click (the first finish) as well
            // as on a window close or cancel: whichever path answers first
            // must not leave the dialog on screen.
            JDialog boundDialog = this.dialog;
            if (boundDialog != null) {
                SwingUtilities.invokeLater(boundDialog::dispose);
            }
            try {
                answer.accept(response);
            } catch (RuntimeException e) {
                // The bridge's consumer never throws (it only latches), but a
                // future consumer must not take the dialog list down with it.
                logger.warn("ACP elicitation answer consumer failed: {}", e.toString(), e);
            }
            fireOutcomeListener(response);
            return true;
        }

        /**
         * Reports the finished request's outcome to the listener (never
         * throws): the transcript records the question's end whichever path
         * answered it.
         */
        private void fireOutcomeListener(CreateElicitationResponse response) {
            java.util.function.BiConsumer<String, String> listener = outcomeListener;
            if (listener == null) {
                return;
            }
            String action = response != null && response.action() != null ? response.action().value() : null;
            String text;
            if (AcpSchema.ElicitationAction.ACCEPT.value().equals(action)) {
                text = "Question answered";
            } else if (AcpSchema.ElicitationAction.DECLINE.value().equals(action)) {
                text = "Question declined (no answer sent)";
            } else {
                text = "Question cancelled (no answer sent)";
            }
            try {
                listener.accept(sessionId, text);
            } catch (RuntimeException e) {
                logger.warn("ACP elicitation outcome listener failed: {}", e.toString(), e);
            }
        }

        private void removeFromSession() {
            CopyOnWriteArrayList<PendingElicitation> pendings = pendingBySession.get(sessionId);
            if (pendings != null) {
                pendings.remove(this);
                if (pendings.isEmpty()) {
                    pendingBySession.remove(sessionId, pendings);
                }
            }
        }
    }
}
