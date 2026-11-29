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
import org.hkijena.jipipe.api.automation.AutomationContext;
import org.hkijena.jipipe.api.automation.InstrumentationEventBus;
import org.hkijena.jipipe.api.automation.InstrumentationJobManager;
import org.hkijena.jipipe.api.automation.JIPipeAutomationAPI;
import org.hkijena.jipipe.api.nodes.JIPipeGraphNode;
import org.hkijena.jipipe.api.project.JIPipeProject;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The set_parameter conversion contract of the folder-list data source,
 * pinned from the blob-analysis agent session: the agent set folder-paths
 * through the automation layer and observed a doubled output, so the
 * converter must be shown to store exactly one path for a plain-text value.
 * The full-run row-count contract lives in jipipe-launcher
 * (FolderListDataSourceRunTest: the run needs every plugin's data types).
 */
class FolderListDataSourceParameterTest {

    private static final String NODE_ID = "test-folder-list-datasource";

    @BeforeAll
    static void ensureJIPipe() {
        JIPipe.ensureInstance();
        // The filesystem plugin is not loaded in the core test context: the
        // node type is registered directly (SetParameterValueConversionTest
        // pattern)
        if (!JIPipe.getNodes().hasNodeInfoWithId(NODE_ID)) {
            JIPipe.getNodes().register(
                    new org.hkijena.jipipe.api.nodes.infos.JIPipeJavaNodeInfo(NODE_ID, FolderListDataSource.class),
                    new org.hkijena.jipipe.JIPipeMutableDependency("folder-list-parameter-test", "1.0.0",
                            "folder-list-parameter-test"));
        }
    }

    @Test
    void theAutomationParameterValueStoresExactlyOnePath(@TempDir Path tempDir) {
        Path folder = tempDir.resolve("blobs");
        folder.toFile().mkdirs();
        JIPipeProject project = new JIPipeProject();
        JIPipeGraphNode node = JIPipe.createNode(NODE_ID);
        project.getGraph().insertNode(node, null);
        InstrumentationEventBus eventBus = new InstrumentationEventBus();
        AutomationContext ctx = new AutomationContext(project, "test", new JIPipeProgressInfo(), eventBus,
                new InstrumentationJobManager(eventBus, "test"));

        JIPipeAutomationAPI.setParameter(ctx, project.getGraph().getAliasIdOf(node), "folder-paths",
                folder.toString());

        FolderListDataSource source = (FolderListDataSource) node;
        assertEquals(1, source.getFolderPaths().size(),
                "the set_parameter conversion must store exactly one path, got " + source.getFolderPaths());
        assertEquals(folder, source.getFolderPaths().get(0));
    }
}
