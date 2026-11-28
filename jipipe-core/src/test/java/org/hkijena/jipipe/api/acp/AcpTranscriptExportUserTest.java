package org.hkijena.jipipe.api.acp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;

import static org.hkijena.jipipe.api.acp.AcpTranscriptEntryType.AGENT_MESSAGE;
import static org.hkijena.jipipe.api.acp.AcpTranscriptEntryType.AGENT_THOUGHT;
import static org.hkijena.jipipe.api.acp.AcpTranscriptEntryType.MCP_CALL;
import static org.hkijena.jipipe.api.acp.AcpTranscriptEntryType.PLAN;
import static org.hkijena.jipipe.api.acp.AcpTranscriptEntryType.USER_MESSAGE;
import static org.hkijena.jipipe.api.acp.AcpTranscriptEntryType.USAGE;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Pins the user-facing transcript export: {@link AcpTranscriptExport#toUserMarkdown},
 * {@link AcpTranscriptExport#toJson}, and {@link AcpTranscriptExport#suggestFileName}.
 * The restore primer's format ({@link AcpTranscriptExport#toMarkdown}) is pinned by
 * {@link AcpTranscriptRestoreTest} and must stay byte-identical.
 */
class AcpTranscriptExportUserTest {

    private static AcpSessionRecord recordWith(List<AcpTranscriptEntry> entries) {
        AcpSessionRecord r = AcpSessionRecord.create("s", "T", "cfg", "/proj");
        r.setTranscript(entries);
        return r;
    }

    private static AcpTranscriptEntry chunk(String id, String messageId, AcpTranscriptEntryType type, String text) {
        return new AcpTranscriptEntry(id, messageId, type, text, null, null, null, List.of(), null, null, null, null);
    }

    private static AcpTranscriptEntry toolCall(String id, String messageId, String text, String toolName, String status) {
        return new AcpTranscriptEntry(id, messageId, AcpTranscriptEntryType.TOOL_CALL, text, "tc-" + id, status, toolName, List.of(), null, null, null, null);
    }

    private static AcpTranscriptEntry usage(String used, String size, String amount, String currency) {
        return new AcpTranscriptEntry("u" + used, null, USAGE, null, null, null, null, List.of(), used, size, amount, currency);
    }

    @Test
    void streamedChunksBecomeOneParagraph() {
        AcpSessionRecord r = recordWith(List.of(
                chunk("a1", "m1", AGENT_MESSAGE, "Hello "),
                chunk("a2", "m1", AGENT_MESSAGE, "world"),
                chunk("a3", "m1", AGENT_MESSAGE, ".")));
        String md = AcpTranscriptExport.toUserMarkdown(r);
        assertTrue(md.contains("Hello world."));
        assertEquals(1, md.lines().filter(l -> l.startsWith("### Agent")).count());
    }

    @Test
    void jsonRoundTripsTheTranscript() throws Exception {
        AcpSessionRecord r = recordWith(List.of(chunk("a1", "m1", AGENT_MESSAGE, "Hi")));
        String json = AcpTranscriptExport.toJson(r);
        ObjectMapper mapper = new ObjectMapper();
        JsonNode root = mapper.readTree(json);
        assertEquals(1, root.path("transcript").size());
        assertTrue(root.path("session").path("title").asText().equals(r.getTitle()));
        // The entries survive a read through the same stack the ai-sessions
        // persistence part uses (a plain mapper, readerForListOf).
        List<AcpTranscriptEntry> entries = mapper.readerForListOf(AcpTranscriptEntry.class).readValue(root.get("transcript"));
        assertEquals(1, entries.size());
        assertEquals(AcpTranscriptEntryType.AGENT_MESSAGE, entries.get(0).type());
        assertEquals("Hi", entries.get(0).text());
    }

    @Test
    void primerFormatIsUnchanged() {
        AcpSessionRecord r = recordWith(List.of(chunk("a1", "m1", AGENT_MESSAGE, "Hi")));
        assertTrue(AcpTranscriptExport.toMarkdown(r, 100_000).contains("**Agent:**"));
    }

    @Test
    void mcpCallsAppearInTheUserMarkdown() {
        // One bullet line per MCP dispatch attempt (the tool-call line shape,
        // with the operation id as the name and the outcome as the text).
        AcpSessionRecord r = recordWith(List.of(new AcpTranscriptEntry("m1", null, MCP_CALL,
                "ok (120 ms)", null, null, "add_node", List.of(), null, null, null, null)));
        String md = AcpTranscriptExport.toUserMarkdown(r);
        assertTrue(md.contains("- add_node: ok (120 ms)"), md);
    }

    @Test
    void toolCallsRenderOneLineEachAndAreNotMerged() {
        AcpSessionRecord r = recordWith(List.of(
                toolCall("a1", "m1", "reading a.txt", "read_file", "completed"),
                toolCall("a2", "m1", "running the tests", "bash", "in_progress")));
        String md = AcpTranscriptExport.toUserMarkdown(r);
        assertTrue(md.contains("- (completed) read_file: reading a.txt"));
        assertTrue(md.contains("- (in_progress) bash: running the tests"));
        // One line per entry: the shared message id does not merge tool calls.
        assertEquals(2, md.lines().filter(l -> l.startsWith("- (")).count());
    }

    @Test
    void chunkWithoutMessageIdRendersAsItsOwnBlock() {
        AcpSessionRecord r = recordWith(List.of(
                chunk("a1", null, AGENT_MESSAGE, "one"),
                chunk("a2", null, AGENT_MESSAGE, "two")));
        // Fail fast instead of hanging the suite if the merge loop ever
        // regresses into an endless walk (null message ids never merge).
        String md = assertTimeoutPreemptively(Duration.ofSeconds(5), () -> AcpTranscriptExport.toUserMarkdown(r));
        assertEquals(2, md.lines().filter(l -> l.equals("### Agent")).count());
        assertFalse(md.contains("onetwo"));
    }

    @Test
    void chunksWithDifferentMessageIdsDoNotMerge() {
        AcpSessionRecord r = recordWith(List.of(
                chunk("a1", "m1", AGENT_MESSAGE, "first"),
                chunk("a2", "m2", AGENT_MESSAGE, "second")));
        String md = AcpTranscriptExport.toUserMarkdown(r);
        assertEquals(2, md.lines().filter(l -> l.equals("### Agent")).count());
        assertFalse(md.contains("firstsecond"));
    }

    @Test
    void userMessagesAndThoughtsRenderAsSeparateBlocks() {
        AcpSessionRecord r = recordWith(List.of(
                chunk("a1", "m1", USER_MESSAGE, "hello"),
                chunk("a2", "m2", AGENT_THOUGHT, "hmm"),
                chunk("a3", "m3", AGENT_MESSAGE, "hi there")));
        String md = AcpTranscriptExport.toUserMarkdown(r);
        assertTrue(md.contains("### User\n\nhello"));
        assertTrue(md.contains("### Agent (thinking)\n\nhmm"));
        assertTrue(md.contains("### Agent\n\nhi there"));
    }

    @Test
    void plansBecomeOneBlockWithOneLinePerEntry() {
        AcpSessionRecord r = recordWith(List.of(
                chunk("a1", null, PLAN, "1: pending: do a"),
                chunk("a2", null, PLAN, "2: completed: do b")));
        String md = AcpTranscriptExport.toUserMarkdown(r);
        List<String> lines = md.lines().toList();
        assertEquals(1, lines.stream().filter(l -> l.equals("### Plan")).count());
        assertTrue(lines.contains("- 1: pending: do a"));
        assertTrue(lines.contains("- 2: completed: do b"));
    }

    @Test
    void usageBecomesTrailingFooterLine() {
        AcpSessionRecord r = recordWith(List.of(
                chunk("a1", "m1", AGENT_MESSAGE, "Hi"),
                usage("100", "1000", "0.1", "USD"),
                usage("200", "1000", "0.5", "USD")));
        String md = AcpTranscriptExport.toUserMarkdown(r);
        assertTrue(md.contains("_usage: 200 / 1000 (0.5 USD)_"));
        // One footer (the latest usage): earlier updates do not stack up.
        assertEquals(1, md.lines().filter(l -> l.startsWith("_usage:")).count());
        List<String> lines = md.lines().filter(l -> !l.isBlank()).toList();
        assertEquals("_usage: 200 / 1000 (0.5 USD)_", lines.get(lines.size() - 1));
    }

    @Test
    void emptyTranscriptYieldsHeaderOnlyDocument() {
        AcpSessionRecord r = recordWith(List.of());
        r.setTitle("My session");
        String md = AcpTranscriptExport.toUserMarkdown(r);
        assertTrue(md.contains("My session"));
        assertTrue(md.contains(r.getId()));
        assertTrue(md.lines().noneMatch(l -> l.startsWith("###")));
    }

    @Test
    void suggestedFileNameContainsSlugAndExtension() {
        AcpSessionRecord r = recordWith(List.of());
        r.setTitle("My Fancy Session!");
        String name = AcpTranscriptExport.suggestFileName(r, "json");
        assertTrue(name.matches("my-fancy-session-\\d{8}-\\d{4}\\.json"));
    }

    @Test
    void suggestedFileNameTrimsLongTitlesToSixtyCharacters() {
        AcpSessionRecord r = recordWith(List.of());
        r.setTitle("x".repeat(80));
        String name = AcpTranscriptExport.suggestFileName(r, "json");
        assertTrue(name.matches("x{60}-\\d{8}-\\d{4}\\.json"));
    }

    @Test
    void suggestedFileNameFallsBackToSessionIdWithoutTitle() {
        AcpSessionRecord r = recordWith(List.of());
        r.setTitle("   ");
        String name = AcpTranscriptExport.suggestFileName(r, "md");
        assertTrue(name.matches("session-" + r.getId() + "-\\d{8}-\\d{4}\\.md"));
    }
}
