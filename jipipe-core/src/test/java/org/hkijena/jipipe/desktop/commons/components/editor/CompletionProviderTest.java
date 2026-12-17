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

import org.fife.ui.autocomplete.Completion;
import org.fife.ui.autocomplete.VariableCompletion;
import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.plugins.expressions.JIPipeExpressionParameterVariableInfo;
import org.junit.jupiter.api.Test;

import javax.swing.JTextField;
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
}
