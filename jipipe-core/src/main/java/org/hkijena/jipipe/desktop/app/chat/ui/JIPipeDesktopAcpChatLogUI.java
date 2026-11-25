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
import org.hkijena.jipipe.desktop.app.chat.api.JIPipeDesktopAcpEntryType;
import org.hkijena.jipipe.desktop.app.chat.content.JIPipeDesktopAcpMarkdownContentUI;
import org.hkijena.jipipe.desktop.app.chat.content.JIPipeDesktopAcpTextContentUI;
import org.hkijena.jipipe.desktop.app.chat.events.JIPipeDesktopAcpChatLogEntriesAddedEvent;
import org.hkijena.jipipe.desktop.app.chat.events.JIPipeDesktopAcpChatLogEntriesAddedEventListener;
import org.hkijena.jipipe.desktop.commons.components.panels.JIPipeDesktopFormPanel;
import org.hkijena.jipipe.utils.CustomStateLessToggleButton;
import org.hkijena.jipipe.utils.StringUtils;
import org.hkijena.jipipe.utils.ThemeUtils;
import org.hkijena.jipipe.utils.UIUtils;

import javax.swing.*;
import java.awt.*;
import java.awt.event.ComponentAdapter;
import java.awt.event.ComponentEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.function.Supplier;

/**
 * Renders the ACP chat log: one form row per {@link JIPipeDesktopAcpChatLogEntry}
 * (icon + title + optional secondary title, a copy button when the entry has
 * content, and the content rendered inline below).
 * <p>
 * Subscribes to the log's entries event. A <em>new</em> entry appends a row;
 * a <em>merged</em> entry (a streamed chunk with the same message id as the
 * last entry) updates the last row's content in place, so token streaming
 * reads as one growing message rather than a new row per chunk; a cleared log
 * (a history load) re-renders from scratch. Extracted and simplified from the
 * donated {@code JIPipeDesktopChatLogUI}: the attachment chips, the
 * structured-input renderers, the detail-expander toggle (none exist on
 * master), and the separate "active status" spinner (ACP streaming is handled
 * by the merge, not a progress preview) are not ported - content is rendered
 * inline.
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
     * the cap.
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
     * The content panel of the last rendered row (null when the last row has
     * no content). A streamed merge re-renders this panel in place.
     */
    private JPanel lastContentHolder;
    /**
     * The last rendered entry, by identity - the merge target.
     */
    private JIPipeDesktopAcpChatLogEntry lastRenderedEntry;
    /**
     * The currently open tool-call group row (consecutive TOOL_CALL and
     * TOOL_CALL_UPDATE entries collapse into one row, OpenCode-style), or
     * null when the last rendered row is not a tool group. Any non-tool
     * entry closes the group.
     */
    private ToolGroupRow currentToolGroup;
    /** The open thinking block (consecutive AGENT_THOUGHT entries), or null. */
    private ThinkingRow currentThinkingRow;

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
            GridBagConstraints constraints = new GridBagConstraints();
            constraints.gridx = 0;
            constraints.gridy = contentPanel.getComponentCount();
            constraints.gridwidth = 2;
            constraints.weightx = 1;
            constraints.fill = GridBagConstraints.HORIZONTAL;
            constraints.insets = UIUtils.UI_PADDING;
            contentPanel.add(workingRow, constraints);
            contentPanel.revalidate();
            contentPanel.repaint();
        }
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
        // The batch owns the layout: adding rows only invalidates, and some
        // applies (a new plain row) leave nothing else that revalidates, so
        // without this the rows stay invisible until an unrelated relayout
        // (a resize, a toggle) happens to validate them.
        JPanel contentPanel = formPanel.getContentPanel();
        contentPanel.revalidate();
        contentPanel.repaint();
        syncWorkingRow(contentPanel);
        if (pin || anyUnconditionalScroll) {
            scrollToEnd();
        }
    }

    /**
     * Renders one entry and records its component count (for the front
     * trim).
     *
     * @param entry the entry to render
     * @return whether the rendered row wants an unconditional scroll (see
     *         {@link #renderRow})
     */
    private boolean renderEntry(JIPipeDesktopAcpChatLogEntry entry) {
        JPanel contentPanel = formPanel.getContentPanel();
        int before = contentPanel.getComponentCount();
        boolean unconditional = renderRow(entry);
        renderedRowComponents.addLast(contentPanel.getComponentCount() - before);
        return unconditional;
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
        // The "show earlier" button (when rendered) occupies the first slot
        // and stays.
        int removeIndex = showEarlierRendered ? 1 : 0;
        for (int i = 0; i < excess; i++) {
            int count = renderedRowComponents.pollFirst();
            for (int c = 0; c < count; c++) {
                contentPanel.remove(removeIndex);
            }
            windowStart++;
        }
        if (windowStart > 0 && !showEarlierRendered) {
            // Live growth pushed the window past the cap: the control must
            // appear (grid row 0 is empty now, so it lands at the top).
            GridBagConstraints constraints = new GridBagConstraints();
            constraints.gridx = 0;
            constraints.gridy = 0;
            constraints.gridwidth = 2;
            constraints.weightx = 1;
            constraints.fill = GridBagConstraints.HORIZONTAL;
            constraints.insets = UIUtils.UI_PADDING;
            contentPanel.add(showEarlierButton, constraints, 0);
            showEarlierRendered = true;
        }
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
     * at {@code from}.
     *
     * @param from the model index of the first rendered entry
     */
    private void renderWindow(int from) {
        formPanel.clear();
        lastContentHolder = null;
        lastRenderedEntry = null;
        currentToolGroup = null;
        currentThinkingRow = null;
        renderedRowComponents.clear();
        showEarlierRendered = false;
        windowStart = Math.max(0, from);
        List<JIPipeDesktopAcpChatLogEntry> entries = chatLog.getEntries();
        if (windowStart > 0) {
            formPanel.addWideToForm(showEarlierButton);
            showEarlierRendered = true;
        }
        for (int i = windowStart; i < entries.size(); i++) {
            renderEntry(entries.get(i));
        }
    }

    /**
     * Applies one event's entries on the EDT: a cleared log resets the rows
     * and renders the new entries; otherwise a merged entry (same identity
     * as the last rendered entry) updates the last row in place and a new
     * entry renders a new row.
     * <p>
     * Never scrolls: within a coalesced batch the intermediate viewport
     * states are not laid out, so scrolling is owned by {@link
     * #applyQueuedEvents}.
     *
     * @param cleared the event's cleared flag (a history load)
     * @param entries a copy of the event's entry list, taken off the EDT
     *                (the entry objects themselves are shared with the log)
     * @return whether the event rendered a row that wants an unconditional
     *         scroll to the bottom (a new plain row; grouped rows and
     *         thought rows only pin when already near the bottom)
     */
    private boolean applyEntries(boolean cleared, List<JIPipeDesktopAcpChatLogEntry> entries) {
        if (cleared) {
            formPanel.clear();
            lastContentHolder = null;
            lastRenderedEntry = null;
            currentToolGroup = null;
            currentThinkingRow = null;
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
            boolean unconditional = false;
            for (int i = windowStart; i < entries.size(); i++) {
                unconditional |= renderEntry(entries.get(i));
            }
            // A history load lands at the bottom.
            return !entries.isEmpty();
        }
        if (entries.isEmpty()) {
            return false;
        }
        JIPipeDesktopAcpChatLogEntry entry = entries.get(0);
        if (entry == lastRenderedEntry) {
            // A streamed merge updated the last row in place: re-render its
            // content without adding a row. The pin decision for the whole
            // batch was made before the drain (a user who scrolled up to
            // read earlier messages is not yanked back down mid-stream).
            if (lastContentHolder != null) {
                lastContentHolder.removeAll();
                JComponent content = contentComponent(entry);
                if (content != null) {
                    lastContentHolder.add(content, BorderLayout.CENTER);
                }
                lastContentHolder.revalidate();
                lastContentHolder.repaint();
            } else if (entry.getType() == JIPipeDesktopAcpEntryType.AGENT_THOUGHT
                    && currentThinkingRow != null) {
                // A streamed thought chunk merged into the open thinking row:
                // that row keeps no content holder (its body lives in the
                // ThinkingRow itself), so the merge converges the body to the
                // entry's accumulated text. Without this, only the FIRST
                // chunk of a thinking phase ever renders.
                currentThinkingRow.appendThought(entry);
            }
            return false;
        } else {
            // A genuinely new row: rendered unconditionally (a new message
            // arriving is a fresh anchor). v1 judgment call - keep pinning
            // for new rows.
            return renderRow(entry);
        }
    }

    /**
     * Renders one entry as a form row (or folds it into the open tool
     * group / thinking row). Never scrolls: within a coalesced batch the
     * intermediate viewport states are not laid out, so scrolling is owned
     * by {@link #applyQueuedEvents}.
     *
     * @param entry the entry to render
     * @return whether the rendered row wants an unconditional scroll to the
     *         bottom (a new plain row; grouped rows and thought rows only
     *         pin when already near the bottom)
     */
    private boolean renderRow(JIPipeDesktopAcpChatLogEntry entry) {
        if (entry.getType() == null) {
            return false;
        }
        lastRenderedEntry = entry;

        // A non-thought entry ends the open thinking phase (the header flips
        // to "Thought (x s)"). TOOL_CALL_UPDATEs belong to an already-open
        // tool group and do not end it.
        if (currentThinkingRow != null
                && entry.getType() != JIPipeDesktopAcpEntryType.AGENT_THOUGHT
                && !(entry.getType() == JIPipeDesktopAcpEntryType.TOOL_CALL && entry.isToolCallUpdate())) {
            currentThinkingRow.markFinished();
            currentThinkingRow = null;
        }

        // Consecutive tool calls collapse into one group row (OpenCode
        // v2-style): an agent turn easily performs a dozen tool executions,
        // and a transcript that grows one plain row per execution pushes the
        // actual conversation off screen.
        if (entry.getType() == JIPipeDesktopAcpEntryType.TOOL_CALL && !entry.isToolCallUpdate()) {
            if (currentToolGroup == null) {
                currentToolGroup = new ToolGroupRow();
                // The toggle leads the row (the left-most element, the same
                // placement the thinking row uses), not a row icon.
                formPanel.addToForm(currentToolGroup.header, currentToolGroup.toggle);
                formPanel.addToForm(currentToolGroup, null);
            }
            currentToolGroup.addCall(entry);
            lastContentHolder = null;
            return false;
        }
        if (entry.getType() == JIPipeDesktopAcpEntryType.TOOL_CALL && entry.isToolCallUpdate()) {
            if (currentToolGroup != null) {
                currentToolGroup.updateCall(entry);
            }
            // An update without an open group (a history boundary or a
            // grouped neighbor already closed) renders as its own row: the
            // generic path below keeps it visible.
            else {
                return renderPlainRow(entry);
            }
            lastContentHolder = null;
            return false;
        }
        currentToolGroup = null;
        currentThinkingRow = null;
        if (entry.getType() == JIPipeDesktopAcpEntryType.AGENT_THOUGHT) {
            if (currentThinkingRow == null) {
                currentThinkingRow = new ThinkingRow();
                formPanel.addToForm(currentThinkingRow.header, currentThinkingRow.toggle);
                formPanel.addToForm(currentThinkingRow, null);
            }
            currentThinkingRow.appendThought(entry);
            lastContentHolder = null;
            return false;
        }
        currentThinkingRow = null;
        return renderPlainRow(entry);
    }

    /**
     * Renders one standard (non-grouped) row.
     *
     * @return true: a new plain row wants an unconditional scroll to the
     *         bottom (a new message arriving is a fresh anchor)
     */
    private boolean renderPlainRow(JIPipeDesktopAcpChatLogEntry entry) {
        lastContentHolder = null;

        JPanel entryPanel = UIUtils.boxHorizontal();

        String titleText = (entry.getTitle() != null && !entry.getTitle().isEmpty())
                ? entry.getTitle()
                : entry.getType().getTitle();
        JLabel titleLabel = new JLabel(titleText);
        titleLabel.setForeground(ThemeUtils.getCurrentStyle().getIconBaseColor());
        titleLabel.setFont(titleLabel.getFont().deriveFont(Font.BOLD));
        entryPanel.add(titleLabel);

        String secondaryIconName = entry.getSecondaryIcon();
        if (secondaryIconName != null && !secondaryIconName.isEmpty()) {
            entryPanel.add(Box.createHorizontalStrut(8));
            entryPanel.add(new JLabel(JIPipe.RESOURCES.getIcon16(secondaryIconName)));
        }
        String secondaryTitleText = entry.getSecondaryTitle();
        if (secondaryTitleText != null && !secondaryTitleText.isEmpty()) {
            JLabel secondaryTitleLabel = new JLabel(secondaryTitleText);
            secondaryTitleLabel.setForeground(ThemeUtils.getCurrentStyle().getTextMuted());
            secondaryTitleLabel.setFont(secondaryTitleLabel.getFont().deriveFont(Font.ITALIC));
            entryPanel.add(Box.createHorizontalStrut(8));
            entryPanel.add(secondaryTitleLabel);
        }

        boolean hasContent = !StringUtils.isNullOrEmpty(entry.getContent());
        if (hasContent) {
            entryPanel.add(Box.createHorizontalGlue());
            JButton copyButton = UIUtils.createIconOnlyButton("Copy to clipboard",
                    JIPipe.RESOURCES.getIcon16Inverted("actions/edit-copy.png"),
                    () -> UIUtils.copyToClipboard(entry.getContent()));
            UIUtils.makeButtonFlatWithSize(copyButton, 16, 2);
            copyButton.setBorder(null);
            copyButton.setForeground(ThemeUtils.getCurrentStyle().getTextMuted());
            entryPanel.add(copyButton);
        }

        String iconName = (entry.getIcon() != null && !entry.getIcon().isEmpty())
                ? entry.getIcon()
                : entry.getType().getIconName();
        JComponent iconComponent = new JLabel(JIPipe.RESOURCES.getIcon16(iconName));

        formPanel.addToForm(entryPanel, iconComponent);

        if (hasContent) {
            JPanel contentPanel = new JPanel(new BorderLayout());
            contentPanel.setBorder(BorderFactory.createCompoundBorder(
                    BorderFactory.createMatteBorder(0, 1, 0, 0, ThemeUtils.getCurrentStyle().getBorderColor()),
                    BorderFactory.createEmptyBorder(4, 16, 4, 4)));
            JComponent content = contentComponent(entry);
            if (content != null) {
                contentPanel.add(content, BorderLayout.CENTER);
                formPanel.addToForm(contentPanel, null);
                lastContentHolder = contentPanel;
            }
        }
        return true;
    }

    /**
     * @return the content component for the entry's content type, or null when
     *         the type has no content to render
     */
    private JComponent contentComponent(JIPipeDesktopAcpChatLogEntry entry) {
        switch (entry.getType().getContentType()) {
            case Markdown:
                return new JIPipeDesktopAcpMarkdownContentUI(entry.getContent());
            case Text:
                return new JIPipeDesktopAcpTextContentUI(entry.getContent());
            case None:
            default:
                return null;
        }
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

    /**
     * One collapsed group of consecutive tool calls (the row OpenCode renders
     * for a run of tool executions). Collapsed, the header shows the number
     * of calls and the most recent one; expanded, one compact line per call
     * with its status icon. A TOOL_CALL opens a line, a TOOL_CALL_UPDATE
     * updates the line with the same tool call id. The collapse control is
     * the same stateless toggle button the thinking row uses.
     */
    private class ToolGroupRow extends JPanel {

        private final JPanel header = new JPanel(new BorderLayout(8, 0));
        private final CustomStateLessToggleButton toggle = new CustomStateLessToggleButton("",
                JIPipe.RESOURCES.getIcon16("actions/caret-right.png"),
                "",
                JIPipe.RESOURCES.getIcon16("actions/caret-down.png"),
                false);
        private final JLabel headerTitle = new JLabel();
        private final JPanel linesPanel = new JPanel();
        private final LinkedHashMap<String, CallLine> callsById = new LinkedHashMap<>();
        private boolean expanded;

        ToolGroupRow() {
            super(new BorderLayout());
            setOpaque(false);
            linesPanel.setLayout(new BoxLayout(linesPanel, BoxLayout.Y_AXIS));
            linesPanel.setOpaque(false);
            linesPanel.setBorder(BorderFactory.createEmptyBorder(2, 24, 2, 0));
            linesPanel.setVisible(false);
            add(linesPanel, BorderLayout.CENTER);

            UIUtils.makeButtonFlat25x25(toggle);
            toggle.setOpaque(false);
            toggle.setFocusPainted(false);
            toggle.setToolTipText("Expand");
            // The button owns its state (its own listener flips it and
            // renders the icon): consume the toggled event instead of
            // adding an action listener that would fight the flip.
            toggle.getToggledEventEmitter().subscribe(e -> setExpanded(toggle.getState()));

            header.setOpaque(false);
            headerTitle.setForeground(ThemeUtils.getCurrentStyle().getTextMuted());
            JPanel left = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
            left.setOpaque(false);
            left.add(headerTitle);
            header.add(left, BorderLayout.WEST);
            refreshHeader();
        }

        /** Adds a TOOL_CALL entry as one line (or opens the group). */
        void addCall(JIPipeDesktopAcpChatLogEntry entry) {
            String id = entry.getToolCallId() != null ? entry.getToolCallId()
                    : "call-" + callsById.size();
            CallLine line = new CallLine(entry);
            callsById.put(id, line);
            linesPanel.add(line.row);
            refreshHeader();
            linesPanel.revalidate();
            linesPanel.repaint();
        }

        /** Applies a TOOL_CALL_UPDATE to the line with the same id. */
        void updateCall(JIPipeDesktopAcpChatLogEntry entry) {
            String id = entry.getToolCallId() != null ? entry.getToolCallId()
                    : "call-" + (callsById.size() - 1);
            CallLine line = callsById.get(id);
            if (line == null) {
                // Defensive: an update without its call (a truncated history)
                // becomes its own line instead of being dropped.
                addCall(entry);
                return;
            }
            line.apply(entry);
            refreshHeader();
            linesPanel.revalidate();
            linesPanel.repaint();
        }

        private void setExpanded(boolean value) {
            expanded = value;
            linesPanel.setVisible(value);
            toggle.setToolTipText(value ? "Collapse" : "Expand");
            revalidate();
            repaint();
            // Like the thinking row: the row only repaints its own (new)
            // bounds; the vacated area belongs to the parent row container.
            Container parent = getParent();
            if (parent != null) {
                parent.repaint();
            }
        }

        private void refreshHeader() {
            int count = callsById.size();
            String lastTitle = null;
            for (CallLine line : callsById.values()) {
                lastTitle = line.title;
            }
            if (count <= 1) {
                headerTitle.setText(lastTitle != null ? lastTitle : "Tool call");
            } else {
                headerTitle.setText(count + " tool calls, last: " + lastTitle);
            }
        }

        /** One tool call's compact line inside the expanded group. */
        private class CallLine {
            private final JPanel row = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
            private final JLabel statusIconLabel = new JLabel();
            private final JLabel titleLabel = new JLabel();
            private final JLabel statusLabel = new JLabel();
            private String title;

            CallLine(JIPipeDesktopAcpChatLogEntry entry) {
                row.setOpaque(false);
                row.setAlignmentX(Component.LEFT_ALIGNMENT);
                statusIconLabel.setForeground(ThemeUtils.getCurrentStyle().getTextMuted());
                statusLabel.setForeground(ThemeUtils.getCurrentStyle().getTextMuted());
                titleLabel.setForeground(ThemeUtils.getCurrentStyle().getIconBaseColor());
                row.add(statusIconLabel);
                row.add(titleLabel);
                row.add(statusLabel);
                apply(entry);
            }

            void apply(JIPipeDesktopAcpChatLogEntry entry) {
                if (entry.getTitle() != null && !entry.getTitle().isBlank()) {
                    title = entry.getTitle();
                }
                titleLabel.setText(title != null ? title : "Tool call");
                String status = entry.getSecondaryTitle();
                if (entry.getSecondaryIcon() != null) {
                    statusIconLabel.setIcon(JIPipe.RESOURCES.getIcon16(entry.getSecondaryIcon()));
                }
                statusLabel.setText(status != null ? status : "");
            }
        }
    }
    /**
     * One collapsible thinking block: the row the OpenChamber reference
     * renders for an agent's reasoning. Collapsed it shows "Thinking ..."
     * (the default - the text is the agent's intermediate reasoning, not the
     * answer); the toggle button (caret) expands the accumulated thought
     * text. Consecutive AGENT_THOUGHT entries with one message id stream
     * into this row's body; the first non-thought entry flips the header to
     * "Thought (x s)".
     */
    private class ThinkingRow extends JPanel {

        /**
         * The expanded body's height cap: beyond it the body scrolls instead
         * of pushing the conversation off screen.
         */
        private static final int BODY_MAX_HEIGHT_PX = 240;

        private final JPanel header = new JPanel(new BorderLayout(8, 0));
        private final CustomStateLessToggleButton toggle = new CustomStateLessToggleButton("",
                JIPipe.RESOURCES.getIcon16("actions/caret-right.png"),
                "",
                JIPipe.RESOURCES.getIcon16("actions/caret-down.png"),
                false);
        private final JLabel headerTitle = new JLabel("Thinking ...");
        private final JTextArea body = new JTextArea();
        private final JScrollPane bodyScroll;
        private final long createdNanos = System.nanoTime();
        private boolean expanded;

        ThinkingRow() {
            super(new BorderLayout());
            setOpaque(false);
            UIUtils.makeButtonFlat25x25(toggle);
            toggle.setOpaque(false);
            toggle.setFocusPainted(false);
            toggle.setToolTipText("Expand");
            // The button owns its state (its own listener flips it and
            // renders the icon): consume the toggled event instead of
            // adding an action listener that would fight the flip.
            toggle.getToggledEventEmitter().subscribe(e -> setExpanded(toggle.getState()));

            body.setEditable(false);
            body.setLineWrap(true);
            body.setWrapStyleWord(true);
            body.setOpaque(false);
            body.setBorder(BorderFactory.createEmptyBorder(2, 24, 2, 4));
            body.setForeground(ThemeUtils.getCurrentStyle().getTextMuted());
            body.setFont(body.getFont().deriveFont(Font.ITALIC));
            bodyScroll = new JScrollPane(body);
            bodyScroll.setBorder(BorderFactory.createEmptyBorder());
            bodyScroll.setOpaque(false);
            bodyScroll.getViewport().setOpaque(false);
            bodyScroll.setVisible(false);
            add(bodyScroll, BorderLayout.CENTER);
            // A resize re-wraps the text, so the body's measured height is
            // re-derived. The re-measure converges: once the preferred height
            // matches, the next layout changes nothing and no further resize
            // events fire.
            addComponentListener(new ComponentAdapter() {
                @Override
                public void componentResized(ComponentEvent e) {
                    if (expanded) {
                        updateBodyPreferredSize();
                        revalidate();
                    }
                }
            });

            header.setOpaque(false);
            headerTitle.setForeground(ThemeUtils.getCurrentStyle().getTextMuted());
            headerTitle.setFont(headerTitle.getFont().deriveFont(Font.ITALIC));
            JPanel left = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
            left.setOpaque(false);
            left.add(headerTitle);
            header.add(left, BorderLayout.WEST);
            // The header is NOT added here: like ToolGroupRow, the form panel
            // owns it (the toggle sits in its leading label column), and the
            // body row follows as the next form row. Only the toggle expands
            // (no full-row click handler: the row is not a button).
        }

        /**
         * The thinking phase is over (the first non-thought entry arrived):
         * the header becomes "Thought (x s)" and stays expandable.
         */
        void markFinished() {
            long seconds = (System.nanoTime() - createdNanos) / 1_000_000_000L;
            headerTitle.setText("Thought (" + seconds + " s)");
        }

        /**
         * Renders one thought chunk. The entry is the streaming merge target:
         * its content is the ACCUMULATED text of the thinking phase, so the
         * body converges to the entry's content (a chunk arriving after the
         * row was rendered updates it instead of being dropped).
         */
        void appendThought(JIPipeDesktopAcpChatLogEntry entry) {
            body.setText(entry.getContent() != null ? entry.getContent() : "");
            body.setCaretPosition(body.getDocument().getLength());
            updateBodyPreferredSize();
            revalidate();
            repaint();
        }

        private void setExpanded(boolean value) {
            expanded = value;
            bodyScroll.setVisible(value);
            if (value) {
                updateBodyPreferredSize();
            }
            toggle.setToolTipText(value ? "Collapse" : "Expand");
            revalidate();
            repaint();
            // The row only repaints its own (new) bounds; the area it vacated
            // (collapse) or grew into (expand) belongs to the parent row
            // container. Without the parent repaint a collapsed block leaves
            // the previous body's first line painted as a ghost.
            Container parent = getParent();
            if (parent != null) {
                parent.repaint();
            }
        }

        /**
         * Sizes the body's scroll pane from the wrapped text: as tall as the
         * text needs (capped at {@link #BODY_MAX_HEIGHT_PX}), never a fixed
         * block that renders mostly empty. The height is measured, not
         * assumed: the text is laid out at a reference width (the body's
         * current width, or the row container's width before the first
         * layout) and the wrapped height is read back.
         */
        private void updateBodyPreferredSize() {
            int width = body.getWidth();
            if (width <= 0) {
                Container parent = getParent();
                width = (parent != null && parent.getWidth() > 16 ? parent.getWidth() : 460) - 32;
            }
            width = Math.max(width, 80);
            body.setSize(width, Short.MAX_VALUE);
            int preferred = body.getPreferredSize().height;
            body.setSize(0, 0);
            bodyScroll.setPreferredSize(new Dimension(100, Math.min(preferred, BODY_MAX_HEIGHT_PX)));
        }
    }

}
