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

package org.hkijena.jipipe.api.parameters;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.api.JIPipeProgressInfo;
import org.hkijena.jipipe.api.automation.AutomationContext;
import org.hkijena.jipipe.api.automation.InstrumentationEventBus;
import org.hkijena.jipipe.api.automation.InstrumentationJobManager;
import org.hkijena.jipipe.api.automation.operations.InfoOperations;
import org.hkijena.jipipe.api.nodes.JIPipeGraphNode;
import org.hkijena.jipipe.api.nodes.JIPipeNodeInfo;
import org.hkijena.jipipe.plugins.expressions.JIPipeExpressionParameter;
import org.hkijena.jipipe.plugins.parameters.api.collections.JIPipeListParameter;
import org.hkijena.jipipe.plugins.parameters.api.pairs.JIPipePairParameter;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The complex-parameter documentation audit (work item 1412 preparation): the
 * agent sessions fail on parameters whose VALUE ENCODING is undocumented
 * (expressions, column pickers, ranges, lists, pair parameters - the
 * transcript-7 session reverse-engineered TableColumnSourceExpressionParameter
 * from the source code). This gate walks every parameter of every registered
 * node and fails while a complex parameter's type contract is missing from
 * get_node_docs.
 *
 * <p>Enums are satisfied mechanically (get_node_docs derives the accepted
 * value names, UI labels, and item-info tooltips), so they are not gated
 * here. Everything else in a complex family must resolve a type contract
 * through the superclass chain.</p>
 *
 * <p>Lives in <b>jipipe-launcher</b>: the audit needs the full plugin
 * registry.</p>
 */
class ComplexParameterDocsAuditTest {

    private static final ObjectMapper mapper = new ObjectMapper();

    @BeforeAll
    static void ensureJIPipe() {
        JIPipe.ensureInstance();
    }

    private static AutomationContext createContext() {
        var eventBus = new InstrumentationEventBus();
        return new AutomationContext(null, "test", new JIPipeProgressInfo(),
                eventBus,
                new InstrumentationJobManager(eventBus, "test"));
    }

    /**
     * Returns the family name of a complex parameter field class, or null for
     * parameters that need no value-encoding contract (enums are derived
     * mechanically by get_node_docs; plain types are self-describing).
     */
    private static String complexFamily(Class<?> fieldClass) {
        if (fieldClass == null || fieldClass.isEnum()) {
            return null;
        }
        if (JIPipeExpressionParameter.class.isAssignableFrom(fieldClass)) {
            return "expression";
        }
        if (JIPipeListParameter.class.isAssignableFrom(fieldClass) || java.util.List.class.isAssignableFrom(fieldClass)) {
            return "list";
        }
        if (JIPipePairParameter.class.isAssignableFrom(fieldClass)) {
            return "pair";
        }
        return null;
    }

    /**
     * The audit: no registered node may carry a complex parameter whose value
     * encoding is undocumented. The failure lists the violations grouped by
     * field class with one example parameter each, so the fix is one
     * annotation per class.
     */
    @Test
    void theRegistryHasNoUndocumentedComplexParameters() {
        Map<String, Map<String, String>> violationsByClass = new TreeMap<>();
        int parameterCount = 0;
        for (JIPipeNodeInfo info : JIPipe.getNodes().getRegisteredNodeInfos().values()) {
            try {
                JIPipeGraphNode instance = info.newInstance();
                for (Map.Entry<String, JIPipeParameterAccess> entry
                        : new JIPipeParameterTree(instance).getParameters().entrySet()) {
                    JIPipeParameterAccess access = entry.getValue();
                    Class<?> fieldClass = access.getFieldClass();
                    String family = complexFamily(fieldClass);
                    if (family == null) {
                        continue;
                    }
                    parameterCount++;
                    if (InfoOperations.findParameterTypeDocs(fieldClass) == null) {
                        violationsByClass.computeIfAbsent(fieldClass.getName(), k -> new LinkedHashMap<>())
                                .put(entry.getKey(), info.getId() + " (" + family + ")");
                    }
                }
            } catch (Exception e) {
                // Uninstantiable node types cannot contribute parameters
            }
        }
        assertTrue(parameterCount > 100,
                "the audit must walk a real registry (found " + parameterCount + " complex parameters)");

        ObjectNode report = mapper.createObjectNode();
        violationsByClass.forEach((fieldClass, params) -> {
            var node = report.putObject(fieldClass);
            params.forEach((key, example) -> node.put(key, example));
        });
        assertTrue(violationsByClass.isEmpty(),
                "complex parameters without a value-encoding contract (fix: add @AddJIPipeDocumentationDescription "
                        + "to the field class):\n" + report.toPrettyString());
    }

    /**
     * The transcript-7 enum guesses, pinned on the live registry: the merge
     * node's annotation matching method lists the accepted constant name
     * ("CustomExpression" - the agent tried "Custom"), and the column
     * matching strategy carries the UI semantics ("All into one batch" /
     * "Merges all data into one batch (if possible)") from the item info the
     * desktop editor shows.
     */
    @Test
    void theBatchGenerationEnumsCarryTheirValuesAndSemantics() {
        var docs = docsFor("table-merge-tables");
        JsonNode matchingMethod = findParameterEntry(docs, "jipipe:data-batch-generation/annotation-matching-method");
        assertNotNull(matchingMethod, "the batch-generation leaves must be documented: " + docs.get("parameters"));
        assertNotNull(findValue(matchingMethod.get("values"), "CustomExpression"),
                "the accepted constant name must be listed: " + matchingMethod.get("values"));

        JsonNode columnMatching = findParameterEntry(docs, "jipipe:data-batch-generation/column-matching");
        assertNotNull(columnMatching, "column-matching must be documented: " + docs.get("parameters"));
        JsonNode mergeAll = findValue(columnMatching.get("values"), "MergeAll");
        assertNotNull(mergeAll, "MergeAll must be listed: " + columnMatching.get("values"));
        assertEquals("All into one batch", mergeAll.get("label").asText());
        assertEquals("Merges all data into one batch (if possible)", mergeAll.get("description").asText());
    }

    private static JsonNode docsFor(String nodeTypeId) {
        ObjectNode params = mapper.createObjectNode();
        params.put("node-id", nodeTypeId);
        return new InfoOperations.GetNodeDocs().execute(createContext(), params);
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
}
