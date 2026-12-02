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

import org.hkijena.jipipe.plugins.parameters.api.optional.JIPipeOptionalParameter;

@AddJIPipeDocumentationDescription(description = "The content is a registered data type id, e.g. jipipe:image.")
public class OptionalDataInfoRefParameter extends JIPipeOptionalParameter<JIPipeDataInfoRef> {
    public OptionalDataInfoRefParameter() {
        super(JIPipeDataInfoRef.class);
    }

    public OptionalDataInfoRefParameter(boolean enabled, JIPipeDataInfoRef value) {
        super(JIPipeDataInfoRef.class);
        setContent(value);
        setEnabled(enabled);
    }

    public OptionalDataInfoRefParameter(OptionalDataInfoRefParameter other) {
        super(other);
        this.setContent(new JIPipeDataInfoRef(other.getContent()));
    }
}
