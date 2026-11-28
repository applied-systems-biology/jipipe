package org.hkijena.jipipe.desktop.app.chat;

import org.hkijena.jipipe.api.acp.*;
import org.hkijena.jipipe.desktop.app.chat.api.JIPipeDesktopAcpChatLog;
import org.hkijena.jipipe.desktop.app.chat.api.JIPipeDesktopAcpChatLogEntry;
import org.hkijena.jipipe.desktop.app.chat.api.JIPipeDesktopAcpEntryType;
import org.junit.jupiter.api.Test;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class JIPipeDesktopAcpEntryMappingTest {
    @Test
    void mapsEngineEntriesToUiTypes() {
        assertEquals(JIPipeDesktopAcpEntryType.USER, JIPipeDesktopAcpEntryType.from(
                new AcpTranscriptEntry("e", "m", AcpTranscriptEntryType.USER_MESSAGE, "x", null, null, null, List.of(), null, null, null, null)));
        assertEquals(JIPipeDesktopAcpEntryType.TOOL_CALL, JIPipeDesktopAcpEntryType.from(
                new AcpTranscriptEntry("e", "m", AcpTranscriptEntryType.TOOL_CALL, "x", "tc1", "pending", "read_file", List.of(), null, null, null, null)));
    }

    @Test
    void toolCallProjectsNameAndStatusSeparately() {
        // The protocol's typical initial state: a TOOL_CALL that carries a
        // status ("pending") AND a tool name. The name and the status must
        // project into SEPARATE fields, so the status does not clobber the
        // tool-name projection the one-liner reads as its semibold name.
        AcpTranscriptEntry pending = new AcpTranscriptEntry("e", "m",
                AcpTranscriptEntryType.TOOL_CALL, "read file.txt", "tc1", "pending",
                "read_file", List.of(), null, null, null, null);
        JIPipeDesktopAcpChatLogEntry call = JIPipeDesktopAcpChatLogEntry.from(pending);
        assertEquals("read_file", call.getSecondaryTitle(),
                "the tool name must survive in the secondary title, not the status");
        assertEquals("Pending", call.getToolStatus(),
                "the status must project to its own carrier");
        // A TOOL_CALL_UPDATE carries a status but no name: it must not touch
        // the name projection either.
        AcpTranscriptEntry update = new AcpTranscriptEntry("e", "m",
                AcpTranscriptEntryType.TOOL_CALL_UPDATE, null, "tc1", "completed",
                "read_file", List.of(), null, null, null, null);
        JIPipeDesktopAcpChatLogEntry updateEntry = JIPipeDesktopAcpChatLogEntry.from(update);
        assertEquals("Completed", updateEntry.getToolStatus());
        assertEquals(null, updateEntry.getSecondaryTitle(),
                "an update has no tool name to project into the secondary title");
    }

    @Test
    void mcpCallProjectsOperationIdOutcomeAndStatus() {
        // The MCP call record: the operation id is the row's name (the
        // secondary title, like a tool call's name), the outcome line the
        // content, and the carried status (mapped from the dispatch outcome)
        // drives the status carrier - a finished call must never render as
        // "Running" (the tool-call row's null-status fallback).
        AcpTranscriptEntry ok = new AcpTranscriptEntry("e", null, AcpTranscriptEntryType.MCP_CALL,
                "ok (120 ms)", null, "completed", "add_node", List.of(), null, null, null, null);
        JIPipeDesktopAcpChatLogEntry entry = JIPipeDesktopAcpChatLogEntry.from(ok);
        assertEquals(JIPipeDesktopAcpEntryType.MCP, entry.getType());
        assertEquals("add_node", entry.getSecondaryTitle(),
                "the operation id must be the row's name");
        assertEquals("ok (120 ms)", entry.getContent());
        assertEquals("Completed", entry.getToolStatus());

        AcpTranscriptEntry refused = new AcpTranscriptEntry("e2", null, AcpTranscriptEntryType.MCP_CALL,
                "refused (3 ms)", null, "failed", "set_parameter", List.of(), null, null, null, null);
        JIPipeDesktopAcpChatLogEntry refusedEntry = JIPipeDesktopAcpChatLogEntry.from(refused);
        assertEquals("set_parameter", refusedEntry.getSecondaryTitle());
        assertEquals("Failed", refusedEntry.getToolStatus());
    }

    @Test
    void mapsEdgeCasesAndMergesStreamedChunksByMessageId() {
        // USAGE renders as the UI-only STATUS line; the UI-only states exist
        // for the panel to use; a null entry maps to a sane default (no crash).
        assertEquals(JIPipeDesktopAcpEntryType.STATUS, JIPipeDesktopAcpEntryType.from(
                new AcpTranscriptEntry("e", "m", AcpTranscriptEntryType.USAGE, null, null, null, null, List.of(), "1k", "tokens", "0.01", "USD")));
        assertNotNull(JIPipeDesktopAcpEntryType.valueOf("STATUS"));
        assertNotNull(JIPipeDesktopAcpEntryType.valueOf("ERROR"));
        assertNotNull(JIPipeDesktopAcpEntryType.valueOf("COMPLETE"));
        assertEquals(JIPipeDesktopAcpEntryType.STATUS, JIPipeDesktopAcpEntryType.from(null));

        // The streaming merge: consecutive agent chunks that share a message
        // id append to one row; a new id starts a row; a non-mergeable type
        // always adds a row.
        JIPipeDesktopAcpChatLog log = new JIPipeDesktopAcpChatLog();
        log.appendStreaming(agentChunk("m1", "Hel"));
        log.appendStreaming(agentChunk("m1", "lo "));
        log.appendStreaming(agentChunk("m1", "world"));
        assertEquals(1, log.size(), "same-message-id agent chunks must merge into one row");
        assertEquals("Hello world", log.getLastEntry().getContent());
        log.appendStreaming(agentChunk("m2", "Second"));
        assertEquals(2, log.size());
        log.appendStreaming(new AcpTranscriptEntry("e3", "m2", AcpTranscriptEntryType.TOOL_CALL, "read",
                "tc", "done", "read_file", List.of(), null, null, null, null));
        assertEquals(3, log.size(), "a non-mergeable type always adds a row");
    }

    private static AcpTranscriptEntry agentChunk(String messageId, String text) {
        return new AcpTranscriptEntry("e", messageId, AcpTranscriptEntryType.AGENT_MESSAGE, text,
                null, null, null, List.of(), null, null, null, null);
    }
}
