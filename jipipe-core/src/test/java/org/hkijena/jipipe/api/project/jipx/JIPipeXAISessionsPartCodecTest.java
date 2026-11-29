/*
 * Copyright by Zoltán Cseresnyés, Ruman Gerst
 *
 * Research Group Applied Systems Biology - Head: Prof. Dr. Marc Thilo Figge
 * https://www.leibniz-hki.de/en/applied-systems-biology.html
 * HKI-Center for Systems Biology of Infection
 * Leibniz Institute for Natural Product Research and Infection Biology - Hans Knöll Institute (HKI)
 * Adolf-Reichwein-Straße 23, 07745 Jena, Germany
 *
 * The project code is licensed under MIT.
 * See the LICENSE file provided with the code for the full license.
 */

package org.hkijena.jipipe.api.project.jipx;

import org.hkijena.jipipe.api.acp.AcpSessionRecord;
import org.hkijena.jipipe.api.acp.AcpTranscriptEntry;
import org.hkijena.jipipe.api.acp.AcpTranscriptEntryType;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The per-session part convention's codec: one manifest key and one file per
 * session record, the id sanitized into a file-safe name, and the
 * single-record read/write path (which pins the own-mapper contract the
 * transcript survival depends on).
 */
class JIPipeXAISessionsPartCodecTest {

    @Test
    void sessionPartKeyUsesTheSanitizedId() {
        assertEquals("ai-sessions:9a877344-692e-4d03-88fb-09590a2b3e7f",
                JIPipeAISessionsPart.sessionPartKey("9a877344-692e-4d03-88fb-09590a2b3e7f"));
        assertEquals("ai-sessions:weird_id_name",
                JIPipeAISessionsPart.sessionPartKey("weird/id\\name"));
    }

    @Test
    void sessionPartPathUsesTheSanitizedId() {
        assertEquals("project/ai-sessions/9a877344-692e-4d03-88fb-09590a2b3e7f.json",
                JIPipeAISessionsPart.sessionPartPath("9a877344-692e-4d03-88fb-09590a2b3e7f"));
    }

    @Test
    void recordIdFromSessionKeyInvertsTheKeyAndRejectsOtherKeys() {
        assertEquals("9a877344-692e-4d03-88fb-09590a2b3e7f",
                JIPipeAISessionsPart.recordIdFromSessionKey(
                        "ai-sessions:9a877344-692e-4d03-88fb-09590a2b3e7f"));
        // The exact legacy key is the single-file part, never a session key.
        assertNull(JIPipeAISessionsPart.recordIdFromSessionKey("ai-sessions"));
        assertNull(JIPipeAISessionsPart.recordIdFromSessionKey("graph"));
        assertNull(JIPipeAISessionsPart.recordIdFromSessionKey(null));
    }

    @Test
    void sanitizedIdFallsBackForBlankIds() {
        assertEquals("session", JIPipeAISessionsPart.sanitizedId(""));
        assertEquals("session", JIPipeAISessionsPart.sanitizedId(null));
        assertEquals("session", JIPipeAISessionsPart.sanitizedId("   "));
    }

    @Test
    void recordRoundTripsWithTranscript() {
        AcpSessionRecord record = AcpSessionRecord.create("s1", "OpenCode", "acp:agent:opencode", "/proj");
        record.setTitle("Blob count and size histograms workflow");
        record.setTranscript(List.of(new AcpTranscriptEntry(
                "e1", "m1", AcpTranscriptEntryType.USER_MESSAGE, "hi",
                null, null, null, List.of(), null, null, null, null)));
        AcpSessionRecord copy = JIPipeAISessionsPart.readRecord(JIPipeAISessionsPart.writeRecord(record));
        assertEquals("s1", copy.getId());
        assertEquals("Blob count and size histograms workflow", copy.getTitle());
        // The transcript must survive: the whole reason this part owns its
        // mapper is that the global one drops the annotation-free entry record.
        assertEquals(1, copy.getTranscript().size());
        assertEquals(AcpTranscriptEntryType.USER_MESSAGE, copy.getTranscript().get(0).type());
        assertEquals("hi", copy.getTranscript().get(0).text());
    }
}
