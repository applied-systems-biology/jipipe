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

package org.hkijena.jipipe.utils.json;

import com.fasterxml.jackson.annotation.JsonAutoDetect;
import com.fasterxml.jackson.annotation.PropertyAccessor;
import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.json.JsonReadFeature;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.module.SimpleModule;
import org.hkijena.jipipe.plugins.parameters.library.colors.ColorDeserializer;
import org.hkijena.jipipe.plugins.parameters.library.colors.ColorSerializer;
import org.hkijena.jipipe.plugins.parameters.library.roi.RectangleDeserializer;
import org.hkijena.jipipe.plugins.parameters.library.roi.RectangleSerializer;
import org.hkijena.jipipe.utils.StringUtils;

import java.awt.*;
import java.io.IOException;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;

/**
 * Global utilities for JSON data
 */
public class JsonUtils {

    private static ObjectMapper objectMapper;

    private JsonUtils() {

    }

    public static ObjectMapper getObjectMapper() {
        if (objectMapper == null) {
            JsonFactory factory = JsonFactory.builder()
                    .enable(JsonReadFeature.ALLOW_UNESCAPED_CONTROL_CHARS)
                    .enable(JsonReadFeature.ALLOW_NON_NUMERIC_NUMBERS)
                    .build();

            objectMapper = new ObjectMapper(factory);
            objectMapper.setVisibility(PropertyAccessor.ALL, JsonAutoDetect.Visibility.NONE);
            objectMapper.configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

            registerPathJsonSerializer();
            registerColorJsonSerializer();
            registerRectangleJsonSerializer();
        }
        return objectMapper;
    }

    private static void registerPathJsonSerializer() {
        SimpleModule m = new SimpleModule("PathToString");
        m.addSerializer(Path.class, new ToNormalizedPathStringSerializer());
        m.addDeserializer(Path.class, new FromNormalizedPathStringDeserializer());
        m.addSerializer(Dimension.class, new DimensionSerializer());
        m.addDeserializer(Dimension.class, new DimensionDeserializer());
        objectMapper.registerModule(m);
    }

    private static void registerColorJsonSerializer() {
        // Serializer for color type
        SimpleModule module = new SimpleModule();
        module.addSerializer(Color.class, new ColorSerializer());
        module.addDeserializer(Color.class, new ColorDeserializer());
        JsonUtils.getObjectMapper().registerModule(module);
    }

    private static void registerRectangleJsonSerializer() {
        // Serializer for color type
        SimpleModule module = new SimpleModule();
        module.addSerializer(Rectangle.class, new RectangleSerializer());
        module.addDeserializer(Rectangle.class, new RectangleDeserializer());
        JsonUtils.getObjectMapper().registerModule(module);
    }

    public static void saveToFile(Object obj, Path targetFile) {
        try {
            getObjectMapper().writerWithDefaultPrettyPrinter().writeValue(targetFile.toFile(), obj);
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }

    /**
     * Writes one JSON document as pretty-printed text (the workspace container
     * file format, e.g. {@code jipx.json}; {@code IOException} propagates).
     */
    public static void writeJsonPretty(Path file, JsonNode node) throws IOException {
        getObjectMapper().writerWithDefaultPrettyPrinter().writeValue(file.toFile(), node);
    }

    public static <T> T readFromString(String json, Class<T> klass) {
        try {
            return getObjectMapper().readerFor(klass).readValue(json);
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }

    public static <T> T readFromFile(Path file, Class<T> klass) {
        try {
            return getObjectMapper().readerFor(klass).readValue(file.toFile());
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }

    public static <T> List<T> readListFromString(String json, Class<T> klass) {
        try {
            return getObjectMapper().readerForListOf(klass).readValue(json);
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }

    public static <T> List<T> readListFromFile(Path file, Class<T> klass) {
        try {
            return getObjectMapper().readerForListOf(klass).readValue(file.toFile());
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }


    public static String toJsonString(Object data) {
        try {
            return getObjectMapper().writerFor(data.getClass()).writeValueAsString(data);
        } catch (JsonProcessingException e) {
            throw new RuntimeException(e);
        }
    }

    public static String toPrettyJsonString(Object data) {
        try {
            return getObjectMapper().writerWithDefaultPrettyPrinter().writeValueAsString(data);
        } catch (JsonProcessingException e) {
            throw new RuntimeException(e);
        }
    }

    public static JsonNode toJsonNode(Object data) {
        return getObjectMapper().convertValue(data, JsonNode.class);
    }

    private static class DimensionSerializer extends JsonSerializer<Dimension> {
        @Override
        public void serialize(Dimension dimension, JsonGenerator jsonGenerator, SerializerProvider serializerProvider) throws IOException {
            jsonGenerator.writeStartObject();
            jsonGenerator.writeNumberField("width", dimension.width);
            jsonGenerator.writeNumberField("height", dimension.height);
            jsonGenerator.writeEndObject();
        }
    }

    private static class DimensionDeserializer extends JsonDeserializer<Dimension> {
        @Override
        public Dimension deserialize(JsonParser jsonParser, DeserializationContext deserializationContext) throws IOException, JsonProcessingException {
            JsonNode node = jsonParser.readValueAsTree();
            return new Dimension(node.get("width").asInt(), node.get("height").asInt());
        }
    }

    private static class ToNormalizedPathStringSerializer extends JsonSerializer<Path> {
        @Override
        public void serialize(Path value, JsonGenerator gen, SerializerProvider serializers) throws IOException {
            gen.writeString(StringUtils.nullToEmpty(value).replace('\\', '/'));
        }
    }

    private static class FromNormalizedPathStringDeserializer extends JsonDeserializer<Path> {
        @Override
        public Path deserialize(JsonParser p, DeserializationContext ctxt) throws IOException, JsonProcessingException {
            String s = p.readValueAs(String.class);
            if (StringUtils.isNullOrEmpty(s)) {
                return Paths.get("");
            } else {
                try {
                    return Paths.get(s.replace('\\', '/'));
                } catch (InvalidPathException e) {
                    return Paths.get("");
                }
            }
        }
    }
}
