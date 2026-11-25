package org.hkijena.jipipe.api.automation.operations;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.hkijena.jipipe.api.automation.JIPipeAutomationAPI;
import org.hkijena.jipipe.api.automation.AutomationContext;
import org.hkijena.jipipe.api.automation.AutomationOperation;
import org.hkijena.jipipe.api.automation.AutomationOperationCategory;
import org.hkijena.jipipe.api.automation.AutomationSchemaSpec;
import org.hkijena.jipipe.api.automation.events.CompartmentChangedEvent;
import org.hkijena.jipipe.api.metadata.JIPipeAuthorMetadata;
import org.hkijena.jipipe.api.metadata.JIPipeOrganizationMetadata;
import org.hkijena.jipipe.utils.json.schema.JsonArraySchema;
import org.hkijena.jipipe.utils.json.schema.JsonBooleanSchema;
import org.hkijena.jipipe.utils.json.schema.JsonObjectSchema;
import org.hkijena.jipipe.utils.json.schema.JsonStringSchema;

import java.util.ArrayList;
import java.util.List;

/**
 * Built-in modification operations.
 */
public class ModificationOperations {

    public static class AddNode implements AutomationOperation {
        @Override
        public String getId() {
            return "add_node";
        }

        @Override
        public boolean requiresEdt() {
            return true;
        }

        @Override
        public String getDescription() {
            return "Add a node to a compartment through the tested placement protocol. Call without commit"
                    + " (the default) first: nothing is written, the response carries the verdict at the requested"
                    + " position (free, or collides with the occupants), a free-spot suggestion, and a capture image"
                    + " of the tested region. Then call with commit: true to write the node at the tested position"
                    + " (the write re-validates immediately before it runs). Positions are GRAPH coordinates in grid"
                    + " cells (1 cell = 25 px), not screen pixels; negative coordinates are rejected"
                    + " (expand_canvas makes room). connect-from / connect-to wire the new node in the same commit"
                    + " call";
        }

        private static final AutomationSchemaSpec SPEC = AutomationSchemaSpec.object()
                .string("compartment-id", "Compartment to add the node to (UUID or alias); omit to add the node without a compartment")
                .string("node-type-id", "The id of the node type to add, as returned by list_algorithms").required()
                .freeFormObject("position", "Where to place the node: either {\"x\": int, \"y\": int} (GRAPH canvas"
                        + " grid cells, 1 cell = 25 px, not screen pixels) or {\"near\": nodeId, \"side\":"
                        + " \"left\"|\"right\"|\"above\"|\"below\"} to resolve the spot through the suggester."
                        + " Required unless the deprecated flat x/y are given")
                .bool("commit", "false (default) tests the placement and writes NOTHING: the response carries the"
                        + " verdict, the suggestion, and the capture. true writes the node, but only at a position"
                        + " tested before in this project (re-validated immediately before the write)").defaultsTo(false)
                .bool("capture", "Attach the placement capture (a model-space render of the tested region with the"
                        + " proposed footprint outlined) to the tester response").defaultsTo(true)
                .arrayOfStrings("connect-from", "Optional node ids whose first output slot is wired into the new"
                        + " node's first input slot after the commit write (ignored by the tester)")
                .arrayOfStrings("connect-to", "Optional node ids the new node's first output slot is wired into"
                        + " (their first input slot) after the commit write (ignored by the tester)")
                .integer("x", "DEPRECATED legacy alias: flat graph canvas column in grid cells (default 0). If x or"
                        + " y is present, the legacy unvalidated placement runs and the response is marked"
                        + " deprecated; use position instead")
                .integer("y", "DEPRECATED legacy alias: flat graph canvas row in grid cells (default 0). See x")
                .build();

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
        public JsonNode execute(AutomationContext ctx, JsonNode params) {
            String compartment = params.has("compartment-id") ? params.get("compartment-id").asText() : null;
            String nodeType = params.get("node-type-id").asText();
            // The legacy flat integer x/y keep the old unvalidated path for one
            // release cycle (the I-e deprecation rule): old behavior verbatim,
            // marked deprecated in the response
            if (params.has("x") || params.has("y")) {
                int x = params.has("x") ? params.get("x").asInt() : 0;
                int y = params.has("y") ? params.get("y").asInt() : 0;
                String alias = JIPipeAutomationAPI.addNode(ctx, compartment, nodeType, x, y);
                // Result payload key: the kebab-case convention applies to input parameters only.
                // The placement coordinates are echoed so an out-of-view placement
                // (e.g. screen pixels mistaken for graph cells) is visible in the
                // result instead of only on the canvas.
                ObjectNode result = new ObjectMapper().createObjectNode();
                result.put("nodeId", alias);
                result.put("x", x);
                result.put("y", y);
                result.put("deprecated", true);
                return result;
            }
            // The tested placement protocol: position (required here), commit
            // default false, capture default true
            JsonNode position = params.get("position");
            boolean commit = params.path("commit").asBoolean(false);
            boolean capture = params.path("capture").asBoolean(true);
            List<String> connectFrom = stringListValue(params, "connect-from");
            List<String> connectTo = stringListValue(params, "connect-to");
            return JIPipeAutomationAPI.placeNode(ctx, compartment, nodeType, position, commit, capture,
                    connectFrom, connectTo);
        }

        /**
         * Reads an optional string array parameter into a list (null when
         * absent; refuses non-array values and non-string entries).
         */
        private static List<String> stringListValue(JsonNode params, String key) {
            JsonNode array = params.get(key);
            if (array == null || array.isNull()) {
                return null;
            }
            if (!array.isArray()) {
                throw new IllegalArgumentException(key + " must be an array of node ids");
            }
            List<String> values = new ArrayList<>();
            for (JsonNode entry : array) {
                if (!entry.isTextual()) {
                    throw new IllegalArgumentException(key + " must contain node id texts");
                }
                values.add(entry.asText());
            }
            return values;
        }
    }

    public static class RemoveNode implements AutomationOperation {
        @Override
        public String getId() {
            return "remove_node";
        }

        @Override
        public boolean requiresEdt() {
            return true;
        }

        @Override
        public String getDescription() {
            return "Remove a node from the graph";
        }

        private static final AutomationSchemaSpec SPEC = AutomationSchemaSpec.object()
                .string("node-id", "The node id as used by query_graph (alias id or UUID)").required()
                .build();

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
        public JsonNode execute(AutomationContext ctx, JsonNode params) {
            JIPipeAutomationAPI.removeNode(ctx, params.get("node-id").asText());
            return new ObjectMapper().createObjectNode().put("success", true);
        }
    }

    public static class MoveNode implements AutomationOperation {
        @Override
        public String getId() {
            return "move_node";
        }

        @Override
        public boolean requiresEdt() {
            return true;
        }

        @Override
        public String getDescription() {
            return "Move a single node through the tested placement protocol. Call without commit (the default)"
                    + " first: nothing is written, the response carries the verdict at the requested position"
                    + " (free, or collides with the occupants), the node's current position, a free-spot"
                    + " suggestion, and a capture image of the tested region (the proposed footprint outlined,"
                    + " the node's current position marked). Then call with commit: true to move the node to the"
                    + " tested position (the write re-validates immediately before it runs). Positions are GRAPH"
                    + " coordinates in grid cells (1 cell = 25 px), not screen pixels; negative coordinates are"
                    + " rejected (expand_canvas makes room). Works on any node, including canvas notes: notes"
                    + " are validated only against other notes. This is the way to place ONE node (e.g. bringing"
                    + " a far-out node into view): reserve arrange_nodes for laying out a whole compartment";
        }

        private static final AutomationSchemaSpec SPEC = AutomationSchemaSpec.object()
                .string("node", "The node id as used by query_graph (alias id or UUID)").required()
                .freeFormObject("position", "Where to move the node: either {\"x\": int, \"y\": int} (GRAPH canvas"
                        + " grid cells, 1 cell = 25 px, not screen pixels) or {\"near\": nodeId, \"side\":"
                        + " \"left\"|\"right\"|\"above\"|\"below\"} to resolve the spot through the suggester."
                        + " Required unless the deprecated flat x/y are given")
                .bool("commit", "false (default) tests the move and writes NOTHING: the response carries the"
                        + " verdict, the node's current position, the suggestion, and the capture. true moves"
                        + " the node, but only to a position tested before in this project (re-validated"
                        + " immediately before the write)").defaultsTo(false)
                .bool("capture", "Attach the placement capture (a model-space render of the tested region with"
                        + " the proposed footprint outlined and the node's current position marked) to the"
                        + " tester response").defaultsTo(true)
                .integer("x", "DEPRECATED legacy alias: flat graph canvas column in grid cells (default 0). If x or"
                        + " y is present, the legacy unvalidated move runs and the response is marked"
                        + " deprecated; use position instead")
                .integer("y", "DEPRECATED legacy alias: flat graph canvas row in grid cells (default 0). See x")
                .build();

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
        public JsonNode execute(AutomationContext ctx, JsonNode params) {
            String nodeId = params.get("node").asText();
            // The legacy flat integer x/y keep the old unvalidated path for one
            // release cycle (the I-e deprecation rule): old behavior verbatim,
            // marked deprecated in the response
            if (params.has("x") || params.has("y")) {
                int x = params.has("x") ? params.get("x").asInt() : 0;
                int y = params.has("y") ? params.get("y").asInt() : 0;
                ObjectNode result = JIPipeAutomationAPI.moveNode(ctx, nodeId, x, y);
                result.put("deprecated", true);
                return result;
            }
            // The tested placement protocol: position (required here), commit
            // default false, capture default true
            JsonNode position = params.get("position");
            boolean commit = params.path("commit").asBoolean(false);
            boolean capture = params.path("capture").asBoolean(true);
            return JIPipeAutomationAPI.relocateNode(ctx, nodeId, position, commit, capture);
        }
    }

    public static class CreateNote implements AutomationOperation {
        @Override
        public String getId() {
            return "create_note";
        }

        @Override
        public boolean requiresEdt() {
            return true;
        }

        @Override
        public String getDescription() {
            return "Create a canvas note through the tested placement protocol. Call without commit (the default)"
                    + " first: nothing is created, the response carries the verdict at the requested position"
                    + " (free, or collides with the notes blocking it; notes are validated only against OTHER"
                    + " notes, so a note may sit under an algorithm node), a free-spot suggestion, and a capture"
                    + " image of the tested region. Then call with commit: true to create the note at the tested"
                    + " position (the write re-validates immediately before it runs). The kind picks the note:"
                    + " a text box (title, content, declared width/height) or a comment (the title is the node"
                    + " name; its footprint comes from the node layout cache). Positions and sizes are grid cells"
                    + " (1 cell = 25 px); negative coordinates are rejected (expand_canvas makes room). Edit the"
                    + " note later with set_parameter (text-title, text-content, grid-width, grid-height; a note"
                    + " resize that would overlap another note is refused) and delete it with remove_node. The"
                    + " response reports width/height as grid cells; query_notes reports the same sizes in pixels";
        }

        private static final AutomationSchemaSpec SPEC = AutomationSchemaSpec.object()
                .string("compartment", "Compartment to create the note in (UUID, alias, or name); required, the note is never created without a compartment").required()
                .enumeration("kind", "The note kind: a text box has title, content, size, and position; a comment carries its title as the node name", "text-box", "comment").defaultsTo("text-box")
                .string("title", "The note title (default: Text box for a text box, Comment for a comment)")
                .string("content", "Text-box content; only valid for kind text-box")
                .freeFormObject("position", "Where to place the note: {\"x\": int, \"y\": int} (GRAPH canvas grid"
                        + " cells, 1 cell = 25 px, not screen pixels). Required unless the deprecated flat x/y are"
                        + " given. Notes have no connection neighbors, so the {\"near\" shape of add_node and"
                        + " move_node is not supported")
                .bool("commit", "false (default) tests the placement and creates NOTHING: the response carries the"
                        + " verdict, the suggestion, and the capture. true creates the note, but only at a position"
                        + " tested before in this project (re-validated immediately before the write)").defaultsTo(false)
                .bool("capture", "Attach the placement capture (a model-space render of the tested region with the"
                        + " proposed footprint outlined) to the tester response").defaultsTo(true)
                .integer("width", "Text-box width in grid cells; only valid for kind text-box")
                .integer("height", "Text-box height in grid cells; only valid for kind text-box")
                .integer("x", "DEPRECATED legacy alias: flat canvas column in grid cells (default 0). If x or y is"
                        + " present, the legacy one-call creation runs and the response is marked deprecated; use"
                        + " position instead")
                .integer("y", "DEPRECATED legacy alias: flat canvas row in grid cells (default 0). See x")
                .build();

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
        public JsonNode execute(AutomationContext ctx, JsonNode params) {
            // Omitted optional parameters are passed as null (not as defaults): the
            // static method must see WHICH text-box-only keys were provided so it can
            // refuse them on a comment, and it applies the defaults itself
            String kind = params.has("kind") ? params.get("kind").asText() : "text-box";
            String title = params.has("title") ? params.get("title").asText() : null;
            String content = params.has("content") ? params.get("content").asText() : null;
            Integer width = params.has("width") ? params.get("width").asInt() : null;
            Integer height = params.has("height") ? params.get("height").asInt() : null;
            // The legacy flat integer x/y keep the old one-call creation for one
            // release cycle (the I-e deprecation rule): old behavior verbatim,
            // marked deprecated in the response
            if (params.has("x") || params.has("y")) {
                int x = params.has("x") ? params.get("x").asInt() : 0;
                int y = params.has("y") ? params.get("y").asInt() : 0;
                ObjectNode result = JIPipeAutomationAPI.createNote(ctx, params.get("compartment").asText(),
                        kind, title, content, x, y, width, height);
                result.put("deprecated", true);
                return result;
            }
            // The tested placement protocol: position (required here), commit
            // default false, capture default true. The note fields travel in
            // noteParams, the position through the same placement position
            // handling as add_node and move_node
            ObjectNode noteParams = new ObjectMapper().createObjectNode();
            noteParams.put("kind", kind);
            if (title != null) noteParams.put("title", title);
            if (content != null) noteParams.put("content", content);
            if (width != null) noteParams.put("width", width);
            if (height != null) noteParams.put("height", height);
            noteParams.set("position", params.get("position"));
            boolean commit = params.path("commit").asBoolean(false);
            boolean capture = params.path("capture").asBoolean(true);
            return JIPipeAutomationAPI.placeNote(ctx, params.get("compartment").asText(), noteParams, commit, capture);
        }
    }

    public static class AddConnection implements AutomationOperation {
        @Override
        public String getId() {
            return "add_connection";
        }

        @Override
        public boolean requiresEdt() {
            return true;
        }

        @Override
        public String getDescription() {
            return "Connect two slots";
        }

        private static final AutomationSchemaSpec SPEC = AutomationSchemaSpec.object()
                .string("source", "The source node id as used by query_graph (alias id or UUID)").required()
                .string("source-slot", "Name of the source node's output slot").required()
                .string("target", "The target node id as used by query_graph (alias id or UUID)").required()
                .string("target-slot", "Name of the target node's input slot").required()
                .build();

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
        public JsonNode execute(AutomationContext ctx, JsonNode params) {
            JIPipeAutomationAPI.addConnection(ctx,
                    params.get("source").asText(), params.get("source-slot").asText(),
                    params.get("target").asText(), params.get("target-slot").asText());
            return new ObjectMapper().createObjectNode().put("success", true);
        }
    }

    public static class RemoveConnection implements AutomationOperation {
        @Override
        public String getId() {
            return "remove_connection";
        }

        @Override
        public boolean requiresEdt() {
            return true;
        }

        @Override
        public String getDescription() {
            return "Disconnect two slots";
        }

        private static final AutomationSchemaSpec SPEC = AutomationSchemaSpec.object()
                .string("source", "The source node id as used by query_graph (alias id or UUID)").required()
                .string("source-slot", "Name of the source node's output slot").required()
                .string("target", "The target node id as used by query_graph (alias id or UUID)").required()
                .string("target-slot", "Name of the target node's input slot").required()
                .build();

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
        public JsonNode execute(AutomationContext ctx, JsonNode params) {
            JIPipeAutomationAPI.removeConnection(ctx,
                    params.get("source").asText(), params.get("source-slot").asText(),
                    params.get("target").asText(), params.get("target-slot").asText());
            return new ObjectMapper().createObjectNode().put("success", true);
        }
    }

    public static class SetParameter implements AutomationOperation {
        @Override
        public String getId() {
            return "set_parameter";
        }

        @Override
        public boolean requiresEdt() {
            return true;
        }

        @Override
        public String getDescription() {
            return "Set a parameter on a node. The response carries the effective value after conversion - verify it matches your intent.";
        }

        private static final AutomationSchemaSpec SPEC = AutomationSchemaSpec.object()
                .string("node-id", "The node id as used by query_graph (alias id or UUID)").required()
                .string("key", "Parameter key as reported by query_node or get_node_docs").required()
                .string("value", "New value as text; it is converted to the parameter type (numbers, booleans, enum names, paths)").required()
                .build();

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
        public JsonNode execute(AutomationContext ctx, JsonNode params) {
            ObjectNode parameter = JIPipeAutomationAPI.setParameter(ctx,
                    params.get("node-id").asText(), params.get("key").asText(), params.get("value").asText());
            ObjectNode result = new ObjectMapper().createObjectNode().put("success", true);
            result.set("parameter", parameter);
            return result;
        }
    }

    public static class SetProjectMetadata implements AutomationOperation {

        /**
         * Schema of one affiliations entry inside an author entry: name is required
         * (non-blank), ror and website are optional.
         */
        private static final JsonObjectSchema AFFILIATION_ENTRY = JsonObjectSchema.object()
                .description("One affiliation: name is required (non-blank), ror and website are optional")
                .property("name", JsonStringSchema.string().description("Organization name (required, non-blank)"), true)
                .property("ror", JsonStringSchema.string().description("ROR ID or URL"))
                .property("website", JsonStringSchema.string().description("Organization website"))
                .build();

        /**
         * Schema of one authors/acknowledgements entry. Shared by both array
         * parameters so the two shapes cannot drift apart.
         * <p>
         * Fidelity note: the entry-level firstName/lastName requirement is NOT a schema
         * keyword (the pre-migration wire schema declares no entry-level required list);
         * it is enforced by {@link #parseAuthors} at execute time, which produces the
         * dedicated "is required" error naming the index. The affiliation entry's
         * {@code name} IS schema-required, exactly as before.
         */
        private static final JsonObjectSchema AUTHOR_ENTRY = JsonObjectSchema.object()
                .description("One author entry: firstName and lastName are required (non-blank), all other fields are optional")
                .property("firstName", JsonStringSchema.string().description("Author first name (required, non-blank)"))
                .property("lastName", JsonStringSchema.string().description("Author last name (required, non-blank)"))
                .property("orcid", JsonStringSchema.string().description("ORCID (URL or ID)"))
                .property("email", JsonStringSchema.string().description("E-Mail address"))
                .property("website", JsonStringSchema.string().description("Author website"))
                .property("firstAuthor", JsonBooleanSchema.bool().description("Marks the author as first author"))
                .property("correspondingAuthor", JsonBooleanSchema.bool().description("Marks the author as corresponding author"))
                .property("affiliations", JsonArraySchema.array(AFFILIATION_ENTRY).description("Author affiliations"))
                .build();

        private static final AutomationSchemaSpec SPEC = AutomationSchemaSpec.object()
                .string("name", "New project name; the current name is kept when omitted")
                .string("description", "New project description; the current description is kept when omitted")
                .string("license", "New license name like MIT or GPL v3; the current license is kept when omitted; a blank string is stored as-is (clears the field)")
                .string("summary", "New short summary; the current summary is kept when omitted; a blank string is stored as-is (clears the field)")
                .string("website", "New project website; the current website is kept when omitted; a blank string is stored as-is (clears the field)")
                .string("citation", "New citation of the work where the project is published; the current citation is kept when omitted; a blank string is stored as-is (clears the field)")
                .arrayOfObjects("authors", "Replaces the whole author list (no merge): a present array, even an empty one, replaces the current list, only an omitted key keeps it. Each entry needs a non-blank firstName and lastName; one invalid entry refuses the whole call and leaves the project untouched", AUTHOR_ENTRY)
                .arrayOfObjects("acknowledgements", "Replaces the whole acknowledgements list (no merge): a present array, even an empty one, replaces the current list, only an omitted key keeps it. Each entry needs a non-blank firstName and lastName; one invalid entry refuses the whole call and leaves the project untouched", AUTHOR_ENTRY)
                .build();

        @Override
        public String getId() {
            return "set_project_metadata";
        }

        @Override
        public boolean requiresEdt() {
            return true;
        }

        @Override
        public String getDescription() {
            return "Set project name, description, license, summary, website, citation, authors, or acknowledgements. The FAIR check needs license, summary, and at least one author - see check_fair.";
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
        public JsonNode execute(AutomationContext ctx, JsonNode params) {
            String name = params.has("name") ? params.get("name").asText() : null;
            String description = params.has("description") ? params.get("description").asText() : null;
            String license = params.has("license") ? params.get("license").asText() : null;
            String summary = params.has("summary") ? params.get("summary").asText() : null;
            String website = params.has("website") ? params.get("website").asText() : null;
            String citation = params.has("citation") ? params.get("citation").asText() : null;
            // Both arrays are parsed and fully validated before anything is applied,
            // so an invalid entry refuses the whole call
            JIPipeAuthorMetadata.List authors = params.has("authors")
                    ? parseAuthors(params.get("authors"), "authors") : null;
            JIPipeAuthorMetadata.List acknowledgements = params.has("acknowledgements")
                    ? parseAuthors(params.get("acknowledgements"), "acknowledgements") : null;
            JIPipeAutomationAPI.setProjectMetadata(ctx, name, description, license, summary, website, citation,
                    authors, acknowledgements);
            return new ObjectMapper().createObjectNode().put("success", true);
        }

        /**
         * Parses an authors or acknowledgements array parameter into a typed list.
         * The whole array is validated before anything is built: every entry must
         * carry a non-blank firstName and lastName, and the first invalid entry
         * refuses the whole call with an error naming the index and the missing
         * field, so the project keeps its current lists.
         */
        private static JIPipeAuthorMetadata.List parseAuthors(JsonNode array, String listName) {
            if (!array.isArray()) {
                throw new IllegalArgumentException(listName + " must be an array");
            }
            for (int i = 0; i < array.size(); i++) {
                JsonNode entry = array.get(i);
                for (String field : new String[]{"firstName", "lastName"}) {
                    JsonNode value = entry.get(field);
                    if (value == null || !value.isTextual() || value.asText().trim().isEmpty()) {
                        throw new IllegalArgumentException("Invalid " + listName + " entry at index " + i
                                + ": " + field + " is required");
                    }
                }
            }
            JIPipeAuthorMetadata.List list = new JIPipeAuthorMetadata.List();
            for (JsonNode entry : array) {
                JIPipeAuthorMetadata author = new JIPipeAuthorMetadata();
                author.setFirstName(entry.get("firstName").asText());
                author.setLastName(entry.get("lastName").asText());
                String orcid = optionalString(entry, "orcid");
                if (orcid != null) author.setOrcid(orcid);
                String email = optionalString(entry, "email");
                if (email != null) author.setEmail(email);
                String website = optionalString(entry, "website");
                if (website != null) author.setWebsite(website);
                if (entry.has("firstAuthor")) author.setFirstAuthor(entry.get("firstAuthor").asBoolean());
                if (entry.has("correspondingAuthor")) {
                    author.setCorrespondingAuthor(entry.get("correspondingAuthor").asBoolean());
                }
                author.setAffiliations(parseAffiliations(entry.get("affiliations"), listName));
                list.add(author);
            }
            return list;
        }

        private static JIPipeOrganizationMetadata.List parseAffiliations(JsonNode array, String listName) {
            JIPipeOrganizationMetadata.List list = new JIPipeOrganizationMetadata.List();
            if (array == null || !array.isArray()) {
                return list;
            }
            for (int i = 0; i < array.size(); i++) {
                JsonNode entry = array.get(i);
                String name = optionalString(entry, "name");
                if (name == null || name.trim().isEmpty()) {
                    throw new IllegalArgumentException("Invalid " + listName + " affiliation at index " + i
                            + ": name is required");
                }
                JIPipeOrganizationMetadata organization = new JIPipeOrganizationMetadata();
                organization.setName(name);
                organization.setRor(optionalString(entry, "ror"));
                organization.setWebsite(optionalString(entry, "website"));
                list.add(organization);
            }
            return list;
        }

        /**
         * Reads an optional string field of a JSON object; non-textual values are
         * treated as absent.
         */
        private static String optionalString(JsonNode entry, String field) {
            JsonNode value = entry.get(field);
            return value != null && value.isTextual() ? value.asText() : null;
        }
    }

    public static class AddCompartment implements AutomationOperation {
        @Override
        public String getId() {
            return "add_compartment";
        }

        @Override
        public boolean requiresEdt() {
            return true;
        }

        @Override
        public String getDescription() {
            return "Create a new compartment";
        }

        private static final AutomationSchemaSpec SPEC = AutomationSchemaSpec.object()
                .string("name", "Name of the new compartment").required()
                .build();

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
        public JsonNode execute(AutomationContext ctx, JsonNode params) {
            String id = JIPipeAutomationAPI.addCompartment(ctx, params.get("name").asText());
            // Result payload key: the kebab-case convention applies to input parameters only
            return new ObjectMapper().createObjectNode().put("compartmentId", id);
        }
    }

    public static class RenameCompartment implements AutomationOperation {
        @Override
        public String getId() {
            return "rename_compartment";
        }

        @Override
        public boolean requiresEdt() {
            return true;
        }

        @Override
        public String getDescription() {
            return "Rename a compartment";
        }

        private static final AutomationSchemaSpec SPEC = AutomationSchemaSpec.object()
                .string("compartment-id", "Compartment to rename (UUID or alias)").required()
                .string("name", "New compartment name").required()
                .build();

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
        public JsonNode execute(AutomationContext ctx, JsonNode params) {
            var project = ctx.getProject();
            if (project == null) throw new IllegalStateException("No project available");
            String compartment = params.get("compartment-id").asText();
            String name = params.get("name").asText();
            var comp = project.findCompartment(compartment);
            if (comp == null) throw new IllegalArgumentException("Compartment not found: " + compartment);
            JIPipeAutomationAPI.snapshotAgentHistory(ctx, "rename_compartment",
                    "Renamed compartment '" + compartment + "' to '" + name + "'");
            comp.setCustomName(name);
            ctx.getEventBus().publish(new CompartmentChangedEvent(
                    ctx.getProjectId(), comp.getProjectCompartmentUUID().toString(), name, "renamed"));
            return new ObjectMapper().createObjectNode().put("success", true);
        }
    }
}
