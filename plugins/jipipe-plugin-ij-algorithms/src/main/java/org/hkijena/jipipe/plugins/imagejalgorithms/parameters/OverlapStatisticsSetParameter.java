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

package org.hkijena.jipipe.plugins.imagejalgorithms.parameters;

import org.hkijena.jipipe.api.AddJIPipeDocumentationDescription;

import org.hkijena.jipipe.plugins.imagejdatatypes.util.measure.ImageJMeasurement;
import org.hkijena.jipipe.plugins.parameters.api.options.JIPipeDynamicSetParameter;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

/**
 * A {@link JIPipeDynamicSetParameter} that contains image statistics measurements.
 * Contains {@link ImageJMeasurement} items
 */
@AddJIPipeDocumentationDescription(description = "A JSON array of the allowed overlap statistics names; get_node_docs lists the allowed items, unknown items are refused.")
public class OverlapStatisticsSetParameter extends JIPipeDynamicSetParameter<OverlapStatistics> {
    public OverlapStatisticsSetParameter() {
        super(new HashSet<>(Arrays.asList(OverlapStatistics.values())));
        initialize();
    }

    public OverlapStatisticsSetParameter(OverlapStatisticsSetParameter other) {
        super(other);
    }

    public OverlapStatisticsSetParameter(Set<OverlapStatistics> values) {
        super(values);
        initialize();
    }

    private void initialize() {
        getAllowedValues().addAll(Arrays.asList(OverlapStatistics.values()));
    }
}
