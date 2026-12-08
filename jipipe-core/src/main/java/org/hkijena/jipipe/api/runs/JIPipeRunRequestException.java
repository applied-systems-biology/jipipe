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

package org.hkijena.jipipe.api.runs;

/**
 * A run request that cannot be applied to its project (unknown node or parameter, value that
 * does not fit the parameter's type, and similar). The message is the operator-facing text.
 */
public class JIPipeRunRequestException extends RuntimeException {

    public JIPipeRunRequestException(String message) {
        super(message);
    }

    public JIPipeRunRequestException(String message, Throwable cause) {
        super(message, cause);
    }
}