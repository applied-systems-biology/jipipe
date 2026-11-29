package org.hkijena.jipipe.api.acp;

import com.agentclientprotocol.sdk.capabilities.NegotiatedCapabilities;
import com.agentclientprotocol.sdk.client.AcpClient;
import com.agentclientprotocol.sdk.client.AcpSyncClient;
import com.agentclientprotocol.sdk.error.AcpErrorCodes;
import com.agentclientprotocol.sdk.error.AcpProtocolException;
import com.agentclientprotocol.sdk.spec.AcpClientTransport;
import com.agentclientprotocol.sdk.spec.AcpSchema;
import org.hkijena.jipipe.JIPipe;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

import reactor.core.Disposable;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * A live ACP connection to one agent process: the stdio transport that spawns it, the
 * SDK's {@link AcpSyncClient} on top of it, and the client-side handlers.
 * <p>
 * Lifecycle: NEW -> STARTING -> READY -> CLOSED, with FAILED reachable from
 * STARTING (a failed start) or READY (the agent process ended).
 * Startup is driven by {@link #start()}: it connects the transport, performs the
 * ACP {@code initialize} exchange, and records the agent's negotiated capabilities.
 * A connection is created by the {@link AcpConnectionManager}, one per launch config,
 * and shared across all JIPipe sessions that use that agent.
 * <p>
 * All public methods are safe to call from several threads. None of them throw:
 * failures are recorded on the connection (state FAILED, {@link #getLastError()})
 * or logged, so a broken agent cannot crash the caller.
 * <p>
 * Capability negotiation: the client advertises exactly the v1 set, {@code fs.readTextFile}
 * and {@code fs.writeTextFile}, form-mode elicitation, and {@code auth.terminal} (the
 * visible login flow runs an agent's terminal-type auth methods itself); no
 * {@code terminal/*} methods and no url elicitation. The agent's answer is read back as
 * plain boolean getters, {@link #supportsLoadSession()}, {@link #supportsResume()},
 * {@link #supportsMcpHttp()} and {@link #supportsEmbeddedContext()}, which are {@code false}
 * until initialize succeeded, and as the advertised login methods,
 * {@link #getAuthMethods()}.
 * <p>
 * Fail-closed file access: the file system handlers only serve paths that a registered
 * per-session sandbox allows ({@link #registerSessionSandbox(String, AcpFileSystemSandbox)});
 * a request for a session without a sandbox, or for a path the sandbox rejects, is
 * answered with JSON-RPC {@code -32602} (invalid params). The session manager (task 7)
 * registers one sandbox per session, built from the session's working directory and
 * additional directories, once it knows each session's root set.
 * <p>
 * Permission requests are delegated to an injectable handler; when none is set the
 * connection answers {@code PermissionCancelled} (a safe deny), which matches the
 * protocol rule for a cancelled turn.
 */
public class AcpConnection {
    private static final Logger logger = LoggerFactory.getLogger(AcpConnection.class);

    private final String launchConfigId;
    private final AcpClientTransport transport;

    private final AtomicReference<State> state = new AtomicReference<>(State.NEW);
    private final AtomicReference<Throwable> lastError = new AtomicReference<>();

    /** The agent capabilities from the initialize answer, null until READY. */
    private volatile NegotiatedCapabilities agentCapabilities;

    /**
     * The auth methods the agent advertised in its initialize answer (the
     * ways a client can log in), empty until READY or when the agent
     * advertised none.
     */
    private volatile List<AcpSchema.AuthMethod> authMethods = List.of();

    /** The SDK client, null until start() built it, then set for the connection's lifetime. */
    private volatile AcpSyncClient client;

    /** Guards the once-only start attempt. */
    private final AtomicBoolean startAttempted = new AtomicBoolean(false);

    /** Guards the once-only close. */
    private final AtomicBoolean closed = new AtomicBoolean(false);

    /** Called once when the transport can no longer deliver, with the cause or null. */
    private volatile Consumer<Throwable> terminationHandler;

    /** Disposes the transport termination subscription on close. */
    private volatile Disposable terminationSubscription;

    /**
     * Per-session file path guards: the session's id to the predicate that decides
     * whether a file path may be served. Absent entry: no session known, fail-closed.
     */
    private final ConcurrentHashMap<String, Predicate<String>> sessionPathGuards = new ConcurrentHashMap<>();

    /**
     * Per-session file system sandboxes: the session's id to the sandbox that bounds
     * the paths the agent may read and write. Absent entry: the session is not
     * sandbox-backed, fail-closed.
     */
    private final ConcurrentHashMap<String, AcpFileSystemSandbox> sessionSandboxes = new ConcurrentHashMap<>();

    /** Consumers of session update notifications; a consumer lives until removed. */
    private final CopyOnWriteArrayList<Consumer<AcpSchema.SessionNotification>> sessionUpdateConsumers = new CopyOnWriteArrayList<>();

    /**
     * Answers permission requests, set with {@link #setPermissionHandler(Function)}.
     * When null (the default) every request is answered with a cancelled outcome.
     */
    private volatile Function<AcpSchema.RequestPermissionRequest, AcpSchema.RequestPermissionResponse> permissionHandler;

    AcpConnection(String launchConfigId, AcpClientTransport transport) {
        this.launchConfigId = launchConfigId;
        this.transport = transport;
    }

    /**
     * Starts the agent and performs the initialize exchange. Idempotent: a second call
     * on an already started (or failed) connection is a no-op. Blocks until the
     * connection is READY or FAILED.
     */
    public void start() {
        if (!startAttempted.compareAndSet(false, true)) {
            return;
        }
        if (!state.compareAndSet(State.NEW, State.STARTING)) {
            return;
        }
        AcpSyncClient builtClient = null;
        try {
            builtClient = buildClient();
            this.client = builtClient;
            AcpSchema.InitializeResponse initializeResponse = builtClient.initialize();
            this.agentCapabilities = builtClient.getAgentCapabilities();
            List<AcpSchema.AuthMethod> advertised = initializeResponse.authMethods();
            this.authMethods = advertised == null ? List.of() : List.copyOf(advertised);
            state.set(State.READY);
        } catch (Throwable e) {
            lastError.set(e);
            state.set(State.FAILED);
            logger.warn("ACP connection '{}' failed to start: {}", launchConfigId, e.toString(), e);
        }
    }

    /**
     * Builds the SDK client with the v1 capability set and the fail-closed handlers,
     * and connects the transport.
     */
    private AcpSyncClient buildClient() {
        AcpSchema.ClientCapabilities capabilities = AcpSchema.ClientCapabilities.builder()
                .fs(new AcpSchema.FileSystemCapability(Boolean.TRUE, Boolean.TRUE))
                .elicitation(AcpSchema.ElicitationCapabilities.formOnly())
                // auth.terminal: the client runs an agent's terminal-type auth
                // methods itself (the visible login flow re-runs the agent
                // binary interactively). Without this flag an agent offers
                // those methods to nobody.
                .auth(new AcpSchema.AuthCapabilities(Boolean.TRUE))
                .build();
        return AcpClient.sync(transport)
                .clientCapabilities(capabilities)
                .clientInfo(new AcpSchema.Implementation("jipipe", JIPipe.getJIPipeVersion(), "JIPipe"))
                .readTextFileHandler(this::handleReadTextFile)
                .writeTextFileHandler(this::handleWriteTextFile)
                .requestPermissionHandler(this::handleRequestPermission)
                .createElicitationHandler(this::handleCreateElicitation)
                .sessionUpdateHandler(this::multicastSessionUpdate)
                .build();
    }

    /**
     * Called by the manager when the connection's transport terminates on its own
     * (the agent process ended). Marks the connection FAILED with the cause so that
     * the next {@code connectionFor} call does not return a dead connection.
     *
     * @param cause the termination cause, or null when the peer simply disconnected
     */
    void markDied(Throwable cause) {
        Throwable error = cause != null ? cause
                : new IllegalStateException("ACP connection terminated unexpectedly");
        lastError.compareAndSet(null, error);
        State current = state.get();
        if (current == State.READY || current == State.STARTING) {
            state.set(State.FAILED);
        }
    }

    /**
     * Subscribes to the transport's termination signal. The callback runs once,
     * on the SDK's transport thread, when the transport can no longer deliver
     * messages (the agent process ended, or the connection failed to start).
     * Install before {@link #start()} so a fast process exit is not missed.
     *
     * @param onTerminated the callback; the cause, or null when the peer simply
     *                     disconnected
     */
    void onTransportTerminated(Consumer<Throwable> onTerminated) {
        if (this.terminationHandler == null) {
            this.terminationHandler = onTerminated;
        } else {
            this.terminationHandler = this.terminationHandler.andThen(onTerminated);
        }
        if (this.terminationSubscription == null && !closed.get()) {
            Disposable subscription = transport.awaitTermination().subscribe(v -> {
            }, error -> {
                Consumer<Throwable> handler = this.terminationHandler;
                if (handler != null) {
                    handler.accept(error);
                }
            }, () -> {
                Consumer<Throwable> handler = this.terminationHandler;
                if (handler != null) {
                    handler.accept(null);
                }
            });
            this.terminationSubscription = subscription;
        }
    }

    /**
     * Closes the connection and terminates the agent process. Idempotent: a second
     * call on an already closed connection is a no-op. Never throws.
     */
    public void close() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        // Drop the termination subscription first, so a close-triggered
        // termination signal cannot race this close. Disposable.dispose() is
        // idempotent, and the closed flag above keeps this path once-only.
        Disposable subscription = terminationSubscription;
        if (subscription != null) {
            terminationSubscription = null;
            subscription.dispose();
        }
        sessionPathGuards.clear();
        sessionSandboxes.clear();
        sessionUpdateConsumers.clear();
        State current = state.get();
        if (current != State.CLOSED && current != State.FAILED) {
            state.set(State.CLOSED);
        }
        try {
            if (client != null) {
                // Closing the client closes the session and the transport with it.
                client.close();
            } else {
                // The client was never built (startup failed before build); close
                // the transport directly, for example to end a half-started process.
                transport.close();
            }
        } catch (Throwable e) {
            logger.warn("Closing ACP connection '{}' failed: {}", launchConfigId, e.toString(), e);
        }
    }

    private AcpSchema.ReadTextFileResponse handleReadTextFile(AcpSchema.ReadTextFileRequest request) {
        try {
            String content = readTextFile(request.sessionId(), request.path(), request.line(), request.limit());
            return new AcpSchema.ReadTextFileResponse(content);
        } catch (SandboxViolationException e) {
            // The sandbox reports read I/O failures as violations too, so this
            // is the only failure the read path can surface.
            throw new AcpProtocolException(e.getCode(), e.getMessage());
        }
    }

    private AcpSchema.WriteTextFileResponse handleWriteTextFile(AcpSchema.WriteTextFileRequest request) {
        try {
            writeTextFile(request.sessionId(), request.path(), request.content());
            return new AcpSchema.WriteTextFileResponse();
        } catch (SandboxViolationException e) {
            throw new AcpProtocolException(e.getCode(), e.getMessage());
        } catch (IOException e) {
            // The sandbox allowed the path; this is a real I/O failure the
            // agent should see as an internal error, not an access violation.
            String detail = e.getMessage() == null ? e.toString() : e.getMessage();
            logger.warn("ACP fs write of '{}' failed: {}", request.path(), e.toString(), e);
            throw new AcpProtocolException(AcpErrorCodes.INTERNAL_ERROR, "Writing the file failed: " + detail);
        }
    }

    /**
     * The fs/read_text_file decision and execution, exposed package-private so
     * the wiring can be tested without a live agent. Throws
     * {@link SandboxViolationException} (mapped to {@code -32602}) when the
     * session has no sandbox registered, or when the guard or the sandbox
     * rejects the path; otherwise executes {@link AcpFileSystemSandbox#read}.
     */
    String readTextFile(String sessionId, String path, Integer line, Integer limit) {
        guardPath(sessionId, path);
        AcpFileSystemSandbox sandbox = sessionId == null ? null : sessionSandboxes.get(sessionId);
        if (sandbox == null) {
            throw new SandboxViolationException(
                    "File system access is not available for this session yet");
        }
        return sandbox.read(Path.of(path), line, limit);
    }

    /**
     * The fs/write_text_file decision and execution, exposed package-private so
     * the wiring can be tested without a live agent. Throws
     * {@link SandboxViolationException} (mapped to {@code -32602}) when the
     * session has no sandbox registered, or when the guard or the sandbox
     * rejects the path; otherwise executes {@link AcpFileSystemSandbox#write}.
     */
    void writeTextFile(String sessionId, String path, String content) throws IOException {
        guardPath(sessionId, path);
        AcpFileSystemSandbox sandbox = sessionId == null ? null : sessionSandboxes.get(sessionId);
        if (sandbox == null) {
            throw new SandboxViolationException(
                    "File system access is not available for this session yet");
        }
        sandbox.write(Path.of(path), content);
    }

    /**
     * Answers a permission request through the installed handler, or denies it when none
     * is installed. A handler that throws, or returns null, is answered with a cancelled
     * outcome as well, so a broken presenter can never allow a tool call.
     */
    private AcpSchema.RequestPermissionResponse handleRequestPermission(AcpSchema.RequestPermissionRequest request) {
        Function<AcpSchema.RequestPermissionRequest, AcpSchema.RequestPermissionResponse> handler = permissionHandler;
        if (handler == null) {
            return new AcpSchema.RequestPermissionResponse(new AcpSchema.PermissionCancelled());
        }
        try {
            AcpSchema.RequestPermissionResponse response = handler.apply(request);
            if (response == null) {
                return new AcpSchema.RequestPermissionResponse(new AcpSchema.PermissionCancelled());
            }
            return response;
        } catch (Throwable e) {
            logger.warn("Permission handler for connection '{}' failed, denying: {}", launchConfigId, e.toString(), e);
            return new AcpSchema.RequestPermissionResponse(new AcpSchema.PermissionCancelled());
        }
    }

    /**
     * The elicitation handler installed by the connection manager (the
     * bridge's {@code handle} method), or null (then every request is
     * answered cancelled, fail-closed).
     */
    private volatile Function<AcpSchema.CreateElicitationRequest, AcpSchema.CreateElicitationResponse> elicitationHandler;

    /**
     * Installs the handler that answers {@code elicitation/create}. Pass null
     * to go back to the default safe cancel.
     *
     * @param handler the elicitation handler, or null
     */
    public void setElicitationHandler(
            Function<AcpSchema.CreateElicitationRequest, AcpSchema.CreateElicitationResponse> handler) {
        this.elicitationHandler = handler;
    }

    /**
     * Answers an elicitation request through the installed bridge. Fail-closed
     * everywhere: no bridge, a null bridge answer, or a bridge failure is
     * answered {@code cancel} - never {@code decline}, which on the wire means
     * the user explicitly said no, and never an exception, which the SDK would
     * turn into a protocol error instead of the fail-closed answer.
     */
    private AcpSchema.CreateElicitationResponse handleCreateElicitation(AcpSchema.CreateElicitationRequest request) {
        Function<AcpSchema.CreateElicitationRequest, AcpSchema.CreateElicitationResponse> handler = elicitationHandler;
        if (handler == null) {
            return AcpElicitationBridge.cancelled();
        }
        try {
            AcpSchema.CreateElicitationResponse response = handler.apply(request);
            return response != null ? response : AcpElicitationBridge.cancelled();
        } catch (Throwable e) {
            logger.warn("Elicitation handler for connection '{}' failed, cancelling: {}",
                    launchConfigId, e.toString(), e);
            return AcpElicitationBridge.cancelled();
        }
    }

    /**
     * Test seam: runs the elicitation handler directly, without a started
     * connection, so the wiring is verifiable without a live agent process.
     *
     * @param request the request to route
     * @return the response the installed bridge produced
     */
    AcpSchema.CreateElicitationResponse handleElicitationForTest(AcpSchema.CreateElicitationRequest request) {
        return handleCreateElicitation(request);
    }

    private void multicastSessionUpdate(AcpSchema.SessionNotification notification) {
        for (Consumer<AcpSchema.SessionNotification> consumer : sessionUpdateConsumers) {
            try {
                consumer.accept(notification);
            } catch (Throwable e) {
                logger.warn("Session update consumer on connection '{}' failed: {}", launchConfigId, e.toString(), e);
            }
        }
    }

    /**
     * Fail-closed path check: the request's session must have a registered guard, and the
     * guard must allow the path. Otherwise the request is answered -32602.
     */
    private void guardPath(String sessionId, String path) {
        Predicate<String> guard = sessionId == null ? null : sessionPathGuards.get(sessionId);
        if (guard == null || !guard.test(path)) {
            throw new AcpProtocolException(AcpErrorCodes.INVALID_PARAMS,
                    "File path is not allowed for this session");
        }
    }

    /**
     * Installs the path guard for one session, called by the session manager once it
     * knows the session's root set (the sandbox of task 3 will supply the predicate).
     *
     * @param sessionId     the ACP session id
     * @param isAllowedPath the predicate that decides whether a file path may be served
     */
    public void registerSessionPathGuard(String sessionId, Predicate<String> isAllowedPath) {
        if (sessionId == null || isAllowedPath == null) {
            return;
        }
        sessionPathGuards.put(sessionId, isAllowedPath);
    }

    /**
     * Registers the file system sandbox for one session, called by the session
     * manager (task 7) once it knows the session's root set (the record's
     * working directory plus its additional directories). Storing the sandbox
     * also installs {@code sandbox::isAllowed} as the session's path guard, so
     * the {@code fs/*} handlers are immediately fail-closed and then serve
     * exactly the paths the sandbox allows. Replaces a previous sandbox for
     * the same session.
     *
     * @param sessionId the ACP session id
     * @param sandbox   the sandbox that bounds the session's file access
     */
    public void registerSessionSandbox(String sessionId, AcpFileSystemSandbox sandbox) {
        if (sessionId == null || sandbox == null) {
            return;
        }
        sessionSandboxes.put(sessionId, sandbox);
        registerSessionPathGuard(sessionId, sandbox::isAllowed);
    }

    /**
     * Removes a session's path guard and sandbox and its registration from the
     * manager's view.
     *
     * @param sessionId the ACP session id
     */
    public void unregisterSession(String sessionId) {
        sessionPathGuards.remove(sessionId);
        sessionSandboxes.remove(sessionId);
    }

    /**
     * Adds a consumer of {@code session/update} notifications. The consumer is called
     * on the SDK's handler thread, in arrival order, and is kept until removed with
     * {@link #removeSessionUpdateConsumer(Consumer)} or the connection closes. A
     * consumer that throws is logged, and it is kept for the next notification:
     * silently dropping it would hide a persistent error.
     *
     * @param consumer the consumer to add
     */
    public void onSessionUpdate(Consumer<AcpSchema.SessionNotification> consumer) {
        if (consumer != null) {
            sessionUpdateConsumers.addIfAbsent(consumer);
        }
    }

    /**
     * Removes a consumer previously added with {@link #onSessionUpdate(Consumer)}.
     *
     * @param consumer the consumer to remove
     * @return whether the consumer was present
     */
    public boolean removeSessionUpdateConsumer(Consumer<AcpSchema.SessionNotification> consumer) {
        return sessionUpdateConsumers.remove(consumer);
    }

    /**
     * Installs the handler that answers {@code session/request_permission}. Pass null
     * to go back to the default safe deny.
     *
     * @param handler the permission handler, or null
     */
    public void setPermissionHandler(Function<AcpSchema.RequestPermissionRequest, AcpSchema.RequestPermissionResponse> handler) {
        this.permissionHandler = handler;
    }

    public String getLaunchConfigId() {
        return launchConfigId;
    }

    public State getState() {
        return state.get();
    }

    public Throwable getLastError() {
        return lastError.get();
    }

    /**
     * Whether the agent said it can replay stored sessions ({@code loadSession}).
     * False until the connection is READY.
     */
    public boolean supportsLoadSession() {
        NegotiatedCapabilities caps = agentCapabilities;
        return caps != null && caps.supportsLoadSession();
    }

    /**
     * Whether the agent said it can reattach to running sessions ({@code resumeSession}).
     * False until the connection is READY.
     */
    public boolean supportsResume() {
        NegotiatedCapabilities caps = agentCapabilities;
        return caps != null && caps.supportsResumeSession();
    }

    /**
     * Whether the agent said it serves {@code session/close} (the
     * {@code sessionCapabilities.close} capability). The session manager (task 7)
     * sends {@code session/close} on close only when this is true. False until
     * the connection is READY.
     */
    public boolean supportsCloseSession() {
        NegotiatedCapabilities caps = agentCapabilities;
        return caps != null && caps.supportsCloseSession();
    }

    /**
     * Whether the agent said it can connect to MCP servers over HTTP.
     * False until the connection is READY.
     */
    public boolean supportsMcpHttp() {
        NegotiatedCapabilities caps = agentCapabilities;
        return caps != null && caps.supportsMcpHttp();
    }

    /**
     * Whether the agent said it can connect to MCP servers over SSE.
     * False until the connection is READY.
     */
    public boolean supportsMcpSse() {
        NegotiatedCapabilities caps = agentCapabilities;
        return caps != null && caps.supportsMcpSse();
    }

    /**
     * Whether the agent said it accepts embedded context content blocks in prompts.
     * False until the connection is READY.
     */
    public boolean supportsEmbeddedContext() {
        NegotiatedCapabilities caps = agentCapabilities;
        return caps != null && caps.supportsEmbeddedContext();
    }

    /**
     * The auth methods the agent advertised in its initialize answer (the
     * ways a client can log in): {@link AcpSchema.AuthMethodAgent} methods
     * run through {@code session/authenticate}, {@link
     * AcpSchema.AuthMethodTerminal} methods by re-running the agent binary
     * interactively. Never null; empty until the connection is READY or when
     * the agent advertised none.
     */
    public List<AcpSchema.AuthMethod> getAuthMethods() {
        return authMethods;
    }

    /**
     * The SDK client, available once the connection is READY; null before then.
     * Session management (task 7) drives the protocol through it.
     */
    public AcpSyncClient getClient() {
        return client;
    }

    /**
     * Lifecycle state of an {@link AcpConnection}.
     */
    public enum State {
        /** Not started. */
        NEW,
        /** Agent process is being spawned and the protocol is being initialized. */
        STARTING,
        /** Connection established; sessions can be created. */
        READY,
        /** Startup failed, or the agent process ended; the connection must not be reused. */
        FAILED,
        /** Stopped and released; the connection must not be reused. */
        CLOSED
    }
}
