package org.hkijena.jipipe.api.automation;

import org.hkijena.jipipe.api.automation.operations.AutomationOperationUtils;
import org.hkijena.jipipe.plugins.expressions.JIPipeExpressionParameter;
import org.hkijena.jipipe.plugins.expressions.TableColumnSourceExpressionParameter;
import org.hkijena.jipipe.plugins.parameters.api.enums.JIPipeDynamicEnumParameter;
import org.hkijena.jipipe.plugins.parameters.library.quantities.Quantity;
import org.junit.jupiter.api.Test;

import java.awt.Color;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class AutomationUtilityHelpersTest {

    @Test
    void unsupportedTypeReturnsNull() {
        assertNull(AutomationOperationUtils.parseCompositeValue("x", String[].class));
    }

    @Test
    void colorAcceptsSixDigitHex() {
        Object parsed = AutomationOperationUtils.parseCompositeValue("#FF8000", Color.class);
        assertEquals(new Color(255, 128, 0), parsed);
    }

    @Test
    void colorAcceptsEightDigitHexWithAlpha() {
        Object parsed = AutomationOperationUtils.parseCompositeValue("#FF800080", Color.class);
        assertEquals(new Color(255, 128, 0, 128), parsed);
    }

    @Test
    void eightDigitHexIsAlphaLastNotAlphaFirst() {
        Color parsed = (Color) AutomationOperationUtils.parseCompositeValue("#FF800080", Color.class);
        assertEquals(128, parsed.getAlpha());
        assertEquals(255, parsed.getRed());
        assertNotEquals(new Color(128, 0, 128, 255), parsed);
    }

    @Test
    void pairParameterAcceptsTheJsonEncoding() {
        // set_parameter stores the converted value on a JIPipeMutableParameterAccess,
        // whose deep copy duplicates the value via the parameter type info
        // (copy construction). A raw String survives the first set but throws
        // "No such accessible constructor" on every later snapshot of the
        // project - so the converter must never hand back a raw String for a
        // pair parameter.
        Object parsed = AutomationOperationUtils.parseCompositeValue(
                "{\"key\": \"ExistingColumn\", \"value\": \"Area\"}",
                TableColumnSourceExpressionParameter.class);
        assertInstanceOf(TableColumnSourceExpressionParameter.class, parsed);
        TableColumnSourceExpressionParameter pair = (TableColumnSourceExpressionParameter) parsed;
        assertEquals(TableColumnSourceExpressionParameter.TableSourceType.ExistingColumn, pair.getKey());
        assertEquals("Area", pair.getValue().getExpression());
        // the value the set_parameter path stores must survive the deep copy
        // the project snapshot performs
        assertDoesNotThrow(() -> new TableColumnSourceExpressionParameter(pair));
    }

    @Test
    void pairParameterAcceptsABareValueAsColumnName() {
        Object parsed = AutomationOperationUtils.parseCompositeValue("Area", TableColumnSourceExpressionParameter.class);
        assertInstanceOf(TableColumnSourceExpressionParameter.class, parsed);
        TableColumnSourceExpressionParameter pair = (TableColumnSourceExpressionParameter) parsed;
        assertEquals(TableColumnSourceExpressionParameter.TableSourceType.ExistingColumn, pair.getKey());
        assertEquals("Area", pair.getValue().getExpression());
    }

    @Test
    void malformedPairNamesTheAcceptedEncoding() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> AutomationOperationUtils.parseCompositeValue("{\"key\": \"Nope\", \"value\": 1}",
                        TableColumnSourceExpressionParameter.class));
        assertTrue(e.getMessage().contains("ExistingColumn") || e.getMessage().contains("key"));
    }

    @Test
    void conversionRefusesAValueThatDoesNotFitTheParameterType() {
        // The last-line defense against the poisoned-parameter wedge: a value the
        // converter cannot decode into the parameter's type is refused at
        // set_parameter time, never stored raw (a stored type mismatch throws
        // "No such accessible constructor" inside every later project snapshot,
        // wedging all set_parameter calls of the project).
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> JIPipeAutomationAPI.convertParameterValue("Area", java.awt.Point.class));
        assertTrue(e.getMessage().contains("Point"));
        assertTrue(e.getMessage().contains("Area"));
        // a value that fits its declared type is kept (Object-typed parameter)
        assertEquals("Area", JIPipeAutomationAPI.convertParameterValue("Area", Object.class));
    }

    @Test
    void malformedColorNamesTheAcceptedEncoding() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> AutomationOperationUtils.parseCompositeValue("orange-ish", Color.class));
        assertTrue(e.getMessage().contains("#RRGGBB"));
    }

    @Test
    void expressionAcceptsAValidExpressionString() {
        Object parsed = AutomationOperationUtils.parseCompositeValue("x > 1", JIPipeExpressionParameter.class);
        assertInstanceOf(JIPipeExpressionParameter.class, parsed);
        assertEquals("x > 1", ((JIPipeExpressionParameter) parsed).getExpression());
    }

    @Test
    void malformedExpressionNamesTheAcceptedEncoding() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> AutomationOperationUtils.parseCompositeValue("(x > 1", JIPipeExpressionParameter.class));
        assertTrue(e.getMessage().contains("expression"));
    }

    @Test
    void quantityAcceptsValueAndUnit() {
        Object parsed = AutomationOperationUtils.parseCompositeValue("5 px", Quantity.class);
        assertEquals(new Quantity(5, "px"), parsed);
    }

    @Test
    void quantityAcceptsABareValue() {
        Object parsed = AutomationOperationUtils.parseCompositeValue("2.5", Quantity.class);
        assertEquals(new Quantity(2.5, ""), parsed);
    }

    @Test
    void malformedQuantityNamesTheAcceptedEncoding() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> AutomationOperationUtils.parseCompositeValue("a lot", Quantity.class));
        assertTrue(e.getMessage().contains("<value> <unit>"));
    }

    @Test
    void dynamicEnumAcceptsARegisteredItem() {
        Object parsed = AutomationOperationUtils.parseCompositeValue("beta", TestItemsEnumParameter.class);
        assertInstanceOf(TestItemsEnumParameter.class, parsed);
        assertEquals("beta", ((TestItemsEnumParameter) parsed).getValue());
    }

    @Test
    void malformedDynamicEnumNamesTheRegisteredItems() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> AutomationOperationUtils.parseCompositeValue("gamma", TestItemsEnumParameter.class));
        assertTrue(e.getMessage().contains("alpha, beta"));
    }

    /**
     * Test double of a dynamic enum parameter whose items are registered in the constructor
     * (the shape of e.g. JIPipeModernThemeStyleParameter).
     */
    private static final class TestItemsEnumParameter extends JIPipeDynamicEnumParameter<String> {
        public TestItemsEnumParameter() {
            setAllowedValues(List.of("alpha", "beta"));
        }
    }

    @Test
    void keySummarySortsAndJoinsKeys() {
        String summary = JIPipeAutomationAPI.summarizeParameterKeys(
                java.util.Set.of("b-key", "a-key", "c/key"));
        assertEquals("a-key, b-key, c/key", summary);
    }

    @Test
    void keySummaryCapsAtThirtyKeysAndCountsTheRest() {
        java.util.Set<String> keys = new java.util.LinkedHashSet<>();
        for (int i = 0; i < 35; i++) {
            keys.add(String.format("key-%02d", i));
        }
        String summary = JIPipeAutomationAPI.summarizeParameterKeys(keys);
        assertTrue(summary.contains("key-00, key-01"), "the summary must be sorted: " + summary);
        assertTrue(summary.contains("key-29"), "the first 30 keys must be listed: " + summary);
        assertFalse(summary.contains("key-30,"), "key 31 must not be listed: " + summary);
        assertTrue(summary.contains("and 5 more"), "the summary must count the omitted keys: " + summary);
    }
}
