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
import org.hkijena.jipipe.api.automation.AutomationContext;
import org.hkijena.jipipe.api.JIPipeProgressInfo;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The transcript-7 session stop: the agent could not configure a plot node's
 * input columns because the agent-facing docs never carried the column
 * expression contract. The contract lives in the input-columns group
 * documentation and the TableColumnSourceExpressionParameter type
 * documentation; get_node_docs must surface both, and the column entries must
 * be keyed by the storage path that set_parameter resolves.
 *
 * <p>Runs in the launcher module because the dynamic plot-table:* nodes only
 * register with the full plugin registry.</p>
 */
class PlotNodeDocsTest {

    private static final ObjectMapper mapper = new ObjectMapper();

    @BeforeAll
    static void ensureJIPipe() {
        JIPipe.ensureInstance();
    }

    private static AutomationContext createContext() {
        var eventBus = new org.hkijena.jipipe.api.automation.InstrumentationEventBus();
        return new AutomationContext(null, "test", new JIPipeProgressInfo(),
                eventBus,
                new org.hkijena.jipipe.api.automation.InstrumentationJobManager(eventBus, "test"));
    }

    private static JsonNode docsFor(String nodeTypeId) {
        ObjectNode params = mapper.createObjectNode();
        params.put("node-id", nodeTypeId);
        return new InfoOperations.GetNodeDocs().execute(createContext(), params);
    }

    /**
     * The input-columns group documentation (the quoting rule and the
     * select-or-generate modes) must appear as a group entry.
     */
    @Test
    void plotNodeDocsCarryTheInputColumnsGroupContract() {
        JsonNode docs = docsFor("plot-table:plot-category-bar");
        assertFalse(docs.has("error"), "the plot node must be registered in this environment: " + docs);

        JsonNode group = findEntry(docs, "input-columns");
        assertNotNull(group, "the input-columns group must be documented: " + docs.get("parameters"));
        String description = group.get("description").asText();
        assertTrue(description.contains("double quotes"),
                "the group doc must carry the quoting rule: " + description);
    }

    /**
     * The leaf column parameters are TableColumnSourceExpressionParameter;
     * the type documentation (select existing column by name, generate per
     * row, empty expressions fail) must be appended to their entries.
     */
    @Test
    void plotColumnEntriesCarryTheTypeContract() {
        JsonNode docs = docsFor("plot-table:plot-category-bar");

        JsonNode valueColumn = findEntry(docs, "input-columns/Value");
        assertNotNull(valueColumn, "input-columns/Value must be documented: " + docs.get("parameters"));
        String description = valueColumn.get("description").asText();
        assertTrue(description.contains("Generating columns") || description.contains("Selecting columns"),
                "the column entry must carry the TableColumnSourceExpressionParameter contract: " + description);
    }

    /**
     * #1455: the column source type docs must name all three modes (plain
     * column name, expression, generate), so the agent-facing docs describe
     * the same contract the editor offers.
     */
    @Test
    void plotColumnTypeDocsNameAllThreeModes() {
        JsonNode docs = docsFor("plot-table:plot-category-bar");
        assertFalse(docs.has("error"), "the plot node must be registered in this environment: " + docs);
        JsonNode valueColumn = findEntry(docs, "input-columns/Value");
        assertNotNull(valueColumn, "input-columns/Value must be documented: " + docs.get("parameters"));
        String description = valueColumn.get("description").asText();
        assertTrue(description.contains("Column name"),
                "the plain column name mode must be documented: " + description);
        assertTrue(description.contains("via expression") || description.contains("existing column"),
                "the expression mode must be documented: " + description);
        assertTrue(description.contains("Generating columns"),
                "the generate mode must be documented: " + description);
    }

    /**
     * Every declared column of the category bar plot (Value, Category, Group)
     * must be documented under its storage path: the Group column is not
     * optional and an empty expression fails the run.
     */
    @Test
    void everyDeclaredPlotColumnIsDocumentedUnderItsStoragePath() {
        JsonNode docs = docsFor("plot-table:plot-category-bar");
        for (String column : new String[]{"input-columns/Value", "input-columns/Category", "input-columns/Group"}) {
            assertNotNull(findEntry(docs, column), column + " must be documented: " + docs.get("parameters"));
        }
    }

    private static JsonNode findEntry(JsonNode docs, String key) {
        for (JsonNode entry : docs.get("parameters")) {
            if (key.equals(entry.get("key").asText())) {
                return entry;
            }
        }
        return null;
    }
}
