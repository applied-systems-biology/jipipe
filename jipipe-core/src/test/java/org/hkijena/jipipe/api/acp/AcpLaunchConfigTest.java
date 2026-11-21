package org.hkijena.jipipe.api.acp;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class AcpLaunchConfigTest {

    @Test
    void roundTripsThroughJackson2() throws Exception {
        AcpLaunchConfig cfg = AcpLaunchConfig.opencode("opencode --acp");
        cfg.setId("acp:agent:opencode-v2");
        AcpLaunchConfig copy = new ObjectMapper().readValue(new ObjectMapper().writeValueAsString(cfg), AcpLaunchConfig.class);
        assertEquals("acp:agent:opencode-v2", copy.getId());
        assertEquals("opencode", copy.getCommand());
        assertEquals("--acp", copy.getArgs().get(0));
        assertTrue(copy.isInheritEnvironment());
    }
}
