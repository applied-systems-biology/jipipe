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

package org.hkijena.jipipe.desktop.commons.components.editor;

import org.hkijena.jipipe.JIPipe;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The external-editor round trip of the large editors: the editor is
 * disabled while a temp file is monitored, external saves load into the
 * editor, and taking it back re-enables the editor and cleans up.
 */
class ExternalEditorSessionTest {

    @Test
    void externalSessionLoadsChangesAndTakeBackReenables() throws Exception {
        JIPipe.ensureInstance();
        var area = JIPipeDesktopCodeEditorFactory.create(
                JIPipeDesktopCodeEditorRole.SCRIPT, "text/x-python", java.util.Set.of());
        area.setText("print(1)");
        Path file = Files.createTempFile("jipipe-code-editor-test", ".py");
        try {
            var session = new JIPipeDesktopCodeEditorExternalEditorSession(area, file, false);
            assertTrue(session.isActive(), "the session is active after start");
            assertFalse(area.isEnabled(), "the in-app editor is disabled while the external editor is open");

            // An unchanged file is not reloaded
            session.pollForExternalChanges();
            assertEquals("print(1)", area.getText());

            // An external save loads into the editor (still disabled)
            Files.write(file, "print(2)\n".getBytes(StandardCharsets.UTF_8));
            session.pollForExternalChanges();
            assertEquals("print(2)\n", area.getText());
            assertFalse(area.isEnabled());

            // CRLF saves are normalized (RSTA documents use \n)
            Files.write(file, "print(3)\r\nprint(4)".getBytes(StandardCharsets.UTF_8));
            session.pollForExternalChanges();
            assertEquals("print(3)\nprint(4)", area.getText());

            // Taking it back re-enables the editor, syncs the last state and
            // removes the temp file
            Files.write(file, "print(5)".getBytes(StandardCharsets.UTF_8));
            session.takeBack();
            assertFalse(session.isActive(), "the session ended");
            assertTrue(area.isEnabled(), "the in-app editor is re-enabled");
            assertEquals("print(5)", area.getText(), "take back syncs the last external state");
            assertFalse(Files.exists(file), "the temp file is deleted");
        } finally {
            Files.deleteIfExists(file);
        }
    }

    @Test
    void tempFileExtensionFollowsTheLanguage() {
        assertEquals(".py", JIPipeDesktopCodeEditorExternalEditorSession.extensionFor("text/x-python"));
        assertEquals(".R", JIPipeDesktopCodeEditorExternalEditorSession.extensionFor("text/x-r"));
        assertEquals(".ijm", JIPipeDesktopCodeEditorExternalEditorSession.extensionFor("text/ijm"));
        assertEquals(".cl", JIPipeDesktopCodeEditorExternalEditorSession.extensionFor("text/x-opencl-src"));
        assertEquals(".txt", JIPipeDesktopCodeEditorExternalEditorSession.extensionFor("text/plain"));
    }
}
