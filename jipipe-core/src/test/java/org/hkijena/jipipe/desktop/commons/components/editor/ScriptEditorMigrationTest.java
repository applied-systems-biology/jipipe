/*
 * Copyright by Zoltán Cseresnyés, Ruman Gerst
 *
 * Research Group Applied Systems Biology - Head: Prof. Dr. Marc Thilo Figge
 * https://www.leibniz-hki.de/en/applied-systems-biology.html
 * HKI-Center for Systems Biology of Infection
 * Leibniz Institute for Natural Product Research and Infection Biology - Hans Knöll Institute (HKI)
 * Adolf-Reichweite-Straße 23, 07745 Jena, Germany
 *
 * The project code is licensed under MIT.
 * See the LICENSE file provided with the code for the full license.
 */

package org.hkijena.jipipe.desktop.commons.components.editor;

import org.fife.ui.rsyntaxtextarea.AbstractTokenMakerFactory;
import org.fife.ui.rsyntaxtextarea.TokenMakerFactory;
import org.hkijena.jipipe.JIPipe;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ScriptEditorMigrationTest {

    @BeforeAll
    static void initialize() {
        JIPipe.ensureInstance();
        // ensureInstance() creates the service, but the plugin registration
        // is lazy (ensureInitialized on first component access): force it,
        // otherwise the token maker mappings are not registered yet
        JIPipe.getInstance().ensureInitialized();
    }

    @Test
    void ijmTokenMakerResolves() {
        // A missing mapping yields the plain-text fallback (never null): pin
        // the mapped classes, not non-nullness
        TokenMakerFactory factory = TokenMakerFactory.getDefaultInstance();
        assertEquals("org.scijava.ui.swing.script.highliters.ImageJMacroTokenMaker",
                factory.getTokenMaker("text/ijm").getClass().getName(),
                "the ImageJ macro token maker must resolve (not the plain-text fallback)");
        assertEquals("org.fife.ui.rsyntaxtextarea.modes.PythonTokenMaker",
                factory.getTokenMaker("text/x-python").getClass().getName());
    }

    @Test
    void openclTokenMakerResolves() {
        // Unknown mime types fall back to the plain text token maker; the
        // pin is the C-like mapping (OpenCL is C99-based), not "not null"
        TokenMakerFactory factory = TokenMakerFactory.getDefaultInstance();
        assertEquals("org.fife.ui.rsyntaxtextarea.modes.CTokenMaker",
                factory.getTokenMaker("text/x-opencl-src").getClass().getName(),
                "OpenCL kernels highlight with the C-like token maker (not the plain-text fallback)");
    }

    @Test
    void scriptEditorSurfacesDoNotUseTheScijavaEditorPane() throws Exception {
        // The migration replaced CustomEditorPane with factory-built areas:
        // pin that the surfaces no longer reference it
        for (String className : new String[]{
                "org.hkijena.jipipe.plugins.parameters.ui.api.JIPipeDesktopScriptParameterEditorUI",
                "org.hkijena.jipipe.desktop.app.codeeditor.JIPipeDesktopCodeEditorRSyntaxTextEditorUI"}) {
            Class<?> clazz = Class.forName(className);
            boolean usesEditorPane = false;
            for (var field : clazz.getDeclaredFields()) {
                if (field.getType().getName().equals("org.hkijena.jipipe.utils.CustomEditorPane")) {
                    usesEditorPane = true;
                }
            }
            assertFalse(usesEditorPane, className + " must not keep a CustomEditorPane field");
        }
    }
}
