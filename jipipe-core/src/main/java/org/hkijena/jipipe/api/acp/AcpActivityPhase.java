package org.hkijena.jipipe.api.acp;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.concurrent.atomic.AtomicInteger;

/**
 * The engine-wide ACP activity phase: a global counter of in-flight prompt
 * turns. {@code true} while at least one prompt turn of any session on any
 * connection is running, so the UI can show a single "agent is working"
 * indicator without wiring per-session state.
 * <p>
 * <b>Global singleton (intentional).</b> The indicator is one per engine, so
 * the counter is a static. Test isolation relies on surefire's sequential
 * default (tests do not run in parallel within a module): every test that
 * enters the phase must exit it (the call sites wrap the prompt in
 * try/finally, see {@link AcpSessionManager.AcpSession#sendPrompt}).
 * <p>
 * <b>Threading.</b> enter/exit happen on the background threads that run
 * prompt turns (the per-workbench "ACP client" executor); the counter is an
 * {@link AtomicInteger}, so no synchronization is needed beyond the atomic
 * update. {@link #exit()} guards against going below zero: a leaked exit is a
 * bug, but it must not drive the counter negative (which would make a later
 * enter read as inactive); it floors at 0 and logs a warning.
 * <p>
 * Engine-level (no Swing): pure counter logic, unit-testable.
 */
public final class AcpActivityPhase {

    private static final Logger logger = LoggerFactory.getLogger(AcpActivityPhase.class);

    /** The number of prompt turns currently in flight (>= 0, floored on exit). */
    private static final AtomicInteger IN_FLIGHT = new AtomicInteger(0);

    private AcpActivityPhase() {
        // Utility class - no instantiation.
    }

    /**
     * Marks one prompt turn as started. Paired with exactly one
     * {@link #exit()} (the call sites wrap the prompt in try/finally, so an
     * exception cannot leak the enter).
     */
    public static void enter() {
        IN_FLIGHT.incrementAndGet();
    }

    /**
     * Marks one prompt turn as finished. Floors at 0 when more exits than
     * enters occur (a leaked exit is a bug, logged; it must not make the
     * counter negative and thereby mask the next enter).
     */
    public static void exit() {
        // Advisory leak detection on a pre-update read (a microscopic race can
        // miss or duplicate the warning; the counter itself is what matters).
        // The floor is atomic: updateAndGet can never go below 0, so a leaked
        // exit racing a real enter cannot floor over a live counter.
        if (IN_FLIGHT.get() <= 0) {
            logger.warn("AcpActivityPhase.exit() was called without a matching enter(); "
                    + "the counter floored at 0 (a leaked exit is a bug)");
        }
        IN_FLIGHT.updateAndGet(value -> Math.max(0, value - 1));
    }

    /**
     * @return true while at least one prompt turn is in flight
     */
    public static boolean isActive() {
        return IN_FLIGHT.get() > 0;
    }

    /**
     * @return the current number of in-flight prompt turns (for tests and
     *         diagnostics; never a control value)
     */
    public static int depth() {
        return IN_FLIGHT.get();
    }
}
