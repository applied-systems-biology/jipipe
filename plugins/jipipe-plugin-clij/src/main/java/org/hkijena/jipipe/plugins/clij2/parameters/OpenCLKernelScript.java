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

package org.hkijena.jipipe.plugins.clij2.parameters;

import org.hkijena.jipipe.api.AddJIPipeDocumentationDescription;

import org.hkijena.jipipe.plugins.parameters.api.scripts.JIPipeScriptParameter;
import org.scijava.script.ScriptLanguage;

/**
 * A OpenCL kernel script
 */
@AddJIPipeDocumentationDescription(description = "The project-file JSON {\"code\": \"<kernel source>\"}.")
public class OpenCLKernelScript extends JIPipeScriptParameter {

    /**
     * Creates a new instance
     */
    public OpenCLKernelScript() {
    }

    /**
     * Makes a copy
     *
     * @param other the original
     */
    public OpenCLKernelScript(OpenCLKernelScript other) {
        super(other);
    }

    @Override
    public String getMimeType() {
        return "text/x-opencl-src";
    }

    @Override
    public String getLanguageName() {
        return "OpenCL Kernel";
    }

    @Override
    public String getExtension() {
        return ".cl";
    }

    @Override
    public ScriptLanguage getLanguage() {
        return null;
    }
}
