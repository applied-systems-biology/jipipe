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
import org.hkijena.jipipe.api.JIPipeNodeTemplate;
import org.hkijena.jipipe.api.nodes.JIPipeNodeInfo;
import org.hkijena.jipipe.api.nodes.database.embeddings.JIPipeEmbeddingDatabase;
import org.hkijena.jipipe.api.nodes.database.entries.CreateNewNodeByInfoDatabaseEntry;
import org.hkijena.jipipe.api.nodes.database.entries.CreateNewNodesByTemplateDatabaseEntry;
import org.hkijena.jipipe.api.nodes.database.entries.TemplateScope;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.Set;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Verifies the embedding-tier classification contract of #1469: System-scope
 * template entries are global (their deterministic ids are pre-embedded in
 * the shipped bundle), every other template scope stays local (transient),
 * and the node/example/custom prefixes keep their existing global status.
 */
class AINodeDatabaseSearchTieringTest {

    @BeforeAll
    static void boot() {
        JIPipe.ensureInstance();
    }

    @Test
    void systemScopeTemplatesAreGlobalOtherScopesAreLocal() {
        for (TemplateScope scope : TemplateScope.values()) {
            JIPipeNodeTemplate t = new JIPipeNodeTemplate();
            t.setName("Tiering " + scope);
            t.setData("{\"nodes\": [], \"edges\": []}");
            CreateNewNodesByTemplateDatabaseEntry entry = new CreateNewNodesByTemplateDatabaseEntry(t, scope);
            assertThat(JIPipeAINodeDatabaseSearch.isGlobalEntry(entry))
                    .as("scope %s", scope)
                    .isEqualTo(scope == TemplateScope.System);
        }
    }

    @Test
    void nodeInfoEntriesRemainGlobal() {
        JIPipeNodeInfo info = JIPipe.getNodes().getRegisteredNodeInfos().values().iterator().next();
        assertThat(JIPipeAINodeDatabaseSearch.isGlobalEntry(new CreateNewNodeByInfoDatabaseEntry("create-node-by-info:" + info.getId(), info))).isTrue();
    }

    @Test
    void nodeDatabaseTemplateEntryIdsMatchTheDerivedUuids() {
        JIPipeNodeDatabase database = JIPipeNodeDatabase.getInstance();
        new JIPipeNodeDatabaseBuilderRun(database).run();
        Set<String> entryIds = database.getEntries().stream()
                .map(JIPipeEmbeddingDatabase::entryToId)
                .filter(id -> id.startsWith("node-template:"))
                .collect(Collectors.toSet());
        Set<String> expected = JIPipe.getNodeTemplates().getAllTemplates(null).stream()
                .filter(t -> JIPipeNodeTemplate.SOURCE_EXTENSION.equals(t.getSource()))
                .map(t -> "node-template:" + JIPipeNodeTemplate.deterministicPluginTemplateUUID(t))
                .collect(Collectors.toSet());
        assertThat(entryIds).isEqualTo(expected);
    }
}
