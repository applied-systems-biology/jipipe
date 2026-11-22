package org.hkijena.jipipe.api.acp;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class AcpSessionRecordTest {

    @Test
    void roundTrips() throws Exception {
        AcpSessionRecord r = AcpSessionRecord.create("session-1", "OpenCode", "acp:agent:opencode", "/proj");
        r.setTranscript(List.of(new AcpTranscriptEntry("e1", "m1", AcpTranscriptEntryType.USER_MESSAGE,
                "hello", null, null, null, List.of(), null, null, null, null)));
        AcpSessionRecord copy = new ObjectMapper().readValue(new ObjectMapper().writeValueAsString(r), AcpSessionRecord.class);
        assertEquals("session-1", copy.getId());
        assertEquals(AcpTranscriptEntryType.USER_MESSAGE, copy.getTranscript().get(0).type());
    }

    @Test
    void nullsNormalizeToEmptyLists() {
        AcpTranscriptEntry e = new AcpTranscriptEntry("e", null, AcpTranscriptEntryType.NOTICE,
                "n", null, null, null, null, null, null, null, null);
        assertEquals(List.of(), e.locations());
        AcpSessionRecord r = new AcpSessionRecord("id", "t", "cfg", null, "/p", null, null, 1L, 2L, null);
        assertTrue(r.getAdditionalDirectories().isEmpty());
        assertTrue(r.getTranscript().isEmpty());
        r.setTranscript(null);
        r.setAdditionalDirectories(null);
        assertTrue(r.getTranscript().isEmpty());
        assertTrue(r.getAdditionalDirectories().isEmpty());
    }

    @Test
    void deriveTitleUsesFirstLine() {
        assertEquals("first line only", AcpSessionRecord.deriveTitle("first line only\nsecond line\nthird"));
    }

    @Test
    void deriveTitleCollapsesWhitespace() {
        assertEquals("a b c", AcpSessionRecord.deriveTitle("  a \t b   c\t\nsecond line"));
    }

    @Test
    void deriveTitleTruncatesAt48Chars() {
        String longLine = "x".repeat(60);
        String title = AcpSessionRecord.deriveTitle(longLine);
        assertEquals(49, title.length());
        assertTrue(title.endsWith("\u2026"));
        assertEquals("x".repeat(48) + "\u2026", title);
    }

    @Test
    void deriveTitleNullAndBlankYieldNull() {
        assertNull(AcpSessionRecord.deriveTitle(null));
        assertNull(AcpSessionRecord.deriveTitle(""));
        assertNull(AcpSessionRecord.deriveTitle("   \n  \t "));
    }
}
