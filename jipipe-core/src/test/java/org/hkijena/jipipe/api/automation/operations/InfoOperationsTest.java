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
import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.api.AddJIPipeDocumentationDescription;
import org.hkijena.jipipe.api.JIPipeProgressInfo;
import org.hkijena.jipipe.api.automation.AutomationContext;
import org.hkijena.jipipe.api.automation.AutomationOperationRegistry;
import org.hkijena.jipipe.api.automation.InstrumentationEventBus;
import org.hkijena.jipipe.api.automation.InstrumentationJobManager;
import org.hkijena.jipipe.api.automation.JIPipeAutomationAPI;
import org.hkijena.jipipe.api.data.JIPipeData;
import org.hkijena.jipipe.api.nodes.AddJIPipeInputSlot;
import org.hkijena.jipipe.api.nodes.AddJIPipeOutputSlot;
import org.hkijena.jipipe.api.nodes.JIPipeGraphNode;
import org.hkijena.jipipe.api.nodes.JIPipeNodeInfo;
import org.hkijena.jipipe.api.nodes.JIPipeGraphNodeRunContext;
import org.hkijena.jipipe.api.nodes.algorithm.JIPipeSimpleIteratingAlgorithm;
import org.hkijena.jipipe.api.nodes.iterationstep.JIPipeIterationContext;
import org.hkijena.jipipe.api.nodes.iterationstep.JIPipeSingleIterationStep;
import org.hkijena.jipipe.api.parameters.JIPipeParameter;
import org.hkijena.jipipe.api.parameters.JIPipeParameterTree;
import org.hkijena.jipipe.api.project.JIPipeProject;
import org.hkijena.jipipe.JIPipeMutableDependency;
import org.hkijena.jipipe.plugins.parameters.library.primitives.optional.OptionalDataAnnotationNameParameter;
import org.hkijena.jipipe.plugins.parameters.library.primitives.optional.OptionalTextAnnotationNameParameter;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Tests the info operations: get_project_info, list_algorithms, and get_node_docs.
 */
public class InfoOperationsTest {

    private static final ObjectMapper mapper = new ObjectMapper();

    /**
     * A minimal node whose parameter is an {@link OptionalTextAnnotationNameParameter}:
     * the same parameter type the hyperstack splitter's target-dimension-annotation
     * uses (the #1425 failure).
     */
    @AddJIPipeInputSlot(value = JIPipeData.class, name = "Input", create = true)
    @AddJIPipeOutputSlot(value = JIPipeData.class, name = "Output", create = true)
    public static class AnnotationNameDocsNode extends JIPipeSimpleIteratingAlgorithm {
        private OptionalTextAnnotationNameParameter annotationName = new OptionalTextAnnotationNameParameter();

        public AnnotationNameDocsNode(JIPipeNodeInfo info) {
            super(info);
        }

        public AnnotationNameDocsNode(AnnotationNameDocsNode other) {
            super(other);
        }

        @Override
        protected void runIteration(JIPipeSingleIterationStep iterationStep, JIPipeIterationContext iterationContext,
                                    JIPipeGraphNodeRunContext runContext, JIPipeProgressInfo progressInfo) {
            iterationStep.addOutputData(getFirstOutputSlot(), iterationStep.getInputData(getFirstInputSlot(), JIPipeData.class, progressInfo), progressInfo);
        }

        @JIPipeParameter("annotation-name")
        public OptionalTextAnnotationNameParameter getAnnotationName() {
            return annotationName;
        }

        @JIPipeParameter("annotation-name")
        public void setAnnotationName(OptionalTextAnnotationNameParameter annotationName) {
            this.annotationName = annotationName;
        }
    }

    private static final String ANNOTATION_NAME_DOCS_NODE_ID = "test-annotation-name-docs-node";

    @BeforeAll
    static void ensureJIPipe() {
        JIPipe.ensureInstance();
        if (!JIPipe.getNodes().hasNodeInfoWithId(ANNOTATION_NAME_DOCS_NODE_ID)) {
            JIPipe.getNodes().register(
                    new org.hkijena.jipipe.api.nodes.infos.JIPipeJavaNodeInfo(ANNOTATION_NAME_DOCS_NODE_ID, AnnotationNameDocsNode.class),
                    new JIPipeMutableDependency("annotation-name-docs-test", "1.0.0", "annotation-name-docs-test"));
        }
    }

    private static AutomationContext createContext(JIPipeProject project) {
        InstrumentationEventBus eventBus = new InstrumentationEventBus();
        InstrumentationJobManager jobManager = new InstrumentationJobManager(eventBus, "test");
        return new AutomationContext(project, "test", new JIPipeProgressInfo(), eventBus, jobManager);
    }

    /**
     * Returns the ID of any registered node type that has visible parameters, or null.
     */
    private static String findNodeTypeIdWithParameters() {
        for (JIPipeNodeInfo info : JIPipe.getNodes().getRegisteredNodeInfos().values()) {
            try {
                JIPipeGraphNode node = info.newInstance();
                boolean hasParameter = JIPipeParameterTree.getParameters(node).keySet().stream()
                        .anyMatch(key -> !key.startsWith("jipipe:") && !key.startsWith("jipipe-ui:"));
                if (hasParameter) {
                    return info.getId();
                }
            } catch (Exception ignored) {
                // Uninstantiable node types are skipped
            }
        }
        return null;
    }

    /**
     * Returns the ID of any registered node type, or null.
     */
    private static String findAnyNodeTypeId() {
        for (JIPipeNodeInfo info : JIPipe.getNodes().getRegisteredNodeInfos().values()) {
            return info.getId();
        }
        return null;
    }

    @Test
    void getNodeDocsReturnsNameAndParametersForNodeWithParameters() {
        String typeId = findNodeTypeIdWithParameters();
        assumeTrue(typeId != null, "no node type with parameters found in this environment");

        ObjectNode params = mapper.createObjectNode();
        params.put("node-id", typeId);
        JsonNode result = new InfoOperations.GetNodeDocs().execute(createContext(null), params);

        assertFalse(result.has("error"), "a registered node id must not produce an error");
        assertNotNull(result.get("name").asText(), "name must be present");
        assertFalse(result.get("name").asText().isEmpty(), "name must be non-empty");
        assertTrue(result.has("parameters"), "parameters array must be present");
        assertTrue(result.get("parameters").isArray());
        assertTrue(result.get("parameters").size() > 0, "a node with parameters must list them");
        JsonNode first = result.get("parameters").get(0);
        assertFalse(first.get("key").asText().isEmpty(), "parameter entries must have a key");
        assertNotNull(first.get("type").asText(), "parameter entries must have a type");
        assertFalse(result.get("description").asText().contains("<"), "description must be plain text");
    }

    @Test
    void getNodeDocsReturnsErrorForUnknownId() {
        ObjectNode params = mapper.createObjectNode();
        params.put("node-id", "no-such-node-type-exists");
        JsonNode result = new InfoOperations.GetNodeDocs().execute(createContext(null), params);

        assertTrue(result.has("error"), "an unknown node id must return an error field");
    }

    /**
     * The transcript-7 plot failure: the parameter GROUPS (e.g. a plot node's
     * "Input columns" collection) carry the documentation that explains their
     * leaf parameters (select an existing column by name, generate one per
     * row). get_node_docs listed only the leaves, so the group contract never
     * reached the agent. Documented groups must appear as parameter entries
     * with their own key, name, and description.
     */
    @Test
    void getNodeDocsListsDocumentedParameterGroups() {
        String typeId = findNodeTypeIdWithDocumentedGroup();
        assumeTrue(typeId != null, "no node type with a documented parameter group found in this environment");

        ObjectNode params = mapper.createObjectNode();
        params.put("node-id", typeId);
        JsonNode result = new InfoOperations.GetNodeDocs().execute(createContext(null), params);

        boolean found = false;
        for (JsonNode entry : result.get("parameters")) {
            if ("jipipe:data-batch-generation".equals(entry.get("key").asText())) {
                found = true;
                assertTrue(entry.get("description").asText().contains("iteration"),
                        "the group entry carries the group's documentation: " + entry);
            }
        }
        assertTrue(found, "a documented parameter group must appear in the parameters: " + result.get("parameters"));
    }

    /**
     * The transcript-7 enum guessing: the agent tried "Custom" for the merge
     * node's annotation matching method, but the accepted constant name is
     * "CustomExpression". Enum parameters must list their accepted values:
     * the constant name (what set_parameter matches case-insensitively) and
     * the UI label (toString). JIPipeTextAnnotationMatchingMethod carries no
     * item info, so no description keys appear.
     */
    @Test
    void getNodeDocsEnumValuesFallBackToNames() {
        ObjectNode params = mapper.createObjectNode();
        params.put("node-id", "parameters-merge");
        JsonNode result = new InfoOperations.GetNodeDocs().execute(createContext(null), params);
        assumeTrue(!result.has("error"), "parameters-merge must be registered in this environment");

        JsonNode entry = findParameterEntry(result, "jipipe:data-batch-generation/annotation-matching-method");
        assertNotNull(entry, "the enum parameter must be documented: " + result.get("parameters"));
        JsonNode values = entry.get("values");
        assertNotNull(values, "an enum parameter must list its values: " + entry);

        JsonNode customExpression = findValue(values, "CustomExpression");
        assertNotNull(customExpression, "CustomExpression must be listed: " + values);
        assertEquals("Use custom expression", customExpression.get("label").asText());
        assertFalse(customExpression.has("description"), "no item info: no description key: " + customExpression);

        JsonNode exactMatch = findValue(values, "ExactMatch");
        assertNotNull(exactMatch, "ExactMatch must be listed: " + values);
        assertEquals("Match values exactly", exactMatch.get("label").asText());
    }

    private static JsonNode findParameterEntry(JsonNode docs, String key) {
        for (JsonNode entry : docs.get("parameters")) {
            if (key.equals(entry.get("key").asText())) {
                return entry;
            }
        }
        return null;
    }

    private static JsonNode findValue(JsonNode values, String name) {
        for (JsonNode value : values) {
            if (name.equals(value.get("name").asText())) {
                return value;
            }
        }
        return null;
    }

    /**
     * Parameter field classes frequently extend a documented base (for
     * example an expression subclass over JIPipeExpressionParameter): the
     * type-doc resolution walks the superclass chain to the nearest
     * contract.
     */
    @Test
    void typeDocsResolveThroughTheSuperclassChain() {
        @AddJIPipeDocumentationDescription(description = "The base contract.")
        class DocumentedBase {
        }
        class UndocumentedSub extends DocumentedBase {
        }

        assertEquals("The base contract.", InfoOperations.findParameterTypeDocs(UndocumentedSub.class),
                "the subclass inherits the nearest ancestor's contract");
        assertEquals("The base contract.", InfoOperations.findParameterTypeDocs(DocumentedBase.class),
                "the documented class carries its own contract");
        assertNull(InfoOperations.findParameterTypeDocs(Object.class),
                "no contract anywhere in the chain: null");
    }

    /**
     * The #1425 follow-up: the agent set the hyperstack splitter's
     * target-dimension-annotation to '"Frame"' - with literal quotes -
     * because nothing told it the value form, while other annotation-working
     * parameters (plot columns, slice locations) ARE expressions with their
     * own quoting rules. get_node_docs appends the parameter TYPE's own
     * contract to every parameter description, so the annotation-name
     * parameter types must carry a contract that states the plain-name rule;
     * an agent that looks up the type then reads the value form.
     */
    @Test
    void annotationNameParameterTypesCarryAValueFormContract() {
        String textDocs = InfoOperations.findParameterTypeDocs(OptionalTextAnnotationNameParameter.class);
        assertNotNull(textDocs, "the text annotation-name type must carry a type contract");
        assertTrue(textDocs.toLowerCase().contains("annotation name"),
                "the contract must name what the value is: " + textDocs);
        assertTrue(textDocs.toLowerCase().contains("not an expression"),
                "the contract must state that the name is not an expression: " + textDocs);
        assertTrue(textDocs.toLowerCase().contains("quote"),
                "the contract must warn about quotes: " + textDocs);

        String dataDocs = InfoOperations.findParameterTypeDocs(OptionalDataAnnotationNameParameter.class);
        assertNotNull(dataDocs, "the data annotation-name type must carry a type contract");
        assertTrue(dataDocs.toLowerCase().contains("not an expression"),
                "the data contract must also state the value form: " + dataDocs);
    }

    /**
     * The end-to-end check for the contract above: get_node_docs is what the
     * agent actually reads, and it must carry the annotation-name type
     * contract in the parameter's description - not only in the helper the
     * previous test pins. This is the exact parameter type of the hyperstack
     * splitter's target-dimension-annotation (the #1425 failure).
     */
    @Test
    void getNodeDocsCarriesTheAnnotationNameTypeContractToTheAgent() {
        ObjectNode params = mapper.createObjectNode();
        params.put("node-id", ANNOTATION_NAME_DOCS_NODE_ID);
        JsonNode result = new InfoOperations.GetNodeDocs().execute(createContext(null), params);

        assertFalse(result.has("error"), "a registered node id must not produce an error");
        JsonNode parameter = null;
        for (JsonNode entry : result.get("parameters")) {
            if ("annotation-name".equals(entry.get("key").asText())) {
                parameter = entry;
                break;
            }
        }
        assertNotNull(parameter, "the node must document the annotation-name parameter");
        String description = parameter.get("description").asText();
        assertTrue(description.contains("not an expression"),
                "the agent-facing description must state the value form: " + description);
        assertTrue(description.contains("annotation name"),
                "the agent-facing description must name what the value is: " + description);
        assertTrue(description.contains("quote"),
                "the agent-facing description must warn about quotes: " + description);
    }

    /**
     * query_node is the agent's first stop (the read-before-you-edit rule),
     * and its include-docs flag must carry the same type contract that
     * get_node_docs carries: a contract that only appears in a second
     * operation the agent must know to call is a contract the agent does not
     * read.
     */
    @Test
    void queryNodeWithDocsCarriesTheAnnotationNameTypeContract() {
        JIPipeProject project = new JIPipeProject();
        JIPipeGraphNode node = JIPipe.createNode(ANNOTATION_NAME_DOCS_NODE_ID);
        project.getGraph().insertNode(node, null);
        AutomationContext ctx = createContext(project);

        JsonNode result = JIPipeAutomationAPI.queryNode(ctx, project.getGraph().getAliasIdOf(node), true);

        JsonNode parameter = result.get("parameters").get("annotation-name");
        assertNotNull(parameter, "the node must report the annotation-name parameter");
        assertTrue(parameter.has("description"), "include-docs must add the description field");
        String description = parameter.get("description").asText();
        assertTrue(description.contains("not an expression"),
                "query_node's include-docs must carry the type contract: " + description);
    }

    /**
     * A node whose parameter tree contains a documented sub-collection under
     * the key {@code jipipe:data-batch-generation} (the iteration step
     * generation settings, documented on every iterating algorithm).
     */
    private static String findNodeTypeIdWithDocumentedGroup() {
        for (JIPipeNodeInfo info : JIPipe.getNodes().getRegisteredNodeInfos().values()) {
            try {
                JIPipeGraphNode node = info.newInstance();
                if (JIPipeParameterTree.getParameters(node).keySet().stream()
                        .anyMatch(key -> key.startsWith("jipipe:data-batch-generation"))) {
                    return info.getId();
                }
            } catch (Exception ignored) {
                // Uninstantiable node types are skipped
            }
        }
        return null;
    }

    @Test
    void listAlgorithmsWithQueryReturnsKnownNodeAndNonEmptyIds() {
        String typeId = findAnyNodeTypeId();
        assumeTrue(typeId != null, "no node types registered in this environment");
        JIPipeNodeInfo info = JIPipe.getNodes().getInfoById(typeId);
        String name = info.getName() != null ? info.getName() : typeId;
        String query = name.substring(0, Math.min(4, name.length())).toLowerCase();

        ObjectNode params = mapper.createObjectNode();
        params.put("query", query);
        JsonNode result = new InfoOperations.ListAlgorithms().execute(createContext(null), params);

        assertTrue(result.has("algorithms"), "result must wrap the catalog in an algorithms array");
        assertTrue(result.get("algorithms").isArray());
        assertTrue(result.has("truncated"), "result must carry the truncation marker");
        boolean found = false;
        for (JsonNode entry : result.get("algorithms")) {
            assertFalse(entry.get("id").asText().isEmpty(), "every entry must have a non-empty id");
            if (entry.get("id").asText().equals(typeId)) {
                found = true;
            }
        }
        assertTrue(found, "the query '" + query + "' must match the node named '" + name + "'");
    }

    @Test
    void listAlgorithmsWithoutQueryReturnsEntries() {
        String typeId = findAnyNodeTypeId();
        assumeTrue(typeId != null, "no node types registered in this environment");

        JsonNode result = new InfoOperations.ListAlgorithms().execute(createContext(null),
                mapper.createObjectNode());

        assertTrue(result.has("algorithms"));
        assertTrue(result.get("algorithms").size() > 0, "an unfiltered catalog must return entries");
        for (JsonNode entry : result.get("algorithms")) {
            assertFalse(entry.get("id").asText().isEmpty());
        }
    }

    @Test
    void getProjectInfoReturnsErrorForNullProject() {
        JsonNode result = new InfoOperations.GetProjectInfo().execute(createContext(null),
                mapper.createObjectNode());

        assertTrue(result.has("error"), "a null-project context must return an error field");
    }

    @Test
    void getProjectInfoReturnsCompartmentsAndCountsForMinimalProject() {
        assumeTrue(JIPipe.getNodes().getInfoById("jipipe:project-compartment") != null,
                "jipipe:project-compartment node type not registered - skipping");
        JIPipeProject project = new JIPipeProject();
        project.addCompartment("Info Test Compartment");

        JsonNode result = new InfoOperations.GetProjectInfo().execute(createContext(project),
                mapper.createObjectNode());

        assertFalse(result.has("error"));
        assertTrue(result.has("compartments"));
        assertEquals(1, result.get("compartments").size());
        assertEquals("Info Test Compartment", result.get("compartments").get(0).get("name").asText());
        assertTrue(result.get("compartments").get(0).get("nodeCount").isInt());
        assertTrue(result.has("nodeCount"));
        assertTrue(result.get("nodeCount").isInt());
        assertTrue(result.has("metadata"), "metadata summary must be present");
        assertTrue(result.has("cache"), "cache summary must be present");
    }

    @Test
    void infoOperationsAreRegistered() {
        AutomationOperationRegistry registry = JIPipe.getInstance().getAutomation().getOperationRegistry();
        assertTrue(registry.has("get_project_info"), "get_project_info must be registered");
        assertTrue(registry.has("list_algorithms"), "list_algorithms must be registered");
        assertTrue(registry.has("get_node_docs"), "get_node_docs must be registered");
    }
}
