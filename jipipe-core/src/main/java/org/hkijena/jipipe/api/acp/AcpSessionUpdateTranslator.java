package org.hkijena.jipipe.api.acp;

import com.agentclientprotocol.sdk.spec.AcpSchema;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

/**
 * Translates the agent's ACP {@code session/update} notifications into
 * {@link AcpTranscriptEntry transcript entries}: JIPipe's normalized render
 * model, independent of any agent's update names. The session manager (task 7)
 * installs this as the session update consumer, appends the non-empty results
 * to the session record's transcript, and groups chunks by their
 * {@code messageId} when rendering.
 * <p>
 * Variants this SDK maps: {@code user_message_chunk} to {@link
 * AcpTranscriptEntryType#USER_MESSAGE}, {@code agent_message_chunk} to
 * {@link AcpTranscriptEntryType#AGENT_MESSAGE}, {@code
 * agent_thought_chunk} to {@link AcpTranscriptEntryType#AGENT_THOUGHT},
 * {@code tool_call} to {@link AcpTranscriptEntryType#TOOL_CALL},
 * {@code tool_call_update} to {@link AcpTranscriptEntryType#TOOL_CALL_UPDATE},
 * {@code plan} to {@link AcpTranscriptEntryType#PLAN}, and
 * {@code usage_update} to {@link AcpTranscriptEntryType#USAGE}.
 * <p>
 * A message chunk whose content is missing or not a text block yields no
 * entry: the panel renders text, and an empty entry would be noise. The
 * structured variants (tool call, plan, usage) map what the variant exposes
 * and leave the rest null. Every other variant, and a text chunk without
 * content, yields {@link Optional#empty()}, so an agent that sends a
 * newer variant is ignored gracefully rather than crashing the transcript.
 * <p>
 * Note: the {@link AcpTranscriptEntryType#NOTICE} and {@link
 * AcpTranscriptEntryType#COMPACTION} constants have no producing variant in
 * this SDK version; they stay for persistence forward-compatibility (a saved
 * transcript may hold them once a newer agent or SDK reports them).
 */
public class AcpSessionUpdateTranslator {

    private static final Logger logger = LoggerFactory.getLogger(AcpSessionUpdateTranslator.class);

    /**
     * Translates one session update notification into a transcript entry, or
     * {@link Optional#empty()} when the variant is not mapped or carries no
     * renderable payload.
     *
     * @param notification the notification from the agent
     * @return the entry, or empty
     */
    public Optional<AcpTranscriptEntry> translate(AcpSchema.SessionNotification notification) {
        if (notification == null) {
            return Optional.empty();
        }
        AcpSchema.SessionUpdate update = notification.update();
        if (update instanceof AcpSchema.UserMessageChunk chunk) {
            return messageEntry(AcpTranscriptEntryType.USER_MESSAGE, chunk.messageId(), chunk.content());
        }
        if (update instanceof AcpSchema.AgentMessageChunk chunk) {
            return messageEntry(AcpTranscriptEntryType.AGENT_MESSAGE, chunk.messageId(), chunk.content());
        }
        if (update instanceof AcpSchema.AgentThoughtChunk chunk) {
            return messageEntry(AcpTranscriptEntryType.AGENT_THOUGHT, chunk.messageId(), chunk.content());
        }
        if (update instanceof AcpSchema.ToolCall toolCall) {
            return toolCallEntry(AcpTranscriptEntryType.TOOL_CALL, toolCall.toolCallId(), toolCall.title(),
                    toolCall.name(), toolCall.status(), toolCall.locations());
        }
        if (update instanceof AcpSchema.ToolCallUpdateNotification updateNotification) {
            return toolCallEntry(AcpTranscriptEntryType.TOOL_CALL_UPDATE, updateNotification.toolCallId(),
                    updateNotification.title(), updateNotification.name(), updateNotification.status(),
                    updateNotification.locations());
        }
        if (update instanceof AcpSchema.Plan plan) {
            return planEntry(plan.entries());
        }
        if (update instanceof AcpSchema.UsageUpdate usage) {
            // Usage feeds the session header via the structured fields; it has
            // no transcript text of its own.
            return Optional.of(new AcpTranscriptEntry(newId(), null, AcpTranscriptEntryType.USAGE,
                    null, null, null, null, null,
                    usage.used() == null ? null : String.valueOf(usage.used()),
                    usage.size() == null ? null : String.valueOf(usage.size()),
                    costAmount(usage), costCurrency(usage)));
        }
        // Commands, mode updates, config options, and session info are
        // control-plane updates: the session handle captures them
        // (AcpSession.captureProtocolState) before the transcript path, so
        // they are state, not transcript text. Any variant this SDK does not
        // model (UnknownSessionUpdate) stays ignored, per the protocol; the
        // debug log keeps the agent's newer variants visible to the
        // developer without touching the transcript.
        if (update instanceof AcpSchema.UnknownSessionUpdate) {
            logger.debug("Ignoring unknown session update: {}", update.getClass().getSimpleName());
        }
        return Optional.empty();
    }

    private static Optional<AcpTranscriptEntry> messageEntry(AcpTranscriptEntryType type, String messageId,
                                                             AcpSchema.ContentBlock content) {
        if (!(content instanceof AcpSchema.TextContent text)) {
            return Optional.empty();
        }
        return Optional.of(new AcpTranscriptEntry(newId(), messageId, type, text.text(),
                null, null, null, null, null, null, null, null));
    }

    private static Optional<AcpTranscriptEntry> toolCallEntry(AcpTranscriptEntryType type, String toolCallId,
                                                              String title, String toolName,
                                                              AcpSchema.ToolCallStatus status,
                                                              List<AcpSchema.ToolCallLocation> locations) {
        return Optional.of(new AcpTranscriptEntry(newId(), null, type, title, toolCallId,
                status == null ? null : status.value(), toolName, locationPaths(locations),
                null, null, null, null));
    }

    private static Optional<AcpTranscriptEntry> planEntry(List<AcpSchema.PlanEntry> entries) {
        if (entries == null || entries.isEmpty()) {
            return Optional.empty();
        }
        StringBuilder sb = new StringBuilder();
        for (AcpSchema.PlanEntry entry : entries) {
            if (sb.length() > 0) {
                sb.append('\n');
            }
            sb.append(priorityName(entry.priority())).append(": ")
                    .append(statusName(entry.status())).append(": ")
                    .append(entry.content());
        }
        return Optional.of(new AcpTranscriptEntry(newId(), null, AcpTranscriptEntryType.PLAN,
                sb.toString(), null, null, null, null, null, null, null, null));
    }

    private static String costAmount(AcpSchema.UsageUpdate usage) {
        AcpSchema.Cost cost = usage.cost();
        return cost == null ? null : String.valueOf(cost.amount());
    }

    private static String costCurrency(AcpSchema.UsageUpdate usage) {
        AcpSchema.Cost cost = usage.cost();
        return cost == null ? null : cost.currency();
    }

    private static String priorityName(AcpSchema.PlanEntryPriority priority) {
        return priority == null ? "" : priority.value().toLowerCase(Locale.ROOT);
    }

    private static String statusName(AcpSchema.PlanEntryStatus status) {
        return status == null ? "" : status.value().toLowerCase(Locale.ROOT);
    }

    private static List<String> locationPaths(List<AcpSchema.ToolCallLocation> locations) {
        if (locations == null) {
            return List.of();
        }
        List<String> paths = new java.util.ArrayList<>(locations.size());
        for (AcpSchema.ToolCallLocation location : locations) {
            if (location.line() == null) {
                paths.add(location.path());
            } else {
                paths.add(location.path() + ":" + location.line());
            }
        }
        return paths;
    }

    private static String newId() {
        return UUID.randomUUID().toString();
    }
}
