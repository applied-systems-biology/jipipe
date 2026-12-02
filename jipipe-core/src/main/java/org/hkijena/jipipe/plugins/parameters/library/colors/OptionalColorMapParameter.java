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

package org.hkijena.jipipe.plugins.parameters.library.colors;

import org.hkijena.jipipe.api.AddJIPipeDocumentationDescription;

import org.hkijena.jipipe.plugins.parameters.api.optional.JIPipeOptionalParameter;

/**
 * Optional {@link ColorMap}
 */
@AddJIPipeDocumentationDescription(description = "The content is a color map name (a registered name of the ColorMap enum), e.g. Viridis.")
public class OptionalColorMapParameter extends JIPipeOptionalParameter<ColorMap> {

    /**
     * Creates a new instance
     */
    public OptionalColorMapParameter() {
        super(ColorMap.class);
    }

    /**
     * Creates a copy
     *
     * @param other the original
     */
    public OptionalColorMapParameter(OptionalColorMapParameter other) {
        super(other);
        this.setContent(other.getContent());
    }

    @Override
    public ColorMap setNewInstance() {
        setContent(ColorMap.viridis);
        return ColorMap.viridis;
    }
}
