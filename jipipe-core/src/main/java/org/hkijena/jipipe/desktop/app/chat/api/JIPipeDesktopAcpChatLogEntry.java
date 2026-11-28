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

package org.hkijena.jipipe.desktop.app.chat.api;

import org.hkijena.jipipe.api.acp.AcpTranscriptEntry;
import org.hkijena.jipipe.api.acp.AcpTranscriptEntryType;

/**
 * One display entry of the ACP chat log. It is built from the engine's
 * {@link AcpTranscriptEntry} (the engine type crosses the UI boundary; there
 * is no parallel chat message model) and carries the fields the log UI
 * renders: the display type, an optional title and secondary title, the
 * icon, and the content.
 * <p>
 * {@link #messageId} is the engine entry's message id, kept so the log can
 * merge streamed chunks that share it (see {@code JIPipeDesktopAcpChatLog#
 * appendStreaming}). Entries created for UI-only states have a null message id.
 * <p>
 * Entries are mutable only through the streaming path ({@link #appendContent})
 * and the setters the log UI uses; everything else is set once at construction.
 */
public class JIPipeDesktopAcpChatLogEntry {

    private JIPipeDesktopAcpEntryType type;
    private String title;
    private String icon;
    private String content;
    private String secondaryTitle;
    private String secondaryIcon;
    private String messageId;
    private String toolCallId;
    /**
     * The tool call's ACP status for both TOOL_CALL and TOOL_CALL_UPDATE
     * entries (capitalized, matching the status text's old shape), or null
     * while the call has no status. It is a dedicated carrier so the status
     * never shares a field with the tool name ({@link #secondaryTitle}),
     * which for a call holds the name the one-liner shows; the status glyph
     * rides in {@link #secondaryIcon}. Rebuilt from the engine transcript on
     * every load, so it is not persisted state.
     */
    private String toolStatus;
    /**
     * True when this display entry came from an engine TOOL_CALL_UPDATE (a
     * status update for an already-shown tool call). The display type is
     * {@link JIPipeDesktopAcpEntryType#TOOL_CALL} for both calls and updates;
     * the chat log UI uses this flag to route an update into the rendered
     * call's row (by tool call id) instead of adding a row.
     */
    private boolean toolCallUpdate;

    /**
     * Creates an empty entry.
     */
    public JIPipeDesktopAcpChatLogEntry() {
        this.messageId = null;
    }

    /**
     * Creates an entry of a given type and content.
     *
     * @param type    the display type
     * @param content the content, may be null
     */
    public JIPipeDesktopAcpChatLogEntry(JIPipeDesktopAcpEntryType type, String content) {
        this.type = type;
        this.content = content;
        this.messageId = null;
    }

    /**
     * Creates an entry of a given type and content with the given message id
     * (the streaming merge key).
     *
     * @param type      the display type
     * @param content   the content, may be null
     * @param messageId the message id, may be null
     */
    public JIPipeDesktopAcpChatLogEntry(JIPipeDesktopAcpEntryType type, String content, String messageId) {
        this.type = type;
        this.content = content;
        this.messageId = messageId;
    }

    /**
     * @return the display type
     */
    public JIPipeDesktopAcpEntryType getType() {
        return type;
    }

    public void setType(JIPipeDesktopAcpEntryType type) {
        this.type = type;
    }

    /**
     * @return the entry's message id (the engine entry's), or null for a
     *         UI-only entry. Used by the streaming merge.
     */
    public String getMessageId() {
        return messageId;
    }

    public String getTitle() {
        return title;
    }

    public void setTitle(String title) {
        this.title = title;
    }

    public String getIcon() {
        return icon;
    }

    public void setIcon(String icon) {
        this.icon = icon;
    }

    public String getContent() {
        return content;
    }

    public void setContent(String content) {
        this.content = content;
    }

    /**
     * Appends streamed text to the content (the streaming merge path). Null
     * and empty deltas are ignored; a null content becomes the delta.
     *
     * @param delta the text to append
     */
    public void appendContent(String delta) {
        if (delta == null || delta.isEmpty()) {
            return;
        }
        this.content = this.content == null ? delta : this.content + delta;
    }

    public String getSecondaryTitle() {
        return secondaryTitle;
    }

    public void setSecondaryTitle(String secondaryTitle) {
        this.secondaryTitle = secondaryTitle;
    }

    public String getSecondaryIcon() {
        return secondaryIcon;
    }

    public void setSecondaryIcon(String secondaryIcon) {
        this.secondaryIcon = secondaryIcon;
    }

    /**
     * The ACP tool call id (TOOL_CALL and TOOL_CALL_UPDATE entries only):
     * the key an update uses to find the call it updates.
     */
    public String getToolCallId() {
        return toolCallId;
    }

    public void setToolCallId(String toolCallId) {
        this.toolCallId = toolCallId;
    }

    /**
     * The tool call's ACP status (TOOL_CALL and TOOL_CALL_UPDATE entries),
     * capitalized, or null while the call has no status.
     */
    public String getToolStatus() {
        return toolStatus;
    }

    /**
     * True when this entry is an engine TOOL_CALL_UPDATE (a status change of
     * an already-shown tool call), not the call itself.
     */
    public boolean isToolCallUpdate() {
        return toolCallUpdate;
    }

    public void setToolCallUpdate(boolean toolCallUpdate) {
        this.toolCallUpdate = toolCallUpdate;
    }

    /**
     * Builds a display entry from an engine transcript entry. The content is
     * derived per engine type: plain text for most, a formatted line for a
     * tool call (name, status, text), and a usage line for {@code USAGE}.
     * The message id is carried for the streaming merge.
     *
     * @param entry the engine entry, may be null
     * @return the display entry, never null (a null engine entry becomes an
     *         empty {@link JIPipeDesktopAcpEntryType#STATUS} entry)
     */
    public static JIPipeDesktopAcpChatLogEntry from(AcpTranscriptEntry entry) {
        JIPipeDesktopAcpEntryType type = JIPipeDesktopAcpEntryType.from(entry);
        JIPipeDesktopAcpChatLogEntry result = new JIPipeDesktopAcpChatLogEntry();
        result.type = type;
        String messageId = entry == null ? null : entry.messageId();
        result.messageId = messageId;
        if (entry == null) {
            return result;
        }
        String text = entry.text();
        switch (type) {
            case TOOL_CALL -> {
                result.toolCallUpdate = entry.type() == AcpTranscriptEntryType.TOOL_CALL_UPDATE;
                // The call's title is the ACP title (what the agent names
                // the step), the tool name as fallback; the secondary title
                // carries the tool NAME so the one-liner shows name +
                // argument (the argument is the entry's content).
                result.title = firstNonBlank(entry.text(), entry.toolName(), "Tool call");
                result.content = text;
                result.toolCallId = entry.toolCallId();
                if (!result.toolCallUpdate && entry.toolName() != null && !entry.toolName().isBlank()) {
                    result.secondaryTitle = entry.toolName();
                }
                // The status has its OWN carrier (toolStatus + the glyph in
                // secondaryIcon), so a call that carries a status (the
                // protocol's typical "pending" initial state) does NOT
                // clobber the tool-name projection in secondaryTitle. An
                // update has no name or argument of its own, so it never
                // touches the row's name/argument.
                String status = entry.toolCallStatus();
                if (status != null && !status.isBlank()) {
                    result.toolStatus = Character.toUpperCase(status.charAt(0)) + status.substring(1);
                    result.secondaryIcon = statusIcon(status);
                }
            }
            case MCP -> {
                // The MCP call record: the operation id is the row's name
                // (the secondary title, like a tool call's name), the
                // outcome line the content, and the carried status (mapped
                // from the dispatch outcome by the recorder) drives the
                // status carrier - a finished call must never render as
                // "Running" (the tool-call row's null-status fallback).
                result.title = firstNonBlank(entry.text(), entry.toolName(), "MCP call");
                result.content = text;
                if (entry.toolName() != null && !entry.toolName().isBlank()) {
                    result.secondaryTitle = entry.toolName();
                }
                String status = entry.toolCallStatus();
                if (status != null && !status.isBlank()) {
                    result.toolStatus = Character.toUpperCase(status.charAt(0)) + status.substring(1);
                    result.secondaryIcon = statusIcon(status);
                }
            }
            case STATUS -> {
                // USAGE entries render as a single status line.
                if (entry.type() == AcpTranscriptEntryType.USAGE) {
                    result.content = usageLine(entry);
                } else {
                    result.content = text;
                }
            }
            default -> {
                result.content = text;
            }
        }
        return result;
    }

    /**
     * @return the first argument that is neither null nor blank, or the last
     *         one (so a fully-blank call still yields a title)
     */
    private static String firstNonBlank(String... values) {
        for (int i = 0; i < values.length - 1; i++) {
            if (values[i] != null && !values[i].isBlank()) {
                return values[i];
            }
        }
        return values[values.length - 1];
    }

    /**
     * Maps a raw ACP tool call status to a status icon name: a check for
     * completed, a cross for failed, a clock for everything still running.
     */
    private static String statusIcon(String status) {
        return switch (status == null ? "" : status.toLowerCase()) {
            case "completed" -> "actions/dialog-apply.png";
            case "failed", "cancelled" -> "actions/dialog-cancel.png";
            default -> "actions/amarok_clock.png";
        };
    }

    /**
     * @return a single-line rendering of a usage entry (the parts that are
     *         present, joined; empty when the entry carries no usage data)
     */
    private static String usageLine(AcpTranscriptEntry entry) {
        StringBuilder sb = new StringBuilder();
        appendPart(sb, entry.usageUsed(), entry.usageSize());
        appendPart(sb, entry.costAmount(), entry.costCurrency());
        if (entry.text() != null && !entry.text().isBlank()) {
            if (sb.length() > 0) {
                sb.append(" - ");
            }
            sb.append(entry.text());
        }
        return sb.toString();
    }

    private static void appendPart(StringBuilder sb, String value, String unit) {
        if (value == null || value.isBlank()) {
            return;
        }
        if (sb.length() > 0) {
            sb.append(" ");
        }
        sb.append(value);
        if (unit != null && !unit.isBlank()) {
            sb.append(unit);
        }
    }
}
