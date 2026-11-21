package org.hkijena.jipipe.api.acp;

/**
 * A running ACP agent connection: one spawned agent process and the ACP
 * session state on top of it.
 * <p>
 * This is the minimal lifecycle contract for this task; the connection manager
 * (task 2) finalizes the interface with session management and update
 * dispatch. State transitions: {@link State#NEW} -> {@link State#STARTING} ->
 * {@link State#READY} -> {@link State#CLOSED}, with {@link State#FAILED}
 * reachable from STARTING.
 */
public interface AcpEngine {
    /**
     * Starts the agent process and establishes the connection.
     * Blocks until the engine is {@link State#READY} or
     * {@link State#FAILED}.
     */
    void start();

    /**
     * Closes the connection and terminates the agent process.
     * Idempotent: a second call on an already closed engine is a no-op.
     */
    void stop();

    /**
     * @return the current engine state
     */
    AcpEngine.State getState();

    /**
     * Lifecycle state of an {@link AcpEngine}.
     */
    enum State {
        /** Not started. */
        NEW,
        /** Agent process is being spawned and the protocol is being initialized. */
        STARTING,
        /** Connection established; sessions can be created. */
        READY,
        /** Startup or connection failed; the engine must not be reused. */
        FAILED,
        /** Stopped and released; the engine must not be reused. */
        CLOSED
    }
}
