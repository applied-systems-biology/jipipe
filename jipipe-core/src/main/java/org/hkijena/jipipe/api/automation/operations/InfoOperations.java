package org.hkijena.jipipe.api.automation.operations;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.api.automation.AutomationContext;
import org.hkijena.jipipe.api.automation.AutomationOperation;
import org.hkijena.jipipe.api.automation.AutomationOperationCategory;
import org.hkijena.jipipe.api.automation.AutomationSchemaSpec;
import org.hkijena.jipipe.api.automation.AutomationToolScope;
import org.hkijena.jipipe.api.automation.JIPipeAutomationAPI;
import org.hkijena.jipipe.api.nodes.JIPipeGraphNode;
import org.hkijena.jipipe.api.nodes.JIPipeNodeInfo;
import org.hkijena.jipipe.api.nodes.taxonomy.JIPipeNodeTaxonomyFunction;
import org.hkijena.jipipe.api.parameters.JIPipeParameterAccess;
import org.hkijena.jipipe.api.parameters.JIPipeParameterTree;
import org.hkijena.jipipe.api.project.JIPipeProject;
import org.hkijena.jipipe.api.project.jipx.JIPipeProjectFairCheck;
import org.hkijena.jipipe.plugins.parameters.api.enums.EnumParameterSettings;
import org.hkijena.jipipe.plugins.parameters.api.enums.JIPipeEnumItemInfoRenderTarget;
import org.hkijena.jipipe.plugins.parameters.api.enums.JIPipeEnumParameterItemInfo;
import org.hkijena.jipipe.plugins.parameters.library.markup.HTMLText;
import org.hkijena.jipipe.utils.DocumentationUtils;
import org.hkijena.jipipe.utils.StringUtils;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Built-in info operations: project summary, FAIR check, project report, algorithm catalog,
 * and node documentation.
 */
public class InfoOperations {

    private static final ObjectMapper mapper = new ObjectMapper();

    /**
     * Maximum number of catalog entries returned by list_algorithms before truncation.
     */
    private static final int LIST_ALGORITHMS_LIMIT = 200;

    /**
     * Fixed heading level of get_project_report: the report mirrors the Project Report UI,
     * whose top level is heading level 3.
     */
    private static final int REPORT_HEADING_LEVEL = 3;

    /**
     * Inline cap of get_project_report: responses without save-to refuse reports above this
     * length instead of truncating them. Package-visible for the boundary test.
     */
    static final int INLINE_CAP_CHARS = 100_000;

    private static ObjectNode error(String message) {
        return mapper.createObjectNode().put("error", message);
    }

    private static String textOrNull(JsonNode params, String field) {
        return params.has(field) && !params.get(field).isNull() ? params.get(field).asText() : null;
    }

    /**
     * Renders the project report text and applies the get_project_report response contract.
     * Package-visible seam so the inline cap boundary is testable without a context. The
     * rendered text mirrors the Project Report UI (compartments, nodes, connections, and
     * non-default parameters) at the fixed heading level {@link #REPORT_HEADING_LEVEL}. A
     * non-blank save-to that resolves inside the allowed roots
     * ({@link AutomationOperationUtils#resolveWriteTarget}, the same machinery as the
     * screenshot save-to) is written as UTF-8 and only the path and size are returned, never
     * the inline text (size contract); a refused target returns the guard's error naming the
     * roots. Without save-to, reports of at most {@link #INLINE_CAP_CHARS} characters are
     * returned inline with truncated=false; longer reports are refused with an error naming
     * the actual size and advising save-to. The cap is a hard refusal, never a truncation:
     * exactly the cap still inlines.
     */
    static JsonNode renderReport(JIPipeProject project, String saveTo) {
        StringBuilder stringBuilder = new StringBuilder();
        project.getTextDescription(stringBuilder, REPORT_HEADING_LEVEL);
        String report = stringBuilder.toString();
        if (saveTo != null && !saveTo.isBlank()) {
            try {
                AutomationOperationUtils.TargetPath resolved = AutomationOperationUtils.resolveWriteTarget(
                        project, "save-to", saveTo.trim());
                if (resolved.path() == null) {
                    return error(resolved.errorMessage());
                }
                Path target = resolved.path();
                if (target.getParent() != null) {
                    Files.createDirectories(target.getParent());
                }
                Files.writeString(target, report, StandardCharsets.UTF_8);
                ObjectNode data = mapper.createObjectNode();
                data.put("savedTo", target.toString());
                data.put("sizeBytes", Files.size(target));
                return data;
            } catch (Exception e) {
                return error("Failed to save project report: " + e.getMessage());
            }
        }
        if (report.length() > INLINE_CAP_CHARS) {
            return error("The rendered project report is " + report.length() + " characters, above the inline cap of "
                    + INLINE_CAP_CHARS + " characters. Use the save-to parameter to write the full report to a file "
                    + "inside an allowed export root (the jipipe-mcp-export directory in the system temp directory, "
                    + "or the project work directory).");
        }
        ObjectNode data = mapper.createObjectNode();
        data.put("report", report);
        data.put("truncated", false);
        return data;
    }

    /**
     * Renders the taxonomy path(s) of a node as human-readable function chains,
     * e.g. "Images > Filtering". The first entry is the primary function.
     */
    private static List<String> taxonomyPaths(JIPipeNodeInfo info) {
        Set<JIPipeNodeTaxonomyFunction> functions = new LinkedHashSet<>();
        if (info.getPrimaryFunction() != null) {
            functions.add(info.getPrimaryFunction());
        }
        functions.addAll(info.getSecondaryFunctions());
        List<String> paths = new ArrayList<>();
        for (JIPipeNodeTaxonomyFunction function : functions) {
            Deque<String> names = new ArrayDeque<>();
            for (JIPipeNodeTaxonomyFunction current = function; current != null; current = current.getParent()) {
                names.push(current.getName());
            }
            paths.add(String.join(" > ", names));
        }
        return paths;
    }

    /**
     * Adds the taxonomy function paths of a node info to an array field.
     */
    private static void putFunctions(ObjectNode node, String field, JIPipeNodeInfo info) {
        ArrayNode functions = node.putArray(field);
        for (String path : taxonomyPaths(info)) {
            functions.add(path);
        }
    }

    /**
     * Converts a plain-text parameter description to text without HTML markup.
     * Parameter descriptions are plain strings that may still contain HTML tags or entities.
     */
    private static String parameterDescriptionToText(String description) {
        if (description == null || description.isEmpty()) {
            return "";
        }
        return new HTMLText(description).toPlainText();
    }

    /**
     * Node bookkeeping keys are hidden from the agent docs. Everything else
     * with a {@code jipipe:} prefix is a REAL workflow setting: the batch
     * generation ({@code jipipe:data-batch-generation/...}, the merging
     * semantics), adaptive parameters, custom expression variables - the old
     * blanket "jipipe:" filter hid exactly the parameters the batch-focused
     * agent sessions needed.
     */
    private static boolean isInternalParameterKey(String key) {
        if (key == null) {
            return true;
        }
        return key.startsWith("jipipe:node:")
                || key.startsWith("jipipe:ui:")
                || key.startsWith("jipipe-ui:")
                || key.startsWith("jipipe:compartment:")
                || key.equals("jipipe:algorithm:enabled")
                || key.equals("jipipe:algorithm:pass-through")
                || key.equals("jipipe:algorithm:runtime-partition");
    }

    /**
     * Enum parameters list their accepted values: the constant name (what
     * set_parameter matches, case-insensitively), the UI label, and - when
     * the enum carries {@link EnumParameterSettings} item info - the tooltip
     * the desktop editor shows (for example the column matching strategies
     * "All into one batch" and "Custom grouping columns"). Without item info
     * the label falls back to toString and no description is written.
     */
    private static void putEnumValues(JIPipeParameterAccess access, ObjectNode entry) {
        Class<?> fieldClass = access.getFieldClass();
        if (fieldClass == null || !fieldClass.isEnum()) {
            return;
        }
        JIPipeEnumParameterItemInfo itemInfo = null;
        EnumParameterSettings settings = fieldClass.getAnnotation(EnumParameterSettings.class);
        if (settings != null && settings.itemInfo() != null) {
            try {
                itemInfo = settings.itemInfo().getDeclaredConstructor().newInstance();
            } catch (Exception ignored) {
                // No item info: fall back to names and toString labels
            }
        }
        ArrayNode values = entry.putArray("values");
        for (Object constant : fieldClass.getEnumConstants()) {
            Enum<?> value = (Enum<?>) constant;
            ObjectNode v = values.addObject();
            v.put("name", value.name());
            String label = null;
            String description = null;
            if (itemInfo != null) {
                try {
                    label = itemInfo.getLabel(value, JIPipeEnumItemInfoRenderTarget.Unspecified);
                    description = itemInfo.getTooltip(value, JIPipeEnumItemInfoRenderTarget.Unspecified);
                } catch (Exception ignored) {
                    // Defensive: item info is UI-bound and may not expect
                    // every render target or value
                }
            }
            if (StringUtils.isNullOrEmpty(label)) {
                try {
                    label = value.toString();
                } catch (Exception ignored) {
                    label = null;
                }
            }
            v.put("label", StringUtils.orElse(label, value.name()));
            if (!StringUtils.isNullOrEmpty(description)) {
                v.put("description", parameterDescriptionToText(description));
            }
        }
    }

    /**
     * The parameter's description, followed by the parameter TYPE's own
     * documentation (for example TableColumnSourceExpressionParameter's
     * select-existing-column / generate-per-row contract and its quoting
     * rules). The type contract is what the desktop parameter editor shows
     * for these parameters, and without it the agent-facing docs describe
     * WHAT the parameter is for but not HOW to write its value.
     */
    private static String parameterTypeDocs(JIPipeParameterAccess access) {
        StringBuilder builder = new StringBuilder(parameterDescriptionToText(access.getDescription()));
        String typeDocs = findParameterTypeDocs(access.getFieldClass());
        if (!StringUtils.isNullOrEmpty(typeDocs)) {
            String plain = parameterDescriptionToText(typeDocs);
            if (!plain.isEmpty() && !builder.toString().contains(plain)) {
                if (builder.length() > 0) {
                    builder.append(" ");
                }
                builder.append(plain);
            }
        }
        return builder.toString();
    }

    /**
     * The type contract of a parameter field class: the class's own
     * documentation, or - when the class itself carries none - the nearest
     * ancestor's (parameter classes frequently extend a documented base, for
     * example an expression subclass over JIPipeExpressionParameter).
     * {@code null} when no class in the chain carries a contract.
     */
    public static String findParameterTypeDocs(Class<?> fieldClass) {
        if (fieldClass == null) {
            return null;
        }
        for (Class<?> current = fieldClass; current != null && current != Object.class; current = current.getSuperclass()) {
            String docs = DocumentationUtils.getDocumentationDescription(current);
            if (!StringUtils.isNullOrEmpty(docs)) {
                return docs.trim();
            }
        }
        return null;
    }

    /**
     * Appends the documented parameter GROUPS (sub-collections like a plot
     * node's "Input columns") to the parameters list. Their documentation
     * explains the contract of the leaf parameters inside them (for example
     * how to select an existing table column), and without this entry the
     * agent-facing docs never carried that contract. Entries are appended
     * after the leaves so existing consumers keep seeing the leaves first.
     */
    private static void putParameterGroupDocs(JIPipeParameterTree tree, ArrayNode parameters) {
        Deque<JIPipeParameterTree.Node> pending = new ArrayDeque<>();
        pending.push(tree.getRoot());
        Set<String> emitted = new HashSet<>();
        while (!pending.isEmpty()) {
            JIPipeParameterTree.Node node = pending.pop();
            for (JIPipeParameterTree.Node child : node.getChildren().values()) {
                pending.push(child);
            }
            if (node.getParent() == null) {
                continue;
            }
            String key = String.join("/", node.getPath());
            String description = node.getDescription() != null && node.getDescription().toPlainText() != null
                    ? node.getDescription().toPlainText().trim() : "";
            if (description.isEmpty() || !emitted.add(key)) {
                continue;
            }
            ObjectNode p = parameters.addObject();
            p.put("key", key);
            p.put("name", node.getName() != null ? node.getName() : key);
            p.put("description", parameterDescriptionToText(description));
            p.put("type", "(parameters)");
        }
    }

    public static class GetProjectInfo implements AutomationOperation {
        @Override
        public String getId() {
            return "get_project_info";
        }

        @Override
        public String getDescription() {
            return "Get a project summary: name, file path, compartments with node counts, metadata, and cache size";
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
                return mapper.createObjectNode().put("error", "No project loaded");
            }
            ObjectNode data = mapper.createObjectNode();
            String name = project.getMetadata().getName();
            if (name == null || name.isBlank()) {
                name = project.getProjectFile() != null
                        ? project.getProjectFile().getFileName().toString() : "Untitled";
            }
            data.put("name", name);
            data.put("path", project.getProjectFile() != null ? project.getProjectFile().toString() : null);
            ArrayNode compartments = data.putArray("compartments");
            int totalNodes = 0;
            for (var entry : project.getCompartments().entrySet()) {
                int nodeCount = project.getGraph().getNodesWithinCompartment(entry.getKey()).size();
                totalNodes += nodeCount;
                ObjectNode comp = compartments.addObject();
                comp.put("id", entry.getKey().toString());
                comp.put("name", entry.getValue().getName());
                comp.put("nodeCount", nodeCount);
            }
            data.put("compartmentCount", compartments.size());
            data.put("nodeCount", totalNodes);
            data.set("metadata", JIPipeAutomationAPI.projectMetadata(project));
            ObjectNode cache = data.putObject("cache");
            cache.put("entries", project.getCache().size());
            return data;
        }
    }

    /**
     * FAIR-readiness query (feature #1383): the metadata-level pre-save check for
     * sharing a project. Delegates to {@link JIPipeProjectFairCheck}, whose item
     * strings are passed through verbatim so their stable machine-readable
     * prefixes ("License -", "Summary -", "Authors -") stay matchable.
     */
    public static class CheckFair implements AutomationOperation {
        @Override
        public String getId() {
            return "check_fair";
        }

        @Override
        public String getDescription() {
            return "Check the FAIR-readiness of the current project metadata (pre-save check): returns fair and the list of missing items. "
                    + "Fix items with set_project_metadata: license fixes a \"License -\" item, summary fixes a \"Summary -\" item, "
                    + "authors fixes an \"Authors -\" item. The missing strings are passed through verbatim from the checker and start with "
                    + "stable, machine-readable prefixes (\"License -\", \"Summary -\", \"Authors -\") for exact matching";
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
                return mapper.createObjectNode().put("error", "No project loaded");
            }
            List<String> missing = JIPipeProjectFairCheck.missing(project);
            ObjectNode data = mapper.createObjectNode();
            data.put("fair", missing.isEmpty());
            ArrayNode missingItems = data.putArray("missing");
            for (String item : missing) {
                missingItems.add(item);
            }
            return data;
        }
    }

    public static class ListAlgorithms implements AutomationOperation {
        @Override
        public String getId() {
            return "list_algorithms";
        }

        @Override
        public String getDescription() {
            return "List the algorithm catalog (registered node types) with id, name, description, and taxonomy functions";
        }

        private static final AutomationSchemaSpec SPEC = AutomationSchemaSpec.object()
                .string("query", "Optional filter matched case-insensitively against node type name and id; omit to list the full catalog")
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
        public AutomationToolScope getToolScope() {
            return AutomationToolScope.INSTANCE_GLOBAL;
        }

        @Override
        public JsonNode execute(AutomationContext ctx, JsonNode params) {
            String query = params.has("query") ? params.get("query").asText() : null;
            String lowerQuery = query != null && !query.isBlank() ? query.toLowerCase() : null;
            List<JIPipeNodeInfo> matches = new ArrayList<>();
            for (JIPipeNodeInfo info : JIPipe.getNodes().getRegisteredNodeInfos().values()) {
                String name = info.getName() != null ? info.getName() : info.getId();
                if (lowerQuery == null
                        || name.toLowerCase().contains(lowerQuery)
                        || info.getId().toLowerCase().contains(lowerQuery)) {
                    matches.add(info);
                }
            }
            matches.sort(Comparator.comparing(JIPipeNodeInfo::getId));
            ObjectNode data = mapper.createObjectNode();
            ArrayNode algorithms = data.putArray("algorithms");
            int count = Math.min(matches.size(), LIST_ALGORITHMS_LIMIT);
            for (int i = 0; i < count; i++) {
                JIPipeNodeInfo info = matches.get(i);
                ObjectNode entry = algorithms.addObject();
                entry.put("id", info.getId());
                entry.put("name", info.getName() != null ? info.getName() : info.getId());
                entry.put("description", info.getDescription() != null ? info.getDescription().toPlainText() : "");
                putFunctions(entry, "functions", info);
            }
            data.put("totalMatches", matches.size());
            data.put("truncated", matches.size() > LIST_ALGORITHMS_LIMIT);
            return data;
        }
    }

    public static class GetNodeDocs implements AutomationOperation {
        @Override
        public String getId() {
            return "get_node_docs";
        }

        @Override
        public String getDescription() {
            return "Get documentation for a node type: description, taxonomy functions, and parameter docs. Parameter "
                    + "entries carry the storage-path key (the exact key set_parameter resolves), the type, and for enum "
                    + "parameters the accepted values (name as set_parameter accepts it case-insensitively, UI label, and "
                    + "description where available)";
        }

        private static final AutomationSchemaSpec SPEC = AutomationSchemaSpec.object()
                .string("node-id", "Registered node type id, as returned by list_algorithms").required()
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
        public AutomationToolScope getToolScope() {
            return AutomationToolScope.INSTANCE_GLOBAL;
        }

        @Override
        public JsonNode execute(AutomationContext ctx, JsonNode params) {
            String nodeType = params.get("node-id").asText();
            if (!JIPipe.getNodes().hasNodeInfoWithId(nodeType)) {
                return mapper.createObjectNode().put("error", "Unknown node type: " + nodeType);
            }
            JIPipeNodeInfo info = JIPipe.getNodes().getInfoById(nodeType);
            ObjectNode data = mapper.createObjectNode();
            data.put("id", info.getId());
            data.put("name", info.getName() != null ? info.getName() : info.getId());
            data.put("description", info.getDescription() != null ? info.getDescription().toPlainText() : "");
            putFunctions(data, "functions", info);
            ArrayNode parameters = data.putArray("parameters");
            try {
                JIPipeGraphNode instance = info.newInstance();
                JIPipeParameterTree tree = new JIPipeParameterTree(instance);
                // The keys are the STORAGE PATHS (the full parameter tree path,
                // e.g. "input-columns/Value"): the exact keys set_parameter
                // resolves. The access's own key is the local name (e.g.
                // "Value") and does not round-trip (the transcript-7 plot
                // session tried the bare keys and failed on every one).
                for (Map.Entry<String, JIPipeParameterAccess> entry : tree.getParameters().entrySet()) {
                    String key = entry.getKey();
                    if (isInternalParameterKey(key)) continue;
                    JIPipeParameterAccess access = entry.getValue();
                    ObjectNode p = parameters.addObject();
                    p.put("key", key);
                    p.put("name", access.getName() != null ? access.getName() : key);
                    p.put("description", parameterTypeDocs(access));
                    p.put("type", access.getFieldClass() != null ? access.getFieldClass().getSimpleName() : "?");
                    putEnumValues(access, p);
                }
                putParameterGroupDocs(tree, parameters);
            } catch (Exception e) {
                // Node could not be instantiated in this environment: return the docs without parameters
            }
            return data;
        }
    }

    /**
     * Project report query: the Project Report UI's text, with an inline cap and a rooted
     * save-to alternative for large projects.
     */
    public static class GetProjectReport implements AutomationOperation {
        @Override
        public String getId() {
            return "get_project_report";
        }

        @Override
        public String getDescription() {
            return "Get the project report: the text of the Project Report UI (compartments with their nodes, "
                    + "connections, and non-default parameters), rendered at fixed heading level 3. Reports of at "
                    + "most 100000 characters are returned inline in the report field; truncated is always false "
                    + "because the cap refuses oversized reports instead of truncating them. For a larger report, "
                    + "or to keep the text, pass save-to: the full report is written as a UTF-8 text file and only "
                    + "savedTo and sizeBytes are returned. The optional save-to target must point inside an allowed "
                    + "export root: the jipipe-mcp-export directory in the system temp directory, or the project "
                    + "work directory. Targets outside these roots are refused (error naming the roots); a blank "
                    + "save-to falls back to the inline response";
        }

        private static final AutomationSchemaSpec SPEC = AutomationSchemaSpec.object()
                .string("save-to", "Optional file path to save the full report to as a UTF-8 text file; must be inside an allowed export root (the jipipe-mcp-export directory in the system temp directory, or the project work directory). Targets outside these roots are refused (error naming the roots). Blank or omitted: the report is returned inline, subject to the inline cap stated in the operation description")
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
            JIPipeProject project = ctx.getProject();
            if (project == null) {
                return error("No project loaded");
            }
            return renderReport(project, textOrNull(params, "save-to"));
        }
    }
}
