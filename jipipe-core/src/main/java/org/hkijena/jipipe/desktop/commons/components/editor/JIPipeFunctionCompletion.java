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
import org.fife.ui.autocomplete.FunctionCompletion;
import org.hkijena.jipipe.plugins.expressions.ExpressionFunction;
import org.hkijena.jipipe.plugins.expressions.ParameterInfo;

import java.util.ArrayList;
import java.util.List;

/**
 * A function completion whose input text is the bare function name (#1124):
 * the RSTA FunctionCompletion matches and displays by its definition string,
 * which would force typing the whole signature before the popup filters.
 * Carries the signature parameters for the parameterized-completion insertion
 * and the signature-help tooltip.
 */
public class JIPipeFunctionCompletion extends FunctionCompletion {

    private final String functionName;

    public JIPipeFunctionCompletion(CompletionProvider provider, ExpressionFunction function, String description) {
        // The bare name: RSTA builds the definition string (name + parameter
        // list) itself; passing the full signature would double the parens
        super(provider, function.getName(), description);
        this.functionName = function.getName();
        setIcon(JIPipeCompletionData.icon(JIPipeCompletionData.Kind.FUNCTION));
        setShortDescription(description);
        int maximum = function.getMaximumArgumentCount();
        int count = maximum == Integer.MAX_VALUE
                ? Math.min(Math.max(function.getMinimumArgumentCount(), 1), 8)
                : maximum;
        List<org.fife.ui.autocomplete.ParameterizedCompletion.Parameter> parameters = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            ParameterInfo parameterInfo = function.getParameterInfo(i);
            String name = parameterInfo != null ? parameterInfo.getName() : "x" + (i + 1);
            org.fife.ui.autocomplete.ParameterizedCompletion.Parameter parameter =
                    new org.fife.ui.autocomplete.ParameterizedCompletion.Parameter(null, name);
            parameter.setDescription(parameterInfo != null ? parameterInfo.getDescription() : "");
            parameters.add(parameter);
        }
        setParams(parameters);
    }

    public String getFunctionName() {
        return functionName;
    }

    /**
     * @return the row name: the signature (IntelliJ style), built from the
     * bare name so no RSTA junk leaks in
     */
    public String getTypeText() {
        return getDefinitionString();
    }

    /**
     * @return the second row line: the signature and the description
     */
    public String getDescriptionText() {
        String description = getShortDescription();
        if (description == null || description.isEmpty()) {
            return getDefinitionString();
        }
        return getDefinitionString() + " - " + description;
    }

    @Override
    public String getInputText() {
        return functionName;
    }

    @Override
    public String getReplacementText() {
        return functionName + "()";
    }

    @Override
    public String getDefinitionString() {
        // The base implementation derives the name from the replacement text
        // (which carries the inserted parens) and would render
        // "NAME()(params)"; build it from the bare name and the parameters
        StringBuilder builder = new StringBuilder(functionName);
        builder.append('(');
        for (int i = 0; i < getParamCount(); i++) {
            if (i > 0) {
                builder.append(", ");
            }
            builder.append(getParam(i).getName());
        }
        builder.append(')');
        return builder.toString();
    }

    /**
     * The flat description window HTML (#1124): bold signature, a flat
     * separator, the description, and the parameters as a plain list (the
     * default summary's shaded separator and centered table are replaced).
     */
    @Override
    public String getSummary() {
        StringBuilder builder = new StringBuilder();
        builder.append("<html><b>").append(escapeHtml(getDefinitionString())).append("</b>");
        builder.append("<hr noshade size='1'>");
        String description = getShortDescription();
        if (description != null && !description.isEmpty()) {
            builder.append(escapeHtml(description));
        }
        if (getParamCount() > 0) {
            builder.append("<br><br><b>Parameters:</b><br>");
            for (int i = 0; i < getParamCount(); i++) {
                org.fife.ui.autocomplete.ParameterizedCompletion.Parameter parameter = getParam(i);
                builder.append("&nbsp;&nbsp;<b>").append(escapeHtml(parameter.getName())).append("</b>");
                if (parameter.getDescription() != null && !parameter.getDescription().isEmpty()) {
                    builder.append(' ').append(escapeHtml(parameter.getDescription()));
                }
                builder.append("<br>");
            }
        }
        return builder.toString();
    }

    private static String escapeHtml(String text) {
        return com.google.common.html.HtmlEscapers.htmlEscaper().escape(text == null ? "" : text);
    }
}
