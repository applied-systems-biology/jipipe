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

package org.hkijena.jipipe.plugins.expressions;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests that the numeric conversion of the expression engine accepts all Number types,
 * not only boxed Doubles.
 *
 * <p>Pins issue 1470: the unary minus blindly cast its operand to Double, so an Integer
 * external variable threw ClassCastException: Integer cannot be cast to Double. The reporter
 * hit this with the expression -row where row is an integer external variable.
 * The math functions IS_INFINITE, IS_FINITE and IS_NAN carried the same blind-cast pattern
 * (they only handled Double and Float literals, and returned wrong results for other Numbers).
 *
 * <p>Note: numeric literals in expressions always arrive as Double (the tokenizer converts them),
 * so the non-Double Number cases are exercised through variables, as in real pipelines.
 */
class NumericCastTest {

    /** Mirrors the reporter's case: an external integer variable named "row". */
    private final JIPipeExpressionVariablesMap variables = new JIPipeExpressionVariablesMap();

    @BeforeAll
    static void ensureJIPipe() {
        org.hkijena.jipipe.JIPipe.ensureInstance();
    }

    private Object eval(String expression) {
        return new JIPipeExpressionParameter(expression).evaluate(variables);
    }

    private static double asDouble(Object value) {
        assertTrue(value instanceof Number, "Expected a number, got: " + value);
        return ((Number) value).doubleValue();
    }

    @Test
    void negatesIntegerVariable() {
        // The exact shape of the reported bug: -row with row as an integer external variable
        variables.set("row", 5);
        assertEquals(-5.0, asDouble(eval("-row")));
    }

    @Test
    void negatesLongVariable() {
        variables.set("value", 5L);
        assertEquals(-5.0, asDouble(eval("-value")));
    }

    @Test
    void negatesFloatVariable() {
        variables.set("value", 5.5f);
        assertEquals(-5.5, asDouble(eval("-value")));
    }

    @Test
    void negatesDoubleVariable() {
        variables.set("value", 5.5);
        assertEquals(-5.5, asDouble(eval("-value")));
    }

    @Test
    void negatesDoubleLiteral() {
        assertEquals(-5.5, asDouble(eval("-5.5")));
    }

    @Test
    void negatesStringOperand() {
        assertEquals(-5.0, asDouble(eval("-\"5\"")));
    }

    @Test
    void negatesBooleanOperands() {
        // Delta comparison: negating false yields -0.0, which is not strictly equal to 0.0
        assertEquals(-1.0, asDouble(eval("-true")), 0.0);
        assertEquals(0.0, asDouble(eval("-false")), 0.0);
    }

    @Test
    void isFiniteAcceptsInteger() {
        variables.set("value", 5);
        assertEquals(true, assertDoesNotThrow(() -> eval("IS_FINITE(value)")));
    }

    @Test
    void isInfiniteAcceptsInteger() {
        variables.set("value", 5);
        assertEquals(false, assertDoesNotThrow(() -> eval("IS_INFINITE(value)")));
    }

    @Test
    void isNaNAcceptsInteger() {
        variables.set("value", 5);
        assertEquals(false, assertDoesNotThrow(() -> eval("IS_NAN(value)")));
    }

    @Test
    void isFiniteKeepsDoubleSemantics() {
        assertEquals(true, eval("IS_FINITE(5.5)"));
        assertEquals(false, eval("IS_FINITE(inf)"));
        assertEquals(false, eval("IS_FINITE(nan)"));
    }

    @Test
    void isFiniteHandlesFloatVariable() {
        variables.set("value", 0.5f);
        assertEquals(true, eval("IS_FINITE(value)"));
        variables.set("value", Float.POSITIVE_INFINITY);
        assertEquals(false, eval("IS_FINITE(value)"));
    }

    @Test
    void isInfiniteKeepsDoubleSemantics() {
        assertEquals(true, eval("IS_INFINITE(inf)"));
        assertEquals(true, eval("IS_INFINITE(ninf)"));
        assertEquals(false, eval("IS_INFINITE(5.5)"));
        assertEquals(false, eval("IS_INFINITE(nan)"));
    }

    @Test
    void isInfiniteHandlesFloatVariable() {
        variables.set("value", Float.POSITIVE_INFINITY);
        assertEquals(true, eval("IS_INFINITE(value)"));
        variables.set("value", Float.NEGATIVE_INFINITY);
        assertEquals(true, eval("IS_INFINITE(value)"));
        variables.set("value", 0.5f);
        assertEquals(false, eval("IS_INFINITE(value)"));
    }

    @Test
    void isNaNKeepsDoubleSemantics() {
        assertEquals(true, eval("IS_NAN(nan)"));
        assertEquals(false, eval("IS_NAN(inf)"));
        assertEquals(false, eval("IS_NAN(5.5)"));
    }

    @Test
    void isNaNHandlesFloatVariable() {
        variables.set("value", Float.NaN);
        assertEquals(true, eval("IS_NAN(value)"));
        variables.set("value", 0.5f);
        assertEquals(false, eval("IS_NAN(value)"));
    }
}
