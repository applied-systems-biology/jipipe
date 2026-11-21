package org.hkijena.jipipe.api.acp;

import com.agentclientprotocol.sdk.spec.AcpSchema;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class AcpPermissionMappingTest {

    @Test
    void allowAlwaysWritesBack() {
        assertTrue(AcpPermissionDecision.allowAlwaysWritesBack(AcpSchema.PermissionOptionKind.ALLOW_ALWAYS));
        assertTrue(AcpPermissionDecision.allowAlwaysWritesBack(AcpSchema.PermissionOptionKind.REJECT_ALWAYS));
        assertFalse(AcpPermissionDecision.allowAlwaysWritesBack(AcpSchema.PermissionOptionKind.ALLOW_ONCE));
        assertFalse(AcpPermissionDecision.allowAlwaysWritesBack(AcpSchema.PermissionOptionKind.REJECT_ONCE));
    }

    @Test
    void matchesOnWireValueAndFailsClosedOnNull() {
        // A freshly constructed kind is a distinct instance; the mapping must be
        // value-based so a deserialized or rebuilt kind still writes back.
        assertTrue(AcpPermissionDecision.allowAlwaysWritesBack(new AcpSchema.PermissionOptionKind("allow_always")));
        assertTrue(AcpPermissionDecision.allowAlwaysWritesBack(new AcpSchema.PermissionOptionKind("reject_always")));
        assertFalse(AcpPermissionDecision.allowAlwaysWritesBack(new AcpSchema.PermissionOptionKind("allow_once")));
        assertFalse(AcpPermissionDecision.allowAlwaysWritesBack(null));
    }
}
