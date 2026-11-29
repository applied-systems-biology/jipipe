package org.hkijena.jipipe.api.acp;

import java.util.List;
import java.util.Map;

/**
 * One renderable field of an {@link AcpElicitationForm}: the card lays out a
 * widget per field and collects its raw value; the form validates and types
 * it. The field carries everything the layout needs (label, explanation,
 * choices with labels, default) and nothing about Swing.
 *
 * @param name        the schema's property name, the content map's key
 * @param title       the label, or null (then the card shows the name)
 * @param description the explanation, or null
 * @param kind        which widget renders this field
 * @param choices     the values a choice field offers (empty for others)
 * @param choiceLabels the labels for the choices, same order
 * @param defaultValue the value to prefill, or null (a String for text and
 *                     single choice, a Boolean, a Long/Double, or a
 *                     List&lt;String&gt;)
 * @param minimum     the smallest value (integer/number) or item count
 *                    (multi choice), or null
 * @param maximum     the largest value (integer/number) or item count
 *                    (multi choice), or null
 * @param minLength   the shortest text, or null
 * @param maxLength   the longest text, or null
 * @param pattern     the text format rule, or null
 * @param required    whether the form cannot be submitted without it
 * @param renderable  false for a schema type this implementation does not
 *                    render: the field is never shown, and a required one
 *                    blocks submission (the presenter declines)
 */
public record AcpElicitationField(String name, String title, String description, Kind kind,
                                  List<String> choices, List<String> choiceLabels, Object defaultValue,
                                  Number minimum, Number maximum,
                                  Number minLength, Number maxLength, String pattern,
                                  boolean required, boolean renderable) {

    /** Which widget renders the field. */
    public enum Kind {
        /** A free-text field. */
        TEXT,
        /** A whole-number field. */
        INTEGER,
        /** A number field that may have a fraction. */
        NUMBER,
        /** A yes/no checkbox. */
        BOOLEAN,
        /** One value chosen from {@link #choices()}. */
        SINGLE_CHOICE,
        /** Several values chosen from {@link #choices()}. */
        MULTI_CHOICE,
        /** A schema type this implementation does not render. */
        UNSUPPORTED
    }

    /**
     * @return the label to show: the title, or the property name when the
     *         schema has no title
     */
    public String displayTitle() {
        return title != null && !title.isBlank() ? title : name;
    }
}
