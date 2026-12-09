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

package org.hkijena.jipipe.plugins.expressions.functions.math;

import org.hkijena.jipipe.api.SetJIPipeDocumentation;
import org.hkijena.jipipe.plugins.expressions.ExpressionFunction;
import org.hkijena.jipipe.plugins.expressions.JIPipeExpressionVariablesMap;
import org.hkijena.jipipe.plugins.expressions.ParameterInfo;
import org.hkijena.jipipe.plugins.expressions.operators.NumericFunctionOperator;

import java.util.List;

@SetJIPipeDocumentation(name = "Number is infinite", description = "Returns true if the parameter is infinite")
public class IsInfiniteFunction extends ExpressionFunction {
    public IsInfiniteFunction() {
        super("IS_INFINITE", 1);
    }

    @Override
    public Object evaluate(List<Object> parameters, JIPipeExpressionVariablesMap variables) {
        // Accepts any Number (including float variables), numeric strings, and booleans,
        // converted with the same ladder the numeric operators of the expression engine use.
        return Double.isInfinite(NumericFunctionOperator.toDouble(parameters.get(0)));
    }

    @Override
    public ParameterInfo getParameterInfo(int index) {
        if (index == 0) {
            return new ParameterInfo("Value", "The value to be checked.", Number.class);
        } else {
            return null;
        }
    }
}
