package org.hkijena.jipipe.api.acp;

import com.agentclientprotocol.sdk.spec.AcpSchema;
import org.junit.jupiter.api.Test;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class AcpSessionUpdateTranslatorTest {

    @Test
    void mapsMessageChunkToTranscriptEntry() {
        AcpSchema.SessionNotification n = new AcpSchema.SessionNotification("s1",
                new AcpSchema.AgentMessageChunk("agent_message_chunk",
                        new AcpSchema.TextContent("text", "hi", null, null), "m1", null));
        AcpTranscriptEntry e = new AcpSessionUpdateTranslator().translate(n).orElseThrow();
        assertEquals(AcpTranscriptEntryType.AGENT_MESSAGE, e.type());
        assertEquals("hi", e.text());
        assertEquals("m1", e.messageId());
    }

    @Test
    void unknownUpdateIsIgnoredGracefully() {
        AcpSchema.SessionNotification n = new AcpSchema.SessionNotification("s1", new AcpSchema.SessionUpdate() {});
        assertTrue(new AcpSessionUpdateTranslator().translate(n).isEmpty());
    }

    private static AcpSchema.SessionNotification n(AcpSchema.SessionUpdate update) {
        return new AcpSchema.SessionNotification("s1", update);
    }

    @Test
    void mapsUserAndThoughtChunks() {
        AcpTranscriptEntry user = new AcpSessionUpdateTranslator().translate(
                n(new AcpSchema.UserMessageChunk(new AcpSchema.TextContent("text", "yo", null, null), "mu"))).orElseThrow();
        assertEquals(AcpTranscriptEntryType.USER_MESSAGE, user.type());
        assertEquals("yo", user.text());
        assertEquals("mu", user.messageId());
        AcpTranscriptEntry thought = new AcpSessionUpdateTranslator().translate(
                n(new AcpSchema.AgentThoughtChunk(new AcpSchema.TextContent("text", "hmm", null, null), null))).orElseThrow();
        assertEquals(AcpTranscriptEntryType.AGENT_THOUGHT, thought.type());
        assertEquals("hmm", thought.text());
        assertNull(thought.messageId());
    }

    @Test
    void mapsToolCallAndToolCallUpdate() {
        AcpTranscriptEntry call = new AcpSessionUpdateTranslator().translate(n(new AcpSchema.ToolCall(
                "tool_call", "tc1", "reading", "read_file", null, AcpSchema.ToolCallStatus.PENDING,
                null, List.of(new AcpSchema.ToolCallLocation("/a/b.txt", 3)), null, null, null))).orElseThrow();
        assertEquals(AcpTranscriptEntryType.TOOL_CALL, call.type());
        assertEquals("tc1", call.toolCallId());
        assertEquals("read_file", call.toolName());
        assertEquals("pending", call.toolCallStatus());
        assertEquals("reading", call.text());
        assertEquals(List.of("/a/b.txt:3"), call.locations());

        AcpTranscriptEntry update = new AcpSessionUpdateTranslator().translate(n(new AcpSchema.ToolCallUpdateNotification(
                "tool_call_update", "tc1", null, null, null, AcpSchema.ToolCallStatus.IN_PROGRESS,
                null, null, null, null, null))).orElseThrow();
        assertEquals(AcpTranscriptEntryType.TOOL_CALL_UPDATE, update.type());
        assertEquals("tc1", update.toolCallId());
        assertEquals("in_progress", update.toolCallStatus());
        assertEquals(List.of(), update.locations());
    }

    @Test
    void mapsPlanEntries() {
        AcpTranscriptEntry plan = new AcpSessionUpdateTranslator().translate(n(new AcpSchema.Plan(List.of(
                new AcpSchema.PlanEntry("a", AcpSchema.PlanEntryPriority.HIGH, AcpSchema.PlanEntryStatus.PENDING),
                new AcpSchema.PlanEntry("b", AcpSchema.PlanEntryPriority.LOW, AcpSchema.PlanEntryStatus.COMPLETED))))).orElseThrow();
        assertEquals(AcpTranscriptEntryType.PLAN, plan.type());
        assertEquals("high: pending: a\nlow: completed: b", plan.text());
    }

    @Test
    void mapsUsageUpdate() {
        AcpTranscriptEntry usage = new AcpSessionUpdateTranslator().translate(n(new AcpSchema.UsageUpdate(
                "usage_update", 200L, 1000L, new AcpSchema.Cost(0.5, "USD", null), null))).orElseThrow();
        assertEquals(AcpTranscriptEntryType.USAGE, usage.type());
        assertNull(usage.text());
        assertEquals("200", usage.usageUsed());
        assertEquals("1000", usage.usageSize());
        assertEquals("0.5", usage.costAmount());
        assertEquals("USD", usage.costCurrency());
    }

    @Test
    void nonTextAndEmptyPayloadsAreIgnored() {
        AcpSessionUpdateTranslator t = new AcpSessionUpdateTranslator();
        // A chunk whose content is not a text block yields no entry.
        assertTrue(t.translate(n(new AcpSchema.AgentMessageChunk("agent_message_chunk",
                new AcpSchema.ImageContent("image", "AAA=", "image/png", null, null, null), "m", null))).isEmpty());
        // A plan without entries yields no entry.
        assertTrue(t.translate(n(new AcpSchema.Plan(List.of()))).isEmpty());
        // A null notification is ignored, not crashed on.
        assertTrue(t.translate(null).isEmpty());
    }
}
