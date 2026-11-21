package org.hkijena.jipipe.api.project.jipx;

import org.hkijena.jipipe.api.acp.*;
import org.junit.jupiter.api.Test;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class JIPipeXAISessionsRoundTripTest {
    @Test
    void partRoundTrips() {
        AcpSessionRecord r = AcpSessionRecord.create("session-1", "OpenCode", "acp:agent:opencode", "/proj");
        r.setTranscript(List.of(new AcpTranscriptEntry("e1", "m1", AcpTranscriptEntryType.USER_MESSAGE, "hi", null, null, null, List.of(), null, null, null, null)));
        List<AcpSessionRecord> copy = JIPipeAISessionsPart.read(JIPipeAISessionsPart.write(List.of(r)));
        assertEquals(1, copy.size());
        assertEquals("session-1", copy.get(0).getId());
    }
}
