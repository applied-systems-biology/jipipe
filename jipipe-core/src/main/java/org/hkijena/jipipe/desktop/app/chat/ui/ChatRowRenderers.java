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

import javax.swing.JComponent;
import javax.swing.JPanel;
import java.util.Map;

/**
 * The renderer registry of the chat transcript: one {@link ChatRowRenderer}
 * instance per {@link JIPipeDesktopAcpEntryType}, looked up by
 * {@link #forType(JIPipeDesktopAcpEntryType)}.
 * <p>
 * The registry is total: every entry type resolves to a renderer, and a
 * null type resolves to the fallback text renderer, so the chat log UI
 * never faces an unrenderable entry.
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
     * The fallback renderer for unknown or null entry types.
     */
    private static final ChatRowRenderer FALLBACK = new TextRenderer();

    /**
     * The one renderer instance per entry type.
     * <p>
     * The concrete row renderers of the types below are placeholders
     * reusing the fallback renderer: the real rows (markdown messages,
     * tool one-liners, thinking rows, turn lines, notice blocks) are
     * delivered in a follow-up change and replace these entries in this
     * map. The contract they must satisfy is pinned by
     * {@code ChatRowRenderersTest}: every entry type resolves, null
     * resolves to the fallback, and the formatting helpers keep their
     * output shapes.
     */
    private static final Map<JIPipeDesktopAcpEntryType, ChatRowRenderer> RENDERERS = Map.ofEntries(
            Map.entry(JIPipeDesktopAcpEntryType.USER, FALLBACK),
            Map.entry(JIPipeDesktopAcpEntryType.AGENT, FALLBACK),
            Map.entry(JIPipeDesktopAcpEntryType.AGENT_THOUGHT, FALLBACK),
            Map.entry(JIPipeDesktopAcpEntryType.TOOL_CALL, FALLBACK),
            Map.entry(JIPipeDesktopAcpEntryType.PLAN, FALLBACK),
            Map.entry(JIPipeDesktopAcpEntryType.NOTICE, FALLBACK),
            Map.entry(JIPipeDesktopAcpEntryType.COMPACTION, FALLBACK),
            Map.entry(JIPipeDesktopAcpEntryType.STATUS, FALLBACK),
            Map.entry(JIPipeDesktopAcpEntryType.ERROR, FALLBACK),
            Map.entry(JIPipeDesktopAcpEntryType.COMPLETE, FALLBACK));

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
     * @return the fallback text renderer for unknown or null entry types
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
        String normalized = rawStatus == null ? "" : rawStatus.toLowerCase();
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
     * It also serves as the placeholder for the entry types whose concrete
     * rows are not delivered yet: the placeholder renders an empty,
     * borderless row and tags the entry's content as the row's component
     * name (a debug aid, never displayed). The concrete rows replace this
     * renderer in the registry and supply real content.
     */
    private static final class TextRenderer implements ChatRowRenderer {

        @Override
        public JComponent render(JIPipeDesktopAcpChatLogEntry entry, boolean live) {
            JPanel row = new JPanel();
            row.setOpaque(false);
            setRowText(row, entry);
            return row;
        }

        @Override
        public void update(JComponent row, JIPipeDesktopAcpChatLogEntry entry, boolean live) {
            setRowText(row, entry);
        }

        private void setRowText(JComponent row, JIPipeDesktopAcpChatLogEntry entry) {
            String content = entry == null ? null : entry.getContent();
            // The placeholder tags the entry's content as the component
            // name (getName) as a debug aid; the concrete rows replace
            // this renderer entirely.
            row.setName(content == null ? "" : content);
        }
    }
}
