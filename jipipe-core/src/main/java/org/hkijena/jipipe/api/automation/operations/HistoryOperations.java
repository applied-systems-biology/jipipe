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
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.hkijena.jipipe.api.automation.AutomationContext;
import org.hkijena.jipipe.api.automation.AutomationOperation;
import org.hkijena.jipipe.api.automation.AutomationOperationCategory;
import org.hkijena.jipipe.api.automation.AutomationSchemaSpec;
import org.hkijena.jipipe.api.automation.JIPipeAutomationAPI;
import org.hkijena.jipipe.api.compartments.algorithms.JIPipeProjectCompartment;
import org.hkijena.jipipe.api.history.JIPipeProjectHistoryJournal;
import org.hkijena.jipipe.api.nodes.JIPipeGraph;
import org.hkijena.jipipe.api.project.JIPipeProject;

import java.util.UUID;

/**
 * The project-history undo/redo operations of the automation layer: {@code undo} and
 * {@code redo}. They act on the project's history journal the same way the editor's
 * Ctrl+Z / Ctrl+Shift+Z do: they take the newest entry of the editing context's stack,
 * validate and apply the inverse (undo) or forward (redo) delta, and move the entry
 * across all of its member stacks.
 * <p>
 * The editing context is resolved from the {@code compartment-id} parameter: a named
 * context (the journal's sentinel constants), a compartment reference resolved with the
 * same contract as every other mutation (UUID, alias, or display name, via
 * {@link JIPipeAutomationAPI#findCompartment}), or, when the parameter is omitted, the
 * agent's stage context. The stage branch reads the context's graph override (exposed
 * only through {@link AutomationContext#getGraph()}), but a stage working graph is a
 * dedicated graph with its own history journal, not one of the project's compartment
 * graphs, so nothing is derivable for the PROJECT journal this operation acts on (and no
 * production MCP path sets an override today). The omitted case therefore fails by
 * naming the accepted selectors.
 * <p>
 * A refused undo/redo (an empty stack, a stale delta) is a FAILED execution: the
 * operation throws the journal's pinned refusal reason verbatim ({@link
 * JIPipeProjectHistoryJournal#getRefusalReason()}; the ledger pins those strings), which
 * the endpoint surfaces as code {@code failed}. Schema violations and unknown
 * compartments are {@link IllegalArgumentException}s (endpoint code {@code invalid}).
 * <p>
 * Both operations are non-read-only (Ask by default through the permission service's
 * category fallback, the same as every other graph mutation) and require the EDT: the
 * applied delta fires the graph-change events the open canvases consume.
 */
public class HistoryOperations {

    private static final ObjectMapper mapper = new ObjectMapper();

    /**
     * The named contexts of the {@code compartment-id} parameter and their journal
     * sentinels, in the order the error messages document them.
     */
    private static final String[] NAMED_CONTEXTS = {"compartments", "project-overview", "project-settings"};

    /**
     * The shared input schema of {@code undo} and {@code redo}: one optional string
     * selector, a closed object.
     */
    private static final AutomationSchemaSpec SPEC = AutomationSchemaSpec.object()
            .string("compartment-id", "Compartment UUID, or a named context: compartments, project-overview, "
                    + "project-settings. Omit to use the agent's stage context when one is set.")
            .build();

    private static UUID resolveContext(JIPipeProject project, String selector, AutomationContext ctx) {
        if (selector != null) {
            selector = selector.trim();
            if (!selector.isEmpty()) {
                UUID named = namedContextOf(selector);
                if (named != null) {
                    return named;
                }
                // A compartment reference (UUID, alias, or display name) with the shared
                // requireCompartment contract: IAE naming the known compartments (invalid)
                return requireCompartment(project, selector).getProjectCompartmentUUID();
            }
        }
        UUID stageContext = stageContextOf(ctx);
        if (stageContext != null) {
            return stageContext;
        }
        throw new IllegalArgumentException("compartment-id is required: pass a compartment UUID, alias, or "
                + "display name, or a named context: " + String.join(", ", NAMED_CONTEXTS));
    }

    /**
     * Maps a named context to its journal sentinel, or null when the name is not a
     * recognized named context.
     */
    private static UUID namedContextOf(String name) {
        return switch (name) {
            case "compartments" -> JIPipeProjectHistoryJournal.COMPARTMENTS_CONTEXT;
            case "project-overview" -> JIPipeProjectHistoryJournal.PROJECT_OVERVIEW_CONTEXT;
            case "project-settings" -> JIPipeProjectHistoryJournal.PROJECT_SETTINGS_CONTEXT;
            default -> null;
        };
    }

    private static JIPipeProjectCompartment requireCompartment(JIPipeProject project, String ref) {
        JIPipeProjectCompartment compartment = JIPipeAutomationAPI.findCompartment(project, ref);
        if (compartment == null) {
            // The message mirrors JIPipeAutomationAPI.requireCompartment (private there):
            // the same contract, so an unknown compartment is invalid exactly like it is
            // on add_node and friends
            StringBuilder knownCompartments = new StringBuilder();
            for (JIPipeProjectCompartment known : project.getCompartments().values()) {
                if (knownCompartments.length() > 0) {
                    knownCompartments.append(", ");
                }
                knownCompartments.append(known.getName());
            }
            throw new IllegalArgumentException("Compartment not found: '" + ref
                    + "'. Known compartments: " + knownCompartments);
        }
        return compartment;
    }

    /**
     * The agent's stage context (the graph-override branch). {@link AutomationContext}
     * exposes the override only through {@link AutomationContext#getGraph()} (which
     * returns the project graph when no override is set), so an override is detected as
     * "the returned graph is not the project graph".
     * <p>
     * Even when an override IS set, it names no compartment of the PROJECT journal this
     * operation acts on: a stage working graph is a dedicated graph with its own history
     * journal, not one of the project's compartment graphs (all project compartments share
     * {@code project.getGraph()}), and the project journal's stacks are keyed by compartment
     * UUID and the named-context sentinels. There is therefore no derivable stage context for
     * the project journal (and no production MCP path sets an override today), so this
     * returns null and the omitted-selector case fails naming the accepted selectors.
     *
     * @return the stage compartment UUID, or null when no derivable stage context exists
     */
    private static UUID stageContextOf(AutomationContext ctx) {
        JIPipeProject project = ctx.getProject();
        JIPipeGraph graph = ctx.getGraph();
        if (project == null || graph == null || graph == project.getGraph()) {
            // No override (or no project): the stage branch does not apply
            return null;
        }
        // An override is present, but a stage working graph is not a project compartment,
        // so nothing is derivable for the project journal (documented above)
        return null;
    }

    public static class Undo implements AutomationOperation {

        @Override
        public String getId() {
            return "undo";
        }

        @Override
        public String getDescription() {
            return "Undo the newest change of an editing context's history (the agent can undo its "
                    + "own mistakes). The context is selected by compartment-id: a compartment UUID, "
                    + "alias, or display name, or a named context (compartments, project-overview, "
                    + "project-settings). Omit to use the agent's stage context when one is set. "
                    + "A refusal (empty stack, a change that no longer matches the current state) "
                    + "fails the call with the reason.";
        }

        @Override
        public AutomationSchemaSpec getSchemaSpec() {
            return SPEC;
        }

        @Override
        public AutomationOperationCategory getCategory() {
            return AutomationOperationCategory.Modify;
        }

        @Override
        public boolean isReadOnly() {
            return false;
        }

        @Override
        public boolean requiresEdt() {
            return true;
        }

        @Override
        public JsonNode execute(AutomationContext ctx, JsonNode params) {
            JIPipeProject project = ctx.getProject();
            if (project == null) {
                throw new IllegalStateException("No project available");
            }
            String selector = params != null && params.hasNonNull("compartment-id")
                    ? params.get("compartment-id").asText() : null;
            UUID context = resolveContext(project, selector, ctx);
            JIPipeProjectHistoryJournal journal = project.getHistoryJournal();
            boolean undone = journal.undo(context);
            if (!undone) {
                // The journal's pinned refusal reason, verbatim (never invented here):
                // the failed execution carries it (endpoint code 'failed')
                throw new IllegalStateException(journal.getRefusalReason());
            }
            ObjectNode result = mapper.createObjectNode();
            result.put("undone", true);
            return result;
        }
    }

    public static class Redo implements AutomationOperation {

        @Override
        public String getId() {
            return "redo";
        }

        @Override
        public String getDescription() {
            return "Redo the last undone change of an editing context's history. The context is "
                    + "selected by compartment-id: a compartment UUID, alias, or display name, or a "
                    + "named context (compartments, project-overview, project-settings). Omit to use "
                    + "the agent's stage context when one is set. A refusal (empty stack, a change "
                    + "that no longer matches the current state) fails the call with the reason.";
        }

        @Override
        public AutomationSchemaSpec getSchemaSpec() {
            return SPEC;
        }

        @Override
        public AutomationOperationCategory getCategory() {
            return AutomationOperationCategory.Modify;
        }

        @Override
        public boolean isReadOnly() {
            return false;
        }

        @Override
        public boolean requiresEdt() {
            return true;
        }

        @Override
        public JsonNode execute(AutomationContext ctx, JsonNode params) {
            JIPipeProject project = ctx.getProject();
            if (project == null) {
                throw new IllegalStateException("No project available");
            }
            String selector = params != null && params.hasNonNull("compartment-id")
                    ? params.get("compartment-id").asText() : null;
            UUID context = resolveContext(project, selector, ctx);
            JIPipeProjectHistoryJournal journal = project.getHistoryJournal();
            boolean redone = journal.redo(context);
            if (!redone) {
                // The journal's pinned refusal reason, verbatim (never invented here):
                // the failed execution carries it (endpoint code 'failed')
                throw new IllegalStateException(journal.getRefusalReason());
            }
            ObjectNode result = mapper.createObjectNode();
            result.put("redone", true);
            return result;
        }
    }
}
