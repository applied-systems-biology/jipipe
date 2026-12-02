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

package org.hkijena.jipipe.plugins.parameters.library.primitives;

import org.hkijena.jipipe.api.AddJIPipeDocumentationDescription;

import org.hkijena.jipipe.plugins.parameters.api.options.DynamicSetParameterSettings;
import org.hkijena.jipipe.plugins.parameters.api.options.JIPipeDynamicSetParameter;

import java.util.Set;

/**
 * Parameter that acts as dynamic enum where a set of items can be selected
 * Use {@link DynamicSetParameterSettings} to define a supplier for the
 * items. Alternatively, use allowedValues to supply items.
 * allowedValues is preferred. If allowedValues is null, you have to use {@link DynamicSetParameterSettings}.
 */
@AddJIPipeDocumentationDescription(description = "A JSON array of the allowed item names; unknown items are refused when the value is set.")
public class DynamicStringSetParameter extends JIPipeDynamicSetParameter<String> {
    public DynamicStringSetParameter() {
    }

    public DynamicStringSetParameter(DynamicStringSetParameter other) {
        super(other);
    }

    public DynamicStringSetParameter(Set<String> values) {
        super(values);
    }
}
