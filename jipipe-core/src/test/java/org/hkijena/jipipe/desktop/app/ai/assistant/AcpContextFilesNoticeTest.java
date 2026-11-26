package org.hkijena.jipipe.desktop.app.ai.assistant;

import org.hkijena.jipipe.api.acp.AcpAgentConventions;
import org.hkijena.jipipe.api.acp.AcpSessionRecord;
import org.hkijena.jipipe.api.acp.AcpTranscriptEntry;
import org.hkijena.jipipe.api.acp.AcpTranscriptEntryType;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pins the fresh-session context-files notice text and the condition under
 * which it shows. The notice names the agent's OWN convention files (an
 * opencode session must never be told about CLAUDE.md), and it only shows on
 * records whose transcript is still empty: a persisted NOTICE (an agent
 * notice or the session manager's error from a failed open) means the session
 * has content.
 */
class AcpContextFilesNoticeTest {

    @Test
    void textNamesTheAgentsOwnFiles() {
        String t = AcpContextFilesNotice.text(AcpAgentConventions.OPENCODE, 7);
        assertTrue(t.contains("AGENTS.md"));
        assertTrue(t.contains(".opencode/skills"));
        assertTrue(t.contains("seven") || t.contains("7"));
        assertFalse(t.contains("CLAUDE.md"));
    }

    @Test
    void textForTheGenericFallbackNamesTheInteropRoot() {
        assertTrue(AcpContextFilesNotice.text(AcpAgentConventions.GENERIC, 7).contains(".agents/skills"));
    }

    @Test
    void freshRecordShowsTheNotice() {
        AcpSessionRecord r = AcpSessionRecord.create("s", "New session", "acp:agent:opencode", "/tmp/x");
        assertTrue(AcpContextFilesNotice.shouldShow(r));
    }

    @Test
    void recordWithAnErrorNoticeSkipsTheNotice() {
        // The transcript NOTICE in this test represents content that only
        // exists after a successful open (a connection-death notice or a
        // failed prompt): such a record must not show the "files were
        // created" notice.
        AcpSessionRecord r = AcpSessionRecord.create("s", "New session", "acp:agent:opencode", "/tmp/x");
        r.getTranscript().add(new AcpTranscriptEntry("id", "mid", AcpTranscriptEntryType.NOTICE,
                "Opening the AI session failed: boom", null, null, null, null, null, null, null, null));
        assertFalse(AcpContextFilesNotice.shouldShow(r));
    }
}
