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
import org.hkijena.jipipe.api.acp.AcpAgentContextProvisioner;
import org.hkijena.jipipe.api.acp.AcpAgentConventions;
import org.hkijena.jipipe.api.automation.AutomationContext;
import org.hkijena.jipipe.api.automation.AutomationOperation;
import org.hkijena.jipipe.api.automation.AutomationOperationCategory;
import org.hkijena.jipipe.api.automation.AutomationSchemaSpec;
import org.hkijena.jipipe.api.automation.AutomationToolScope;
import org.hkijena.jipipe.api.project.JIPipeProject;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;

/**
 * The MCP project initialization operations (work item #1427): the
 * provisioning side of the initialization gate. An agent that connects over
 * MCP never went through an ACP session open, so nothing provisioned its
 * agent context; {@code initialize_project} runs the same
 * {@link AcpAgentContextProvisioner} call the ACP session open makes for the
 * agent id the outside agent states, and {@code list_supported_agents}
 * serves the supported ids. Both are read-only in the permission sense: the
 * provisioning writes only the managed block (user content is preserved) and
 * the skill files. The dispatch-side gate lives in the desktop MCP
 * integration; {@link #isInitializationRequired} is its decision function.
 */
public class ProjectInitializationOperations {

    private static final ObjectMapper mapper = new ObjectMapper();

    /**
     * The id of the {@code initialize_project} operation (stable string
     * literal, persisted in permission settings): the shared constant of the
     * operation and of the gate's exemption.
     */
    public static final String INITIALIZE_PROJECT_ID = "initialize_project";

    /**
     * The agent-facing redirect the gate returns for an uninitialized
     * project: a normal result (not an error envelope), so the agent reads it
     * as its instruction. Names the project, the required {@code agent}
     * parameter, and the lookup operation.
     *
     * @param projectName the display name of the uninitialized project (may
     *                    be null; the field is then omitted)
     */
    public static JsonNode initializationRequiredResult(String projectName) {
        ObjectNode node = mapper.createObjectNode();
        node.put("initialization_required", true);
        node.put("next", INITIALIZE_PROJECT_ID);
        String display = projectName == null || projectName.isBlank() ? "" : " '" + projectName + "'";
        if (projectName != null && !projectName.isBlank()) {
            node.put("project", projectName);
        }
        node.put("message", "This project" + display + " is not initialized for MCP access. Call the "
                + "initialize_project operation first: its required agent parameter selects the context "
                + "conventions for your client (list_supported_agents lists the valid values). When several "
                + "projects are open, call list_projects first and pass its routable project id. Initialization "
                + "writes the managed JIPipe instruction block and the agent skills into the project directory "
                + "and reports where to work.");
        return node;
    }

    /**
     * The gate decision of the MCP initialization enforcement. The
     * {@code initialize_project} operation itself is always exempt: a gate
     * that redirected the redirect target would deadlock the agent (it calls
     * the one operation the gate names and is redirected again).
     * Registry-global operations are exempt as well ({@code list_supported_agents} is
     * named by the redirect message itself, so gating it would be a circular
     * instruction): only {@link AutomationToolScope#PROJECT_BOUND} operations
     * target a project. An unknown operation (null scope) is not gated: it
     * fails with its own error.
     *
     * @param enforce         the "Enforce project initialization" setting
     * @param scope           the dispatched operation's tool scope (null when
     *                        the operation is not registered)
     * @param operationId     the dispatched operation id
     * @param projectKey      the resolved project key (the window session id)
     * @param initializedKeys the keys initialized in this instance (in-memory;
     *                        they die with the instance, so each instance
     *                        lifetime re-initializes once and refreshes the
     *                        instructions)
     * @return true when the dispatch must be replaced by the redirect
     */
    public static boolean isInitializationRequired(boolean enforce, AutomationToolScope scope, String operationId,
                                                   String projectKey, Set<String> initializedKeys) {
        return enforce
                && scope == AutomationToolScope.PROJECT_BOUND
                && !INITIALIZE_PROJECT_ID.equals(operationId)
                && (projectKey == null || !initializedKeys.contains(projectKey));
    }

    /**
     * Lists the agents {@code initialize_project} supports (the MCP-side
     * registry of {@link AcpAgentConventions#SUPPORTED_AGENTS}): id, display
     * name, and the conventions' instruction file and skill root (relative to
     * the project directory).
     */
    public static class ListSupportedAgents implements AutomationOperation {
        @Override
        public String getId() {
            return "list_supported_agents";
        }

        @Override
        public String getDescription() {
            return "Lists the agents initialize_project supports (id, name, instruction file, skill root); "
                    + "pass one as initialize_project's required agent parameter (generic for agents without "
                    + "their own conventions)";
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
        public AutomationToolScope getToolScope() {
            // The lookup the redirect message itself names: callable without a
            // project, and never gated (an INSTANCE_GLOBAL tool carries no
            // injected project argument and is exempt from the gate's
            // project-bound decision).
            return AutomationToolScope.INSTANCE_GLOBAL;
        }

        @Override
        public JsonNode execute(AutomationContext ctx, JsonNode params) {
            ArrayNode array = mapper.createArrayNode();
            for (AcpAgentConventions.SupportedAgent agent : AcpAgentConventions.SUPPORTED_AGENTS) {
                ObjectNode entry = array.addObject();
                entry.put("id", agent.id());
                entry.put("name", agent.displayName());
                entry.put("instruction_file", agent.conventions().instructionFile());
                entry.put("skill_root", agent.conventions().skillRoot());
            }
            return array;
        }
    }

    /**
     * Initializes the current project for external MCP agents: provisions the
     * managed JIPipe instruction block and the agent skills into the project
     * directory (the same provisioning an ACP session open performs), then
     * reports the paths and instructions the agent needs. Read-only in the
     * permission sense: only the managed block content (between the
     * provisioner's markers, user content preserved) and the skill files are
     * written, so the operation defaults to Allow; the managed-block upsert
     * replaces stale instructions, which is how agent instructions stay
     * current across JIPipe updates.
     */
    public static class InitializeProject implements AutomationOperation {

        private static final AutomationSchemaSpec SPEC = AutomationSchemaSpec.object()
                .enumeration("agent", "The agent whose context conventions to provision, as reported by "
                        + "list_supported_agents (generic for agents without their own conventions)",
                        AcpAgentConventions.SUPPORTED_AGENTS.stream()
                                .map(AcpAgentConventions.SupportedAgent::id)
                                .toArray(String[]::new))
                .required()
                .build();

        @Override
        public String getId() {
            return INITIALIZE_PROJECT_ID;
        }

        @Override
        public String getDescription() {
            return "Initializes the current project for external MCP agents: provisions the JIPipe instruction "
                    + "block and the agent skills into the project directory, and returns the paths and "
                    + "instructions the agent needs (required parameter: agent, as reported by "
                    + "list_supported_agents)";
        }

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
            JIPipeProject project = ctx.getProject();
            if (project == null) {
                throw new IllegalArgumentException(
                        "No project is open: open or create a project first, then run initialize_project again");
            }
            if (project.getWorkDirectory() == null) {
                // The context directory must be the project folder: the
                // contextDirectory() fallback would scatter the context into
                // an unsaved project's temporary base directory.
                throw new IllegalArgumentException(
                        "The project is not saved: save the project file first, then run initialize_project again");
            }
            AcpAgentConventions conventions = AcpAgentConventions.forSupportedAgentId(params.get("agent").asText());
            Path contextDirectory = project.getWorkDirectory();
            AcpAgentContextProvisioner.provision(contextDirectory, conventions,
                    AcpAgentContextDirectories.namedUserPaths(project));
            Path instructionFile = contextDirectory.resolve(conventions.instructionFile()).toAbsolutePath();
            Path skillRoot = contextDirectory.resolve(conventions.skillRoot()).toAbsolutePath();
            // The provisioner deliberately swallows I/O failures (ACP semantics:
            // a broken context must never block a session open). The MCP path
            // must not report success for a broken context: verify the
            // post-conditions, so the agent learns about the failure and the
            // gate does not mark the project initialized.
            if (!Files.isRegularFile(instructionFile)
                    || !Files.isRegularFile(skillRoot.resolve(AcpAgentContextProvisioner.SKILL_IDS.get(0))
                    .resolve("SKILL.md"))) {
                throw new IllegalStateException("Initialization failed: the agent context could not be written to '"
                        + contextDirectory.toAbsolutePath() + "'. Check that the project directory is writable, "
                        + "then run initialize_project again.");
            }
            ObjectNode result = mapper.createObjectNode();
            result.put("agent", params.get("agent").asText());
            result.put("project_directory", contextDirectory.toAbsolutePath().toString());
            result.put("instruction_file", instructionFile.toString());
            result.put("skill_root", skillRoot.toString());
            ArrayNode skills = result.putArray("skills");
            AcpAgentContextProvisioner.SKILL_IDS.forEach(skills::add);
            result.put("message", "Initialization complete. Work from the project directory '"
                    + contextDirectory.toAbsolutePath() + "'. Read '" + instructionFile
                    + "' and follow its managed JIPipe block: it routes your request to the skills provisioned "
                    + "under '" + skillRoot + "' (also available via the MCP operations list_skills and "
                    + "load_skill). Re-run initialize_project after a JIPipe update to refresh the instructions.");
            return result;
        }
    }
}
