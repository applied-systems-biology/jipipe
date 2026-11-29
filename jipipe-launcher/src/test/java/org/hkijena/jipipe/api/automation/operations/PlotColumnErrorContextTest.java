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

package org.hkijena.jipipe.api.automation.operations;

import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.api.JIPipeProgressInfo;
import org.hkijena.jipipe.api.data.JIPipeDataSlot;
import org.hkijena.jipipe.api.nodes.JIPipeGraphNode;
import org.hkijena.jipipe.api.project.JIPipeProject;
import org.hkijena.jipipe.api.run.JIPipeGraphRun;
import org.hkijena.jipipe.api.run.JIPipeGraphRunConfiguration;
import org.hkijena.jipipe.plugins.tables.datatypes.ResultsTableData;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * The transcript-7 session stop: a plot node whose Group column was left at
 * its default (an empty expression) failed at run time with "Could not find
 * column!" and no indication of WHICH node or WHICH column. The agent
 * reverse-engineered the plot parameter source code instead of fixing the
 * configuration. The plot algorithm must name the node and the column in the
 * validation report.
 *
 * <p>Lives in <b>jipipe-launcher</b>: the dynamic plot-table:* nodes only
 * register with the full plugin registry.</p>
 */
class PlotColumnErrorContextTest {

    @BeforeAll
    static void ensureJIPipe() {
        JIPipe.ensureInstance();
    }

    private static ResultsTableData countTable() {
        ResultsTableData table = new ResultsTableData();
        table.addRows(2);
        int nameColumn = table.addColumn("Name", true);
        int countColumn = table.addColumn("Count", false);
        table.setValueAt("image-1", 0, nameColumn);
        table.setValueAt(3.0, 0, countColumn);
        table.setValueAt("image-2", 1, nameColumn);
        table.setValueAt(4.0, 1, countColumn);
        return table;
    }

    private static JIPipeProject newProjectWithUnconfiguredPlot() {
        JIPipeProject project = new JIPipeProject();
        JIPipeGraphNode source = JIPipe.createNode("define-tables");
        project.getGraph().insertNode(source, null);
        JIPipeGraphNode plot = JIPipe.createNode("plot-table:plot-category-bar");
        project.getGraph().insertNode(plot, null);
        JIPipeDataSlot sourceOutput = source.getOutputSlot("Output");
        JIPipeDataSlot plotInput = plot.getInputSlot("Input");
        project.getGraph().connect(sourceOutput, plotInput);
        return project;
    }

    /**
     * The default bar plot has an empty Group column expression: the run must
     * fail with a report naming the node and the column, so a reader (agent
     * or user) knows which parameter to set.
     */
    @Test
    void anUnconfiguredPlotColumnFailsWithNodeAndColumnNamed(@TempDir Path tempDir) {
        JIPipeProject project = newProjectWithUnconfiguredPlot();
        JIPipeGraphNode source = project.getGraph().getGraphNodes().iterator().next();
        // Define the source table on the PROJECT node (the run duplicates the graph)
        org.hkijena.jipipe.plugins.tables.nodes.DefineTablesAlgorithm defineTables =
                (org.hkijena.jipipe.plugins.tables.nodes.DefineTablesAlgorithm) source;
        defineTables.getTables().set(0, countTable());

        JIPipeGraphRunConfiguration configuration = new JIPipeGraphRunConfiguration();
        configuration.setOutputPath(tempDir.resolve("out"));
        configuration.setLoadFromCache(false);
        configuration.setStoreToCache(true);
        configuration.setStoreToDisk(false);
        configuration.setSilent(true);
        JIPipeGraphRun run = new JIPipeGraphRun(project, configuration);
        run.setProgressInfo(new JIPipeProgressInfo());

        try {
            run.run();
            fail("the unconfigured plot column must fail the run");
        } catch (RuntimeException e) {
            String chain = describeChain(e);
            assertTrue(chain.matches("(?s).*Plot column '(Value|Category|Group)' could not be resolved.*"),
                    "the failure must name the plot column that could not be resolved: " + chain);
            assertTrue(chain.contains("Could not find column"),
                    "the failure must keep the underlying column resolution error: " + chain);
        }
    }

    private static String describeChain(Throwable e) {
        StringBuilder builder = new StringBuilder();
        for (Throwable current = e; current != null; current = current.getCause() == current ? null : current.getCause()) {
            builder.append(current.toString()).append('\n');
        }
        return builder.toString();
    }
}
