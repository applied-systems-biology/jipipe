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

package org.hkijena.jipipe.desktop.app.chat.ui;

import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.desktop.app.JIPipeDesktopWorkbench;
import org.hkijena.jipipe.desktop.app.JIPipeDesktopWorkbenchPanel;
import org.hkijena.jipipe.desktop.app.chat.api.JIPipeDesktopAcpChatLog;
import org.hkijena.jipipe.desktop.app.chat.api.JIPipeDesktopAcpChatLogEntry;
import org.hkijena.jipipe.desktop.app.chat.api.JIPipeDesktopAcpChatLogEntryCollapsibleStrategy;
import org.hkijena.jipipe.desktop.app.chat.api.JIPipeDesktopAcpEntryType;
import org.hkijena.jipipe.desktop.app.chat.events.JIPipeDesktopAcpChatLogEntriesAddedEvent;
import org.hkijena.jipipe.desktop.app.chat.events.JIPipeDesktopAcpChatLogEntriesAddedEventListener;
import org.hkijena.jipipe.desktop.commons.components.panels.JIPipeDesktopFormPanel;
import org.hkijena.jipipe.utils.UIUtils;

import javax.swing.*;
import java.awt.*;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

/**
 * The host of the ACP chat transcript: it owns the log's row mechanics (the
 * coalesced event queue, the windowed render cap and "show earlier" control,
 * the scroll pinning, and the render-only working row) and delegates ALL
 * per-entry row content to the {@link ChatRowRenderers} registry, one
 * renderer per {@link JIPipeDesktopAcpEntryType}.
 * <p>
 * The host is dumb about content: every entry renders through
 * {@link ChatRowRenderers#forType(JIPipeDesktopAcpEntryType)}, so there is no
 * per-type Swing assembly here. The only per-type handling left is the one the
 * routing needs: a {@code TOOL_CALL} renders a row and registers it in
 * {@link #liveRows} for its updates, and a {@code TOOL_CALL_UPDATE} routes to
 * the registered row ({@link #routeToolCallUpdate}) instead of adding one.
 * <p>
 * Subscribes to the log's entries event. A <em>new</em> entry appends a row;
 * a <em>merged</em> entry (a streamed chunk with the same message id as the
 * last entry) calls the last row's renderer {@code update} in place, so token
 * streaming reads as one growing message rather than a new row per chunk; a
 * cleared log (a history load) re-renders from scratch.
 * <p>
 * <b>EDT contract.</b> The log's entries event is emitted synchronously on
 * whichever thread mutates the log. This UI's feed is Task 7's
 * {@code AcpSessionManager.onUpdate}, which fires on the SDK
 * update-delivery thread (not the EDT), so {@link #onChatLogEntriesAdded}
 * captures the event data it needs (the cleared flag and a copy of the
 * entry list) off the EDT and queues it; a Swing timer applies the queued
 * events coalesced on the EDT (at most one pass per interval). The entry
 * objects themselves stay shared with the log: a merge mutates the last
 * entry in place, so an apply renders the entry's content as it is at apply
 * time (a superset of what it was at emit time) - the last apply always
 * converges to the current state. The caller (e.g. {@code chatUI.append})
 * therefore stays free to run off-EDT; the queue and the coalescing are
 * owned here, in the UI layer.
 * <p>
 * <b>Bounded rendering.</b> Like the progress log's bounded memory, only a
 * tail of the log renders at a time ({@link #MAX_RENDERED_ROWS} rows); the
 * "show earlier" control reveals older rows from the model on demand, and
 * live growth past the cap drops the oldest rendered rows (the model keeps
 * everything). This keeps the per-apply layout cost and the history load
 * time bounded no matter how long a session runs.
 */
public class JIPipeDesktopAcpChatLogUI extends JIPipeDesktopWorkbenchPanel
        implements JIPipeDesktopAcpChatLogEntriesAddedEventListener {

    private final JIPipeDesktopFormPanel formPanel = new JIPipeDesktopFormPanel(JIPipeDesktopFormPanel.WITH_SCROLLING);
    private JIPipeDesktopAcpChatLog chatLog = new JIPipeDesktopAcpChatLog();

    /**
     * The interval between coalesced applies: at most one EDT pass per
     * interval (the same contract the progress log's coalesced batch events
     * use), so a fast token stream costs one relayout per interval instead
     * of one per chunk.
     */
    private static final int APPLY_COALESCE_MS = 100;

    /**
     * The queued event payloads (captured off the EDT, applied coalesced on
     * it). Guarded by itself.
     */
    private final ArrayDeque<QueuedEntriesEvent> queuedEvents = new ArrayDeque<>();

    /**
     * Opens one coalesce window per burst of events: the action drains the
     * queue in one EDT pass. One-shot: an event arriving during (or after)
     * the drain opens the next window.
     */
    private final Timer applyTimer = new Timer(APPLY_COALESCE_MS, e -> applyQueuedEvents());

    /** One queued event's payload. */
    private record QueuedEntriesEvent(boolean cleared, List<JIPipeDesktopAcpChatLogEntry> entries) {
    }

    /**
     * The maximum number of rendered rows (the bounded tail, like the
     * progress log's bounded memory: only a tail of recent records is held).
     * Rows beyond it stay in the log model and come back through the "show
     * earlier" control.
     */
    private static final int MAX_RENDERED_ROWS = 300;

    /**
     * How many earlier rows one click on "show earlier" reveals (and how
     * much the render cap grows with it: an explicit expansion is the
     * user opting into more rendered rows).
     */
    private static final int EXPAND_STEP = 250;

    /**
     * The model index of the first rendered entry: the log renders the
     * window {@code [windowStart, entries.size())}.
     */
    private int windowStart;

    /**
     * The current render cap (starts at {@link #MAX_RENDERED_ROWS}; every
     * "show earlier" click grows it by {@link #EXPAND_STEP}).
     */
    private int renderedCap = MAX_RENDERED_ROWS;

    /**
     * The component count of each rendered row (front = oldest row), so the
     * oldest rows can be dropped from the front when the window outgrows
     * the cap. Every rendered row is one wide form component, so this is
     * one per row, but the count is measured (never assumed) so the trim
     * stays exact no matter how many components a row occupies.
     */
    private final ArrayDeque<Integer> renderedRowComponents = new ArrayDeque<>();

    /**
     * The "show earlier" control (rendered as the first row whenever
     * {@code windowStart > 0}).
     */
    private final JButton showEarlierButton = UIUtils.createButton("Show earlier messages",
            JIPipe.RESOURCES.getIcon16("actions/caret-up.png"), this::expandEarlier);

    /**
     * Whether the "show earlier" control is currently rendered.
     */
    private boolean showEarlierRendered;

    /**
     * The last rendered entry, by identity - the streaming-merge target.
     */
    private JIPipeDesktopAcpChatLogEntry lastRenderedEntry;

    /**
     * The component of the last rendered row (the row the streaming merge
     * updates in place), or null when the last rendered entry has no
     * updatable row (a routed tool-call update, or nothing rendered yet).
     */
    private JComponent lastRenderedRow;

    /**
     * The renderer that built {@link #lastRenderedRow}, so a streamed merge
     * can call its {@code update} in place. Null alongside
     * {@link #lastRenderedRow}.
     */
    private ChatRowRenderer lastRenderedRenderer;

    /**
     * The live flag the last rendered row was created with, forwarded to the
     * merge's {@code update} (a row restored from history stays a history
     * row on update, and a live row keeps its measured-state rights).
     */
    private boolean lastRenderedLive;

    /**
     * The rendered tool-call rows of the current window, keyed by tool call
     * id (a null id maps to the empty string). A TOOL_CALL_UPDATE routes to
     * the row whose id matches ({@link #routeToolCallUpdate}) instead of
     * adding a row. Cleared on every window rebuild ({@link #renderWindow})
     * and session boundary (the cleared event), so a rebuilt window routes
     * fresh against its own rows and a new session cannot catch a previous
     * session's update; pruned on the front trim ({@link #trimRenderedRows})
     * so it tracks exactly the rendered window's rows and does not grow with
     * the session.
     */
    private final Map<String, ToolCallRow> liveRows = new HashMap<>();

    /**
     * The entries whose thought/plan rows the user has EXPANDED, identity-
     * keyed (UI-only: it is never persisted). Windowed rendering re-creates
     * the rows of the rendered window, and a row is rebuilt collapsed by
     * default, so this set is what makes the user's expansion survive a
     * rebuild: on render, a row whose entry is in the set is re-expanded
     * (in {@link #renderRow}). A session reload (a cleared log)
     * creates fresh entry objects, so the set is cleared there and a
     * restored session legitimately starts collapsed.
     */
    private final Set<JIPipeDesktopAcpChatLogEntry> expandedEntries =
            Collections.newSetFromMap(new IdentityHashMap<>());

    /**
     * The working-label supplier (driven by the chat UI's busy state), or
     * null when no working row should show. The supplier is called on the
     * EDT only (every caller of {@link #syncWorkingRow} runs there).
     */
    private Supplier<String> workingLabel = null;

    /**
     * The currently shown working row (the render-only spinner at the end
     * of the transcript), or null. The row NEVER enters the chat log model
     * and is not part of {@link #renderedRowComponents}: it is detached
     * before every batch applies (so streamed rows land before it and the
     * per-entry component accounting stays exact) and re-added last after
     * it. The instance survives a detach/re-add cycle, so the elapsed clock
     * measures one busy episode.
     */
    private JIPipeDesktopAcpWorkingRow workingRow;

    public JIPipeDesktopAcpChatLogUI(JIPipeDesktopWorkbench workbench) {
        super(workbench);
        this.applyTimer.setRepeats(false);
        this.chatLog.getEntriesAddedEventEmitter().subscribe(this);
        initialize();
    }

    private void initialize() {
        setLayout(new BorderLayout());
        add(formPanel, BorderLayout.CENTER);
    }

    public JIPipeDesktopAcpChatLog getChatLog() {
        return chatLog;
    }

    public void setChatLog(JIPipeDesktopAcpChatLog chatLog) {
        if (this.chatLog != chatLog) {
            this.chatLog.getEntriesAddedEventEmitter().unsubscribe(this);
            this.chatLog = chatLog;
            this.chatLog.getEntriesAddedEventEmitter().subscribe(this);
            reloadChatLog();
        }
    }

    public void reloadChatLog() {
        // A reload replaces the rendered state wholesale: queued events of
        // the old state must not apply afterwards, and the render cap
        // returns to its default.
        synchronized (queuedEvents) {
            queuedEvents.clear();
        }
        renderedCap = MAX_RENDERED_ROWS;
        renderWindow(Math.max(0, chatLog.getEntries().size() - renderedCap));
        // renderWindow's wholesale clear also detached the working row:
        // re-align it with the current working label (it keeps its elapsed
        // clock; a reload within one busy episode does not restart it).
        syncWorkingRow(formPanel.getContentPanel());
        // A history load lands at the bottom (the rows no longer scroll
        // individually).
        scrollToEnd();
    }

    /**
     * Sets the working-label supplier: while it returns a non-null label,
     * the working row (a render-only spinner with the elapsed time) shows
     * as the LAST row of the transcript; a null result removes it. The row
     * never enters the chat log model (render-only: it is never persisted).
     * <p>
     * Must be called on the EDT.
     *
     * @param supplier the label supplier, or null (no working row)
     */
    public void setWorkingSupplier(Supplier<String> supplier) {
        this.workingLabel = supplier;
        syncWorkingRow(formPanel.getContentPanel());
    }

    /**
     * Aligns the working row with the current working label: a null label
     * removes the row; a non-null label creates it (once per busy episode,
     * the elapsed clock starts at its construction) or updates the label of
     * the existing one, and ensures it is the LAST component of the content
     * panel. The row is added directly to the content panel with the same
     * GridBagLayout constraints the rows use (a wide row); its gridy is
     * beyond every entry row (empty grid rows have zero height - the same
     * property the form's front-trimming relies on), so it stays last no
     * matter how many entries are rendered.
     *
     * @param contentPanel the form panel's content panel
     * ({@code formPanel.getContentPanel()})
     */
    private void syncWorkingRow(JPanel contentPanel) {
        String label = workingLabel == null ? null : workingLabel.get();
        if (label == null) {
            if (workingRow != null) {
                contentPanel.remove(workingRow);
                workingRow = null;
                contentPanel.revalidate();
                contentPanel.repaint();
            }
            return;
        }
        if (workingRow == null) {
            workingRow = new JIPipeDesktopAcpWorkingRow(label);
        } else {
            // A label change while busy (e.g. the agent's display name
            // arriving mid-open): update the row in place; the elapsed
            // clock keeps running.
            workingRow.setLabel(label);
        }
        if (workingRow.getParent() != contentPanel) {
            contentPanel.add(workingRow);
        }
        // The grid row is re-stamped on EVERY sync, not only on attach: rows
        // added while the working row was detached (a batch re-adds it after
        // the rows landed) would otherwise leave it at its previous grid row,
        // stranded in the middle of the transcript (#1423).
        stampAsLastRow(formPanel, workingRow);
        contentPanel.revalidate();
        contentPanel.repaint();
    }

    /**
     * Stamps a component as the LAST grid row of the form (a wide row), i.e.
     * beyond every entry row: empty grid rows have zero height, so the
     * component follows the last rendered row no matter how many rows exist.
     * Re-applied on every sync, so a row added after the component does not
     * leave it behind.
     * <p>
     * The grid row comes from the form's own row counter, which is the source
     * of truth for where the next row goes: a component that takes the
     * counter's row without consuming it would be shared with the next row
     * (two components in one grid row are laid out stacked, and the form's
     * preferred height then under-reports).
     *
     * @param formPanel the form panel
     * @param component the component to stamp
     */
    static void stampAsLastRow(JIPipeDesktopFormPanel formPanel, JComponent component) {
        GridBagConstraints constraints = new GridBagConstraints();
        constraints.gridx = 0;
        constraints.gridy = formPanel.getNumRows();
        constraints.gridwidth = 2;
        constraints.weightx = 1;
        constraints.fill = GridBagConstraints.HORIZONTAL;
        constraints.insets = UIUtils.UI_PADDING;
        formPanel.getContentPanel().add(component, constraints);
        formPanel.reserveRow(constraints.gridy);
    }

    /**
     * Stamps a component as the FIRST grid row of the form (row 0). Used for
     * the "show earlier" control: grid row 0 is the free row the front trim
     * leaves behind, so the control lands above the transcript without an
     * empty grid row in between.
     *
     * @param formPanel the form panel
     * @param component the component to stamp
     */
    static void stampAsFirstRow(JIPipeDesktopFormPanel formPanel, JComponent component) {
        GridBagConstraints constraints = new GridBagConstraints();
        constraints.gridx = 0;
        constraints.gridy = 0;
        constraints.gridwidth = 2;
        constraints.weightx = 1;
        constraints.fill = GridBagConstraints.HORIZONTAL;
        constraints.insets = UIUtils.UI_PADDING;
        formPanel.getContentPanel().add(component, constraints, 0);
        // The control takes grid row 0: when the form has no rows yet, its
        // row counter must start past the control, or the next row would land
        // on the same grid row. A re-stamp (the form already has rows) is a
        // no-op: row 0 was reserved when the control first appeared.
        if (formPanel.getNumRows() == 0) {
            formPanel.reserveRow(0);
        }
    }

    /**
     * Marks a row for a layout pass of its own: the row is invalidated
     * (itself, not only upwards) and revalidated, and a revalidate is
     * scheduled for the next event loop tick.
     * <p>
     * A row whose preferred size changed after its re-measure must be laid
     * out again. The immediate invalidate is not enough on its own, in two
     * different ways (both seen in #1423):
     * <ul>
     *     <li>{@code revalidate()} propagates upwards only while the
     *     ancestors are valid, so a pending add or remove (an ancestor
     *     already invalid) stops the propagation at the first invalid
     *     ancestor, and the later validation descends only into INVALID
     *     children ({@code Container.validateTree}). The row then keeps its
     *     old height while its preferred size already grew.</li>
     *     <li>A re-measure can run DURING a layout pass: the row's body is
     *     resized by the very pass that changed its width, and the resize
     *     event dispatches the re-measure synchronously inside that pass.
     *     The row's invalidation is then absorbed by the pass, and the pass
     *     marks the row valid again on its exit ({@code validateTree} ends
     *     with {@code validate()}) - the new height would never be laid out
     *     until some unrelated resize happened to re-run it. The transcript
     *     freezes at the pre-resize row heights, a narrow window showing a
     *     clipped body and a wider one a blank band.</li>
     * </ul>
     * The deferred revalidate runs after the pass has finished, so it always
     * re-invalidates the row against a settled tree and the following pass
     * applies the new pin. It costs at most one extra layout pass and
     * cannot loop: the re-measure only fires on a width change, and a
     * height-only re-layout does not change the width.
     *
     * @param row the row whose content changed
     */
    static void markRowForLayout(JComponent row) {
        row.revalidate();
        row.invalidate();
        SwingUtilities.invokeLater(row::revalidate);
    }

    /**
     * Detaches the working row from the content panel without discarding
     * the instance (no revalidation: the caller applies a batch right
     * after, whose own revalidate covers the change). Called immediately
     * before a batch applies, so streamed rows land before the row and the
     * per-entry component accounting ({@link #renderedRowComponents})
     * stays exact; {@link #syncWorkingRow} re-adds it at the end.
     */
    private void detachWorkingRow() {
        if (workingRow != null && workingRow.getParent() != null) {
            formPanel.getContentPanel().remove(workingRow);
        }
    }

    @Override
    public void onChatLogEntriesAdded(JIPipeDesktopAcpChatLogEntriesAddedEvent event) {
        // The event is emitted synchronously on the thread that mutated the
        // log - for this UI that is the SDK update-delivery thread via
        // AcpSessionManager.onUpdate (Task 7), not the EDT. Capture what the
        // apply needs (the cleared flag, a copy of the entry list) off the
        // EDT, then queue it instead of hopping per event: the applies are
        // coalesced to at most one EDT pass per interval (the same contract
        // the progress log's coalesced batch events use), so a fast token
        // stream costs one relayout per interval instead of one per chunk.
        // The entry objects stay shared with the log (a merge mutates the
        // last one in place), so an apply renders the entry's content at
        // apply time; the last apply always converges to the current state.
        QueuedEntriesEvent queued = new QueuedEntriesEvent(event.isCleared(),
                new ArrayList<>(event.getEntries()));
        synchronized (queuedEvents) {
            queuedEvents.addLast(queued);
        }
        // start() on a running timer does not restart its delay, so
        // continuous streaming cannot starve the apply: the window that is
        // open fires, and the next event opens the next window.
        if (!applyTimer.isRunning()) {
            applyTimer.start();
        }
    }

    /**
     * Applies every queued event in one EDT pass (the coalesce timer's
     * action). The viewport pin decision is made once from the pre-batch
     * state (the on-screen state the user is looking at); the per-event
     * scrolls are suppressed during the drain and replaced by one scroll at
     * the end, so a batch costs one relayout pass and one scroll.
     */
    private void applyQueuedEvents() {
        List<QueuedEntriesEvent> batch;
        synchronized (queuedEvents) {
            if (queuedEvents.isEmpty()) {
                return;
            }
            batch = new ArrayList<>(queuedEvents);
            queuedEvents.clear();
        }
        boolean pin = isNearBottom();
        boolean anyUnconditionalScroll = false;
        // The working row is detached while the batch applies: streamed
        // rows land before it, and the per-entry component accounting
        // (renderedRowComponents, read by the front trim) stays exact.
        // syncWorkingRow re-adds it as the last row below.
        detachWorkingRow();
        for (QueuedEntriesEvent queued : batch) {
            anyUnconditionalScroll |= applyEntries(queued.cleared(), queued.entries());
        }
        trimRenderedRows();
        // The batch owns the layout: adding rows only invalidates, and a
        // streamed update only re-sets a row's content, so without this the
        // changes stay un-laid-out until an unrelated relayout (a resize, a
        // toggle) happens to validate them.
        JPanel contentPanel = formPanel.getContentPanel();
        contentPanel.revalidate();
        contentPanel.repaint();
        syncWorkingRow(contentPanel);
        if (pin || anyUnconditionalScroll) {
            scrollToEnd();
        }
    }

    /**
     * Renders one entry (delegating its row to the registry) and records
     * its component count (for the front trim).
     *
     * @param entry the entry to render
     * @param live  whether the entry entered through the live streaming
     *              path (true) or was restored from history (false)
     * @return whether the rendered row is a scroll anchor (see
     *         {@link #renderRow})
     */
    private boolean renderEntry(JIPipeDesktopAcpChatLogEntry entry, boolean live) {
        JPanel contentPanel = formPanel.getContentPanel();
        int before = contentPanel.getComponentCount();
        boolean anchor = renderRow(entry, live);
        renderedRowComponents.addLast(contentPanel.getComponentCount() - before);
        return anchor;
    }

    /**
     * Drops the oldest rendered rows while the window outgrows the render
     * cap: their components are removed from the front of the form (the
     * rows stay in the log model; {@code windowStart} advances so the "show
     * earlier" control can bring them back).
     */
    private void trimRenderedRows() {
        int excess = renderedRowComponents.size() - renderedCap;
        if (excess <= 0) {
            return;
        }
        JPanel contentPanel = formPanel.getContentPanel();
        // Rows are removed through the form panel: its row counter stays the
        // source of truth, so the next appended row lands beyond every
        // remaining row instead of on one of them (a shared grid row stacks
        // the components and under-reports the form's preferred height).
        // The "show earlier" button (when rendered) occupies the first slot
        // and stays, so it is re-stamped afterwards.
        boolean showEarlierWasRendered = showEarlierRendered;
        if (showEarlierWasRendered) {
            contentPanel.remove(showEarlierButton);
            showEarlierRendered = false;
        }
        for (int i = 0; i < excess; i++) {
            int count = renderedRowComponents.pollFirst();
            for (int c = 0; c < count; c++) {
                formPanel.removeFirstRow();
            }
            windowStart++;
        }
        if (showEarlierWasRendered) {
            stampAsFirstRow(formPanel, showEarlierButton);
            showEarlierRendered = true;
        }
        if (windowStart > 0 && !showEarlierRendered) {
            // Live growth pushed the window past the cap: the control must
            // appear (grid row 0 is empty now, so it lands at the top).
            stampAsFirstRow(formPanel, showEarlierButton);
            showEarlierRendered = true;
        }
        // The trimmed rows are detached now: drop their tool-call rows from
        // the routing map so it stays the rendered window's rows (a stray
        // update routed to a detached row is only a harmless no-op, but the
        // map should not keep growing with the session).
        liveRows.values().removeIf(row -> row.getParent() == null);
        contentPanel.revalidate();
        contentPanel.repaint();
    }

    /**
     * Reveals earlier rows: grows the render cap and the window by one step
     * and rebuilds the rendered rows from the log model. The content that
     * was visible stays under the viewport (the newly revealed rows sit
     * above it).
     */
    private void expandEarlier() {
        JViewport viewport = formPanel.getScrollPane().getViewport();
        int oldHeight = viewport.getView() != null ? viewport.getView().getHeight() : 0;
        int oldY = viewport.getViewPosition().y;
        renderedCap += EXPAND_STEP;
        renderWindow(Math.max(0, windowStart - EXPAND_STEP));
        // renderWindow's wholesale clear also detached the working row:
        // re-align it with the current working label.
        syncWorkingRow(formPanel.getContentPanel());
        // The restore needs the POST-layout height: run after the revalidate
        // triggered by the rebuild has been processed.
        SwingUtilities.invokeLater(() -> {
            if (viewport.getView() == null) {
                return;
            }
            int newHeight = viewport.getView().getHeight();
            viewport.setViewPosition(new Point(viewport.getViewPosition().x,
                    Math.max(0, oldY + newHeight - oldHeight)));
        });
    }

    /**
     * Rebuilds the rendered rows from the log model for the window starting
     * at {@code from} (always the history path: {@code live = false}).
     *
     * @param from the model index of the first rendered entry
     */
    private void renderWindow(int from) {
        formPanel.clear();
        lastRenderedEntry = null;
        lastRenderedRow = null;
        lastRenderedRenderer = null;
        lastRenderedLive = false;
        liveRows.clear();
        renderedRowComponents.clear();
        showEarlierRendered = false;
        windowStart = Math.max(0, from);
        List<JIPipeDesktopAcpChatLogEntry> entries = chatLog.getEntries();
        if (windowStart > 0) {
            formPanel.addWideToForm(showEarlierButton);
            showEarlierRendered = true;
        }
        for (int i = windowStart; i < entries.size(); i++) {
            renderEntry(entries.get(i), false);
        }
    }

    /**
     * Applies one event's entries on the EDT: a cleared log resets the rows
     * and renders the new entries (history, {@code live = false});
     * otherwise a merged entry (same identity as the last rendered entry)
     * updates the last row in place through its renderer's {@code update},
     * and a new entry renders a new row (the live path, {@code live = true}).
     * <p>
     * Never scrolls: within a coalesced batch the intermediate viewport
     * states are not laid out, so scrolling is owned by {@link
     * #applyQueuedEvents}.
     *
     * @param cleared the event's cleared flag (a history load)
     * @param entries a copy of the event's entry list, taken off the EDT
     *                (the entry objects themselves are shared with the log)
     * @return whether the event rendered a row that wants an unconditional
     *         scroll to the bottom (a fresh anchor row; inline-activity
     *         rows only pin when already near the bottom)
     */
    private boolean applyEntries(boolean cleared, List<JIPipeDesktopAcpChatLogEntry> entries) {
        if (cleared) {
            formPanel.clear();
            lastRenderedEntry = null;
            lastRenderedRow = null;
            lastRenderedRenderer = null;
            lastRenderedLive = false;
            // A session boundary: the window's tool-call routing starts
            // fresh (a call from the previous session must not catch an
            // update from this one), and the restored session's entries are
            // fresh objects, so the expansion state (identity-keyed) resets
            // too (a restored session starts collapsed).
            liveRows.clear();
            expandedEntries.clear();
            renderedRowComponents.clear();
            showEarlierRendered = false;
            // A history load is a session boundary: the render cap returns
            // to its default (a user expansion applied to the previous
            // session's reading, not to the next one).
            renderedCap = MAX_RENDERED_ROWS;
            // The bounded tail: only the last rows render; everything older
            // stays in the log model and comes back through the "show
            // earlier" control.
            windowStart = Math.max(0, entries.size() - renderedCap);
            if (windowStart > 0) {
                formPanel.addWideToForm(showEarlierButton);
                showEarlierRendered = true;
            }
            for (int i = windowStart; i < entries.size(); i++) {
                renderEntry(entries.get(i), false);
            }
            // A history load lands at the bottom.
            return !entries.isEmpty();
        }
        if (entries.isEmpty()) {
            return false;
        }
        JIPipeDesktopAcpChatLogEntry entry = entries.get(0);
        if (entry == lastRenderedEntry) {
            // A streamed merge updated the last row in place: call its
            // renderer's update on the last row (the renderer re-derives the
            // row's content from the entry's CURRENT state, so coalesced
            // intermediate chunks are skipped safely). The forwarded live
            // flag is the one the row was RENDERED with (lastRenderedLive),
            // not this apply's: the contract carries the row's origin, not
            // the update's, so a history row merged into later stays a
            // history row. The pin decision for the whole batch was made
            // before the drain (a user who scrolled up to read earlier
            // messages is not yanked back down mid-stream).
            if (lastRenderedRow != null && lastRenderedRenderer != null) {
                lastRenderedRenderer.update(lastRenderedRow, entry, lastRenderedLive);
            }
            return false;
        } else {
            // A genuinely new row (the streaming path: live = true).
            return renderEntry(entry, true);
        }
    }

    /**
     * Renders one entry through its registry renderer, or routes it into an
     * already-rendered row. Never scrolls: within a coalesced batch the
     * intermediate viewport states are not laid out, so scrolling is owned
     * by {@link #applyQueuedEvents}.
     * <p>
     * A {@code TOOL_CALL_UPDATE} does not add a row: it routes to the
     * rendered call row for the same tool call id
     * ({@link #routeToolCallUpdate}) and is dropped silently when none
     * matches (the call scrolled out of the window, a history boundary, or
     * an unknown id). Every other entry (including a fresh {@code TOOL_CALL},
     * which is registered for its updates) renders one wide row via
     * {@link ChatRowRenderers#forType(JIPipeDesktopAcpEntryType)}.
     *
     * @param entry the entry to render
     * @param live  whether the entry entered through the live streaming
     *              path (true) or was restored from history (false)
     * @return whether the rendered row is a scroll anchor: a freshly
     *         rendered standalone (always-shown) row, so a new message or
     *         notice is a fresh bottom anchor, while the inline-activity
     *         rows (the tool one-liner and the thought/plan blocks) only
     *         follow the batch's pin decision
     */
    private boolean renderRow(JIPipeDesktopAcpChatLogEntry entry, boolean live) {
        JIPipeDesktopAcpEntryType type = entry.getType();
        lastRenderedEntry = entry;

        if (type == JIPipeDesktopAcpEntryType.TOOL_CALL && entry.isToolCallUpdate()) {
            // Route the update into the rendered call's row in place. An
            // update has no updatable row of its own, so it is not the merge
            // target.
            routeToolCallUpdate(liveRows, entry, live);
            lastRenderedRow = null;
            lastRenderedRenderer = null;
            return false;
        }

        ChatRowRenderer renderer = ChatRowRenderers.forType(type);
        JComponent row = renderer.render(entry, live);
        formPanel.addWideToForm(row);

        lastRenderedRow = row;
        lastRenderedRenderer = renderer;
        lastRenderedLive = live;

        if (row instanceof ThinkingRow thinkingRow) {
            // Let the host learn about the user's toggles (to add or remove
            // the entry from the expansion set), and restore the expansion if
            // it survived this rebuild (the row was just created collapsed).
            // Only restored rows call setExpanded; nothing else does.
            thinkingRow.setExpansionListener(value -> {
                if (value) {
                    expandedEntries.add(entry);
                } else {
                    expandedEntries.remove(entry);
                }
            });
            if (expandedEntries.contains(entry)) {
                thinkingRow.setExpanded(true);
            }
        }

        if (type == JIPipeDesktopAcpEntryType.TOOL_CALL) {
            // Register the rendered call for its TOOL_CALL_UPDATEs, on both
            // the history and the live path: a restored transcript replays
            // the call and its updates as separate entries, and the updates
            // must find the rendered row to flip its status. The id is the
            // map key; a null id (an agent that names no call id) maps to
            // the empty string.
            String id = entry.getToolCallId();
            liveRows.put(id != null ? id : "", (ToolCallRow) row);
        }

        // The return has a SECOND meaning besides "a row was rendered": it
        // is the row's scroll-anchor eligibility (see the method Javadoc).
        // It is derived from the type's collapsible strategy, so a
        // Default-strategy row (PLAN, STATUS, TOOL_CALL, AGENT_THOUGHT) is
        // NOT an anchor. This deliberately diverges from the old plain-row
        // path, which anchored every new row (including PLAN rows): an
        // inline-activity row arriving while the user is scrolled up should
        // not yank them back to the bottom; only a fresh standalone message
        // or notice is a hard anchor.
        return type != null
                && type.getCollapsibleStrategy() == JIPipeDesktopAcpChatLogEntryCollapsibleStrategy.AlwaysShown;
    }

    /**
     * Routes one {@code TOOL_CALL_UPDATE} to the rendered call row for the
     * same tool call id and applies it in place. This is the pure, headless
     * seam the host's live routing reduces to (extracted for testability):
     * it takes the window's rendered-row map and the update, and either finds
     * the matching row (by {@link ToolCallRow#matches(String)}, which is
     * null-safe so a null-id update finds the null-id row), applies the
     * update to it, and returns it; or finds no match and returns null (the
     * update is silently dropped - no orphan row, no NPE).
     * <p>
     * The caller does not need the result: it is returned so a test can
     * assert which row the update landed on. Applying a terminal update may
     * append a measured duration, but only for a row that saw the pending
     * state live (the {@code live} flag plus the row's own start stamp); the
     * flag is forwarded to {@link ToolCallRow#applyUpdate}.
     *
     * @param liveRows the rendered tool-call rows of the current window,
     *                 keyed by tool call id
     * @param update   the TOOL_CALL_UPDATE entry to route
     * @param live     the live flag to forward to the row's
     *                 {@link ToolCallRow#applyUpdate}
     * @return the row the update was applied to, or null when no rendered
     *         row matches (the update is dropped)
     */
    static ToolCallRow routeToolCallUpdate(Map<String, ToolCallRow> liveRows,
                                           JIPipeDesktopAcpChatLogEntry update,
                                           boolean live) {
        if (update == null || liveRows == null || liveRows.isEmpty()) {
            return null;
        }
        for (ToolCallRow row : liveRows.values()) {
            if (row.matches(update.getToolCallId())) {
                row.applyUpdate(update, live);
                return row;
            }
        }
        return null;
    }

    private void scrollToEnd() {
        UIUtils.invokeScrollToBottom(formPanel.getScrollPane());
    }

    /**
     * Tolerance for "near the bottom" when deciding whether a merge should
     * keep the viewport pinned: a few dozen pixels absorbs fractional heights
     * and a one-line scroll without yanking the user back down.
     */
    private static final int SCROLL_PIN_TOLERANCE_PX = 40;

    /**
     * @return whether the form's scroll viewport is at (or within
     *         {@link #SCROLL_PIN_TOLERANCE_PX} of) the bottom. Read on the
     *         EDT just before the merge re-render grows the content, so it
     *         reflects the on-screen state the user is looking at; a null or
     *         not-yet-realized scroll pane counts as "at the bottom"
     *         (nothing to preserve).
     */
    private boolean isNearBottom() {
        JViewport viewport = formPanel.getScrollPane().getViewport();
        if (viewport.getView() == null) {
            return true;
        }
        int max = viewport.getView().getPreferredSize().height;
        int current = viewport.getViewPosition().y;
        int visible = viewport.getSize().height;
        return current + visible >= max - SCROLL_PIN_TOLERANCE_PX;
    }
}
