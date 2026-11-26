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
import org.hkijena.jipipe.desktop.app.chat.api.JIPipeDesktopAcpChatLogEntry;
import org.hkijena.jipipe.utils.ThemeUtils;

import javax.swing.*;
import java.awt.*;
import java.util.Locale;

/**
 * One {@code TOOL_CALL} entry as a strict one-liner (the row grammar the
 * chat prototype validated): the call's icon, the tool name in semibold,
 * the call's title (what the agent names the step) in monospace truncated
 * by the middle with the full title in the tooltip, and the status right-
 * aligned.
 * <p>
 * <b>Update routing.</b> A {@code TOOL_CALL_UPDATE} entry (the engine's
 * status change of an already-shown call) is not rendered as its own row:
 * the host finds the row for the same tool call id
 * ({@link #matches(String)}) and applies the update in place
 * ({@link #applyUpdate(JIPipeDesktopAcpChatLogEntry, boolean)}): the status
 * text, color, and icon flip, and for a terminal status the measured
 * duration is appended (see the duration rule below).
 * <p>
 * <b>Duration rule.</b> The row stamps its start time when it is rendered
 * through the live path ({@code live = true}) while the call is still in
 * flight. Only a row with such a stamp may show a measured duration on a
 * terminal update: a call restored from persisted history (rendered with
 * {@code live = false}, or a row created already terminal) never shows one,
 * because no live observation can back it up. The stamp is the row's own
 * live start (a coalesced batch that arrives already terminal is measured
 * from the row's creation, the closest available bound).
 * <p>
 * <b>Status colors.</b> The status label takes the theme's semantic color:
 * green for completed, red for failed and cancelled, amber for the in-
 * flight "Running" state, muted for a missing status. The status icon (the
 * entry model's status glyph: a check for completed, a cross for
 * failed/cancelled, a clock while running) sits in the right-aligned group
 * beside the status label, the way the prototype renders "check + duration"
 * at the right end of the line; the LEADING icon is always the call's own
 * icon (it is never replaced by the status glyph).
 * <p>
 * The class is both the stateless renderer the registry holds (its no-arg
 * instance) and the row it produces: {@link #render} returns a fresh row
 * per entry, and the host drives updates through {@link #matches} and
 * {@link #applyUpdate}.
 */
public class ToolCallRow extends JPanel implements ChatRowRenderer {

    /**
     * The maximum length of the visible argument (the title); longer titles
     * are middle-truncated, the full title stays in the tooltip.
     */
    private static final int MAX_ARGUMENT_CHARS = 120;

    private final JLabel iconLabel = new JLabel();
    private final JLabel nameLabel = new JLabel();
    private final JLabel argumentLabel = new JLabel();
    private final JLabel statusIconLabel = new JLabel();
    private final JLabel statusLabel = new JLabel();

    /**
     * The tool call id this row was rendered for (null when the entry
     * carried none; such a row matches only null-id updates).
     */
    private final String toolCallId;

    /**
     * The raw ACP status of the call as last seen by this row (null while
     * the call has no status yet).
     */
    private String rawStatus;

    /**
     * The start of the live observation window in nanoseconds, or null when
     * this row was never rendered in flight through the live path.
     */
    private Long liveStartNanos = null;

    /**
     * The tool name (semibold): the entry's title, which for a TOOL_CALL is
     * the agent's step name, with the type's title as fallback.
     */
    private String toolName;

    public ToolCallRow() {
        this(null);
    }

    /**
     * Creates a rendered row for one tool call entry.
     *
     * @param entry the TOOL_CALL entry to render, or null (an unrendered
     *              shell, for the host's bookkeeping)
     */
    public ToolCallRow(JIPipeDesktopAcpChatLogEntry entry) {
        super(new BorderLayout(8, 0));
        setOpaque(false);
        this.toolCallId = entry == null ? null : entry.getToolCallId();
        iconLabel.setForeground(ThemeUtils.getCurrentStyle().getTextMuted());
        nameLabel.setForeground(ThemeUtils.getCurrentStyle().getIconBaseColor());
        nameLabel.setFont(nameLabel.getFont().deriveFont(Font.BOLD));
        argumentLabel.setForeground(ThemeUtils.getCurrentStyle().getTextMuted());
        argumentLabel.setFont(new Font(Font.MONOSPACED, Font.PLAIN,
                ThemeUtils.getCurrentStyle().getFontSizeSmall()));
        JPanel left = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
        left.setOpaque(false);
        left.add(iconLabel);
        left.add(nameLabel);
        left.add(argumentLabel);
        add(left, BorderLayout.CENTER);
        // The status group (icon + label) is right-aligned: the prototype
        // renders the status glyph beside the duration at the right end of
        // the line, while the call's own icon stays leading.
        JPanel right = new JPanel(new FlowLayout(FlowLayout.RIGHT, 4, 0));
        right.setOpaque(false);
        statusIconLabel.setForeground(ThemeUtils.getCurrentStyle().getTextMuted());
        right.add(statusIconLabel);
        right.add(statusLabel);
        add(right, BorderLayout.EAST);
        if (entry != null) {
            renderFrom(entry);
        }
    }

    @Override
    public JComponent render(JIPipeDesktopAcpChatLogEntry entry, boolean live) {
        // A fresh row per entry (the registry instance is a stateless
        // factory); the live flag is forwarded to the start stamp.
        ToolCallRow row = new ToolCallRow(entry);
        row.stampLiveStart(live);
        return row;
    }

    // A TOOL_CALL entry is only updated through its TOOL_CALL_UPDATE (routed
    // via applyUpdate): the streaming merge never targets a tool call, so
    // the contract's no-op update default applies.

    /**
     * Whether this row is the one an update with the given tool call id
     * routes to. Null ids match null ids.
     *
     * @param otherToolCallId the update's tool call id, may be null
     * @return true when the ids are equal (null-safe)
     */
    public boolean matches(String otherToolCallId) {
        return toolCallId == null ? otherToolCallId == null : toolCallId.equals(otherToolCallId);
    }

    /**
     * Applies a TOOL_CALL_UPDATE to this row in place: the status (label
     * text and color, and the right-aligned status glyph) flips to the
     * update's, and for a terminal status the duration is measured from
     * this row's live start when it saw the pending state live (never for a
     * row rendered from history or created already terminal). The leading
     * icon is never touched (it stays the call's own).
     *
     * @param update the TOOL_CALL_UPDATE entry (type TOOL_CALL,
     *               {@code isToolCallUpdate()} true)
     * @param live   whether the row was rendered through the live path;
     *               forwarded to the duration rule
     */
    public void applyUpdate(JIPipeDesktopAcpChatLogEntry update, boolean live) {
        String secondary = update.getSecondaryTitle();
        if (secondary != null && !secondary.isBlank()) {
            this.rawStatus = rawStatusOf(secondary);
            // The status glyph goes in the right-aligned group (beside the
            // label), never the leading icon (which stays the call's own).
            setStatusIcon(update.getSecondaryIcon());
        }
        // An update may name the step (the call's own title is blank when
        // the agent did not set one); keep the first non-blank name.
        if (update.getTitle() != null && !update.getTitle().isBlank()
                && (toolName == null || toolName.isBlank())) {
            toolName = update.getTitle();
            nameLabel.setText(toolName);
        }
        Long durationMillis = null;
        boolean sawPendingLive = live && liveStartNanos != null;
        if (sawPendingLive && isTerminal(rawStatus)) {
            durationMillis = (System.nanoTime() - liveStartNanos) / 1_000_000L;
        }
        setStatusLabel(durationMillis, sawPendingLive);
        revalidate();
        repaint();
    }

    /**
     * Renders the call's own state (name, argument, status) from the entry.
     * <p>
     * The name is the entry's title (the agent's step label, which the log
     * model fills with the ACP tool call title, falling back to the tool
     * name and then "Tool call"). The argument is the entry's content when
     * it is a DISTINCT string from the name: the log model sets
     * {@code content = text} and {@code title = firstNonBlank(text,
     * toolName, "Tool call")}, so whenever the content is non-blank it
     * equals the title, and rendering it again as a separate argument would
     * duplicate the same text. A distinct content (a future model that
     * separates the tool name from its argument) renders as the monospace
     * argument; until then the name alone carries the step text, matching
     * the old call line (title + status).
     */
    private void renderFrom(JIPipeDesktopAcpChatLogEntry entry) {
        this.toolName = firstNonBlank(entry.getTitle(), "Tool call");
        nameLabel.setText(toolName);
        String content = entry.getContent();
        boolean distinct = content != null && !content.isBlank()
                && !content.equals(toolName);
        if (distinct) {
            argumentLabel.setText(ChatRowRenderers.truncateMiddle(content, MAX_ARGUMENT_CHARS));
            argumentLabel.setToolTipText(content);
        } else {
            argumentLabel.setText("");
            argumentLabel.setToolTipText(null);
        }
        String iconName = entry.getIcon() != null && !entry.getIcon().isEmpty()
                ? entry.getIcon()
                : entry.getType().getIconName();
        iconLabel.setIcon(JIPipe.RESOURCES.getIcon16(iconName));
        // A status the call already carried at render time (a history entry
        // that is already finished) renders directly as that status; it
        // shows no duration (no live observation backs it up). The status
        // glyph goes in the right group, the leading icon stays the
        // call's own.
        this.rawStatus = rawStatusOf(entry.getSecondaryTitle());
        setStatusIcon(entry.getSecondaryIcon());
        setStatusLabel(null, false);
    }

    /**
     * Stamps the live start when the row is rendered in flight through the
     * live path (an already-terminal render starts no clock, and a history
     * render never does).
     */
    private void stampLiveStart(boolean live) {
        if (live && !isTerminal(rawStatus)) {
            this.liveStartNanos = System.nanoTime();
        }
    }

    /**
     * Sets the status label (text and color).
     *
     * @param durationMillis the measured duration, or null (no suffix)
     * @param sawPendingLive whether the duration may be shown (the row saw
     *                       the pending state live)
     */
    private void setStatusLabel(Long durationMillis, boolean sawPendingLive) {
        statusLabel.setText(ChatRowRenderers.formatToolStatus(rawStatus, durationMillis, sawPendingLive));
        statusLabel.setForeground(statusColor(rawStatus));
    }

    /**
     * Sets the status glyph in the right-aligned group (a check for
     * completed, a cross for failed/cancelled, a clock while running, per
     * the entry model's secondary icon), or hides it when the entry carries
     * none. The leading icon is never touched.
     *
     * @param secondaryIcon the entry's secondary icon name, may be null or
     *                      empty
     */
    private void setStatusIcon(String secondaryIcon) {
        if (secondaryIcon != null && !secondaryIcon.isEmpty()) {
            statusIconLabel.setIcon(JIPipe.RESOURCES.getIcon16(secondaryIcon));
        } else {
            statusIconLabel.setIcon(null);
        }
    }

    /**
     * @return the theme color of a status: green for completed, red for
     *         failed and cancelled, amber for in flight, muted for a
     *         missing status
     */
    private static Color statusColor(String status) {
        var style = ThemeUtils.getCurrentStyle();
        return switch (normalized(status)) {
            case "completed" -> style.getSuccessColor();
            case "failed", "cancelled" -> style.getDangerColor();
            case null -> style.getTextMuted();
            default -> style.getWarningColor();
        };
    }

    private static String normalized(String status) {
        return status == null ? null : status.toLowerCase(Locale.ROOT);
    }

    /**
     * @return whether the raw status is terminal (completed, failed,
     *         cancelled); null and unknown statuses count as in flight
     */
    static boolean isTerminal(String status) {
        String s = normalized(status);
        return "completed".equals(s) || "failed".equals(s) || "cancelled".equals(s);
    }

    /**
     * @return the raw ACP status behind a pre-capitalized secondary title
     *         (the entry model capitalizes the raw value), or null when the
     *         title is missing
     */
    private static String rawStatusOf(String secondaryTitle) {
        if (secondaryTitle == null || secondaryTitle.isBlank()) {
            return null;
        }
        return Character.toLowerCase(secondaryTitle.charAt(0)) + secondaryTitle.substring(1);
    }

    private static String firstNonBlank(String... values) {
        for (int i = 0; i < values.length - 1; i++) {
            if (values[i] != null && !values[i].isBlank()) {
                return values[i];
            }
        }
        return values[values.length - 1];
    }
}
