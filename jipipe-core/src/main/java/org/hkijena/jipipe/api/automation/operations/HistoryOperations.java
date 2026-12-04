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
import org.hkijena.jipipe.api.automation.AutomationContext;
import org.hkijena.jipipe.api.automation.AutomationOperation;
import org.hkijena.jipipe.api.automation.AutomationOperationCategory;
import org.hkijena.jipipe.api.automation.AutomationSchemaSpec;
import org.hkijena.jipipe.api.automation.JIPipeAutomationAPI;
import org.hkijena.jipipe.api.compartments.algorithms.JIPipeProjectCompartment;
import org.hkijena.jipipe.api.history.JIPipeHistoryJournalSnapshot;
import org.hkijena.jipipe.api.history.JIPipeProjectHistoryJournal;
import org.hkijena.jipipe.api.nodes.JIPipeGraph;
import org.hkijena.jipipe.api.project.JIPipeProject;

import java.util.List;
import java.util.UUID;

/**
 * The project-history operations of the automation layer: {@code undo} and {@code redo}
 * (the write side) and {@code list_history} and {@code diff_history} (the read side, so
 * an agent can compare its own history and detect its own mistakes before deciding to
 * undo).
 * <p>
 * The undo/redo operations act on the project's history journal the same way the editor's
 * Ctrl+Z / Ctrl+Shift+Z do: they take the newest entry of the editing context's stack,
 * validate and apply the inverse (undo) or forward (redo) delta, and move the entry
 * across all of its member stacks. The editing context is resolved from the
 * {@code compartment-id} parameter: a named context (the journal's sentinel constants), a
 * compartment reference resolved with the same contract as every other mutation (UUID,
 * alias, or display name, via {@link JIPipeAutomationAPI#findCompartment}), or, when the
 * parameter is omitted, the agent's stage context. The stage branch reads the context's
 * graph override (exposed only through {@link AutomationContext#getGraph()}), but a stage
 * working graph is a dedicated graph with its own history journal, not one of the
 * project's compartment graphs, so nothing is derivable for the PROJECT journal this
 * operation acts on (and no production MCP path sets an override today). The omitted case
 * therefore fails by naming the accepted selectors.
 * <p>
 * A refused undo/redo (an empty stack, a stale delta) is a FAILED execution: the
 * operation throws the journal's pinned refusal reason verbatim ({@link
 * JIPipeProjectHistoryJournal#getRefusalReason()}; the ledger pins those strings), which
 * the endpoint surfaces as code {@code failed}. Schema violations and unknown
 * compartments are {@link IllegalArgumentException}s (endpoint code {@code invalid}).
 * Both operations are non-read-only (Ask by default through the permission service's
 * category fallback, the same as every other graph mutation) and require the EDT: the
 * applied delta fires the graph-change events the open canvases consume.
 * <p>
 * The list/diff operations are pure reads: they never close a pending entry, never
 * flush, never move a stack, and never touch the graph, so they are read-only (Allow by
 * default through the permission service's category fallback) and do not require the EDT
 * (the journal reads are not EDT-confined today, the same as {@code query_graph}).
 * {@code list_history} uses the same selector grammar as undo/redo, but with one
 * difference: an ABSENT selector is the merged view of ALL journal entries (there is no
 * acting context to fail against), while a given selector (named context to its
 * sentinel, otherwise the requireCompartment contract) filters the entries whose member
 * contexts contain the resolved context. {@code diff_history} takes a required
 * {@code entry-id}: the id the list operation reports for each entry. An unknown id (one
 * the journal does not know) or a foreign id (an entry of a different journal) is a FAILED
 * execution carrying the journal's pinned strings verbatim ("the entry is not part of the
 * journal" / "the entry does not belong to this journal", the same distinction
 * {@code goToSnapshot} makes), because the id is well-formed but not found. The result is
 * the entry's state versus the current live state, rendered through the journal's pinned
 * {@code jipipe-graph-delta} envelope ({@code JIPipeProjectDelta#toJson()}).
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

    /**
     * The input schema of {@code list_history}: the same selector as undo/redo, but an
     * ABSENT selector means the merged view of ALL journal entries (there is no acting
     * context to fail against, so the omitted case is the unfiltered list, not an error).
     */
    private static final AutomationSchemaSpec LIST_SPEC = AutomationSchemaSpec.object()
            .string("compartment-id", "Compartment UUID, or a named context: compartments, project-overview, "
                    + "project-settings. Omit to list all journal entries (the merged view).")
            .build();

    /**
     * The input schema of {@code diff_history}: one required entry id, a closed object.
     */
    private static final AutomationSchemaSpec DIFF_SPEC = AutomationSchemaSpec.object()
            .string("entry-id", "The id of the entry to diff against the current state (the "
                    + "id list_history reports for each entry).")
            .required()
            .build();

    /**
     * The shared context resolution of undo/redo: named context to its sentinel,
     * otherwise a compartment reference (UUID, alias, or display name) with the
     * requireCompartment contract, then the agent's stage context, failing by naming the
     * accepted selectors.
     */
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
     * The read-side selector resolution of {@code list_history}: like {@link
     * #resolveContext} for a given selector (named context to its sentinel, otherwise the
     * requireCompartment contract), but an absent selector means the merged view of ALL
     * journal entries (null), not an error.
     */
    private static UUID resolveListContext(JIPipeProject project, String selector) {
        if (selector != null) {
            selector = selector.trim();
            if (!selector.isEmpty()) {
                UUID named = namedContextOf(selector);
                if (named != null) {
                    return named;
                }
                return requireCompartment(project, selector).getProjectCompartmentUUID();
            }
        }
        return null;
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

    /**
     * The read-only {@code list_history} operation: the journal entries in creation
     * order, optionally filtered to the entries of one editing context. A pure read:
     * it never closes a pending entry, never flushes, and never mutates the stacks or
     * the graph (a pending entry is listed with {@code "pending": true}).
     */
    public static class ListHistory implements AutomationOperation {

        @Override
        public String getId() {
            return "list_history";
        }

        @Override
        public String getDescription() {
            return "List the project's history journal entries in creation order (id, ISO-8601 timestamp, "
                    + "name, description, primary context, pending/undone flags), so the agent can see its "
                    + "own actions and compare them before deciding to undo. Filter by compartment-id: a "
                    + "compartment UUID, alias, or display name, or a named context (compartments, "
                    + "project-overview, project-settings); omit to list all entries (the merged view).";
        }

        @Override
        public AutomationSchemaSpec getSchemaSpec() {
            return LIST_SPEC;
        }

        @Override
        public AutomationOperationCategory getCategory() {
            return AutomationOperationCategory.Query;
        }

        @Override
        public boolean isReadOnly() {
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
            UUID context = resolveListContext(project, selector);
            JIPipeProjectHistoryJournal journal = project.getHistoryJournal();
            List<JIPipeHistoryJournalSnapshot> snapshots = journal.getSnapshots();
            ArrayNode result = mapper.createArrayNode();
            for (JIPipeHistoryJournalSnapshot snapshot : snapshots) {
                if (context != null && !entryMemberOf(snapshot, context)) {
                    continue;
                }
                ObjectNode entry = result.addObject();
                entry.put("id", entryIdOf(snapshot));
                entry.put("timestamp", snapshot.getCreationTime().toString());
                entry.put("name", snapshot.getName());
                entry.put("description", snapshot.getDescription());
                UUID primary = snapshot.getCompartment();
                if (primary != null) {
                    entry.put("context", primary.toString());
                } else {
                    entry.putNull("context");
                }
                entry.put("pending", isPending(snapshot));
                entry.put("undone", isUndone(snapshot));
            }
            return result;
        }
    }

    /**
     * The read-only {@code diff_history} operation: the delta between one journal
     * entry's state and the current live state, rendered through the journal's pinned
     * {@code jipipe-graph-delta} envelope. A pure read (no pending close, no flush, no
     * stack movement, no graph change). An unknown or foreign entry-id fails with the
     * journal's pinned strings verbatim (a failed execution, never an invented message).
     */
    public static class DiffHistory implements AutomationOperation {

        @Override
        public String getId() {
            return "diff_history";
        }

        @Override
        public String getDescription() {
            return "Diff the state of one history entry against the current project state, so the agent "
                    + "can see exactly what changed before deciding to undo. The result is the journal's "
                    + "pinned delta envelope (format jipipe-graph-delta, version 1, graph and "
                    + "compartment-graph sections). Takes the entry-id that list_history reports.";
        }

        @Override
        public AutomationSchemaSpec getSchemaSpec() {
            return DIFF_SPEC;
        }

        @Override
        public AutomationOperationCategory getCategory() {
            return AutomationOperationCategory.Query;
        }

        @Override
        public boolean isReadOnly() {
            return true;
        }

        @Override
        public JsonNode execute(AutomationContext ctx, JsonNode params) {
            JIPipeProject project = ctx.getProject();
            if (project == null) {
                throw new IllegalStateException("No project available");
            }
            if (params == null || !params.hasNonNull("entry-id")) {
                throw new IllegalArgumentException("entry-id is required");
            }
            String entryId = params.get("entry-id").asText();
            JIPipeProjectHistoryJournal journal = project.getHistoryJournal();
            JIPipeHistoryJournalSnapshot entry = null;
            for (JIPipeHistoryJournalSnapshot snapshot : journal.getSnapshots()) {
                if (entryId.equals(entryIdOf(snapshot))) {
                    entry = snapshot;
                    break;
                }
            }
            // diffToCurrent throws IllegalStateException with the journal's pinned
            // strings for a null (unknown) entry or a foreign one (endpoint 'failed'),
            // the same distinction goToSnapshot makes (the id is well-formed but not
            // found: a failure, not an invalid parameter)
            return journal.diffToCurrent(entry).toJson();
        }
    }

    /**
     * The id of a journal snapshot: the entry's own id for project-journal entries, and a
     * name-based fallback for any other snapshot implementation (the project journal is
     * the production implementation, where the entry id is the canonical value).
     */
    private static String entryIdOf(JIPipeHistoryJournalSnapshot snapshot) {
        if (snapshot instanceof org.hkijena.jipipe.api.history.JIPipeHistoryEntry entry) {
            return entry.getId();
        }
        return snapshot.getName();
    }

    /**
     * Whether the snapshot is still pending, without requiring the project-journal entry
     * type (the {@code JIPipeHistoryJournalSnapshot} interface does not expose the
     * lifecycle flags).
     */
    private static boolean isPending(JIPipeHistoryJournalSnapshot snapshot) {
        return snapshot instanceof org.hkijena.jipipe.api.history.JIPipeHistoryEntry
                && ((org.hkijena.jipipe.api.history.JIPipeHistoryEntry) snapshot).isPending();
    }

    private static boolean isUndone(JIPipeHistoryJournalSnapshot snapshot) {
        return snapshot instanceof org.hkijena.jipipe.api.history.JIPipeHistoryEntry
                && ((org.hkijena.jipipe.api.history.JIPipeHistoryEntry) snapshot).isUndone();
    }

    /**
     * Whether the snapshot belongs to the given context: the entry's member contexts
     * contain it (the dock's scoping rule; the project journal's entries carry the
     * membership, so any other snapshot implementation simply does not match).
     */
    private static boolean entryMemberOf(JIPipeHistoryJournalSnapshot snapshot, UUID context) {
        return snapshot instanceof org.hkijena.jipipe.api.history.JIPipeHistoryEntry entry
                && entry.getMemberContexts().contains(context);
    }
}
