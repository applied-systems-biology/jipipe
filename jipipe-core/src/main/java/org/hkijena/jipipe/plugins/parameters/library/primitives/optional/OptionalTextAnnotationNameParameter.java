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

package org.hkijena.jipipe.plugins.parameters.library.primitives.optional;

import org.hkijena.jipipe.api.AddJIPipeDocumentationDescription;
import org.hkijena.jipipe.api.JIPipeProgressInfo;
import org.hkijena.jipipe.api.annotation.JIPipeTextAnnotation;
import org.hkijena.jipipe.api.validation.JIPipeValidatable;
import org.hkijena.jipipe.api.validation.JIPipeValidationReport;
import org.hkijena.jipipe.api.validation.JIPipeValidationReportContext;
import org.hkijena.jipipe.api.validation.JIPipeValidationReportSettings;
import org.hkijena.jipipe.plugins.parameters.library.primitives.StringParameterSettings;
import org.hkijena.jipipe.utils.StringUtils;

import java.util.Collection;

/**
 * Parameter used for creating annotations
 */
@AddJIPipeDocumentationDescription(description = "The plain annotation name that new annotations receive: not an expression, and " +
        "quotation marks are not part of the syntax (a quoted string would become an annotation name that starts " +
        "and ends with a quote character). set_parameter strips an accidental pair of surrounding quotes and " +
        "reports it as a warning.")
@StringParameterSettings(monospace = true, icon = "data-types/annotation.png")
public class OptionalTextAnnotationNameParameter extends OptionalStringParameter implements JIPipeValidatable {
    public OptionalTextAnnotationNameParameter() {
    }

    public OptionalTextAnnotationNameParameter(OptionalStringParameter other) {
        super(other);
    }

    public OptionalTextAnnotationNameParameter(String value, boolean enabled) {
        super(value, enabled);
    }

    @Override
    public void reportValidity(JIPipeValidationReportContext reportContext, JIPipeValidationReportSettings reportSettings, JIPipeValidationReport report, JIPipeProgressInfo progressInfo) {
        if (isEnabled()) {
            if (!StringUtils.isNullOrEmpty(getContent())) {
                reportContext.warning().title("The annotation name is empty!").explanation("Annotation names cannot be empty!").report(report);
            }
        }
    }

    /**
     * Creates a new annotation with the defined name and value
     *
     * @param value the value of the annotation
     * @return annotation
     */
    public JIPipeTextAnnotation createAnnotation(String value) {
        return new JIPipeTextAnnotation(getContent(), value);
    }

    /**
     * Creates a new annotation with the defined name and value
     *
     * @param values the value of the annotation
     * @return annotation
     */
    public JIPipeTextAnnotation createAnnotation(String[] values) {
        return new JIPipeTextAnnotation(getContent(), values);
    }

    /**
     * Creates a new annotation with the defined name and value
     *
     * @param values the value of the annotation
     * @return annotation
     */
    public JIPipeTextAnnotation createAnnotation(Collection<String> values) {
        return new JIPipeTextAnnotation(getContent(), values);
    }

    /**
     * Adds the annotation with given value of the parameter is enabled
     *
     * @param annotations list of annotations
     * @param value       the value
     */
    public void addAnnotationIfEnabled(Collection<JIPipeTextAnnotation> annotations, String value) {
        if (isEnabled()) {
            annotations.add(createAnnotation(value));
        }
    }

    /**
     * Adds the annotation with given value of the parameter is enabled
     *
     * @param annotations list of annotations
     * @param values      the value
     */
    public void addAnnotationIfEnabled(Collection<JIPipeTextAnnotation> annotations, String[] values) {
        if (isEnabled()) {
            annotations.add(createAnnotation(values));
        }
    }

    /**
     * Adds the annotation with given value of the parameter is enabled
     *
     * @param annotations list of annotations
     * @param values      the value
     */
    public void addAnnotationIfEnabled(Collection<JIPipeTextAnnotation> annotations, Collection<String> values) {
        if (isEnabled()) {
            annotations.add(createAnnotation(values));
        }
    }
}
