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

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.hkijena.jipipe.api.acp.AcpAgentContextDirectories;
import org.hkijena.jipipe.api.acp.AcpAgentSkillCatalog;
import org.hkijena.jipipe.api.automation.AutomationContext;
import org.hkijena.jipipe.api.automation.AutomationOperation;
import org.hkijena.jipipe.api.automation.AutomationOperationCategory;
import org.hkijena.jipipe.api.automation.AutomationSchemaSpec;
import org.hkijena.jipipe.api.project.JIPipeProject;

import java.nio.file.Path;
import java.util.List;

/**
 * Built-in skill discovery operations: the read-back of the agent skills the
 * provisioner writes into the ACP context directory (the project's workspace
 * base directory, the same cwd new ACP sessions get, via
 * {@link AcpAgentContextDirectories}). Both operations are read-only; a
 * missing context directory or skills directory is an empty result, never an error.
 */
public class SkillOperations {

    private static final ObjectMapper mapper = new ObjectMapper();

    /**
     * Lists the provisioned agent skills, sorted by id.
     */
    public static class ListSkills implements AutomationOperation {
        @Override
        public String getId() {
            return "list_skills";
        }

        @Override
        public String getDescription() {
            return "Lists the agent skills provisioned for the current project (id, name, description), sorted by id";
        }

        @Override
        public AutomationOperationCategory getCategory() {
            return AutomationOperationCategory.Meta;
        }

        @Override
        public boolean isReadOnly() {
            return true;
        }

        @Override
        public JsonNode execute(AutomationContext ctx, JsonNode params) {
            ArrayNode array = mapper.createArrayNode();
            for (AcpAgentSkillCatalog.AcpAgentSkill skill : AcpAgentSkillCatalog.list(contextDirectory(ctx))) {
                ObjectNode entry = array.addObject();
                entry.put("id", skill.id());
                entry.put("name", skill.name());
                entry.put("description", skill.description());
            }
            return array;
        }
    }

    /**
     * Returns the markdown body of one provisioned agent skill.
     */
    public static class LoadSkill implements AutomationOperation {
        @Override
        public String getId() {
            return "load_skill";
        }

        @Override
        public String getDescription() {
            return "Returns the markdown body of one agent skill provisioned for the current project, by its id (as reported by list_skills)";
        }

        private static final AutomationSchemaSpec SPEC = AutomationSchemaSpec.object()
                .string("id", "The skill id to load, as reported by list_skills").required()
                .build();

        @Override
        public AutomationSchemaSpec getSchemaSpec() {
            return SPEC;
        }

        @Override
        public AutomationOperationCategory getCategory() {
            return AutomationOperationCategory.Meta;
        }

        @Override
        public boolean isReadOnly() {
            return true;
        }

        @Override
        public JsonNode execute(AutomationContext ctx, JsonNode params) {
            String id = params.get("id").asText();
            String body = AcpAgentSkillCatalog.body(contextDirectory(ctx), id)
                    .orElseThrow(() -> new IllegalArgumentException("Unknown skill '" + id
                            + "'. Available skills: " + availableIds(ctx)));
            return mapper.createObjectNode().put("id", id).put("body", body);
        }
    }

    /**
     * The catalog's context directory: the open project's ACP context directory
     * (the workspace base directory, the agent cwd). A null project fails
     * closed in the catalog (empty results), so no directory is resolved here.
     */
    private static Path contextDirectory(AutomationContext ctx) {
        JIPipeProject project = ctx.getProject();
        return project == null ? null : AcpAgentContextDirectories.contextDirectory(project);
    }

    private static String availableIds(AutomationContext ctx) {
        List<String> ids = AcpAgentSkillCatalog.list(contextDirectory(ctx)).stream()
                .map(AcpAgentSkillCatalog.AcpAgentSkill::id)
                .toList();
        return ids.isEmpty() ? "(none)" : String.join(", ", ids);
    }
}
