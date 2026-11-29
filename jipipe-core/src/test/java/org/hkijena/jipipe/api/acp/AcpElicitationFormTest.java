package org.hkijena.jipipe.api.acp;

import com.agentclientprotocol.sdk.spec.AcpSchema.BooleanPropertySchema;
import com.agentclientprotocol.sdk.spec.AcpSchema.ElicitationSchema;
import com.agentclientprotocol.sdk.spec.AcpSchema.EnumOption;
import com.agentclientprotocol.sdk.spec.AcpSchema.IntegerPropertySchema;
import com.agentclientprotocol.sdk.spec.AcpSchema.MultiSelectPropertySchema;
import com.agentclientprotocol.sdk.spec.AcpSchema.NumberPropertySchema;
import com.agentclientprotocol.sdk.spec.AcpSchema.StringPropertySchema;
import com.agentclientprotocol.sdk.spec.AcpSchema.TitledMultiSelectItems;
import com.agentclientprotocol.sdk.spec.AcpSchema.UntitledMultiSelectItems;
import com.agentclientprotocol.sdk.spec.AcpSchema.UnknownElicitationPropertySchema;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Engine-level tests for the elicitation form mapper: the pure translation
 * between the agent's restricted JSON Schema and the field model the desktop
 * card renders, plus the validation of the user's raw answers. No Swing.
 */
class AcpElicitationFormTest {

    @Test
    void oneOfSingleSelectCarriesConstsAndTitles() {
        Map<String, com.agentclientprotocol.sdk.spec.AcpSchema.ElicitationPropertySchema> properties = new LinkedHashMap<>();
        properties.put("strategy", StringPropertySchema.singleSelect("Strategy", List.of(
                new EnumOption("conservative", "Conservative"),
                new EnumOption("balanced", "Balanced (Recommended)"))));
        AcpElicitationForm form = AcpElicitationForm.of(new ElicitationSchema(properties, List.of("strategy")));

        assertEquals(1, form.fields().size());
        AcpElicitationField field = form.fields().get(0);
        assertEquals(AcpElicitationField.Kind.SINGLE_CHOICE, field.kind());
        assertEquals(List.of("conservative", "balanced"), field.choices());
        assertEquals(List.of("Conservative", "Balanced (Recommended)"), field.choiceLabels());
        assertEquals("Strategy", field.title());
        assertTrue(field.required());
        assertTrue(field.renderable());
    }

    @Test
    void enumOnlyStringIsASingleChoiceWithValuesAsLabels() {
        Map<String, com.agentclientprotocol.sdk.spec.AcpSchema.ElicitationPropertySchema> properties = new LinkedHashMap<>();
        properties.put("color", new StringPropertySchema("string", "Color", null, "Red", null, null,
                null, null, List.of("Red", "Green"), null, null));
        AcpElicitationForm form = AcpElicitationForm.of(new ElicitationSchema(properties, null));

        AcpElicitationField field = form.fields().get(0);
        assertEquals(AcpElicitationField.Kind.SINGLE_CHOICE, field.kind());
        assertEquals(List.of("Red", "Green"), field.choices());
        assertEquals(List.of("Red", "Green"), field.choiceLabels());
        assertEquals("Red", field.defaultValue());
    }

    @Test
    void plainStringIsText() {
        Map<String, com.agentclientprotocol.sdk.spec.AcpSchema.ElicitationPropertySchema> properties = new LinkedHashMap<>();
        properties.put("name", StringPropertySchema.text("Name"));
        AcpElicitationForm form = AcpElicitationForm.of(new ElicitationSchema(properties, null));

        assertEquals(AcpElicitationField.Kind.TEXT, form.fields().get(0).kind());
    }

    @Test
    void textLengthBoundsAreEnforced() {
        Map<String, com.agentclientprotocol.sdk.spec.AcpSchema.ElicitationPropertySchema> properties = new LinkedHashMap<>();
        properties.put("name", new StringPropertySchema("string", "Name", null, null,
                2, 4, null, null, null, null, null));
        AcpElicitationForm form = AcpElicitationForm.of(new ElicitationSchema(properties, List.of("name")));

        Map<String, Object> content = form.validate(Map.of("name", "abc"));
        assertEquals(Map.of("name", "abc"), content);

        IllegalArgumentException tooShort = assertThrows(IllegalArgumentException.class,
                () -> form.validate(Map.of("name", "a")));
        assertTrue(tooShort.getMessage().contains("Name"));

        assertThrows(IllegalArgumentException.class, () -> form.validate(Map.of("name", "abcde")));

        // a blank required field is rejected with the field title in the message
        IllegalArgumentException blank = assertThrows(IllegalArgumentException.class,
                () -> form.validate(Map.of("name", "  ")));
        assertTrue(blank.getMessage().contains("Name"));
    }

    @Test
    void integerAcceptsOnlyWholeNumbersWithinBounds() {
        Map<String, com.agentclientprotocol.sdk.spec.AcpSchema.ElicitationPropertySchema> properties = new LinkedHashMap<>();
        properties.put("port", new IntegerPropertySchema("integer", "Port", null, 3000L,
                1024L, 65535L, null));
        AcpElicitationForm form = AcpElicitationForm.of(new ElicitationSchema(properties, List.of("port")));

        assertEquals(Map.of("port", 8080L), form.validate(Map.of("port", "8080")));

        IllegalArgumentException fraction = assertThrows(IllegalArgumentException.class,
                () -> form.validate(Map.of("port", "4.2")));
        assertTrue(fraction.getMessage().contains("Port"));

        assertThrows(IllegalArgumentException.class, () -> form.validate(Map.of("port", "80")));
        assertThrows(IllegalArgumentException.class, () -> form.validate(Map.of("port", "not a number")));
    }

    @Test
    void numberAcceptsFractionsWithinBounds() {
        Map<String, com.agentclientprotocol.sdk.spec.AcpSchema.ElicitationPropertySchema> properties = new LinkedHashMap<>();
        properties.put("threshold", new NumberPropertySchema("number", "Threshold", null, null,
                0.0, 1.0, null));
        AcpElicitationForm form = AcpElicitationForm.of(new ElicitationSchema(properties, null));

        assertEquals(Map.of("threshold", 0.5), form.validate(Map.of("threshold", "0.5")));
        assertThrows(IllegalArgumentException.class, () -> form.validate(Map.of("threshold", "1.5")));
        assertThrows(IllegalArgumentException.class, () -> form.validate(Map.of("threshold", "abc")));
    }

    @Test
    void booleanProducesABoolean() {
        Map<String, com.agentclientprotocol.sdk.spec.AcpSchema.ElicitationPropertySchema> properties = new LinkedHashMap<>();
        properties.put("enableLogging", new BooleanPropertySchema("boolean", "Enable logging",
                null, Boolean.TRUE, null));
        AcpElicitationForm form = AcpElicitationForm.of(new ElicitationSchema(properties, null));

        assertEquals(Map.of("enableLogging", Boolean.FALSE), form.validate(Map.of("enableLogging", Boolean.FALSE)));
        assertEquals(Boolean.TRUE, form.fields().get(0).defaultValue());
    }

    @Test
    void multiSelectProducesAValidatedList() {
        Map<String, com.agentclientprotocol.sdk.spec.AcpSchema.ElicitationPropertySchema> properties = new LinkedHashMap<>();
        properties.put("colors", new MultiSelectPropertySchema("array", "Colors", null, null,
                new TitledMultiSelectItems(List.of(new EnumOption("red", "Red"), new EnumOption("green", "Green"))),
                1L, 2L, null));
        AcpElicitationForm form = AcpElicitationForm.of(new ElicitationSchema(properties, List.of("colors")));

        assertEquals(Map.of("colors", List.of("red", "green")), form.validate(Map.of("colors", List.of("red", "green"))));

        IllegalArgumentException empty = assertThrows(IllegalArgumentException.class,
                () -> form.validate(Map.of("colors", List.of())));
        assertTrue(empty.getMessage().contains("Colors"));

        IllegalArgumentException unknown = assertThrows(IllegalArgumentException.class,
                () -> form.validate(Map.of("colors", List.of("blue"))));
        assertTrue(unknown.getMessage().contains("Colors"));
    }

    @Test
    void untitledMultiSelectUsesPlainEnumValues() {
        Map<String, com.agentclientprotocol.sdk.spec.AcpSchema.ElicitationPropertySchema> properties = new LinkedHashMap<>();
        properties.put("colors", new MultiSelectPropertySchema("array", "Colors", null, null,
                new UntitledMultiSelectItems("string", List.of("Red", "Green")), null, null, null));
        AcpElicitationForm form = AcpElicitationForm.of(new ElicitationSchema(properties, null));

        AcpElicitationField field = form.fields().get(0);
        assertEquals(AcpElicitationField.Kind.MULTI_CHOICE, field.kind());
        assertEquals(List.of("Red", "Green"), field.choices());
        assertEquals(Map.of("colors", List.of("Green")), form.validate(Map.of("colors", List.of("Green"))));
    }

    @Test
    void unknownPropertyIsNotRenderableAndBlocksSubmitWhenRequired() {
        Map<String, com.agentclientprotocol.sdk.spec.AcpSchema.ElicitationPropertySchema> properties = new LinkedHashMap<>();
        properties.put("future", new UnknownElicitationPropertySchema("future-type", Map.of()));
        AcpElicitationForm form = AcpElicitationForm.of(new ElicitationSchema(properties, List.of("future")));

        AcpElicitationField field = form.fields().get(0);
        assertFalse(field.renderable());
        assertEquals(List.of("future"), form.requiredUnrenderableFields());
        assertFalse(form.isSubmittable(Map.of()));
        // validating must refuse rather than send an answer that violates the schema
        assertThrows(IllegalArgumentException.class, () -> form.validate(Map.of()));
    }

    @Test
    void optionalUnknownPropertyIsSkippedAndOptionalBlankFieldsAreOmitted() {
        Map<String, com.agentclientprotocol.sdk.spec.AcpSchema.ElicitationPropertySchema> properties = new LinkedHashMap<>();
        properties.put("name", StringPropertySchema.text("Name"));
        properties.put("future", new UnknownElicitationPropertySchema("future-type", Map.of()));
        properties.put("nickname", StringPropertySchema.text("Nickname"));
        AcpElicitationForm form = AcpElicitationForm.of(new ElicitationSchema(properties, List.of("name")));

        assertTrue(form.requiredUnrenderableFields().isEmpty());
        Map<String, Object> content = form.validate(Map.of("name", "Ada", "nickname", ""));
        assertEquals(Map.of("name", "Ada"), content);
        assertTrue(form.isSubmittable(Map.of("name", "Ada")));
        assertFalse(form.isSubmittable(Map.of()));
    }

    @Test
    void patternIsEvaluatedBoundedAndSafe() {
        Map<String, com.agentclientprotocol.sdk.spec.AcpSchema.ElicitationPropertySchema> properties = new LinkedHashMap<>();
        properties.put("code", new StringPropertySchema("string", "Code", null, null,
                null, null, "[a-c]{3}", null, null, null, null));
        AcpElicitationForm form = AcpElicitationForm.of(new ElicitationSchema(properties, null));

        assertEquals(Map.of("code", "abc"), form.validate(Map.of("code", "abc")));
        assertThrows(IllegalArgumentException.class, () -> form.validate(Map.of("code", "xyz")));

        // a pathological pattern must fail the field (a validation error), never hang
        Map<String, com.agentclientprotocol.sdk.spec.AcpSchema.ElicitationPropertySchema> evil = new LinkedHashMap<>();
        evil.put("code", new StringPropertySchema("string", "Code", null, null,
                null, null, "(a+)+$", null, null, null, null));
        AcpElicitationForm evilForm = AcpElicitationForm.of(new ElicitationSchema(evil, null));
        assertTimeoutPreemptively(java.time.Duration.ofSeconds(5), () ->
                assertThrows(IllegalArgumentException.class, () -> evilForm.validate(Map.of("code", "aaaaaaaaaaaaaaaaaaaaaaaaaaaa!"))));

        // an over-long pattern is rejected up front, not compiled
        Map<String, com.agentclientprotocol.sdk.spec.AcpSchema.ElicitationPropertySchema> longPattern = new LinkedHashMap<>();
        longPattern.put("code", new StringPropertySchema("string", "Code", null, null,
                null, null, "a".repeat(600), null, null, null, null));
        AcpElicitationForm longForm = AcpElicitationForm.of(new ElicitationSchema(longPattern, null));
        assertThrows(IllegalArgumentException.class, () -> longForm.validate(Map.of("code", "a")));
    }

    @Test
    void singleChoiceRejectsForeignValues() {
        Map<String, com.agentclientprotocol.sdk.spec.AcpSchema.ElicitationPropertySchema> properties = new LinkedHashMap<>();
        properties.put("strategy", StringPropertySchema.singleSelect("Strategy", List.of(
                new EnumOption("conservative", "Conservative"))));
        AcpElicitationForm form = AcpElicitationForm.of(new ElicitationSchema(properties, List.of("strategy")));

        IllegalArgumentException foreign = assertThrows(IllegalArgumentException.class,
                () -> form.validate(Map.of("strategy", "aggressive")));
        assertTrue(foreign.getMessage().contains("Strategy"));
    }

    @Test
    void requiredFieldMissingIsRejected() {
        Map<String, com.agentclientprotocol.sdk.spec.AcpSchema.ElicitationPropertySchema> properties = new LinkedHashMap<>();
        properties.put("name", StringPropertySchema.text("Name"));
        AcpElicitationForm form = AcpElicitationForm.of(new ElicitationSchema(properties, List.of("name")));

        assertFalse(form.isSubmittable(Map.of()));
        IllegalArgumentException missing = assertThrows(IllegalArgumentException.class,
                () -> form.validate(Map.of()));
        assertTrue(missing.getMessage().contains("Name"));
    }

    @Test
    void numberRejectsNonFiniteValues() {
        Map<String, com.agentclientprotocol.sdk.spec.AcpSchema.ElicitationPropertySchema> properties = new LinkedHashMap<>();
        properties.put("threshold", new NumberPropertySchema("number", "Threshold", null, null,
                null, null, null));
        AcpElicitationForm form = AcpElicitationForm.of(new ElicitationSchema(properties, null));

        // NaN and the infinities parse as doubles but cannot be serialized to
        // JSON: the accept must refuse them instead of failing the protocol.
        assertThrows(IllegalArgumentException.class, () -> form.validate(Map.of("threshold", "NaN")));
        assertThrows(IllegalArgumentException.class, () -> form.validate(Map.of("threshold", "Infinity")));
        assertThrows(IllegalArgumentException.class, () -> form.validate(Map.of("threshold", "-Infinity")));
        assertThrows(IllegalArgumentException.class, () -> form.validate(Map.of("threshold", "1e400")));
    }

    @Test
    void stringFormatIsSurfacedInTheDescription() {
        Map<String, com.agentclientprotocol.sdk.spec.AcpSchema.ElicitationPropertySchema> properties = new LinkedHashMap<>();
        properties.put("email", new StringPropertySchema("string", "Email", "Where to notify you", null,
                null, null, null, "email", null, null, null));
        AcpElicitationForm form = AcpElicitationForm.of(new ElicitationSchema(properties, null));

        AcpElicitationField field = form.fields().get(0);
        // The constraint is not silently dropped: the user at least sees it.
        assertTrue(field.description().contains("email"),
                "the description should surface the format, was: " + field.description());
        assertTrue(field.description().contains("Where to notify you"));
    }
}
