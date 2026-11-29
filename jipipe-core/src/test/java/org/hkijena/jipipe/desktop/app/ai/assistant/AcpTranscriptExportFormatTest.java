package org.hkijena.jipipe.desktop.app.ai.assistant;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Pins the export format's file extension: the menu and the save dialog
 * derive the target's name from these, so a wrong mapping would silently
 * write the wrong document type.
 */
class AcpTranscriptExportFormatTest {

    @Test
    void exportFormatPicksTheRightExtension() {
        assertEquals(".json", AcpTranscriptExportFormat.JSON.extension());
        assertEquals(".md", AcpTranscriptExportFormat.MARKDOWN.extension());
    }
}
