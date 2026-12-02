package org.hkijena.jipipe.api.automation.operations;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.hkijena.jipipe.api.automation.AutomationOperationCategory;
import org.hkijena.jipipe.api.automation.AutomationSchemaSpec;
import org.hkijena.jipipe.api.automation.JIPipeAutomationAPI;
import org.hkijena.jipipe.api.automation.AutomationContext;
import org.hkijena.jipipe.api.automation.AutomationOperation;

import java.util.ArrayList;
import java.util.List;

/**
 * Built-in query operations for the automation layer.
 * Each operation wraps a {@link JIPipeAutomationAPI} method.
 */
public class QueryOperations {

    private static final ObjectMapper mapper = new ObjectMapper();

    public static class QueryCompartments implements AutomationOperation {
        @Override
        public String getId() {
            return "query_compartments";
        }

        @Override
        public String getDescription() {
            return "List all compartments with node counts";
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
            return JIPipeAutomationAPI.queryCompartments(ctx);
        }
    }

    public static class QueryGraph implements AutomationOperation {
        @Override
        public String getId() {
            return "query_graph";
        }

        @Override
        public String getDescription() {
            return "Get nodes and connections for a compartment (or all if not specified). Each node object also "
                    + "reports gridWidth and gridHeight, the node's canvas footprint in grid cells (1 cell = 25 px): "
                    + "the measured layout-cache footprint for algorithm and comment nodes, the declared "
                    + "grid-width/grid-height parameters for text boxes (the same units query_notes uses). Both "
                    + "fields are omitted when a footprint cannot be determined";
        }

        private static final AutomationSchemaSpec SPEC = AutomationSchemaSpec.object()
                .string("compartment-id", "Limit the result to this compartment (UUID, alias, or name); omit to return nodes and connections of all compartments")
                .arrayOfEnumStrings("fields", "Whitelist of fields to include in each node object (they are emitted in the canonical order regardless of the request order); omit to include all fields", JIPipeAutomationAPI.QUERY_GRAPH_NODE_FIELDS)
                .bool("omit-positions", "Drop the x and y fields from node objects, even when listed in fields (the footprint fields gridWidth and gridHeight are kept)")
                .bool("connections-only", "Return only the connections: the nodes array is empty")
                .build();

        @Override
        public AutomationSchemaSpec getSchemaSpec() {
            return SPEC;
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
            String compartment = params.has("compartment-id") ? params.get("compartment-id").asText() : null;
            List<String> fields = null;
            if (params.has("fields")) {
                fields = new ArrayList<>();
                for (JsonNode field : params.get("fields")) {
                    String name = field.asText();
                    if (!JIPipeAutomationAPI.QUERY_GRAPH_NODE_FIELDS.contains(name)) {
                        return mapper.createObjectNode().put("error", "Unknown field '" + name
                                + "'. Valid fields: " + String.join(", ", JIPipeAutomationAPI.QUERY_GRAPH_NODE_FIELDS));
                    }
                    fields.add(name);
                }
            }
            boolean omitPositions = params.path("omit-positions").asBoolean(false);
            boolean connectionsOnly = params.path("connections-only").asBoolean(false);
            try {
                return JIPipeAutomationAPI.queryGraph(ctx, compartment, fields, omitPositions, connectionsOnly);
            } catch (IllegalArgumentException e) {
                return mapper.createObjectNode().put("error", e.getMessage() + " (see query_compartments for ids)");
            }
        }
    }

    public static class FindNodes implements AutomationOperation {
        @Override
        public String getId() {
            return "find_nodes";
        }

        @Override
        public String getDescription() {
            return "Search nodes inside the open project by name, node type id, and compartment (find_nodes searches the project; search_nodes searches the algorithm catalog)";
        }

        private static final AutomationSchemaSpec SPEC = AutomationSchemaSpec.object()
                .string("query", "Matched case-insensitively as a substring of the node name; omit or leave blank to match all node names")
                .string("type-id", "Matched case-insensitively as a substring of the registered node type id; omit or leave blank to match all node types")
                .string("compartment", "Limit the search to this compartment (UUID, alias, or name); omit or leave blank to search all compartments")
                .integer("limit", "Maximum number of matches to return (default 50)").minimum(0)
                .build();

        @Override
        public AutomationSchemaSpec getSchemaSpec() {
            return SPEC;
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
            String query = params.has("query") ? params.get("query").asText() : null;
            String typeId = params.has("type-id") ? params.get("type-id").asText() : null;
            String compartment = params.has("compartment") ? params.get("compartment").asText() : null;
            int limit = params.has("limit") ? params.get("limit").asInt() : 50;
            try {
                return JIPipeAutomationAPI.findNodes(ctx, query, typeId, compartment, limit);
            } catch (IllegalArgumentException e) {
                return mapper.createObjectNode().put("error", e.getMessage() + " (see query_compartments for ids)");
            }
        }
    }

    public static class QueryNotes implements AutomationOperation {
        @Override
        public String getId() {
            return "query_notes";
        }

        @Override
        public String getDescription() {
            return "List all canvas notes of the project (comments and text boxes) with id, uuid, typeId, kind, "
                    + "compartmentId, title, and content for text boxes. Positions and sizes are grid cells "
                    + "(1 cell = 25 px): x/y are the stored grid position; text boxes additionally report "
                    + "gridWidth/gridHeight (the values of the grid-width/grid-height parameters) and "
                    + "width/height in pixels. Resize with set_parameter on grid-width/grid-height, create "
                    + "with create_note";
        }

        @Override
        public String getAgentDocumentation() {
            return getDescription() + ". x/y/width/height and gridWidth/gridHeight are grid cells "
                    + "(1 cell = 25 px): to move a note write x/y in grid cells, to resize a text box write "
                    + "the grid-width/grid-height parameters in grid cells (width/height in the response are "
                    + "the same sizes in pixels). Annotation DATA is a different concept: text annotation and "
                    + "data annotation columns live in query_data, not here";
        }

        private static final AutomationSchemaSpec SPEC = AutomationSchemaSpec.object()
                .string("compartment", "Limit the result to notes within this compartment (UUID, alias, or name); omit to return notes of all compartments")
                .enumeration("kind", "Only return notes of this kind; omit to return both kinds", "comment", "text-box")
                .build();

        @Override
        public AutomationSchemaSpec getSchemaSpec() {
            return SPEC;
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
            String compartment = params.has("compartment") ? params.get("compartment").asText() : null;
            String kind = params.has("kind") ? params.get("kind").asText() : null;
            try {
                return JIPipeAutomationAPI.queryNotes(ctx, compartment, kind);
            } catch (IllegalArgumentException e) {
                return mapper.createObjectNode().put("error", e.getMessage() + " (see query_compartments for ids)");
            }
        }
    }

    public static class QueryNode implements AutomationOperation {
        @Override
        public String getId() {
            return "query_node";
        }

        @Override
        public String getDescription() {
            return "Get detailed info for a single node including parameters and slots. Parameter values are normalized objects {value, type, raw?}: value is the effective readable string (expressions without the 'Expression: ' prefix), raw is the plain toString when it differs";
        }

        private static final AutomationSchemaSpec SPEC = AutomationSchemaSpec.object()
                .string("node-id", "The node id as used by query_graph (alias id or UUID)").required()
                .bool("include-docs", "Add documentation metadata to every entry of parameters: the name, description (the parameter definition's docs followed by the parameter type's own contract, e.g. the annotation-name types' plain-name rule), and important flag").defaultsTo(false)
                .build();

        @Override
        public AutomationSchemaSpec getSchemaSpec() {
            return SPEC;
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
            boolean includeDocs = params.path("include-docs").asBoolean(false);
            return JIPipeAutomationAPI.queryNode(ctx, params.get("node-id").asText(), includeDocs);
        }
    }

    public static class GetParameterDiff implements AutomationOperation {
        @Override
        public String getId() {
            return "get_parameter_diff";
        }

        @Override
        public String getDescription() {
            return "Get the changed-vs-default parameter diff of a single node: every parameter of the node is compared against a fresh instance of its node type (the same machinery the project report uses to list non-default parameters), so defaultValue mirrors a fresh node. Both sides are rendered like query_node values and compared as text; defaultValue is JSON null when the fresh instance has no such parameter. Only changed entries are returned unless include-unchanged is set; changedCount counts the changed entries";
        }

        private static final AutomationSchemaSpec SPEC = AutomationSchemaSpec.object()
                .string("node-id", "The node id as used by query_graph (alias id or UUID)").required()
                .bool("include-unchanged", "Also include parameters whose rendered value matches the fresh instance (changed false)").defaultsTo(false)
                .build();

        @Override
        public AutomationSchemaSpec getSchemaSpec() {
            return SPEC;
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
            boolean includeUnchanged = params.path("include-unchanged").asBoolean(false);
            return JIPipeAutomationAPI.getParameterDiff(ctx, params.get("node-id").asText(), includeUnchanged);
        }
    }

    public static class QueryData implements AutomationOperation {
        @Override
        public String getId() {
            return "query_data";
        }

        @Override
        public String getDescription() {
            return "Get the data table of a node's slot: row count, column names (Name, text-annotation columns, "
                    + "then data-annotation columns), dataAnnotationTypes (data-annotation column to data type id), "
                    + "itemTypes (item display name to row count - one row is ONE data item; an 'ImageJ table' item "
                    + "is itself a table with its own rows), and up to limit rows with Name, itemType, text-annotation "
                    + "and data-annotation values as readable strings. rowCount is the FULL row count; when more rows "
                    + "exist than limit, rows are capped and truncated is true. When an automation run covering this "
                    + "node is queued or running, run-in-flight is true with the covering jobs in run-jobs: the "
                    + "returned data is then the PREVIOUS cache, not the incoming result. Use describe_data for full "
                    + "column schemas";
        }

        private static final AutomationSchemaSpec SPEC = AutomationSchemaSpec.object()
                .string("node-id", "The node id as used by query_graph (alias id or UUID)").required()
                .string("slot-name", "Name of the node's output or input slot (output slots are checked first)").required()
                .integer("limit", "Maximum number of rows to return (default 50)")
                .build();

        @Override
        public AutomationSchemaSpec getSchemaSpec() {
            return SPEC;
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
            String node = params.get("node-id").asText();
            String slot = params.get("slot-name").asText();
            int limit = params.has("limit") ? params.get("limit").asInt() : 50;
            return JIPipeAutomationAPI.queryData(ctx, node, slot, limit);
        }
    }
}
