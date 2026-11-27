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

import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.api.project.JIPipeProject;
import org.hkijena.jipipe.plugins.parameters.library.primitives.optional.OptionalPathParameter;
import org.hkijena.jipipe.plugins.settings.project.JIPipeDataStorageProjectSettings;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Headless tests for the ONE definition of the directories an ACP agent
 * session is rooted in and can reach: the context directory is the project
 * folder (the user-visible work directory), never the JIPX workspace folder,
 * and the user paths resolve to the session's additional directories.
 */
class AcpAgentContextDirectoriesTest {

    @BeforeAll
    static void boot() {
        // JIPipeProject's dynamic parameter collections (the user paths) need
        // the registered parameter types of a live JIPipe instance.
        JIPipe.ensureInstance();
    }

    @Test
    void contextDirectoryIsTheProjectFolderWhenTheWorkDirectoryExists(@TempDir Path projectDir) {
        JIPipeProject project = new JIPipeProject();
        project.setWorkDirectory(projectDir);
        assertEquals(projectDir, AcpAgentContextDirectories.contextDirectory(project));
    }

    @Test
    void contextDirectoryFallsBackToTheTemporaryBaseDirectoryWithoutAWorkDirectory(@TempDir Path tempBase) {
        JIPipeProject project = new JIPipeProject();
        // The temporary base directory re-resolves (it generates a fresh
        // random child per project), so pin it with an absolute override:
        // with the override set, the first call caches a child of the
        // override and every later call returns that same cached directory.
        project.getSettingsSheet(JIPipeDataStorageProjectSettings.ID, JIPipeDataStorageProjectSettings.class)
                .setOverrideTempDirectory(new OptionalPathParameter(tempBase, true));
        Path expected = project.getTemporaryBaseDirectory();
        assertEquals(expected, AcpAgentContextDirectories.contextDirectory(project));
    }

    @Test
    void userPathDirectoriesResolveToAbsoluteStringsSortedByKey(@TempDir Path projectDir, @TempDir Path datasets) {
        JIPipeProject project = new JIPipeProject();
        project.setWorkDirectory(projectDir);
        project.getMetadata().getUserPaths().setUserPath("zeta", datasets.resolve("z"));
        project.getMetadata().getUserPaths().setUserPath("alpha", datasets.resolve("a"));
        List<String> directories = AcpAgentContextDirectories.userPathDirectories(project);
        assertEquals(2, directories.size());
        assertEquals(datasets.resolve("a").toAbsolutePath().toString(), directories.get(0));
        assertEquals(datasets.resolve("z").toAbsolutePath().toString(), directories.get(1));
    }

    @Test
    void userPathDirectoriesAreEmptyWithoutAWorkDirectory(@TempDir Path datasets) {
        JIPipeProject project = new JIPipeProject();
        project.getMetadata().getUserPaths().setUserPath("datasets", datasets);
        assertTrue(AcpAgentContextDirectories.userPathDirectories(project).isEmpty());
        assertTrue(AcpAgentContextDirectories.namedUserPaths(project).isEmpty());
    }

    @Test
    void namedUserPathsCarryTheUserPathKeys(@TempDir Path projectDir, @TempDir Path datasets) {
        JIPipeProject project = new JIPipeProject();
        project.setWorkDirectory(projectDir);
        project.getMetadata().getUserPaths().setUserPath("datasets", datasets);
        Map<String, Path> named = AcpAgentContextDirectories.namedUserPaths(project);
        assertEquals(Map.of("datasets", datasets.toAbsolutePath()), named);
    }
}
