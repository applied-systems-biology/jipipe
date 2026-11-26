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

package org.hkijena.jipipe.api.acp;

import org.hkijena.jipipe.api.project.JIPipeProject;
import org.hkijena.jipipe.api.project.jipx.JIPipeProjectWorkspace;

import java.nio.file.Path;

/**
 * The ACP context directory: ONE definition of the directory an agent session
 * runs in, shared by the desktop workbench (the cwd of new ACP sessions) and
 * the automation operations (the root the provisioned agent skills are read
 * back from), so the provisioner's tree and the readers cannot drift.
 */
public final class AcpAgentContextDirectories {

    private AcpAgentContextDirectories() {
    }

    /**
     * Returns the context directory of a project: the workspace base directory
     * when available, else the project's temporary base directory. This is the
     * cwd new ACP sessions get, and the directory the agent context provisioner
     * writes the launched agent's conventions into (its instruction file plus
     * the seven skills under its own skill root).
     *
     * @param project the project, never null
     * @return the context directory
     */
    public static Path contextDirectory(JIPipeProject project) {
        JIPipeProjectWorkspace workspace = project.getWorkspace();
        if (workspace != null && workspace.getBaseDirectory() != null) {
            return workspace.getBaseDirectory();
        }
        return project.getTemporaryBaseDirectory();
    }
}
