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

package org.hkijena.jipipe.api.nodes.database;

import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.api.DefaultJIPipeRunnable;
import org.hkijena.jipipe.api.JIPipeNodeTemplate;
import org.hkijena.jipipe.api.compartments.algorithms.JIPipeProjectCompartment;
import org.hkijena.jipipe.api.nodes.JIPipeGraphNode;
import org.hkijena.jipipe.api.nodes.JIPipeNodeExample;
import org.hkijena.jipipe.api.nodes.JIPipeNodeInfo;
import org.hkijena.jipipe.api.nodes.database.entries.*;
import org.hkijena.jipipe.api.nodes.taxonomy.TaxonomyView;
import org.hkijena.jipipe.api.nodes.taxonomy.functions.GraphFunction;
import org.hkijena.jipipe.api.service.components.JIPipeNodesServiceComponent;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public class JIPipeNodeDatabaseBuilderRun extends DefaultJIPipeRunnable {

    /**
     * The cached global entries. Published atomically by {@link #run()}:
     * readers see either {@code null} (build it) or a complete list, never
     * a half-populated one.
     */
    private static volatile List<JIPipeNodeDatabaseEntry> CACHED_GLOBAL_ENTRIES;
    private final JIPipeNodeDatabase database;

    public JIPipeNodeDatabaseBuilderRun(JIPipeNodeDatabase database) {
        this.database = database;
    }

    @Override
    public String getTaskLabel() {
        return "Rebuild node database";
    }

    @Override
    public void run() {
        JIPipeNodesServiceComponent nodeRegistry = JIPipe.getNodes();
        List<JIPipeNodeDatabaseEntry> newEntries = new ArrayList<>();

        // Builder runs can execute concurrently: the database constructor
        // enqueues a builder run on the background queue while a caller can
        // run another builder on its own thread. The cache is therefore
        // published atomically: build into a local list and assign the
        // field exactly once under the class lock, so a concurrent reader
        // sees either no cache (and builds it) or a complete list. Reading
        // a half-populated cache silently dropped tail entries of the
        // registry scan and flaked TemplateRelationSourceTest on CI
        // (pipeline 2694, job 11453).
        synchronized (JIPipeNodeDatabaseBuilderRun.class) {
            if (CACHED_GLOBAL_ENTRIES == null) {
                List<JIPipeNodeDatabaseEntry> cached = new ArrayList<>();
                // Add creation of nodes by info
                for (Map.Entry<String, JIPipeNodeInfo> entry : nodeRegistry.getRegisteredNodeInfos().entrySet()) {
                    JIPipeNodeInfo nodeInfo = entry.getValue();
                    if (nodeInfo.isHidden() || TaxonomyView.isUnderFunction(nodeInfo, GraphFunction.class)) {
                        continue;
                    }
                    {
                        CreateNewNodeByInfoDatabaseEntry newEntry = new CreateNewNodeByInfoDatabaseEntry("create-node-by-info:" + entry.getKey(), nodeInfo);
                        cached.add(newEntry);
                    }
                    // Add node example creation
                    ArrayList<JIPipeNodeExample> examples = new ArrayList<>(nodeRegistry.getNodeExamples(entry.getKey()));
                    for (int i = 0; i < examples.size(); i++) {
                        JIPipeNodeExample example = examples.get(i);
                        CreateNewNodeByExampleDatabaseEntry newEntry = new CreateNewNodeByExampleDatabaseEntry("create-node-by-example:" + entry.getKey() + ":[" + i + "]", example);
                        cached.add(newEntry);
                    }
                }

                // Create compartments
                {
                    CreateNewCompartmentNodeDatabaseEntry entry = new CreateNewCompartmentNodeDatabaseEntry();
                    cached.add(entry);
                }
                CACHED_GLOBAL_ENTRIES = cached;
            }
            newEntries.addAll(CACHED_GLOBAL_ENTRIES);
        }

        if (database.getProject() != null) {
            // Add existing nodes
            for (JIPipeGraphNode graphNode : database.getProject().getGraph().getGraphNodes()) {
                newEntries.add(new ExistingPipelineNodeDatabaseEntry("existing-pipeline-node:" + graphNode.getUUIDInParentGraph(), graphNode));
            }

            // Add existing compartments
            for (Map.Entry<UUID, JIPipeProjectCompartment> entry : database.getProject().getCompartments().entrySet()) {
                newEntries.add(new ExistingCompartmentDatabaseEntry("existing-compartment:" + entry.getKey(), entry.getValue()));
            }
        }

        // Create from templates
        for (JIPipeNodeTemplate template : JIPipe.getNodeTemplates().getAllTemplates(database.getProject())) {
            try {
                // R7 call site (b): migrate project-scope (and re-affirm global)
                // legacy "menu-path" at entry-build time, before the entry reads
                // the migrated taxonomy function / footer. Idempotent +
                // order-safe, so the double-call with the global-reload path
                // (call site a) is harmless.
                template.migrateLegacyMenuPath();
                CreateNewNodesByTemplateDatabaseEntry newEntry = new CreateNewNodesByTemplateDatabaseEntry(template, determineTemplateScope(template));
                newEntries.add(newEntry);
            } catch (Throwable ignored) {
            }
        }

        database.setEntries(newEntries);
        database.buildIndex();
        // Rebuild the Similar/Previous/Next relation index eagerly so that,
        // after this rebuild, the first UI relations() query reads current
        // family-step + template-graph data without a lazy re-mine.
        database.rebuildRelationIndex();
    }

    /**
     * Determines the {@link TemplateScope} of a template from its storage
     * location: plugin-provided templates are {@link TemplateScope#System},
     * repository-downloaded templates in the user's global store are
     * {@link TemplateScope#Downloaded}, the remaining user-global templates
     * are {@link TemplateScope#Global}, and everything else (which came from
     * the project metadata) is {@link TemplateScope#Project}.
     */
    private TemplateScope determineTemplateScope(JIPipeNodeTemplate template) {
        if (JIPipe.getNodeTemplates().isPluginTemplate(template)) {
            return TemplateScope.System;
        }
        if (JIPipe.getNodeTemplates().isInGlobal(template)) {
            return JIPipe.getNodeTemplates().isDownloadedTemplate(template)
                    ? TemplateScope.Downloaded
                    : TemplateScope.Global;
        }
        return TemplateScope.Project;
    }
}
