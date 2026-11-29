package org.hkijena.jipipe.api.acp;

import com.agentclientprotocol.sdk.spec.AcpSchema.BooleanPropertySchema;
import com.agentclientprotocol.sdk.spec.AcpSchema.ElicitationPropertySchema;
import com.agentclientprotocol.sdk.spec.AcpSchema.ElicitationSchema;
import com.agentclientprotocol.sdk.spec.AcpSchema.EnumOption;
import com.agentclientprotocol.sdk.spec.AcpSchema.IntegerPropertySchema;
import com.agentclientprotocol.sdk.spec.AcpSchema.MultiSelectItems;
import com.agentclientprotocol.sdk.spec.AcpSchema.MultiSelectPropertySchema;
import com.agentclientprotocol.sdk.spec.AcpSchema.NumberPropertySchema;
import com.agentclientprotocol.sdk.spec.AcpSchema.StringPropertySchema;
import com.agentclientprotocol.sdk.spec.AcpSchema.TitledMultiSelectItems;
import com.agentclientprotocol.sdk.spec.AcpSchema.UntitledMultiSelectItems;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * The pure translation of an ACP elicitation form: the agent's restricted
 * JSON Schema (flat object, primitive properties, enum or oneOf/anyOf
 * choices) becomes a list of {@link AcpElicitationField renderable fields},
 * and the user's raw widget values are validated and converted back into the
 * typed content map the {@code accept} outcome carries.
 * <p>
 * All rendering decisions live here, not in the desktop card, so the card
 * only lays out widgets. Engine-level (no Swing) and therefore unit-testable.
 * <p>
 * <b>Schema subset.</b> Mirrors the ACP elicitation schema: strings (text, or
 * one choice via {@code enum}/{@code oneOf}), numbers, integers, booleans, and
 * multi selects ({@code enum}/{@code anyOf}). A property of a type this
 * implementation does not render is kept as a non-renderable field: it is
 * never shown, and when it is required the form cannot be submitted (the
 * presenter then declines with an explanation) rather than sending an answer
 * that violates the schema.
 * <p>
 * <b>Pattern safety.</b> An agent supplies {@code pattern}; it is evaluated
 * with a length cap and anchored matching against the user's input, and a
 * malformed or over-long pattern fails the field as a validation error rather
 * than blocking the UI.
 */
public final class AcpElicitationForm {

    /** The longest {@code pattern} that is compiled; longer ones fail the field. */
    static final int MAX_PATTERN_LENGTH = 512;

    /** The longest user input a {@code pattern} is evaluated against. */
    static final int MAX_PATTERN_INPUT_LENGTH = 8192;

    private final List<AcpElicitationField> fields;

    private AcpElicitationForm(List<AcpElicitationField> fields) {
        this.fields = List.copyOf(fields);
    }

    /**
     * Maps an agent's elicitation schema to the form's fields, in the schema's
     * property order.
     *
     * @param schema the agent's requested schema, or null (an empty form)
     * @return the form, never null
     */
    public static AcpElicitationForm of(ElicitationSchema schema) {
        List<AcpElicitationField> fields = new ArrayList<>();
        if (schema != null && schema.properties() != null) {
            List<String> required = schema.required() != null ? schema.required() : List.of();
            for (Map.Entry<String, ElicitationPropertySchema> entry : schema.properties().entrySet()) {
                fields.add(field(entry.getKey(), entry.getValue(), required.contains(entry.getKey())));
            }
        }
        return new AcpElicitationForm(fields);
    }

    private static AcpElicitationField field(String name, ElicitationPropertySchema property, boolean required) {
        if (property instanceof StringPropertySchema schema) {
            return stringField(name, schema, required);
        }
        if (property instanceof NumberPropertySchema schema) {
            return new AcpElicitationField(name, schema.title(), schema.description(),
                    AcpElicitationField.Kind.NUMBER, List.of(), List.of(),
                    schema.defaultValue(), schema.minimum(), schema.maximum(),
                    null, null, null,
                    required, true);
        }
        if (property instanceof IntegerPropertySchema schema) {
            return new AcpElicitationField(name, schema.title(), schema.description(),
                    AcpElicitationField.Kind.INTEGER, List.of(), List.of(),
                    schema.defaultValue(), schema.minimum(), schema.maximum(),
                    null, null, null, required, true);
        }
        if (property instanceof BooleanPropertySchema schema) {
            return new AcpElicitationField(name, schema.title(), schema.description(),
                    AcpElicitationField.Kind.BOOLEAN, List.of(), List.of(),
                    schema.defaultValue(), null, null, null, null, null, required, true);
        }
        if (property instanceof MultiSelectPropertySchema schema) {
            List<String> choices = new ArrayList<>();
            List<String> labels = new ArrayList<>();
            MultiSelectItems items = schema.items();
            if (items instanceof TitledMultiSelectItems titled && titled.anyOf() != null) {
                for (EnumOption option : titled.anyOf()) {
                    choices.add(option.constValue());
                    labels.add(option.title() != null ? option.title() : option.constValue());
                }
            } else if (items instanceof UntitledMultiSelectItems untitled && untitled.enumValues() != null) {
                for (String value : untitled.enumValues()) {
                    choices.add(value);
                    labels.add(value);
                }
            }
            return new AcpElicitationField(name, schema.title(), schema.description(),
                    AcpElicitationField.Kind.MULTI_CHOICE, choices, labels,
                    schema.defaultValues(), schema.minItems(), schema.maxItems(),
                    null, null, null, required, !choices.isEmpty());
        }
        // A property type this implementation does not render (an unknown
        // schema from a newer agent, preserved but never rendered).
        return new AcpElicitationField(name, null, null, AcpElicitationField.Kind.UNSUPPORTED,
                List.of(), List.of(), null, null, null, null, null, null, required, false);
    }

    private static AcpElicitationField stringField(String name, StringPropertySchema schema, boolean required) {
        List<String> choices = new ArrayList<>();
        List<String> labels = new ArrayList<>();
        if (schema.oneOf() != null && !schema.oneOf().isEmpty()) {
            for (EnumOption option : schema.oneOf()) {
                choices.add(option.constValue());
                labels.add(option.title() != null ? option.title() : option.constValue());
            }
        } else if (schema.enumValues() != null && !schema.enumValues().isEmpty()) {
            for (String value : schema.enumValues()) {
                choices.add(value);
                labels.add(value);
            }
        }
        AcpElicitationField.Kind kind = choices.isEmpty()
                ? AcpElicitationField.Kind.TEXT
                : AcpElicitationField.Kind.SINGLE_CHOICE;
        // A declared format is a constraint the form does not evaluate; it is
        // surfaced in the description so the user at least sees it (the agent
        // re-validates the accepted answer as defense in depth).
        String description = schema.description();
        if (schema.format() != null && !schema.format().isBlank()) {
            description = (description != null && !description.isBlank() ? description + " " : "")
                    + "(expected format: " + schema.format() + ")";
        }
        return new AcpElicitationField(name, schema.title(), description, kind,
                choices, labels, schema.defaultValue(), null, null,
                schema.minLength(), schema.maxLength(), schema.pattern(), required, true);
    }

    /** @return the form's fields, in the schema's property order, never null */
    public List<AcpElicitationField> fields() {
        return fields;
    }

    /**
     * @return the names of the required fields this form cannot render, which
     *         make an {@code accept} impossible (the presenter declines)
     */
    public List<String> requiredUnrenderableFields() {
        List<String> names = new ArrayList<>();
        for (AcpElicitationField field : fields) {
            if (field.required() && !field.renderable()) {
                names.add(field.name());
            }
        }
        return names;
    }

    /**
     * Whether the user's raw values satisfy the schema (the Submit gate). A
     * required-but-unrenderable field always blocks it.
     *
     * @param raw the field name to the widget value
     * @return true when {@link #validate} would succeed
     */
    public boolean isSubmittable(Map<String, Object> raw) {
        try {
            validate(raw);
            return true;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    /**
     * Validates the user's raw values and converts them to the typed content
     * map an {@code accept} outcome carries: strings, booleans, integers,
     * numbers, and lists of strings. An optional field left blank is omitted.
     *
     * @param raw the field name to the widget value
     * @return the content, in field order
     * @throws IllegalArgumentException with a user-facing message naming the
     *                                  offending field when a value does not
     *                                  satisfy the schema
     */
    public Map<String, Object> validate(Map<String, Object> raw) {
        Map<String, Object> content = new LinkedHashMap<>();
        List<String> unrenderable = requiredUnrenderableFields();
        if (!unrenderable.isEmpty()) {
            throw new IllegalArgumentException("This question asks for " + unrenderable
                    + ", which JIPipe cannot display. Decline it and ask the agent to use a supported form.");
        }
        for (AcpElicitationField field : fields) {
            if (!field.renderable()) {
                continue; // optional unknown field: nothing to send
            }
            Object value = raw != null ? raw.get(field.name()) : null;
            Object typed = typedValue(field, value);
            if (typed != null) {
                content.put(field.name(), typed);
            }
        }
        return content;
    }

    private static Object typedValue(AcpElicitationField field, Object value) {
        String label = field.title() != null ? field.title() : field.name();
        switch (field.kind()) {
            case TEXT:
                return textValue(field, label, value);
            case SINGLE_CHOICE: {
                if (isBlank(value)) {
                    if (field.required()) {
                        throw new IllegalArgumentException(label + ": choose one of the options.");
                    }
                    return null;
                }
                String text = String.valueOf(value);
                if (!field.choices().contains(text)) {
                    throw new IllegalArgumentException(label + ": '" + text + "' is not one of the offered options.");
                }
                return text;
            }
            case INTEGER: {
                if (isBlank(value)) {
                    if (field.required()) {
                        throw new IllegalArgumentException(label + ": a whole number is required.");
                    }
                    return null;
                }
                long number;
                try {
                    number = Long.parseLong(String.valueOf(value).trim());
                } catch (NumberFormatException e) {
                    throw new IllegalArgumentException(label + ": enter a whole number.");
                }
                if (field.minimum() != null && number < field.minimum().longValue()) {
                    throw new IllegalArgumentException(label + ": must be at least " + field.minimum().longValue() + ".");
                }
                if (field.maximum() != null && number > field.maximum().longValue()) {
                    throw new IllegalArgumentException(label + ": must be at most " + field.maximum().longValue() + ".");
                }
                return number;
            }
            case NUMBER: {
                if (isBlank(value)) {
                    if (field.required()) {
                        throw new IllegalArgumentException(label + ": a number is required.");
                    }
                    return null;
                }
                double number;
                try {
                    number = Double.parseDouble(String.valueOf(value).trim());
                } catch (NumberFormatException e) {
                    throw new IllegalArgumentException(label + ": enter a number.");
                }
                if (!Double.isFinite(number)) {
                    // NaN and the infinities parse as doubles but cannot be
                    // serialized to JSON: refuse them here instead of failing
                    // the protocol far away from the cause.
                    throw new IllegalArgumentException(label + ": enter a finite number.");
                }
                if (field.minimum() != null && number < field.minimum().doubleValue()) {
                    throw new IllegalArgumentException(label + ": must be at least " + field.minimum() + ".");
                }
                if (field.maximum() != null && number > field.maximum().doubleValue()) {
                    throw new IllegalArgumentException(label + ": must be at most " + field.maximum() + ".");
                }
                return number;
            }
            case BOOLEAN:
                if (value instanceof Boolean bool) {
                    return bool;
                }
                return value == null ? Boolean.FALSE : Boolean.valueOf(String.valueOf(value));
            case MULTI_CHOICE: {
                List<String> picked = pickedValues(value);
                if (picked.isEmpty() && field.required()) {
                    throw new IllegalArgumentException(label + ": choose at least one option.");
                }
                for (String pickedValue : picked) {
                    if (!field.choices().contains(pickedValue)) {
                        throw new IllegalArgumentException(label + ": '" + pickedValue
                                + "' is not one of the offered options.");
                    }
                }
                if (field.minimum() != null && picked.size() < field.minimum().longValue()) {
                    throw new IllegalArgumentException(label + ": choose at least " + field.minimum().longValue() + ".");
                }
                if (field.maximum() != null && picked.size() > field.maximum().longValue()) {
                    throw new IllegalArgumentException(label + ": choose at most " + field.maximum().longValue() + ".");
                }
                return picked.isEmpty() ? null : List.copyOf(picked);
            }
            case UNSUPPORTED:
            default:
                return null;
        }
    }

    private static Object textValue(AcpElicitationField field, String label, Object value) {
        if (value == null) {
            if (field.required()) {
                throw new IllegalArgumentException(label + " is required.");
            }
            return null;
        }
        String text = String.valueOf(value);
        if (text.isBlank()) {
            if (field.required()) {
                throw new IllegalArgumentException(label + " is required.");
            }
            return null;
        }
        if (field.minLength() != null && text.length() < field.minLength().longValue()) {
            throw new IllegalArgumentException(label + ": at least " + field.minLength().longValue() + " characters.");
        }
        if (field.maxLength() != null && text.length() > field.maxLength().longValue()) {
            throw new IllegalArgumentException(label + ": at most " + field.maxLength().longValue() + " characters.");
        }
        if (field.pattern() != null && !field.pattern().isBlank()) {
            checkPattern(field.pattern(), text, label);
        }
        return text;
    }

    /**
     * Evaluates the agent's pattern against the whole input, bounded: an
     * over-long pattern or input, or a pattern that does not compile, fails
     * the field as a validation error instead of blocking the UI.
     */
    private static void checkPattern(String pattern, String text, String label) {
        if (pattern.length() > MAX_PATTERN_LENGTH) {
            throw new IllegalArgumentException(label + ": the agent's validation rule is too long to evaluate.");
        }
        if (text.length() > MAX_PATTERN_INPUT_LENGTH) {
            throw new IllegalArgumentException(label + ": the value is too long to validate.");
        }
        try {
            Matcher matcher = Pattern.compile(pattern).matcher(text);
            if (!matcher.matches()) {
                throw new IllegalArgumentException(label + ": the value does not match the required format.");
            }
        } catch (PatternSyntaxException e) {
            throw new IllegalArgumentException(label + ": the agent's validation rule is invalid.");
        }
    }

    private static List<String> pickedValues(Object value) {
        if (value == null) {
            return List.of();
        }
        LinkedHashSet<String> picked = new LinkedHashSet<>();
        if (value instanceof Iterable<?> iterable) {
            for (Object item : iterable) {
                if (item != null && !String.valueOf(item).isBlank()) {
                    picked.add(String.valueOf(item));
                }
            }
        } else if (!String.valueOf(value).isBlank()) {
            picked.add(String.valueOf(value));
        }
        return Collections.unmodifiableList(new ArrayList<>(picked));
    }

    private static boolean isBlank(Object value) {
        return value == null || String.valueOf(value).isBlank();
    }
}