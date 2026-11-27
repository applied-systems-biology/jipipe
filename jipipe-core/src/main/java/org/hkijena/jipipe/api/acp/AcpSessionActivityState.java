package org.hkijena.jipipe.api.acp;

/**
 * What an open ACP session is doing right now, per
 * {@link AcpSessionManager#activitySnapshot(Set)}. The state is a momentary
 * read of the manager's per-record activity: the UI repaints its status line
 * from a fresh snapshot on a timer, so the constant names are display
 * vocabulary, not a persisted contract.
 */
public enum AcpSessionActivityState {
    /** The record's open (restore ladder) is still running. */
    OPENING,
    /** A prompt turn is in flight. */
    WORKING,
    /** The agent is waiting for a permission answer the user has not given yet. */
    AWAITING_PERMISSION,
    /** The session is open but quiet: no turn, no open, no pending ask. */
    IDLE
}
