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
import org.fife.ui.autocomplete.CompletionProvider;
import org.fife.ui.autocomplete.DefaultCompletionProvider;
import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.plugins.expressions.JIPipeExpressionParameterVariableInfo;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Builds the completion catalog from the existing Java-side data (#1124):
 * expression functions from the evaluator's function registry, variables
 * from the parameter context. Pure data, unit-testable without a UI.
 * <p>
 * Every completion is created against the given provider: the RSTA
 * {@code DefaultCompletionProvider} rejects completions whose provider
 * differs from the one they are added to, so callers pass the provider that
 * will own them.
 */
public final class JIPipeCompletionData {

    private JIPipeCompletionData() {
    }

    /**
     * Builds one function completion per registered expression function:
     * input text is the bare function name, the replacement inserts the call,
     * and the signature parameters are attached for the parameterized
     * insertion and the signature-help tooltip.
     */
    public static List<Completion> functionCompletions(CompletionProvider provider) {
        List<Completion> result = new ArrayList<>();
        for (var entry : JIPipe.getInstance().getExpressionFunctions().getRegisteredExpressionFunctions().values()) {
            result.add(new JIPipeFunctionCompletion(provider, entry.getFunction(), entry.getDescription()));
        }
        return result;
    }

    /**
     * Builds one variable completion per variable info: the completion text
     * and replacement is the variable's expression key (the identifier that
     * is valid in the expression), the display name and description form the
     * tooltip.
     */
    public static List<Completion> variableCompletions(CompletionProvider provider, Set<JIPipeExpressionParameterVariableInfo> variables) {
        List<Completion> result = new ArrayList<>();
        for (JIPipeExpressionParameterVariableInfo info : variables) {
            String key = info.getKey();
            if (key == null || key.isEmpty()) {
                continue;
            }
            result.add(new VariableCompletionWithReplacement(provider, key, info.getName(), info.getDescription()));
        }
        return result;
    }

    /**
     * A variable completion whose input and replacement text is the
     * expression key (the {@code VariableCompletion} constructor stores the
     * passed name as the definition string, which is what we want to
     * insert); the display name goes into the description.
     */
    public static class VariableCompletionWithReplacement extends org.fife.ui.autocomplete.VariableCompletion {

        private final String variableName;

        public VariableCompletionWithReplacement(CompletionProvider provider, String key, String displayName, String description) {
            super(provider, key, null);
            String text = joinDescription(displayName, description);
            setShortDescription(text);
            setSummary(text);
            this.variableName = key;
        }

        private static String joinDescription(String displayName, String description) {
            if (displayName == null || displayName.isEmpty()) {
                return description == null ? "" : description;
            }
            if (description == null || description.isEmpty()) {
                return displayName;
            }
            return displayName + ": " + description;
        }

        public String getVariableName() {
            return variableName;
        }

        @Override
        public String getInputText() {
            return variableName;
        }

        @Override
        public String getReplacementText() {
            return variableName;
        }
    }
}
