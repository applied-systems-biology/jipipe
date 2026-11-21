package org.hkijena.jipipe.api.acp;

import java.util.List;

/**
 * Renders a session's normalized transcript to Markdown, for the
 * transcript-re-injection rung of the restore ladder: when the agent cannot
 * load the session natively, JIPipe writes the transcript to a file and primes
 * a fresh session with it, so the conversation's continuity survives.
 * <p>
 * This is a pure, stateless renderer: it reads the {@link AcpSessionRecord}
 * and produces a string. It has no I/O and no dependency on the ACP SDK.
 */
public final class AcpTranscriptExport {
    /** The line separating the head and tail of a truncated export. */
    public static final String TRUNCATION_MARKER = "--- transcript truncated ---";

    private AcpTranscriptExport() {
        // Utility class - no instantiation.
    }

    /**
     * Renders the record's transcript to Markdown. Each entry becomes its own
     * block, separated by a blank line, so the Markdown renders with distinct
     * paragraphs. Entries with no text to show are skipped (a blank transcript
     * renders to an empty string).
     * <p>
     * When the rendered Markdown exceeds {@code maxBytes}, the middle is
     * dropped and the first half is kept with the last half around the
     * {@link #TRUNCATION_MARKER} line. The limit is measured in UTF-16
     * characters (Java {@code String.length()}), not bytes, despite the name:
     * the brief's signature is kept, and a byte count would require encoding
     * and would mislead about what is measured.
     *
     * @param record   the session record whose transcript to render
     * @param maxBytes the maximum length of the returned Markdown, measured
     *                 in UTF-16 characters (not bytes); a value of zero or
     *                 less disables truncation
     * @return the Markdown, never null
     */
    public static String toMarkdown(AcpSessionRecord record, int maxBytes) {
        StringBuilder full = new StringBuilder();
        if (record != null) {
            for (AcpTranscriptEntry entry : record.getTranscript()) {
                String block = renderEntry(entry);
                if (block == null) {
                    continue;
                }
                if (full.length() > 0) {
                    full.append("\n\n");
                }
                full.append(block);
            }
        }
        String md = full.toString();
        if (maxBytes <= 0 || md.length() <= maxBytes) {
            return md;
        }
        int keep = (maxBytes - TRUNCATION_MARKER.length()) / 2;
        if (keep < 0) {
            keep = 0;
        }
        return md.substring(0, keep) + "\n" + TRUNCATION_MARKER + "\n" + md.substring(md.length() - keep);
    }

    /**
     * Renders one entry to a Markdown block, or null when the entry carries
     * nothing to show.
     */
    private static String renderEntry(AcpTranscriptEntry entry) {
        if (entry == null || entry.type() == null) {
            return null;
        }
        String text = entry.text();
        boolean hasText = text != null && !text.isBlank();
        switch (entry.type()) {
            case USER_MESSAGE:
                return hasText ? "**User:** " + text : null;
            case AGENT_MESSAGE:
                return hasText ? "**Agent:** " + text : null;
            case AGENT_THOUGHT:
                return hasText ? "**Agent (thinking):** " + text : null;
            case TOOL_CALL:
            case TOOL_CALL_UPDATE:
                if (!hasText) {
                    return null;
                }
                String name = entry.toolName() == null ? "?" : entry.toolName();
                String status = entry.toolCallStatus() == null ? "" : entry.toolCallStatus();
                String toolHeader = status.isEmpty() ? "**Tool " + name + ":**" : "**Tool " + name + " (" + status + "):**";
                return toolHeader + " " + text;
            case PLAN:
                return hasText ? "**Plan:** " + text : null;
            case NOTICE:
                return hasText ? "**Notice:** " + text : null;
            case USAGE:
                return renderUsage(entry);
            default:
                // COMPACTION and any future type: no dedicated renderer yet.
                return null;
        }
    }

    /**
     * Renders a USAGE entry compactly. A usage entry carries no prose, only
     * the context-window numbers and the running cost; render those when
     * present and skip the entry when it has none of them.
     */
    private static String renderUsage(AcpTranscriptEntry entry) {
        String used = entry.usageUsed();
        String size = entry.usageSize();
        String costAmount = entry.costAmount();
        String costCurrency = entry.costCurrency();
        boolean anyUsage = notBlank(used) || notBlank(size);
        boolean anyCost = notBlank(costAmount) && notBlank(costCurrency);
        if (!anyUsage && !anyCost) {
            return null;
        }
        StringBuilder sb = new StringBuilder("_(");
        boolean appended = false;
        if (anyUsage) {
            sb.append("usage: ");
            sb.append(used == null ? "?" : used).append('/').append(size == null ? "?" : size);
            appended = true;
        }
        if (anyCost) {
            if (appended) {
                sb.append(", ");
            }
            sb.append("cost: ").append(costAmount).append(' ').append(costCurrency);
        }
        sb.append(")_");
        return sb.toString();
    }

    private static boolean notBlank(String s) {
        return s != null && !s.isBlank();
    }
}
