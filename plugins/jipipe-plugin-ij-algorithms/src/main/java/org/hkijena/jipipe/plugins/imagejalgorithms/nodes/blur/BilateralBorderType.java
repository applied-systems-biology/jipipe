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

package org.hkijena.jipipe.plugins.imagejalgorithms.nodes.blur;

/**
 * Border modes used to extrapolate pixels outside of the image, as understood by the bilateral filter node.
 * <p>
 * The constant names match the retired OpenCV plugin's {@code OpenCvBorderType} enum so that saved
 * parameter values deserialize by name into this enum. The integer codes document the original
 * OpenCV border type values (BORDER_CONSTANT = 0, BORDER_REPLICATE = 1, BORDER_REFLECT = 2,
 * BORDER_WRAP = 3, BORDER_REFLECT_101 = 4). {@code Reflect101} is the OpenCV default.
 */
public enum BilateralBorderType {
    Constant(0),
    Replicate(1),
    Reflect(2),
    Wrap(3),
    Reflect101(4),
    ;

    private final int openCvCode;

    BilateralBorderType(int openCvCode) {
        this.openCvCode = openCvCode;
    }

    /**
     * @return the integer code of the original OpenCV border type
     */
    public int getOpenCvCode() {
        return openCvCode;
    }
}
