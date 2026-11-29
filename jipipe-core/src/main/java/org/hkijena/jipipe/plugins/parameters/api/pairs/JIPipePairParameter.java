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

package org.hkijena.jipipe.plugins.parameters.api.pairs;

import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import com.fasterxml.jackson.databind.deser.ContextualDeserializer;
import org.hkijena.jipipe.api.AddJIPipeDocumentationDescription;
import org.hkijena.jipipe.api.JIPipeProgressInfo;
import org.hkijena.jipipe.api.parameters.JIPipeCustomTextDescriptionParameter;
import org.hkijena.jipipe.api.validation.JIPipeValidatable;
import org.hkijena.jipipe.api.validation.JIPipeValidationReport;
import org.hkijena.jipipe.api.validation.JIPipeValidationReportContext;
import org.hkijena.jipipe.api.validation.JIPipeValidationReportSettings;
import org.hkijena.jipipe.plugins.parameters.api.collections.JIPipeParameterCollectionList;
import org.hkijena.jipipe.utils.json.JsonUtils;

import java.io.IOException;
import java.util.Map;
import java.util.Objects;

/**
 * Parameter equivalent of a map entry.
 * We suggest to use {@link JIPipeParameterCollectionList} if applicable, due to its greater flexibility.
 */
@AddJIPipeDocumentationDescription(description = "This parameter is a key/value pair. The value written by agents " +
        "is a JSON object <code>{\"key\": ..., \"value\": ...}</code> (the form query_node reports), where the " +
        "accepted keys depend on the pair type - for a column source the key selects the mode (for example " +
        "\"ExistingColumn\") and the value is the expression. A bare value without the object is also accepted: " +
        "it is stored as the pair's value with the pair's current key.")
@JsonSerialize(using = JIPipePairParameter.Serializer.class)
@JsonDeserialize(using = JIPipePairParameter.Deserializer.class)
public abstract class JIPipePairParameter<K, V> implements JIPipeValidatable, Map.Entry<K, V>, JIPipeCustomTextDescriptionParameter {

    private Class<K> keyClass;
    private Class<V> valueClass;
    private K key;
    private V value;

    /**
     * @param keyClass   the key class
     * @param valueClass the stored content
     */
    public JIPipePairParameter(Class<K> keyClass, Class<V> valueClass) {
        this.keyClass = keyClass;
        this.valueClass = valueClass;
    }

    /**
     * Creates a copy.
     * No deep-copy is applied!
     *
     * @param other the original
     */
    public JIPipePairParameter(JIPipePairParameter<K, V> other) {
        this.keyClass = other.keyClass;
        this.valueClass = other.valueClass;
        this.key = other.key;
        this.value = other.value;
    }

    public Class<V> getValueClass() {
        return valueClass;
    }

    @Override
    public void reportValidity(JIPipeValidationReportContext reportContext, JIPipeValidationReportSettings reportSettings, JIPipeValidationReport report, JIPipeProgressInfo progressInfo) {
        if (key instanceof JIPipeValidatable) {
            report.report(reportContext.custom("Key"), (JIPipeValidatable) key, progressInfo);
        }
        if (value instanceof JIPipeValidatable) {
            report.report(reportContext.custom("Value"), (JIPipeValidatable) value, progressInfo);
        }
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (o == null || getClass() != o.getClass()) return false;
        JIPipePairParameter<?, ?> that = (JIPipePairParameter<?, ?>) o;
        return Objects.equals(keyClass, that.keyClass) && Objects.equals(valueClass, that.valueClass) && Objects.equals(key, that.key) && Objects.equals(value, that.value);
    }

    @Override
    public int hashCode() {
        return Objects.hash(keyClass, valueClass, key, value);
    }

    @Override
    public K getKey() {
        return key;
    }

    public void setKey(K key) {
        this.key = key;
    }

    @Override
    public V getValue() {
        return value;
    }

    @Override
    public V setValue(V value) {
        this.value = value;
        return value;
    }

    public Class<K> getKeyClass() {
        return keyClass;
    }

    @Override
    public String toString() {
        return getKey() + " -> " + getValue();
    }

    @Override
    public String getTextDescription() {
        return "(" + JIPipeCustomTextDescriptionParameter.getTextDescriptionOf(getKey()) + ", " + JIPipeCustomTextDescriptionParameter.getTextDescriptionOf(getValue()) + ")";
    }

    /**
     * Serializes the parameter
     */
    public static class Serializer extends JsonSerializer<JIPipePairParameter<?, ?>> {
        @Override
        public void serialize(JIPipePairParameter<?, ?> objects, JsonGenerator jsonGenerator, SerializerProvider serializerProvider) throws IOException, JsonProcessingException {
            jsonGenerator.writeStartObject();
            jsonGenerator.writeObjectField("key", objects.key);
            jsonGenerator.writeObjectField("value", objects.value);
            jsonGenerator.writeEndObject();
        }
    }

    /**
     * Deserializes the parameter
     */
    public static class Deserializer<K, V> extends JsonDeserializer<JIPipePairParameter<?, ?>> implements ContextualDeserializer {

        private JavaType deserializedType;

        @Override
        public JIPipePairParameter<K, V> deserialize(JsonParser jsonParser, DeserializationContext deserializationContext) throws IOException, JsonProcessingException {
            JsonNode root = jsonParser.readValueAsTree();
            JIPipePairParameter<K, V> pair;
            try {
                pair = (JIPipePairParameter<K, V>) deserializedType.getRawClass().newInstance();
            } catch (InstantiationException | IllegalAccessException e) {
                throw new RuntimeException(e);
            }

            pair.key = JsonUtils.getObjectMapper().readerFor(pair.getKeyClass()).readValue(root.get("key"));
            pair.value = JsonUtils.getObjectMapper().readerFor(pair.getValueClass()).readValue(root.get("value"));

            return pair;
        }

        @Override
        public JsonDeserializer<?> createContextual(DeserializationContext ctxt, BeanProperty property) throws JsonMappingException {
            //beanProperty is null when the type to deserialize is the top-level type or a generic type, not a type of a bean property
            JavaType type = ctxt.getContextualType() != null
                    ? ctxt.getContextualType()
                    : property.getMember().getType();
            Deserializer<K, V> deserializer = new Deserializer<>();
            deserializer.deserializedType = type;
            return deserializer;
        }
    }
}
