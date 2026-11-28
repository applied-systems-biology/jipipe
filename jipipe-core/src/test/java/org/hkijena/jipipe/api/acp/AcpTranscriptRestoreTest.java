package org.hkijena.jipipe.api.acp;

import com.agentclientprotocol.sdk.spec.AcpSchema;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class AcpTranscriptRestoreTest {

    private static AcpSessionRecord sample() {
        AcpSessionRecord r = AcpSessionRecord.create("s", "T", "cfg", "/proj");
        r.setTranscript(List.of(
            new AcpTranscriptEntry("e1", "m1", AcpTranscriptEntryType.USER_MESSAGE, "hello", null, null, null, List.of(), null, null, null, null),
            new AcpTranscriptEntry("e2", "m2", AcpTranscriptEntryType.AGENT_MESSAGE, "hi there", null, null, null, List.of(), null, null, null, null)));
        return r;
    }

    @Test
    void exportsMarkdownWithRoles() {
        String md = AcpTranscriptExport.toMarkdown(sample(), 100_000);
        assertTrue(md.contains("**User:** hello"));
        assertTrue(md.contains("**Agent:** hi there"));
    }

    @Test
    void exportsMarkdownWithMcpCalls() {
        // The MCP layer's call records ride the transcript (one entry per
        // dispatch attempt): the restore primer renders them as MCP lines.
        AcpSessionRecord r = AcpSessionRecord.create("s", "T", "cfg", "/proj");
        r.setTranscript(List.of(new AcpTranscriptEntry("m1", null, AcpTranscriptEntryType.MCP_CALL,
                "ok (120 ms)", null, null, "add_node", List.of(), null, null, null, null)));
        String md = AcpTranscriptExport.toMarkdown(r, 100_000);
        assertTrue(md.contains("**MCP add_node:** ok (120 ms)"), md);
    }

    @Test
    void truncatedExportKeepsHeadAndTail() {
        AcpSessionRecord r = sample();
        String md = AcpTranscriptExport.toMarkdown(r, 10);
        assertTrue(md.contains("--- transcript truncated ---"));
    }

    @Test
    void embeddedContextPrependsResourceBlock(@TempDir Path dir) {
        var primer = AcpTranscriptRestore.primer(sample(), true, null);
        List<AcpSchema.ContentBlock> blocks = new ArrayList<>();
        primer.apply(blocks);
        assertInstanceOf(AcpSchema.Resource.class, blocks.get(0));
    }

    @Test
    void fallbackInstructsAgentToReadFile(@TempDir Path dir) {
        Path f = AcpTranscriptRestore.writeTranscript(sample(), dir);
        var primer = AcpTranscriptRestore.primer(sample(), false, f);
        List<AcpSchema.ContentBlock> blocks = new ArrayList<>();
        primer.apply(blocks);
        assertInstanceOf(AcpSchema.TextContent.class, blocks.get(0));
        assertTrue(((AcpSchema.TextContent) blocks.get(0)).text().contains(f.toAbsolutePath().toString()));
    }

    @Test
    void writeTranscriptWritesUnderJipipeAcpDir(@TempDir Path dir) throws Exception {
        Path f = AcpTranscriptRestore.writeTranscript(sample(), dir);
        // The file is <dir>/.jipipe-acp/transcripts/<sanitized-id>.md and is absolute.
        assertTrue(f.isAbsolute());
        assertEquals(".jipipe-acp", f.getParent().getParent().getFileName().toString());
        assertEquals("transcripts", f.getParent().getFileName().toString());
        assertEquals(dir.toAbsolutePath(), f.getParent().getParent().getParent().toAbsolutePath());
        assertTrue(f.getFileName().toString().endsWith(".md"));
        assertTrue(Files.exists(f));
        String content = Files.readString(f);
        assertTrue(content.contains("**User:** hello"));
        assertTrue(content.contains("**Agent:** hi there"));
    }

    @Test
    void transcriptFileNameIsStableAndSanitized() {
        String a = AcpTranscriptRestore.transcriptFileName("my session/1");
        String b = AcpTranscriptRestore.transcriptFileName("my session/1");
        assertEquals(a, b);
        // Illegal chars replaced with _; a hash suffix appended for distinctness.
        assertTrue(a.endsWith(".md"));
        String base = a.substring(0, a.length() - 3);
        assertFalse(base.contains("/"));
        // Two different ids that sanitize to the SAME base ("+" and space both
        // become "_") must still get distinct file names via the hash suffix.
        String c = AcpTranscriptRestore.transcriptFileName("my+session/1");
        String d = AcpTranscriptRestore.transcriptFileName("my session/1");
        assertEquals("my_session_1", c.substring(0, c.length() - 3).split("-")[0]);
        assertNotEquals(c, d);
    }

    @Test
    void rendersAllRolesAndSkipsBlankText() {
        AcpSessionRecord r = AcpSessionRecord.create("s", "T", "cfg", "/proj");
        r.setTranscript(List.of(
            new AcpTranscriptEntry("e1", null, AcpTranscriptEntryType.AGENT_THOUGHT, "hmm", null, null, null, List.of(), null, null, null, null),
            new AcpTranscriptEntry("e2", null, AcpTranscriptEntryType.TOOL_CALL, "reading a.txt", "tc1", "completed", "read_file", List.of(), null, null, null, null),
            new AcpTranscriptEntry("e3", null, AcpTranscriptEntryType.TOOL_CALL_UPDATE, null, "tc1", "completed", "read_file", List.of(), null, null, null, null),
            new AcpTranscriptEntry("e4", null, AcpTranscriptEntryType.PLAN, "step one", null, null, null, List.of(), null, null, null, null),
            new AcpTranscriptEntry("e5", null, AcpTranscriptEntryType.NOTICE, "note here", null, null, null, List.of(), null, null, null, null),
            new AcpTranscriptEntry("e6", null, AcpTranscriptEntryType.USAGE, null, null, null, null, List.of(), "200", "1000", "0.5", "USD"),
            new AcpTranscriptEntry("e7", null, AcpTranscriptEntryType.AGENT_MESSAGE, "   ", null, null, null, List.of(), null, null, null, null)));
        String md = AcpTranscriptExport.toMarkdown(r, 100_000);
        assertTrue(md.contains("**Agent (thinking):** hmm"));
        assertTrue(md.contains("**Tool read_file (completed):** reading a.txt"));
        assertTrue(md.contains("**Plan:** step one"));
        assertTrue(md.contains("**Notice:** note here"));
        assertTrue(md.contains("_(usage: 200/1000, cost: 0.5 USD)_"));
        // A blank-text entry is skipped, so it leaves no "**Agent:**" block.
        assertFalse(md.contains("**Agent:**   "));
        // A tool call update with no text is skipped: only the single TOOL_CALL
        // with text is rendered, so the tool header appears exactly once.
        int count = 0;
        int idx = 0;
        while ((idx = md.indexOf("**Tool read_file", idx)) >= 0) {
            count++;
            idx++;
        }
        assertEquals(1, count);
    }

    @Test
    void truncatedExportKeepsHeadAndTailContent() {
        // A long transcript that exceeds the cap keeps the first entry (head)
        // and the last entry (tail) around the marker.
        AcpSessionRecord r = AcpSessionRecord.create("s", "T", "cfg", "/proj");
        List<AcpTranscriptEntry> entries = new ArrayList<>();
        for (int i = 0; i < 50; i++) {
            entries.add(new AcpTranscriptEntry("e" + i, null, AcpTranscriptEntryType.AGENT_MESSAGE,
                    "line " + i, null, null, null, List.of(), null, null, null, null));
        }
        r.setTranscript(entries);
        String md = AcpTranscriptExport.toMarkdown(r, 200);
        assertTrue(md.contains(AcpTranscriptExport.TRUNCATION_MARKER));
        assertTrue(md.contains("**Agent:** line 0"));
        assertTrue(md.contains("**Agent:** line 49"));
    }

    @Test
    void restoreResultFactoriesReturnModesAndBadges() {
        assertEquals("native", AcpRestoreResult.nativeResult().mode());
        assertEquals("ai.badge.restored.native", AcpRestoreResult.nativeResult().badgeKey());
        assertEquals("reinject", AcpRestoreResult.reinjectResult().mode());
        assertEquals("ai.badge.restored.reinjected", AcpRestoreResult.reinjectResult().badgeKey());
        assertEquals("fresh", AcpRestoreResult.freshResult().mode());
        assertEquals("ai.badge.restored.fresh", AcpRestoreResult.freshResult().badgeKey());
    }

    @Test
    void fallbackPrimerRequiresTranscriptFile() {
        assertThrows(IllegalArgumentException.class, () -> AcpTranscriptRestore.primer(sample(), false, null));
    }
}
