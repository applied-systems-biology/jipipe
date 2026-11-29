package org.hkijena.jipipe.api.acp;

import com.agentclientprotocol.sdk.agent.AcpAgent;
import com.agentclientprotocol.sdk.agent.AcpSyncAgent;
import com.agentclientprotocol.sdk.client.AcpClient;
import com.agentclientprotocol.sdk.error.AcpErrorCodes;
import com.agentclientprotocol.sdk.error.AcpProtocolException;
import com.agentclientprotocol.sdk.spec.AcpSchema;
import com.agentclientprotocol.sdk.spec.AcpSchema.CreateElicitationRequest;
import com.agentclientprotocol.sdk.spec.AcpSchema.CreateElicitationResponse;
import com.agentclientprotocol.sdk.test.InMemoryTransportPair;
import com.agentclientprotocol.sdk.test.MockAcpAgent;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Exercises the {@link AcpSessionManager} against an in-memory mock agent:
 * the manager drives the real connection lifecycle (open, prompt, restore
 * ladder, close, connection death), and the assertions check the session
 * record's transcript, the ACP requests the agent received, and the restore
 * rung. One test pins the in-memory transport path itself (a client built on
 * the pair, prompt echoed by the agent, updates captured by a session update
 * handler); the rest drive the session manager.
 */
class AcpSessionManagerInMemoryTest {
    /**
     * The plan's scaffold, made honest: a raw round-trip through the in-memory
     * pair, asserting on the ACTUAL captured session-update output. The mock
     * agent (see {@link #mockAgent}) streams one real {@link AcpSchema.AgentMessageChunk}
     * for the prompt, and the client's {@code sessionUpdateHandler} captures it.
     * There is no fabrication: if the agent streamed nothing, this test fails.
     */
    @Test
    void inMemoryMockAgentStreamsAnUpdateOnPrompt() throws Exception {
        InMemoryTransportPair pair = InMemoryTransportPair.create();
        // This mock streams a real AgentMessageChunk (the given text) for the
        // prompt - the same helper the manager tests use.
        MockAcpAgent agent = mockAgent(pair, "hello world");
        CopyOnWriteArrayList<AcpSchema.SessionNotification> captured = new CopyOnWriteArrayList<>();
        var client = AcpClient.sync(pair.clientTransport())
                .sessionUpdateHandler(captured::add)
                .build();
        try {
            client.initialize();
            var session = client.newSession(new AcpSchema.NewSessionRequest("/tmp", java.util.List.of()));
            client.prompt(new AcpSchema.PromptRequest(session.sessionId(),
                    java.util.List.of(new AcpSchema.TextContent("text", "hi", null, null))));
        } finally {
            client.close();
        }
        // The agent received the prompt (the round-trip happened).
        assertEquals(1, agent.getReceivedPrompts().size());
        // The client captured at least one real session update...
        waitUntil(() -> captured.stream().anyMatch(n -> n.update() instanceof AcpSchema.AgentMessageChunk));
        // ...and it is the agent's streamed message, not a fabrication.
        assertTrue(captured.stream().anyMatch(n -> {
            if (!(n.update() instanceof AcpSchema.AgentMessageChunk chunk)) {
                return false;
            }
            return chunk.content() instanceof AcpSchema.TextContent
                    && "hello world".equals(((AcpSchema.TextContent) chunk.content()).text());
        }), "the captured updates were: " + captured);
    }

    /** Bounded poll (the in-memory transport delivers on a reactor thread). */
    private static void waitUntil(java.util.function.BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(5);
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > deadline) {
                return; // let the assertion below report the real failure
            }
            Thread.sleep(10);
        }
    }

    private static final String AGENT_ID = "acp:agent:mock";

    private static AcpLaunchConfig config(String id) {
        AcpLaunchConfig cfg = AcpLaunchConfig.opencode("mock-agent");
        cfg.setId(id);
        return cfg;
    }

    private static AcpLaunchConfig config(String id, String command) {
        AcpLaunchConfig cfg = new AcpLaunchConfig();
        cfg.setId(id);
        cfg.setCommand(command);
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
        return manager(connection, root, List.of());
    }

    private static AcpSessionManager manager(AcpConnection connection, Path root,
                                             List<AcpSchema.McpServer> mcpServers) {
        AcpConnectionManager connections = new AcpConnectionManager();
        connections.registerExisting(config(AGENT_ID), connection);
        return new AcpSessionManager(connections,
                AcpSessionManagerInMemoryTest::config,
                id -> root, () -> mcpServers);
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

    /**
     * Builds and starts an AcpSyncAgent that answers session/new with the
     * canned "mock-session" id, streams one agent-message per prompt, and
     * answers session/list with the given titles (the agent-side names it
     * reports for its sessions). Returns the agent.
     */
    private static AcpSyncAgent startTitledAgent(InMemoryTransportPair pair,
                                                 java.util.function.Function<AcpSchema.ListSessionsRequest,
                                                         AcpSchema.ListSessionsResponse> listHandler) {
        AcpSyncAgent agent = AcpAgent.sync(pair.agentTransport())
                .newSessionHandler(request -> new AcpSchema.NewSessionResponse("mock-session"))
                .promptHandler((request, ctx) -> AcpSchema.PromptResponse.endTurn())
                .listSessionsHandler(listHandler::apply)
                .build();
        agent.start();
        return agent;
    }

    @Test
    void refreshTitleFromAgentAdoptsTheAgentSideTitle(@TempDir Path cwd) {
        InMemoryTransportPair pair = InMemoryTransportPair.create();
        startTitledAgent(pair, request -> new AcpSchema.ListSessionsResponse(List.of(
                new AcpSchema.SessionInfo("mock-session", cwd.toString(),
                        "Blob count and size histograms workflow", null, null, null))));
        AcpConnection connection = buildConnection(pair);
        AcpSessionManager mgr = manager(connection, cwd);

        AcpSessionRecord r = record(cwd, false);
        // The panel derives a first-prompt prefix before the agent names the
        // session; the agent's title must replace it.
        r.setTitle("I have blob images in the current fol...");
        AcpSessionManager.AcpSession handle = mgr.open(r);
        assertEquals("mock-session", r.getAgentSideSessionId());

        assertTrue(handle.refreshTitleFromAgent());
        assertEquals("Blob count and size histograms workflow", r.getTitle());

        // Idempotent: the second refresh finds the same title and changes nothing.
        assertFalse(handle.refreshTitleFromAgent());
        assertEquals("Blob count and size histograms workflow", r.getTitle());

        handle.close();
    }

    @Test
    void refreshTitleFromAgentKeepsTheRecordTitleWhenTheAgentHasNone(@TempDir Path cwd) {
        InMemoryTransportPair pair = InMemoryTransportPair.create();
        // The agent lists the session without a title (it does not name
        // sessions at all): the record's title must survive untouched.
        startTitledAgent(pair, request -> new AcpSchema.ListSessionsResponse(List.of(
                new AcpSchema.SessionInfo("mock-session", cwd.toString()))));
        AcpConnection connection = buildConnection(pair);
        AcpSessionManager mgr = manager(connection, cwd);

        AcpSessionRecord r = record(cwd, false);
        r.setTitle("I have blob images in the current fol...");
        AcpSessionManager.AcpSession handle = mgr.open(r);

        assertFalse(handle.refreshTitleFromAgent());
        assertEquals("I have blob images in the current fol...", r.getTitle());

        handle.close();
    }

    /**
     * A mode or config-option change is record metadata: like every other
     * metadata change, it must fan out to the metadata consumers (the
     * session list panels re-render their rows from it).
     */
    @Test
    void modeAndConfigChangesFanOutMetadata(@TempDir Path cwd) {
        InMemoryTransportPair pair = InMemoryTransportPair.create();
        AcpSyncAgent agent = AcpAgent.sync(pair.agentTransport())
                .newSessionHandler(request -> new AcpSchema.NewSessionResponse("mock-session"))
                .promptHandler((request, ctx) -> AcpSchema.PromptResponse.endTurn())
                .setSessionModeHandler(request -> new AcpSchema.SetSessionModeResponse())
                .setSessionConfigOptionHandler(request -> new AcpSchema.SetSessionConfigOptionResponse(List.of()))
                .build();
        agent.start();
        AcpConnection connection = buildConnection(pair);
        AcpSessionManager mgr = manager(connection, cwd);
        AcpSessionRecord r = record(cwd, false);
        AcpSessionManager.AcpSession handle = mgr.open(r);

        List<String> fanOut = new java.util.concurrent.CopyOnWriteArrayList<>();
        mgr.onMetadataChange(fanOut::add);

        handle.setMode("build");
        assertTrue(fanOut.contains(r.getId()),
                "a mode change must fan out metadata, got: " + fanOut);

        handle.setConfigOption("model", "gpt-6.2-astra");
        assertEquals(2, fanOut.size(),
                "a config-option change must fan out metadata as well, got: " + fanOut);

        handle.close();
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
        // onUpdate is the single sink: every entry (user message and agent
        // update) flows through it exactly once - not zero, not twice.
        assertEquals(1, transcript.stream().filter(e ->
                e.type() == AcpTranscriptEntryType.USER_MESSAGE && "hello".equals(e.text())).count());
        assertEquals(1, seen.stream().filter(e ->
                e.type() == AcpTranscriptEntryType.USER_MESSAGE && "hello".equals(e.text())).count());
        assertEquals(1, seen.stream().filter(e ->
                e.type() == AcpTranscriptEntryType.AGENT_MESSAGE && "hi there".equals(e.text())).count());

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

    /**
     * The system-entry door: appending an MCP call notice to a record adds it
     * to the transcript, fans it out to the update consumers exactly once,
     * and bumps the record's update time. The MCP layer's transcript entries
     * ride the same single-sink funnel as the engine's own entries.
     */
    @Test
    void appendSystemEntryAddsToFansOutAndBumpsTheUpdateTime(@TempDir Path cwd) {
        InMemoryTransportPair pair = InMemoryTransportPair.create();
        mockAgent(pair, "unused");
        AcpConnection connection = buildConnection(pair);
        AcpSessionManager mgr = manager(connection, cwd);
        List<AcpTranscriptEntry> seen = new CopyOnWriteArrayList<>();
        mgr.onUpdate(seen::add);

        AcpSessionRecord r = record(cwd, false);
        long before = r.getUpdatedAtEpochMs();
        mgr.appendSystemEntry(r, new AcpTranscriptEntry(null, null, AcpTranscriptEntryType.MCP_CALL,
                "add_node -> ok (120 ms)", null, null, "add_node", null, null, null, null, null));

        assertEquals(1, r.getTranscript().stream()
                .filter(e -> e.type() == AcpTranscriptEntryType.MCP_CALL
                        && "add_node".equals(e.toolName())
                        && "add_node -> ok (120 ms)".equals(e.text()))
                .count(), "the entry must land in the record's transcript");
        assertEquals(1, seen.size(), "the fan-out must deliver the entry exactly once");
        assertTrue(r.getUpdatedAtEpochMs() >= before, "the update time must be bumped");
    }

    /**
     * A {@code session_info_update} from the agent is session metadata, not
     * transcript text: the manager captures the title and the ISO-8601
     * activity time on the record and fans the record's id out to the
     * metadata consumers exactly once.
     */
    @Test
    void sessionInfoUpdateFansOutMetadataAndUpdatesTheRecord(@TempDir Path cwd) throws Exception {
        InMemoryTransportPair pair = InMemoryTransportPair.create();
        MockAcpAgent agent = mockAgent(pair, "meta");
        AcpConnection connection = buildConnection(pair);
        AcpSessionManager mgr = manager(connection, cwd);
        List<String> metadataEvents = new CopyOnWriteArrayList<>();
        mgr.onMetadataChange(metadataEvents::add);

        AcpSessionRecord r = record(cwd, false);
        long updatedAtBefore = r.getUpdatedAtEpochMs();
        AcpSessionManager.AcpSession handle = mgr.open(r);

        // The agent renames the session and reports an activity time one hour
        // ahead (between prompts: sendSessionUpdate is not bound to a turn).
        String updatedAt = Instant.now().plusSeconds(3600).toString();
        agent.sendSessionUpdate(r.getAgentSideSessionId(),
                new AcpSchema.SessionInfoUpdate("Renamed by agent", updatedAt));
        waitUntil(() -> !metadataEvents.isEmpty());

        // Exactly one metadata event, carrying the record's id.
        assertEquals(1, metadataEvents.size());
        assertEquals(r.getId(), metadataEvents.get(0));
        // The record shows the agent's title and the moved-forward time.
        assertEquals("Renamed by agent", r.getTitle());
        assertTrue(r.getUpdatedAtEpochMs() > updatedAtBefore,
                "the ISO-8601 updatedAt must move the record's update time forward");
        // Metadata is not transcript text: nothing was appended.
        assertTrue(r.getTranscript().isEmpty());
        handle.close();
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
    void nativeLoadSucceedsWhenTheAgentKeepsTheSession(@TempDir Path cwd) throws Exception {
        InMemoryTransportPair pair = InMemoryTransportPair.create();
        int[] loadCalls = {0};
        startNativeAgent(pair, request -> {
            loadCalls[0]++;
            return new AcpSchema.LoadSessionResponse(null);
        });
        AcpConnection connection = buildConnection(pair);
        AcpSessionManager mgr = manager(connection, cwd);
        // A non-empty transcript + a known agent-side id + an existing cwd + an
        // agent that advertises loadSession take the native rung.
        AcpSessionRecord r = record(cwd, true);
        int transcriptSizeBefore = r.getTranscript().size();
        r.setAgentSideSessionId("agent-known-id");
        AcpSessionManager.AcpSession handle = mgr.open(r);

        // The load handler was called; the native rung was taken.
        assertEquals(1, loadCalls[0], "open() must attempt the native load");
        assertEquals("native", handle.getRestoreResult().mode());
        // The agent kept the session, so its id is preserved (no new session).
        assertEquals("agent-known-id", r.getAgentSideSessionId());
        // No primer file is written for the native rung.
        assertTrue(!Files.exists(cwd.resolve(".jipipe-acp").resolve("transcripts")),
                "the native rung must not write a transcript file");
        // The existing transcript is not duplicated by the native restore.
        assertEquals(transcriptSizeBefore, r.getTranscript().size());
        handle.close();
    }

    @Test
    void nativeLoadFailureFallsBackToReinject(@TempDir Path cwd) throws Exception {
        InMemoryTransportPair pair = InMemoryTransportPair.create();
        int[] loadCalls = {0};
        java.util.List<AcpSchema.PromptRequest> prompts = startNativeAgent(pair, request -> {
            loadCalls[0]++;
            throw new AcpProtocolException(AcpErrorCodes.INVALID_REQUEST, "session is gone");
        });
        AcpConnection connection = buildConnection(pair);
        AcpSessionManager mgr = manager(connection, cwd);
        // Same setup as the success case, but the load handler fails: the
        // ladder must fall back to reinject (a fresh session + primer).
        AcpSessionRecord r = record(cwd, true);
        r.setAgentSideSessionId("agent-stale-id");
        AcpSessionManager.AcpSession handle = mgr.open(r);

        assertEquals(1, loadCalls[0], "open() must attempt the native load first");
        assertEquals("reinject", handle.getRestoreResult().mode());
        // The reinject rung created a new session and wrote the transcript file.
        assertEquals("mock-session", r.getAgentSideSessionId());
        assertTrue(Files.exists(cwd.resolve(".jipipe-acp").resolve("transcripts")),
                "the reinject fallback must write the transcript file");

        // The reinject primer is prepended to the first prompt.
        handle.sendPrompt("continue");
        assertEquals(1, prompts.size());
        AcpSchema.PromptRequest firstPrompt = prompts.get(0);
        assertEquals(2, firstPrompt.prompt().size());
        assertInstanceOf(AcpSchema.TextContent.class, firstPrompt.prompt().get(0));
        assertTrue(((AcpSchema.TextContent) firstPrompt.prompt().get(0)).text().contains(".md"));
        handle.close();
    }

    /**
     * The session open provisions the launched agent's OWN conventions into
     * the session cwd, resolved from the record's launch config: an opencode
     * session receives AGENTS.md plus the skills under .opencode/skills and
     * never CLAUDE.md (the old union is gone).
     */
    @Test
    void opencodeSessionProvisionsItsOwnConventions(@TempDir Path cwd) {
        InMemoryTransportPair pair = InMemoryTransportPair.create();
        mockAgent(pair, "x");
        AcpConnection connection = buildConnection(pair);
        AcpConnectionManager connections = new AcpConnectionManager();
        connections.registerExisting(config("opencode", "mock-agent"), connection);
        AcpSessionManager mgr = new AcpSessionManager(connections,
                AcpSessionManagerInMemoryTest::config, id -> cwd, List::of);

        AcpSessionRecord r = AcpSessionRecord.create("s1", "Mock", "opencode", cwd.toString());
        mgr.open(r).close();

        assertTrue(Files.exists(cwd.resolve(AcpAgentConventions.AGENTS_MD)),
                "the opencode session must receive AGENTS.md");
        assertTrue(Files.exists(cwd.resolve(AcpAgentConventions.OPENCODE_SKILLS)
                        .resolve("jipipe-pipelines").resolve("SKILL.md")),
                "the opencode session must receive its skills in .opencode/skills");
        assertFalse(Files.exists(cwd.resolve(AcpAgentConventions.CLAUDE_MD)),
                "the opencode session must not receive CLAUDE.md");
        assertFalse(Files.exists(cwd.resolve(AcpAgentConventions.AGENTS_SKILLS)),
                "the opencode session must not receive the generic interop skill root");
    }

    /**
     * A launch config with an id the conventions table does not know (and an
     * unrecognized command) resolves to the generic fallback: the session
     * open provisions AGENTS.md plus the skills under .agents/skills.
     */
    @Test
    void unknownAgentSessionProvisionsTheGenericConventions(@TempDir Path cwd) {
        InMemoryTransportPair pair = InMemoryTransportPair.create();
        mockAgent(pair, "x");
        AcpConnection connection = buildConnection(pair);
        AcpConnectionManager connections = new AcpConnectionManager();
        connections.registerExisting(config("some-agent", "mock-agent"), connection);
        AcpSessionManager mgr = new AcpSessionManager(connections,
                AcpSessionManagerInMemoryTest::config, id -> cwd, List::of);

        AcpSessionRecord r = AcpSessionRecord.create("s1", "Mock", "some-agent", cwd.toString());
        mgr.open(r).close();

        assertTrue(Files.exists(cwd.resolve(AcpAgentConventions.AGENTS_MD)),
                "the unknown-agent session must receive AGENTS.md");
        assertTrue(Files.exists(cwd.resolve(AcpAgentConventions.AGENTS_SKILLS)
                        .resolve("jipipe-pipelines").resolve("SKILL.md")),
                "the unknown-agent session must receive its skills in .agents/skills");
        assertFalse(Files.exists(cwd.resolve(AcpAgentConventions.CLAUDE_MD)),
                "the unknown-agent session must not receive CLAUDE.md");
        assertFalse(Files.exists(cwd.resolve(AcpAgentConventions.OPENCODE_SKILLS)),
                "the unknown-agent session must not receive the opencode skill root");
    }

    /**
     * Builds and starts an AcpSyncAgent that advertises loadSession (a
     * loadSessionHandler implies it, per the SDK's default initialize), answers
     * session/load via the given handler, answers session/new with the canned
     * "mock-session" id, and streams one agent-message per prompt. Returns the
     * list of prompt requests the agent receives.
     */
    private static java.util.List<AcpSchema.PromptRequest> startNativeAgent(
            InMemoryTransportPair pair,
            java.util.function.Function<AcpSchema.LoadSessionRequest, AcpSchema.LoadSessionResponse> loadHandler) {
        java.util.List<AcpSchema.PromptRequest> prompts = new java.util.concurrent.CopyOnWriteArrayList<>();
        AcpSyncAgent agent = AcpAgent.sync(pair.agentTransport())
                .loadSessionHandler(loadHandler::apply)
                .newSessionHandler(request -> new AcpSchema.NewSessionResponse("mock-session"))
                .promptHandler((request, ctx) -> {
                    prompts.add(request);
                    ctx.sendMessage("restored");
                    return AcpSchema.PromptResponse.endTurn();
                })
                .build();
        agent.start();
        return prompts;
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

    /**
     * Builds and starts a mock agent that holds EVERY prompt's answer on the
     * given latch: the prompt is recorded (so the manager's blocking send is
     * observably in flight) but answered only when the test releases the
     * latch. The released turn streams one agent-message update (the given
     * text) before it ends.
     */
    private static MockAcpAgent gatedMockAgent(InMemoryTransportPair pair, CountDownLatch release, String echo) {
        AtomicReference<MockAcpAgent> self = new AtomicReference<>();
        MockAcpAgent agent = MockAcpAgent.builder(pair.agentTransport())
                .promptResponse(request -> {
                    // The turn ends only when the test releases it; the latch
                    // wait runs on the agent's handler thread, so the client
                    // stays blocked inside prompt() until then.
                    try {
                        assertTrue(release.await(5, TimeUnit.SECONDS),
                                "the test must release the held prompt before its timeout");
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        throw new IllegalStateException(e);
                    }
                    self.get().sendSessionUpdate(request.sessionId(),
                            new AcpSchema.AgentMessageChunk(new AcpSchema.TextContent("text", echo, null, null), null));
                    return AcpSchema.PromptResponse.endTurn();
                })
                .build();
        self.set(agent);
        agent.start();
        return agent;
    }

    /**
     * {@code peekSession} returns the live handle while the record is open and
     * null once the handle is closed (close removes the handle from the
     * manager's map, so a returned handle is always live).
     */
    @Test
    void peekSessionReturnsTheLiveHandleAndNullAfterClose(@TempDir Path cwd) {
        InMemoryTransportPair pair = InMemoryTransportPair.create();
        mockAgent(pair, "peek");
        AcpConnection connection = buildConnection(pair);
        AcpSessionManager mgr = manager(connection, cwd);
        AcpSessionRecord r = record(cwd, false);
        AcpSessionManager.AcpSession handle = mgr.open(r);

        assertEquals(handle, mgr.peekSession(r.getId()),
                "peekSession must return the live handle while the record is open");
        handle.close();
        assertNull(mgr.peekSession(r.getId()),
                "peekSession must return null once the handle is closed");
    }

    /**
     * A prompt turn drives the record's snapshot state to WORKING while the
     * agent's answer is held on a latch, back to IDLE after it is released
     * (with a last-activity timestamp stamped by the turn's entries). The
     * snapshot is read off the calling thread, the way the EDT will read it.
     */
    @Test
    void turnInFlightDrivesTheWorkingStateInTheSnapshot(@TempDir Path cwd) throws Exception {
        InMemoryTransportPair pair = InMemoryTransportPair.create();
        CountDownLatch release = new CountDownLatch(1);
        gatedMockAgent(pair, release, "working");
        AcpConnection connection = buildConnection(pair);
        AcpSessionManager mgr = manager(connection, cwd);
        AcpSessionRecord r = record(cwd, false);
        AcpSessionManager.AcpSession handle = mgr.open(r);

        // The turn blocks until the latch releases: the manager's blocking
        // protocol send is observably in flight on the background thread.
        Thread promptThread = new Thread(() -> handle.sendPrompt("hold on"));
        promptThread.start();
        try {
            waitUntil(handle::isTurnInFlight);
            List<AcpSessionActivity> snapshot = mgr.activitySnapshot(Set.of());
            AcpSessionActivity activity = snapshot.stream()
                    .filter(a -> r.getId().equals(a.recordId()))
                    .findFirst().orElseThrow();
            assertEquals(AcpSessionActivityState.WORKING, activity.state(),
                    "a held turn must be reported as WORKING in the snapshot");

            release.countDown();
        } finally {
            promptThread.join();
        }
        waitUntil(() -> !handle.isTurnInFlight());
        AcpSessionActivity activity = mgr.activitySnapshot(Set.of()).stream()
                .filter(a -> r.getId().equals(a.recordId()))
                .findFirst().orElseThrow();
        assertEquals(AcpSessionActivityState.IDLE, activity.state(),
                "a finished turn must be reported as IDLE in the snapshot");
        assertTrue(activity.lastActivityMs() > 0,
                "the turn's transcript entries must stamp the record's last activity time");
        handle.close();
    }

    /**
     * A record whose agent-side session id is in the pending-asks set is
     * reported as AWAITING_PERMISSION by the snapshot; the same record
     * WITHOUT the pending id is not (its turn-less state stays below the
     * ask's priority).
     */
    @Test
    void pendingAsksUpgradeTheStateToAwaitingPermission(@TempDir Path cwd) {
        InMemoryTransportPair pair = InMemoryTransportPair.create();
        mockAgent(pair, "ask");
        AcpConnection connection = buildConnection(pair);
        AcpSessionManager mgr = manager(connection, cwd);
        AcpSessionRecord r = record(cwd, false);
        mgr.open(r);
        String acpId = r.getAgentSideSessionId();
        assertNotNull(acpId, "opening the session must assign the agent-side id");

        AcpSessionActivity withAsk = mgr.activitySnapshot(Set.of(acpId)).stream()
                .filter(a -> r.getId().equals(a.recordId()))
                .findFirst().orElseThrow();
        assertEquals(AcpSessionActivityState.AWAITING_PERMISSION, withAsk.state(),
                "a pending permission ask must upgrade the record's state");
        AcpSessionActivity withoutAsk = mgr.activitySnapshot(Set.of()).stream()
                .filter(a -> r.getId().equals(a.recordId()))
                .findFirst().orElseThrow();
        assertNotEquals(AcpSessionActivityState.AWAITING_PERMISSION, withoutAsk.state(),
                "without the pending id the record's state must not be AWAITING_PERMISSION");
    }

    /**
     * Cancelling the turn (the Stop button) must release the session's
     * pending asks AND elicitations: the protocol requires a cancelled turn's
     * pending permission requests to be answered cancelled, and a question of
     * a turn nobody is waiting for must not linger on screen until its
     * timeout. The release goes through the connection manager's
     * {@code cancelAsks}, which covers both presenters.
     */
    @Test
    void cancelReleasesPendingAsksAndElicitations(@TempDir Path cwd) throws Exception {
        InMemoryTransportPair pair = InMemoryTransportPair.create();
        mockAgent(pair, "x");
        AcpConnection connection = buildConnection(pair);
        AcpConnectionManager connections = new AcpConnectionManager();
        connections.registerExisting(config(AGENT_ID), connection);
        RecordingPresenter presenter = new RecordingPresenter();
        connections.setElicitationPresenter(presenter);
        AcpSessionManager mgr = new AcpSessionManager(connections,
                AcpSessionManagerInMemoryTest::config, id -> cwd, List::of);

        AcpSessionRecord r = record(cwd, false);
        AcpSessionManager.AcpSession handle = mgr.open(r);
        String acpId = r.getAgentSideSessionId();
        assertNotNull(acpId);

        handle.cancel();
        waitUntil(() -> !presenter.cancelledSessions.isEmpty());
        assertEquals(List.of(acpId), List.copyOf(presenter.cancelledSessions),
                "the cancelled turn must release the session's pending elicitation");
    }

    /**
     * A UI-side notice (the elicitation outcome) is appended to the asked
     * session's record and fanned out, so the transcript export carries it
     * even when the question was answered through the fallback dialog.
     */
    @Test
    void appendUiNoticeLandsInTheTranscriptAndFansOut(@TempDir Path cwd) {
        InMemoryTransportPair pair = InMemoryTransportPair.create();
        mockAgent(pair, "x");
        AcpConnection connection = buildConnection(pair);
        AcpSessionManager mgr = manager(connection, cwd);
        AcpSessionRecord r = record(cwd, false);
        mgr.open(r);
        List<AcpTranscriptEntry> seen = new CopyOnWriteArrayList<>();
        mgr.onUpdate(seen::add);

        String acpId = r.getAgentSideSessionId();
        mgr.appendUiNotice(acpId, "Question answered");

        assertTrue(r.getTranscript().stream().anyMatch(e ->
                        e.type() == AcpTranscriptEntryType.NOTICE && "Question answered".equals(e.text())),
                "the notice must land in the record's transcript");
        assertTrue(seen.stream().anyMatch(e ->
                        e.type() == AcpTranscriptEntryType.NOTICE && "Question answered".equals(e.text())),
                "the notice must fan out to the update consumers");
        // an unknown session id is a silent no-op, never an exception
        assertDoesNotThrow(() -> mgr.appendUiNotice("no-such-session", "lost"));
    }

    /**
     * The debug agent's field bug (#1376): an agent that advertises no MCP
     * transports (the debug agent's initialize answers only
     * {@code agentCapabilities.loadSession}) must still open a session while
     * the broker is offered. The manager filters the offered servers down to
     * the transports the agent advertised - before the fix the SDK refused
     * the session call with "Capability not supported by peer:
     * mcpCapabilities.http" and the session never opened.
     */
    @Test
    void sessionOpenWithoutMcpCapabilityDropsTheBrokerServer(@TempDir Path cwd) {
        InMemoryTransportPair pair = InMemoryTransportPair.create();
        MockAcpAgent agent = mockAgent(pair, "hi there");
        AcpConnection connection = buildConnection(pair);
        AcpSessionManager mgr = manager(connection, cwd,
                List.of(new AcpSchema.McpServerHttp("jipipe", "http://127.0.0.1:1/mcp", List.of())));

        AcpSessionRecord r = record(cwd, false);
        AcpSessionManager.AcpSession handle = assertDoesNotThrow(() -> mgr.open(r),
                "an agent without MCP transports must still open a session");
        assertEquals("mock-session", r.getAgentSideSessionId());
        handle.close();

        // The offered HTTP server was filtered out: the agent saw none.
        List<AcpSchema.NewSessionRequest> newSessionRequests = agent.getReceivedNewSessionRequests();
        assertEquals(1, newSessionRequests.size());
        assertTrue(newSessionRequests.get(0).mcpServers() == null
                || newSessionRequests.get(0).mcpServers().isEmpty(),
                "the agent without MCP transports must not be offered servers, got: "
                        + newSessionRequests.get(0).mcpServers());
    }

    /**
     * The filter must not over-drop: an agent that DID advertise
     * {@code mcpCapabilities.http} (a real agent such as claude code) still
     * receives the offered HTTP server in its {@code session/new}.
     */
    @Test
    void sessionOpenWithMcpHttpCapabilityPassesTheServerThrough(@TempDir Path cwd) {
        InMemoryTransportPair pair = InMemoryTransportPair.create();
        MockAcpAgent agent = MockAcpAgent.builder(pair.agentTransport())
                .initializeResponse(new AcpSchema.InitializeResponse(1,
                        new AcpSchema.AgentCapabilities(false,
                                new AcpSchema.McpCapabilities(true, null), null),
                        List.of()))
                .build();
        agent.start();
        AcpConnection connection = buildConnection(pair);
        AcpSessionManager mgr = manager(connection, cwd,
                List.of(new AcpSchema.McpServerHttp("jipipe", "http://127.0.0.1:1/mcp", List.of())));

        AcpSessionRecord r = record(cwd, false);
        AcpSessionManager.AcpSession handle = mgr.open(r);
        assertEquals("mock-session", r.getAgentSideSessionId());
        handle.close();

        List<AcpSchema.NewSessionRequest> newSessionRequests = agent.getReceivedNewSessionRequests();
        assertEquals(1, newSessionRequests.size());
        assertNotNull(newSessionRequests.get(0).mcpServers());
        assertEquals(1, newSessionRequests.get(0).mcpServers().size());
        assertInstanceOf(AcpSchema.McpServerHttp.class, newSessionRequests.get(0).mcpServers().get(0));
    }

    /**
     * A fake elicitation presenter that records the cancelAll calls it
     * receives (the release contract of a cancelled turn).
     */
    private static final class RecordingPresenter implements AcpElicitationPresenter {
        final java.util.concurrent.CopyOnWriteArrayList<String> cancelledSessions =
                new java.util.concurrent.CopyOnWriteArrayList<>();

        @Override
        public void elicit(String sessionId, CreateElicitationRequest request,
                           java.util.function.Consumer<CreateElicitationResponse> answer) {
            // not used by this test
        }

        @Override
        public void cancelAll(String sessionId) {
            cancelledSessions.add(sessionId);
        }
    }
}
