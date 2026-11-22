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

package org.hkijena.jipipe.plugins.nodejs.setup;

import org.apache.commons.lang3.SystemUtils;
import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.api.environments.JIPipeEnvironment;
import org.hkijena.jipipe.api.environments.JIPipeEnvironmentSetupTool;
import org.hkijena.jipipe.desktop.JIPipeDesktop;
import org.hkijena.jipipe.desktop.app.JIPipeDesktopWorkbench;
import org.hkijena.jipipe.desktop.commons.dialogs.Button;
import org.hkijena.jipipe.desktop.commons.dialogs.JIPipeDesktopDialogs;
import org.hkijena.jipipe.plugins.nodejs.NodeJsEnvironment;
import org.hkijena.jipipe.plugins.settings.application.JIPipeFileChooserApplicationSettings;
import org.hkijena.jipipe.utils.PathUtils;

import javax.swing.*;
import javax.swing.filechooser.FileNameExtensionFilter;
import java.awt.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Sets up a {@link NodeJsEnvironment} from the system: it auto-detects node
 * executables (PATH plus the version-manager directories that a GUI process's
 * PATH usually misses, for example nvm) and lets the user pick one or browse
 * manually. The detection and dialog flow mirrors the Python environment's
 * system setup tool.
 */
public class NodeJsEnvironmentFromSystemSetupTool implements JIPipeEnvironmentSetupTool {

    private static final String MANUAL_OPTION = "Select Node.js executable manually...";

    @Override
    public boolean configure(JIPipeDesktopWorkbench workbench, Component parent, JIPipeEnvironment environment) {
        NodeJsEnvironment nodeEnvironment = (NodeJsEnvironment) environment;

        List<Path> detected = detectNodeExecutables();
        List<String> options = new ArrayList<>();
        for (Path path : detected) {
            options.add(path.toString());
        }
        options.add(MANUAL_OPTION);

        Button[] optionButtons = new Button[options.size() + 1];
        for (int i = 0; i < options.size(); i++) {
            optionButtons[i] = Button.custom(options.get(i));
        }
        optionButtons[options.size()] = Button.CANCEL;
        if (optionButtons.length > 0) {
            optionButtons[0] = optionButtons[0].asDefault();
        }
        Optional<Button> selectedChoice = JIPipeDesktopDialogs.choose(parent,
                "Select Node.js executable",
                detected.isEmpty() ?
                        "No Node.js executables were found on your system.\n\n"
                                + "Please select a Node.js executable manually." :
                        "The following Node.js executables were found on your system:\n\n"
                                + "Please select which one to use, or choose '" + MANUAL_OPTION
                                + "' to pick a different location.",
                optionButtons);

        if (selectedChoice.isEmpty()) {
            return false; // User cancelled
        }
        String selection = selectedChoice.get().getLabel();

        Path selectedNodePath;
        if (MANUAL_OPTION.equals(selection)) {
            selectedNodePath = JIPipeDesktop.openFile(parent, workbench,
                    JIPipeFileChooserApplicationSettings.LastDirectoryKey.External,
                    "Select Node.js executable",
                    null,
                    SystemUtils.IS_OS_WINDOWS
                            ? new FileNameExtensionFilter("Node.js executable", "exe", "bat", "cmd")
                            : new FileNameExtensionFilter("Node.js executable"));
            if (selectedNodePath == null) {
                return false; // User cancelled
            }
        } else {
            selectedNodePath = Paths.get(selection);
        }

        nodeEnvironment.setExecutablePath(selectedNodePath);
        nodeEnvironment.setLoadFromArtifact(false);

        JIPipeDesktopDialogs.message(parent, "Node.js Configuration",
                "Node.js environment configured successfully!\n"
                        + "Node.js executable: " + selectedNodePath);
        return true;
    }

    /**
     * Detects node executables on the system: PATH first, then the well-known
     * version-manager directories (each version of nvm, user-local installs,
     * Homebrew, and the system directories).
     *
     * @return the detected node executable paths, deduplicated, in scan order
     */
    public static List<Path> detectNodeExecutables() {
        return detectNodeExecutables(defaultSearchDirs());
    }

    /**
     * The injectable core of {@link #detectNodeExecutables()}: scans the given
     * directories for a regular executable {@code node} ({@code node.exe} on
     * Windows).
     *
     * @param searchDirs the directories to scan, in order
     * @return the detected node executable paths, deduplicated, in scan order
     */
    public static List<Path> detectNodeExecutables(List<Path> searchDirs) {
        String name = SystemUtils.IS_OS_WINDOWS ? "node.exe" : "node";
        Set<Path> result = new LinkedHashSet<>();
        for (Path dir : searchDirs) {
            if (dir == null) {
                continue;
            }
            Path candidate = dir.resolve(name);
            if (Files.isRegularFile(candidate) && Files.isExecutable(candidate)) {
                result.add(candidate.toAbsolutePath().normalize());
            }
        }
        return new ArrayList<>(result);
    }

    /**
     * @return the directories scanned by default: PATH, then the well-known
     * version-manager and system directories (each only when it exists)
     */
    public static List<Path> defaultSearchDirs() {
        List<Path> dirs = new ArrayList<>();
        String pathEnv = System.getenv("PATH");
        if (pathEnv != null && !pathEnv.isBlank()) {
            for (String entry : pathEnv.split(java.io.File.pathSeparator)) {
                if (!entry.isBlank()) {
                    dirs.add(Paths.get(entry));
                }
            }
        }
        Path home = PathUtils.getHomeDirectory();
        // Every installed nvm version (a GUI process's PATH usually misses these).
        Path nvmVersions = home.resolve(".nvm").resolve("versions").resolve("node");
        if (Files.isDirectory(nvmVersions)) {
            try (var versions = Files.list(nvmVersions)) {
                for (Path version : versions.filter(Files::isDirectory).toList()) {
                    if (SystemUtils.IS_OS_WINDOWS) {
                        dirs.add(version);
                    } else {
                        dirs.add(version.resolve("bin"));
                    }
                }
            } catch (java.io.IOException e) {
                // An unreadable nvm directory is not fatal: the remaining scan continues.
            }
        }
        dirs.add(home.resolve(".local").resolve("bin"));
        dirs.add(home.resolve(".cargo").resolve("bin"));
        dirs.add(home.resolve(".npm-global").resolve("bin"));
        dirs.add(Paths.get("/usr/local/bin"));
        dirs.add(Paths.get("/opt/homebrew/bin"));
        dirs.add(Paths.get("/usr/bin"));
        dirs.add(Paths.get("/bin"));
        return dirs;
    }

    @Override
    public String getName() {
        return "From system";
    }

    @Override
    public String getDescription() {
        return "Detects Node.js installations on this system (including nvm-managed ones) and lets you pick one";
    }

    @Override
    public Icon getIcon() {
        return JIPipe.RESOURCES.getIcon16("apps/utilities-terminal.png");
    }

    @Override
    public boolean accepts(Class<? extends JIPipeEnvironment> environmentClass) {
        return NodeJsEnvironment.class.equals(environmentClass);
    }
}
