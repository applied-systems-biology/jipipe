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

import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.plugins.settings.application.JIPipeDesktopCodeEditorApplicationSettings;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class CodeEditorFactoryTest {

    @Test
    void expressionRoleInstallsParser() {
        JIPipe.ensureInstance();
        var area = JIPipeDesktopCodeEditorFactory.create(
                JIPipeDesktopCodeEditorRole.EXPRESSION, "text/expression", java.util.Set.of());
        assertEquals(1, area.getParserCount(), "expression editors get the squiggle parser");
        assertEquals("text/expression", area.getSyntaxEditingStyle());
    }

    @Test
    void scriptRoleGetsNoExpressionParser() {
        JIPipe.ensureInstance();
        var area = JIPipeDesktopCodeEditorFactory.create(
                JIPipeDesktopCodeEditorRole.SCRIPT, "text/ijm", java.util.Set.of());
        // The folding machinery registers its own internal parser; the pin is
        // that no expression squiggle parser is installed for scripts
        for (int i = 0; i < area.getParserCount(); i++) {
            assertNotEquals(JIPipeExpressionParser.class, area.getParser(i).getClass(),
                    "scripts get no expression squiggle parser");
        }
    }

    @Test
    void fontFromSettingsIsApplied() {
        JIPipe.ensureInstance();
        JIPipeDesktopCodeEditorApplicationSettings settings = JIPipeDesktopCodeEditorApplicationSettings.getInstance();
        var area = JIPipeDesktopCodeEditorFactory.create(
                JIPipeDesktopCodeEditorRole.CODE_EDITOR, "text/x-python", java.util.Set.of());
        assertEquals(settings.getFontSize(), area.getFont().getSize(),
                "font size comes from the code editor settings");
    }

    @Test
    void foldingFollowsRoleAndSettings() {
        JIPipe.ensureInstance();
        var scriptArea = JIPipeDesktopCodeEditorFactory.create(
                JIPipeDesktopCodeEditorRole.SCRIPT, "text/ijm", java.util.Set.of());
        assertTrue(scriptArea.isCodeFoldingEnabled(), "large editors fold (setting default on)");
        var inlineArea = JIPipeDesktopCodeEditorFactory.create(
                JIPipeDesktopCodeEditorRole.INLINE_EXPRESSION, "text/expression", java.util.Set.of());
        assertFalse(inlineArea.isCodeFoldingEnabled(), "inline editors do not fold");
    }

    @Test
    void createdEditorsAreRegisteredLive() {
        JIPipe.ensureInstance();
        int before = JIPipeDesktopCodeEditorFactory.liveEditorCount();
        var area = JIPipeDesktopCodeEditorFactory.create(
                JIPipeDesktopCodeEditorRole.EXPRESSION, "text/expression", java.util.Set.of());
        assertEquals(before + 1, JIPipeDesktopCodeEditorFactory.liveEditorCount(),
                "created editors join the live registry (theme/settings refresh)");
    }

    @Test
    void autoActivationFollowsTheOptInSetting() {
        JIPipe.ensureInstance();
        JIPipeDesktopCodeEditorApplicationSettings settings = JIPipeDesktopCodeEditorApplicationSettings.getInstance();
        boolean original = settings.isCompletionAutoActivation();
        try {
            settings.setCompletionAutoActivation(true);
            var area = JIPipeDesktopCodeEditorFactory.create(
                    JIPipeDesktopCodeEditorRole.EXPRESSION, "text/expression", java.util.Set.of());
            var autoCompletion = (org.fife.ui.autocomplete.AutoCompletion)
                    area.getClientProperty("jipipe.code-editor.completion");
            assertNotNull(autoCompletion);
            assertTrue(autoCompletion.isAutoActivationEnabled(),
                    "the opt-in enables the auto-activation timer");
            assertTrue(autoCompletion.getCompletionProvider().isAutoActivateOkay(area),
                    "the opt-in enables the provider's activation gate");
        } finally {
            settings.setCompletionAutoActivation(original);
        }
        var defaultArea = JIPipeDesktopCodeEditorFactory.create(
                JIPipeDesktopCodeEditorRole.EXPRESSION, "text/expression", java.util.Set.of());
        var defaultCompletion = (org.fife.ui.autocomplete.AutoCompletion)
                defaultArea.getClientProperty("jipipe.code-editor.completion");
        assertFalse(defaultCompletion.isAutoActivationEnabled(),
                "default: explicit Ctrl+Space only (mitigation policy)");
    }
}
