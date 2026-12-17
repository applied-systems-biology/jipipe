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

import org.fife.ui.rsyntaxtextarea.TokenMakerFactory;
import org.hkijena.jipipe.JIPipe;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ScriptEditorMigrationTest {

    @Test
    void ijmTokenMakerResolves() {
        JIPipe.ensureInstance();
        assertNotNull(TokenMakerFactory.getDefaultInstance().getTokenMaker("text/ijm"),
                "the ImageJ macro token maker must resolve after the scijava editor pane is replaced");
        assertNotNull(TokenMakerFactory.getDefaultInstance().getTokenMaker("text/x-python"));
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
