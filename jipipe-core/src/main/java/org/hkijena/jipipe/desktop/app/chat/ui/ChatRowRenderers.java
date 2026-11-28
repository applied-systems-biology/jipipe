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

import org.hkijena.jipipe.desktop.app.chat.api.JIPipeDesktopAcpChatLogEntry;
import org.hkijena.jipipe.desktop.app.chat.api.JIPipeDesktopAcpEntryType;
import org.hkijena.jipipe.utils.ThemeUtils;

import javax.swing.*;
import java.awt.*;
import java.util.Locale;
import java.util.Map;

/**
 * The renderer registry of the chat transcript: one {@link ChatRowRenderer}
 * instance per {@link JIPipeDesktopAcpEntryType}, looked up by
 * {@link #forType(JIPipeDesktopAcpEntryType)}.
 * <p>
 * The registry is total: every entry type resolves to a renderer, and a
 * null type resolves to the fallback renderer, so the chat log UI never
 * faces an unrenderable entry. Each type is given its OWN renderer
 * instance (no two types share one), so a type's rendering path can never
 * be clobbered by a neighbour's. The instances are still stateless
 * services: each {@code render} call returns a fresh row, and per-row state
 * (expand flags, start-time stamps) lives in the returned row, so one
 * instance serving one type is safe for many concurrent rows.
 * <p>
 * The registry also hosts the pure, headless formatting helpers that the
 * concrete rows share ({@link #truncateMiddle(String, int)},
 * {@link #formatDuration(long)}, {@link #formatToolStatus(String, Long,
 * boolean)}): they carry no row or theme state, so they are testable
 * without a display.
 * <p>
 * The map is filled in a static initializer, before any renderer instance
 * is reachable, so concurrent reads of the registry are safe: no mutable
 * state is touched after class initialization.
 */
public final class ChatRowRenderers {

    /**
     * The fallback renderer for unknown or null entry types. It is a
     * VISIBLE one-line plain-text row (the entry's title or content), so a
     * slipped integration (a type the concrete rows do not cover) degrades
     * to plain text instead of an invisible row.
     */
    private static final ChatRowRenderer FALLBACK = new PlaceholderRenderer();

    /**
     * The one renderer instance per entry type. Every type has its own
     * instance (no shared-instance shortcut): the message types share the
     * {@link MessageRow} class but not an instance, the thought and plan
     * types share {@link ThinkingRow}, the notice/error/compaction types
     * share {@link NoticeRow}, and the status/complete types share
     * {@link TurnLineRow}. The contract is pinned by {@code
     * ChatRowRenderersTest}: every entry type resolves, null resolves to
     * the fallback, and the formatting helpers keep their output shapes.
     */
    private static final Map<JIPipeDesktopAcpEntryType, ChatRowRenderer> RENDERERS = Map.ofEntries(
            Map.entry(JIPipeDesktopAcpEntryType.USER, new MessageRow()),
            Map.entry(JIPipeDesktopAcpEntryType.AGENT, new MessageRow()),
            Map.entry(JIPipeDesktopAcpEntryType.AGENT_THOUGHT, new ThinkingRow()),
            Map.entry(JIPipeDesktopAcpEntryType.TOOL_CALL, new ToolCallRow()),
            Map.entry(JIPipeDesktopAcpEntryType.MCP, new ToolCallRow()),
            Map.entry(JIPipeDesktopAcpEntryType.PLAN, new ThinkingRow()),
            Map.entry(JIPipeDesktopAcpEntryType.NOTICE, new NoticeRow()),
            Map.entry(JIPipeDesktopAcpEntryType.COMPACTION, new NoticeRow()),
            Map.entry(JIPipeDesktopAcpEntryType.STATUS, new TurnLineRow()),
            Map.entry(JIPipeDesktopAcpEntryType.ERROR, new NoticeRow()),
            Map.entry(JIPipeDesktopAcpEntryType.COMPLETE, new TurnLineRow()));

    private ChatRowRenderers() {
    }

    /**
     * Resolves the renderer of an entry type.
     *
     * @param type the entry type, may be null
     * @return the renderer for the type, or {@link #fallback()} when the
     *         type is null or not in the registry (defensive; every
     *         declared type is registered)
     */
    public static ChatRowRenderer forType(JIPipeDesktopAcpEntryType type) {
        if (type == null) {
            return fallback();
        }
        ChatRowRenderer renderer = RENDERERS.get(type);
        return renderer != null ? renderer : fallback();
    }

    /**
     * @return the fallback renderer for unknown or null entry types
     */
    public static ChatRowRenderer fallback() {
        return FALLBACK;
    }

    /**
     * Shortens a text by replacing its middle with an ellipsis, keeping
     * the head and the tail visible (the tail is the more informative end
     * of an argument string).
     * <p>
     * The result is at most {@code maxChars} characters long. The head
     * keeps half the room (rounded down, leaving the remainder for the
     * tail), the ellipsis takes one character, and the tail fills the
     * rest.
     *
     * @param text     the text, may be null or empty
     * @param maxChars the maximum length of the result; a value below 3
     *                 leaves no room for a middle ellipsis and degrades to
     *                 a plain head prefix, and a non-positive value means
     *                 "no limit" (the input is returned unchanged)
     * @return the truncated text, or the input unchanged when it is null,
     *         empty, within the limit, or the limit is non-positive
     */
    public static String truncateMiddle(String text, int maxChars) {
        if (text == null || text.isEmpty() || maxChars <= 0 || text.length() <= maxChars) {
            return text;
        }
        int headLength = (maxChars - 1) / 2;
        int tailLength = maxChars - 1 - headLength;
        // No room for a head at such a small limit: a plain head prefix.
        if (headLength == 0) {
            return text.substring(0, Math.min(text.length(), maxChars));
        }
        return text.substring(0, headLength) + "…" + text.substring(text.length() - tailLength);
    }

    /**
     * Formats a duration as {@code m:ss} whole seconds (e.g. {@code 0:03}
     * for 3500 ms), the same shape as the working row's elapsed suffix.
     * Negative values are clamped to zero.
     *
     * @param millis the duration in milliseconds
     * @return the duration as {@code m:ss}
     */
    public static String formatDuration(long millis) {
        long totalSeconds = Math.max(0L, millis) / 1000L;
        return totalSeconds / 60L + ":" + (totalSeconds % 60L < 10 ? "0" : "") + totalSeconds % 60L;
    }

    /**
     * Formats the status text of a tool call row.
     * <p>
     * A call that is still in flight (any status other than
     * {@code completed}, {@code failed}, {@code cancelled}; the same
     * cases the entry model's status icon maps a clock to) renders as
     * {@code Running}. A finished call renders as its terminal label
     * ({@code Completed}, {@code Failed}, {@code Cancelled}), and carries
     * the duration as a {@code (m:ss)} suffix only when the row actually
     * saw the pending state through the live path AND the duration is
     * known: a call restored from persisted history never shows a
     * measured duration, because no live observation can back it up.
     *
     * @param rawStatus      the raw ACP tool call status, may be null or
     *                       unknown (treated as still running)
     * @param durationMillis the measured duration of the call, may be null
     * @param sawPendingLive whether the row saw the call in its pending
     *                       state through the live streaming path
     * @return the status text: {@code Running} while in flight, the
     *         terminal label otherwise, plus a {@code (m:ss)} duration
     *         suffix for live-observed finished calls
     */
    public static String formatToolStatus(String rawStatus, Long durationMillis, boolean sawPendingLive) {
        String normalized = rawStatus == null ? "" : rawStatus.toLowerCase(Locale.ROOT);
        String label;
        switch (normalized) {
            case "completed" -> label = "Completed";
            case "failed" -> label = "Failed";
            case "cancelled" -> label = "Cancelled";
            default -> label = "Running";
        }
        if (!"Running".equals(label) && sawPendingLive && durationMillis != null) {
            return label + " (" + formatDuration(durationMillis) + ")";
        }
        return label;
    }

    /**
     * The fallback renderer for unknown or null entry types.
     * <p>
     * It renders a VISIBLE one-line plain-text row: the entry's title (or
     * its content, or the type's title) as a single muted label. This is
     * deliberately not a rich row: it exists so that a slipped integration
     * (a type the concrete rows do not cover, or a null type) degrades to
     * readable plain text rather than an invisible row. The instance is a
     * stateless service; each {@code render} returns a fresh row.
     */
    private static final class PlaceholderRenderer implements ChatRowRenderer {

        @Override
        public JComponent render(JIPipeDesktopAcpChatLogEntry entry, boolean live) {
            JLabel label = new JLabel(textOf(entry));
            label.setForeground(ThemeUtils.getCurrentStyle().getTextMuted());
            label.setOpaque(false);
            JPanel row = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
            row.setOpaque(false);
            row.add(label);
            return row;
        }

        @Override
        public void update(JComponent row, JIPipeDesktopAcpChatLogEntry entry, boolean live) {
            // The one-line row's only child is the label; re-derive its text
            // from the entry's current state.
            if (row != null && row.getComponent(0) instanceof JLabel label) {
                label.setText(textOf(entry));
            }
        }

        /**
         * @return the entry's title, else its content, else the type's
         *         title, else an empty string (a visible row always shows
         *         the title or content when either is present)
         */
        private static String textOf(JIPipeDesktopAcpChatLogEntry entry) {
            if (entry == null) {
                return "";
            }
            if (entry.getTitle() != null && !entry.getTitle().isBlank()) {
                return entry.getTitle();
            }
            if (entry.getContent() != null && !entry.getContent().isBlank()) {
                return entry.getContent();
            }
            return entry.getType() != null ? entry.getType().getTitle() : "";
        }
    }
}
