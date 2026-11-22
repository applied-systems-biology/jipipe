/* Copyright by Zoltán Cseresnyés, Ruman Gerst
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

package org.hkijena.jipipe.plugins.nodejs;

import org.hkijena.jipipe.plugins.nodejs.setup.NodeJsEnvironmentFromSystemSetupTool;
import org.hkijena.jipipe.plugins.settings.application.JIPipeDesktopExternalSoftwareApplicationSettings;

import java.nio.file.Path;
import java.util.List;

/**
 * The resolution chain for the Node.js runtime: the user's override (the
 * "External software" application settings) wins; otherwise the system is
 * scanned (PATH plus version-manager directories) and the first detected node
 * executable's npx sibling is used. Null when nothing resolves, so callers
 * report "not available" instead of building a command that cannot run.
 */
public final class NodeJsEnvironments {

    private NodeJsEnvironments() {
    }

    /**
     * Resolves the npx launcher with the settings override and the default
     * (PATH plus well-known) search directories.
     *
     * @return the npx launcher path, or null
     */
    public static Path resolveNpx() {
        return resolveNpx(readOverride(), NodeJsEnvironmentFromSystemSetupTool.defaultSearchDirs());
    }

    /**
     * The injectable core of {@link #resolveNpx()}: the override (when enabled
     * and resolvable) wins, then the system detection's first derived npx.
     *
     * @param override   the settings override, may be null (system detection only)
     * @param searchDirs the directories the system detection scans
     * @return the npx launcher path, or null
     */
    public static Path resolveNpx(OptionalNodeJsEnvironment override, List<Path> searchDirs) {
        if (override != null && override.isEnabled()) {
            NodeJsEnvironment content = override.getContent();
            if (content != null) {
                Path npx = content.resolveNpx();
                if (npx != null) {
                    return npx;
                }
            }
        }
        for (Path node : NodeJsEnvironmentFromSystemSetupTool.detectNodeExecutables(searchDirs)) {
            Path npx = NodeJsEnvironment.withExecutablePath(node).resolveNpx();
            if (npx != null) {
                return npx;
            }
        }
        return null;
    }

    /**
     * @return the override from the "External software" settings, or null when
     * the settings are unavailable (tests, headless initialization)
     */
    private static OptionalNodeJsEnvironment readOverride() {
        try {
            JIPipeDesktopExternalSoftwareApplicationSettings settings =
                    JIPipeDesktopExternalSoftwareApplicationSettings.getInstance();
            return settings != null ? settings.getNodeJsEnvironment() : null;
        } catch (RuntimeException e) {
            return null;
        }
    }
}
