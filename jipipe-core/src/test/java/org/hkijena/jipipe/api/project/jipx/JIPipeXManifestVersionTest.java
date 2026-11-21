package org.hkijena.jipipe.api.project.jipx;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class JIPipeXManifestVersionTest {
    @Test
    void formatBumpsToTwo() {
        assertEquals(2, JIPipeXManifest.FORMAT_VERSION);
        assertTrue(JIPipeProjectParts.PART_KEYS.contains("ai-sessions"));
    }
}
