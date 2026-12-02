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

package org.hkijena.jipipe.plugins.parameters.library.references;

import org.hkijena.jipipe.api.AddJIPipeDocumentationDescription;

import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import org.hkijena.jipipe.api.JIPipeProgressInfo;
import org.hkijena.jipipe.api.data.JIPipeData;
import org.hkijena.jipipe.api.data.JIPipeDataInfo;
import org.hkijena.jipipe.api.validation.JIPipeValidatable;
import org.hkijena.jipipe.api.validation.JIPipeValidationReport;
import org.hkijena.jipipe.api.validation.JIPipeValidationReportContext;
import org.hkijena.jipipe.api.validation.JIPipeValidationReportSettings;

import java.io.IOException;
import java.util.Objects;

/**
 * Helper to allow easy serialization of {@link JIPipeDataInfo} references
 */
@JsonSerialize(using = JIPipeDataInfoRef.Serializer.class)
@JsonDeserialize(using = JIPipeDataInfoRef.Deserializer.class)
@AddJIPipeDocumentationDescription(description = "A registered data type id, e.g. jipipe:image; unknown ids are refused when the value is set.")
public class JIPipeDataInfoRef implements JIPipeValidatable {

    private JIPipeDataInfo info;

    /**
     * Initializes from data ID
     *
     * @param id data id
     */
    public JIPipeDataInfoRef(String id) {
        this(JIPipeDataInfo.getInstance(id));
    }

    /**
     * @param info The referenced info
     */
    public JIPipeDataInfoRef(JIPipeDataInfo info) {
        this.info = info;
    }

    /**
     * New instance
     */
    public JIPipeDataInfoRef() {

    }

    /**
     * Creates a copy
     *
     * @param other the other
     */
    public JIPipeDataInfoRef(JIPipeDataInfoRef other) {
        if (other != null) {
            this.info = other.info;
        }
    }

    public JIPipeDataInfoRef(Class<? extends JIPipeData> klass) {
        this(JIPipeDataInfo.getInstance(klass));
    }

    public JIPipeDataInfo getInfo() {
        return info;
    }

    public void setInfo(JIPipeDataInfo info) {
        this.info = info;
    }

    @Override
    public void reportValidity(JIPipeValidationReportContext reportContext, JIPipeValidationReportSettings reportSettings, JIPipeValidationReport report, JIPipeProgressInfo progressInfo) {
        if (info == null) {
            reportContext.error().title("No data type is selected!").explanation("You have to select a data type.").solution("Please select a data type.").report(report);
        }
    }

    @Override
    public String toString() {
        if (info != null)
            return info.getId();
        else
            return "<Null>";
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (o == null || getClass() != o.getClass()) return false;
        JIPipeDataInfoRef that = (JIPipeDataInfoRef) o;
        return Objects.equals(info, that.info);
    }

    @Override
    public int hashCode() {
        return Objects.hash(info);
    }

    /**
     * Serializes the reference as ID
     */
    public static class Serializer extends JsonSerializer<JIPipeDataInfoRef> {

        @Override
        public void serialize(JIPipeDataInfoRef ref, JsonGenerator jsonGenerator, SerializerProvider serializerProvider) throws IOException, JsonProcessingException {
            jsonGenerator.writeString(ref.getInfo() != null ? ref.getInfo().getId() : null);
        }

    }

    /**
     * Deserializes the reference from a string
     */
    public static class Deserializer extends JsonDeserializer<JIPipeDataInfoRef> {

        @Override
        public JIPipeDataInfoRef deserialize(JsonParser jsonParser, DeserializationContext deserializationContext) throws IOException, JsonProcessingException {
            JsonNode node = jsonParser.readValueAsTree();
            JIPipeDataInfoRef result = new JIPipeDataInfoRef();
            if (!node.isNull()) {
                result.setInfo(JIPipeDataInfo.getInstance(node.textValue()));
            }
            return result;
        }
    }
}
