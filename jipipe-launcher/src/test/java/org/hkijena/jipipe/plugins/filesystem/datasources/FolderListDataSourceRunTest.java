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

package org.hkijena.jipipe.plugins.filesystem.datasources;

import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.api.JIPipeProgressInfo;
import org.hkijena.jipipe.api.nodes.JIPipeGraphNode;
import org.hkijena.jipipe.api.project.JIPipeProject;
import org.hkijena.jipipe.api.run.JIPipeGraphRun;
import org.hkijena.jipipe.api.run.JIPipeGraphRunConfiguration;
import org.hkijena.jipipe.plugins.parameters.library.filesystem.PathList;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The data-source run contract pinned from the blob-analysis agent session:
 * the session's probes showed the Folder list node emitting TWO identical
 * folder items for ONE stored path (which multiplied every later stage), and
 * the doubling survived a clear-run-restore cycle. These tests run the real
 * node through the real project run and pin that one stored path is one
 * output row, across repeated runs.
 * <p>
 * Lives in <b>jipipe-launcher</b>: the run needs the filesystem plugin's
 * registered data types (the conversion graph Dijkstra fails on
 * unregistered types), and only this module sees every plugin (the
 * KdbCorpusIntegrityTest bootstrap rationale).
 */
class FolderListDataSourceRunTest {

    @BeforeAll
    static void ensureJIPipe() {
        JIPipe.ensureInstance();
    }

    private static JIPipeProject newProjectWithFolderList(Path folder) {
        // A compartment-less node (the run's data flow graph only needs the
        // project graph; the data source does not read the compartment)
        JIPipeProject project = new JIPipeProject();
        JIPipeGraphNode node = JIPipe.createNode("import-folder-list");
        project.getGraph().insertNode(node, null);
        ((FolderListDataSource) node).setFolderPaths(new PathList(List.of(folder)));
        return project;
    }

    private static int runAndCountOutputRows(JIPipeProject project, Path tempDir) {
        JIPipeGraphRunConfiguration configuration = new JIPipeGraphRunConfiguration();
        configuration.setOutputPath(tempDir.resolve("out"));
        configuration.setLoadFromCache(false);
        configuration.setStoreToCache(true);
        configuration.setStoreToDisk(false);
        configuration.setSilent(true);
        JIPipeGraphRun run = new JIPipeGraphRun(project, configuration);
        run.setProgressInfo(new JIPipeProgressInfo());
        run.run();
        // The run clears its graph copy's slots at the end: the rows live in
        // the project cache (the same place query_data reads)
        JIPipeGraphNode source = project.getGraph().getGraphNodes().iterator().next();
        org.hkijena.jipipe.api.data.JIPipeDataTable table = project.getCache()
                .query(source, source.getUUIDInParentGraph(), new JIPipeProgressInfo())
                .get("Folder paths");
        return table == null ? 0 : table.getRowCount();
    }

    @Test
    void oneStoredPathIsOneOutputRow(@TempDir Path tempDir) {
        Path folder = tempDir.resolve("blobs");
        folder.toFile().mkdirs();
        JIPipeProject project = newProjectWithFolderList(folder);

        int rows = runAndCountOutputRows(project, tempDir);

        assertEquals(1, rows, "one stored folder path must emit exactly one output row");
    }

    @Test
    void repeatedRunsDoNotAccumulateRows(@TempDir Path tempDir) {
        // The field observation: after a clear-run-restore cycle the node's
        // output still showed the doubled rows - the signature of cached
        // output accumulating across runs
        Path folder = tempDir.resolve("blobs");
        folder.toFile().mkdirs();
        JIPipeProject project = newProjectWithFolderList(folder);

        runAndCountOutputRows(project, tempDir);
        int secondRunRows = runAndCountOutputRows(project, tempDir);

        assertEquals(1, secondRunRows, "a second run must replace, not accumulate, the output rows");
    }
}
