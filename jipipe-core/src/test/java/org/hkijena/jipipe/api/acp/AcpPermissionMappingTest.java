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
}
