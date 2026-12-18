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

import java.io.InputStream;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The current-line highlight of the code editors is a soft blue (IntelliJ
 * style, user report 2026-12-17: the RSTA default yellow is eye-shattering).
 */
class CodeEditorThemeColorsTest {

    private static final Pattern CURRENT_LINE = Pattern.compile(
            "<currentLineHighlight\\s+color=\"([0-9a-fA-F]{6})\"");

    private static int channel(String hex, int index) {
        return Integer.parseInt(hex.substring(index, index + 2), 16);
    }

    private static String currentLineColorOf(String themeResource) throws Exception {
        try (InputStream stream = CodeEditorThemeColorsTest.class.getResourceAsStream(themeResource)) {
            assertNotNull(stream, "theme resource missing: " + themeResource);
            String xml = new String(stream.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            Matcher matcher = CURRENT_LINE.matcher(xml);
            assertTrue(matcher.find(), "theme has no currentLineHighlight: " + themeResource);
            return matcher.group(1);
        }
    }

    @Test
    void lightThemeCurrentLineIsBlueNotYellow() throws Exception {
        String hex = currentLineColorOf("/org/hkijena/jipipe/rsyntaxtextarea/themes/default.xml");
        assertTrue(channel(hex, 4) > channel(hex, 0) && channel(hex, 4) > channel(hex, 2),
                "light theme current-line highlight must be blue-dominant, was #" + hex);
    }

    @Test
    void darkThemeCurrentLineIsBlueNotYellow() throws Exception {
        String hex = currentLineColorOf("/org/hkijena/jipipe/rsyntaxtextarea/themes/dark.xml");
        assertTrue(channel(hex, 4) > channel(hex, 0) && channel(hex, 4) > channel(hex, 2),
                "dark theme current-line highlight must be blue-dominant, was #" + hex);
    }

    @Test
    void factoryEditorsPaintTheBlueHighlight() {
        JIPipe.ensureInstance();
        var area = JIPipeDesktopCodeEditorFactory.create(
                JIPipeDesktopCodeEditorRole.SCRIPT, "text/x-python", java.util.Set.of());
        java.awt.Color color = area.getCurrentLineHighlightColor();
        assertTrue(color.getBlue() > color.getRed() && color.getBlue() > color.getGreen(),
                "factory editors paint a blue-dominant current-line highlight, was " + color);
    }
}
