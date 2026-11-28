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
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The display types of a chat log entry. This is the UI-facing projection of
 * the engine's {@link AcpTranscriptEntryType} (the engine type crosses the UI
 * boundary; there is no parallel chat message model): every engine type maps
 * to exactly one of these via {@link #from(AcpTranscriptEntry)}, and the UI
 * adds the states the engine does not produce ({@link #STATUS},
 * {@link #ERROR}, {@link #COMPLETE}).
 * <p>
 * {@link #USER} and {@link #AGENT} are the streaming-mergeable types:
 * consecutive engine chunks that share a message id are merged into the last
 * rendered entry of the same type and id so token streaming reads as
 * streaming (see {@code JIPipeDesktopAcpChatLog#appendStreaming}).
 */
public enum JIPipeDesktopAcpEntryType {
    USER("You", "actions/user.png", JIPipeDesktopAcpChatLogEntryContentType.Markdown,
            JIPipeDesktopAcpChatLogEntryCollapsibleStrategy.AlwaysShown),
    AGENT("Agent", "actions/ai.png", JIPipeDesktopAcpChatLogEntryContentType.Markdown,
            JIPipeDesktopAcpChatLogEntryCollapsibleStrategy.AlwaysShown),
    AGENT_THOUGHT("Thought", "actions/ai.png", JIPipeDesktopAcpChatLogEntryContentType.Text,
            JIPipeDesktopAcpChatLogEntryCollapsibleStrategy.Default),
    TOOL_CALL("Tool call", "actions/tools-wizard.png", JIPipeDesktopAcpChatLogEntryContentType.Text,
            JIPipeDesktopAcpChatLogEntryCollapsibleStrategy.Default),
    MCP("MCP call", "actions/tools-wizard.png", JIPipeDesktopAcpChatLogEntryContentType.Text,
            JIPipeDesktopAcpChatLogEntryCollapsibleStrategy.Default),
    PLAN("Plan", "actions/tools-wizard.png", JIPipeDesktopAcpChatLogEntryContentType.Text,
            JIPipeDesktopAcpChatLogEntryCollapsibleStrategy.Default),
    NOTICE("Notice", "actions/dialog-information.png", JIPipeDesktopAcpChatLogEntryContentType.Text,
            JIPipeDesktopAcpChatLogEntryCollapsibleStrategy.AlwaysShown),
    COMPACTION("Context condensed", "actions/dialog-information.png", JIPipeDesktopAcpChatLogEntryContentType.Text,
            JIPipeDesktopAcpChatLogEntryCollapsibleStrategy.AlwaysShown),
    STATUS("Status", "actions/view-history.png", JIPipeDesktopAcpChatLogEntryContentType.Text,
            JIPipeDesktopAcpChatLogEntryCollapsibleStrategy.Default),
    ERROR("Error", "actions/dialog-error.png", JIPipeDesktopAcpChatLogEntryContentType.Text,
            JIPipeDesktopAcpChatLogEntryCollapsibleStrategy.AlwaysShown),
    COMPLETE("Complete", "actions/dialog-ok.png", JIPipeDesktopAcpChatLogEntryContentType.None,
            JIPipeDesktopAcpChatLogEntryCollapsibleStrategy.AlwaysShown);

    private static final Logger logger = LoggerFactory.getLogger(JIPipeDesktopAcpEntryType.class);

    private final String title;
    private final String iconName;
    private final JIPipeDesktopAcpChatLogEntryContentType contentType;
    private final JIPipeDesktopAcpChatLogEntryCollapsibleStrategy collapsibleStrategy;

    JIPipeDesktopAcpEntryType(String title, String iconName, JIPipeDesktopAcpChatLogEntryContentType contentType,
                              JIPipeDesktopAcpChatLogEntryCollapsibleStrategy collapsibleStrategy) {
        this.title = title;
        this.iconName = iconName;
        this.contentType = contentType;
        this.collapsibleStrategy = collapsibleStrategy;
    }

    public String getTitle() {
        return title;
    }

    public String getIconName() {
        return iconName;
    }

    public JIPipeDesktopAcpChatLogEntryContentType getContentType() {
        return contentType;
    }

    public JIPipeDesktopAcpChatLogEntryCollapsibleStrategy getCollapsibleStrategy() {
        return collapsibleStrategy;
    }

    /**
     * @return whether this type merges consecutive same-message-id chunks
     *         (the streamed {@code AGENT_MESSAGE}/{@code USER_MESSAGE} cases)
     */
    public boolean isMergeable() {
        // AGENT_THOUGHT merges like AGENT: a thinking phase streams several
        // chunks with one message id, and the log renders the phase as one
        // collapsible "Thinking" block.
        return this == USER || this == AGENT || this == AGENT_THOUGHT;
    }

    /**
     * Maps one engine transcript entry to its display type. Every engine
     * type has a mapping; a null or unknown engine type falls back to
     * {@link #STATUS} (a sane, non-crashing default) with a warning, so a
     * future engine type never breaks the UI.
     *
     * @param entry the engine entry, may be null
     * @return the display type, never null
     */
    public static JIPipeDesktopAcpEntryType from(AcpTranscriptEntry entry) {
        AcpTranscriptEntryType type = entry == null ? null : entry.type();
        if (type == null) {
            logger.warn("AcpTranscriptEntry with a null type; rendering as STATUS");
            return STATUS;
        }
        return switch (type) {
            case USER_MESSAGE -> USER;
            case AGENT_MESSAGE -> AGENT;
            case AGENT_THOUGHT -> AGENT_THOUGHT;
            case TOOL_CALL, TOOL_CALL_UPDATE -> TOOL_CALL;
            case MCP_CALL -> MCP;
            case PLAN -> PLAN;
            case NOTICE -> NOTICE;
            case USAGE -> STATUS;
            case COMPACTION -> COMPACTION;
        };
    }
}
