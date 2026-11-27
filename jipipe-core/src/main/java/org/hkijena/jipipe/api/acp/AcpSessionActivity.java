package org.hkijena.jipipe.api.acp;

/**
 * One row of the {@link AcpSessionManager#activitySnapshot(Set)}: what one
 * open ACP session record is doing at snapshot time. A read-only copy of the
 * manager's volatile per-record state, safe to build on the event dispatch
 * thread and render from there.
 *
 * @param recordId       JIPipe's stable session id of the record
 * @param agentName      the display name of the agent that runs the session
 *                       (falls back to {@code "agent"} when the launch config
 *                       or its name is unavailable)
 * @param state          the record's activity state, already upgraded to
 *                       {@link AcpSessionActivityState#AWAITING_PERMISSION}
 *                       when the record has a pending permission ask
 * @param toolName       the last tool name the record's transcript carried
 *                       while the turn was working, or null when there is
 *                       none (reported for the WORKING state)
 * @param lastActivityMs the epoch milliseconds of the record's most recent
 *                       transcript entry, or 0 when it has none yet
 */
public record AcpSessionActivity(String recordId, String agentName, AcpSessionActivityState state,
                                 String toolName, long lastActivityMs) {
}
