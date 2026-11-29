package org.hkijena.jipipe.api.acp;

import com.agentclientprotocol.sdk.client.AcpSyncClient;
import com.agentclientprotocol.sdk.spec.AcpSchema;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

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
 * <p>
 * <b>Permission-ask cancellation (task 13 amendment):</b> when a session
 * closes (the user close/cancel path in {@link AcpSession#close}, the replaced
 * handle in {@link #open}, or a connection death via {@link #connectionDied})
 * the manager calls
 * {@link AcpConnectionManager#cancelAsks(String)} for the session's id. This is
 * the protocol requirement that a cancelled turn's pending permission requests
 * be answered {@code PermissionCancelled}: the session manager's
 * {@code AcpSession#cancel} sends {@code session/cancel} to the agent, and the
 * permission prompt of the cancelled turn is then answered cancelled by the
 * presentation layer. Without this the bridged permission handler (task 13)
 * would wait out its full 300 s bound on an ask that can no longer be answered.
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

    /**
     * Per-record ACP activity, by the record's id: the opening marker and the
     * latest transcript activity. Volatile holder fields, because the writers
     * (the ACP executor thread in {@link #open} and {@link #appendAndFanOut})
     * and the readers ({@link #activitySnapshot}, EDT repaint ticks) never
     * share a lock; a fresh snapshot per read is enough.
     */
    private final ConcurrentHashMap<String, RecordActivity> recordActivity = new ConcurrentHashMap<>();

    /** Panel-level consumers of transcript entries from any open session. */
    private final CopyOnWriteArrayList<Consumer<AcpTranscriptEntry>> updateConsumers = new CopyOnWriteArrayList<>();

    /**
     * Panel-level consumers of session metadata changes: they receive the id
     * of every record whose agent-side, user-visible state changed (the
     * agent-set title, its activity time, modes, config options, commands).
     */
    private final CopyOnWriteArrayList<Consumer<String>> metadataConsumers = new CopyOnWriteArrayList<>();

    /** The MCP server descriptors offered to the agent on every open (never null). */
    private final Supplier<List<AcpSchema.McpServer>> mcpServersSupplier;

    /**
     * Resolves the project's named user paths for the agent context
     * provisioning (the "User paths" section of the managed block). A
     * supplier so the paths follow the project across work-directory changes.
     */
    private final Supplier<Map<String, Path>> userPathsSupplier;

    /**
     * @param connections         the connection owner (one shared connection per launch config)
     * @param configResolver      maps a launch config id to its {@link AcpLaunchConfig}
     * @param sessionRootProvider maps a launch config id to the transcript root directory
     * @param mcpServersSupplier  resolves the MCP server descriptors offered to
     *                            the agent in {@code session/new} and
     *                            {@code session/load} (the JIPipe MCP broker
     *                            when it is discoverable), or null for none.
     *                            Called once per open; must be cheap and
     *                            fail-soft (an empty list opens the session
     *                            without MCP tools).
     */
    public AcpSessionManager(AcpConnectionManager connections,
                             Function<String, AcpLaunchConfig> configResolver,
                             Function<String, Path> sessionRootProvider,
                             Supplier<List<AcpSchema.McpServer>> mcpServersSupplier) {
        this(connections, configResolver, sessionRootProvider, mcpServersSupplier, Map::of);
    }

    /**
     * @param connections         the connection owner (one shared connection per launch config)
     * @param configResolver      maps a launch config id to its {@link AcpLaunchConfig}
     * @param sessionRootProvider maps a launch config id to the transcript root directory
     * @param mcpServersSupplier  resolves the MCP server descriptors offered to
     *                            the agent in {@code session/new} and
     *                            {@code session/load} (the JIPipe MCP broker
     *                            when it is discoverable), or null for none.
     *                            Called once per open; must be cheap and
     *                            fail-soft (an empty list opens the session
     *                            without MCP tools).
     * @param userPathsSupplier   resolves the project's named user paths
     *                            ({@link AcpAgentContextDirectories#namedUserPaths})
     *                            for the agent context provisioning, or null
     *                            for none. Called once per open; must be cheap
     *                            and fail-soft.
     */
    public AcpSessionManager(AcpConnectionManager connections,
                             Function<String, AcpLaunchConfig> configResolver,
                             Function<String, Path> sessionRootProvider,
                             Supplier<List<AcpSchema.McpServer>> mcpServersSupplier,
                             Supplier<Map<String, Path>> userPathsSupplier) {
        this.connections = connections;
        this.configResolver = configResolver;
        this.sessionRootProvider = sessionRootProvider;
        this.mcpServersSupplier = mcpServersSupplier != null ? mcpServersSupplier : List::of;
        this.userPathsSupplier = userPathsSupplier != null ? userPathsSupplier : Map::of;
        // When a shared connection dies on its own, every open session bound to
        // it is closed and told, so a dropped agent cannot leave stale handles.
        connections.onConnectionDied(this::connectionDied);
    }

    /**
     * Registers a panel-level consumer that receives every transcript entry
     * appended by any open session, exactly once: the agent's streamed updates,
     * the user's messages, prompt-failure notices, and died-connection notices.
     * It is the single panel sink for a session's transcript. The consumer runs
     * on the SDK's update delivery thread (and on the transport-termination
     * thread for died-connection notices), which is not the caller's thread: it
     * must not block and must not call back into {@link #open} or
     * {@link AcpSession#sendPrompt} from it.
     *
     * @param consumer the entry consumer
     */
    public void onUpdate(Consumer<AcpTranscriptEntry> consumer) {
        if (consumer != null) {
            updateConsumers.addIfAbsent(consumer);
        }
    }

    /**
     * Registers a panel-level consumer that receives the id of every session
     * record whose agent-side metadata changed outside the transcript: the
     * agent-set title and activity time ({@code session_info_update}) and the
     * other control-plane updates the handle captures. Also fired when a
     * prompt turn ends (the handle's in-flight flag cleared), so views that
     * derive their busy state from a shared handle can re-evaluate it.
     * Fired after the state
     * changed, so a consumer reading the record sees the new values. The
     * consumer runs on the SDK's update-delivery thread (the same thread the
     * {@link #onUpdate} consumers run on), or on the prompt-sending thread
     * for the turn-end event: it must not block and must hop to
     * the event dispatch thread before touching Swing.
     *
     * @param consumer the record-id consumer
     */
    public void onMetadataChange(Consumer<String> consumer) {
        if (consumer != null) {
            metadataConsumers.addIfAbsent(consumer);
        }
    }

    /**
     * Unregisters a metadata consumer previously added with
     * {@link #onMetadataChange}. Panels call this when they are disposed, so
     * a closed panel neither leaks its component tree through the consumer
     * list nor repaints as a ghost on later metadata events.
     *
     * @param consumer the record-id consumer
     * @return true when the consumer was registered and is now removed
     */
    public boolean removeMetadataChange(Consumer<String> consumer) {
        return consumer != null && metadataConsumers.remove(consumer);
    }

    /**
     * Returns the first config option whose category is
     * {@link AcpSchema.SessionConfigOptionCategory#MODEL} (the agent's model
     * picker), or null. Public: the chat UI's model selector uses it.
     *
     * @param configOptions the session's config options, may be null
     * @return the model option, or null
     */
    public static AcpSchema.SessionConfigOption modelOptionOf(List<AcpSchema.SessionConfigOption> configOptions) {
        if (configOptions == null) {
            return null;
        }
        for (AcpSchema.SessionConfigOption option : configOptions) {
            if (option instanceof AcpSchema.SessionConfigSelect select
                    && AcpSchema.SessionConfigOptionCategory.MODEL.equals(select.category())) {
                return option;
            }
        }
        return null;
    }

    /**
     * The effective config option list after a {@code session/set_config_option}
     * answer: the answer's list when non-null, the current list otherwise.
     * Public: the chat UI re-syncs through it.
     *
     * @param current the current options
     * @param updated the answer's options, may be null
     * @return the effective options, never null
     */
    public static List<AcpSchema.SessionConfigOption> applyConfigOptions(List<AcpSchema.SessionConfigOption> current,
                                                                         List<AcpSchema.SessionConfigOption> updated) {
        return updated != null ? updated : current;
    }

    /**
     * A copy of the mode state with another current mode id (after a
     * successful {@code session/set_mode}, including the fresh rung's
     * re-application of a persisted mode). Null-safe.
     *
     * @param state  the agent's mode state, may be null
     * @param modeId the now-current mode id
     * @return the updated state, or null when the input was null
     */
    public static AcpSchema.SessionModeState withCurrentMode(AcpSchema.SessionModeState state, String modeId) {
        if (state == null) {
            return null;
        }
        return new AcpSchema.SessionModeState(modeId, state.availableModes());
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
     * @throws AcpAuthenticationRequiredException when the agent answers the
     *                               session exchange with the authentication
     *                               required error; the exception carries the
     *                               agent's advertised auth methods. Auth is
     *                               not fallbackable: the load rung raises it
     *                               BEFORE the re-injection fallback runs.
     * @throws IllegalStateException if the shared connection for the record's
     *                               launch config is not READY (e.g. the agent
     *                               failed to start)
     * @throws RuntimeException if the ACP session exchange fails
     */
    public AcpSession open(AcpSessionRecord record) {
        // The opening marker is up for the whole ladder (connection reuse,
        // session/new or session/load, reinject priming), so a snapshot taken
        // while open runs reports OPENING. The finally keeps it down when the
        // ladder throws; the sessions-map entry is only published on success.
        RecordActivity openingMarker = recordActivity.computeIfAbsent(record.getId(), k -> new RecordActivity());
        openingMarker.opening = true;
        try {
            return openOn(record);
        } finally {
            openingMarker.opening = false;
        }
    }

    /**
     * Filters the offered MCP server descriptors down to the transports the
     * agent advertised in its initialize answer: HTTP and SSE servers only to
     * an agent that advertised {@code mcpCapabilities.http}/{@code .sse}
     * (ACP v1, session setup, "Checking Transport Support" - the SDK refuses
     * the session call otherwise, which is how the debug agent, advertising
     * no MCP transports, failed every session open with "Capability not
     * supported by peer: mcpCapabilities.http" once the broker was offered).
     * Stdio servers always pass; unknown server types pass (the SDK only
     * guards the two known remote transports). Before the initialize answer
     * (no capabilities yet) only stdio passes: fail-soft, the session opens
     * without the broker instead of failing.
     *
     * @param servers    the offered servers, possibly null or empty
     * @param connection the connection the session will open on
     * @return the servers the agent can actually receive
     */
    private static List<AcpSchema.McpServer> supportedMcpServers(List<AcpSchema.McpServer> servers,
                                                                 AcpConnection connection) {
        if (servers == null || servers.isEmpty()) {
            return servers;
        }
        boolean http = connection.supportsMcpHttp();
        boolean sse = connection.supportsMcpSse();
        if (http && sse) {
            return servers;
        }
        List<AcpSchema.McpServer> supported = new ArrayList<>(servers.size());
        for (AcpSchema.McpServer server : servers) {
            if (server instanceof AcpSchema.McpServerHttp && !http) {
                continue;
            }
            if (server instanceof AcpSchema.McpServerSse && !sse) {
                continue;
            }
            supported.add(server);
        }
        return supported;
    }

    private AcpSession openOn(AcpSessionRecord record) {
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

        // Normalize the working directory up front so a malformed or missing
        // path fails here, before any server-side session is created.
        Path cwd = cwdPath(record);

        // Provision the launched agent's context (its convention's
        // instruction file plus the seven JIPipe skills in its own skill
        // root; the generic fallback for unknown agents) into the session
        // cwd so the agent starts with project knowledge. The block also
        // names the project's user paths, so the agent knows which linked
        // dataset folders exist. The provisioner never throws, but a session
        // must open even if provisioning fails, so this stays guarded.
        try {
            AcpAgentContextProvisioner.provision(cwd, AcpAgentConventions.forLaunchConfig(config),
                    userPathsSupplier.get());
        } catch (Exception e) {
            logger.warn("Provisioning the agent context in {} failed: {}", cwd, e.toString(), e);
        }

        List<AcpSchema.McpServer> mcpServers = supportedMcpServers(mcpServersSupplier.get(), connection);
        Outcome outcome;
        try {
            if (record.getTranscript() == null || record.getTranscript().isEmpty()) {
                outcome = fresh(client, record, cwd, mcpServers);
            } else if (canAttemptNative(record, connection, cwd)) {
                try {
                    String agentId = record.getAgentSideSessionId();
                    AcpSchema.LoadSessionResponse loadResponse =
                            client.loadSession(new AcpSchema.LoadSessionRequest(agentId, cwd.toString(), mcpServers));
                    outcome = new Outcome(agentId, null, AcpRestoreResult.nativeResult(),
                            loadResponse.modes(), loadResponse.configOptions());
                } catch (RuntimeException e) {
                    // Auth is not fallbackable: a login the agent demands must
                    // reach the user, not vanish into a reinjected fresh
                    // session that would fail the same way.
                    if (isAuthenticationRequired(e)) {
                        throw e;
                    }
                    logger.warn("Native restore of session {} failed; falling back to reinject: {}",
                            record.getId(), e.toString(), e);
                    outcome = reinject(client, connection, record, cwd, mcpServers);
                }
            } else {
                outcome = reinject(client, connection, record, cwd, mcpServers);
            }
        } catch (RuntimeException e) {
            if (isAuthenticationRequired(e)) {
                throw new AcpAuthenticationRequiredException(connection.getAuthMethods(), e);
            }
            throw e;
        }

        String sessionId = outcome.sessionId();
        record.setAgentSideSessionId(sessionId);

        // The session's file access is bounded by a sandbox rooted at its cwd
        // plus the record's additional directories (task 3's payoff).
        connection.registerSessionSandbox(sessionId, new AcpFileSystemSandbox(
                cwd, pathsOf(record.getAdditionalDirectories())));

        // Stream this session's updates into the record's transcript. The
        // consumer is self-disarming: each one belongs to exactly this handle,
        // so it checks the handle's own closed flag (no map lookup, which
        // would break if two records ever shared an id). The removal API
        // (removeSessionUpdateConsumer) also runs on close; both guards are
        // kept because the SDK delivers on its own thread.
        AcpSession handle = new AcpSession(record, connection, sessionId, outcome.primer(), outcome.result(),
                outcome.modes(), outcome.configOptions());
        Consumer<AcpSchema.SessionNotification> consumer = notification -> {
            if (handle.isClosed()) {
                return;
            }
            // Control-plane updates (commands, agent-side mode/config/title
            // changes) land on the handle's state before the transcript path;
            // the translator drops them, so capture short-circuits it.
            if (handle.captureProtocolState(notification.update())) {
                return;
            }
            onSessionUpdate(record, sessionId, notification);
        };
        // Reopening a record whose previous handle is still open replaces it:
        // close the old handle so its sandbox and wire state are cleaned and a
        // stale UI reference cannot prompt. Closing it also removes its update
        // consumer (otherwise it would keep firing on the same record forever,
        // since the connection's multicast has no other removal trigger for it).
        AcpSession replaced = sessions.put(record.getId(), handle);
        if (replaced != null) {
            replaced.close();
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
     * A read-only snapshot of the open sessions: one
     * {@link OpenSession} (record id + title) per open handle, in map order.
     * A copy, not a live view: a concurrent open/close between the snapshot
     * and its use is harmless (the monitor page re-queries). Intended for
     * display (the AI monitor's ACP section), not for control.
     *
     * @return the snapshot, never null (empty when no session is open)
     */
    public List<OpenSession> openSessions() {
        List<OpenSession> snapshot = new ArrayList<>(sessions.size());
        for (AcpSession handle : sessions.values()) {
            AcpSessionRecord record = handle.getRecord();
            snapshot.add(new OpenSession(record.getId(), record.getTitle()));
        }
        return snapshot;
    }

    /**
     * One row of {@link #openSessions()}: the record's id and title at
     * snapshot time.
     *
     * @param recordId the session record's id
     * @param title    the session record's title (may be null)
     */
    public record OpenSession(String recordId, String title) {
    }

    /**
     * The live handle of an open session record, or null when the record has
     * no open handle (never opened, or its handle was closed). {@link #open}
     * stores the handle in the sessions map and {@link AcpSession#close}
     * removes it, so a returned handle is always live.
     * <p>
     * Read-only: adopt the handle, do not re-open the record (re-opening runs
     * the restore ladder and would replace the live handle, interrupting an
     * in-flight turn). Safe to call from the event dispatch thread.
     *
     * @param recordId the session record's id
     * @return the live handle, or null
     */
    public AcpSession peekSession(String recordId) {
        return recordId != null ? sessions.get(recordId) : null;
    }

    /**
     * A read-only snapshot of the per-record activity of every OPEN session
     * record: one {@link AcpSessionActivity} per open handle, in map order.
     * The states are resolved with the priority
     * {@link AcpSessionActivityState#AWAITING_PERMISSION} (the record's
     * agent-side session id is in {@code acpSessionIdsWithPendingAsks}) over
     * {@link AcpSessionActivityState#WORKING} (a prompt turn is in flight)
     * over {@link AcpSessionActivityState#OPENING} (the open's restore ladder
     * is still running) over {@link AcpSessionActivityState#IDLE}.
     * <p>
     * A copy, not a live view: a concurrent open or close between the
     * snapshot and its use is harmless (the consumer re-queries). Thread-safe
     * for reads from the event dispatch thread: the per-record state is held
     * in volatile fields written by the ACP delivery and executor threads,
     * and each snapshot is built fresh from the concurrent map.
     *
     * @param acpSessionIdsWithPendingAsks the agent-side session ids that
     *                                     currently have a permission ask
     *                                     waiting for the user (may be null
     *                                     or empty)
     * @return one activity entry per open record, never null (empty when no
     * session is open)
     */
    public List<AcpSessionActivity> activitySnapshot(Set<String> acpSessionIdsWithPendingAsks) {
        Set<String> pending = acpSessionIdsWithPendingAsks != null ? acpSessionIdsWithPendingAsks : Set.of();
        List<AcpSessionActivity> snapshot = new ArrayList<>(sessions.size());
        for (AcpSession handle : sessions.values()) {
            AcpSessionRecord record = handle.getRecord();
            RecordActivity activity = recordActivity.get(record.getId());
            boolean opening = activity != null && activity.opening;
            String agentSideSessionId = record.getAgentSideSessionId();
            AcpSessionActivityState state;
            String toolName = null;
            long lastActivityMs = 0;
            if (pending.contains(agentSideSessionId)) {
                state = AcpSessionActivityState.AWAITING_PERMISSION;
            } else if (handle.isTurnInFlight()) {
                state = AcpSessionActivityState.WORKING;
                if (activity != null) {
                    toolName = activity.lastToolName;
                    lastActivityMs = activity.lastActivityMs;
                }
            } else if (opening) {
                state = AcpSessionActivityState.OPENING;
            } else {
                state = AcpSessionActivityState.IDLE;
                if (activity != null) {
                    lastActivityMs = activity.lastActivityMs;
                }
            }
            AcpLaunchConfig config = configResolver.apply(record.getLaunchConfigId());
            String agentName = config != null && config.getName() != null ? config.getName() : "agent";
            snapshot.add(new AcpSessionActivity(record.getId(), agentName, state, toolName, lastActivityMs));
        }
        return snapshot;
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

    /**
     * Whether a failure of the open ladder reports a missing login. The SDK
     * hands the caller of a failed request an {@link AcpError} carrying the
     * peer's error (a handler's {@link AcpProtocolException} never reaches the
     * caller), so both are checked: the ACP {@code authentication required}
     * code {@code -32000}, or the {@code data.authRequired = true} flag some
     * agents set alongside it.
     */
    private static boolean isAuthenticationRequired(Throwable e) {
        Throwable current = e;
        for (int depth = 0; current != null && depth < 10; depth++) {
            if (current instanceof com.agentclientprotocol.sdk.spec.AcpError acpError) {
                if (acpError.getCode() == com.agentclientprotocol.sdk.error.AcpErrorCodes.AUTHENTICATION_REQUIRED
                        || hasAuthRequiredData(acpError.getData())) {
                    return true;
                }
            } else if (current instanceof com.agentclientprotocol.sdk.error.AcpProtocolException protocolError) {
                if (protocolError.getCode() == com.agentclientprotocol.sdk.error.AcpErrorCodes.AUTHENTICATION_REQUIRED
                        || hasAuthRequiredData(protocolError.getData())) {
                    return true;
                }
            }
            current = current.getCause();
        }
        return false;
    }

    /**
     * Whether error data carries the {@code authRequired = true} flag. The
     * flag arrives as a deserialized map (the transport's JSON binding); a
     * JSON node is accepted too, in case a path hands the raw tree through.
     */
    private static boolean hasAuthRequiredData(Object data) {
        if (data instanceof java.util.Map<?, ?> map) {
            Object flag = map.get("authRequired");
            return Boolean.TRUE.equals(flag) || "true".equalsIgnoreCase(String.valueOf(flag));
        }
        if (data instanceof com.fasterxml.jackson.databind.JsonNode node) {
            return node.path("authRequired").asBoolean(false);
        }
        return false;
    }

    private static boolean canAttemptNative(AcpSessionRecord record, AcpConnection connection, Path cwd) {
        return record.getAgentSideSessionId() != null
                && Files.exists(cwd)
                && connection.supportsLoadSession();
    }

    private static Outcome fresh(AcpSyncClient client, AcpSessionRecord record, Path cwd,
                                 List<AcpSchema.McpServer> mcpServers) {
        AcpSchema.NewSessionResponse response =
                client.newSession(new AcpSchema.NewSessionRequest(cwd.toString(), mcpServers));
        if (record.getModeId() != null && response.modes() != null) {
            // A persisted mode is re-applied to a fresh session when the agent
            // offers it (the restore ladder's fresh rung keeps the user's
            // mode choice).
            for (AcpSchema.SessionMode mode : response.modes().availableModes()) {
                if (record.getModeId().equals(mode.id())) {
                    try {
                        client.setSessionMode(new AcpSchema.SetSessionModeRequest(response.sessionId(), mode.id()));
                    } catch (RuntimeException e) {
                        // A rejected mode is not fatal: the agent's default applies.
                    }
                    break;
                }
            }
        }
        return new Outcome(response.sessionId(), null, AcpRestoreResult.freshResult(),
                response.modes(), response.configOptions());
    }

    private Outcome reinject(AcpSyncClient client, AcpConnection connection, AcpSessionRecord record, Path cwd,
                             List<AcpSchema.McpServer> mcpServers) {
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
        AcpSchema.NewSessionResponse response =
                client.newSession(new AcpSchema.NewSessionRequest(cwd.toString(), mcpServers));
        return new Outcome(response.sessionId(), primer, AcpRestoreResult.reinjectResult(),
                response.modes(), response.configOptions());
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
        appendAndFanOut(record, maybe.get());
    }

    /**
     * Appends one entry to the record's transcript atomically (synchronized on
     * the record, with the update-time bump in the same critical section) and
     * then fans the entry out to the panel-level consumers exactly once. Every
     * transcript entry - streamed updates, the user's messages, prompt-failure
     * notices, died-connection notices - goes through here, so {@code onUpdate}
     * is the single sink and each entry is delivered once. The fan-out runs
     * after the lock is released: it must not block, and a consumer that
     * throws is logged and kept.
     * <p>
     * Every entry also refreshes the record's per-record activity
     * ({@link #recordActivity}): the entry's kind, its tool name, and the
     * activity time, read by {@link #activitySnapshot(Set)}.
     */
    private void appendAndFanOut(AcpSessionRecord record, AcpTranscriptEntry entry) {
        synchronized (record) {
            record.getTranscript().add(entry);
            record.setUpdatedAtEpochMs(System.currentTimeMillis());
        }
        // The single funnel for per-record activity: every transcript entry,
        // on every delivery path, refreshes the holder the snapshot reads.
        RecordActivity activity = recordActivity.computeIfAbsent(record.getId(), k -> new RecordActivity());
        activity.lastKind = entry.type();
        activity.lastToolName = entry.toolName();
        activity.lastActivityMs = System.currentTimeMillis();
        fanOut(entry);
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

    /**
     * Appends one system-side entry (an entry not produced by the agent, e.g.
     * the MCP layer's operation call records) to the record's transcript:
     * the same atomic append, update-time bump, and exactly-once fan-out as
     * every engine entry (the single sink {@link #appendAndFanOut}). Safe off
     * the EDT; the fan-out consumers marshal themselves.
     *
     * @param record the record to append to
     * @param entry  the system-side entry
     */
    public void appendSystemEntry(AcpSessionRecord record, AcpTranscriptEntry entry) {
        appendAndFanOut(record, entry);
    }

    /**
     * Fans one session record's id out to the metadata consumers (see
     * {@link #onMetadataChange}). Runs after the state change and never under
     * a lock; a consumer that throws is logged and kept, the same way the
     * update fan-out keeps its consumers.
     */
    private void fanOutMetadata(String recordId) {
        for (Consumer<String> consumer : metadataConsumers) {
            try {
                consumer.accept(recordId);
            } catch (Throwable e) {
                logger.warn("Session metadata consumer failed: {}", e.toString(), e);
            }
        }
    }

    /**
     * Converts the record's additional-directory strings to paths, skipping
     * null and blank entries (a malformed entry is not fatal: the sandbox
     * simply does not allow that extra root).
     */
    private static List<Path> pathsOf(List<String> dirs) {
        if (dirs == null) {
            return List.of();
        }
        List<Path> paths = new ArrayList<>(dirs.size());
        for (String dir : dirs) {
            if (dir == null || dir.isBlank()) {
                continue;
            }
            paths.add(Path.of(dir));
        }
        return paths;
    }

    /**
     * The record's working directory as a path, normalized so a missing or
     * malformed value fails here with a clear message, before any server-side
     * session is created.
     */
    private static Path cwdPath(AcpSessionRecord record) {
        String cwd = record.getCwd();
        if (cwd == null || cwd.isBlank()) {
            throw new IllegalArgumentException("Session " + record.getId() + " has no working directory");
        }
        try {
            return Path.of(cwd);
        } catch (java.nio.file.InvalidPathException e) {
            throw new IllegalArgumentException(
                    "Session " + record.getId() + " has a malformed working directory: " + cwd, e);
        }
    }

    /** The restore-ladder outcome for one open. */
    private record Outcome(String sessionId, AcpPromptPrimer primer, AcpRestoreResult result,
                           AcpSchema.SessionModeState modes,
                           List<AcpSchema.SessionConfigOption> configOptions) {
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

        /** The session's modes (the agent's answer), or null. */
        private volatile AcpSchema.SessionModeState modes;
        /** The session's config options (the agent's answer), or null. */
        private volatile List<AcpSchema.SessionConfigOption> configOptions;
        /**
         * The slash commands the agent advertised through the protocol's
         * {@code available_commands_update} (a full-replace list: each
         * update carries EVERY command the session offers now). Empty until
         * the agent sends one - an agent that advertises nothing offers no
         * commands, which is exactly what the chat's commands popup shows.
         */
        private volatile List<AcpSchema.AvailableCommand> commands = List.of();

        /** The update consumer this handle owns, set after construction. */
        private volatile Consumer<AcpSchema.SessionNotification> consumer;

        /** The restore primer, spent exactly once by the first sendPrompt. */
        private final AtomicReference<AcpPromptPrimer> pendingPrimer;

        /** Once true, the update handler and all session calls are no-ops. */
        private final AtomicBoolean closed = new AtomicBoolean(false);

        /**
         * True while this handle's blocking prompt send is in flight. A
         * per-record refinement of the engine-wide {@link AcpActivityPhase}
         * (the same call site wraps both, so both stay in lockstep): the
         * snapshot reports this record as WORKING while a turn of THIS handle
         * runs, independent of other sessions on the same connection. Volatile:
         * written on the prompt's background thread, read on the EDT.
         */
        private volatile boolean turnInFlight;

        AcpSession(AcpSessionRecord record, AcpConnection connection, String sessionId,
                   AcpPromptPrimer primer, AcpRestoreResult restoreResult,
                   AcpSchema.SessionModeState modes, List<AcpSchema.SessionConfigOption> configOptions) {
            this.record = record;
            this.connection = connection;
            this.sessionId = sessionId;
            this.restoreResult = restoreResult;
            this.pendingPrimer = new AtomicReference<>(primer);
            this.modes = modes;
            this.configOptions = configOptions;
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
         * The session's available modes (the agent's answer to
         * {@code session/new} or {@code session/load}), or null when the agent
         * does not offer modes.
         *
         * @return the mode state, or null
         */
        public AcpSchema.SessionModeState getModes() {
            return modes;
        }

        /**
         * The session's config options (the model picker and friends), or null.
         *
         * @return the config options, or null
         */
        public List<AcpSchema.SessionConfigOption> getConfigOptions() {
            return configOptions;
        }

        /**
         * @return the slash commands the agent advertised through the
         *         protocol (never null, possibly empty)
         */
        public List<AcpSchema.AvailableCommand> getCommands() {
            return commands;
        }

        /**
         * Captures the protocol's control-plane updates the transcript model
         * does not render: the agent's slash commands (full replace), an
         * agent-initiated mode switch, changed config options, and the
         * session info (title, update time). Package private: the update
         * wiring in {@code open} drives it before the transcript path. After
         * a state-changing capture, the record's id fans out to the
         * metadata consumers (see {@link AcpSessionManager#onMetadataChange}):
         * the UI re-renders the record live.
         *
         * @param update the session update
         * @return true when the update was a control update (the transcript
         *         translator drops these; the caller can skip it)
         */
        boolean captureProtocolState(AcpSchema.SessionUpdate update) {
            boolean captured = applyProtocolState(update);
            if (captured) {
                fanOutMetadata(record.getId());
            }
            return captured;
        }

        /**
         * Applies one control-plane update to the handle's or the record's
         * state: the capture of {@link #captureProtocolState} without the
         * metadata fan-out.
         */
        private boolean applyProtocolState(AcpSchema.SessionUpdate update) {
            if (update instanceof AcpSchema.AvailableCommandsUpdate commandsUpdate) {
                List<AcpSchema.AvailableCommand> received = commandsUpdate.availableCommands();
                commands = received == null ? List.of() : List.copyOf(received);
                return true;
            }
            if (update instanceof AcpSchema.CurrentModeUpdate modeUpdate) {
                modes = withCurrentMode(modes, modeUpdate.currentModeId());
                return true;
            }
            if (update instanceof AcpSchema.ConfigOptionUpdate optionUpdate) {
                configOptions = applyConfigOptions(configOptions, optionUpdate.configOptions());
                return true;
            }
            if (update instanceof AcpSchema.SessionInfoUpdate infoUpdate) {
                if (infoUpdate.title() != null) {
                    record.setTitle(infoUpdate.title());
                }
                String updatedAt = infoUpdate.updatedAt();
                if (updatedAt != null) {
                    try {
                        record.setUpdatedAtEpochMs(
                                OffsetDateTime.parse(updatedAt).toInstant().toEpochMilli());
                    } catch (DateTimeParseException ignored) {
                        // A malformed timestamp is not fatal: the record keeps
                        // its previous update time.
                    }
                }
                return true;
            }
            return false;
        }

        /**
         * Switches the session's mode ({@code session/set_mode}) and persists
         * the choice on the record. Blocking: call off the EDT.
         *
         * @param modeId the mode id to switch to (one of {@link #getModes()})
         * @throws IllegalStateException when the session is closed
         * @throws RuntimeException      when the agent rejects the mode
         */
        public void setMode(String modeId) {
            if (closed.get()) {
                throw new IllegalStateException("Session " + record.getId() + " is closed");
            }
            connection.getClient().setSessionMode(new AcpSchema.SetSessionModeRequest(sessionId, modeId));
            record.setModeId(modeId);
            modes = withCurrentMode(modes, modeId);
            // The mode is record metadata: fan it out (the session list
            // panels re-render their rows from it), like every other
            // metadata change does.
            fanOutMetadata(record.getId());
        }

        /**
         * Changes one of the session's select config options (the model picker)
         * via {@code session/set_config_option} and stores the answer's option
         * list. Blocking: call off the EDT.
         *
         * @param configId the option id (e.g. {@code model})
         * @param value    the chosen value (one of the option's values)
         * @throws IllegalStateException when the session is closed
         * @throws RuntimeException      when the agent rejects the change
         */
        public void setConfigOption(String configId, String value) {
            if (closed.get()) {
                throw new IllegalStateException("Session " + record.getId() + " is closed");
            }
            AcpSchema.SetSessionConfigOptionResponse response = connection.getClient().setSessionConfigOption(
                    AcpSchema.SetSessionConfigOptionRequest.select(sessionId, configId, value));
            configOptions = applyConfigOptions(configOptions, response.configOptions());
            // The config options are record metadata: fan them out (the
            // session list panels re-render their rows from it).
            fanOutMetadata(record.getId());
        }

        /**
         * The session record this handle drives.
         */
        public AcpSessionRecord getRecord() {
            return record;
        }

        /**
         * Adopts the agent-side title for the record: asks the agent for its
         * session list (following the cursor pages) and takes the matching
         * entry's title. Agents such as OpenCode name sessions after the
         * first turn and never push that title through
         * {@code session_info_update}, so this is the only way a client
         * learns the agent's name for the session. A no-op when the session
         * is closed, has no agent-side session id, or the agent answers
         * without a title (or with the current one); a failed request keeps
         * the record's title (a title is cosmetic). Blocking: call off the
         * EDT.
         *
         * @return true when the record's title was changed to the agent's
         */
        public boolean refreshTitleFromAgent() {
            if (closed.get() || sessionId == null) {
                return false;
            }
            try {
                String cursor = null;
                do {
                    AcpSchema.ListSessionsResponse response = connection.getClient().listSessions(
                            new AcpSchema.ListSessionsRequest(record.getCwd(), cursor, null));
                    if (response.sessions() != null) {
                        for (AcpSchema.SessionInfo info : response.sessions()) {
                            if (sessionId.equals(info.sessionId()) && info.title() != null
                                    && !info.title().isBlank() && !info.title().equals(record.getTitle())) {
                                record.setTitle(info.title());
                                fanOutMetadata(record.getId());
                                return true;
                            }
                        }
                    }
                    cursor = response.nextCursor();
                } while (cursor != null);
            } catch (RuntimeException e) {
                logger.debug("Refreshing the agent-side title of session {} failed: {}",
                        record.getId(), e.toString());
            }
            return false;
        }

        /**
         * Whether a prompt turn of this handle is currently in flight: true
         * between the start of the blocking protocol send and its end (the
         * finally guarantees the release even when the prompt throws). Read by
         * the activity snapshot on the event dispatch thread; written on the
         * prompt's background thread.
         *
         * @return true while this handle's prompt turn is running
         */
        public boolean isTurnInFlight() {
            return turnInFlight;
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
            List<AcpSchema.ContentBlock> blocks = new ArrayList<>();
            blocks.add(new AcpSchema.TextContent("text", text, null, null));
            sendPrompt(new AcpPromptSubmission(blocks, text));
        }

        /**
         * Sends a prompt of arbitrary content blocks (text, resource links
         * for attached files and directories, inline attachment payloads).
         * A pending primer (the reinject fallback's context) is spent FIRST,
         * before the submission's blocks. The transcript records the
         * submission's human-readable line.
         *
         * @param submission the blocks plus their transcript line
         */
        public void sendPrompt(AcpPromptSubmission submission) {
            if (closed.get()) {
                throw new IllegalStateException("Session " + record.getId() + " is closed");
            }
            List<AcpSchema.ContentBlock> blocks = new ArrayList<>(submission.blocks());
            // Spend the primer exactly once, atomically: the first prompt
            // carries it, later prompts do not.
            AcpPromptPrimer primer = pendingPrimer.getAndSet(null);
            if (primer != null) {
                primer.apply(blocks);
            }

            appendAndFanOut(record, entry(null, AcpTranscriptEntryType.USER_MESSAGE, submission.transcriptText()));
            AcpTranscriptEntry failure = null;
            // The engine-wide activity phase (task 15): the global "an agent
            // turn is in flight" indicator, exception-safe (the finally
            // guarantees the exit even when the prompt throws). Ruling: the
            // phase is wrapped HERE, in the session manager's prompt call -
            // the brief's file list assumed AcpConnection would wrap the
            // prompt, but the connection has no per-turn prompt hook of its
            // own (it serves the raw SDK client); this call site is the single
            // funnel for every prompt turn of every session.
            AcpActivityPhase.enter();
            // The per-record turn flag (task 1): the same scope and thread
            // discipline as the engine-wide phase above, but owned by THIS
            // handle, so the activity snapshot can report which record is
            // working even when several sessions share one connection.
            turnInFlight = true;
            try {
                connection.getClient().prompt(new AcpSchema.PromptRequest(sessionId, blocks));
            } catch (RuntimeException e) {
                // The ask and its failure notice are each appended atomically.
                // They cannot literally share one critical section because the
                // blocking prompt() call sits between them, and holding the
                // record lock across prompt() would deadlock: the SDK only
                // returns from prompt() after draining prior session updates,
                // which this same lock guards. Instead the prompt boundary is
                // the serialization point - no other session's update can land
                // between the ask and the notice, because updates drain before
                // the prompt starts and only after it answers.
                failure = entry(null, AcpTranscriptEntryType.NOTICE, "Prompt failed: " + e.getMessage());
                appendAndFanOut(record, failure);
                throw e;
            } finally {
                AcpActivityPhase.exit();
                turnInFlight = false;
                // The turn just ended: tell the metadata subscribers (the
                // shared session list re-renders, the AI assistant panels
                // re-evaluate their busy state, because the shared handle's
                // in-flight turn may have un-busy-ed them). Reuses the
                // session_info_update fan-out path; see
                // AcpSessionManager#onMetadataChange.
                fanOutMetadata(record.getId());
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
            // The turn is over on the user's side: its pending permission asks
            // and elicitations can no longer be answered by it. Release them
            // now (the protocol requires the cancelled turn's pending asks to
            // be answered cancelled) instead of leaving cards on screen that
            // collect answers nobody will read, or blocking until the bridge
            // timeout.
            connections.cancelAsks(sessionId);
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
            appendAndFanOut(record, notice);
        }

        private boolean close(boolean byDeath) {
            if (!closed.compareAndSet(false, true)) {
                return false;
            }
            sessions.remove(record.getId(), this);
            teardown();
            // The protocol requires a closed/cancelled turn's pending permission
            // asks to be answered cancelled (task 13): without this the bridged
            // handler would wait out its full 300 s bound on an ask that can no
            // longer be presented. Covers both the user close/cancel path and
            // the connection-death path (this method is the common funnel).
            connections.cancelAsks(sessionId);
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

    /**
     * Appends a UI-originated NOTICE to the transcript of the session with the
     * given agent-side id and fans it out, so a transient UI event (the
     * outcome of an elicitation answered through either presentation path)
     * stays visible in the transcript and its export. A no-op for an unknown
     * or closed session: a notice must never fail the caller.
     *
     * @param agentSideSessionId the ACP session id the notice belongs to
     * @param text               the notice text
     */
    public void appendUiNotice(String agentSideSessionId, String text) {
        if (agentSideSessionId == null || text == null) {
            return;
        }
        for (AcpSession handle : List.copyOf(sessions.values())) {
            if (agentSideSessionId.equals(handle.getRecord().getAgentSideSessionId())) {
                appendAndFanOut(handle.getRecord(), entry(null, AcpTranscriptEntryType.NOTICE, text));
                return;
            }
        }
    }

    private AcpTranscriptEntry entry(String messageId, AcpTranscriptEntryType type, String text) {
        return new AcpTranscriptEntry(UUID.randomUUID().toString(), messageId, type, text,
                null, null, null, null, null, null, null, null);
    }

    /**
     * The per-record activity of one open session record, read by
     * {@link #activitySnapshot(Set)}: whether the open's ladder is still
     * running, the kind and tool name of the record's last transcript entry,
     * and the time of that entry. Every field is volatile: the writes come
     * from the ACP delivery and executor threads, the reads from the event
     * dispatch thread, and a stale mix of fields is harmless (the snapshot
     * is rebuilt fresh on each read). The holders are deliberately not
     * removed on close: a closed record is simply absent from the snapshot
     * (it iterates the sessions map, not this one).
     */
    private static final class RecordActivity {
        /** The record's {@code open} restore ladder is still running. */
        volatile boolean opening;
        /** The kind of the record's last transcript entry, or null. */
        volatile AcpTranscriptEntryType lastKind;
        /** The tool name of the record's last transcript entry, or null. */
        volatile String lastToolName;
        /** Epoch milliseconds of the record's last transcript entry, 0 when it has none. */
        volatile long lastActivityMs;
    }
}
