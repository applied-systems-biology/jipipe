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
        // The transcript must survive: the whole reason this part owns its
        // mapper is that the global one drops the annotation-free entry record.
        assertEquals(1, copy.get(0).getTranscript().size());
        assertEquals(AcpTranscriptEntryType.USER_MESSAGE, copy.get(0).getTranscript().get(0).type());
        assertEquals("hi", copy.get(0).getTranscript().get(0).text());
    }
}
