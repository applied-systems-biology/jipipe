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

import org.fife.ui.autocomplete.DefaultCompletionProvider;
import org.fife.ui.autocomplete.ParameterizedCompletion;
import org.hkijena.jipipe.plugins.expressions.JIPipeExpressionParameterVariableInfo;
import org.hkijena.jipipe.plugins.settings.application.JIPipeDesktopCodeEditorApplicationSettings;

import javax.swing.text.JTextComponent;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Completion provider for the expression language (#1124): offers the
 * registered expression functions plus the parameter-context variables
 * (standard case-insensitive prefix matching from the default provider).
 * <p>
 * Mitigation policy: no auto-activation by default (the popup opens on
 * explicit Ctrl+Space; auto-activation is the settings opt-in), no template
 * completions, parameter assistance stays off.
 */
public class JIPipeExpressionCompletionProvider extends DefaultCompletionProvider {

    private final List<ParameterizedCompletion> parameterizedCompletions = new ArrayList<>();

    /**
     * Builds the provider with the registered expression functions and no
     * context variables.
     */
    public JIPipeExpressionCompletionProvider() {
        this(Set.of());
    }

    /**
     * Builds the provider with the registered expression functions and the
     * given parameter-context variables.
     */
    public JIPipeExpressionCompletionProvider(Set<JIPipeExpressionParameterVariableInfo> variables) {
        // The completions are created against THIS provider: the default
        // provider rejects completions whose provider differs from the one
        // they are added to
        for (var entry : org.hkijena.jipipe.JIPipe.getInstance().getExpressionFunctions().getRegisteredExpressionFunctions().values()) {
            JIPipeFunctionCompletion completion = new JIPipeFunctionCompletion(this, entry.getFunction(), entry.getDescription());
            addCompletion(completion);
            parameterizedCompletions.add(completion);
        }
        for (var completion : JIPipeCompletionData.variableCompletions(this, variables)) {
            addCompletion(completion);
        }
        setParameterizedCompletionParams('(', ", ", ')');
    }

    @Override
    public List<ParameterizedCompletion> getParameterizedCompletions(JTextComponent component) {
        return parameterizedCompletions;
    }

    /**
     * Auto-activation is the settings opt-in (default off: the popup opens
     * on the explicit Ctrl+Space trigger only).
     */
    @Override
    public boolean isAutoActivateOkay(JTextComponent component) {
        JIPipeDesktopCodeEditorApplicationSettings settings =
                JIPipeDesktopCodeEditorApplicationSettings.getInstance();
        return settings != null && settings.isCompletionAutoActivation();
    }
}
