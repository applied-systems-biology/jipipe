package org.hkijena.jipipe.api.acp;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.util.List;

/**
 * One normalized entry of a session's transcript, independent of any agent's
 * ACP {@code session/update} variant. The session manager (task 7) produces
 * these from the agent's updates, and the AI panel renders them.
 * <p>
 * This is the persistence-facing data model: it is serialized with JIPipe's
 * Jackson 2 stack and stored in the project's {@code ai-sessions} part. The
 * record is immutable; {@code locations} is defensively copied on creation so
 * a caller cannot mutate the entry through a list it still holds, and is
 * normalized to an empty list when null. The {@code usage} and {@code cost}
 * fields are strings (the agent's raw values), not parsed numbers, so an
 * unknown unit or format is preserved verbatim.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record AcpTranscriptEntry(
        String id,
        String messageId,
        AcpTranscriptEntryType type,
        String text,
        String toolCallId,
        String toolCallStatus,
        String toolName,
        List<String> locations,
        String usageUsed,
        String usageSize,
        String costAmount,
        String costCurrency) {

    /**
     * Creates an entry, normalizing a null {@code locations} to an empty list
     * and making a non-null one unmodifiable, so both branches yield an
     * immutable list and the record is immutable all the way through.
     */
    public AcpTranscriptEntry {
        if (locations == null) {
            locations = List.of();
        } else {
            locations = List.copyOf(locations);
        }
    }
}
