package org.hkijena.jipipe.api.acp;

import com.agentclientprotocol.sdk.spec.AcpSchema;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The auth chain gate: drives the REAL SDK client chain (AcpTransportFactory +
 * AcpConnection.start + AcpSessionManager.open) against the real debug agent
 * subprocess in its auth mode, and pins the contract the login flow builds on:
 * an auth-required failure of the open ladder raises the typed exception
 * carrying the agent's advertised methods, the login runs on the still-live
 * connection, a second open succeeds, and every OTHER open failure keeps its
 * own error path.
 */
class AcpDebugAgentAuthChainTest {

    /** The auth method id the debug agent advertises in its auth mode. */
    private static final String METHOD_ID = "debug-login";

    /**
     * The fresh rung: the agent answers session/new with the auth-required
     * error, and open() raises the typed exception carrying the advertised
     * method (Review Focus 1).
     */
    @Test
    void authRequiredRaisesTheTypedException(@TempDir Path tempUserDir) throws Exception {
        AcpLaunchConfig config = authLaunchConfig(tempUserDir);
        AcpConnectionManager connectionManager = new AcpConnectionManager();
        AcpSessionManager manager = new AcpSessionManager(connectionManager, id -> config, id -> tempUserDir, List::of);
        AcpSessionRecord record = AcpSessionRecord.create("probe-auth-1", "New session", config.getId(),
                tempUserDir.toString());

        AcpAuthenticationRequiredException e = assertThrows(AcpAuthenticationRequiredException.class,
                () -> manager.open(record));
        assertEquals(1, e.getMethods().size(), "the exception carries the advertised methods");
        assertEquals(METHOD_ID, e.getMethods().get(0).id(), "the method id travels");
        connectionManager.shutdownAll();
    }

    /**
     * The agent-type login leg: after client.authenticate with the advertised
     * id, a second open succeeds and the session answers a prompt (Review
     * Focus 2).
     */
    @Test
    void authenticateThenOpenSucceeds(@TempDir Path tempUserDir) throws Exception {
        AcpLaunchConfig config = authLaunchConfig(tempUserDir);
        AcpConnectionManager connectionManager = new AcpConnectionManager();
        AcpSessionManager manager = new AcpSessionManager(connectionManager, id -> config, id -> tempUserDir, List::of);
        AcpSessionRecord record = AcpSessionRecord.create("probe-auth-2", "New session", config.getId(),
                tempUserDir.toString());
        assertThrows(AcpAuthenticationRequiredException.class, () -> manager.open(record));

        // The connection stays usable after the failed open: the login runs
        // on it (what the auth dialog's agent-type leg does).
        AcpConnection connection = connectionManager.connectionFor(config);
        assertEquals(AcpConnection.State.READY, connection.getState(),
                "the agent process is still alive after the auth-required error");
        assertNotNull(connection.getClient().authenticate(new AcpSchema.AuthenticateRequest(METHOD_ID)));

        AcpSessionManager.AcpSession handle = manager.open(record);
        assertNotNull(handle);
        StringBuilder received = new StringBuilder();
        manager.onUpdate(entry -> received.append(entry.text()));
        handle.sendPrompt("hello");
        assertTrue(received.toString().contains("Hello from the debug agent"),
                "the opened session answers a prompt: " + received);
        handle.close();
        connectionManager.shutdownAll();
    }

    /**
     * A failed agent start is NOT an auth error: it keeps the connection-state
     * error shape (Review Focus 4).
     */
    @Test
    void otherOpenFailuresKeepTheirOwnPath(@TempDir Path tempUserDir) throws Exception {
        AcpLaunchConfig config = AcpDebugAgent.launchConfig(tempUserDir);
        config.setCommand("/nonexistent/jipipe-acp-missing-agent");
        AcpSessionManager manager = new AcpSessionManager(new AcpConnectionManager(), id -> config, id -> tempUserDir, List::of);
        AcpSessionRecord record = AcpSessionRecord.create("probe-auth-3", "New session", config.getId(),
                tempUserDir.toString());

        RuntimeException e = assertTimeoutPreemptively(java.time.Duration.ofSeconds(30),
                () -> assertThrows(RuntimeException.class, () -> manager.open(record)));
        assertFalse(e instanceof AcpAuthenticationRequiredException,
                "a failed agent start must not raise the auth-required exception");
        assertInstanceOf(IllegalStateException.class, e,
                "the failed start keeps its connection-state error type");
        assertTrue(e.getMessage().contains("Cannot open a session: connection for"),
                "the message keeps its shape: " + e.getMessage());
    }

    /**
     * The reconnect leg of the terminal login: restart() evicts and closes the
     * cached connection (its live sessions get the standard connection-death
     * teardown) and a fresh open runs against a new, READY connection.
     */
    @Test
    void restartReconnectsAndOpensAFreshSession(@TempDir Path tempUserDir) throws Exception {
        AcpLaunchConfig config = AcpDebugAgent.launchConfig(tempUserDir);
        AcpConnectionManager connectionManager = new AcpConnectionManager();
        AcpSessionManager manager = new AcpSessionManager(connectionManager, id -> config, id -> tempUserDir, List::of);
        AcpSessionRecord record = AcpSessionRecord.create("probe-auth-4", "New session", config.getId(),
                tempUserDir.toString());
        AcpSessionManager.AcpSession first = manager.open(record);
        assertNotNull(first);

        AcpConnection restarted = connectionManager.restart(config.getId());
        assertEquals(AcpConnection.State.READY, restarted.getState(), "the restarted connection is READY");
        assertTrue(first.isClosed(), "the old handle received the connection-death teardown");
        assertTrue(record.getTranscript().stream().anyMatch(entry ->
                        entry.type() == AcpTranscriptEntryType.NOTICE
                                && entry.text().contains("Agent connection ended")),
                "the old session's record carries the connection-death notice");

        AcpSessionManager.AcpSession second = manager.open(record);
        assertNotNull(second);
        StringBuilder received = new StringBuilder();
        manager.onUpdate(entry -> received.append(entry.text()));
        second.sendPrompt("hello again");
        assertTrue(received.toString().contains("Hello from the debug agent"),
                "the fresh connection serves a session: " + received);
        second.close();
        connectionManager.shutdownAll();
    }

    /**
     * The debug agent launch config with the auth mode switched on: one
     * agent-type method is advertised and the session calls require the login.
     */
    private static AcpLaunchConfig authLaunchConfig(Path tempUserDir) throws java.io.IOException {
        AcpLaunchConfig config = AcpDebugAgent.launchConfig(tempUserDir);
        Map<String, String> env = new LinkedHashMap<>(config.getEnv());
        env.put("JIPIPE_DEBUG_AGENT_AUTH_METHOD", METHOD_ID);
        config.setEnv(env);
        return config;
    }
}
