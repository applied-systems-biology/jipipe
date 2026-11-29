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

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * The ONE definition of the directories an ACP agent session is rooted in and
 * can reach, shared by the desktop workbench (the cwd of new ACP sessions and
 * the session records' additional directories) and the automation operations
 * (the root the provisioned agent skills are read back from), so the
 * provisioner's tree and the readers cannot drift.
 * <p>
 * <b>Project folder vs. workspace folder (do not mix these up).</b> The
 * context directory is the <em>project folder</em>
 * ({@link JIPipeProject#getWorkDirectory()}): the user-visible directory that
 * contains the project file and the user's data. The <em>workspace folder</em>
 * ({@link org.hkijena.jipipe.api.project.jipx.JIPipeProjectWorkspace}) is
 * something entirely different: JIPipe's INTERNAL materialized copy of the
 * project parts plus {@code workspace.json} state, stored inside the project's
 * temporary directory. The workspace folder is never shown to the user and
 * must NEVER be used as an agent session's cwd, sandbox root, or provisioning
 * target - an agent rooted there cannot see any of the user's files ("can you
 * see my image file" means the files in the project folder or its children,
 * plus the folders linked through the user paths system).
 */
public final class AcpAgentContextDirectories {

    private AcpAgentContextDirectories() {
    }

    /**
     * Returns the context directory of a project: the <b>project folder</b>
     * (the user-visible {@link JIPipeProject#getWorkDirectory() work
     * directory}, which contains the project file and the user's data). This
     * is the cwd new ACP sessions get, the directory the agent context
     * provisioner writes the launched agent's conventions into (its
     * instruction file plus the seven skills under its own skill root), and
     * the directory "Open session folder" navigates to.
     * <p>
     * This is deliberately NOT the JIPX {@link
     * org.hkijena.jipipe.api.project.jipx.JIPipeProjectWorkspace workspace}
     * folder: that is JIPipe-internal data inside the project's temporary
     * directory, invisible to the user and useless to the agent (the agent
     * could not see any of the user's files from there). Falls back to the
     * project's temporary base directory only while the project has no work
     * directory (an unsaved project; the desktop session-start flow offers
     * saving first, so this fallback is the rare "start anyway" path).
     *
     * @param project the project, never null
     * @return the context directory
     */
    public static Path contextDirectory(JIPipeProject project) {
        if (project.getWorkDirectory() != null) {
            return project.getWorkDirectory();
        }
        return project.getTemporaryBaseDirectory();
    }

    /**
     * Returns the additional directories an ACP session of this project can
     * reach beyond its context directory: the folders linked through the
     * project's <b>user paths</b> system (project settings), resolved against
     * the work directory. These are real user datasets - users actively steer
     * workflows to them - so they are added to every new session record (the
     * sandbox's additional directories) and surfaced in the provisioned
     * instruction block, so the agent knows they exist and where they are.
     * <p>
     * The returned paths are absolute, sorted by the user path's key for
     * stable provisioning output, and free of duplicates. Empty when the
     * project has no work directory yet (an unsaved project resolves no user
     * paths) or defines none.
     *
     * @param project the project, never null
     * @return the resolved user path directories as absolute path strings, never null
     */
    public static List<String> userPathDirectories(JIPipeProject project) {
        Map<String, Path> named = namedUserPaths(project);
        List<String> result = new ArrayList<>();
        for (Map.Entry<String, Path> entry : named.entrySet()) {
            String absolute = entry.getValue().toAbsolutePath().toString();
            if (!result.contains(absolute)) {
                result.add(absolute);
            }
        }
        return result;
    }

    /**
     * Returns the project's user paths as a key-to-absolute-path map (sorted
     * by key) for the instruction block (the section the agent reads to learn
     * which linked dataset folders exist and what the user calls them).
     * Empty when the project has no work directory yet (an unsaved project
     * resolves no user paths) or defines none.
     *
     * @param project the project, never null
     * @return the named user paths, never null
     */
    public static Map<String, Path> namedUserPaths(JIPipeProject project) {
        if (project.getWorkDirectory() == null) {
            return Map.of();
        }
        Map<String, Path> userPaths = project.getUserPathMap();
        if (userPaths == null || userPaths.isEmpty()) {
            return Map.of();
        }
        Map<String, Path> sorted = new TreeMap<>(Comparator.nullsLast(Comparator.naturalOrder()));
        sorted.putAll(userPaths);
        Map<String, Path> result = new LinkedHashMap<>();
        for (Map.Entry<String, Path> entry : sorted.entrySet()) {
            if (entry.getValue() != null) {
                result.put(entry.getKey(), entry.getValue().toAbsolutePath());
            }
        }
        return result;
    }
}
