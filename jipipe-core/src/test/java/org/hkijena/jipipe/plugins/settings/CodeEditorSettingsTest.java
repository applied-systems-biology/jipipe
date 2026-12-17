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

package org.hkijena.jipipe.plugins.settings;

import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.plugins.settings.application.JIPipeDesktopCodeEditorApplicationSettings;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class CodeEditorSettingsTest {

    @Test
    void settingsSheetRegistersWithStableIdAndDefaults() {
        JIPipe.ensureInstance();
        JIPipeDesktopCodeEditorApplicationSettings sheet = JIPipe.getSettings()
                .getById(JIPipeDesktopCodeEditorApplicationSettings.ID, JIPipeDesktopCodeEditorApplicationSettings.class);
        assertNotNull(sheet);
        assertTrue(sheet.isCompletionEnabled(), "completion on by default");
        assertFalse(sheet.isCompletionAutoActivation(), "auto-activation opt-in (mitigation policy)");
        assertTrue(sheet.isAutoCloseEnabled());
        assertTrue(sheet.isCodeFolding());
        assertTrue(sheet.isMarkOccurrences());
        assertTrue(sheet.isErrorStrip());
        assertFalse(sheet.isWhitespaceVisible());
        assertTrue(sheet.getFontSize() > 0, "a usable font size default");
        assertNotNull(sheet.getFontFamily());
    }

    @Test
    void settingsSheetHasStableId() {
        assertEquals("org.hkijena.jipipe:code-editor", JIPipeDesktopCodeEditorApplicationSettings.ID);
    }
}
