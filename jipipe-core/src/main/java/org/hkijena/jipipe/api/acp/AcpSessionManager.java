package org.hkijena.jipipe.api.acp;

import com.agentclientprotocol.sdk.client.AcpSyncClient;
import com.agentclientprotocol.sdk.spec.AcpSchema;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * The session manager of the ACP client: it opens {@link AcpSession sessions}
 * on top of the shared {@link AcpConnection connection}s owned by the
 * {@link AcpConnectionManager}, runs the restore ladder, streams the agent's
 * {@code session/update} notifications into each session's
 * {@link AcpSessionRecord transcript}, and drives prompts.
 * <p>
 * <b>Constructor deviation (brief internal inconsistency):</b> the brief's
 * {@code AcpSessionManager(AcpConnectionManager, Function<AcpLaunchConfig,
 * Path>)} cannot resolve a record's <i>string</i> {@code launchConfigId} to a
 * config or connection. This implementation instead takes two functions keyed
 * by the launch config id (the record's key):
 * <ul>
 * <li>{@code Function<String, AcpLaunchConfig> configResolver} maps a launch
 * config id to its {@link AcpLaunchConfig} (the session manager then asks the
 * {@link AcpConnectionManager} for the matching shared connection);</li>
 * <li>{@code Function<String, Path> sessionRootProvider} maps a launch config
 * id to the directory the session's transcript is written under (task 6's
 * {@link AcpTranscriptRestore#writeTranscript} root).</li>
 * </ul>
 * <p>
 * <b>Restore ladder</b> ({@link #open}): an empty transcript starts a fresh
 * session (no primer, no native attempt). Otherwise a native load is attempted
 * <i>only when</i> the record carries an agent-side session id, the working
 * directory still exists, and the agent advertises {@code loadSession}; the
 * attempt itself is the "agent still knows the session" test, and any failure
 * falls back to reinjection. Reinject writes the transcript to a file and
 * primes the first prompt of a fresh session (task 6's primer), choosing the
 * inline-resource or file-instruction shape from the agent's embedded-context
 * capability. The rung taken is recorded as an {@link AcpRestoreResult} and
 * exposed on the returned handle for the UI badge.
 * <p>
 * <b>Threading:</b> {@link AcpSession#sendPrompt} and {@link #open} are
 * blocking (a prompt blocks until the agent's turn ends). They must be called
 * from a background thread, never the event dispatch thread. Transcript appends
 * are synchronized on the record so concurrent updates and prompt callers see
 * an atomic transcript.
 * <p>
 * Reopening a record that already has an open handle replaces it: the previous
 * handle's update consumer is detached, so it stops firing on the record (the
 * handle itself is not marked closed; close it explicitly if it should be).
 */
public class AcpSessionManager {
    private static final Logger logger = LoggerFactory.getLogger(AcpSessionManager.class);

    /** Shared translator: the agent's session updates to transcript entries. */
    private final AcpSessionUpdateTranslator translator = new AcpSessionUpdateTranslator();

    private final AcpConnectionManager connections;
    private final Function<String, AcpLaunchConfig> configResolver;
    private final Function<String, Path> sessionRootProvider;

    /** Open handles, by the record's id. */
    private final ConcurrentHashMap<String, AcpSession> sessions = new ConcurrentHashMap<>();

    /** Panel-level consumers of transcript entries from any open session. */
    private final CopyOnWriteArrayList<Consumer<AcpTranscriptEntry>> updateConsumers = new CopyOnWriteArrayList<>();

    /**
     * @param connections         the connection owner (one shared connection per launch config)
     * @param configResolver      maps a launch config id to its {@link AcpLaunchConfig}
     * @param sessionRootProvider maps a launch config id to the transcript root directory
     */
    public AcpSessionManager(AcpConnectionManager connections,
                             Function<String, AcpLaunchConfig> configResolver,
                             Function<String, Path> sessionRootProvider) {
        this.connections = connections;
        this.configResolver = configResolver;
        this.sessionRootProvider = sessionRootProvider;
        // When a shared connection dies on its own, every open session bound to
        // it is closed and told, so a dropped agent cannot leave stale handles.
        connections.onConnectionDied(this::connectionDied);
    }

    /**
     * Registers a panel-level consumer that receives every transcript entry
     * appended by any open session. The consumer runs on the SDK's update
     * delivery thread: it must not block and must not call back into
     * {@link #open} or {@link AcpSession#sendPrompt} from it.
     *
     * @param consumer the entry consumer
     */
    public void onUpdate(Consumer<AcpTranscriptEntry> consumer) {
        if (consumer != null) {
            updateConsumers.addIfAbsent(consumer);
        }
    }

    /**
     * Opens (or restores) a session for the record and returns a live handle.
     * Runs the restore ladder (fresh / native load with reinject fallback /
     * reinject), registers the session's file-system sandbox, and wires the
     * agent's session updates into the record's transcript.
     * <p>
     * Blocking and off-EDT: it starts or reuses a connection and performs the
     * ACP {@code session/new} (or {@code session/load}) exchange.
     *
     * @param record the session to open
     * @return the live session handle
     * @throws IllegalStateException if the shared connection for the record's
     *                               launch config is not READY (e.g. the agent
     *                               failed to start)
     * @throws RuntimeException if the ACP session exchange fails
     */
    public AcpSession open(AcpSessionRecord record) {
        AcpLaunchConfig config = configResolver.apply(record.getLaunchConfigId());
        if (config == null) {
            throw new IllegalArgumentException("No launch config for id " + record.getLaunchConfigId());
        }
        AcpConnection connection = connections.connectionFor(config);
        if (connection.getState() != AcpConnection.State.READY) {
            String detail = connection.getLastError() != null ? ": " + connection.getLastError() : "";
            throw new IllegalStateException("Cannot open a session: connection for "
                    + record.getLaunchConfigId() + " is " + connection.getState() + detail);
        }
        AcpSyncClient client = connection.getClient();

        Outcome outcome;
        if (record.getTranscript() == null || record.getTranscript().isEmpty()) {
            outcome = fresh(client, record);
        } else if (canAttemptNative(record, connection)) {
            try {
                String agentId = record.getAgentSideSessionId();
                client.loadSession(new AcpSchema.LoadSessionRequest(agentId, record.getCwd(), List.of()));
                outcome = new Outcome(agentId, null, AcpRestoreResult.nativeResult());
            } catch (RuntimeException e) {
                logger.warn("Native restore of session {} failed; falling back to reinject: {}",
                        record.getId(), e.toString(), e);
                outcome = reinject(client, connection, record);
            }
        } else {
            outcome = reinject(client, connection, record);
        }

        String sessionId = outcome.sessionId();
        record.setAgentSideSessionId(sessionId);

        // The session's file access is bounded by a sandbox rooted at its cwd
        // plus the record's additional directories (task 3's payoff).
        connection.registerSessionSandbox(sessionId, new AcpFileSystemSandbox(
                Path.of(record.getCwd()), pathsOf(record.getAdditionalDirectories())));

        // Stream this session's updates into the record's transcript. The
        // consumer is self-disarming: each one belongs to exactly this handle,
        // so it checks the handle's own closed flag (no map lookup, which
        // would break if two records ever shared an id). The removal API
        // (removeSessionUpdateConsumer) also runs on close; both guards are
        // kept because the SDK delivers on its own thread.
        AcpSession handle = new AcpSession(record, connection, sessionId, outcome.primer(), outcome.result());
        Consumer<AcpSchema.SessionNotification> consumer = notification -> {
            if (handle.isClosed()) {
                return;
            }
            onSessionUpdate(record, sessionId, notification);
        };
        // Reopening a record whose previous handle is still open replaces it:
        // drop the old consumer first, or it would keep firing on the same
        // record forever (the connection's multicast has no other removal
        // trigger for it).
        AcpSession replaced = sessions.put(record.getId(), handle);
        if (replaced != null && replaced.consumer != null) {
            connection.removeSessionUpdateConsumer(replaced.consumer);
            replaced.consumer = null;
        }
        // The handle is published before its consumer registers, so an update
        // arriving as the consumer wires up always finds a live handle.
        connection.onSessionUpdate(consumer);
        handle.setConsumer(consumer);
        return handle;
    }

    /**
     * Closes every open session (sending {@code session/close} where the agent
     * serves it) and forgets them. It does not close the shared connections:
     * those are owned by the {@link AcpConnectionManager}.
     */
    public void closeAll() {
        for (AcpSession handle : new ArrayList<>(sessions.values())) {
            try {
                handle.close();
            } catch (Throwable e) {
                logger.warn("Closing session {} failed: {}", handle.record.getId(), e.toString(), e);
            }
        }
        sessions.clear();
    }

    /**
     * Closes every open session bound to a connection that just died: each
     * handle is self-disarmed without a {@code session/close} (the agent is
     * gone), a {@code NOTICE} entry is appended to its record, and the
     * panel-level consumers are notified. Package-private so the in-memory
     * tests can drive it directly (the in-memory client transport does not
     * signal termination the way a real stdio one does).
     *
     * @param connection the connection that died
     */
    void connectionDied(AcpConnection connection) {
        for (AcpSession handle : new ArrayList<>(sessions.values())) {
            if (handle.connection == connection) {
                handle.closeByDeath();
            }
        }
    }

    private static boolean canAttemptNative(AcpSessionRecord record, AcpConnection connection) {
        return record.getAgentSideSessionId() != null
                && record.getCwd() != null
                && Files.exists(Path.of(record.getCwd()))
                && connection.supportsLoadSession();
    }

    private static Outcome fresh(AcpSyncClient client, AcpSessionRecord record) {
        String sessionId = client.newSession(new AcpSchema.NewSessionRequest(record.getCwd(), List.of())).sessionId();
        return new Outcome(sessionId, null, AcpRestoreResult.freshResult());
    }

    private Outcome reinject(AcpSyncClient client, AcpConnection connection, AcpSessionRecord record) {
        Path root = sessionRootProvider.apply(record.getLaunchConfigId());
        Path transcriptFile;
        try {
            transcriptFile = AcpTranscriptRestore.writeTranscript(record, root);
        } catch (UncheckedIOException e) {
            logger.warn("Cannot write the transcript for session {}; priming without a file", record.getId(), e);
            transcriptFile = null;
        }
        // The file-instruction primer is the fallback; an inline resource is
        // preferred when the agent supports embedded context. A null file with
        // no embedded context is a programmer error the primer rejects, so
        // degrade to the inline shape (the transcript is small in that case)
        // rather than failing the whole open.
        boolean embedded = connection.supportsEmbeddedContext() || transcriptFile == null;
        AcpPromptPrimer primer = AcpTranscriptRestore.primer(record, embedded, transcriptFile);
        String sessionId = client.newSession(new AcpSchema.NewSessionRequest(record.getCwd(), List.of())).sessionId();
        return new Outcome(sessionId, primer, AcpRestoreResult.reinjectResult());
    }

    /**
     * The per-session update handler: keeps only this session's notifications,
     * translates them to a transcript entry, appends it (atomically) to the
     * record, bumps the record's update time, and fans the entry out to the
     * panel-level consumers.
     */
    private void onSessionUpdate(AcpSessionRecord record, String sessionId, AcpSchema.SessionNotification notification) {
        if (notification == null || !Objects.equals(notification.sessionId(), sessionId)) {
            return;
        }
        Optional<AcpTranscriptEntry> maybe = translator.translate(notification);
        if (maybe.isEmpty()) {
            return;
        }
        appendToRecord(record, maybe.get());
        fanOut(maybe.get());
    }

    private static void appendToRecord(AcpSessionRecord record, AcpTranscriptEntry entry) {
        synchronized (record) {
            record.getTranscript().add(entry);
            record.setUpdatedAtEpochMs(System.currentTimeMillis());
        }
    }

    private void fanOut(AcpTranscriptEntry entry) {
        for (Consumer<AcpTranscriptEntry> consumer : updateConsumers) {
            try {
                consumer.accept(entry);
            } catch (Throwable e) {
                logger.warn("Session update consumer failed: {}", e.toString(), e);
            }
        }
    }

    private static List<Path> pathsOf(List<String> dirs) {
        if (dirs == null) {
            return List.of();
        }
        List<Path> paths = new ArrayList<>(dirs.size());
        for (String dir : dirs) {
            paths.add(Path.of(dir));
        }
        return paths;
    }

    /** The restore-ladder outcome for one open. */
    private record Outcome(String sessionId, AcpPromptPrimer primer, AcpRestoreResult result) {
    }

    /**
     * A live handle to one ACP session: send prompts, cancel the running turn,
     * and close the session. Obtained from {@link AcpSessionManager#open}.
     * <p>
     * {@link #sendPrompt} is blocking and must be called off the event
     * dispatch thread.
     */
    public final class AcpSession {
        private final AcpSessionRecord record;
        private final AcpConnection connection;
        private final String sessionId;
        private final AcpRestoreResult restoreResult;

        /** The update consumer this handle owns, set after construction. */
        private volatile Consumer<AcpSchema.SessionNotification> consumer;

        /** The restore primer, spent exactly once by the first sendPrompt. */
        private final AtomicReference<AcpPromptPrimer> pendingPrimer;

        /** Once true, the update handler and all session calls are no-ops. */
        private final AtomicBoolean closed = new AtomicBoolean(false);

        AcpSession(AcpSessionRecord record, AcpConnection connection, String sessionId,
                   AcpPromptPrimer primer, AcpRestoreResult restoreResult) {
            this.record = record;
            this.connection = connection;
            this.sessionId = sessionId;
            this.restoreResult = restoreResult;
            this.pendingPrimer = new AtomicReference<>(primer);
        }

        /** Sets the update consumer this handle owns, for removal on close. */
        private void setConsumer(Consumer<AcpSchema.SessionNotification> consumer) {
            this.consumer = consumer;
        }

        /**
         * The restore rung taken for this session, for the UI badge.
         */
        public AcpRestoreResult getRestoreResult() {
            return restoreResult;
        }

        /**
         * The ACP session id the agent assigned.
         */
        public String getSessionId() {
            return sessionId;
        }

        /**
         * The session record this handle drives.
         */
        public AcpSessionRecord getRecord() {
            return record;
        }

        /**
         * Sends one prompt turn to the session and blocks until the agent's
         * turn ends. The user's text is appended to the transcript before the
         * call (so a crash still shows what was asked); the agent's streamed
         * updates are appended as they arrive through the session update
         * pipeline; a failed prompt appends a {@code NOTICE} with the error and
         * rethrows. The restore primer (if any) is prepended to the first
         * prompt only.
         *
         * @param text the user's message
         * @throws IllegalStateException if the session is closed
         * @throws RuntimeException if the prompt fails
         */
        public void sendPrompt(String text) {
            if (closed.get()) {
                throw new IllegalStateException("Session " + record.getId() + " is closed");
            }
            List<AcpSchema.ContentBlock> blocks = new ArrayList<>();
            // Spend the primer exactly once, atomically: the first prompt
            // carries it, later prompts do not.
            AcpPromptPrimer primer = pendingPrimer.getAndSet(null);
            if (primer != null) {
                primer.apply(blocks);
            }
            blocks.add(new AcpSchema.TextContent("text", text, null, null));

            appendToRecord(record, entry(null, AcpTranscriptEntryType.USER_MESSAGE, text));
            try {
                connection.getClient().prompt(new AcpSchema.PromptRequest(sessionId, blocks));
            } catch (RuntimeException e) {
                AcpTranscriptEntry notice = entry(null, AcpTranscriptEntryType.NOTICE,
                        "Prompt failed: " + e.getMessage());
                appendToRecord(record, notice);
                throw e;
            }
        }

        /**
         * Asks the agent to stop the running prompt turn ({@code session/cancel}).
         * A no-op if the session is closed or no turn is running.
         */
        public void cancel() {
            if (closed.get()) {
                return;
            }
            try {
                connection.getClient().cancel(new AcpSchema.CancelNotification(sessionId));
            } catch (RuntimeException e) {
                logger.warn("Cancelling session {} failed: {}", record.getId(), e.toString(), e);
            }
        }

        /**
         * Closes the session: self-disarms the update handler, removes the
         * session's sandbox and handle, and sends {@code session/close} only
         * when the agent advertises it. It does not close the shared
         * connection (the manager owns that). Idempotent.
         */
        public void close() {
            close(false);
        }

        /**
         * Closes the session because its connection died: same teardown as
         * {@link #close} but without {@code session/close} (the agent is gone),
         * plus a {@code NOTICE} entry and a fan-out so the panel knows.
         */
        private void closeByDeath() {
            if (!close(true)) {
                return;
            }
            AcpTranscriptEntry notice = entry(null, AcpTranscriptEntryType.NOTICE, "Agent connection ended");
            appendToRecord(record, notice);
            fanOut(notice);
        }

        private boolean close(boolean byDeath) {
            if (!closed.compareAndSet(false, true)) {
                return false;
            }
            sessions.remove(record.getId(), this);
            teardown();
            if (!byDeath) {
                try {
                    if (connection.supportsCloseSession()) {
                        connection.getClient().closeSession(new AcpSchema.CloseSessionRequest(sessionId));
                    }
                } catch (RuntimeException e) {
                    logger.warn("Closing ACP session {} failed: {}", sessionId, e.toString(), e);
                }
            }
            return true;
        }

        private void teardown() {
            // Removal API exists on the connection (task 2): use it, and the
            // closed flag keeps the consumer a no-op even if an update is
            // already in flight.
            connection.removeSessionUpdateConsumer(consumer);
            connection.unregisterSession(sessionId);
        }

        /**
         * The update consumer must check this: after close, an update already
         * handed to the SDK should not touch the record.
         */
        boolean isClosed() {
            return closed.get();
        }
    }

    private AcpTranscriptEntry entry(String messageId, AcpTranscriptEntryType type, String text) {
        return new AcpTranscriptEntry(UUID.randomUUID().toString(), messageId, type, text,
                null, null, null, null, null, null, null, null);
    }
}
