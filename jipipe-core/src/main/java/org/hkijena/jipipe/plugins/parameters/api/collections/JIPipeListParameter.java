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

package org.hkijena.jipipe.plugins.parameters.api.collections;

import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import com.fasterxml.jackson.databind.deser.ContextualDeserializer;
import com.google.common.collect.ImmutableList;
import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.api.AddJIPipeDocumentationDescription;
import org.hkijena.jipipe.api.JIPipeProgressInfo;
import org.hkijena.jipipe.api.compat.JIPipeProjectUpgradable;
import org.hkijena.jipipe.api.parameters.JIPipeCustomTextDescriptionParameter;
import org.hkijena.jipipe.api.parameters.JIPipeParameterTypeInfo;
import org.hkijena.jipipe.api.validation.JIPipeValidatable;
import org.hkijena.jipipe.api.validation.JIPipeValidationReport;
import org.hkijena.jipipe.api.validation.JIPipeValidationReportContext;
import org.hkijena.jipipe.api.validation.JIPipeValidationReportSettings;
import org.hkijena.jipipe.utils.json.JsonUtils;

import java.io.IOException;
import java.util.ArrayList;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * A parameter that is a collection of another parameter type
 */
@AddJIPipeDocumentationDescription(description = "This parameter is a list. The value written by agents is a JSON " +
        "array of items, for example <code>[\"item one\",\"item two\"]</code>; a single item without brackets is " +
        "accepted and wrapped into a one-element list. The item encoding depends on the list content: text items " +
        "are JSON strings, numbers are JSON numbers, enum items are the constant names, and structured items (for " +
        "example pairs) are JSON objects, for a pair <code>{\"key\": ..., \"value\": ...}</code>. query_node " +
        "reports the current value in exactly the shape set_parameter accepts.")
@JsonSerialize(using = JIPipeListParameter.Serializer.class)
@JsonDeserialize(using = JIPipeListParameter.Deserializer.class)
public abstract class JIPipeListParameter<T> extends ArrayList<T> implements JIPipeValidatable, JIPipeCustomTextDescriptionParameter, JIPipeProjectUpgradable {
    private Class<T> contentClass;
    private Supplier<T> customInstanceGenerator;

    /**
     * @param contentClass the stored content
     */
    public JIPipeListParameter(Class<T> contentClass) {
        this.contentClass = contentClass;
    }

    public JIPipeListParameter(JIPipeListParameter<T> other) {
        this.contentClass = other.contentClass;
        this.customInstanceGenerator = other.customInstanceGenerator;
        JIPipeParameterTypeInfo info = JIPipe.getParameterTypes().getInfoByFieldClass(contentClass);
        for (T t : other) {
            add((T) info.duplicate(t));
        }
    }

    public Class<T> getContentClass() {
        return contentClass;
    }

    /**
     * Adds a new instance of the content class
     * Override this method for types that cannot be default-constructed
     *
     * @return the instance
     */
    public T addNewInstance() {
        if (customInstanceGenerator != null) {
            T instance = customInstanceGenerator.get();
            add(instance);
            return instance;
        }
        JIPipeParameterTypeInfo parameterTypeInfo = JIPipe.getParameterTypes().getInfoByFieldClass(getContentClass());
        if (parameterTypeInfo != null) {
            Object instance = parameterTypeInfo.newInstance();
            add((T) instance);
            return (T) instance;
        }
        try {
            T instance = getContentClass().newInstance();
            add(instance);
            return instance;
        } catch (InstantiationException | IllegalAccessException e) {
            throw new RuntimeException(e);
        }
    }

    @Override
    public void reportValidity(JIPipeValidationReportContext reportContext, JIPipeValidationReportSettings reportSettings, JIPipeValidationReport report, JIPipeProgressInfo progressInfo) {
        if (JIPipeValidatable.class.isAssignableFrom(contentClass)) {
            for (int i = 0; i < size(); i++) {
                JIPipeValidatable validatable = (JIPipeValidatable) get(i);
                report.report(reportContext.custom("Item #" + (i + 1)), validatable, progressInfo);
            }
        }
    }

    @Override
    public String getTextDescription() {
        return JsonUtils.toJsonString(stream().map(JIPipeCustomTextDescriptionParameter::getTextDescriptionOf).collect(Collectors.toList()));
    }

    public Supplier<T> getCustomInstanceGenerator() {
        return customInstanceGenerator;
    }

    public void setCustomInstanceGenerator(Supplier<T> customInstanceGenerator) {
        this.customInstanceGenerator = customInstanceGenerator;
    }

    @Override
    public void applyProjectUpgrade(String fromVersion, JIPipeValidationReportContext context, JIPipeValidationReport report) {
        for (T t : this) {
            if (t instanceof JIPipeProjectUpgradable upgradable) {
                upgradable.applyProjectUpgrade(fromVersion, context, report);
            }
        }
    }

    /**
     * Serializes the parameter
     */
    public static class Serializer extends JsonSerializer<JIPipeListParameter<?>> {
        @Override
        public void serialize(JIPipeListParameter<?> objects, JsonGenerator jsonGenerator, SerializerProvider serializerProvider) throws IOException, JsonProcessingException {
            jsonGenerator.writeStartArray();
            for (Object object : objects) {
                jsonGenerator.writeObject(object);
            }
            jsonGenerator.writeEndArray();
        }
    }

    /**
     * Deserializes the parameter
     */
    public static class Deserializer<T> extends JsonDeserializer<JIPipeListParameter<T>> implements ContextualDeserializer {

        private JavaType deserializedType;

        @Override
        public JIPipeListParameter<T> deserialize(JsonParser jsonParser, DeserializationContext deserializationContext) throws IOException, JsonProcessingException {
            JsonNode root = jsonParser.readValueAsTree();

            JIPipeListParameter<T> listParameter;
            try {
                listParameter = (JIPipeListParameter<T>) deserializedType.getRawClass().newInstance();
            } catch (InstantiationException | IllegalAccessException e) {
                throw new RuntimeException(e);
            }

            ObjectReader objectReader = JsonUtils.getObjectMapper().readerFor(listParameter.getContentClass());
            for (JsonNode element : ImmutableList.copyOf(root.elements())) {
                listParameter.add(objectReader.readValue(element));
            }

            return listParameter;
        }

        @Override
        public JsonDeserializer<?> createContextual(DeserializationContext ctxt, BeanProperty property) throws JsonMappingException {
            //beanProperty is null when the type to deserialize is the top-level type or a generic type, not a type of a bean property
            JavaType type = ctxt.getContextualType() != null
                    ? ctxt.getContextualType()
                    : property.getMember().getType();
            Deserializer<?> deserializer = new Deserializer<>();
            deserializer.deserializedType = type;
            return deserializer;
        }
    }
}
