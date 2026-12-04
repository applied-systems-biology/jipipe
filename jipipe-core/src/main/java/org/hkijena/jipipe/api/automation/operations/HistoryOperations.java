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
import org.hkijena.jipipe.api.history.JIPipeHistoryJournalSnapshot;
import org.hkijena.jipipe.api.history.JIPipeProjectHistoryJournal;
import org.hkijena.jipipe.api.history.diff.JIPipeGraphDiffer;
import org.hkijena.jipipe.api.history.diff.JIPipeProjectDelta;
import org.hkijena.jipipe.api.history.diff.JIPipeProjectState;
import org.hkijena.jipipe.api.history.persistent.JIPipePersistentHistory;
import org.hkijena.jipipe.api.history.persistent.JIPipePersistentHistoryEntry;
import org.hkijena.jipipe.api.history.persistent.JIPipePersistentSnapshots;
import org.hkijena.jipipe.api.history.persistent.JIPipeSnapshotContent;
import org.hkijena.jipipe.api.history.persistent.JIPipeSnapshotRestorer;
import org.hkijena.jipipe.api.nodes.JIPipeGraph;
import org.hkijena.jipipe.api.project.JIPipeProject;
import org.hkijena.jipipe.utils.PathUtils;

import java.io.IOException;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

/**
 * The project-history operations of the automation layer: {@code undo} and {@code redo}
 * (the write side), {@code snapshot} (an agent bookmark in the persistent document
 * history), and {@code list_history} and {@code diff_history} (the read side, so an agent
 * can compare its own history and the document snapshots, and detect its own mistakes
 * before deciding to undo).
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
     * ABSENT selector means the merged view of the session journal AND the document
     * snapshots (there is no acting context to fail against, so the omitted case is the
     * unfiltered merged list, not an error), while an explicit selector lists the session
     * entries only (document snapshots are not context-scoped, so they are excluded).
     */
    private static final AutomationSchemaSpec LIST_SPEC = AutomationSchemaSpec.object()
            .string("compartment-id", "Compartment UUID, or a named context: compartments, project-overview, "
                    + "project-settings. Omit to list all entries (the session journal and the document "
                    + "snapshots merged in timestamp order). Give a selector to list the session entries "
                    + "of that context only (document snapshots are not context-scoped and are excluded).")
            .build();

    /**
     * The input schema of {@code diff_history}: one required entry id and an optional
     * against-entry id, a closed object. The entry ids are those list_history reports,
     * for both the session journal entries and the document snapshots.
     */
    private static final AutomationSchemaSpec DIFF_SPEC = AutomationSchemaSpec.object()
            .string("entry-id", "The id of the entry to diff (the id list_history reports for each "
                    + "entry, for a session journal entry or a document snapshot). Without an "
                    + "against-entry-id, the delta is the entry's state versus the current live state.")
            .required()
            .string("against-entry-id", "Optional: the id of a second entry (a session journal entry "
                    + "or a document snapshot). When given, the delta is the pair of the two entries' "
                    + "states (entry-id first).")
            .build();

    /**
     * The input schema of {@code snapshot}: two optional strings, a closed object.
     */
    private static final AutomationSchemaSpec SNAPSHOT_SPEC = AutomationSchemaSpec.object()
            .string("label", "Optional snapshot label. Default: Agent snapshot.")
            .string("description", "Optional snapshot description.")
            .build();

    /**
     * The shared context resolution of undo/redo: named context to its sentinel,
     * otherwise a compartment reference (UUID, alias, or display name) with the
     * requireCompartment contract, then the agent's stage context, failing by naming the
     * accepted selectors. Blank means absent (the same convention as the other
     * operations that take a compartment-id parameter): a blank selector is treated as
     * if the parameter were omitted.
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
                // canonical requireCompartment contract: IAE naming the known compartments
                // (invalid)
                return JIPipeAutomationAPI.requireCompartment(project, selector)
                        .getProjectCompartmentUUID();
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
                return JIPipeAutomationAPI.requireCompartment(project, selector)
                        .getProjectCompartmentUUID();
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
        // The caller (resolveContext) only reaches this with a non-null project; the clause
        // keeps this helper safe for any future direct call.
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
     * The read-only {@code snapshot} operation: an agent bookmark in the persistent
     * document history (wave D, #1419). It materializes a FULL-STATE snapshot of the
     * project and appends it to the project's document history store, exactly like the
     * manual snapshot button (the agent is a second producer of the same store; the save
     * funnel appends "Saved" entries the same way). Design decision 11 makes it READ-ONLY:
     * it records a bookmark and mutates no project content, so it is Allow by default
     * (ask-gating it would defeat the guidance to snapshot before larger change blocks).
     * It is EDT-bound because it serializes the live project's graph (the same reason the
     * mutating ops are).
     * <p>
     * The result is {@code {"snapshot-id": "<id>", "queued": <bool>}}. The id is the new
     * store entry (visible in {@code list_history} with {@code source: "document"} and
     * diffable via {@code diff_history} immediately: the snapshot is materialized in memory).
     * {@code queued} is true when the project has no saved {@code .jipx} container yet:
     * the document history persists INSIDE the container, so a snapshot taken on an
     * unsaved project is written with the first save (the writer appends it before the
     * save's own "Saved" entry). A project with a saved .jipx container appends the
     * entry to its existing timeline (queued=false). The detection is
     * {@code getProjectFile() != null && PathUtils.isJipxPath(projectFile)}:
     * {@code getProjectFile()} is null for a freshly created, never-saved project (the
     * field is only set by {@code setProjectFile}, which the JIPX reader and the
     * saveProject updateSavePath path call), and a non-null non-jipx file is a .jip
     * project whose saves never persist the document history.
     */
    public static class Snapshot implements AutomationOperation {

        /**
         * The default label of an agent snapshot (Design decision 9: the agent
         * operation's label default, distinct from the manual button's "Manual
         * snapshot").
         */
        static final String DEFAULT_LABEL = "Agent snapshot";

        @Override
        public String getId() {
            return "snapshot";
        }

        @Override
        public String getDescription() {
            return "Take a snapshot of the whole project document into the persistent document "
                    + "history (a bookmark you can list and diff later; it is written into the "
                    + ".jipx container with the next save when the project is not saved yet - "
                    + "a saved .jip project never persists history). Call it "
                    + "before a block of larger changes, so the pre-change state is restorable "
                    + "and diffable. Takes an optional label (default 'Agent snapshot') and an "
                    + "optional description. Returns the snapshot id (list_history reports it "
                    + "with source 'document'; diff_history accepts it) and whether it is queued "
                    + "for the first save.";
        }

        @Override
        public AutomationSchemaSpec getSchemaSpec() {
            return SNAPSHOT_SPEC;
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
        public boolean requiresEdt() {
            return true;
        }

        @Override
        public JsonNode execute(AutomationContext ctx, JsonNode params) throws IOException {
            JIPipeProject project = ctx.getProject();
            if (project == null) {
                throw new IllegalStateException("No project available");
            }
            String label = params != null && params.hasNonNull("label") && !params.get("label").asText().isBlank()
                    ? params.get("label").asText() : DEFAULT_LABEL;
            String description = params != null && params.hasNonNull("description")
                    ? params.get("description").asText() : null;

            boolean hasSavedContainer = project.getProjectFile() != null
                    && PathUtils.isJipxPath(project.getProjectFile());
            JIPipeSnapshotContent content = JIPipePersistentSnapshots.materialize(project);
            JIPipePersistentHistory store = project.getPersistentHistory();
            JIPipePersistentHistoryEntry entry = store.append(label, description, content);

            ObjectNode result = mapper.createObjectNode();
            result.put("snapshot-id", entry.getId());
            result.put("queued", !hasSavedContainer);
            return result;
        }
    }

    /**
     * The read-only {@code list_history} operation: the journal entries in creation
     * order, optionally filtered to the entries of one editing context. A pure read:
     * it never closes a pending entry, never flushes, and never mutates the stacks or
     * the graph (a pending entry is listed with {@code "pending": true}).
     * <p>
     * Wave D (#1419) makes the persistent document history visible: every entry carries
     * a {@code "source": "session" | "document"} field. An ABSENT selector is the MERGED
     * view of the session journal AND the document snapshots, ordered by timestamp
     * (the document snapshots are not context-scoped, so they join the merge unfiltered);
     * an EXPLICIT selector lists the session entries of that context only (document
     * snapshots are excluded). Document entries render {@code {id, timestamp, name,
     * description, source}}: the label as the name, and no context/pending/undone fields
     * (those are session concepts; Design decision 12).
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

            // The session journal rows, in creation order (each carries its source
            // and, for a session entry, the session-only fields).
            List<Row> sessionRows = new ArrayList<>();
            for (JIPipeHistoryJournalSnapshot snapshot : project.getHistoryJournal().getSnapshots()) {
                if (context != null && !entryMemberOf(snapshot, context)) {
                    continue;
                }
                ObjectNode entry = mapper.createObjectNode();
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
                entry.put("source", "session");
                sessionRows.add(new Row(snapshot.getCreationTime(), entry));
            }

            // The document snapshot rows: the explicit selector lists the session
            // entries only (document snapshots are not context-scoped, so they are
            // excluded there), while the merged view (absent selector) includes them.
            ArrayNode result = mapper.createArrayNode();
            if (context != null) {
                for (Row row : sessionRows) {
                    result.add(row.node);
                }
                return result;
            }

            List<Row> merged = new ArrayList<>(sessionRows);
            for (JIPipePersistentHistoryEntry document : project.getPersistentHistory().getEntries()) {
                ObjectNode entry = mapper.createObjectNode();
                entry.put("id", document.getId());
                entry.put("timestamp", document.getTimestamp().toString());
                entry.put("name", document.getLabel());
                entry.put("description", document.getDescription());
                entry.put("source", "document");
                merged.add(new Row(document.getTimestamp(), entry));
            }
            // Merged in timestamp order (stable: within-source creation order on ties)
            merged.sort(Comparator.comparing(Row::timestamp));
            for (Row row : merged) {
                result.add(row.node);
            }
            return result;
        }

        /**
         * One merged-view row: the timestamp it sorts by and its rendered node.
         */
        private record Row(LocalDateTime timestamp, ObjectNode node) {
        }
    }

    /**
     * The read-only {@code diff_history} operation: the delta between one history
     * entry's state and either the current live state (one id) or another entry's
     * state (two ids), rendered through the pinned {@code jipipe-graph-delta}
     * envelope. A pure read (no pending close, no flush, no stack movement, no graph
     * change).
     * <p>
     * Wave D (#1419, Design decision 13) makes the persistent document snapshots
     * diffable: the entry ids resolve SESSION entries first, then document snapshots.
     * An id found in neither namespace is a FAILED execution carrying the journal's
     * pinned string verbatim ("the entry is not part of the journal": the id is
     * well-formed but not found - a failure, not an invalid parameter).
     * <p>
     * With ONE id the delta is the entry's state versus the current LIVE state: a
     * session entry through the journal's {@code diffToCurrent} (its pinned strings
     * stay for session misses), a document snapshot through the restorer's
     * {@code diffAgainstLive} (the snapshot's state before, the live state after -
     * the direction a restore-to-snapshot would apply, so an unchanged project diffs
     * empty). With TWO ids the delta is the PAIR of the two entries' states
     * ({@code entry-id} first), both states materialized uniformly: a session entry's
     * state is the journal's live capture folded by the inverse of its
     * {@code diffToCurrent} delta ({@code fold(live, diffToCurrent(entry), false)}:
     * the inverse of a snapshot-to-live delta reconstructs the snapshot's state, the
     * same fold {@code diffToCurrent} and {@code previewRestore} use), and a document
     * snapshot's state is assembled from its objects ({@code restorer.assembleState}).
     * The pair diff is {@code diff(stateA, stateB)}, covering session-session,
     * document-document, and mixed pairs.
     */
    public static class DiffHistory implements AutomationOperation {

        @Override
        public String getId() {
            return "diff_history";
        }

        @Override
        public String getDescription() {
            return "Diff the state of one history entry against the current project state (or, with an "
                    + "against-entry-id, against another entry's state), so the agent can see exactly what "
                    + "changed before deciding to undo. entry-id is the id list_history reports, for a "
                    + "session journal entry or a document snapshot; against-entry-id is optional and takes "
                    + "the same kind of id. The result is the pinned delta envelope (format "
                    + "jipipe-graph-delta, version 1, graph and compartment-graph sections).";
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
            String againstEntryId = params.hasNonNull("against-entry-id")
                    ? params.get("against-entry-id").asText() : null;

            if (againstEntryId == null) {
                // One id: the entry's state versus the current live state.
                JIPipeProjectHistoryJournal journal = project.getHistoryJournal();
                JIPipeHistoryJournalSnapshot session = findSessionEntry(journal, entryId);
                if (session != null) {
                    // diffToCurrent throws IllegalStateException with the journal's pinned
                    // strings for a foreign entry (endpoint 'failed'); a known session id
                    // is part of the journal, so the miss path is only a foreign object.
                    return journal.diffToCurrent(session).toJson();
                }
                // A document snapshot: the restorer's diffAgainstLive (the snapshot's
                // state before, the live state after). A document miss throws with the
                // journal's pinned string below (refusal #3).
                return documentVsLive(project, entryId);
            }

            // Two ids: the pair of the two entries' states (entry-id first), both
            // states materialized uniformly.
            JIPipeProjectState stateA = stateOf(project, entryId);
            JIPipeProjectState stateB = stateOf(project, againstEntryId);
            return JIPipeGraphDiffer.diff(stateA, stateB).toJson();
        }

        /**
         * The document-vs-live delta for an entry id that is not a session entry:
         * resolves it as a document snapshot and diffs it against the live state
         * (the restorer's fail-closed contract), refusing a miss with the journal's
         * pinned string.
         */
        private static JsonNode documentVsLive(JIPipeProject project, String entryId) {
            JIPipePersistentHistoryEntry document = resolveDocumentEntry(project, entryId);
            return new JIPipeSnapshotRestorer(project.getPersistentHistory())
                    .diffAgainstLive(project, document).toJson();
        }

        /**
         * The uniform state of an entry id (the pair-diff materialization): a session
         * entry's state is the live capture folded by the inverse of its
         * diffToCurrent delta, a document snapshot's state is assembled from its
         * objects. A session hit uses the journal's own diffToCurrent (its pinned
         * strings stay for a foreign session object); a miss in both namespaces
         * refuses with the journal's pinned string.
         */
        private static JIPipeProjectState stateOf(JIPipeProject project, String entryId) {
            JIPipeProjectHistoryJournal journal = project.getHistoryJournal();
            JIPipeHistoryJournalSnapshot session = findSessionEntry(journal, entryId);
            if (session != null) {
                // fold(live, diffToCurrent(entry), false): diffToCurrent is the
                // delta entry-state -> live, so folding its inverse over the live
                // capture reconstructs the entry's state (the journal's own usage).
                JIPipeProjectState live = JIPipeProjectState.capture(project);
                JIPipeProjectDelta toLive = journal.diffToCurrent(session);
                return JIPipeGraphDiffer.fold(live, toLive, false);
            }
            JIPipePersistentHistoryEntry document = resolveDocumentEntry(project, entryId);
            return new JIPipeSnapshotRestorer(project.getPersistentHistory()).assembleState(document);
        }

        /**
         * Finds the session journal entry with the given id, or null when the journal
         * does not know it (the caller then tries the document snapshots).
         */
        private static JIPipeHistoryJournalSnapshot findSessionEntry(JIPipeProjectHistoryJournal journal, String entryId) {
            for (JIPipeHistoryJournalSnapshot snapshot : journal.getSnapshots()) {
                if (entryId.equals(entryIdOf(snapshot))) {
                    return snapshot;
                }
            }
            return null;
        }

        /**
         * Resolves an entry id as a document snapshot: the store's entry with the
         * given id, or a FAILED execution with the journal's pinned string when no
         * namespace knows the id (the id is well-formed but not found: a failure,
         * never an invalid parameter).
         */
        private static JIPipePersistentHistoryEntry resolveDocumentEntry(JIPipeProject project, String entryId) {
            JIPipePersistentHistoryEntry document = project.getPersistentHistory().getEntryById(entryId);
            if (document == null) {
                // The journal's pinned refusal string, verbatim (the same distinction
                // the single-id session path makes through diffToCurrent's null miss):
                // the id is well-formed but belongs to neither namespace.
                throw new IllegalStateException("the entry is not part of the journal");
            }
            return document;
        }
    }

    /**
     * The id of a journal snapshot. The project journal's entries
     * ({@link org.hkijena.jipipe.api.history.JIPipeHistoryEntry}) carry the
     * session-stable UUID; every other snapshot implementation (none today:
     * the dedicated graph journal is not reachable from an {@link
     * AutomationContext}) is refused instead of silently misidentified.
     */
    private static String entryIdOf(JIPipeHistoryJournalSnapshot snapshot) {
        if (snapshot instanceof org.hkijena.jipipe.api.history.JIPipeHistoryEntry entry) {
            return entry.getId();
        }
        throw new IllegalStateException("The snapshot of type '" + snapshot.getClass().getName()
                + "' does not carry an entry id");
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
