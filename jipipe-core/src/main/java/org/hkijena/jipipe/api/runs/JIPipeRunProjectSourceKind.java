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
 * How the project of a {@link JIPipeRunRequest} is provided.
 */
public enum JIPipeRunProjectSourceKind {
    /**
     * The server can read the project from a path on its own filesystem (shared-filesystem deployment).
     */
    PATH,
    /**
     * The project was uploaded to the server beforehand and is addressed by upload session id.
     */
    UPLOAD
}