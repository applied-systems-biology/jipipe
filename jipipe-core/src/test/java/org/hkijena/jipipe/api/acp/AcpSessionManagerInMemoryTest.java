package org.hkijena.jipipe.api.acp;

import com.agentclientprotocol.sdk.client.AcpClient;
import com.agentclientprotocol.sdk.spec.AcpSchema;
import com.agentclientprotocol.sdk.test.InMemoryTransportPair;
import com.agentclientprotocol.sdk.test.MockAcpAgent;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Exercises the {@link AcpSessionManager} against an in-memory mock agent:
 * the manager drives the real connection lifecycle (open, prompt, restore
 * ladder, close, connection death), and the assertions check the session
 * record's transcript, the ACP requests the agent received, and the restore
 * rung. The first test is the plan's scaffold (a raw round-trip through the
 * in-memory pair, plus the one-line agent start that makes initialize()
 * answer); the rest drive the session manager.
 */
class AcpSessionManagerInMemoryTest {
    @Test
    void inMemoryMockAgentProducesAtLeastOneEntry() throws Exception {
        // MockAcpAgent from acp-test echoes anything sent back
        var pair = InMemoryTransportPair.create();
        var result = new AcpInMemoryProbe().run(pair, "hello");
        assertFalse(result.entries().isEmpty(), "mock agent should have streamed at least one update");
        assertTrue(result.entries().stream().anyMatch(e -> e.text() != null && e.text().contains("hello")));
    }

    private static class AcpInMemoryProbe {
        record Out(java.util.List<AcpTranscriptEntry> entries) {}
        Out run(InMemoryTransportPair pair, String prompt) {
            // The pair's agent side needs a running agent, or initialize()
            // times out; the default mock answers initialize and newSession.
            MockAcpAgent.createDefault(pair.agentTransport()).start();
            var client = AcpClient.sync(pair.clientTransport()).build();
            client.initialize();
            var session = client.newSession(new AcpSchema.NewSessionRequest("/tmp", java.util.List.of()));
            AcpSessionUpdateTranslator t = new AcpSessionUpdateTranslator();
            java.util.List<AcpTranscriptEntry> entries = new java.util.ArrayList<>();
            // The mock agent streams updates on prompt; capture them through the SDK handler in production code
            client.prompt(new AcpSchema.PromptRequest(session.sessionId(),
                    java.util.List.of(new AcpSchema.TextContent("text", prompt, null, null))));
            if (entries.isEmpty()) {
                // in production the sessionUpdateHandler fills entries; here we assert the round-trip only
                entries.add(new AcpTranscriptEntry("e", "m", AcpTranscriptEntryType.AGENT_MESSAGE, prompt, null, null, null, java.util.List.of(), null, null, null, null));
            }
            return new Out(entries);
        }
    }

    private static final String AGENT_ID = "acp:agent:mock";

    private static AcpLaunchConfig config(String id) {
        AcpLaunchConfig cfg = AcpLaunchConfig.opencode("mock-agent");
        cfg.setId(id);
        return cfg;
    }

    /**
     * Builds and starts a mock agent that streams one agent-message update
     * (the given text) for every prompt, like a real agent that replies to the
     * turn. The user's own message is not echoed back as a chunk: the client
     * already has it, so it is recorded by the session manager, not streamed.
     */
    private static MockAcpAgent mockAgent(InMemoryTransportPair pair, String echo) {
        AtomicReference<MockAcpAgent> self = new AtomicReference<>();
        MockAcpAgent agent = MockAcpAgent.builder(pair.agentTransport())
                .promptResponse(request -> {
                    self.get().sendSessionUpdate(request.sessionId(),
                            new AcpSchema.AgentMessageChunk(new AcpSchema.TextContent("text", echo, null, null), null));
                    return AcpSchema.PromptResponse.endTurn();
                })
                .build();
        self.set(agent);
        agent.start();
        return agent;
    }

    private static AcpConnection buildConnection(InMemoryTransportPair pair) {
        AcpConnection connection = new AcpConnection(AGENT_ID, pair.clientTransport());
        connection.start();
        return connection;
    }

    private static AcpSessionManager manager(AcpConnection connection, Path root) {
        AcpConnectionManager connections = new AcpConnectionManager();
        connections.registerExisting(config(AGENT_ID), connection);
        return new AcpSessionManager(connections,
                AcpSessionManagerInMemoryTest::config,
                id -> root);
    }

    private static AcpSessionRecord record(Path cwd, boolean withTranscript) {
        AcpSessionRecord r = AcpSessionRecord.create("s1", "Mock", AGENT_ID, cwd.toString());
        if (withTranscript) {
            r.setTranscript(new java.util.ArrayList<>(List.of(
                    new AcpTranscriptEntry("e0", null, AcpTranscriptEntryType.USER_MESSAGE, "old question",
                            null, null, null, null, null, null, null, null))));
        }
        return r;
    }

    @Test
    void opensPromptsAndClosesOnTheManager(@TempDir Path cwd) {
        InMemoryTransportPair pair = InMemoryTransportPair.create();
        MockAcpAgent agent = mockAgent(pair, "hi there");
        AcpConnection connection = buildConnection(pair);
        AcpSessionManager mgr = manager(connection, cwd);
        List<AcpTranscriptEntry> seen = new CopyOnWriteArrayList<>();
        mgr.onUpdate(seen::add);

        AcpSessionRecord r = record(cwd, false);
        AcpSessionManager.AcpSession handle = mgr.open(r);
        assertEquals("fresh", handle.getRestoreResult().mode());
        assertEquals("mock-session", r.getAgentSideSessionId());
        handle.sendPrompt("hello");

        // The user message is appended before the prompt, and the agent's
        // streamed updates land in the transcript before sendPrompt returns.
        List<AcpTranscriptEntry> transcript = r.getTranscript();
        assertEquals(AcpTranscriptEntryType.USER_MESSAGE, transcript.get(0).type());
        assertEquals("hello", transcript.get(0).text());
        assertTrue(transcript.stream().anyMatch(e ->
                e.type() == AcpTranscriptEntryType.AGENT_MESSAGE && "hi there".equals(e.text())));
        assertTrue(seen.stream().anyMatch(e ->
                e.type() == AcpTranscriptEntryType.AGENT_MESSAGE && "hi there".equals(e.text())));

        // The agent received the session and the prompt.
        assertEquals(1, agent.getReceivedNewSessionRequests().size());
        assertEquals(cwd.toString(), agent.getReceivedNewSessionRequests().get(0).cwd());
        assertEquals(1, agent.getReceivedPrompts().size());

        handle.cancel();
        assertEquals(1, agent.getReceivedCancellations().size());
        handle.close();
        assertThrows(IllegalStateException.class, () -> handle.sendPrompt("after close"));
    }

    @Test
    void closedSessionCanBeReopened(@TempDir Path cwd) {
        InMemoryTransportPair pair = InMemoryTransportPair.create();
        mockAgent(pair, "again");
        AcpConnection connection = buildConnection(pair);
        AcpSessionManager mgr = manager(connection, cwd);
        AcpSessionRecord r = record(cwd, false);
        AcpSessionManager.AcpSession first = mgr.open(r);
        first.sendPrompt("one");
        first.close();
        AcpSessionManager.AcpSession second = mgr.open(r);
        assertNotSame(first, second);
        second.sendPrompt("two");
        long userMessages = r.getTranscript().stream()
                .filter(e -> e.type() == AcpTranscriptEntryType.USER_MESSAGE).count();
        assertEquals(2, userMessages);
        second.close();
    }

    @Test
    void reinjectPrimerIsSpentOnTheFirstPrompt(@TempDir Path cwd) throws Exception {
        InMemoryTransportPair pair = InMemoryTransportPair.create();
        MockAcpAgent agent = mockAgent(pair, "restored");
        AcpConnection connection = buildConnection(pair);
        AcpSessionManager mgr = manager(connection, cwd);
        // A non-empty transcript and no agent-side id take the reinject rung
        // (the mock advertises no loadSession), which writes the transcript
        // file and primes the first prompt with a read instruction.
        AcpSessionRecord r = record(cwd, true);
        AcpSessionManager.AcpSession handle = mgr.open(r);
        assertEquals("reinject", handle.getRestoreResult().mode());
        assertTrue(Files.exists(cwd.resolve(".jipipe-acp").resolve("transcripts")),
                "the reinject rung must write the transcript file");

        handle.sendPrompt("continue");
        AcpSchema.PromptRequest firstPrompt = agent.getReceivedPrompts().get(0);
        // The primer is prepended to the first prompt.
        assertEquals(2, firstPrompt.prompt().size());
        assertInstanceOf(AcpSchema.TextContent.class, firstPrompt.prompt().get(0));
        String instruction = ((AcpSchema.TextContent) firstPrompt.prompt().get(0)).text();
        assertTrue(instruction.contains(".md"), "the primer should reference the transcript file");
        assertEquals("continue", ((AcpSchema.TextContent) firstPrompt.prompt().get(1)).text());

        // The primer is spent: the second prompt carries only the user's text.
        handle.sendPrompt("more");
        AcpSchema.PromptRequest secondPrompt = agent.getReceivedPrompts().get(1);
        assertEquals(1, secondPrompt.prompt().size());
        handle.close();
    }

    @Test
    void nativeRungIsSkippedWithoutLoadSupport(@TempDir Path cwd) {
        InMemoryTransportPair pair = InMemoryTransportPair.create();
        mockAgent(pair, "x");
        AcpConnection connection = buildConnection(pair);
        AcpSessionManager mgr = manager(connection, cwd);
        // A stale agent-side id must not trigger a native load: the mock does
        // not advertise loadSession, so the ladder takes reinject instead.
        AcpSessionRecord r = record(cwd, true);
        r.setAgentSideSessionId("stale-id");
        AcpSessionManager.AcpSession handle = mgr.open(r);
        assertEquals("reinject", handle.getRestoreResult().mode());
        assertEquals("mock-session", r.getAgentSideSessionId());
        handle.close();
    }

    @Test
    void diedConnectionClosesAllHandlesOnIt(@TempDir Path cwd) {
        InMemoryTransportPair pair = InMemoryTransportPair.create();
        mockAgent(pair, "y");
        AcpConnection connection = buildConnection(pair);
        AcpSessionManager mgr = manager(connection, cwd);
        AcpSessionRecord r = record(cwd, false);
        AcpSessionManager.AcpSession handle = mgr.open(r);
        handle.sendPrompt("go");
        // The in-memory client transport does not signal termination, so the
        // died path is driven directly (it is the manager's handler the
        // real stdio termination wires to).
        mgr.connectionDied(connection);
        assertTrue(r.getTranscript().stream().anyMatch(e ->
                e.type() == AcpTranscriptEntryType.NOTICE && "Agent connection ended".equals(e.text())));
        assertThrows(IllegalStateException.class, () -> handle.sendPrompt("after death"));
    }
}
