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

import org.apache.commons.lang3.SystemUtils;
import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.api.environments.JIPipeProcessArtifactEnvironment;

import javax.swing.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

/**
 * The registered environment of the Node.js runtime (the {@code node} executable).
 * The environment is registered with the {@code Base} archetype like the ORAS CLI
 * environment: it is a proper registered parameter, but it generates no automatic
 * setting; its override lives in the "External software" application settings sheet.
 * <p>
 * Package agents ({@code npx} distributions) do not launch {@code node} itself but
 * the {@code npx} launcher shipped next to it, so {@link #resolveNpx()} derives that
 * sibling from the tracked node executable.
 */
public class NodeJsEnvironment extends JIPipeProcessArtifactEnvironment {

    /**
     * The registration id (stable string literal, persisted in profiles).
     */
    public static final String ENVIRONMENT_ID = "node-js";

    public NodeJsEnvironment() {
    }

    public NodeJsEnvironment(NodeJsEnvironment other) {
        super(other);
    }

    /**
     * @return the {@code npx} launcher next to the tracked node executable
     * ({@code npx.cmd}/{@code npx.exe} on Windows, {@code npx} otherwise), or null
     * when no node executable is tracked or no sibling launcher exists
     */
    public Path resolveNpx() {
        Path node = getExecutablePath();
        if (node == null || node.getFileName() == null || !Files.isRegularFile(node)) {
            return null;
        }
        Path parent = node.toAbsolutePath().getParent();
        if (parent == null) {
            return null;
        }
        for (String name : launcherNames()) {
            Path npx = parent.resolve(name);
            if (Files.isRegularFile(npx)) {
                return npx;
            }
        }
        return null;
    }

    /**
     * @return the file names of the npx launcher, most specific first
     */
    private static String[] launcherNames() {
        if (SystemUtils.IS_OS_WINDOWS) {
            return new String[]{"npx.cmd", "npx.exe"};
        }
        return new String[]{"npx"};
    }

    @Override
    public boolean isAllowReadOnlyDeployment() {
        // Node.js is not distributed as a JIPipe artifact (see
        // applyConfigurationFromArtifact): no deployment applies.
        return false;
    }

    @Override
    public void applyConfigurationFromArtifact(org.hkijena.jipipe.api.artifacts.JIPipeLocalArtifact artifact,
                                               org.hkijena.jipipe.api.JIPipeProgressInfo progressInfo) {
        // Node.js is not distributed as a JIPipe artifact: the environment is
        // registered without an artifact query and is configured from the
        // system (the "From system" setup tool) or the manual executable path.
        throw new UnsupportedOperationException("Node.js is not distributed as a JIPipe artifact; "
                + "configure it from the system instead");
    }

    @Override
    public Icon getNonArtifactIcon() {
        return JIPipe.RESOURCES.getIcon16("apps/utilities-terminal.png");
    }

    /**
     * Convenience for callers that hold only a path (mirrors the copy-constructor
     * parameter transfer without cloning the whole environment).
     *
     * @return a new environment with the given node executable, or an empty one for null
     */
    public static NodeJsEnvironment withExecutablePath(Path nodeExecutable) {
        NodeJsEnvironment environment = new NodeJsEnvironment();
        environment.setExecutablePath(nodeExecutable != null ? nodeExecutable : Paths.get(""));
        return environment;
    }
}
