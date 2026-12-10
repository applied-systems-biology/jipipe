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

package org.hkijena.jipipe.plugins.expressions.operators;

import org.hkijena.jipipe.plugins.expressions.ExpressionOperator;
import org.hkijena.jipipe.plugins.expressions.JIPipeExpressionVariablesMap;

import java.util.Iterator;

public abstract class NumericFunctionOperator extends ExpressionOperator {

    public NumericFunctionOperator(String symbol, int precedence) {
        super(symbol, 2, Associativity.LEFT, precedence);
    }

    @Override
    public Object evaluate(Iterator<Object> operands, JIPipeExpressionVariablesMap variables) {
        Object o1 = operands.next();
        Object o2 = operands.next();
        double left = toDouble(o1);
        double right = toDouble(o2);
        return evaluate(left, right);
    }

    /**
     * Converts an operand of the expression engine to a double.
     *
     * <p>Accepts any {@link Number} (converted via {@link Number#doubleValue()}, so integer
     * and float external variables work the same as boxed doubles), numeric strings, and
     * booleans (true as 1, false as 0). Any other type is rejected with an exception that
     * names the type.
     *
     * @param value the operand to convert
     * @return the converted value
     */
    public static double toDouble(Object value) {
        if (value instanceof Number)
            return ((Number) value).doubleValue();
        else if (value instanceof String)
            return Double.parseDouble((String) value);
        else if (value instanceof Boolean)
            return (boolean) value ? 1 : 0;
        else
            throw new UnsupportedOperationException("Cannot convert " + value.getClass() + " to a number!");
    }

    public abstract double evaluate(double left, double right);
}
