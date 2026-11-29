package org.hkijena.jipipe.api.acp;

/**
 * The outcome of a restore-ladder attempt for one session, as decided by the
 * session manager (task 7): which rung was taken ({@code mode}) and the key of
 * the badge the UI should show for it ({@code badgeKey}).
 * <p>
 * The modes are {@code "native"} (the agent loaded the session),
 * {@code "reinject"} (a fresh session was primed with the transcript), and
 * {@code "fresh"} (no transcript to restore, a clean start). The badge keys are
 * stable strings the AI panel (task 13) resolves to a display label.
 *
 * @param mode     which rung was taken: {@code "native"}, {@code "reinject"}, or {@code "fresh"}
 * @param badgeKey the key of the UI badge for this outcome
 */
public record AcpRestoreResult(String mode, String badgeKey) {

    /** The mode for a native load: the agent still has the session. */
    public static final String MODE_NATIVE = "native";

    /** The mode for transcript re-injection into a fresh session. */
    public static final String MODE_REINJECT = "reinject";

    /** The mode for a clean start with nothing to restore. */
    public static final String MODE_FRESH = "fresh";

    /** The badge key shown when the session loaded natively. */
    public static final String BADGE_NATIVE = "ai.badge.restored.native";

    /** The badge key shown when the transcript was re-injected. */
    public static final String BADGE_REINJECTED = "ai.badge.restored.reinjected";

    /** The badge key shown for a fresh start. */
    public static final String BADGE_FRESH = "ai.badge.restored.fresh";

    /** A restore that loaded the session natively. */
    public static AcpRestoreResult nativeResult() {
        return new AcpRestoreResult(MODE_NATIVE, BADGE_NATIVE);
    }

    /** A restore that re-injected the transcript into a fresh session. */
    public static AcpRestoreResult reinjectResult() {
        return new AcpRestoreResult(MODE_REINJECT, BADGE_REINJECTED);
    }

    /** A fresh start with nothing to restore. */
    public static AcpRestoreResult freshResult() {
        return new AcpRestoreResult(MODE_FRESH, BADGE_FRESH);
    }
}
