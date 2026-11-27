package org.hkijena.jipipe.api.acp;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/**
 * Owns the ACP connections of a JIPipe run: exactly one shared
 * {@link AcpConnection} per launch config, lazily started on the first
 * {@link #connectionFor(AcpLaunchConfig)} call and reused for every session
 * that uses the same agent.
 * <p>
 * Behaviours the callers rely on:
 * <ul>
 * <li>One connection per launch config id: concurrent {@code connectionFor}
 * calls for the same config get the same connection, including calls that
 * arrive while the first is still starting.</li>
 * <li>No retry storm: a failed startup is cached as FAILED and returned as
 * is, until {@link #remove(String)} or {@link #shutdownAll()} drops it.</li>
 * <li>Dead connections are evicted: when the agent process ends on its own,
 * the connection is marked FAILED, closed, removed from the map, and handed
 * to the {@link #onConnectionDied(Consumer) listeners}; the next
 * {@code connectionFor} call starts a fresh one.</li>
 * <li>Connection failures do not throw: a broken agent yields a FAILED
 * connection whose {@link AcpConnection#getLastError()} explains why. Only
 * a missing config or config id is a programmer error
 * ({@link IllegalArgumentException}), and an environment failure such as a
 * missing SDK JSON mapper module may still throw from transport creation.</li>
 * <li>{@link #restart(String)} deliberately replaces one connection (the
 * reconnect leg of a terminal-type agent login): the old connection is closed
 * and announced through the died listeners, a fresh one is started from the
 * remembered launch config.</li>
 * </ul>
 * <p>
 * Note: a caller that finds another thread still creating the connection
 * waits for the map entry, not for the finished start, so the wait usually
 * ends while the connection is still STARTING. The winner, however, blocks
 * for the whole start, which can take as long as the agent's startup plus
 * the SDK's request timeout (60 seconds by default). Call
 * {@code connectionFor} from a background thread, not the event dispatch
 * thread.
 * <p>
 * The manager is not a JIPipe plugin: the ACP plugin owns one instance for
 * the lifetime of the application and hands it to the session manager.
 */
public class AcpConnectionManager {
    private static final Logger logger = LoggerFactory.getLogger(AcpConnectionManager.class);

    /** launchConfigId -> the shared connection. */
    private final ConcurrentHashMap<String, AcpConnection> connections = new ConcurrentHashMap<>();

    /**
     * launchConfigId -> the launch config the connection was created from.
     * Remembers every config once a connection was created (or registered)
     * for it, so {@link #restart(String)} can rebuild the connection without
     * the caller handing the config back. The configs are resolved and
     * immutable once built, so a memoized entry stays valid.
     */
    private final ConcurrentHashMap<String, AcpLaunchConfig> launchConfigs = new ConcurrentHashMap<>();

    /**
     * launchConfigId -> a creation lock. A caller that wins the
     * compareAndSet is the one that creates the connection; losers wait for
     * its entry. The lock is removed again when the winner is done (created
     * or failed to create), so a loser that outlived a failed winner simply
     * wins the next round.
     */
    private final ConcurrentHashMap<String, AtomicBoolean> creationLocks = new ConcurrentHashMap<>();

    /** Consumers called when a connection died on its own, on the SDK's termination thread. */
    private final CopyOnWriteArrayList<Consumer<AcpConnection>> diedListeners = new CopyOnWriteArrayList<>();

    /** Set by {@link #shutdownAll()}; connections created after it are closed at once. */
    private final AtomicBoolean shutdown = new AtomicBoolean(false);

    /**
     * The current permission presenter, read at connection-create and at
     * {@link #setPermissionPresenter} time. Volatile so a create racing a set
     * sees one or the other consistently (never a torn reference).
     */
    private volatile AcpPermissionPresenter permissionPresenter;

    /** The elicitation presenter of this manager, or null (fail-closed cancel). */
    private volatile AcpElicitationPresenter elicitationPresenter;

    /** The current bridge, derived from {@link #permissionPresenter}. */
    private final AtomicReference<AcpPermissionBridge> permissionBridge = new AtomicReference<>();

    /** The elicitation bridge derived from the presenter, or null. */
    private final AtomicReference<AcpElicitationBridge> elicitationBridge = new AtomicReference<>();

    /**
     * Returns the shared connection for the launch config, starting it if needed.
     * The same connection is returned for every call with the same config id,
     * including calls that arrive while the first is still starting. A failed
     * connection is returned as is (state FAILED, error cached) rather than
     * retried; drop it with {@link #remove(String)} to try again.
     *
     * @param config the launch config, with a non-null id and command
     * @return the shared connection, never null
     * @throws IllegalArgumentException if the config, its id, or its command is missing
     */
    public AcpConnection connectionFor(AcpLaunchConfig config) {
        if (config == null) {
            throw new IllegalArgumentException("Config must not be null");
        }
        String id = config.getId();
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("Config id must not be null or blank");
        }
        while (true) {
            AcpConnection existing = connections.get(id);
            if (existing != null) {
                return existing;
            }
            AtomicBoolean lock = creationLocks.computeIfAbsent(id, k -> new AtomicBoolean());
            if (lock.compareAndSet(false, true)) {
                try {
                    existing = connections.get(id);
                    if (existing != null) {
                        return existing;
                    }
                    AcpConnection created = new AcpConnection(id, AcpTransportFactory.create(config));
                    launchConfigs.put(id, config);
                    subscribeToTermination(created);
                    installPermissionHandler(created);
                    installElicitationHandler(created);
                    // Publish before starting: concurrent callers must observe
                    // this same instance, not create a second one.
                    connections.put(id, created);
                    if (shutdown.get()) {
                        // Shutdown raced us: close at once, keep the cached
                        // FAILED connection like any other failure.
                        created.close();
                    } else {
                        created.start();
                    }
                    return created;
                } finally {
                    creationLocks.remove(id, lock);
                }
            }
            // Someone else is creating this id; wait for its entry.
            waitForEntry(id);
        }
    }

    /**
     * Waits until the creating caller has published its connection, or until
     * it gave up (failed to create and released the lock). Bounded so a wedged
     * winner cannot hold a loser forever; when the bound passes the outer
     * loop simply retries the create.
     */
    private void waitForEntry(String id) {
        long deadline = System.currentTimeMillis() + 30_000L;
        while (connections.get(id) == null) {
            if (creationLocks.get(id) == null) {
                return;
            }
            if (System.currentTimeMillis() > deadline) {
                logger.warn("Waiting for ACP connection '{}' outlived the wait bound; retrying the create", id);
                return;
            }
            try {
                Thread.sleep(1);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    /**
     * Registers an already-started connection under its config id without
     * starting it. Test seam and re-registration path: the in-memory tests
     * build a connection around a mock agent and hand it over instead of
     * spawning a process, and a caller that reopens a config after
     * {@link #remove(String)} can restore a connection it still holds. The
     * connection is used as is; its lifecycle (start, close) is not touched.
     * The same termination subscription the normal path installs is added, so
     * a connection registered through the seam also gets the died handler.
     *
     * @param config     the launch config the connection belongs to, with a
     *                   non-null, non-blank id
     * @param connection the started connection to cache
     * @throws IllegalArgumentException if the config or its id is null or blank
     * @throws IllegalStateException if the config id already has a cached
     *                               connection (it is not silently replaced)
     */
    public void registerExisting(AcpLaunchConfig config, AcpConnection connection) {
        if (config == null) {
            throw new IllegalArgumentException("Config must not be null");
        }
        if (connection == null) {
            throw new IllegalArgumentException("Connection must not be null");
        }
        String id = config.getId();
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("Config id must not be null or blank");
        }
        AcpConnection previous = connections.putIfAbsent(id, connection);
        if (previous != null) {
            throw new IllegalStateException(
                    "A connection for " + id + " is already registered; remove it first");
        }
        launchConfigs.put(id, config);
        subscribeToTermination(connection);
        installPermissionHandler(connection);
        installElicitationHandler(connection);
    }

    /**
     * Installs the presenter that answers {@code session/request_permission}
     * prompts on the agent's behalf: the bridged handler is wired into every
     * connection created from then on AND into every already-live connection
     * at set time (iterated and {@link AcpConnection#setPermissionHandler}
     * called on each). Pass {@code null} to revert to the SDK's default safe
     * deny ({@code PermissionCancelled} for every request), as when no
     * presenter is installed.
     * <p>
     * The presenter is async (it presents on the event dispatch thread and
     * reports the user's choice later); the {@link AcpPermissionBridge} turns
     * that into the SDK's synchronous handler, bounded at 300 s.
     *
     * @param presenter the presenter, or null for the fail-closed default
     */
    public void setPermissionPresenter(AcpPermissionPresenter presenter) {
        this.permissionPresenter = presenter;
        AcpPermissionBridge bridge = presenter == null ? null : new AcpPermissionBridge(presenter);
        this.permissionBridge.set(bridge);
        for (AcpConnection connection : List.copyOf(connections.values())) {
            installPermissionHandler(connection);
        }
    }

    /**
     * Installs the presenter that answers {@code elicitation/create} requests
     * on the user's behalf: the bridged handler is wired into every connection
     * created from then on AND into every already-live connection at set time
     * (iterated and {@link AcpConnection#setElicitationHandler} called on
     * each). Pass {@code null} to revert to the fail-closed default
     * ({@code cancel} for every request), as when no presenter is installed.
     * <p>
     * The presenter is async (it presents on the event dispatch thread and
     * reports the user's answer later); the {@link AcpElicitationBridge} turns
     * that into the SDK's synchronous handler, bounded at 300 s.
     *
     * @param presenter the presenter, or null for the fail-closed default
     */
    public void setElicitationPresenter(AcpElicitationPresenter presenter) {
        this.elicitationPresenter = presenter;
        AcpElicitationBridge bridge = presenter == null ? null : new AcpElicitationBridge(presenter);
        this.elicitationBridge.set(bridge);
        for (AcpConnection connection : List.copyOf(connections.values())) {
            installElicitationHandler(connection);
        }
    }

    /**
     * Answers every pending permission ask of one session with
     * {@code PermissionCancelled}. Forwards to the installed presenter's
     * {@link AcpPermissionPresenter#cancelAll}; a no-op when no presenter is
     * installed. Called by the session manager when a session closes (user
     * close, cancel, or the connection died), because the protocol requires a
     * cancelled turn's pending permission requests to be answered cancelled -
     * without this the blocked bridge handler would wait out its full 300 s
     * bound.
     *
     * @param sessionId the ACP session whose pending asks are cancelled
     */
    public void cancelAsks(String sessionId) {
        AcpPermissionPresenter presenter = this.permissionPresenter;
        if (presenter != null && sessionId != null) {
            presenter.cancelAll(sessionId);
        }
        // The same protocol rule covers pending elicitations: a session whose
        // turn is gone cannot answer them either, so they are released here
        // too (the session manager calls this on every close/cancel/death
        // path).
        cancelElicitations(sessionId);
    }

    /**
     * Wires the current permission bridge into one connection, or reverts it
     * to the SDK's default safe deny when no presenter is installed. Called at
     * connection creation and whenever the presenter is set.
     */
    private void installPermissionHandler(AcpConnection connection) {
        AcpPermissionBridge bridge = permissionBridge.get();
        if (bridge == null) {
            connection.setPermissionHandler(null);
        } else {
            connection.setPermissionHandler(bridge::handle);
        }
    }

    /**
     * Wires the current elicitation bridge into one connection, or reverts it
     * to the SDK's default safe cancel when no presenter is installed. Called
     * at connection creation and whenever the presenter is set.
     */
    private void installElicitationHandler(AcpConnection connection) {
        AcpElicitationBridge bridge = elicitationBridge.get();
        if (bridge == null) {
            connection.setElicitationHandler(null);
        } else {
            connection.setElicitationHandler(bridge::handle);
        }
    }

    /**
     * Answers every pending elicitation of one session with {@code cancel}.
     * Forwards to the installed presenter's
     * {@link AcpElicitationPresenter#cancelAll}; a no-op when no presenter is
     * installed. Called from {@link #cancelAsks} (the session manager's
     * close/cancel/death path), because a session whose turn is gone cannot
     * answer its pending questions either.
     *
     * @param sessionId the ACP session whose pending elicitations are cancelled
     */
    public void cancelElicitations(String sessionId) {
        AcpElicitationPresenter presenter = this.elicitationPresenter;
        if (presenter != null && sessionId != null) {
            presenter.cancelAll(sessionId);
        }
    }

    /**
     * Removes the cached connection for a launch config so that the next
     * {@code connectionFor} starts a fresh one. It is a pure map operation
     * and does not close the connection: callers close the process through
     * {@link AcpConnection#close()} when it is still running (the died
     * handler does this, and so must a deliberate drop).
     *
     * @param launchConfigId the config id to drop
     */
    public void remove(String launchConfigId) {
        AcpConnection removed = connections.remove(launchConfigId);
        if (removed != null) {
            logger.debug("ACP connection '{}' removed from the manager", launchConfigId);
        }
    }

    /**
     * Reconnects one agent: closes and evicts the cached connection and
     * creates and starts a fresh one through the remembered launch config.
     * The reconnect leg of a terminal-type login (the agent binary was run
     * interactively outside the connection, and the protocol requires the
     * client to connect and initialize again afterwards).
     * <p>
     * Other live sessions on the same agent receive the standard
     * connection-death handling: the closed connection is announced through
     * the died listeners, so the session manager closes every handle bound to
     * it and appends the usual "Agent connection ended" notice to its
     * records. Those sessions must be re-opened (or re-authenticated) after
     * the login; the fresh connection serves the next open.
     * <p>
     * Blocking (it runs the full connection start, bounded by the agent's
     * startup plus the SDK's request timeout): call it from a background
     * thread, never the event dispatch thread.
     *
     * @param launchConfigId the config id whose connection is replaced
     * @return the fresh, started connection
     * @throws IllegalArgumentException when no launch config is known for the
     *                                  id (no connection was ever created for
     *                                  it on this manager)
     */
    public AcpConnection restart(String launchConfigId) {
        AcpLaunchConfig config = launchConfigs.get(launchConfigId);
        if (config == null) {
            throw new IllegalArgumentException("No launch config is known for id " + launchConfigId);
        }
        AcpConnection previous = connections.remove(launchConfigId);
        if (previous != null) {
            AcpConnection.State before = previous.getState();
            boolean wasAlive = before == AcpConnection.State.STARTING || before == AcpConnection.State.READY;
            previous.close();
            if (wasAlive) {
                // The same fan-out a self-terminated connection gets: the
                // session manager tears down the handles bound to the old
                // connection and tells their records.
                fireConnectionDied(previous);
            }
        }
        return connectionFor(config);
    }

    /**
     * A read-only snapshot of the live connections: one
     * {@link LiveConnection} (config id + state) per cached connection, in
     * map order. A copy, not a live view: a concurrent create/remove between
     * the snapshot and its use is harmless (the monitor page re-queries).
     * Intended for display (the AI monitor's ACP section), not for control.
     *
     * @return the snapshot, never null (empty when no connection is cached)
     */
    public List<LiveConnection> liveConnections() {
        List<LiveConnection> snapshot = new java.util.ArrayList<>(connections.size());
        for (java.util.Map.Entry<String, AcpConnection> entry : connections.entrySet()) {
            snapshot.add(new LiveConnection(entry.getKey(), entry.getValue().getState()));
        }
        return snapshot;
    }

    /**
     * One row of {@link #liveConnections()}: the launch config id and the
     * connection's current lifecycle state at snapshot time.
     *
     * @param configId the launch config id the connection is cached under
     * @param state    the connection's state at snapshot time
     */
    public record LiveConnection(String configId, AcpConnection.State state) {
    }

    /**
     * Closes every connection and forgets them. After this call the manager is
     * done: further {@code connectionFor} calls close what they create at once
     * and return it closed. Idempotent and thread-safe.
     */
    public void shutdownAll() {
        shutdown.set(true);
        List<AcpConnection> all = List.copyOf(connections.values());
        connections.clear();
        for (AcpConnection connection : all) {
            try {
                connection.close();
            } catch (Throwable e) {
                logger.warn("Shutdown of ACP connection '{}' failed: {}",
                        connection.getLaunchConfigId(), e.toString(), e);
            }
        }
    }

    /**
     * Registers a consumer called with a connection when it died on its own
     * (the agent process ended). The consumer runs on the SDK's transport
     * termination thread: it must not block and must not call back into
     * {@code connectionFor} from it. Any work it triggers on that thread
     * inherits the constraint, for example the session manager fanning a
     * died-connection {@code NOTICE} out to its panel consumers, consistent
     * with the live-update thread those same consumers run on.
     *
     * @param listener the listener
     */
    public void onConnectionDied(Consumer<AcpConnection> listener) {
        if (listener != null) {
            diedListeners.addIfAbsent(listener);
        }
    }

    /**
     * Wires the transport termination signal of one connection to the died
     * handling: mark it failed, evict it, and notify the listeners. Called
     * before the connection starts, so a very fast process exit is not missed.
     */
    private void subscribeToTermination(AcpConnection connection) {
        connection.onTransportTerminated(cause -> {
            AcpConnection.State before = connection.getState();
            boolean wasAlive = before == AcpConnection.State.STARTING || before == AcpConnection.State.READY;
            if (!wasAlive) {
                // The connection was already failed (start() recorded the cause)
                // or closed by us: nothing to evict, the entry stays cached
                // until an explicit remove.
                return;
            }
            connection.markDied(cause);
            remove(connection.getLaunchConfigId());
            // The process is gone, but only closeGracefully() releases the
            // transport's scheduler threads: close here, or every agent flap
            // leaks them. Safe: stop() on an already-exited process returns
            // at once, and close() is once-only.
            connection.close();
            fireConnectionDied(connection);
        });
    }

    /**
     * Runs the died listeners for one connection. Shared by the transport
     * termination path and {@link #restart(String)} (a deliberate reconnect
     * announces the old connection the same way). A listener that throws is
     * logged and kept.
     */
    private void fireConnectionDied(AcpConnection connection) {
        for (Consumer<AcpConnection> listener : diedListeners) {
            try {
                listener.accept(connection);
            } catch (Throwable e) {
                logger.warn("Connection died listener for '{}' failed: {}",
                        connection.getLaunchConfigId(), e.toString(), e);
            }
        }
    }
}
