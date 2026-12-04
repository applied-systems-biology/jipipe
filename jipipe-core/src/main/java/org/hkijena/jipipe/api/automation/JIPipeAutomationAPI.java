package org.hkijena.jipipe.api.automation;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.api.JIPipeProgressInfo;
import org.hkijena.jipipe.api.data.JIPipeData;
import org.hkijena.jipipe.api.data.JIPipeDataInfo;
import org.hkijena.jipipe.api.data.JIPipeDataItemStore;
import org.hkijena.jipipe.api.data.JIPipeDataSlot;
import org.hkijena.jipipe.api.data.JIPipeDataTable;
import org.hkijena.jipipe.api.data.JIPipeOutputDataSlot;
import org.hkijena.jipipe.api.automation.events.*;
import org.hkijena.jipipe.api.run.JIPipeQueuedRunnableExecutor;
import org.hkijena.jipipe.api.history.JIPipeProjectHistoryJournal;
import org.hkijena.jipipe.desktop.app.quickrun.JIPipeDesktopQuickRun;
import org.hkijena.jipipe.desktop.app.quickrun.JIPipeDesktopQuickRunSettings;
import org.hkijena.jipipe.api.automation.pipeline_map.PipelineMap;
import org.hkijena.jipipe.api.automation.pipeline_map.SegmentEdge;
import org.hkijena.jipipe.api.automation.pipeline_map.SegmentNode;
import org.hkijena.jipipe.api.automation.pipeline_map.SegmentStatusLogic;
import org.hkijena.jipipe.api.automation.placement.GridRect;
import org.hkijena.jipipe.api.automation.placement.NodeFootprintCache;
import org.hkijena.jipipe.api.automation.placement.PlacementCapture;
import org.hkijena.jipipe.api.automation.placement.PlacementGate;
import org.hkijena.jipipe.api.automation.placement.PlacementLedgers;
import org.hkijena.jipipe.api.automation.placement.PlacementSuggester;
import org.hkijena.jipipe.api.automation.placement.PlacementValidator;
import org.hkijena.jipipe.api.automation.placement.PlacementViewAccess;
import org.hkijena.jipipe.api.automation.placement.PlacementViews;
import org.hkijena.jipipe.api.automation.operations.AutomationOperationUtils;
import org.hkijena.jipipe.api.automation.operations.InfoOperations;
import org.hkijena.jipipe.api.compartments.algorithms.IOInterfaceAlgorithm;
import org.hkijena.jipipe.api.compartments.algorithms.JIPipeProjectCompartment;
import org.hkijena.jipipe.api.compartments.algorithms.JIPipeProjectCompartmentOutput;
import org.hkijena.jipipe.api.metadata.JIPipeAuthorMetadata;
import org.hkijena.jipipe.api.metadata.JIPipeOrganizationMetadata;
import org.hkijena.jipipe.api.nodes.JIPipeGraph;
import org.hkijena.jipipe.api.nodes.JIPipeGraphConnection;
import org.hkijena.jipipe.api.nodes.JIPipeGraphEdge;
import org.hkijena.jipipe.api.nodes.JIPipeGraphEdgeControlPoint;
import org.hkijena.jipipe.api.nodes.JIPipeGraphNode;
import org.hkijena.jipipe.api.nodes.JIPipeNodeInfo;
import org.hkijena.jipipe.api.nodes.annotation.JIPipeGraphCanvasNote;
import org.hkijena.jipipe.api.parameters.JIPipeCustomTextDescriptionParameter;
import org.hkijena.jipipe.api.parameters.JIPipeParameterAccess;
import org.hkijena.jipipe.api.parameters.JIPipeParameterTree;
import org.hkijena.jipipe.api.project.JIPipeProject;
import org.hkijena.jipipe.api.project.JIPipeProjectMetadata;
import org.hkijena.jipipe.api.project.JIPipeProjectUserPaths;
import org.hkijena.jipipe.plugins.parameters.library.primitives.optional.OptionalTextAnnotationNameParameter;
import org.hkijena.jipipe.plugins.parameters.library.primitives.ranges.IntegerRange;
import org.hkijena.jipipe.plugins.parameters.library.ranges.NumberRangeParameter;
import org.hkijena.jipipe.plugins.parameters.library.primitives.vectors.Vector2dParameter;
import org.hkijena.jipipe.plugins.parameters.library.primitives.vectors.Vector2iParameter;
import org.hkijena.jipipe.plugins.parameters.library.primitives.JIPipeFontFamilySizeStyleColorParameter;
import org.hkijena.jipipe.plugins.parameters.library.primitives.JIPipeFontFamilySizeStyleParameter;
import org.hkijena.jipipe.plugins.parameters.api.scripts.JIPipeScriptParameter;
import org.hkijena.jipipe.plugins.parameters.library.references.JIPipeDataInfoRef;
import org.hkijena.jipipe.api.runtimepartitioning.RuntimePartitionReferenceParameter;
import org.hkijena.jipipe.api.automation.AutomationRunQueue;
import org.hkijena.jipipe.api.environments.JIPipeEnvironment;
import org.hkijena.jipipe.api.environments.JIPipeEnvironmentConfigurationCache;
import org.hkijena.jipipe.api.environments.JIPipeEnvironmentConfigurator;
import org.hkijena.jipipe.api.validation.JIPipeValidationReport;
import org.hkijena.jipipe.api.validation.JIPipeValidationReportContext;
import org.hkijena.jipipe.api.validation.JIPipeValidationReportEntry;
import org.hkijena.jipipe.api.validation.JIPipeValidationReportEntryLevel;
import org.hkijena.jipipe.api.validation.JIPipeValidationReportSettings;
import org.hkijena.jipipe.api.validation.contexts.GraphNodeValidationReportContext;
import org.hkijena.jipipe.api.validation.contexts.UnspecifiedValidationReportContext;
import org.hkijena.jipipe.desktop.app.grapheditor.commons.canvas.JIPipeDesktopGraphCanvasGrid;
import org.hkijena.jipipe.plugins.canvasnotes.nodes.DefaultTextBoxGraphCanvasNote;
import org.hkijena.jipipe.plugins.core.nodes.JIPipeCommentNode;
import org.hkijena.jipipe.plugins.parameters.api.collections.JIPipeListParameter;
import org.hkijena.jipipe.plugins.parameters.api.optional.JIPipeOptionalParameter;
import org.hkijena.jipipe.plugins.parameters.library.markup.HTMLText;
import org.hkijena.jipipe.plugins.publish.rocrate.CreateROCrateRun;
import org.hkijena.jipipe.plugins.publish.rocrate.ROCrateDockerSettings;
import org.hkijena.jipipe.utils.StringUtils;
import org.hkijena.jipipe.utils.json.JsonUtils;
import org.jgrapht.Graph;

import java.awt.*;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.List;
import java.util.StringJoiner;

/**
 * Stateless service providing typed Java methods for all built-in automation operations.
 * The operation implementations delegate to this class.
 */
public final class JIPipeAutomationAPI {

    private static final org.slf4j.Logger logger =
            org.slf4j.LoggerFactory.getLogger(JIPipeAutomationAPI.class);

    private static final ObjectMapper mapper = new ObjectMapper();

    /**
     * The parameter classes whose set_parameter encoding is the project-file
     * JSON object read through the class's own Jackson bindings (vectors,
     * runtime partition references, fonts, and script parameters). An
     * explicit allowlist keeps the converter fail-closed: anything not listed
     * here or handled by a dedicated branch is refused instead of guessed.
     */
    private static final Set<Class<?>> JSON_COMPOSITE_CLASSES = Set.of(
            Vector2dParameter.class,
            Vector2iParameter.class,
            RuntimePartitionReferenceParameter.class,
            JIPipeFontFamilySizeStyleParameter.class,
            JIPipeFontFamilySizeStyleColorParameter.class,
            JIPipeScriptParameter.class);

    private JIPipeAutomationAPI() {
    }

    // ── Queries ──

    public static JsonNode queryCompartments(AutomationContext ctx) {
        ObjectNode data = mapper.createObjectNode();
        ArrayNode compartments = data.putArray("compartments");
        JIPipeProject project = ctx.getProject();
        if (project == null) return data;
        for (var entry : project.getCompartments().entrySet()) {
            ObjectNode comp = compartments.addObject();
            comp.put("id", entry.getKey().toString());
            comp.put("name", entry.getValue().getName());
            comp.put("nodeCount", project.getGraph().getNodesWithinCompartment(entry.getKey()).size());
        }
        return data;
    }

    /**
     * The canonical node fields of the query_graph response, in emission order.
     * Shared by the API emission, the operation schema enum, and the unknown-field refusal.
     * gridWidth/gridHeight are the node's canvas footprint in grid cells: the
     * footprint cache measurement for algorithm and comment nodes, the declared
     * grid-width/grid-height for text-box canvas notes. Both fields are omitted
     * when a footprint cannot be determined.
     */
    public static final List<String> QUERY_GRAPH_NODE_FIELDS = List.of("id", "name", "typeId", "compartmentId", "uuid", "x", "y", "gridWidth", "gridHeight");

    public static JsonNode queryGraph(AutomationContext ctx, String compartmentIdStr) {
        return queryGraph(ctx, compartmentIdStr, null, false, false);
    }

    public static JsonNode queryGraph(AutomationContext ctx, String compartmentIdStr, List<String> fields,
                                      boolean omitPositions, boolean connectionsOnly) {
        ObjectNode data = mapper.createObjectNode();
        JIPipeProject project = ctx.getProject();
        if (project == null) {
            data.putArray("nodes");
            data.putArray("connections");
            return data;
        }
        JIPipeGraph graph = project.getGraph();
        UUID compartmentFilter = null;
        if (compartmentIdStr != null && !compartmentIdStr.isBlank()) {
            compartmentFilter = requireCompartment(project, compartmentIdStr).getProjectCompartmentUUID();
        }
        if (compartmentFilter != null) {
            data.put("compartmentId", compartmentFilter.toString());
        }
        ArrayNode nodes = data.putArray("nodes");
        ArrayNode connections = data.putArray("connections");
        // The emitted node fields are the whitelist entries selected by the
        // fields parameter, always in whitelist order (never the request order);
        // omitPositions additionally removes x and y
        Set<String> requested = fields != null ? new LinkedHashSet<>(fields) : null;
        List<String> emittedFields = new ArrayList<>();
        for (String field : QUERY_GRAPH_NODE_FIELDS) {
            if (requested != null && !requested.contains(field)) continue;
            if (omitPositions && ("x".equals(field) || "y".equals(field))) continue;
            emittedFields.add(field);
        }
        if (!connectionsOnly) {
            // One cache per call: every node object of the response is served
            // from the same measurements
            NodeFootprintCache footprintCache = new NodeFootprintCache();
            for (JIPipeGraphNode node : graph.getGraphNodes()) {
                UUID nodeCompartment = graph.getCompartmentUUIDOf(node);
                if (compartmentFilter != null && !compartmentFilter.equals(nodeCompartment)) continue;
                nodes.add(buildGraphNodeObject(graph, node, nodeCompartment, emittedFields, footprintCache));
            }
        }
        for (Map.Entry<JIPipeDataSlot, JIPipeDataSlot> edge : graph.getSlotEdges()) {
            JIPipeDataSlot source = edge.getKey();
            JIPipeDataSlot target = edge.getValue();
            UUID sourceComp = graph.getCompartmentUUIDOf(source.getNode());
            UUID targetComp = graph.getCompartmentUUIDOf(target.getNode());
            if (compartmentFilter != null && !compartmentFilter.equals(sourceComp) && !compartmentFilter.equals(targetComp))
                continue;
            ObjectNode c = connections.addObject();
            c.put("source", graph.getAliasIdOf(source.getNode()));
            c.put("sourceSlot", source.getName());
            c.put("target", graph.getAliasIdOf(target.getNode()));
            c.put("targetSlot", target.getName());
        }
        return data;
    }

    public static JsonNode queryNode(AutomationContext ctx, String nodeIdStr) {
        return queryNode(ctx, nodeIdStr, false);
    }

    /**
     * Renders one node of the query_node operation. When includeDocs is true,
     * every entry of the parameters object additionally carries the name,
     * description, and important flag of its parameter access: name and
     * description render as empty strings when the access provides none or a
     * blank value (a parameter without a documentation annotation derives its
     * name from the key), and important is always present as a boolean.
     * Without includeDocs the entries carry only the normalized value fields
     * (value, type, raw?).
     */
    public static JsonNode queryNode(AutomationContext ctx, String nodeIdStr, boolean includeDocs) {
        JIPipeProject project = ctx.getProject();
        if (project == null) return mapper.createObjectNode().put("error", "No project loaded");
        JIPipeGraph graph = project.getGraph();
        JIPipeGraphNode node = graph.findNode(nodeIdStr);
        if (node == null) return mapper.createObjectNode().put("error", "Node not found: " + nodeIdStr);
        ObjectNode data = mapper.createObjectNode();
        data.put("id", graph.getAliasIdOf(node));
        data.put("uuid", graph.getUUIDOf(node) != null ? graph.getUUIDOf(node).toString() : null);
        data.put("name", node.getName());
        data.put("typeId", node.getInfo() != null ? node.getInfo().getId() : "?");
        UUID compartment = graph.getCompartmentUUIDOf(node);
        data.put("compartmentId", compartment != null ? compartment.toString() : null);
        ObjectNode params = data.putObject("parameters");
        // The reported keys are the parameter tree's STORAGE PATHS (the exact
        // keys set_parameter resolves): the blob-analysis agent sessions lost
        // time twice because query_node reported the access's basename key
        // ('Category') while the writer needs the full path
        // ('input-columns/Category'). get_parameter_diff already reports the
        // tree keys, so this is the same convention.
        for (Map.Entry<String, JIPipeParameterAccess> entry : JIPipeParameterTree.getParameters(node).entrySet()) {
            String key = entry.getKey();
            JIPipeParameterAccess access = entry.getValue();
            if (key == null || key.startsWith("jipipe:") || key.startsWith("jipipe-ui:")) continue;
            ObjectNode rendered = renderParameterValue(access);
            if (includeDocs) {
                String name = access.getName();
                rendered.put("name", name != null && !name.isBlank() ? name : "");
                // The same description get_node_docs reports: the parameter's
                // own docs followed by the parameter TYPE's contract (for
                // example the annotation-name types' plain-name rule). The
                // type contract is what states the value form; a contract
                // that only one operation reports is a contract the agent
                // does not read (#1425).
                rendered.put("description", InfoOperations.parameterTypeDocs(access));
                rendered.put("important", access.isImportant());
            }
            params.set(key, rendered);
        }
        ArrayNode inputSlots = data.putArray("inputSlots");
        for (JIPipeDataSlot slot : node.getInputSlots()) {
            ObjectNode s = inputSlots.addObject();
            s.put("name", slot.getName());
            s.put("dataType", JIPipeData.getNameOf(slot.getAcceptedDataType()));
        }
        ArrayNode outputSlots = data.putArray("outputSlots");
        for (JIPipeDataSlot slot : node.getOutputSlots()) {
            ObjectNode s = outputSlots.addObject();
            s.put("name", slot.getName());
            s.put("dataType", JIPipeData.getNameOf(slot.getAcceptedDataType()));
        }
        return data;
    }

    /**
     * Renders one parameter of the query_node response as the normalized
     * object {"value", "type", "raw"?}: "value" is the effective readable
     * string (the text description when the value implements
     * {@link JIPipeCustomTextDescriptionParameter}, e.g. expressions without
     * the "Expression: " prefix, the plain toString() otherwise, the literal
     * string "null" for a null value), "type" is the field class simple name
     * ("?" when absent), and "raw" is the plain toString() form, present only
     * when it differs from "value". A RuntimeException from either rendering
     * path yields value = "error rendering value: <exception simple name>" and
     * no raw key.
     *
     * @param access the parameter access
     * @return the rendered parameter object
     */
    public static ObjectNode renderParameterValue(JIPipeParameterAccess access) {
        Object value = access.get(Object.class);
        String valueText = null;
        String rawText = null;
        String errorText = null;
        try {
            valueText = value instanceof JIPipeCustomTextDescriptionParameter
                    ? JIPipeCustomTextDescriptionParameter.getTextDescriptionOf(value)
                    : String.valueOf(value);
            rawText = String.valueOf(value);
        } catch (RuntimeException e) {
            errorText = "error rendering value: " + e.getClass().getSimpleName();
        }
        ObjectNode entry = mapper.createObjectNode();
        entry.put("value", errorText != null ? errorText : valueText);
        entry.put("type", access.getFieldClass() != null ? access.getFieldClass().getSimpleName() : "?");
        if (errorText == null && !rawText.equals(valueText)) {
            entry.put("raw", rawText);
        }
        return entry;
    }

    /**
     * Renders the changed-vs-default parameter diff of one node with the
     * project report's own machinery (the approach of
     * {@link JIPipeGraphNode#getTextDescription(StringBuilder)}): a fresh
     * reference instance of the node type is created via
     * {@code node.getInfo().newInstance()} (a new instance per call, never
     * mutated), a {@link JIPipeParameterTree} is built over the live node and
     * the reference, and the keys of the CURRENT tree are iterated (the
     * report's behavior; keys that only the reference has are out of scope).
     * Both sides are rendered through {@link #renderParameterValue}, so
     * "changed" is the rendered "value" string differing from the rendered
     * "defaultValue" string. The jipipe:node:name and jipipe:node:description
     * keys are skipped (the same exclusions the report applies). The
     * "defaultValue" of an entry is the rendered reference value, or the JSON
     * null value when the reference tree has no such key (a present-but-null
     * parameter renders the string "null", never JSON null). The parameters
     * array carries the changed entries only unless includeUnchanged is true;
     * changedCount counts the changed entries either way.
     *
     * @param ctx             the automation context
     * @param nodeIdStr       the node id (alias id or UUID)
     * @param includeUnchanged also list parameters that match the reference
     * @return the response object with nodeId, parameters, and changedCount
     */
    public static JsonNode getParameterDiff(AutomationContext ctx, String nodeIdStr, boolean includeUnchanged) {
        JIPipeProject project = ctx.getProject();
        if (project == null) return mapper.createObjectNode().put("error", "No project loaded");
        JIPipeGraph graph = ctx.getGraph();
        JIPipeGraphNode node = graph.findNode(nodeIdStr);
        if (node == null) return mapper.createObjectNode().put("error", "Node not found: " + nodeIdStr);
        JIPipeGraphNode referenceInstance = node.getInfo().newInstance();
        JIPipeParameterTree currentTree = new JIPipeParameterTree(node);
        JIPipeParameterTree referenceTree = new JIPipeParameterTree(referenceInstance);
        ObjectNode data = mapper.createObjectNode();
        data.put("nodeId", graph.getAliasIdOf(node));
        ArrayNode parameters = data.putArray("parameters");
        int changedCount = 0;
        for (String key : currentTree.getParameters().keySet()) {
            if ("jipipe:node:name".equals(key)) {
                continue;
            }
            if ("jipipe:node:description".equals(key)) {
                continue;
            }
            JIPipeParameterAccess currentAccess = currentTree.getParameterAccess(key);
            JIPipeParameterAccess referenceAccess = referenceTree.getParameterAccess(key);
            ObjectNode currentRendered = renderParameterValue(currentAccess);
            String value = currentRendered.get("value").asText();
            ObjectNode entry = mapper.createObjectNode();
            entry.put("key", key);
            entry.put("value", value);
            entry.put("type", currentRendered.get("type").asText());
            boolean changed;
            if (referenceAccess == null) {
                entry.putNull("defaultValue");
                changed = true;
            } else {
                String defaultValue = renderParameterValue(referenceAccess).get("value").asText();
                entry.put("defaultValue", defaultValue);
                changed = !value.equals(defaultValue);
            }
            entry.put("changed", changed);
            if (changed) {
                changedCount++;
            }
            if (changed || includeUnchanged) {
                parameters.add(entry);
            }
        }
        data.put("changedCount", changedCount);
        return data;
    }

    /**
     * Returns the data table of a node's slot: row count, column names, and the
     * first rows. The project cache is resolved first (the data of a finished
     * run lives there, because the run executes on a copy of the graph), then
     * the live output slot, then the live input slot: the same resolution
     * describe_data and export_data use. A slot without data anywhere fails
     * with an error naming the slot instead of an empty table.
     *
     * @param ctx      the automation context
     * @param nodeIdStr the node id (alias id or UUID)
     * @param slotName the output or input slot name
     * @param limit    the maximum number of rows to return
     */
    public static JsonNode queryData(AutomationContext ctx, String nodeIdStr, String slotName, int limit) {
        JIPipeProject project = ctx.getProject();
        if (project == null) return mapper.createObjectNode().put("error", "No project loaded");
        JIPipeGraph graph = project.getGraph();
        JIPipeGraphNode node = graph.findNode(nodeIdStr);
        if (node == null) return mapper.createObjectNode().put("error", "Node not found: " + nodeIdStr);
        // The data of a finished run lives in the project cache (the run executes
        // on a copy of the graph), so the cache is resolved first: the same
        // resolution describe_data and export_data use. The live output or input
        // slot is the fallback for slots whose data was never cached.
        JIPipeDataTable table = project.getCache().query(node, node.getUUIDInParentGraph(), ctx.getProgressInfo()).get(slotName);
        if (table == null) {
            table = node.getOutputSlot(slotName);
        }
        if (table == null) {
            table = node.getInputSlot(slotName);
        }
        if (table == null) return mapper.createObjectNode().put("error", "Slot not found: " + slotName);
        if (table.getRowCount() == 0) {
            return mapper.createObjectNode().put("error", "No cached data for slot '" + slotName
                    + "' of node '" + nodeIdStr + "'");
        }
        ObjectNode data = mapper.createObjectNode();
        data.put("nodeId", graph.getAliasIdOf(node));
        data.put("slotName", slotName);
        data.put("rowCount", table.getRowCount());
        // The stale-read guard: a node covered by an in-flight automation run
        // reports it, so an agent does not read the previous cached data as a
        // result (the blob-analysis agent session's misread)
        java.util.Set<String> inFlightJobs = AutomationRunQueue.inFlightJobsFor(node.getUUIDInParentGraph());
        if (!inFlightJobs.isEmpty()) {
            data.put("run-in-flight", true);
            ArrayNode inFlight = data.putArray("run-jobs");
            inFlightJobs.stream().sorted().forEach(inFlight::add);
        }
        // The item types over ALL rows: '1 row of ImageJ table' must read as
        // one table ITEM (whose inner table can hold many rows), not as a
        // collapsed result
        ObjectNode itemTypes = data.putObject("itemTypes");
        for (int row = 0; row < table.getRowCount(); row++) {
            String typeName;
            try {
                JIPipeDataItemStore store = table.getDataItemStore(row);
                Class<? extends JIPipeData> dataClass = store != null ? store.getDataClass() : null;
                typeName = dataClass != null ? JIPipeData.getNameOf(dataClass) : "?";
            } catch (Exception e) {
                typeName = "?";
            }
            itemTypes.put(typeName, itemTypes.path(typeName).asInt(0) + 1);
        }
        ArrayNode columns = data.putArray("columns");
        columns.add("Name");
        for (String col : table.getTextAnnotationColumnNames()) columns.add(col);
        for (String col : table.getDataAnnotationColumnNames()) columns.add(col);
        // Data-annotation columns map to the registered data type id of their
        // values (first non-null cell of the column decides). A column whose
        // cells are all empty is kept in columns but has no entry here.
        ObjectNode dataAnnotationTypes = data.putObject("dataAnnotationTypes");
        int rowCount = table.getRowCount();
        for (String col : table.getDataAnnotationColumnNames()) {
            String typeId = dataAnnotationTypeId(table, col, rowCount);
            if (typeId != null) {
                dataAnnotationTypes.put(col, typeId);
            }
        }
        int maxRows = Math.min(table.getRowCount(), limit);
        // The transcript-7 misread: a capped response read as an accumulating
        // cache. The cap is flagged; rowCount stays the full count.
        data.put("truncated", table.getRowCount() > maxRows);
        ArrayNode rows = data.putArray("rows");
        for (int row = 0; row < maxRows; row++) {
            ObjectNode r = rows.addObject();
            try {
                String strRep = table.getDataItemStore(row).getStringRepresentation();
                r.put("Name", strRep != null ? strRep : "row-" + row);
            } catch (Exception e) {
                r.put("Name", "row-" + row);
            }
            // The row's data type display name: '1 row of ImageJ table' must
            // read as one table ITEM
            try {
                JIPipeDataItemStore store = table.getDataItemStore(row);
                Class<? extends JIPipeData> dataClass = store != null ? store.getDataClass() : null;
                r.put("itemType", dataClass != null ? JIPipeData.getNameOf(dataClass) : "?");
            } catch (Exception e) {
                r.put("itemType", "?");
            }
            for (String col : table.getTextAnnotationColumnNames()) {
                var ann = table.getTextAnnotationMap(row).get(col);
                r.put(col, ann != null ? ann.getValue() : "");
            }
            for (String col : table.getDataAnnotationColumnNames()) {
                JIPipeDataItemStore store = table.getDataAnnotationItemStore(row, col);
                String strRep = null;
                if (store != null) {
                    try {
                        strRep = store.getStringRepresentation();
                    } catch (Exception e) {
                        strRep = null;
                    }
                }
                r.put(col, strRep != null ? strRep : "");
            }
        }
        return data;
    }

    /**
     * Returns the data type id reported for a data-annotation column: the
     * registered data type id of the first non-null cell's data class, or the
     * data class name when the class is not registered. Returns null when no
     * cell of the column has a value.
     */
    private static String dataAnnotationTypeId(JIPipeDataTable table, String column, int rowCount) {
        for (int row = 0; row < rowCount; row++) {
            JIPipeDataItemStore store = table.getDataAnnotationItemStore(row, column);
            if (store == null) continue;
            Class<? extends JIPipeData> dataClass = store.getDataClass();
            String typeId = JIPipeDataInfo.getInstance(dataClass).getId();
            return typeId != null ? typeId : JIPipeData.getNameOf(dataClass);
        }
        return null;
    }

    /**
     * Returns all comments and text boxes (the canvas notes) of the project in one response.
     * The "notes" array holds one object per canvas note with the
     * fields id (the alias id, JSON null when unassigned), uuid, typeId,
     * kind ("comment" or "text-box", decided by the node type), compartmentId,
     * title, and x, y. Positions and sizes are grid cells (1 cell = 25 px): x and y
     * are the stored grid position; text boxes additionally report gridWidth and
     * gridHeight (the values of the grid-width/grid-height parameters) together with
     * width and height in pixels (the grid size times the canvas grid constants).
     * Comment nodes carry their node name as title and no content, gridWidth,
     * gridHeight, width, or height fields. The text box title and content are read
     * from the "text-title" and "text-content" parameters (empty strings when
     * absent). Node types that are neither comments nor canvas notes are skipped.
     * Annotation DATA (text annotation and data annotation columns) is not canvas
     * furniture and is read through {@link #queryData}.
     *
     * @param ctx            the automation context
     * @param compartmentRef optional compartment filter (UUID, alias, or display name; null or blank for all compartments)
     * @param kind           optional kind filter ("comment" or "text-box"; null or blank for both kinds)
     * @return the response object with the "notes" array
     * @throws IllegalArgumentException if the compartment reference cannot be resolved
     */
    public static JsonNode queryNotes(AutomationContext ctx, String compartmentRef, String kind) {
        ObjectNode data = mapper.createObjectNode();
        ArrayNode notes = data.putArray("notes");
        JIPipeProject project = ctx.getProject();
        if (project == null) return data;
        JIPipeGraph graph = project.getGraph();
        UUID compartmentFilter = null;
        if (compartmentRef != null && !compartmentRef.isBlank()) {
            compartmentFilter = requireCompartment(project, compartmentRef).getProjectCompartmentUUID();
        }
        boolean filterByKind = kind != null && !kind.isBlank();
        for (JIPipeGraphNode node : graph.getGraphNodes()) {
            String annotationKind;
            if (node instanceof JIPipeCommentNode) {
                annotationKind = "comment";
            } else if (node instanceof JIPipeGraphCanvasNote) {
                annotationKind = "text-box";
            } else {
                continue;
            }
            if (filterByKind && !kind.equals(annotationKind)) continue;
            UUID nodeCompartment = graph.getCompartmentUUIDOf(node);
            if (compartmentFilter != null && !compartmentFilter.equals(nodeCompartment)) continue;
            UUID uuid = graph.getUUIDOf(node);
            String alias = graph.getAliasIdOf(node);
            Point loc = node.getNodeUILocationWithin(nodeCompartment != null ? nodeCompartment.toString() : "");
            boolean textBox = node instanceof JIPipeGraphCanvasNote;
            ObjectNode n = notes.addObject();
            n.put("id", alias);
            n.put("uuid", uuid != null ? uuid.toString() : null);
            n.put("typeId", node.getInfo() != null ? node.getInfo().getId() : "?");
            n.put("kind", annotationKind);
            n.put("compartmentId", nodeCompartment != null ? nodeCompartment.toString() : null);
            if (textBox) {
                Map<String, JIPipeParameterAccess> parameters = JIPipeParameterTree.getParameters(node);
                n.put("title", parameterStringValue(parameters, "text-title"));
                n.put("content", parameterStringValue(parameters, "text-content"));
            } else {
                n.put("title", node.getName());
            }
            n.put("x", loc != null ? loc.x : 0);
            n.put("y", loc != null ? loc.y : 0);
            if (textBox) {
                JIPipeGraphCanvasNote note = (JIPipeGraphCanvasNote) node;
                n.put("gridWidth", note.getGridWidth());
                n.put("gridHeight", note.getGridHeight());
                n.put("width", note.getGridWidth() * JIPipeDesktopGraphCanvasGrid.GRID_WIDTH);
                n.put("height", note.getGridHeight() * JIPipeDesktopGraphCanvasGrid.GRID_HEIGHT);
            }
        }
        return data;
    }

    /**
     * Reads one string-valued parameter of a node's parameter tree.
     *
     * @param parameters the node's parameter tree accesses
     * @param key        the parameter key
     * @return the string value, or an empty string when the parameter is absent or not a string
     */
    private static String parameterStringValue(Map<String, JIPipeParameterAccess> parameters, String key) {
        JIPipeParameterAccess access = parameters.get(key);
        if (access == null) return "";
        Object value = access.get(Object.class);
        return value instanceof String s ? s : "";
    }

    /**
     * Searches the nodes of the open project by name, node type id, and
     * compartment. All filters are optional and combined with AND: the query
     * matches case-insensitively as a substring of the node name, the type
     * filter matches case-insensitively as a substring of the registered node
     * type id, and the compartment reference (UUID, alias, or display name)
     * restricts the result to that compartment. Blank filters are treated as
     * omitted. The response holds the "matches" array of query_graph node
     * objects (all canonical fields in canonical order) and "totalCount", the
     * number of matches before the limit is applied.
     *
     * @param ctx            the automation context
     * @param query          optional node name substring filter (null or blank matches all node names)
     * @param typeId         optional node type id substring filter (null or blank matches all node types)
     * @param compartmentRef optional compartment filter (UUID, alias, or display name; null or blank matches all compartments)
     * @param limit          maximum number of matches to return
     * @return the response object with the "matches" array and "totalCount"
     * @throws IllegalArgumentException if the compartment reference cannot be resolved
     */
    public static JsonNode findNodes(AutomationContext ctx, String query, String typeId, String compartmentRef, int limit) {
        ObjectNode data = mapper.createObjectNode();
        ArrayNode matches = data.putArray("matches");
        JIPipeProject project = ctx.getProject();
        if (project == null) {
            data.put("totalCount", 0);
            return data;
        }
        JIPipeGraph graph = project.getGraph();
        String compartment = normalizeFilter(compartmentRef);
        UUID compartmentFilter = null;
        if (compartment != null) {
            compartmentFilter = requireCompartment(project, compartment).getProjectCompartmentUUID();
        }
        // Both matching sides are folded once: the filter values and each node
        // label (the searchNodes convention)
        String nameFilter = normalizeFilter(query);
        if (nameFilter != null) nameFilter = nameFilter.toLowerCase();
        String typeIdFilter = normalizeFilter(typeId);
        if (typeIdFilter != null) typeIdFilter = typeIdFilter.toLowerCase();
        int total = 0;
        // One cache per call: every match object of the response is served
        // from the same measurements
        NodeFootprintCache footprintCache = new NodeFootprintCache();
        for (JIPipeGraphNode node : graph.getGraphNodes()) {
            UUID nodeCompartment = graph.getCompartmentUUIDOf(node);
            if (compartmentFilter != null && !compartmentFilter.equals(nodeCompartment)) continue;
            String nodeTypeId = node.getInfo() != null ? node.getInfo().getId() : "?";
            if (typeIdFilter != null && !nodeTypeId.toLowerCase().contains(typeIdFilter)) continue;
            if (nameFilter != null && !node.getName().toLowerCase().contains(nameFilter)) continue;
            total++;
            if (total <= limit) {
                matches.add(buildGraphNodeObject(graph, node, nodeCompartment, QUERY_GRAPH_NODE_FIELDS, footprintCache));
            }
        }
        data.put("totalCount", total);
        return data;
    }

    // ── Execution (async) ──

    public static InstrumentationJob runNode(AutomationContext ctx, String nodeId, RunMode mode) {
        JIPipeProject project = ctx.getProject();
        if (project == null) throw new IllegalStateException("No project available");
        JIPipeGraphNode node = project.getGraph().findNode(nodeId);
        if (node == null) throw new IllegalArgumentException("No node found for ID '" + nodeId + "'");
        InstrumentationJob job = ctx.getJobManager().createJob("run_node", "Run: " + node.getName(), ctx.getProgressInfo());
        enqueueAsDesktopRun(ctx, job, List.of(node), mode);
        return job;
    }

    public static InstrumentationJob runCompartment(AutomationContext ctx, String compartmentId) {
        JIPipeProject project = ctx.getProject();
        if (project == null) throw new IllegalStateException("No project available");
        var compartment = project.findCompartment(compartmentId);
        if (compartment == null) throw new IllegalArgumentException("Compartment not found: " + compartmentId);
        List<JIPipeGraphNode> outputNodes = project.getGraph().getNodesWithinCompartment(compartment.getProjectCompartmentUUID())
                .stream().filter(n -> n.getInfo() != null && n.getInfo().isRunnable()).toList();
        InstrumentationJob job = ctx.getJobManager().createJob("run_compartment", "Run compartment: " + compartment.getName(), ctx.getProgressInfo());
        enqueueAsDesktopRun(ctx, job, outputNodes, RunMode.PIPELINE_FILESYSTEM);
        return job;
    }

    public static InstrumentationJob runPipeline(AutomationContext ctx, RunMode mode) {
        JIPipeProject project = ctx.getProject();
        if (project == null) throw new IllegalStateException("No project available");
        InstrumentationJob job = ctx.getJobManager().createJob("run_pipeline", "Run pipeline", ctx.getProgressInfo());
        List<JIPipeGraphNode> outputNodes = project.getGraph().getGraphNodes().stream()
                .filter(n -> n.getInfo() != null && n.getInfo().isRunnable()).toList();
        enqueueAsDesktopRun(ctx, job, outputNodes, mode);
        return job;
    }

    /**
     * Builds the pre-run validation report of the given run targets: the
     * targets and their dependencies (the same call the desktop run manager
     * makes before a user-triggered run) plus the environment checks across
     * the project graph (also desktop run manager parity).
     */
    public static JIPipeValidationReport buildRunValidationReport(JIPipeProject project, List<JIPipeGraphNode> targets) {
        JIPipeValidationReport report = new JIPipeValidationReport();
        for (JIPipeGraphNode target : targets) {
            project.reportValidity(new UnspecifiedValidationReportContext(), report, target, JIPipeProgressInfo.SILENT);
        }

        // Check environments (the desktop run manager's createValidationReport)
        JIPipeEnvironmentConfigurationCache configurationCache = new JIPipeEnvironmentConfigurationCache();
        Set<JIPipeEnvironment> checkedEnvironments = new HashSet<>();
        List<JIPipeEnvironmentConfigurator<?>> allEnvironmentReferences = new ArrayList<>();
        for (JIPipeGraphNode node : project.getGraph().getGraphNodes()) {
            node.getEnvironmentDependencies(allEnvironmentReferences, configurationCache);
        }
        for (JIPipeEnvironmentConfigurator<?> environmentReference : allEnvironmentReferences) {
            JIPipeEnvironment environment = environmentReference.getBaseEnvironment();
            if (checkedEnvironments.add(environment)) {
                environmentReference.reportValidity(new UnspecifiedValidationReportContext(),
                        JIPipeValidationReportSettings.DEFAULT, report, JIPipeProgressInfo.SILENT);
            }
        }
        return report;
    }

    /**
     * Runs the given targets through the SAME path a user's run takes: a
     * {@link org.hkijena.jipipe.desktop.app.quickrun.JIPipeDesktopQuickRun}
     * enqueued on the shared {@link org.hkijena.jipipe.api.run.JIPipeQueuedRunnableExecutor}.
     * Every run indicator and the run/log panels listen to that queue's
     * {@code JIPipeRunnable} lifecycle events, so an automation-triggered run
     * is visible (queue spinner, run indicator, log panel) and can be
     * cancelled exactly like a desktop run. The job mirrors the run lifecycle
     * through the same wiring the cache operations use.
     * <p>
     * The desktop run-parity gate runs first: a pipeline the desktop refuses
     * to run (validation errors on the targets or their dependencies, or in
     * the environments) is refused here too, with the report entries in the
     * job's progress store and the job failed - instead of a runtime failure
     * whose wrapped exception hides the actual problem.
     * <p>
     * The targets are handed in as the pre-copied nodes of the quick run (the
     * quick run copies the graph itself), matching what the desktop quick-run
     * actions do.
     */
    private static void enqueueAsDesktopRun(AutomationContext ctx, InstrumentationJob job,
                                            List<JIPipeGraphNode> targets, RunMode mode) {
        JIPipeProject project = ctx.getProject();
        if (!AutomationRunQueue.validateRunOrFail(job, buildRunValidationReport(project, targets))) {
            return;
        }
        // The stale-read guard of query_data: the targets are marked in flight
        // until the run reaches a terminal event
        AutomationRunQueue.registerRunTargets(job.getId(), targets.stream()
                .map(node -> node.getUUIDInParentGraph()).collect(java.util.stream.Collectors.toSet()));
        JIPipeDesktopQuickRunSettings settings = new JIPipeDesktopQuickRunSettings(project);
        boolean storeToCache = mode != RunMode.PIPELINE_DISCARD;
        settings.setLoadFromCache(true);
        settings.setStoreToCache(storeToCache);
        settings.setSaveToDisk(mode == RunMode.PIPELINE_FILESYSTEM);
        settings.setStoreIntermediateResults(mode == RunMode.CACHE_INTERMEDIATE);
        settings.setExcludeSelected(mode == RunMode.UPDATE_PREDECESSOR_CACHE);
        // Headless semantics of the automation runs: no separate log file per
        // run; the progress store of the job's progress handle is the record.
        settings.setSilent(true);
        JIPipeDesktopQuickRun run = new JIPipeDesktopQuickRun(project, targets, settings);
        run.setProgressInfo(job.getProgressInfo());
        JIPipeQueuedRunnableExecutor executor = JIPipeQueuedRunnableExecutor.getInstance();
        AutomationRunQueue.wireJobToExecutorLifecycle(job, run, executor);
        executor.enqueue(run);
    }

    // ── Modifications ──

    /**
     * Writes the history journal entry of an agent mutation: called BEFORE the mutation, it
     * captures the pre-mutation state into the same journal the UI's canvas snapshots into
     * before a user connect/disconnect, so agent actions appear in the history panel and are
     * undoable exactly like user actions (the capability parity principle: the agent can only do
     * things the user can do, and what a user action does to the history, an agent action does
     * too). The capture is synchronous (the journal's snapshotSync), so the entry deterministically
     * holds the pre-mutation state even though the mutation follows immediately.
     * <p>
     * The entry name is {@code "Agent: " + operationId} (the operation's stable registry id), so
     * the history panel distinguishes agent actions at a glance; the description is one short
     * line summarizing the parameters. A null project silently returns (matching the operations
     * that tolerate no project); a dummy journal absorbs the call.
     * <p>
     * This is the UNATTRIBUTED variant: it delegates to the attributed overload with a null
     * compartment, so the entry lands on the null pseudo-stack (members {null}) and restores
     * through the legacy go-to path. Use it only for operations that carry no compartment (the
     * project-level operations); operations that mutate a compartment pass the resolved context
     * through the attributed overload so the entry is undoable and cross-listed from that
     * compartment like a user action.
     *
     * @param ctx         the automation context
     * @param operationId the operation's stable registry id (e.g. "add_node")
     * @param description the one-line parameter summary
     */
    public static void snapshotAgentHistory(AutomationContext ctx, String operationId, String description) {
        snapshotAgentHistory(ctx, operationId, description, null);
    }

    /**
     * The attributed variant of the agent-mutation journal write (wave C2 Task 4): the entry is
     * attributed to the editing context (compartment) the mutation writes into, so it lands on
     * that compartment's undo stack like a user action (Ctrl+Z parity: {@code journal.undo(ctx)}
     * reverts it) and is restored through the attributed path (the "Restore to '...'" toggle
     * entry) instead of the unattributed legacy path. This is what makes an agent mutation
     * cross-listed into the compartments its delta touches (via the journal's member
     * computation) and interleavable with the user entries of the same compartment.
     * <p>
     * A null compartment keeps the unattributed legacy behavior: the entry is its own null
     * context (members {null}), never cross-listed, and restored through the legacy go-to.
     * Compartment-less mutations (an add_node without a compartment, a compartment-less node)
     * pass null here and degrade to that behavior. Project-level operations that carry no
     * compartment use the 3-arg overload, which delegates here with null.
     *
     * @param ctx         the automation context
     * @param operationId the operation's stable registry id (e.g. "add_node")
     * @param description the one-line parameter summary
     * @param compartment the editing context the mutation writes into, or null for unattributed
     */
    public static void snapshotAgentHistory(AutomationContext ctx, String operationId, String description, UUID compartment) {
        JIPipeProject project = ctx.getProject();
        if (project == null) {
            return;
        }
        project.getHistoryJournal().snapshotSync("Agent: " + operationId, description, compartment, null);
    }

    public static String addNode(AutomationContext ctx, String compartmentId, String nodeTypeId, int x, int y) {
        JIPipeGraph graph = ctx.getGraph();
        if (graph == null) throw new IllegalStateException("No graph available");
        JIPipeNodeInfo info = JIPipe.getNodes().getInfoById(nodeTypeId);
        if (info == null) throw new IllegalArgumentException("Unknown node type: " + nodeTypeId);
        JIPipeGraphNode node = info.newInstance();
        UUID compartmentUuid = resolveCompartmentUUID(ctx, compartmentId);
        snapshotAgentHistory(ctx, "add_node", "Added node '" + nodeTypeId + "' at (x: " + x + ", y: " + y + ")", compartmentUuid);
        // The location BEFORE the insert: insertNode fires the graph change
        // event synchronously, and the open compartment canvas reacts inside
        // that event by creating the node UI. A missing stored location makes
        // the canvas auto-place the UI at the graph editor cursor, and the
        // location write after the event fires nothing to correct it (the
        // field bug: the last node added rendered at the canvas origin).
        node.setNodeUILocationWithin(compartmentUuid != null ? compartmentUuid.toString() : "", new Point(x, y));
        graph.insertNode(node, compartmentUuid);
        String alias = graph.getAliasIdOf(node);
        ctx.getEventBus().publish(new NodeAddedEvent(ctx.getProjectId(), compartmentUuid != null ? compartmentUuid.toString() : null, alias, nodeTypeId, node.getName()));
        return alias;
    }

    /**
     * Removes a node from the graph and publishes the automation {@link NodeRemovedEvent}
     * only when the graph actually dropped the node: {@code graph.removeNode(node, true)}
     * returns silently without removing anything when the node's taxonomy behavior flags
     * forbid extraction ({@code TaxonomyView.behaviorFlags(info).canExtract()}, false for
     * the internal graph functions such as comments, wrappers, and groups). The refused
     * removal is surfaced as {@link IllegalStateException}, which the operation layer
     * reports as a failed dispatch, never as a false success with an event.
     *
     * @param ctx    the automation context
     * @param nodeId the node reference (alias id or UUID)
     * @throws IllegalArgumentException when no node matches the reference
     * @throws IllegalStateException    when the graph refused the removal
     */
    public static void removeNode(AutomationContext ctx, String nodeId) {
        JIPipeGraph graph = ctx.getGraph();
        if (graph == null) throw new IllegalStateException("No graph available");
        JIPipeGraphNode node = graph.findNode(nodeId);
        if (node == null) throw new IllegalArgumentException("Node not found: " + nodeId);
        snapshotAgentHistory(ctx, "remove_node", "Removed node '" + nodeId + "'", graph.getCompartmentUUIDOf(node));
        graph.removeNode(node, true);
        // graph.removeNode(node, true) bails out silently when the node's behavior
        // flags forbid extraction. Verify the removal before reporting success: a
        // refused removal must never publish NodeRemovedEvent.
        if (graph.findNode(nodeId) != null) {
            throw new IllegalStateException("Node '" + nodeId + "' was not removed");
        }
        ctx.getEventBus().publish(new NodeRemovedEvent(ctx.getProjectId(), nodeId));
    }

    /**
     * Adds a node through the tested placement protocol (the new add_node).
     * <p>
     * Note-kind node types (canvas notes and comment nodes, the validator's
     * note convention) validate only against other notes: a note may sit
     * under an algorithm node, and notes use their unexpanded rects (a
     * text-box canvas note's footprint is its declared grid-width/grid-height).
     * Their ledger target is {@code "note:"} plus the type id, the same
     * convention {@link #placeNote} uses, so a note tested through add_node
     * and one tested through create_note share freshness.
     * <p>
     * The tester phase ({@code commit: false}, the default) creates NOTHING:
     * it enforces the zoom gate, resolves the node's footprint (the layout
     * cache; a text-box canvas note declares its own), hard-rejects negative
     * coordinates (never clipped, never
     * auto-expanded), validates the candidate rect at the requested position
     * (for the near shape: at the spot the suggester resolved, which is
     * validator-free), computes the free-spot suggestion regardless of the
     * verdict, renders the placement capture when the capture flag is set and
     * a view access is registered, and marks the spot tested in the project's
     * validation ledger. The response carries the verdict, the position, the
     * footprint, the suggestion, and (when rendered) the capture.
     * <p>
     * The commit phase ({@code commit: true}) writes only a spot the ledger
     * holds as tested and non-stale: it re-validates immediately before the
     * write (the time-of-check to time-of-write gap), creates the node with
     * the same logic as {@link #addNode} at the tested spot, consumes the
     * ledger entry after the write, marks the project modified through the
     * view access (when one is registered), wires the optional
     * connect-from / connect-to connections after the write (they move
     * nothing; each wired connection is its own graph mutation and writes its
     * own history entry, so a commit with connections lands one
     * {@code Agent: add_node} entry plus one {@code Agent: add_connection}
     * entry per connection, each individually restorable: the same trail a
     * user leaves when placing a node and then connecting it), and publishes
     * the automation
     * {@link org.hkijena.jipipe.api.automation.events.GraphChangedEvent} so
     * the other tested spots go stale per the staleness rule. The placement
     * write itself emits no canvas graph-changed event: the creation events
     * fire through the graph's own add paths, exactly as in {@link #addNode}.
     * <p>
     * Error contract: every refusal throws ({@link IllegalArgumentException});
     * verdicts (free / collides) are normal tester responses.
     *
     * @param ctx           the automation context
     * @param compartmentId the compartment reference (UUID or alias); blank
     *                      adds the node without a compartment
     * @param nodeTypeId    the node type id to add
     * @param position      {@code {"x": int, "y": int}} (grid cells) or
     *                      {@code {"near": nodeId, "side": left|right|above|below}}
     * @param commit        false for the tester phase, true to write
     * @param capture       if the tester phase attaches the placement capture
     * @param connectFrom   node ids whose first output slot feeds the new
     *                      node's first input slot (commit only), or null
     * @param connectTo     node ids whose first input slot takes the new
     *                      node's first output slot (commit only), or null
     * @return the tester response, or the commit response (placed true, the
     * placed node's id, the next free-spot suggestion, the wired slot names)
     */
    public static ObjectNode placeNode(AutomationContext ctx, String compartmentId, String nodeTypeId,
                                       JsonNode position, boolean commit, boolean capture,
                                       List<String> connectFrom, List<String> connectTo) {
        JIPipeGraph graph = ctx.getGraph();
        if (graph == null) throw new IllegalStateException("No graph available");
        if (!JIPipe.getNodes().hasNodeInfoWithId(nodeTypeId)) {
            throw new IllegalArgumentException("Unknown node type: " + nodeTypeId);
        }
        JIPipeNodeInfo info = JIPipe.getNodes().getInfoById(nodeTypeId);
        UUID compartmentUUID = resolveCompartmentUUID(ctx, compartmentId);
        // The compartment key convention of the placement package: the UUID
        // string, the empty string for no compartment
        String compartmentKey = compartmentUUID != null ? compartmentUUID.toString() : "";
        // The zoom gate applies to the placement operation at call time: the
        // tester measures the grid, the commit writes it (both phases)
        PlacementGate.requireZoom100(compartmentKey);

        PlacementPosition requested = parsePlacementPosition(position);
        // The candidate's classification from the node type (the validator's
        // note convention: canvas notes and comment nodes are notes): add_node
        // can create note-kind types, and a note validates only against other
        // notes (a note may sit under an algorithm node)
        JIPipeGraphNode candidateTemplate = info.newInstance();
        boolean candidateIsNote = candidateTemplate instanceof JIPipeGraphCanvasNote
                || candidateTemplate instanceof JIPipeCommentNode;
        NodeFootprintCache footprintCache = new NodeFootprintCache();
        // The footprint: a text-box canvas note declares its own size (the
        // validator's note convention), everything else is measured by the
        // layout cache
        Dimension footprint;
        if (candidateTemplate instanceof JIPipeGraphCanvasNote canvasNote) {
            footprint = new Dimension(canvasNote.getGridWidth(), canvasNote.getGridHeight());
        } else {
            footprint = footprintCache.footprintOf(info);
        }
        // The ledger target: note kinds use the same "note:" prefix target
        // placeNote uses (the two doors share freshness), algorithm kinds the
        // bare type id
        String ledgerTarget = candidateIsNote ? "note:" + nodeTypeId : nodeTypeId;
        PlacementValidator validator = new PlacementValidator(footprintCache);
        PlacementSuggester suggester = new PlacementSuggester(footprintCache);
        PlacementLedgers.PlacementValidationLedger ledger =
                PlacementLedgers.forProject(ctx.getProjectId(), ctx.getEventBus());

        int finalX;
        int finalY;
        PlacementSuggester.Suggestion suggestion;
        if (requested.isNear()) {
            // The near shape resolves its spot through the suggester (a
            // validator-free spot), so the requested spot IS the resolved one
            suggestion = suggester.suggest(graph, compartmentUUID,
                    new GridRect(0, 0, footprint.width, footprint.height), requested.near(), requested.side());
            finalX = suggestion.pos().x();
            finalY = suggestion.pos().y();
            if (finalX < 0 || finalY < 0) {
                throw new IllegalArgumentException("Placement refused: the free spot near '" + requested.near()
                        + "' is at negative coordinates (x: " + finalX + ", y: " + finalY
                        + "). Call expand_canvas first to make room, then retry the placement");
            }
        } else {
            // Negative coordinates are hard-rejected: never clipped, never
            // auto-expanded (the canvas-space rule)
            if (requested.x() < 0 || requested.y() < 0) {
                throw new IllegalArgumentException("Placement refused: negative coordinates (x: " + requested.x()
                        + ", y: " + requested.y() + ") are hard-rejected. Call expand_canvas first to make room,"
                        + " then retry the placement");
            }
            finalX = requested.x();
            finalY = requested.y();
            // The suggestion is computed for the tested footprint regardless
            // of the verdict (no near reference: the content edge)
            suggestion = suggester.suggest(graph, compartmentUUID,
                    new GridRect(0, 0, footprint.width, footprint.height), null, null);
        }
        GridRect candidate = new GridRect(finalX, finalY, footprint.width, footprint.height);

        if (!commit) {
            PlacementValidator.Verdict verdict = validator.validate(graph, compartmentUUID, candidate, candidateIsNote);
            ObjectNode response = placementBaseResponse(verdict.free() ? "free" : "collides",
                    finalX, finalY, footprint);
            if (!verdict.free()) {
                ArrayNode occupants = response.putArray("occupants");
                for (PlacementValidator.Occupant occupant : verdict.occupants()) {
                    ObjectNode entry = occupants.addObject();
                    entry.put("nodeId", occupant.nodeId());
                    putGridRect(entry.putObject("rect"), occupant.rect());
                }
            }
            ObjectNode suggestionNode = response.putObject("suggestion");
            suggestionNode.put("x", suggestion.pos().x());
            suggestionNode.put("y", suggestion.pos().y());
            suggestionNode.put("reason", suggestion.reason());
            if (capture && PlacementViews.get() != null) {
                response.set("capture", PlacementCapture.render(ctx.getProjectId(), compartmentKey,
                        candidate, null));
            }
            ledger.markTested(compartmentKey, ledgerTarget, finalX, finalY);
            return response;
        }

        // The commit: only a tested, non-stale spot may be written
        if (!ledger.isFresh(compartmentKey, ledgerTarget, finalX, finalY)) {
            throw new IllegalArgumentException("Placement refused: the position (x: " + finalX + ", y: " + finalY
                    + ") was not tested before: validate the position first (call without commit),"
                    + " then commit the same position");
        }
        // Re-validation closes the time-of-check to time-of-write gap
        PlacementValidator.Verdict verdict = validator.validate(graph, compartmentUUID, candidate, candidateIsNote);
        if (!verdict.free()) {
            throw new IllegalArgumentException("Placement refused: the tested position (x: " + finalX
                    + ", y: " + finalY + ") collides now: " + describeOccupants(verdict.occupants())
                    + ". Validate again (call without commit) and pick a free spot");
        }
        // The write: the existing addNode creation logic (instance, insert,
        // stored location, NodeAddedEvent)
        String alias = addNode(ctx, compartmentId, nodeTypeId, finalX, finalY);
        // The entry is consumed AFTER the write: a second commit at the same
        // spot is refused until the spot is tested again
        ledger.consume(compartmentKey, ledgerTarget, finalX, finalY);
        PlacementViewAccess access = PlacementViews.get();
        if (access != null) {
            access.markProjectModified(compartmentKey);
        }
        List<String> connected = connectPlacedNode(ctx, nodeTypeId, alias, connectFrom, connectTo);
        // The placement write invalidates the OTHER tested spots: the ledger
        // stales the project's entries on this event (the entry of this spot
        // was consumed above; connections move nothing and publish no event)
        ctx.getEventBus().publish(new GraphChangedEvent(ctx.getProjectId()));

        ObjectNode response = placementBaseResponse("free", finalX, finalY, footprint);
        // The commit's suggestion is computed AFTER the write: the next free
        // spot for another node of this type (never the just-written spot)
        PlacementSuggester.Suggestion nextSuggestion = suggester.suggest(graph, compartmentUUID,
                new GridRect(0, 0, footprint.width, footprint.height), null, null);
        ObjectNode suggestionNode = response.putObject("suggestion");
        suggestionNode.put("x", nextSuggestion.pos().x());
        suggestionNode.put("y", nextSuggestion.pos().y());
        suggestionNode.put("reason", nextSuggestion.reason());
        response.put("placed", true);
        response.put("nodeId", alias);
        if (!connected.isEmpty()) {
            ArrayNode connectedNode = response.putArray("connected");
            connected.forEach(connectedNode::add);
        }
        return response;
    }

    /**
     * The parsed position parameter of the placement protocol: the explicit
     * {@code {x, y}} spot or the {@code {near, side}} reference.
     */
    private record PlacementPosition(Integer x, Integer y, String near, String side) {

        /**
         * Returns if this is the near shape.
         */
        boolean isNear() {
            return near != null;
        }
    }

    /**
     * Parses a placement position node: {@code {"x": int, "y": int}} or
     * {@code {"near": nodeId, "side": ...}} (the side optional; unknown side
     * values are ignored by the suggester). Anything else is refused: the
     * tester cannot test a spot that is neither named explicitly nor by
     * reference.
     */
    private static PlacementPosition parsePlacementPosition(JsonNode position) {
        if (position == null || position.isNull() || !position.isObject()) {
            throw new IllegalArgumentException("position is required and must be an object:"
                    + " {\"x\": int, \"y\": int} (grid cells) or {\"near\": nodeId,"
                    + " \"side\": \"left\"|\"right\"|\"above\"|\"below\"}");
        }
        boolean hasX = position.hasNonNull("x");
        boolean hasY = position.hasNonNull("y");
        boolean hasNear = position.hasNonNull("near");
        if (hasX || hasY) {
            if (hasNear) {
                throw new IllegalArgumentException("position carries both coordinates and \"near\":"
                        + " use one shape, either {\"x\": int, \"y\": int} or {\"near\": nodeId, \"side\": ...}");
            }
            JsonNode x = position.get("x");
            JsonNode y = position.get("y");
            if (!hasX || !hasY || !x.isIntegralNumber() || !x.canConvertToInt()
                    || !y.isIntegralNumber() || !y.canConvertToInt()) {
                throw new IllegalArgumentException("position {\"x\", \"y\"} needs both x and y as whole grid"
                        + " cell integers, got: " + position);
            }
            return new PlacementPosition(x.asInt(), y.asInt(), null, null);
        }
        if (!hasNear) {
            throw new IllegalArgumentException("position must carry either \"x\" and \"y\" (whole grid cell"
                    + " integers) or \"near\" (a node id) with an optional \"side\", got: " + position);
        }
        JsonNode near = position.get("near");
        if (near.asText().isBlank()) {
            throw new IllegalArgumentException("position \"near\" must be a node id, got: " + position);
        }
        JsonNode side = position.get("side");
        return new PlacementPosition(null, null, near.asText(),
                side != null && side.isTextual() ? side.asText() : null);
    }

    /**
     * Builds the shared placement response keys: status, position (requested
     * and final are the same whole-cell spot for adds, rounded false), and
     * the footprint.
     */
    private static ObjectNode placementBaseResponse(String status, int finalX, int finalY, Dimension footprint) {
        ObjectNode response = mapper.createObjectNode();
        response.put("status", status);
        ObjectNode positionNode = response.putObject("position");
        ObjectNode requestedNode = positionNode.putObject("requested");
        requestedNode.put("x", finalX);
        requestedNode.put("y", finalY);
        ObjectNode finalNode = positionNode.putObject("final");
        finalNode.put("x", finalX);
        finalNode.put("y", finalY);
        positionNode.put("rounded", false);
        ObjectNode footprintNode = response.putObject("footprint");
        footprintNode.put("width", footprint.width);
        footprintNode.put("height", footprint.height);
        return response;
    }

    /**
     * Writes one grid rect into the given object (x, y, width, height).
     */
    private static void putGridRect(ObjectNode target, GridRect rect) {
        target.put("x", rect.x());
        target.put("y", rect.y());
        target.put("width", rect.width());
        target.put("height", rect.height());
    }

    /**
     * Renders the occupants of a collision as human-readable text (the
     * commit-time refusal message).
     */
    private static String describeOccupants(List<PlacementValidator.Occupant> occupants) {
        StringJoiner joiner = new StringJoiner("; ");
        for (PlacementValidator.Occupant occupant : occupants) {
            GridRect rect = occupant.rect();
            joiner.add(occupant.nodeId() + " (x: " + rect.x() + ", y: " + rect.y()
                    + ", width: " + rect.width() + ", height: " + rect.height() + ")");
        }
        return joiner.toString();
    }

    /**
     * Wires the optional connections of a committed add AFTER the write,
     * through the same connect logic the add_connection operation uses:
     * connect-from connects each source's first output slot into the new
     * node's first input slot; connect-to connects the new node's first
     * output slot into each target's first input slot. A missing node or a
     * node without a slot on its side refuses the call (thrown), leaving the
     * placed node in the graph.
     *
     * @param ctx         the automation context
     * @param nodeTypeId  the placed node's type id (for error messages)
     * @param alias       the placed node's alias id
     * @param connectFrom the connect-from node ids, or null
     * @param connectTo   the connect-to node ids, or null
     * @return the wired slot names of the new node (input slot names from
     * connect-from, then the output slot name from connect-to)
     */
    private static List<String> connectPlacedNode(AutomationContext ctx, String nodeTypeId, String alias,
                                                  List<String> connectFrom, List<String> connectTo) {
        List<String> connected = new ArrayList<>();
        if ((connectFrom == null || connectFrom.isEmpty()) && (connectTo == null || connectTo.isEmpty())) {
            return connected;
        }
        JIPipeGraph graph = ctx.getGraph();
        JIPipeGraphNode node = graph.findNode(alias);
        if (node == null) {
            throw new IllegalStateException("The placed node " + alias + " (" + nodeTypeId
                    + ") is not in the graph");
        }
        if (connectFrom != null) {
            for (String sourceId : connectFrom) {
                JIPipeGraphNode source = graph.findNode(sourceId);
                if (source == null) throw new IllegalArgumentException("connect-from node not found: " + sourceId);
                requirePlacementSlot(source, true, sourceId);
                requirePlacementSlot(node, false, alias);
                String sourceSlot = source.getOutputSlots().get(0).getName();
                String targetSlot = node.getInputSlots().get(0).getName();
                addConnection(ctx, sourceId, sourceSlot, alias, targetSlot);
                connected.add(targetSlot);
            }
        }
        if (connectTo != null) {
            for (String targetId : connectTo) {
                JIPipeGraphNode target = graph.findNode(targetId);
                if (target == null) throw new IllegalArgumentException("connect-to node not found: " + targetId);
                requirePlacementSlot(node, true, alias);
                requirePlacementSlot(target, false, targetId);
                String sourceSlot = node.getOutputSlots().get(0).getName();
                String targetSlot = target.getInputSlots().get(0).getName();
                addConnection(ctx, alias, sourceSlot, targetId, targetSlot);
                connected.add(sourceSlot);
            }
        }
        return connected;
    }

    /**
     * Refuses a placement connection when the node has no first slot on its
     * side of the wiring.
     */
    private static void requirePlacementSlot(JIPipeGraphNode node, boolean output, String nodeId) {
        boolean hasSlot = output ? !node.getOutputSlots().isEmpty() : !node.getInputSlots().isEmpty();
        if (!hasSlot) {
            throw new IllegalArgumentException("Node " + nodeId + " has no " + (output ? "output" : "input")
                    + " slot, so the placed node cannot be wired on its " + (output ? "output" : "input")
                    + " side");
        }
    }

    /**
     * Moves a node to a grid position by writing its stored location, the same
     * write the arrange_nodes operation applies per node. The previous location
     * is read before the write and reported as an object with x and y, or as
     * JSON null when the node had no stored location. Works on any node,
     * including canvas notes; no overlap checks are applied.
     *
     * @param ctx    the automation context
     * @param nodeId the node id (alias id or UUID)
     * @param x      the canvas column in grid cells (1 cell = 25 px)
     * @param y      the canvas row in grid cells (1 cell = 25 px)
     * @return the response object with node (the alias), uuid, compartment
     * (JSON null for a compartment-less node), x, y, and previous
     */
    public static ObjectNode moveNode(AutomationContext ctx, String nodeId, int x, int y) {
        JIPipeGraph graph = ctx.getGraph();
        if (graph == null) throw new IllegalStateException("No graph available");
        JIPipeGraphNode node = graph.findNode(nodeId);
        if (node == null) return mapper.createObjectNode().put("error", "Node not found: " + nodeId);
        UUID compartmentUuid = graph.getCompartmentUUIDOf(node);
        Point previous = node.getNodeUILocationWithin(StringUtils.nullToEmpty(compartmentUuid));
        snapshotAgentHistory(ctx, "move_node", "Moved node '" + nodeId + "' to (x: " + x + ", y: " + y + ")", compartmentUuid);
        node.setNodeUILocationWithin(compartmentUuid, new Point(x, y));
        // The graph change event is the ONLY way an open canvas learns the
        // new position (its onGraphChanged re-reads the stored locations of
        // every node UI): without it the view stays stale until the user
        // re-opens the compartment. The drag path does not need it (the
        // canvas repaints itself), the remote write does.
        graph.getGraphChangedEventEmitter().emit(new JIPipeGraph.GraphChangedEvent(graph));
        ObjectNode data = mapper.createObjectNode();
        data.put("node", graph.getAliasIdOf(node));
        UUID uuid = graph.getUUIDOf(node);
        data.put("uuid", uuid != null ? uuid.toString() : null);
        data.put("compartment", compartmentUuid != null ? compartmentUuid.toString() : null);
        data.put("x", x);
        data.put("y", y);
        if (previous != null) {
            ObjectNode previousObject = data.putObject("previous");
            previousObject.put("x", previous.x);
            previousObject.put("y", previous.y);
        } else {
            data.putNull("previous");
        }
        return data;
    }

    /**
     * Moves an existing node through the tested placement protocol (the new
     * move_node). The protocol is the one of {@link #placeNode}: the tester
     * phase (commit false) moves NOTHING, the commit phase writes only a
     * tested, non-stale spot. The differences to an add: the target is an
     * existing node (the ledger target is the node's canonical id, so the
     * tester and the commit meet in the same entry even for different
     * reference styles), the compartment is the node's own (no compartment
     * parameter), the footprint is the footprint of the moved node's type (a
     * text-box canvas note declares its own size), the response additionally
     * carries current (the node's stored position before the move, JSON null
     * when it has none, the same convention as the legacy move response's
     * previous), and the capture carries BOTH outlines: the proposed rect at
     * the tested spot and the node's current rect (the capture omits the
     * current outline when the tested spot equals the current position). The
     * moved node does not block itself: its current rect is vacated by the
     * move, so a move that only overlaps the node's own present footprint is
     * free.
     * <p>
     * The tester phase ({@code commit: false}) enforces the zoom gate,
     * refuses a missing node, resolves the footprint, hard-rejects negative
     * coordinates (never clipped, never auto-expanded), validates the
     * candidate rect at the requested position (for the near shape: at the
     * spot the suggester resolved, which is validator-free), computes the
     * free-spot suggestion regardless of the verdict, renders the placement
     * capture when the capture flag is set and a view access is registered,
     * and marks the spot tested in the project's validation ledger. The
     * response carries the verdict, the position, the footprint, the current
     * position, the suggestion, and (when rendered) the capture.
     * <p>
     * The commit phase ({@code commit: true}) refuses an untested spot, and
     * otherwise re-validates immediately before the write (the time-of-check
     * to time-of-write gap), moves the node through the existing
     * {@link #moveNode} logic (which emits exactly ONE canvas
     * {@link org.hkijena.jipipe.api.nodes.JIPipeGraph.GraphChangedEvent}
     * after the write: the canvas applies stored positions only in its
     * graph-changed handler), consumes the ledger entry after the write,
     * marks the project modified through the view access (when one is
     * registered), and publishes the automation
     * {@link org.hkijena.jipipe.api.automation.events.GraphChangedEvent} so
     * the other tested spots go stale per the staleness rule.
     * <p>
     * Error contract: every refusal throws ({@link IllegalArgumentException});
     * verdicts (free / collides) are normal tester responses.
     *
     * @param ctx      the automation context
     * @param nodeId   the node id (alias id or UUID)
     * @param position {@code {"x": int, "y": int}} (grid cells) or
     *                 {@code {"near": nodeId, "side": left|right|above|below}}
     * @param commit   false for the tester phase, true to write
     * @param capture  if the tester phase attaches the placement capture
     * @return the tester response, or the commit response (placed true, the
     * moved node's id, the next free-spot suggestion)
     */
    public static ObjectNode relocateNode(AutomationContext ctx, String nodeId, JsonNode position,
                                          boolean commit, boolean capture) {
        JIPipeGraph graph = ctx.getGraph();
        if (graph == null) throw new IllegalStateException("No graph available");
        JIPipeGraphNode node = graph.findNode(nodeId);
        if (node == null) throw new IllegalArgumentException("Node not found: " + nodeId);
        UUID compartmentUUID = graph.getCompartmentUUIDOf(node);
        // The compartment key convention of the placement package: the UUID
        // string, the empty string for no compartment
        String compartmentKey = compartmentUUID != null ? compartmentUUID.toString() : "";
        // The zoom gate applies to the move operation at call time: the
        // tester measures the grid, the commit writes it (both phases)
        PlacementGate.requireZoom100(compartmentKey);
        // The ledger target is the node's canonical id (the alias, the UUID
        // string as fallback): the same convention the validator's occupant
        // ids use, so a tester call with the UUID and a commit with the alias
        // meet in the same ledger entry
        String alias = graph.getAliasIdOf(node);
        String targetId = alias != null ? alias : String.valueOf(graph.getUUIDOf(node));

        PlacementPosition requested = parsePlacementPosition(position);
        NodeFootprintCache footprintCache = new NodeFootprintCache();
        // The footprint of the MOVED node's type: a text-box canvas note
        // declares its own size (the validator's note convention), everything
        // else is measured by the layout cache
        Dimension footprint;
        if (node instanceof JIPipeGraphCanvasNote canvasNote) {
            footprint = new Dimension(canvasNote.getGridWidth(), canvasNote.getGridHeight());
        } else {
            footprint = footprintCache.footprintOf(node.getInfo());
        }
        // The note distinction of the validator: canvas notes and comment
        // nodes are notes (a note candidate is blocked only by other notes)
        boolean candidateIsNote = node instanceof JIPipeGraphCanvasNote || node instanceof JIPipeCommentNode;
        PlacementValidator validator = new PlacementValidator(footprintCache);
        PlacementSuggester suggester = new PlacementSuggester(footprintCache);
        PlacementLedgers.PlacementValidationLedger ledger =
                PlacementLedgers.forProject(ctx.getProjectId(), ctx.getEventBus());

        // The node's current stored position and its rect (the capture's
        // current outline); a node without a stored location has no current
        // rect, so the capture carries the proposed outline only
        Point current = node.getNodeUILocationWithin(compartmentKey);
        GridRect currentRect = current != null
                ? new GridRect(current.x, current.y, footprint.width, footprint.height) : null;

        int finalX;
        int finalY;
        PlacementSuggester.Suggestion suggestion;
        if (requested.isNear()) {
            // The near shape resolves its spot through the suggester (a
            // validator-free spot), so the requested spot IS the resolved one
            suggestion = suggester.suggest(graph, compartmentUUID,
                    new GridRect(0, 0, footprint.width, footprint.height), requested.near(), requested.side());
            finalX = suggestion.pos().x();
            finalY = suggestion.pos().y();
            if (finalX < 0 || finalY < 0) {
                throw new IllegalArgumentException("Placement refused: the free spot near '" + requested.near()
                        + "' is at negative coordinates (x: " + finalX + ", y: " + finalY
                        + "). Call expand_canvas first to make room, then retry the placement");
            }
        } else {
            // Negative coordinates are hard-rejected: never clipped, never
            // auto-expanded (the canvas-space rule)
            if (requested.x() < 0 || requested.y() < 0) {
                throw new IllegalArgumentException("Placement refused: negative coordinates (x: " + requested.x()
                        + ", y: " + requested.y() + ") are hard-rejected. Call expand_canvas first to make room,"
                        + " then retry the placement");
            }
            finalX = requested.x();
            finalY = requested.y();
            // The suggestion is computed for the tested footprint regardless
            // of the verdict (no near reference: the content edge)
            suggestion = suggester.suggest(graph, compartmentUUID,
                    new GridRect(0, 0, footprint.width, footprint.height), null, null);
        }
        GridRect candidate = new GridRect(finalX, finalY, footprint.width, footprint.height);

        if (!commit) {
            PlacementValidator.Verdict verdict = moveVerdict(validator, graph, compartmentUUID, candidate,
                    candidateIsNote, targetId);
            ObjectNode response = placementBaseResponse(verdict.free() ? "free" : "collides",
                    finalX, finalY, footprint);
            if (!verdict.free()) {
                ArrayNode occupants = response.putArray("occupants");
                for (PlacementValidator.Occupant occupant : verdict.occupants()) {
                    ObjectNode entry = occupants.addObject();
                    entry.put("nodeId", occupant.nodeId());
                    putGridRect(entry.putObject("rect"), occupant.rect());
                }
            }
            ObjectNode suggestionNode = response.putObject("suggestion");
            suggestionNode.put("x", suggestion.pos().x());
            suggestionNode.put("y", suggestion.pos().y());
            suggestionNode.put("reason", suggestion.reason());
            putCurrentPosition(response, current);
            if (capture && PlacementViews.get() != null) {
                response.set("capture", PlacementCapture.render(ctx.getProjectId(), compartmentKey,
                        candidate, currentRect));
            }
            ledger.markTested(compartmentKey, targetId, finalX, finalY);
            return response;
        }

        // The commit: only a tested, non-stale spot may be written
        if (!ledger.isFresh(compartmentKey, targetId, finalX, finalY)) {
            throw new IllegalArgumentException("Placement refused: the position (x: " + finalX + ", y: " + finalY
                    + ") was not tested before: validate the position first (call without commit),"
                    + " then commit the same position");
        }
        // Re-validation closes the time-of-check to time-of-write gap (the
        // node is still at its old position, so the moved node itself is
        // excluded here the same way)
        PlacementValidator.Verdict verdict = moveVerdict(validator, graph, compartmentUUID, candidate,
                candidateIsNote, targetId);
        if (!verdict.free()) {
            throw new IllegalArgumentException("Placement refused: the tested position (x: " + finalX
                    + ", y: " + finalY + ") collides now: " + describeOccupants(verdict.occupants())
                    + ". Validate again (call without commit) and pick a free spot");
        }
        // The write: the existing moveNode logic (the stored location write
        // and the exactly ONE canvas graph-changed event an open canvas
        // needs to apply the new position)
        moveNode(ctx, nodeId, finalX, finalY);
        // The entry is consumed AFTER the write: a second commit at the same
        // spot is refused until the spot is tested again
        ledger.consume(compartmentKey, targetId, finalX, finalY);
        PlacementViewAccess access = PlacementViews.get();
        if (access != null) {
            access.markProjectModified(compartmentKey);
        }
        // The move invalidates the OTHER tested spots: the ledger stales the
        // project's entries on this event (the entry of this spot was
        // consumed above)
        ctx.getEventBus().publish(new GraphChangedEvent(ctx.getProjectId()));

        ObjectNode response = placementBaseResponse("free", finalX, finalY, footprint);
        // The commit's suggestion is computed AFTER the write: the next free
        // spot for the moved node's type (never the just-written spot)
        PlacementSuggester.Suggestion nextSuggestion = suggester.suggest(graph, compartmentUUID,
                new GridRect(0, 0, footprint.width, footprint.height), null, null);
        ObjectNode suggestionNode = response.putObject("suggestion");
        suggestionNode.put("x", nextSuggestion.pos().x());
        suggestionNode.put("y", nextSuggestion.pos().y());
        suggestionNode.put("reason", nextSuggestion.reason());
        putCurrentPosition(response, current);
        response.put("placed", true);
        response.put("nodeId", targetId);
        return response;
    }

    /**
     * Validates a move candidate: the same verdict an add would get, except
     * the moved node does not block itself (its current rect is vacated by
     * the move), so an occupant entry for the moved node's own id is dropped
     * before the verdict is computed. The occupant ids follow the validator's
     * id convention, which the caller passes in as the ledger target.
     */
    private static PlacementValidator.Verdict moveVerdict(PlacementValidator validator, JIPipeGraph graph,
                                                          UUID compartmentUUID, GridRect candidate,
                                                          boolean candidateIsNote, String movedNodeId) {
        PlacementValidator.Verdict verdict = validator.validate(graph, compartmentUUID, candidate, candidateIsNote);
        if (verdict.free()) {
            return verdict;
        }
        List<PlacementValidator.Occupant> others = verdict.occupants().stream()
                .filter(occupant -> !movedNodeId.equals(occupant.nodeId()))
                .toList();
        return new PlacementValidator.Verdict(others.isEmpty(), others);
    }

    /**
     * Writes the current stored position of a moved node into the response
     * (JSON null when the node has no stored location, the same convention
     * as the legacy move response's previous).
     */
    private static void putCurrentPosition(ObjectNode response, Point current) {
        if (current != null) {
            ObjectNode currentObject = response.putObject("current");
            currentObject.put("x", current.x);
            currentObject.put("y", current.y);
        } else {
            response.putNull("current");
        }
    }

    /**
     * Creates a canvas note in one call: a text box (kind "text-box", configured via
     * title, content, size, and position) or a comment (kind "comment", the title is
     * the node name). The compartment is resolved by UUID, alias, or display name via
     * {@link #findCompartment} (the same resolver the newer operations use through
     * {@code AutomationOperationUtils.findCompartment}) and is REQUIRED: a blank or
     * unresolved reference returns the error envelope instead of add_node's silent
     * compartment-less fallback. The parameters are applied to the node BEFORE it is
     * inserted, the node is placed at the stored grid location, and exactly ONE
     * {@link org.hkijena.jipipe.api.automation.events.NodeAddedEvent} carrying the
     * node's final name (the text-box title, respectively the comment node name) is
     * published after the placement - the same flow as {@link #addNode}.
     *
     * @param ctx            the automation context
     * @param compartmentRef the compartment UUID, alias, or display name (required)
     * @param kind           "text-box" or "comment"
     * @param title          the note title (null keeps the default: "Text box" for a text box, "Comment" for a comment)
     * @param content        the text-box content (null keeps the empty default; not valid for a comment)
     * @param x              the canvas column in grid cells (1 cell = 25 px)
     * @param y              the canvas row in grid cells (1 cell = 25 px)
     * @param width          the text-box width in grid cells (null keeps the default 4; not valid for a comment)
     * @param height         the text-box height in grid cells (null keeps the default 3; not valid for a comment)
     * @return the response object with nodeId (the alias), uuid, kind, title, x, y, and
     * for a text box also width and height, or an error envelope ("error" key) for an
     * unresolvable compartment, an unknown kind, or a text-box-only parameter on a comment
     */
    public static ObjectNode createNote(AutomationContext ctx, String compartmentRef, String kind, String title,
                                        String content, int x, int y, Integer width, Integer height) {
        JIPipeProject project = ctx.getProject();
        JIPipeProjectCompartment compartment = findCompartment(project, compartmentRef);
        if (compartment == null) {
            return mapper.createObjectNode().put("error", "Compartment not found: " + compartmentRef);
        }
        boolean textBox = "text-box".equals(kind);
        boolean comment = "comment".equals(kind);
        if (!textBox && !comment) {
            return mapper.createObjectNode().put("error", "Unknown kind: " + kind + " (supported: text-box, comment)");
        }
        if (comment) {
            // Fail fast instead of silently ignoring text-box-only parameters
            if (content != null) {
                return mapper.createObjectNode().put("error", "content is only supported for kind text-box");
            }
            if (width != null) {
                return mapper.createObjectNode().put("error", "width is only supported for kind text-box");
            }
            if (height != null) {
                return mapper.createObjectNode().put("error", "height is only supported for kind text-box");
            }
        }
        JIPipeGraph graph = ctx.getGraph();
        if (graph == null) throw new IllegalStateException("No graph available");
        String nodeTypeId = textBox ? "graph-annotation-text-box" : "jipipe:comment";
        JIPipeNodeInfo info = JIPipe.getNodes().getInfoById(nodeTypeId);
        if (info == null) {
            return mapper.createObjectNode().put("error", "Node type not registered: " + nodeTypeId);
        }
        JIPipeGraphNode node = info.newInstance();
        String finalName;
        if (textBox) {
            DefaultTextBoxGraphCanvasNote textBoxNote = (DefaultTextBoxGraphCanvasNote) node;
            if (title != null) textBoxNote.setTextTitle(title);
            if (content != null) textBoxNote.setTextContent(content);
            JIPipeGraphCanvasNote canvasNote = (JIPipeGraphCanvasNote) node;
            if (width != null) canvasNote.setGridWidth(width);
            if (height != null) canvasNote.setGridHeight(height);
            // The name that matters for a text box is its title, so the event and
            // the response carry the final text title
            finalName = textBoxNote.getTextTitle();
        } else {
            if (title != null) node.setCustomName(title);
            finalName = node.getName();
        }
        UUID compartmentUuid = compartment.getProjectCompartmentUUID();
        snapshotAgentHistory(ctx, "create_note", "Created note '" + kind + "' at (x: " + x + ", y: " + y + ")", compartmentUuid);
        // The location BEFORE the insert: the same canvas race contract as
        // addNode (the canvas creates the note UI inside the synchronous
        // graph change event and needs the stored location to exist)
        node.setNodeUILocationWithin(compartmentUuid.toString(), new Point(x, y));
        graph.insertNode(node, compartmentUuid);
        String alias = graph.getAliasIdOf(node);
        UUID uuid = graph.getUUIDOf(node);
        ctx.getEventBus().publish(new NodeAddedEvent(ctx.getProjectId(), compartmentUuid.toString(), alias, nodeTypeId, finalName));
        ObjectNode data = mapper.createObjectNode();
        data.put("nodeId", alias);
        data.put("uuid", uuid != null ? uuid.toString() : null);
        data.put("kind", kind);
        data.put("title", finalName);
        data.put("x", x);
        data.put("y", y);
        if (textBox) {
            JIPipeGraphCanvasNote canvasNote = (JIPipeGraphCanvasNote) node;
            data.put("width", canvasNote.getGridWidth());
            data.put("height", canvasNote.getGridHeight());
        }
        return data;
    }

    /**
     * Creates a canvas note through the tested placement protocol (the new
     * create_note). The protocol is the one of {@link #placeNode}, with the
     * note differences: the footprint is the note's own (a text box declares
     * its grid-width/grid-height, with the create_note defaults when absent; a
     * comment is measured by the layout cache), the candidate is validated as
     * a note (only OTHER notes block: a note may sit under an algorithm node,
     * and notes use their unexpanded rects), the suggestion is always the
     * content-edge fallback (notes have no connection neighbors, so the
     * {@code near} shape of add_node and move_node is refused), and the
     * capture carries the proposed outline only (a created note has no current
     * rect).
     * <p>
     * The ledger target is {@code "note:"} plus the note's type id
     * ({@code "note:graph-annotation-text-box"} for a text box,
     * {@code "note:jipipe:comment"} for a comment): a stable string literal,
     * so the tester and the commit meet in the same entry and the entry stays
     * readable in logs. The zoom gate applies to both phases; negative
     * coordinates are hard-rejected.
     * <p>
     * The tester phase ({@code commit: false}) creates NOTHING. The commit
     * phase ({@code commit: true}) refuses an untested spot, re-validates
     * immediately before the write (the time-of-check to time-of-write gap),
     * creates the note through the existing {@link #createNote} logic (instance,
     * parameters, insert, stored location, NodeAddedEvent), consumes the ledger
     * entry after the write, marks the project modified through the view access
     * (when one is registered), and publishes the automation
     * {@link org.hkijena.jipipe.api.automation.events.GraphChangedEvent} so the
     * other tested spots go stale per the staleness rule.
     * <p>
     * Error contract: every refusal throws ({@link IllegalArgumentException});
     * verdicts (free / collides) are normal tester responses.
     *
     * @param ctx            the automation context
     * @param compartmentRef the compartment UUID, alias, or display name (required)
     * @param noteParams     the note fields: {@code kind} ("text-box" default or
     *                       "comment"), {@code title}, {@code content},
     *                       {@code width}, {@code height} (the last three
     *                       text-box only), and {@code position} ({@code {"x":
     *                       int, "y": int}} grid cells)
     * @param commit         false for the tester phase, true to write
     * @param capture        if the tester phase attaches the placement capture
     * @return the tester response, or the commit response (placed true, the
     * created note's id)
     */
    public static ObjectNode placeNote(AutomationContext ctx, String compartmentRef, JsonNode noteParams,
                                       boolean commit, boolean capture) {
        JIPipeProject project = ctx.getProject();
        if (project == null) throw new IllegalStateException("No project available");
        JIPipeProjectCompartment compartment = requireCompartment(project, compartmentRef);
        UUID compartmentUUID = compartment.getProjectCompartmentUUID();
        // The compartment key convention of the placement package: the UUID string
        String compartmentKey = compartmentUUID.toString();
        // The note fields (the create_note schema keys): the absent-vs-present
        // distinction decides the text-box-only refusals and the declared defaults
        String kind = noteParams != null && noteParams.hasNonNull("kind") ? noteParams.get("kind").asText() : "text-box";
        boolean textBox = "text-box".equals(kind);
        boolean comment = "comment".equals(kind);
        if (!textBox && !comment) {
            throw new IllegalArgumentException("Unknown kind: " + kind + " (supported: text-box, comment)");
        }
        String title = textValueOrNull(noteParams, "title");
        String content = textValueOrNull(noteParams, "content");
        Integer width = intValueOrNull(noteParams, "width");
        Integer height = intValueOrNull(noteParams, "height");
        if (comment) {
            // Fail fast instead of silently ignoring text-box-only parameters
            if (content != null) {
                throw new IllegalArgumentException("content is only supported for kind text-box");
            }
            if (width != null) {
                throw new IllegalArgumentException("width is only supported for kind text-box");
            }
            if (height != null) {
                throw new IllegalArgumentException("height is only supported for kind text-box");
            }
        }
        JIPipeGraph graph = ctx.getGraph();
        if (graph == null) throw new IllegalStateException("No graph available");
        String nodeTypeId = textBox ? "graph-annotation-text-box" : "jipipe:comment";
        JIPipeNodeInfo info = JIPipe.getNodes().getInfoById(nodeTypeId);
        if (info == null) {
            throw new IllegalArgumentException("Node type not registered: " + nodeTypeId);
        }
        // The zoom gate applies to the note placement at call time: the tester
        // measures the grid, the commit writes it (both phases)
        PlacementGate.requireZoom100(compartmentKey);

        PlacementPosition requested = parsePlacementPosition(noteParams == null ? null : noteParams.get("position"));
        if (requested.isNear()) {
            // Notes have no connection neighbors: the near shape is the
            // add/move protocol's, not the note protocol's
            throw new IllegalArgumentException("position \"near\" is not supported for notes: a note has no"
                    + " connection neighbors. Use {\"x\": int, \"y\": int} (grid cells)");
        }
        // Negative coordinates are hard-rejected: never clipped, never
        // auto-expanded (the canvas-space rule)
        if (requested.x() < 0 || requested.y() < 0) {
            throw new IllegalArgumentException("Placement refused: negative coordinates (x: " + requested.x()
                    + ", y: " + requested.y() + ") are hard-rejected. Call expand_canvas first to make room,"
                    + " then retry the placement");
        }
        int finalX = requested.x();
        int finalY = requested.y();
        Dimension footprint = noteFootprint(textBox, info, width, height);
        GridRect candidate = new GridRect(finalX, finalY, footprint.width, footprint.height);
        // The ledger target: "note:" plus the note's type id (a stable string
        // literal, documented in the method Javadoc)
        String ledgerTarget = "note:" + nodeTypeId;

        NodeFootprintCache footprintCache = new NodeFootprintCache();
        PlacementValidator validator = new PlacementValidator(footprintCache);
        PlacementSuggester suggester = new PlacementSuggester(footprintCache);
        PlacementLedgers.PlacementValidationLedger ledger =
                PlacementLedgers.forProject(ctx.getProjectId(), ctx.getEventBus());

        // The note distinction of the validator: only other notes block a note
        // candidate (notes may sit under algorithm nodes; unexpanded rects)
        PlacementValidator.Verdict verdict = validator.validate(graph, compartmentUUID, candidate, true);

        if (!commit) {
            ObjectNode response = placementBaseResponse(verdict.free() ? "free" : "collides",
                    finalX, finalY, footprint);
            if (!verdict.free()) {
                ArrayNode occupants = response.putArray("occupants");
                for (PlacementValidator.Occupant occupant : verdict.occupants()) {
                    ObjectNode entry = occupants.addObject();
                    entry.put("nodeId", occupant.nodeId());
                    putGridRect(entry.putObject("rect"), occupant.rect());
                }
            }
            // Notes have no connection neighbors: the suggestion is always the
            // content-edge fallback (no near reference)
            PlacementSuggester.Suggestion suggestion = suggester.suggest(graph, compartmentUUID,
                    candidate, null, null);
            ObjectNode suggestionNode = response.putObject("suggestion");
            suggestionNode.put("x", suggestion.pos().x());
            suggestionNode.put("y", suggestion.pos().y());
            suggestionNode.put("reason", suggestion.reason());
            if (capture && PlacementViews.get() != null) {
                // A created note has no current rect: the capture carries the
                // proposed outline only
                response.set("capture", PlacementCapture.render(ctx.getProjectId(), compartmentKey,
                        candidate, null));
            }
            ledger.markTested(compartmentKey, ledgerTarget, finalX, finalY);
            return response;
        }

        // The commit: only a tested, non-stale spot may be written
        if (!ledger.isFresh(compartmentKey, ledgerTarget, finalX, finalY)) {
            throw new IllegalArgumentException("Placement refused: the position (x: " + finalX + ", y: " + finalY
                    + ") was not tested before: validate the position first (call without commit),"
                    + " then commit the same position");
        }
        // Re-validation closes the time-of-check to time-of-write gap
        verdict = validator.validate(graph, compartmentUUID, candidate, true);
        if (!verdict.free()) {
            throw new IllegalArgumentException("Placement refused: the tested position (x: " + finalX
                    + ", y: " + finalY + ") collides now: " + describeOccupants(verdict.occupants())
                    + ". Validate again (call without commit) and pick a free spot");
        }
        // The write: the existing createNote logic (instance, parameters,
        // insert, stored location, NodeAddedEvent)
        ObjectNode created = createNote(ctx, compartmentRef, kind, title, content, finalX, finalY, width, height);
        if (created.has("error")) {
            // createNote's refusals travel as error envelopes: the placement
            // protocol throws instead (the throw-don't-payload contract)
            throw new IllegalStateException(created.path("error").asText());
        }
        // The entry is consumed AFTER the write: a second commit at the same
        // spot is refused until the spot is tested again
        ledger.consume(compartmentKey, ledgerTarget, finalX, finalY);
        PlacementViewAccess access = PlacementViews.get();
        if (access != null) {
            access.markProjectModified(compartmentKey);
        }
        // The note write invalidates the OTHER tested spots: the ledger stales
        // the project's entries on this event (the entry of this spot was
        // consumed above)
        ctx.getEventBus().publish(new GraphChangedEvent(ctx.getProjectId()));

        ObjectNode response = placementBaseResponse("free", finalX, finalY, footprint);
        // The commit's suggestion is computed AFTER the write: the next free
        // spot for another note of this kind (never the just-written spot)
        PlacementSuggester.Suggestion nextSuggestion = suggester.suggest(graph, compartmentUUID,
                candidate, null, null);
        ObjectNode suggestionNode = response.putObject("suggestion");
        suggestionNode.put("x", nextSuggestion.pos().x());
        suggestionNode.put("y", nextSuggestion.pos().y());
        suggestionNode.put("reason", nextSuggestion.reason());
        response.put("placed", true);
        response.put("nodeId", created.path("nodeId").asText());
        return response;
    }

    /**
     * Reads an optional text field of a note parameter object (null when
     * absent or JSON null).
     */
    private static String textValueOrNull(JsonNode params, String key) {
        return params != null && params.hasNonNull(key) ? params.get(key).asText() : null;
    }

    /**
     * Reads an optional whole-cell integer field of a note parameter object
     * (null when absent or JSON null; refuses non-integers).
     */
    private static Integer intValueOrNull(JsonNode params, String key) {
        if (params == null || !params.hasNonNull(key)) {
            return null;
        }
        JsonNode value = params.get(key);
        if (!value.isIntegralNumber() || !value.canConvertToInt()) {
            throw new IllegalArgumentException(key + " must be a whole number of grid cells, got: " + value);
        }
        return value.asInt();
    }

    /**
     * Resolves the footprint of the note the protocol is about to place: a
     * text box declares its size (the given width/height, with the node type's
     * own defaults when absent, read from a fresh instance so the footprint
     * matches the note the commit creates exactly), a comment is measured by
     * the layout cache.
     */
    private static Dimension noteFootprint(boolean textBox, JIPipeNodeInfo info, Integer width, Integer height) {
        if (!textBox) {
            return new NodeFootprintCache().footprintOf(info);
        }
        JIPipeGraphCanvasNote template = (JIPipeGraphCanvasNote) info.newInstance();
        int resolvedWidth = width != null ? width : template.getGridWidth();
        int resolvedHeight = height != null ? height : template.getGridHeight();
        if (resolvedWidth <= 0 || resolvedHeight <= 0) {
            throw new IllegalArgumentException("Note size refused: width and height must be positive numbers of"
                    + " grid cells, got width " + resolvedWidth + ", height " + resolvedHeight);
        }
        return new Dimension(resolvedWidth, resolvedHeight);
    }

    /**
     * Expands a compartment's canvas space: makes room by shifting EVERYTHING of that
     * compartment (every node and note via its stored UI location, and every edge control
     * point belonging to the compartment) by the requested delta. This is the same shift
     * the canvas drag path performs when a move crosses the origin (the negative-expansion
     * branch of the selection move), and the recovery path for the placement protocol's
     * hard negative-coordinate rejection: the agent expands first, then retries the
     * placement at the shifted position (positions_after = positions_before + delta).
     * <p>
     * The zoom gate applies (the placement protocol includes the canvas-space operations);
     * with no view open it passes trivially. After the whole shift, exactly ONE canvas
     * graph-changed event is emitted on the graph (the open canvas applies stored
     * positions only in its graph-changed handler; the graph editor cursor is in-memory
     * view state that the handler repositions, so there is nothing cursor-related to
     * shift headlessly), and the automation
     * {@link org.hkijena.jipipe.api.automation.events.GraphChangedEvent} is published (the
     * staleness publisher). The compartment's tested spots are invalidated in the
     * placement ledger ALWAYS (also for an empty compartment: the agent's coordinate
     * bookkeeping shifts by the delta even when nothing moved). The project is marked
     * modified through the view access (parity with the drag path) when one is registered
     * and something actually moved.
     * <p>
     * An empty compartment (nothing stored to shift) still returns the REQUESTED delta
     * for the agent's coordinate bookkeeping, but moves nothing and emits no event
     * (nothing changed).
     * <p>
     * Error contract: every refusal throws ({@link IllegalArgumentException}).
     *
     * @param ctx            the automation context
     * @param compartmentRef the compartment UUID, alias, or display name; blank expands
     *                       the no-compartment space
     * @param side           where to make room: "left" shifts everything right by
     *                       (+cells, 0), "top" shifts everything down by (0, +cells),
     *                       "both" shifts by (+cells, +cells)
     * @param cells          how many grid cells of room to make (at least 1)
     * @return the response {@code {delta: {dx, dy}}} in grid cells (positive = content
     * moved right/down)
     * @throws IllegalArgumentException for negative or zero cells, an unknown or missing
     *                                  side, or a compartment reference that resolves to
     *                                  no compartment
     */
    public static ObjectNode expandCanvas(AutomationContext ctx, String compartmentRef, String side, int cells) {
        JIPipeGraph graph = ctx.getGraph();
        if (graph == null) throw new IllegalStateException("No graph available");
        final int dx;
        final int dy;
        switch (side == null ? "" : side) {
            case "left":
                dx = cells;
                dy = 0;
                break;
            case "top":
                dx = 0;
                dy = cells;
                break;
            case "both":
                dx = cells;
                dy = cells;
                break;
            default:
                throw new IllegalArgumentException("Unknown side: " + side + " (supported: left, top, both)");
        }
        if (cells < 1) {
            throw new IllegalArgumentException("cells must be at least 1 grid cell, got: " + cells);
        }
        UUID compartmentUUID = resolveCanvasCompartmentUUID(ctx, compartmentRef);
        String compartmentKey = StringUtils.nullToEmpty(compartmentUUID);
        // The zoom gate applies to the canvas-space operations at call time
        PlacementGate.requireZoom100(compartmentKey);

        boolean hasContent = compartmentHasShiftableContent(graph, compartmentUUID, compartmentKey);
        if (hasContent) {
            snapshotAgentHistory(ctx, "expand_canvas", "Expanded the canvas by (dx: " + dx + ", dy: " + dy + ")", compartmentUUID);
        }
        boolean moved = shiftCompartmentContent(graph, compartmentUUID, compartmentKey, dx, dy);
        // The ledger invalidation ALWAYS runs (also for an empty compartment): the
        // agent's coordinate bookkeeping shifts by the delta even when nothing moved
        PlacementLedgers.forProject(ctx.getProjectId(), ctx.getEventBus()).invalidateCompartment(compartmentKey);
        if (moved) {
            PlacementViewAccess access = PlacementViews.get();
            if (access != null) {
                access.markProjectModified(compartmentKey);
            }
            // Exactly one canvas graph-changed event after the whole shift (the open
            // canvas applies stored positions only in its graph-changed handler), then
            // the automation staleness event
            graph.getGraphChangedEventEmitter().emit(new JIPipeGraph.GraphChangedEvent(graph));
            ctx.getEventBus().publish(new GraphChangedEvent(ctx.getProjectId()));
        }
        return deltaResponse(dx, dy);
    }

    /**
     * Crops a compartment's canvas space: the headless equivalent of the canvas crop,
     * the stored locations are normalized so the top-leftmost content sits at grid cell
     * (1, 1) (one cell of margin). The minimum is computed over the node and note stored
     * locations of the compartment (control points are NOT part of the minimum, the
     * crop() math), and everything (nodes, notes, and the compartment's edge control
     * points) shifts by the same delta.
     * <p>
     * The zoom gate applies (the placement protocol includes the canvas-space operations).
     * After the whole shift, exactly ONE canvas graph-changed event is emitted on the
     * graph, the compartment's tested spots are invalidated in the placement ledger
     * (coordinates moved under every previously tested spot), and the automation
     * {@link org.hkijena.jipipe.api.automation.events.GraphChangedEvent} is published (the
     * staleness publisher).
     * <p>
     * The modified flag is PRESERVED (the crop() semantics: a coordinate normalization is
     * not a content change), so no markProjectModified call is made.
     * <p>
     * An empty compartment (no stored locations) or one already at the margin changes
     * nothing: delta {0, 0}, no events, and the tested spots stay fresh.
     * <p>
     * Error contract: every refusal throws ({@link IllegalArgumentException}).
     *
     * @param ctx            the automation context
     * @param compartmentRef the compartment UUID, alias, or display name; blank crops the
     *                       no-compartment space
     * @return the response {@code {delta: {dx, dy}}} in grid cells (positive = content
     * moved right/down)
     * @throws IllegalArgumentException for a compartment reference that resolves to no
     *                                  compartment
     */
    public static ObjectNode cropCanvas(AutomationContext ctx, String compartmentRef) {
        JIPipeGraph graph = ctx.getGraph();
        if (graph == null) throw new IllegalStateException("No graph available");
        UUID compartmentUUID = resolveCanvasCompartmentUUID(ctx, compartmentRef);
        String compartmentKey = StringUtils.nullToEmpty(compartmentUUID);
        // The zoom gate applies to the canvas-space operations at call time
        PlacementGate.requireZoom100(compartmentKey);

        // The minimum over the stored node/note locations of the compartment (grid
        // cells); control points are not part of the minimum (the crop() math)
        int minX = Integer.MAX_VALUE;
        int minY = Integer.MAX_VALUE;
        for (JIPipeGraphNode node : graph.getNodesWithinCompartment(compartmentUUID)) {
            Point location = node.getNodeUILocationWithin(compartmentKey);
            if (location == null) {
                continue;
            }
            minX = Math.min(minX, location.x);
            minY = Math.min(minY, location.y);
        }
        if (minX == Integer.MAX_VALUE) {
            // Empty compartment (nothing stored to shift): delta {0, 0}, no events
            return deltaResponse(0, 0);
        }
        // The margin target is (1, 1) (one cell of margin, the crop() +GRID_WIDTH offset)
        int dx = 1 - minX;
        int dy = 1 - minY;
        if (dx == 0 && dy == 0) {
            // Already at the margin: nothing to shift, no events
            return deltaResponse(0, 0);
        }
        shiftCompartmentContent(graph, compartmentUUID, compartmentKey, dx, dy);
        // Exactly one canvas graph-changed event after the whole shift; the
        // compartment's tested spots are invalidated (coordinates moved under
        // every previously tested spot) BEFORE the automation staleness event
        // (the expand_canvas order). The modified flag is preserved: a
        // coordinate normalization is not a content change, so no
        // markProjectModified call happens (the crop() semantics).
        graph.getGraphChangedEventEmitter().emit(new JIPipeGraph.GraphChangedEvent(graph));
        PlacementLedgers.forProject(ctx.getProjectId(), ctx.getEventBus()).invalidateCompartment(compartmentKey);
        ctx.getEventBus().publish(new GraphChangedEvent(ctx.getProjectId()));
        return deltaResponse(dx, dy);
    }

    /**
     * The canvas-space response envelope: {@code {delta: {dx, dy}}}.
     */
    private static ObjectNode deltaResponse(int dx, int dy) {
        ObjectNode response = mapper.createObjectNode();
        ObjectNode delta = response.putObject("delta");
        delta.put("dx", dx);
        delta.put("dy", dy);
        return response;
    }

    /**
     * Returns whether a shift of the compartment's content would move anything: any node or
     * note with a stored location, or any edge control point of the compartment. The same
     * predicate {@link #shiftCompartmentContent} reports as its result, evaluated WITHOUT
     * writing, so a caller that snapshots before the shift can skip the snapshot when the
     * shift is a no-op.
     */
    private static boolean compartmentHasShiftableContent(JIPipeGraph graph, UUID compartmentUUID, String compartmentKey) {
        for (JIPipeGraphNode node : graph.getNodesWithinCompartment(compartmentUUID)) {
            if (node.getNodeUILocationWithin(compartmentKey) != null) {
                return true;
            }
        }
        for (JIPipeGraphEdge edge : graph.getGraph().edgeSet()) {
            if (!edge.getControlPoints(compartmentKey).isEmpty()) {
                return true;
            }
        }
        return false;
    }

    /**
     * Shifts everything of a compartment by (dx, dy) grid cells: every node and note via
     * its stored UI location (nodes without a stored location have nothing to shift) and
     * every edge control point belonging to the compartment (the same shift the canvas
     * drag path's negative-expansion branch and the crop apply). Nodes outside the
     * compartment and control points of other compartments are untouched.
     *
     * @return if anything actually moved
     */
    private static boolean shiftCompartmentContent(JIPipeGraph graph, UUID compartmentUUID, String compartmentKey,
                                                   int dx, int dy) {
        boolean moved = false;
        for (JIPipeGraphNode node : graph.getNodesWithinCompartment(compartmentUUID)) {
            Point location = node.getNodeUILocationWithin(compartmentKey);
            if (location == null) {
                continue;
            }
            node.setNodeUILocationWithin(compartmentKey, new Point(location.x + dx, location.y + dy));
            moved = true;
        }
        for (JIPipeGraphEdge edge : graph.getGraph().edgeSet()) {
            for (JIPipeGraphEdgeControlPoint controlPoint : edge.getControlPoints(compartmentKey)) {
                Point point = controlPoint.toPoint();
                controlPoint.set(new Point(point.x + dx, point.y + dy));
                moved = true;
            }
        }
        return moved;
    }

    /**
     * Resolves the compartment reference of the canvas-space operations: blank (or null)
     * is the no-compartment space (null UUID), an explicit reference must resolve (UUID,
     * alias, or display name) and is refused otherwise: silently expanding or cropping
     * the wrong space would corrupt the agent's coordinate bookkeeping.
     *
     * @param ctx            the automation context
     * @param compartmentRef the compartment reference (may be null or blank)
     * @return the compartment UUID, or null for the no-compartment space
     * @throws IllegalStateException when no project is available
     * @throws IllegalArgumentException when an explicit reference resolves to no compartment
     */
    private static UUID resolveCanvasCompartmentUUID(AutomationContext ctx, String compartmentRef) {
        JIPipeProject project = ctx.getProject();
        if (project == null) throw new IllegalStateException("No project available");
        if (compartmentRef == null || compartmentRef.isBlank()) {
            return null;
        }
        JIPipeProjectCompartment compartment = findCompartment(project, compartmentRef);
        if (compartment == null) {
            throw new IllegalArgumentException("Compartment not found: '" + compartmentRef + "'");
        }
        return compartment.getProjectCompartmentUUID();
    }

    public static void addConnection(AutomationContext ctx, String source, String sourceSlot, String target, String targetSlot) {
        JIPipeGraph graph = ctx.getGraph();
        if (graph == null) throw new IllegalStateException("No graph available");
        JIPipeGraphNode sourceNode = graph.findNode(source);
        JIPipeGraphNode targetNode = graph.findNode(target);
        if (sourceNode == null) throw new IllegalArgumentException("Source node not found: " + source);
        if (targetNode == null) throw new IllegalArgumentException("Target node not found: " + target);
        snapshotAgentHistory(ctx, "add_connection", "Connected '" + source + "' (" + sourceSlot
                + ") to '" + target + "' (" + targetSlot + ")", connectionCompartment(graph, sourceNode, targetNode));
        graph.connect(sourceNode.getOutputSlot(sourceSlot), targetNode.getInputSlot(targetSlot));
        ctx.getEventBus().publish(new ConnectionChangedEvent(ctx.getProjectId(), source, sourceSlot, target, targetSlot, "added"));
    }

    public static void removeConnection(AutomationContext ctx, String source, String sourceSlot, String target, String targetSlot) {
        JIPipeGraph graph = ctx.getGraph();
        if (graph == null) throw new IllegalStateException("No graph available");
        JIPipeGraphNode sourceNode = graph.findNode(source);
        JIPipeGraphNode targetNode = graph.findNode(target);
        if (sourceNode == null) throw new IllegalArgumentException("Source node not found: " + source);
        if (targetNode == null) throw new IllegalArgumentException("Target node not found: " + target);
        // A live compartment boundary is not a plain edge: severing it here would skip
        // the boundary cascade (visibility recompute, forced disconnects, IO interface
        // transfer) and leave the pipeline in a broken half-state. Refuse before the
        // graph is touched and route the agent to the dedicated operation. After a
        // disconnect the boundary is a plain IOInterfaceAlgorithm and stays freely
        // editable through this operation.
        if (sourceNode instanceof JIPipeProjectCompartmentOutput) {
            throw new IllegalArgumentException("The connection starts at a compartment boundary node ('" + source
                    + "'). Use the graph.disconnect_compartment operation to sever the compartment connection so the boundary cascade runs.");
        }
        snapshotAgentHistory(ctx, "remove_connection", "Disconnected '" + source + "' (" + sourceSlot
                + ") from '" + target + "' (" + targetSlot + ")", connectionCompartment(graph, sourceNode, targetNode));
        graph.disconnect(sourceNode.getOutputSlot(sourceSlot), targetNode.getInputSlot(targetSlot), true);
        ctx.getEventBus().publish(new ConnectionChangedEvent(ctx.getProjectId(), source, sourceSlot, target, targetSlot, "removed"));
    }

    /**
     * Sets a parameter on a node: the text value is converted to the field
     * class of the parameter access, the access is set, and the
     * ParameterChangedEvent is published. Returns the SAME access rendered
     * through {@link #renderParameterValue} AFTER the set, so callers (the
     * set_parameter operation) can verify the effective value after
     * conversion in the same call.
     *
     * @param ctx    the automation context
     * @param nodeId the node id (alias id or UUID)
     * @param key    the parameter key as reported by query_node
     * @param value  the new value as text
     * @return the rendered parameter entry (value, type, raw?)
     */
    public static ObjectNode setParameter(AutomationContext ctx, String nodeId, String key, String value) {
        JIPipeGraph graph = ctx.getGraph();
        if (graph == null) throw new IllegalStateException("No graph available");
        JIPipeGraphNode node = graph.findNode(nodeId);
        if (node == null) throw new IllegalArgumentException("Node not found: " + nodeId);
        JIPipeParameterAccess access = JIPipeParameterTree.getParameters(node).get(key);
        if (access == null) {
            // Discovery aid: enumerate the node's available keys so an agent
            // can find the right path (the field repro used the flat key
            // "custom-annotation-matching" while the working key is the nested
            // "jipipe:data-batch-generation/custom-annotation-matching")
            throw new IllegalArgumentException("Parameter not found: " + key
                    + ". Available parameters of node '" + node.getDisplayName() + "'"
                    + " (sub-parameters need their full path, e.g. 'collection/parameter'): "
                    + summarizeParameterKeys(JIPipeParameterTree.getParameters(node).keySet()));
        }
        String adjustedValue = adjustAnnotationNameValue(value, access.getFieldClass());
        String quoteWarning = adjustedValue.equals(value) ? null
                : "Removed surrounding quotes from the annotation name (they would have become part of the name). "
                        + "Annotation names are plain strings: pass them without quotes.";
        Object converted = convertParameterValue(adjustedValue, access.getFieldClass());
        // The note resize guard: a canvas note's declared size parameters change
        // its occupied rect, so the protocol refuses (thrown) a resize whose
        // resized rect would overlap ANOTHER note (only other notes block:
        // notes may sit under algorithm nodes). Non-note nodes are unaffected.
        if (("grid-width".equals(key) || "grid-height".equals(key))
                && node instanceof JIPipeGraphCanvasNote canvasNote
                && converted instanceof Number newSize) {
            validateNoteResize(graph, node, canvasNote, key, newSize.intValue());
        }
        snapshotAgentHistory(ctx, "set_parameter", "Set '" + key + "' of node '" + nodeId + "'", graph.getCompartmentUUIDOf(node));
        // The write is wrapped in the scoped parameter-journaling suppression: the pending
        // attributed entry above alone records the change (the pending entry's lazy close
        // captures the full delta), and the burst coalescer must not duplicate it into a
        // "Change parameters of node" entry that would double-undo. Other parameter
        // listeners (the find panel) keep hearing the write. A null project (no journaling
        // layer) sets plainly.
        JIPipeProject project = ctx.getProject();
        if (project != null) {
            project.runWithoutParameterJournaling(() -> access.set(converted));
        } else {
            access.set(converted);
        }
        ctx.getEventBus().publish(new ParameterChangedEvent(ctx.getProjectId(), nodeId, key, adjustedValue));
        ObjectNode parameter = renderParameterValue(access);
        if (quoteWarning != null) {
            parameter.put("warning", quoteWarning);
        }
        return parameter;
    }

    /**
     * The annotation-name guard of set_parameter (#1425): an agent set the
     * hyperstack splitter's target-dimension-annotation to the value
     * '"Frame"' - with literal double quotes, likely over-generalizing the
     * plot-column quoting rule - the quotes became part of the annotation
     * NAME, no downstream node could reference the annotation, and the
     * per-frame data management matched nothing. An annotation name is a
     * plain string, so for annotation-name parameters one matching pair of
     * surrounding single/double quotes is stripped - from a plain value and
     * from the content member of the project-file JSON form - and the caller
     * is told about the change through the returned warning (null when the
     * value was kept verbatim). Invalid JSON is left to the converter, which
     * reports it properly.
     *
     * @param value      the raw parameter value
     * @param fieldClass the parameter's field class
     * @return the adjusted value, or the original when nothing was stripped
     */
    static String adjustAnnotationNameValue(String value, Class<?> fieldClass) {
        if (value == null || !OptionalTextAnnotationNameParameter.class.isAssignableFrom(fieldClass)) {
            return value;
        }
        String trimmed = value.trim();
        if (trimmed.startsWith("{")) {
            try {
                JsonNode root = mapper.readTree(trimmed);
                if (!root.isObject()) return value;
                String member = root.has("content") ? "content" : (root.has("value") ? "value" : null);
                if (member == null) return value;
                JsonNode content = root.get(member);
                if (!content.isTextual()) return value;
                String stripped = stripQuotePair(content.asText());
                if (stripped.equals(content.asText())) return value;
                ((ObjectNode) root).put(member, stripped);
                return mapper.writeValueAsString(root);
            } catch (JsonProcessingException e) {
                return value;
            }
        }
        String stripped = stripQuotePair(trimmed);
        return stripped.equals(value) ? value : stripped;
    }

    /**
     * Strips ONE matching pair of surrounding quotes (' or ") and the
     * surrounding whitespace around it; any other text is returned as-is.
     */
    private static String stripQuotePair(String text) {
        String trimmed = text.trim();
        if (trimmed.length() >= 2) {
            char first = trimmed.charAt(0);
            char last = trimmed.charAt(trimmed.length() - 1);
            if ((first == '"' && last == '"') || (first == '\'' && last == '\'')) {
                return trimmed.substring(1, trimmed.length() - 1);
            }
        }
        return text;
    }

    /**
     * The note resize guard of the agent placement protocol: set_parameter on
     * a canvas note's grid-width/grid-height refuses (thrown) when the resized
     * rect would overlap ANOTHER note. The resized rect is the changed
     * dimension plus the unchanged other dimension at the note's stored
     * position; the note itself does not block (its current rect is replaced
     * by the resize), algorithm nodes never block (the validator's
     * candidateIsNote semantics), and an unplaced note has no rect that could
     * overlap.
     */
    private static void validateNoteResize(JIPipeGraph graph, JIPipeGraphNode node,
                                           JIPipeGraphCanvasNote canvasNote, String key, int newSize) {
        UUID compartmentUUID = graph.getCompartmentUUIDOf(node);
        Point location = node.getNodeUILocationWithin(StringUtils.nullToEmpty(compartmentUUID));
        if (location == null) {
            return;
        }
        int width = "grid-width".equals(key) ? newSize : canvasNote.getGridWidth();
        int height = "grid-height".equals(key) ? newSize : canvasNote.getGridHeight();
        GridRect resized = new GridRect(location.x, location.y, width, height);
        String alias = graph.getAliasIdOf(node);
        String selfId = alias != null ? alias : String.valueOf(graph.getUUIDOf(node));
        PlacementValidator.Verdict verdict = moveVerdict(new PlacementValidator(), graph, compartmentUUID,
                resized, true, selfId);
        if (!verdict.free()) {
            throw new IllegalArgumentException("Resize refused: " + key + " " + newSize + " would make the note "
                    + selfId + " at (x: " + location.x + ", y: " + location.y + ") overlap another note: "
                    + describeOccupants(verdict.occupants())
                    + ". Pick a smaller size, or move the note first (move_node)");
        }
    }

    /**
     * Renders the available parameter keys of a node for the not-found error of
     * set_parameter: sorted alphabetically and capped (the first 30 keys plus
     * a count of the omitted rest), so the error stays readable even for nodes
     * with huge parameter trees.
     */
    public static String summarizeParameterKeys(java.util.Collection<String> keys) {
        // Custom (non-infrastructure) keys first: the discovery aid exists so
        // an agent that typed the wrong key finds the right one - the
        // jipipe:*/jipipe-ui:* infrastructure keys are noise for that purpose
        // and would push the custom keys past the cap (#1425 follow-up).
        List<String> custom = keys.stream().filter(k -> !k.startsWith("jipipe:") && !k.startsWith("jipipe-ui:")).sorted().toList();
        List<String> infrastructure = keys.stream().filter(k -> k.startsWith("jipipe:") || k.startsWith("jipipe-ui:")).sorted().toList();
        List<String> sorted = new ArrayList<>(custom);
        sorted.addAll(infrastructure);
        int cap = 30;
        StringJoiner joiner = new StringJoiner(", ");
        for (int i = 0; i < Math.min(sorted.size(), cap); i++) {
            joiner.add(sorted.get(i));
        }
        if (sorted.size() > cap) {
            return joiner + " ... and " + (sorted.size() - cap) + " more";
        }
        return joiner.toString();
    }

    public static String addCompartment(AutomationContext ctx, String name) {
        JIPipeProject project = ctx.getProject();
        if (project == null) throw new IllegalStateException("No project available");
        snapshotAgentHistory(ctx, "add_compartment", "Added compartment '" + name + "'",
                JIPipeProjectHistoryJournal.COMPARTMENTS_CONTEXT);
        var compartment = project.addCompartment(name);
        ctx.getEventBus().publish(new CompartmentChangedEvent(ctx.getProjectId(), compartment.getProjectCompartmentUUID().toString(), name, "added"));
        return compartment.getProjectCompartmentUUID().toString();
    }

    /**
     * Removes a compartment: {@link JIPipeProject#removeCompartment(JIPipeProjectCompartment)}
     * drives the removal and emits the project's compartment-removed event (the open
     * workbench subscribes to that emitter and refreshes the UI), and one automation
     * {@link CompartmentChangedEvent} with the action {@code "removed"} is published on
     * the event bus, the same event the add and rename paths publish with
     * {@code "added"} and {@code "renamed"}.
     *
     * @param ctx           the automation context
     * @param compartmentId the compartment reference (UUID or alias)
     * @throws IllegalArgumentException when no compartment matches the reference
     */
    public static void removeCompartment(AutomationContext ctx, String compartmentId) {
        JIPipeProject project = ctx.getProject();
        if (project == null) throw new IllegalStateException("No project available");
        var compartment = project.findCompartment(compartmentId);
        if (compartment == null) throw new IllegalArgumentException("Compartment not found: " + compartmentId);
        String compartmentUuid = compartment.getProjectCompartmentUUID().toString();
        String name = compartment.getName();
        snapshotAgentHistory(ctx, "graph.remove_compartment", "Removed compartment '" + compartmentId + "'",
                JIPipeProjectHistoryJournal.COMPARTMENTS_CONTEXT);
        project.removeCompartment(compartment);
        ctx.getEventBus().publish(new CompartmentChangedEvent(ctx.getProjectId(), compartmentUuid, name, "removed"));
    }

    /**
     * Disconnects two compartments the UI way: severs the compartment graph edge from
     * the source compartment's output slot to the target compartment's first input slot
     * and lets the project's own {@code updateCompartmentVisibility()} run the boundary
     * cascade. The cascade recomputes the boundary output's visibility, force-disconnects
     * the invalidated main-graph edges, and inserts an {@link IOInterfaceAlgorithm} where
     * the boundary fed the target compartment. One {@link ConnectionChangedEvent} with
     * the action {@code "removed"} is published for the severed compartment connection.
     *
     * @param ctx                 the automation context
     * @param sourceCompartmentId the source compartment reference (UUID or alias)
     * @param targetCompartmentId the target compartment reference (UUID or alias)
     * @param outputSlotName      the source compartment's output slot name to sever, or
     *                            null when the compartment has exactly one output slot
     * @throws IllegalArgumentException when a compartment reference cannot be resolved,
     *                                  the output slot does not exist, or no compartment
     *                                  connection runs between the compartments
     * @throws IllegalStateException    when the boundary cascade did not run
     */
    public static void disconnectCompartment(AutomationContext ctx, String sourceCompartmentId,
                                             String targetCompartmentId, String outputSlotName) {
        JIPipeProject project = ctx.getProject();
        if (project == null) throw new IllegalStateException("No project available");
        JIPipeProjectCompartment source = findCompartment(project, sourceCompartmentId);
        if (source == null) throw new IllegalArgumentException("Compartment not found: " + sourceCompartmentId);
        JIPipeProjectCompartment target = findCompartment(project, targetCompartmentId);
        if (target == null) throw new IllegalArgumentException("Compartment not found: " + targetCompartmentId);

        // Resolve the source's output slot: by name, or the single output when the name is omitted
        JIPipeDataSlot sourceSlot;
        if (outputSlotName == null || outputSlotName.isBlank()) {
            if (source.getOutputSlots().size() != 1) {
                throw new IllegalArgumentException("The source compartment '" + sourceCompartmentId
                        + "' has " + source.getOutputSlots().size() + " output slots: the output slot name must be given");
            }
            sourceSlot = source.getFirstOutputSlot();
        } else {
            sourceSlot = source.getOutputSlot(outputSlotName);
            if (sourceSlot == null) {
                throw new IllegalArgumentException("The source compartment '" + sourceCompartmentId
                        + "' has no output slot named '" + outputSlotName + "'");
            }
        }
        JIPipeDataSlot targetSlot = target.getFirstInputSlot();
        JIPipeGraph compartmentGraph = project.getCompartmentGraph();
        if (!compartmentGraph.getOutputOutgoingTargetSlots(sourceSlot).contains(targetSlot)) {
            throw new IllegalArgumentException("No compartment connection from '" + sourceCompartmentId
                    + "' (output slot '" + sourceSlot.getName() + "') to '" + targetCompartmentId + "'");
        }

        // Snapshot the main-graph edges the disconnect invalidates: the boundary output
        // node's edges into the target compartment. updateCompartmentVisibility()
        // force-disconnects exactly these and inserts the IO interface at the boundary.
        JIPipeGraph graph = project.getGraph();
        List<JIPipeGraphConnection> invalidated = new ArrayList<>();
        JIPipeProjectCompartmentOutput boundaryNode = source.getOutputNode(sourceSlot.getName());
        if (boundaryNode != null) {
            for (JIPipeOutputDataSlot outputSlot : boundaryNode.getOutputSlots()) {
                for (JIPipeDataSlot outgoingTarget : graph.getOutputOutgoingTargetSlots(outputSlot)) {
                    if (Objects.equals(outgoingTarget.getNode().getCompartmentUUIDInParentGraph(),
                            target.getProjectCompartmentUUID())) {
                        invalidated.add(graph.getConnection(outputSlot, outgoingTarget));
                    }
                }
            }
        }

        snapshotAgentHistory(ctx, "graph.disconnect_compartment", "Disconnected '" + sourceCompartmentId
                + "' from '" + targetCompartmentId + "'",
                JIPipeProjectHistoryJournal.COMPARTMENTS_CONTEXT);
        compartmentGraph.disconnect(compartmentGraph.getConnection(sourceSlot, targetSlot), true);

        // The project's own listener ran updateCompartmentVisibility() on the compartment
        // graph change: fail loud instead of reporting a false success when the boundary
        // cascade did not happen (the invalidated edges stay connected or the IO interface
        // transfer is missing).
        if (!invalidated.isEmpty()) {
            boolean edgesGone = invalidated.stream().allMatch(connection ->
                    !graph.getOutputOutgoingTargetSlots(connection.getSource()).contains(connection.getTarget()));
            // A compartment's own boundary output node is an IOInterfaceAlgorithm subclass:
            // in an A to B to C chain B carries one, so it must not satisfy the check. The
            // cascade inserts a plain IOInterfaceAlgorithm (JIPipe.createNode at
            // updateCompartmentVisibility), never a CompartmentOutput.
            boolean ioInterfacePresent = graph.getGraphNodes().stream().anyMatch(node -> node instanceof IOInterfaceAlgorithm
                    && !(node instanceof JIPipeProjectCompartmentOutput)
                    && Objects.equals(node.getCompartmentUUIDInParentGraph(), target.getProjectCompartmentUUID()));
            if (!edgesGone || !ioInterfacePresent) {
                throw new IllegalStateException("Disconnecting '" + sourceCompartmentId + "' from '"
                        + targetCompartmentId + "' did not run the boundary cascade: the invalidated main-graph edges " +
                        "or the IO interface transfer are missing");
            }
        }

        ctx.getEventBus().publish(new ConnectionChangedEvent(ctx.getProjectId(),
                source.getProjectCompartmentUUID().toString(), sourceSlot.getName(),
                target.getProjectCompartmentUUID().toString(), "input", "removed"));
    }

    /**
     * Sets project metadata fields. A null argument keeps the current value;
     * a provided authors/acknowledgements list replaces the whole list (an empty
     * list is a replacement with an empty list). Blank strings are stored as-is:
     * clearing a field is a legitimate intent (the FAIR check reports it as missing).
     * Fires {@link JIPipeProjectMetadata.MetadataChangedEvent} once when anything
     * actually changed (feature #1416), so UI displaying the metadata can refresh
     * and the workbench can mark the project modified. The authors path
     * additionally fires {@link JIPipeProjectMetadata.AuthorsChangedEvent} as before.
     *
     * @param ctx              the automation context
     * @param name             the new project name (null keeps the current)
     * @param description      the new description as formatted HTML or plain text (null keeps the current)
     * @param license          the new license (null keeps the current)
     * @param summary          the new summary as formatted HTML or plain text (null keeps the current)
     * @param website          the new website (null keeps the current)
     * @param citation         the new citation (null keeps the current)
     * @param authors          the replacement author list (null keeps the current)
     * @param acknowledgements the replacement acknowledgements list (null keeps the current)
     */
    public static void setProjectMetadata(AutomationContext ctx, String name, String description,
                                          String license, String summary, String website, String citation,
                                          JIPipeAuthorMetadata.List authors, JIPipeAuthorMetadata.List acknowledgements) {
        JIPipeProject project = ctx.getProject();
        if (project == null) throw new IllegalStateException("No project available");
        snapshotAgentHistory(ctx, "set_project_metadata",
                "Updated the project metadata (the history journal restores graphs only, not metadata)");
        JIPipeProjectMetadata metadata = project.getMetadata();
        // Apply a provided value only when it differs from the stored one, and
        // fire the metadata-changed signal at most once (feature #753 pattern:
        // no event spam for no-op writes)
        boolean changed = false;
        if (name != null && !name.equals(metadata.getName())) {
            metadata.setName(name);
            changed = true;
        }
        if (description != null) {
            HTMLText newDescription = new HTMLText(description);
            if (!newDescription.equals(metadata.getDescription())) {
                metadata.setDescription(newDescription);
                changed = true;
            }
        }
        if (license != null && !license.equals(metadata.getLicense())) {
            metadata.setLicense(license);
            changed = true;
        }
        if (summary != null) {
            HTMLText newSummary = new HTMLText(summary);
            if (!newSummary.equals(metadata.getSummary())) {
                metadata.setSummary(newSummary);
                changed = true;
            }
        }
        if (website != null && !website.equals(metadata.getWebsite())) {
            metadata.setWebsite(website);
            changed = true;
        }
        if (citation != null && !citation.equals(metadata.getCitation())) {
            metadata.setCitation(citation);
            changed = true;
        }
        if (authors != null) {
            // Fire the authors-changed signal only on an actual change (feature #753
            // pattern), so an open project window recomputes the FAIR badge without
            // being spammed
            boolean authorsChanged = !JsonUtils.toJsonString(metadata.getAuthors()).equals(JsonUtils.toJsonString(authors));
            metadata.setAuthors(authors);
            if (authorsChanged) {
                metadata.getAuthorsChangedEventEmitter().emit(new JIPipeProjectMetadata.AuthorsChangedEvent(metadata));
                changed = true;
            }
        }
        if (acknowledgements != null) {
            boolean acknowledgementsChanged = !JsonUtils.toJsonString(metadata.getAcknowledgements()).equals(JsonUtils.toJsonString(acknowledgements));
            metadata.setAcknowledgements(acknowledgements);
            if (acknowledgementsChanged) {
                changed = true;
            }
        }
        if (changed) {
            metadata.getMetadataChangedEventEmitter().emit(new JIPipeProjectMetadata.MetadataChangedEvent(metadata));
        }
    }

    // ── Pipeline Map ──

    public static JsonNode getPipelineMap(AutomationContext ctx) {
        JIPipeProject project = ctx.getProject();
        if (project == null) return mapper.createObjectNode();
        JIPipeGraph graph = project.getGraph();
        SegmentNode root = new SegmentNode("root", project.getMetadata().getName() != null ? project.getMetadata().getName() : "Project");

        // Validation issues per compartment. Empty when validation itself fails:
        // a validation hiccup degrades the status to cache-only, it never fails the map
        Map<UUID, Integer> errorCounts = new HashMap<>();
        Map<UUID, Integer> warningCounts = new HashMap<>();
        fillValidationCounts(project, graph, errorCounts, warningCounts);

        for (var entry : project.getCompartments().entrySet()) {
            SegmentNode segment = enrichCompartmentSegment(project, graph, entry.getValue(), entry.getKey(), errorCounts, warningCounts);
            if (root.getChildren() == null) root.setChildren(new ArrayList<>());
            root.getChildren().add(segment);
        }
        PipelineMap map = new PipelineMap(1, root);
        map.setEdges(extractSegmentEdges(project));
        return mapper.valueToTree(map);
    }

    /**
     * Counts the validation report entries per compartment. Runs the same
     * validity report the desktop errors panel uses, once per map call. Entries
     * whose node cannot be attributed to a compartment count toward no
     * compartment. On exception both count maps are left empty: the segment
     * status then degrades to the cache-only verdict.
     */
    private static void fillValidationCounts(JIPipeProject project, JIPipeGraph graph,
                                             Map<UUID, Integer> errorCounts, Map<UUID, Integer> warningCounts) {
        try {
            JIPipeValidationReport report = new JIPipeValidationReport();
            project.reportValidity(new UnspecifiedValidationReportContext(),
                    JIPipeValidationReportSettings.DEFAULT, report, new JIPipeProgressInfo());
            for (JIPipeValidationReportEntry reportEntry : report) {
                JIPipeGraphNode node = validationEntryNode(reportEntry);
                if (node == null) {
                    continue;
                }
                UUID compartmentId = graph.getCompartmentUUIDOf(node);
                if (compartmentId == null) {
                    continue;
                }
                if (reportEntry.getLevel() == JIPipeValidationReportEntryLevel.Error) {
                    errorCounts.merge(compartmentId, 1, Integer::sum);
                } else if (reportEntry.getLevel() == JIPipeValidationReportEntryLevel.Warning) {
                    warningCounts.merge(compartmentId, 1, Integer::sum);
                }
            }
        } catch (Exception e) {
            errorCounts.clear();
            warningCounts.clear();
        }
    }

    /**
     * Returns the graph node referenced by a validation entry context chain, or null.
     * Local reimplementation of the DiagnosticsOperations entryNode pattern (the
     * helper there is private and must stay that way).
     */
    private static JIPipeGraphNode validationEntryNode(JIPipeValidationReportEntry entry) {
        for (JIPipeValidationReportContext context : entry.getContext().traverse()) {
            if (context instanceof GraphNodeValidationReportContext graphNodeContext) {
                return graphNodeContext.getGraphNode();
            }
        }
        return null;
    }

    /**
     * Builds the compartment-to-compartment wiring from the compartment graph.
     * Node-internal pass-through edges (repairGraph wires the input slot of a
     * node to its output slots) and edges with an endpoint that is not a
     * compartment are skipped.
     */
    private static List<SegmentEdge> extractSegmentEdges(JIPipeProject project) {
        List<SegmentEdge> edges = new ArrayList<>();
        Graph<JIPipeDataSlot, JIPipeGraphEdge> compartmentGraph = project.getCompartmentGraph().getGraph();
        for (JIPipeGraphEdge edge : compartmentGraph.edgeSet()) {
            JIPipeDataSlot sourceSlot = compartmentGraph.getEdgeSource(edge);
            JIPipeDataSlot targetSlot = compartmentGraph.getEdgeTarget(edge);
            if (sourceSlot.getNode() == targetSlot.getNode()) {
                continue;
            }
            if (!(sourceSlot.getNode() instanceof JIPipeProjectCompartment sourceCompartment)) {
                continue;
            }
            if (!(targetSlot.getNode() instanceof JIPipeProjectCompartment targetCompartment)) {
                continue;
            }
            edges.add(new SegmentEdge(sourceCompartment.getProjectCompartmentUUID().toString(),
                    targetCompartment.getProjectCompartmentUUID().toString(),
                    sourceSlot.getName()));
        }
        return edges;
    }

    /**
     * Builds the segment of one compartment: its node ids, the cache coverage
     * (cachedNodes of totalNodes), the validation issue counts, and the
     * resulting status.
     */
    private static SegmentNode enrichCompartmentSegment(JIPipeProject project, JIPipeGraph graph,
                                                        JIPipeProjectCompartment compartment, UUID compartmentId,
                                                        Map<UUID, Integer> errorCounts, Map<UUID, Integer> warningCounts) {
        String compId = compartmentId.toString();
        SegmentNode segment = new SegmentNode(compId, compartment.getName());
        segment.setCompartmentId(compId);
        var nodes = graph.getNodesWithinCompartment(compartmentId);
        int cachedNodes = 0;
        for (JIPipeGraphNode node : nodes) {
            String alias = graph.getAliasIdOf(node);
            segment.getNodeIds().add(alias != null ? alias : node.getName());
            var cachedOutputs = project.getCache().query(node, graph.getUUIDOf(node), new JIPipeProgressInfo());
            if (cachedOutputs != null && !cachedOutputs.isEmpty()) {
                ++cachedNodes;
            }
        }
        int totalNodes = nodes.size();
        int errorCount = errorCounts.getOrDefault(compartmentId, 0);
        int warningCount = warningCounts.getOrDefault(compartmentId, 0);
        segment.setTotalNodes(totalNodes);
        segment.setCachedNodes(cachedNodes);
        segment.setStatus(SegmentStatusLogic.compute(errorCount, warningCount, cachedNodes, totalNodes));
        segment.setSummary(nodes.size() + " nodes, " + cachedNodes + " cached");
        return segment;
    }

    public static JsonNode getSegmentDetail(AutomationContext ctx, String segmentId) {
        JIPipeProject project = ctx.getProject();
        if (project == null) return mapper.createObjectNode().put("error", "No project loaded");
        try {
            UUID compUuid = UUID.fromString(segmentId);
            var compartment = project.getCompartments().get(compUuid);
            if (compartment == null) return mapper.createObjectNode().put("error", "Segment not found: " + segmentId);
            ObjectNode data = mapper.createObjectNode();
            data.put("segmentId", segmentId);
            data.put("name", compartment.getName());
            ArrayNode nodes = data.putArray("nodes");
            for (JIPipeGraphNode node : project.getGraph().getNodesWithinCompartment(compUuid)) {
                ObjectNode n = nodes.addObject();
                n.put("id", project.getGraph().getAliasIdOf(node));
                n.put("name", node.getName());
                n.put("typeId", node.getInfo() != null ? node.getInfo().getId() : "?");
            }
            return data;
        } catch (IllegalArgumentException e) {
            return mapper.createObjectNode().put("error", "Invalid segment ID: " + segmentId);
        }
    }

    /**
     * The describe_project composite: the whole project in one response. The
     * sections reuse the map builder internals (the compartment walk via
     * {@link #enrichCompartmentSegment}, the wiring via
     * {@link #extractSegmentEdges}) and the metadata block of get_project_info
     * (via {@link #projectMetadata}). The compartments entries carry the
     * map's node counts, cache coverage, and status plus the number of file
     * writers; with detail "full" each entry additionally carries the nodes
     * array of {@link #getSegmentDetail}. The fileWritingNodes section lists
     * the project-graph nodes with at least one qualifying output slot (the
     * {@link #isFileWriterSlot} filter), the wiring is the map's edge list,
     * and the annotations section is the array of
     * {@link #queryNotes(AutomationContext, String, String)} without
     * filters.
     *
     * @param ctx    the automation context
     * @param detail null or "summary" for the sections with counts, "full" to
     *               additionally list the nodes per compartment
     * @return the response object
     */
    public static JsonNode describeProject(AutomationContext ctx, String detail) {
        JIPipeProject project = ctx.getProject();
        if (project == null) return mapper.createObjectNode().put("error", "No project loaded");
        JIPipeGraph graph = project.getGraph();
        ObjectNode data = mapper.createObjectNode();
        String name = project.getMetadata().getName();
        if (name == null || name.isBlank()) {
            name = project.getProjectFile() != null
                    ? project.getProjectFile().getFileName().toString() : "Untitled";
        }
        data.put("name", name);
        data.put("path", project.getProjectFile() != null ? project.getProjectFile().toString() : null);
        data.set("metadata", projectMetadata(project));
        Map<UUID, Integer> errorCounts = new HashMap<>();
        Map<UUID, Integer> warningCounts = new HashMap<>();
        fillValidationCounts(project, graph, errorCounts, warningCounts);
        boolean full = "full".equals(detail);
        ArrayNode compartments = data.putArray("compartments");
        for (var entry : project.getCompartments().entrySet()) {
            SegmentNode segment = enrichCompartmentSegment(project, graph, entry.getValue(), entry.getKey(),
                    errorCounts, warningCounts);
            ObjectNode compartment = compartments.addObject();
            compartment.put("id", entry.getKey().toString());
            compartment.put("name", entry.getValue().getName());
            compartment.put("nodeCount", segment.getTotalNodes());
            compartment.put("cachedNodes", segment.getCachedNodes());
            compartment.put("totalNodes", segment.getTotalNodes());
            compartment.put("status", segment.getStatus().name());
            int fileWriterCount = 0;
            for (JIPipeGraphNode node : graph.getNodesWithinCompartment(entry.getKey())) {
                if (isFileWriterNode(node)) {
                    ++fileWriterCount;
                }
            }
            compartment.put("fileWriterCount", fileWriterCount);
            if (full) {
                ArrayNode nodes = compartment.putArray("nodes");
                for (JIPipeGraphNode node : graph.getNodesWithinCompartment(entry.getKey())) {
                    ObjectNode n = nodes.addObject();
                    n.put("id", graph.getAliasIdOf(node));
                    n.put("name", node.getName());
                    n.put("typeId", node.getInfo() != null ? node.getInfo().getId() : "?");
                }
            }
        }
        data.set("wiring", mapper.valueToTree(extractSegmentEdges(project)));
        data.set("annotations", queryNotes(ctx, null, null).get("notes"));
        ArrayNode fileWritingNodes = data.putArray("fileWritingNodes");
        for (JIPipeGraphNode node : graph.getGraphNodes()) {
            if (!isFileWriterNode(node)) {
                continue;
            }
            String alias = graph.getAliasIdOf(node);
            ObjectNode writer = fileWritingNodes.addObject();
            writer.put("id", alias != null ? alias : node.getName());
            writer.put("name", node.getName());
            writer.put("typeId", node.getInfo() != null ? node.getInfo().getId() : "?");
            UUID nodeCompartment = graph.getCompartmentUUIDOf(node);
            writer.put("compartmentId", nodeCompartment != null ? nodeCompartment.toString() : null);
            ArrayNode outputSlots = writer.putArray("outputSlots");
            for (JIPipeOutputDataSlot slot : node.getOutputSlots()) {
                if (isFileWriterSlot(slot)) {
                    outputSlots.add(slot.getName());
                }
            }
        }
        return data;
    }

    // ── Node Search ──

    /**
     * Searches available JIPipe node types through the calibrated node
     * search (the same {@link org.hkijena.jipipe.api.nodes.database.JIPipeNodeDatabase}
     * query the node browser UI runs: tokens, typo tolerance, usage prior,
     * merged ranking), falling back to the plain substring scan when the
     * database is unavailable. The field repro (session of 2026-11-27) had
     * an agent whose "merge tables" query found nothing and whose
     * "threshold" query never surfaced "Auto threshold 2D (8-bit)" because
     * an unranked registry-order page of 20 crowded it out; the calibrated
     * search answers both correctly.
     * <p>
     * Result ids are the registered node type ids {@code add_node}
     * consumes: database alias entries (create-node-by-info and node
     * examples) are mapped back to their origin id, and entries without one
     * (node templates) carry a {@code kind: "template"} marker instead.
     *
     * @param ctx   the automation context (unused; the catalog is global)
     * @param query the search text
     * @param limit the maximum number of results
     * @return the response object with a {@code results} array
     */
    public static JsonNode searchNodes(AutomationContext ctx, String query, int limit) {
        ObjectNode data = mapper.createObjectNode();
        ArrayNode results = data.putArray("results");
        List<org.hkijena.jipipe.api.nodes.database.JIPipeNodeDatabaseEntry> entries = calibratedNodeSearch(query);
        if (entries != null) {
            int count = 0;
            for (org.hkijena.jipipe.api.nodes.database.JIPipeNodeDatabaseEntry entry : entries) {
                if (count >= limit) {
                    break;
                }
                ObjectNode r = results.addObject();
                String originNodeId = entry.getOriginNodeId();
                r.put("id", originNodeId != null ? originNodeId : entry.getId());
                if (originNodeId == null) {
                    r.put("kind", "template");
                }
                r.put("name", entry.getName());
                r.put("description", entry.getDescription() != null ? entry.getDescription().toPlainText() : "");
                count++;
            }
            return data;
        }
        var nodeInfos = JIPipe.getNodes().getRegisteredNodeInfos().values();
        String lowerQuery = query.toLowerCase();
        int count = 0;
        for (JIPipeNodeInfo info : nodeInfos) {
            if (count >= limit) break;
            String name = info.getName() != null ? info.getName() : info.getId();
            String desc = info.getDescription() != null ? info.getDescription().toPlainText() : "";
            if (name.toLowerCase().contains(lowerQuery) || desc.toLowerCase().contains(lowerQuery) || info.getId().toLowerCase().contains(lowerQuery)) {
                ObjectNode r = results.addObject();
                r.put("id", info.getId());
                r.put("name", name);
                r.put("description", desc);
                count++;
            }
        }
        return data;
    }

    /**
     * Runs the calibrated node search, or returns null when it cannot serve
     * the query (the caller then falls back to the plain substring scan).
     * The database builds asynchronously on first use; an early call forces
     * one synchronous build so an agent's first search is not served an
     * empty index. The results carry the node browser's default kind
     * selection (#1404): multi-node system patterns are hidden, exactly as
     * in the UI (an agent cannot place a multi-node pattern through
     * add_node anyway). A database without node-type entries (an empty
     * registry, or a build that ran before the taxonomy was ready) cannot
     * serve node searches and falls back.
     */
    private static List<org.hkijena.jipipe.api.nodes.database.JIPipeNodeDatabaseEntry> calibratedNodeSearch(String query) {
        try {
            org.hkijena.jipipe.api.nodes.database.JIPipeNodeDatabase database =
                    org.hkijena.jipipe.api.nodes.database.JIPipeNodeDatabase.getInstance();
            if (database.getEntries().isEmpty()) {
                new org.hkijena.jipipe.api.nodes.database.JIPipeNodeDatabaseBuilderRun(database).run();
            }
            boolean hasNodeEntries = database.getEntries().stream()
                    .anyMatch(entry -> entry.getId().startsWith("create-node-by-info:"));
            if (!hasNodeEntries) {
                return null;
            }
            java.util.Set<org.hkijena.jipipe.api.nodes.database.entries.NodeEntryKind> kinds =
                    org.hkijena.jipipe.api.nodes.database.entries.NodeEntryKind.defaultKinds();
            return database.query(query, org.hkijena.jipipe.api.nodes.database.JIPipeNodeDatabasePipelineVisibility.Pipeline,
                            false, true, java.util.Set.of()).stream()
                    .filter(entry -> org.hkijena.jipipe.api.nodes.database.entries.NodeEntryKind.matches(entry, kinds))
                    .toList();
        } catch (Throwable e) {
            logger.warn("The calibrated node search failed, falling back to the plain catalog scan: {}", e.toString(), e);
            return null;
        }
    }

    // ── RO-Crate ──

    public static JsonNode createROCrate(AutomationContext ctx, String outputPath,
                                         ROCrateDockerSettings dockerSettings,
                                         Map<String, JIPipeProjectUserPaths.Role> userPathOverrides) {
        JIPipeProject project = ctx.getProject();
        if (project == null) {
            throw new RuntimeException("No project selected");
        }

        Path roCrateFile = Path.of(outputPath);
        Path projectFile = getProjectSavePath(ctx);

        CreateROCrateRun run = new CreateROCrateRun(project, projectFile, roCrateFile,
                userPathOverrides != null ? userPathOverrides : new HashMap<>(),
                dockerSettings);
        run.setProgressInfo(ctx.getProgressInfo().resolveAndLog("Create RO-Crate"));
        run.run();

        ObjectNode result = mapper.createObjectNode();
        result.put("path", roCrateFile.toAbsolutePath().toString());
        try {
            result.put("sizeBytes", Files.size(roCrateFile));
        } catch (IOException e) {
            result.put("sizeBytes", -1);
        }
        return result;
    }

    private static Path getProjectSavePath(AutomationContext ctx) {
        org.hkijena.jipipe.desktop.app.JIPipeDesktopProjectWindow window =
                org.hkijena.jipipe.desktop.app.JIPipeDesktopProjectWindow.getWindowFor(ctx.getProject());
        if (window != null) {
            return window.getProjectSavePath();
        }
        return null;
    }

    // ── Helpers ──

    /**
     * Renders the project metadata block shared by get_project_info and
     * describe_project: description, license, summary, website, citation,
     * authors, acknowledgements, and the global parameters (skipping the
     * jipipe: and jipipe-ui: keys). String fields are emitted as empty
     * strings when unset, so the shape is stable at every level.
     *
     * @param project the project
     * @return the metadata object
     */
    public static ObjectNode projectMetadata(JIPipeProject project) {
        ObjectNode metadata = mapper.createObjectNode();
        metadata.put("description", project.getMetadata().getDescription() != null
                ? project.getMetadata().getDescription().toPlainText() : "");
        metadata.put("license", StringUtils.nullToEmpty(project.getMetadata().getLicense()));
        metadata.put("summary", project.getMetadata().getSummary() != null
                ? project.getMetadata().getSummary().toPlainText() : "");
        metadata.put("website", StringUtils.nullToEmpty(project.getMetadata().getWebsite()));
        metadata.put("citation", StringUtils.nullToEmpty(project.getMetadata().getCitation()));
        metadata.set("authors", authorsToArray(project.getMetadata().getAuthors()));
        metadata.set("acknowledgements", authorsToArray(project.getMetadata().getAcknowledgements()));
        ObjectNode globalParameters = metadata.putObject("globalParameters");
        for (JIPipeParameterAccess access : project.getMetadata().getGlobalParameters().getParameters().values()) {
            String key = access.getKey();
            if (key == null || key.startsWith("jipipe:") || key.startsWith("jipipe-ui:")) continue;
            Object value = access.get(Object.class);
            globalParameters.put(key, value != null ? value.toString() : "null");
        }
        return metadata;
    }

    /**
     * Converts the authors or acknowledgements list of the project metadata
     * into the response array. Every string field is emitted as an empty
     * string when unset (never an omitted key) and the booleans are always
     * present, so the shape is stable at every level. Moved here from
     * InfoOperations so the metadata block lives next to its only consumers.
     */
    private static ArrayNode authorsToArray(JIPipeAuthorMetadata.List authors) {
        ArrayNode array = mapper.createArrayNode();
        if (authors == null) {
            return array;
        }
        for (JIPipeAuthorMetadata author : authors) {
            ObjectNode entry = array.addObject();
            entry.put("firstName", StringUtils.nullToEmpty(author.getFirstName()));
            entry.put("lastName", StringUtils.nullToEmpty(author.getLastName()));
            entry.put("orcid", StringUtils.nullToEmpty(author.getOrcid()));
            entry.put("email", StringUtils.nullToEmpty(author.getEmail()));
            entry.put("website", StringUtils.nullToEmpty(author.getWebsite()));
            entry.put("firstAuthor", author.isFirstAuthor());
            entry.put("correspondingAuthor", author.isCorrespondingAuthor());
            ArrayNode affiliations = entry.putArray("affiliations");
            for (JIPipeOrganizationMetadata affiliation : author.getAffiliations()) {
                ObjectNode affiliationNode = affiliations.addObject();
                affiliationNode.put("name", StringUtils.nullToEmpty(affiliation.getName()));
                affiliationNode.put("ror", StringUtils.nullToEmpty(affiliation.getRor()));
                affiliationNode.put("website", StringUtils.nullToEmpty(affiliation.getWebsite()));
            }
        }
        return array;
    }

    /**
     * The file-writer filter: an output slot qualifies when its info has
     * store-to-disk enabled and the slot instance does not skip the export.
     * Input slots never qualify (store-to-disk is documented as only valid
     * for output slots).
     */
    private static boolean isFileWriterSlot(JIPipeDataSlot slot) {
        return slot.getInfo().isStoreToDisk()
                && slot instanceof JIPipeOutputDataSlot outputSlot
                && !outputSlot.isSkipExport();
    }

    /**
     * A node is a file writer when it has at least one qualifying output slot.
     */
    private static boolean isFileWriterNode(JIPipeGraphNode node) {
        for (JIPipeOutputDataSlot slot : node.getOutputSlots()) {
            if (isFileWriterSlot(slot)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Builds one node object of the query_graph response shape, emitting the
     * requested fields in the given order. Shared by queryGraph and findNodes
     * so both responses carry identical node objects.
     * The footprint fields gridWidth/gridHeight (grid cells) resolve through
     * {@link #nodeFootprint} and are omitted when the footprint cannot be
     * determined.
     *
     * @param graph           the project graph
     * @param node            the node
     * @param nodeCompartment the node's compartment UUID (may be null)
     * @param fields          the fields to emit, in emission order
     * @param footprintCache  the footprint cache serving the gridWidth/gridHeight measurements
     * @return the node object
     */
    private static ObjectNode buildGraphNodeObject(JIPipeGraph graph, JIPipeGraphNode node,
                                                   UUID nodeCompartment, List<String> fields,
                                                   NodeFootprintCache footprintCache) {
        UUID uuid = graph.getUUIDOf(node);
        String alias = graph.getAliasIdOf(node);
        Point loc = node.getNodeUILocationWithin(nodeCompartment != null ? nodeCompartment.toString() : "");
        ObjectNode n = mapper.createObjectNode();
        for (String field : fields) {
            switch (field) {
                case "id" -> n.put("id", alias != null ? alias : (uuid != null ? uuid.toString() : "?"));
                case "name" -> n.put("name", node.getName());
                case "typeId" -> n.put("typeId", node.getInfo() != null ? node.getInfo().getId() : "?");
                case "compartmentId" -> n.put("compartmentId", nodeCompartment != null ? nodeCompartment.toString() : null);
                case "uuid" -> n.put("uuid", uuid != null ? uuid.toString() : null);
                case "x" -> n.put("x", loc != null ? loc.x : 0);
                case "y" -> n.put("y", loc != null ? loc.y : 0);
                case "gridWidth", "gridHeight" -> {
                    Dimension footprint = nodeFootprint(node, footprintCache);
                    if (footprint != null) {
                        n.put(field, "gridWidth".equals(field) ? footprint.width : footprint.height);
                    }
                }
            }
        }
        return n;
    }

    /**
     * Resolves the canvas footprint of a node for the query_graph/find_nodes
     * footprint fields, following the placement validator's split: a text-box
     * canvas note reports its declared grid-width/grid-height parameters (the
     * same values query_notes reports), every other node is measured by the
     * footprint cache. Returns null when the footprint cannot be determined
     * (a node without node info, or a cache measurement failure): the caller
     * omits the fields rather than inventing values.
     *
     * @param node            the node
     * @param footprintCache  the footprint cache serving the measurements
     * @return the footprint in grid cells, or null when it cannot be determined
     */
    private static Dimension nodeFootprint(JIPipeGraphNode node, NodeFootprintCache footprintCache) {
        if (node instanceof JIPipeGraphCanvasNote canvasNote) {
            // Text-box notes declare their footprint themselves
            return new Dimension(canvasNote.getGridWidth(), canvasNote.getGridHeight());
        }
        if (node.getInfo() == null) {
            return null;
        }
        try {
            return footprintCache.footprintOf(node.getInfo());
        } catch (RuntimeException e) {
            // Unmeasurable node type: omit the fields instead of inventing values
            return null;
        }
    }

    /**
     * Normalizes an optional string filter: null stays null, blank values
     * (after trimming) are treated as omitted (null), other values are
     * trimmed.
     *
     * @param value the raw filter value (may be null)
     * @return the normalized filter value (null when omitted)
     */
    private static String normalizeFilter(String value) {
        if (value == null) return null;
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    /**
     * Resolves a compartment reference against the project's registered compartments.
     * Resolution order: (a) a well-formed UUID string that matches a registered
     * compartment, (b) the alias lookup of {@link JIPipeProject#findCompartment(String)},
     * (c) the first compartment whose display name equals the reference (case-sensitive).
     * Returns null for a null or blank reference. A well-formed UUID that matches no
     * compartment returns null (no alias or name fallback for UUID input).
     *
     * @param project the project (may be null, then null is returned)
     * @param ref     the compartment UUID, alias, or display name (may be null/blank)
     * @return the compartment or null if the reference could not be resolved
     */
    public static JIPipeProjectCompartment findCompartment(JIPipeProject project, String ref) {
        if (project == null || ref == null || ref.isBlank()) {
            return null;
        }
        UUID uuid = null;
        try {
            uuid = UUID.fromString(ref);
        } catch (IllegalArgumentException ignored) {
            // Not a UUID: resolve via alias and display name below
        }
        if (uuid != null) {
            return project.getCompartments().get(uuid);
        }
        JIPipeProjectCompartment resolved = project.findCompartment(ref);
        if (resolved != null) {
            return resolved;
        }
        for (var entry : project.getCompartments().entrySet()) {
            if (entry.getValue().getName() != null && entry.getValue().getName().equals(ref)) {
                return entry.getValue();
            }
        }
        return null;
    }

    /**
     * Resolves a compartment reference like {@link #findCompartment} but
     * throws the canonical fail-loud {@link IllegalArgumentException} (with
     * the list of known compartments) when the reference cannot be resolved.
     * Shared by the query operations so the error message contract stays
     * identical across them. Public since the wave C2 history operations
     * ({@code undo}, {@code redo}, {@code list_history}) delegate to it
     * instead of re-implementing the message locally (the single source of
     * the "Compartment not found: ..." contract; several older operation
     * files still carry their own byte-identical copies, a pre-existing
     * duplication noted for a future cleanup).
     *
     * @param project the project (must not be null)
     * @param ref     the compartment UUID, alias, or display name (must not be null or blank)
     * @return the compartment (never null)
     * @throws IllegalArgumentException if the reference cannot be resolved
     */
    public static JIPipeProjectCompartment requireCompartment(JIPipeProject project, String ref) {
        JIPipeProjectCompartment compartment = findCompartment(project, ref);
        if (compartment == null) {
            StringJoiner knownCompartments = new StringJoiner(", ");
            for (JIPipeProjectCompartment known : project.getCompartments().values()) {
                knownCompartments.add(String.valueOf(known.getName()));
            }
            throw new IllegalArgumentException("Compartment not found: '" + ref
                    + "'. Known compartments: " + knownCompartments);
        }
        return compartment;
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    static Object convertParameterValue(String value, Class<?> fieldClass) {
        if (fieldClass == String.class) {
            return value;
        }
        if (fieldClass == HTMLText.class) {
            // Full HTML passes through; plain text is wrapped into a complete
            // document (the same behavior as every other HTMLText write path)
            return new HTMLText(value);
        }
        if (fieldClass == int.class || fieldClass == Integer.class) {
            try {
                return Integer.parseInt(value.trim());
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("Invalid integer value: '" + value + "'");
            }
        }
        if (fieldClass == long.class || fieldClass == Long.class) {
            try {
                return Long.parseLong(value.trim());
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("Invalid long value: '" + value + "'");
            }
        }
        if (fieldClass == double.class || fieldClass == Double.class) {
            try {
                return Double.parseDouble(value.trim());
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("Invalid double value: '" + value + "'");
            }
        }
        if (fieldClass == float.class || fieldClass == Float.class) {
            try {
                return Float.parseFloat(value.trim());
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("Invalid float value: '" + value + "'");
            }
        }
        if (fieldClass == boolean.class || fieldClass == Boolean.class) {
            return Boolean.parseBoolean(value);
        }
        if (Enum.class.isAssignableFrom(fieldClass)) {
            return parseEnumValue(value, fieldClass);
        }
        if (Path.class.isAssignableFrom(fieldClass)) {
            return Path.of(value);
        }
        if (IntegerRange.class.isAssignableFrom(fieldClass)) {
            // The range text form is what the project file itself stores
            // ("0-9"); the Paul_Kerstin agent session (#1425) could not set a
            // batch limit with "0-1", so it skipped its 2-frame sanity run and
            // started the full run instead.
            try {
                IntegerRange.getIntegersFromRangeString(value);
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("Invalid integer range '" + value + "': " + e.getMessage()
                        + ". The format is [range];[range];... with [range] either a single integer or "
                        + "[from]-[to] (both inclusive, negative values in parentheses), e.g. 0-5;(-1)-10");
            }
            return new IntegerRange(value);
        }
        if (NumberRangeParameter.class.isAssignableFrom(fieldClass)) {
            // The min/max number range family (IntNumberRangeParameter,
            // FloatNumberRangeParameter): the project-file JSON {min, max}.
            // The #1425 audit found no accepted encoding at all for this
            // family - the same failure class as the IntegerRange one.
            try {
                return mapper.readValue(value.trim(), fieldClass);
            } catch (JsonProcessingException e) {
                throw new IllegalArgumentException("Invalid number range '" + value
                        + "': expected the project-file JSON {\"min\": number, \"max\": number} ("
                        + e.getOriginalMessage() + ")");
            }
        }
        if (fieldClass == JIPipeDataInfoRef.class) {
            // The project file serializes the reference as the plain data
            // type id; refuse unknown ids so a typo surfaces at the
            // set_parameter call, not as a run failure.
            String id = value.trim();
            if (!JIPipe.getDataTypes().hasDatatypeWithId(id)) {
                throw new IllegalArgumentException("Unknown data type id '" + value
                        + "'. Expected a registered data type id, e.g. 'jipipe:image' (list the ids with the data type registry).");
            }
            return new JIPipeDataInfoRef(id);
        }
        if (JSON_COMPOSITE_CLASSES.stream().anyMatch(c -> c.isAssignableFrom(fieldClass))) {
            // Vectors, runtime partition references, fonts, and script
            // parameters: the project-file JSON encoding, read through the
            // classes' own Jackson bindings.
            try {
                return mapper.readValue(value.trim(), fieldClass);
            } catch (JsonProcessingException e) {
                throw new IllegalArgumentException("Invalid value '" + value + "' for " + fieldClass.getSimpleName()
                        + ": expected the project-file JSON encoding (the parameter's type contract states the exact form) ("
                        + e.getOriginalMessage() + ")");
            }
        }
        if (List.class.isAssignableFrom(fieldClass)) {
            return parseListValue(value, fieldClass);
        }
        if (JIPipeOptionalParameter.class.isAssignableFrom(fieldClass)) {
            return parseOptionalParameterValue(value, fieldClass);
        }
        Object composite = AutomationOperationUtils.parseCompositeValue(value, fieldClass);
        if (composite != null) {
            return composite;
        }
        if (fieldClass != null && !fieldClass.isInstance(value)) {
            // Refuse instead of storing a raw String of the wrong type: the
            // stored value is deep-copied by every project snapshot (copy
            // construction through the parameter type info), where a type
            // mismatch throws "No such accessible constructor" and wedges
            // every later set_parameter call of the project.
            throw new IllegalArgumentException("Cannot store '" + value + "' in a parameter of type "
                    + fieldClass.getName() + ". Supported encodings: plain text, numbers, booleans, enum names, "
                    + "paths, JSON arrays for list parameters, JSON objects {\"key\": ..., \"value\": ...} "
                    + "for pair parameters (query_node reports the value in that form), and optional "
                    + "parameters take a plain content value (enables it) or the project-file JSON "
                    + "{\"enabled\": bool, \"value\"|\"content\": ...}.");
        }
        return value;
    }

    /**
     * Creates an instance of an optional parameter class (a
     * {@link JIPipeOptionalParameter} subclass, for example an import node's
     * title-annotation) from the agent's value. Two encodings:
     * <ul>
     * <li>a plain content value ENABLES the parameter and stores the content
     * (what query_node displays for an enabled optional parameter is the
     * content's text description, so what an agent reads is what it can
     * write)</li>
     * <li>the project-file JSON object {"enabled": bool, "value"|"content":
     * ...} (the shape {@link JIPipeOptionalParameter} itself serializes)
     * controls the enabled flag explicitly; "value" is a content alias</li>
     * </ul>
     * The content is converted to the content class with the same converter a
     * bare parameter of that class goes through. An object without a content
     * key keeps the default content and only sets the flag. Returns an
     * instance in every non-error case, so the caller never falls through to
     * the raw-string refusal for a supported optional type.
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private static Object parseOptionalParameterValue(String value, Class<?> fieldClass) {
        JIPipeOptionalParameter parameter;
        try {
            var constructor = fieldClass.getDeclaredConstructor();
            constructor.setAccessible(true);
            parameter = (JIPipeOptionalParameter) constructor.newInstance();
        } catch (ReflectiveOperationException e) {
            throw new IllegalArgumentException("Cannot create an instance of the optional parameter type "
                    + fieldClass.getName() + ": " + e);
        }
        String trimmed = value == null ? "" : value.trim();
        String contentValue = null;
        boolean enabled = true;
        if (trimmed.startsWith("{")) {
            JsonNode root;
            try {
                root = mapper.readTree(trimmed);
            } catch (JsonProcessingException e) {
                throw new IllegalArgumentException("Invalid optional parameter value '" + value
                        + "': expected a plain content value or the JSON {\"enabled\": bool, "
                        + "\"value\"|\"content\": ...} (" + e.getMessage() + ")");
            }
            if (!root.isObject()) {
                throw new IllegalArgumentException("Invalid optional parameter value '" + value
                        + "': expected a plain content value or the JSON {\"enabled\": bool, "
                        + "\"value\"|\"content\": ...}");
            }
            if (root.has("enabled")) {
                enabled = root.get("enabled").asBoolean();
            }
            JsonNode content = root.has("content") ? root.get("content") : root.get("value");
            if (content != null && !content.isNull()) {
                contentValue = content.isTextual() ? content.asText() : content.toString();
            }
        } else {
            contentValue = value;
        }
        parameter.setEnabled(enabled);
        if (contentValue != null) {
            Object content = convertParameterValue(contentValue, parameter.getContentClass());
            parameter.setContent(content);
        }
        return parameter;
    }

    /**
     * Parses an enum parameter value: the constant name (exact or
     * case-insensitive) or the display string ({@code toString},
     * case-insensitively). The old converter uppercased the value and called
     * {@code Enum.valueOf}, which could never match CamelCase constants - and
     * the error message advertised the toString values, which were also not
     * accepted, leaving NO valid input.
     *
     * @param value      the raw parameter value
     * @param fieldClass the enum type
     * @return the matched constant
     */
    private static Object parseEnumValue(String value, Class<?> fieldClass) {
        String trimmed = value.trim();
        Object[] constants = fieldClass.getEnumConstants();
        for (Object constant : constants) {
            if (((Enum<?>) constant).name().equals(trimmed)) {
                return constant;
            }
        }
        for (Object constant : constants) {
            if (((Enum<?>) constant).name().equalsIgnoreCase(trimmed)) {
                return constant;
            }
        }
        for (Object constant : constants) {
            if (constant.toString().equalsIgnoreCase(trimmed)) {
                return constant;
            }
        }
        StringBuilder accepted = new StringBuilder();
        for (Object constant : constants) {
            if (!accepted.isEmpty()) {
                accepted.append(", ");
            }
            accepted.append('"').append(((Enum<?>) constant).name()).append('"');
            String display = constant.toString();
            if (!display.equals(((Enum<?>) constant).name())) {
                accepted.append(" (\"").append(display).append("\")");
            }
        }
        throw new IllegalArgumentException("Invalid enum value '" + value
                + "'. Accepted values (constant or display name, case-insensitive): " + accepted);
    }

    /**
     * Parses a list-typed parameter value: a JSON array deserialized into the
     * field's type, or a single bare value wrapped into a one-element array.
     * Enum items match constant names case-insensitively (via
     * {@link #parseEnumValue}). The old converter fell through and returned
     * the raw String, which the reflection setter rejected with
     * "argument type mismatch" for every list parameter.
     * <p>
     * Items are converted one by one (not through Jackson's own collection
     * deserialization) because {@link JIPipeListParameter}'s custom
     * deserializer reads items through the global mapper, which does not
     * apply this method's lenient enum matching.
     *
     * @param value      the raw parameter value
     * @param fieldClass the list type
     * @return the parsed list
     */
    private static Object parseListValue(String value, Class<?> fieldClass) {
        String trimmed = value.trim();
        if (!trimmed.startsWith("[")) {
            trimmed = "[\"" + trimmed.replace("\\", "\\\\").replace("\"", "\\\"") + "\"]";
        }
        try {
            com.fasterxml.jackson.databind.json.JsonMapper mapper =
                    com.fasterxml.jackson.databind.json.JsonMapper.builder().build();
            Object list = mapper.readerFor(fieldClass).readValue("[]");
            JsonNode array = mapper.readTree(trimmed);
            if (list instanceof JIPipeListParameter<?> listParameter) {
                addListItems(listParameter, mapper, array);
                return list;
            }
            // A plain List field (not a JIPipeListParameter): Jackson's own
            // collection deserialization.
            return mapper.readerFor(fieldClass).readValue(trimmed);
        } catch (IOException e) {
            throw new IllegalArgumentException("Invalid list value '" + value
                    + "': expected a JSON array, for example [\"item one\",\"item two\"] ("
                    + e.getMessage() + ")");
        }
    }

    /**
     * Adds the JSON array's items to a list parameter, converting each item
     * to the list's content type (enums case-insensitively through
     * {@link #parseEnumValue}).
     */
    private static <T> void addListItems(JIPipeListParameter<T> listParameter,
                                         com.fasterxml.jackson.databind.json.JsonMapper mapper,
                                         JsonNode array) throws IOException {
        Class<T> contentClass = listParameter.getContentClass();
        for (JsonNode element : array) {
            T item;
            if (element.isTextual() && contentClass.isEnum()) {
                item = contentClass.cast(parseEnumValue(element.asText(), contentClass));
            } else if (contentClass == String.class) {
                item = contentClass.cast(element.asText());
            } else {
                item = mapper.treeToValue(element, contentClass);
            }
            listParameter.add(item);
        }
    }

    /**
     * Resolves the compartment reference of the mutating operations (add_node,
     * move_node, place_node): blank or null means "no compartment" (the add_node
     * schema's documented omit case), everything else MUST resolve through the
     * same name-aware lookup the query operations use ({@link #requireCompartment}),
     * and an unresolvable reference is refused.
     * <p>
     * Before the 2026-11-28 fix this resolver only knew UUID and alias and
     * silently returned null for anything else: an agent addressing the
     * compartment by its display name ("Analysis", as query_compartments and
     * the UI show it) had every node silently inserted WITHOUT a compartment -
     * present in the graph, invisible in every compartment canvas.
     *
     * @param ctx           the automation context
     * @param compartmentId the compartment reference (UUID, alias, or display name), or null/blank for none
     * @return the compartment UUID, or null when the reference is null or blank
     * @throws IllegalArgumentException if a non-blank reference cannot be resolved
     */
    private static UUID resolveCompartmentUUID(AutomationContext ctx, String compartmentId) {
        if (compartmentId == null || compartmentId.isBlank()) return null;
        return requireCompartment(ctx.getProject(), compartmentId).getProjectCompartmentUUID();
    }

    /**
     * Resolves the editing context of a connection mutation (add_connection, remove_connection):
     * the source node's compartment, falling back to the target node's compartment. This mirrors
     * the UI's connect convention (the source node's compartment, JIPipeDesktopGraphCanvasUI
     * connectSlot), with the fall-back covering the cross-compartment and compartment-less-source
     * cases the UI handles through its canvas editing context (the agent has no canvas to fall
     * back to). When both endpoints are compartment-less, null: the entry is unattributed. It
     * is listed in the journal but NOT restorable in production: the dock's go-to refuses an
     * unattributed entry ("the entry has no editing context") and the undo operation requires
     * a context selector, so no caller can pass a null context to the journal's go-to anymore
     * (the legacy unattributed go-to path is unreachable from the production surfaces). The
     * journal's member computation cross-lists the entry into both endpoints' compartments
     * regardless, so the target compartment is a member either way.
     *
     * @param graph      the graph the connection lives in
     * @param sourceNode the connection's source node
     * @param targetNode the connection's target node
     * @return the source node's compartment, else the target node's, else null
     */
    private static UUID connectionCompartment(JIPipeGraph graph, JIPipeGraphNode sourceNode, JIPipeGraphNode targetNode) {
        UUID source = graph.getCompartmentUUIDOf(sourceNode);
        if (source != null) {
            return source;
        }
        return graph.getCompartmentUUIDOf(targetNode);
    }
}
