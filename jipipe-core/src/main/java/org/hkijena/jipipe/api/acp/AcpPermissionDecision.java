package org.hkijena.jipipe.api.acp;

import com.agentclientprotocol.sdk.spec.AcpSchema;

/**
 * Maps an ACP permission decision onto JIPipe's remembered-decision handling.
 * <p>
 * ACP asks the user per tool call and offers options; the "always" options
 * ({@code allow_always}, {@code reject_always}) tell the agent to remember the
 * choice. JIPipe mirrors those two kinds into its own permission state so the
 * user is not asked again (the presenter bridge of task 13 does the mirroring;
 * this class only decides which kinds count as "remembered").
 * <p>
 * A "reject always" writes back for the same reason an "allow always" does:
 * it persists the user's standing rejection, so the presenter is not asked
 * about the same tool call again. That is the semantic of this method, not a
 * JIPipe settings write.
 */
public final class AcpPermissionDecision {
    private AcpPermissionDecision() {
        // Utility class - no instantiation.
    }

    /**
     * Whether the given permission option kind is a "remembered" decision
     * that JIPipe writes back into its own permission state. True exactly for
     * {@code allow_always} and {@code reject_always}; false for the once kinds
     * and for {@code null} (fail-closed: an unknown or missing kind is never
     * treated as a standing decision).
     *
     * @param kind the kind the user chose, or null
     * @return true for {@code allow_always} and {@code reject_always}
     */
    public static boolean allowAlwaysWritesBack(AcpSchema.PermissionOptionKind kind) {
        if (kind == null) {
            return false;
        }
        // Compare on the wire value, not object identity: a kind may arrive as a
        // freshly constructed instance, and the SDK's own idiom is value comparison.
        String value = kind.value();
        return "allow_always".equals(value) || "reject_always".equals(value);
    }
}
