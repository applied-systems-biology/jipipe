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

import org.fife.ui.autocomplete.Completion;
import org.fife.ui.autocomplete.VariableCompletion;
import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.desktop.commons.components.toolbar.JIPipeDesktopToolBar;
import org.hkijena.jipipe.desktop.commons.components.tools.JIPipeDesktopAnchoredTooltip;
import org.hkijena.jipipe.plugins.settings.application.JIPipeDesktopCodeEditorApplicationSettings;
import org.hkijena.jipipe.plugins.expressions.JIPipeExpressionParameterVariableInfo;
import org.junit.jupiter.api.Test;

import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class CompletionProviderTest {

    @Test
    void functionCompletionsCarrySignatureAndParams() {
        JIPipe.ensureInstance();
        JIPipeExpressionCompletionProvider provider = new JIPipeExpressionCompletionProvider();
        JIPipeFunctionCompletion c = provider.getCompletions(new JTextField("")).stream()
                .filter(x -> x instanceof JIPipeFunctionCompletion)
                .map(x -> (JIPipeFunctionCompletion) x)
                .filter(x -> x.getFunctionName().equals("MAKE_SEQUENCE"))
                .findFirst().orElse(null);
        assertNotNull(c, "the MAKE_SEQUENCE function completion must exist");
        assertEquals("MAKE_SEQUENCE", c.getInputText(), "matching works on the bare function name");
        assertTrue(c.getReplacementText().startsWith("MAKE_SEQUENCE("));
        assertTrue(c.getParamCount() > 0, "the signature parameters are attached");
        assertNotNull(c.getToolTipText());
    }

    @Test
    void variableCompletionsUseTheKeyNotTheDisplayName() {
        JIPipeExpressionParameterVariableInfo info =
                new JIPipeExpressionParameterVariableInfo("absolute_path", "Absolute path", "The full absolute path.");
        JIPipeExpressionCompletionProvider provider = new JIPipeExpressionCompletionProvider(Set.of(info));
        var completions = provider.getCompletions(new JTextField("")).stream()
                .filter(x -> x instanceof JIPipeCompletionData.VariableCompletionWithReplacement)
                .map(x -> (JIPipeCompletionData.VariableCompletionWithReplacement) x)
                .toList();
        assertEquals(1, completions.size(), "exactly one variable completion alongside the functions");
        assertEquals("absolute_path", completions.get(0).getReplacementText(),
                "the expression key is inserted, not the display name");
        assertEquals("absolute_path", completions.get(0).getInputText());
        assertTrue(completions.get(0).getShortDescription().contains("Absolute path"),
                "the display name is part of the description");
    }

    @Test
    void providerMatchesByPrefix() {
        JIPipe.ensureInstance();
        JIPipeExpressionCompletionProvider provider = new JIPipeExpressionCompletionProvider();
        JTextField component = new JTextField("MAKE");
        component.setCaretPosition(4);
        List<Completion> completions = provider.getCompletions(component);
        assertFalse(completions.isEmpty(), "prefix MAKE matches MAKE_SEQUENCE");
        for (Completion completion : completions) {
            assertTrue(completion.getInputText().toUpperCase().startsWith("MAKE"),
                    "every offered completion matches the typed prefix: " + completion.getInputText());
        }
    }

    @Test
    void providerOffersNoAutoActivationByDefault() {
        JIPipe.ensureInstance();
        JIPipeExpressionCompletionProvider provider = new JIPipeExpressionCompletionProvider();
        JTextField component = new JTextField("A");
        assertFalse(provider.isAutoActivateOkay(component),
                "mitigation policy: explicit Ctrl+Space only; auto-activation is opt-in via settings");
    }

    @Test
    void keywordProviderCarriesLanguageKeywords() {
        JIPipeKeywordCompletionProvider provider =
                new JIPipeKeywordCompletionProvider("text/x-python", java.util.List.of("def", "for", "if"));
        assertTrue(provider.getKeywordList().contains("def"));
        assertFalse(provider.isAutoActivateOkay(new JTextField("d")));
    }

    @Test
    void completionKindsCarryDistinctIcons() {
        JIPipe.ensureInstance();
        JIPipeExpressionCompletionProvider provider = new JIPipeExpressionCompletionProvider();
        var completions = provider.getCompletions(new JTextField(""));
        var function = completions.stream().filter(x -> x instanceof JIPipeFunctionCompletion).findFirst().orElseThrow();
        assertNotNull(function.getIcon(), "functions carry an icon");
        var variable = new JIPipeCompletionData.VariableCompletionWithReplacement(provider, "var_x", "Var X", "");
        assertNotNull(variable.getIcon(), "variables carry an icon");
        assertNotSame(function.getIcon(), variable.getIcon(), "the kinds are distinguishable by glyph");
    }

    @Test
    void functionRowsShowTheSignatureNotJunk() {
        JIPipe.ensureInstance();
        JIPipeExpressionCompletionProvider provider = new JIPipeExpressionCompletionProvider();
        var completions = provider.getCompletions(new JTextField(""));
        var function = completions.stream().filter(x -> x instanceof JIPipeFunctionCompletion)
                .map(x -> (JIPipeFunctionCompletion) x)
                .filter(x -> x.getFunctionName().equals("MAKE_SEQUENCE"))
                .findFirst().orElseThrow();
        String display = function.getTypeText();
        assertTrue(display.startsWith("MAKE_SEQUENCE"), "the row names the function: " + display);
        assertTrue(display.endsWith(")"), "the row shows the signature: " + display);
        assertFalse(display.contains("()("), "no doubled parens junk in the row: " + display);
        assertTrue(function.getDescriptionText().startsWith(function.getDefinitionString()),
                "the row description leads with the signature: " + function.getDescriptionText());
    }

    @Test
    void variableRowsShowTheirDescription() {
        JIPipeExpressionParameterVariableInfo info =
                new JIPipeExpressionParameterVariableInfo("absolute_path", "Absolute path", "The full absolute path.");
        JIPipeExpressionCompletionProvider provider = new JIPipeExpressionCompletionProvider(java.util.Set.of(info));
        var completions = provider.getCompletions(new JTextField("")).stream()
                .filter(x -> x instanceof JIPipeCompletionData.VariableCompletionWithReplacement)
                .map(x -> (JIPipeCompletionData.VariableCompletionWithReplacement) x).toList();
        assertEquals(1, completions.size());
        assertEquals("absolute_path", completions.get(0).getTypeText());
        assertTrue(completions.get(0).getDescriptionText().contains("Absolute path"),
                "the row shows the display name: " + completions.get(0).getDescriptionText());
    }

    @Test
    void thePopupUsesTheModernRenderer() {
        JIPipe.ensureInstance();
        JIPipeDesktopCodeEditorApplicationSettings settings = JIPipeDesktopCodeEditorApplicationSettings.getInstance();
        boolean original = settings.isCompletionEnabled();
        try {
            settings.setCompletionEnabled(true);
            var area = JIPipeDesktopCodeEditorFactory.create(
                    JIPipeDesktopCodeEditorRole.EXPRESSION, "text/expression", java.util.Set.of());
            var autoCompletion = (org.fife.ui.autocomplete.AutoCompletion)
                    area.getClientProperty("jipipe.code-editor.completion");
            assertInstanceOf(JIPipeCompletionCellRenderer.class, autoCompletion.getListCellRenderer(),
                    "the popup rows render with the modern renderer");
            assertNotNull(autoCompletion.getDescWindowColor(), "the description window follows the theme");
        } finally {
            settings.setCompletionEnabled(original);
        }
    }

    @Test
    void functionSummariesUseFlatHtml() {
        JIPipe.ensureInstance();
        JIPipeExpressionCompletionProvider provider = new JIPipeExpressionCompletionProvider();
        var function = provider.getCompletions(new JTextField("")).stream()
                .filter(x -> x instanceof JIPipeFunctionCompletion)
                .map(x -> (JIPipeFunctionCompletion) x)
                .filter(x -> x.getFunctionName().equals("MAKE_SEQUENCE"))
                .findFirst().orElseThrow();
        String summary = function.getSummary();
        assertTrue(summary.startsWith("<html><b>MAKE_SEQUENCE("), "the summary titles the signature: " + summary);
        assertTrue(summary.contains("<hr noshade"), "the separator is flat: " + summary);
        assertFalse(summary.contains("<hr>"), "no shaded separator: " + summary);
        assertTrue(summary.contains("Parameters:"), "the summary lists the parameters: " + summary);
    }

    @Test
    void variableSummariesUseFlatHtml() {
        JIPipeExpressionParameterVariableInfo info =
                new JIPipeExpressionParameterVariableInfo("absolute_path", "Absolute path", "The full absolute path.");
        JIPipeExpressionCompletionProvider provider = new JIPipeExpressionCompletionProvider(java.util.Set.of(info));
        var variable = provider.getCompletions(new JTextField("")).stream()
                .filter(x -> x instanceof JIPipeCompletionData.VariableCompletionWithReplacement)
                .map(x -> (JIPipeCompletionData.VariableCompletionWithReplacement) x).findFirst().orElseThrow();
        String summary = variable.getSummary();
        assertTrue(summary.startsWith("<html><b>absolute_path</b>"), "the summary titles the key: " + summary);
        assertTrue(summary.contains("<hr noshade"), "the separator is flat: " + summary);
        assertFalse(summary.contains("<hr>"), "no shaded separator: " + summary);
        assertTrue(summary.contains("Absolute path"), "the summary carries the description: " + summary);
    }

    @Test
    void toolbarTooltipsBypassTheToolTipManager() throws Exception {
        // User report (2026-12-18, round 6): the tool tip manager clamps
        // every tooltip into the "usable" screen area computed from the
        // screen insets. On multi-monitor Linux (XWayland reports a
        // desktop-global work area that AWT applies to each monitor) that
        // area is wrong by hundreds of pixels and tooltips in the lower
        // part of the screen were pulled far up. The toolbar controls are
        // managed by the anchored tooltip instead: the native tool tip
        // manager is bypassed and the tooltip text stays on the control
        // (the menu-mode mirrors read it).
        JIPipe.ensureInstance();
        var area = JIPipeDesktopCodeEditorFactory.create(
                JIPipeDesktopCodeEditorRole.SCRIPT, "text/x-python", java.util.Set.of());
        javax.swing.JButton[] holder = new javax.swing.JButton[1];
        javax.swing.JTextField[] fieldHolder = new javax.swing.JTextField[1];
        SwingUtilities.invokeAndWait(() -> {
            javax.swing.JComponent surface = JIPipeDesktopCodeEditorFactory.wrapInScroll(area, false);
            // The toolbar groups hold the items regardless of the row state
            // (at zero width the solver routes groups into the drawer)
            javax.swing.JComponent root = surface;
            for (java.awt.Component component : findAllOfType(root, JIPipeDesktopToolBar.class)) {
                JIPipeDesktopToolBar.Group searchGroup = ((JIPipeDesktopToolBar) component).getGroup("code-editor.search");
                if (searchGroup == null) {
                    continue;
                }
                for (JIPipeDesktopToolBar.Item item : searchGroup.getItems()) {
                    for (java.awt.Component itemComponent : item.getComponents()) {
                        if (itemComponent instanceof javax.swing.JButton jButton
                                && "Jumps to the next match".equals(jButton.getToolTipText())) {
                            holder[0] = jButton;
                        }
                        if (itemComponent instanceof javax.swing.JTextField jTextField) {
                            fieldHolder[0] = jTextField;
                        }
                    }
                }
            }
        });
        javax.swing.JButton next = holder[0];
        assertNotNull(next, "the find-next button exists");
        assertTrue(JIPipeDesktopAnchoredTooltip.isInstalled(next),
                "the button's tooltip is anchored-managed (the native tool tip manager is bypassed)");
        assertEquals("Jumps to the next match", next.getToolTipText(),
                "the tooltip text stays on the control");
        javax.swing.JTextField searchField = fieldHolder[0];
        assertNotNull(searchField, "the search field exists");
        assertTrue(JIPipeDesktopAnchoredTooltip.isInstalled(searchField),
                "the search field's tooltip is anchored-managed");
        assertTrue(searchField.getToolTipText().startsWith("Search in the document"),
                "the tooltip text of the search field stays on the control");
    }

    private static java.util.List<java.awt.Component> findAllOfType(java.awt.Container root, Class<?> type) {
        java.util.List<java.awt.Component> result = new java.util.ArrayList<>();
        if (type.isInstance(root)) {
            result.add(root);
        }
        for (java.awt.Component child : root.getComponents()) {
            if (child instanceof java.awt.Container nested) {
                result.addAll(findAllOfType(nested, type));
            }
        }
        return result;
    }

    private static javax.swing.JButton findButtonWithTooltip(java.awt.Container container, String tooltip) {
        for (java.awt.Component component : container.getComponents()) {
            if (component instanceof javax.swing.JButton button && tooltip.equals(button.getToolTipText())) {
                return button;
            }
            if (component instanceof java.awt.Container nested) {
                javax.swing.JButton found = findButtonWithTooltip(nested, tooltip);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }
}
