package org.hkijena.jipipe.api.automation;

import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.api.automation.operations.AutomationOperationUtils;
import org.hkijena.jipipe.plugins.expressions.JIPipeExpressionParameter;
import org.hkijena.jipipe.plugins.expressions.TableColumnSourceExpressionParameter;
import org.hkijena.jipipe.plugins.parameters.api.enums.JIPipeDynamicEnumParameter;
import org.hkijena.jipipe.plugins.parameters.library.markup.HTMLText;
import org.hkijena.jipipe.plugins.parameters.library.primitives.optional.OptionalIntegerParameter;
import org.hkijena.jipipe.plugins.parameters.library.primitives.optional.OptionalTextAnnotationNameParameter;
import org.hkijena.jipipe.plugins.parameters.library.quantities.Quantity;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.awt.Color;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class AutomationUtilityHelpersTest {

    @BeforeAll
    static void ensureJIPipe() {
        // The deep-copy survival assertions duplicate parameters through the
        // JIPipe registry (the same path a project snapshot takes)
        JIPipe.ensureInstance();
    }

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

    /**
     * The optional-parameter contract (the field bug behind "the agent could
     * not annotate the data"): an optional parameter (for example an import
     * node's title-annotation, an OptionalTextAnnotationNameParameter) accepts
     * a plain content value, which ENABLES the parameter and stores the
     * content. This mirrors what query_node displays for an enabled optional
     * parameter (the content's text description), so what an agent reads is
     * what it can write. Before the fix every encoding was refused and the
     * annotation could not be created through MCP at all.
     */
    @Test
    void optionalParameterAcceptsPlainContentAndEnables() {
        Object converted = JIPipeAutomationAPI.convertParameterValue("Image",
                OptionalTextAnnotationNameParameter.class);
        assertInstanceOf(OptionalTextAnnotationNameParameter.class, converted);
        OptionalTextAnnotationNameParameter parameter = (OptionalTextAnnotationNameParameter) converted;
        assertTrue(parameter.isEnabled(), "a plain content value enables the optional parameter");
        assertEquals("Image", parameter.getContent());
        // the value the set_parameter path stores must survive the deep copy
        // the project snapshot performs
        assertDoesNotThrow(() -> new OptionalTextAnnotationNameParameter(parameter));
        assertEquals("Image", new OptionalTextAnnotationNameParameter(parameter).getContent());
    }

    /**
     * The full optional-parameter form is the project-file JSON
     * ({"content": ..., "enabled": ...}, the shape JIPipeOptionalParameter's
     * own serializer writes); "value" is accepted as the content alias
     * because the display readers of other parameter types use it.
     */
    @Test
    void optionalParameterAcceptsTheProjectFileJsonObject() {
        OptionalTextAnnotationNameParameter disabled = (OptionalTextAnnotationNameParameter) JIPipeAutomationAPI
                .convertParameterValue("{\"enabled\": false, \"content\": \"Image\"}",
                        OptionalTextAnnotationNameParameter.class);
        assertFalse(disabled.isEnabled(), "the JSON form sets the enabled flag verbatim");
        assertEquals("Image", disabled.getContent());

        OptionalTextAnnotationNameParameter aliased = (OptionalTextAnnotationNameParameter) JIPipeAutomationAPI
                .convertParameterValue("{\"enabled\": true, \"value\": \"Image\"}",
                        OptionalTextAnnotationNameParameter.class);
        assertTrue(aliased.isEnabled(), "the JSON form sets the enabled flag verbatim");
        assertEquals("Image", aliased.getContent(), "'value' is accepted as the content alias");
    }

    /**
     * The content of an optional parameter is converted to the content class
     * (the same encodings a bare parameter of that class accepts).
     */
    @Test
    void optionalParameterConvertsTheContentToTheContentClass() {
        OptionalIntegerParameter parameter = (OptionalIntegerParameter) JIPipeAutomationAPI
                .convertParameterValue("5", OptionalIntegerParameter.class);
        assertTrue(parameter.isEnabled());
        assertEquals(5, (int) parameter.getContent());

        assertThrows(IllegalArgumentException.class,
                () -> JIPipeAutomationAPI.convertParameterValue("not-a-number", OptionalIntegerParameter.class),
                "a content that the content class refuses must refuse the whole value");
    }

    @Test
    void htmlTextParameterTakesFormattedHtml() {
        String html = "<html><head></head><body><p>A <b>bold</b> summary</p></body></html>";
        HTMLText converted = (HTMLText) JIPipeAutomationAPI.convertParameterValue(html, HTMLText.class);
        assertEquals(html, converted.getHtml());
    }

    @Test
    void htmlTextParameterWrapsPlainText() {
        HTMLText converted = (HTMLText) JIPipeAutomationAPI.convertParameterValue("A <b>bold</b> summary", HTMLText.class);
        assertEquals("<html><head></head><body>A <b>bold</b> summary</body></html>", converted.getHtml());
    }
}
