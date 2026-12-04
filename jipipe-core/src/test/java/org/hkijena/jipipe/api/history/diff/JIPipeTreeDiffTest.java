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

package org.hkijena.jipipe.api.history.diff;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests the general-purpose tree differ of the history engine: {@link
 * JIPipeTreeDiff#diffTrees(JsonNode, JsonNode)} must report the leaf-level
 * differences between two JSON trees with stable, navigable paths. This is a
 * pure Jackson test: no JIPipe runtime is started.
 */
public class JIPipeTreeDiffTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    /**
     * A node-JSON-shaped fixture with object fields, a nested metadata object,
     * and a nested object holding a scalar and an array. Deep copies of it are
     * the before/after trees of the individual tests.
     */
    private static JsonNode fixture() throws JsonProcessingException {
        String json = "{"
                + "\"jipipe:graph-compartment\":\"\","
                + "\"jipipe:alias-id\":\"alias-1\","
                + "\"jipipe:node-info-id\":\"core-image-source-file\","
                + "\"jipipe:node:name\":\"My Node\","
                + "\"jipipe:metadata-v1\":{\"location/_\":{\"x\":100,\"y\":200}},"
                + "\"params\":{\"threshold\":12.5,\"labels\":[\"a\",\"b\"]}"
                + "}";
        return MAPPER.readTree(json);
    }

    @Test
    void identicalTreesDiffToEmpty() throws JsonProcessingException {
        JsonNode before = fixture();
        JsonNode after = before.deepCopy();
        List<JIPipeTreeDiff.Entry> entries = JIPipeTreeDiff.diffTrees(before, after);
        assertTrue(entries.isEmpty(), "identical trees must produce no entries");
    }

    @Test
    void changedLeafIsReportedWithPath() throws JsonProcessingException {
        JsonNode before = fixture();
        JsonNode after = before.deepCopy();
        ((ObjectNode) after).put("jipipe:node:name", "Renamed");
        List<JIPipeTreeDiff.Entry> entries = JIPipeTreeDiff.diffTrees(before, after);
        assertEquals(1, entries.size(), "exactly one Changed entry for the one changed leaf");
        JIPipeTreeDiff.Entry entry = entries.get(0);
        assertEquals(JIPipeTreeDiff.Type.Changed, entry.getType());
        assertEquals("jipipe:node:name", entry.getPath());
        assertEquals("My Node", entry.getBefore().asText());
        assertEquals("Renamed", entry.getAfter().asText());
    }

    @Test
    void addedAndRemovedFieldsAreReported() throws JsonProcessingException {
        JsonNode before = fixture();
        JsonNode after = before.deepCopy();
        ((ObjectNode) after).remove("jipipe:alias-id");
        ((ObjectNode) after).put("new-field", "hello");
        List<JIPipeTreeDiff.Entry> entries = JIPipeTreeDiff.diffTrees(before, after);
        assertEquals(2, entries.size(), "one Removed and one Added entry");
        JIPipeTreeDiff.Entry removed = entryOfType(entries, JIPipeTreeDiff.Type.Removed);
        JIPipeTreeDiff.Entry added = entryOfType(entries, JIPipeTreeDiff.Type.Added);
        assertEquals("jipipe:alias-id", removed.getPath());
        assertEquals("alias-1", removed.getBefore().asText());
        assertEquals(null, removed.getAfter());
        assertEquals("new-field", added.getPath());
        assertEquals(null, added.getBefore());
        assertEquals("hello", added.getAfter().asText());
    }

    @Test
    void arrayDifferencesUseIndices() throws JsonProcessingException {
        JsonNode before = fixture();
        JsonNode after = before.deepCopy();
        ((ArrayNode) after.get("params").get("labels")).add("c");
        List<JIPipeTreeDiff.Entry> entries = JIPipeTreeDiff.diffTrees(before, after);
        assertEquals(1, entries.size(), "only the appended element differs");
        JIPipeTreeDiff.Entry entry = entries.get(0);
        assertEquals(JIPipeTreeDiff.Type.Added, entry.getType());
        assertEquals("params.labels[2]", entry.getPath());
        assertTrue(entry.getPath().contains("[2]"), "the appended element uses its index in the path");
        assertEquals("c", entry.getAfter().asText());
    }

    @Test
    void dottedPathPinsKeysWithSlashesAndColons() throws JsonProcessingException {
        JsonNode before = fixture();
        JsonNode after = before.deepCopy();
        ((ObjectNode) after.get("jipipe:metadata-v1").get("location/_")).put("x", 101);
        List<JIPipeTreeDiff.Entry> entries = JIPipeTreeDiff.diffTrees(before, after);
        assertEquals(1, entries.size(), "only the inner x differs");
        JIPipeTreeDiff.Entry entry = entryOfType(entries, JIPipeTreeDiff.Type.Changed);
        assertEquals("jipipe:metadata-v1.location/_.x", entry.getPath(),
                "object fields are joined with dots; the field names keep their own slashes and colons");
        assertEquals(100, entry.getBefore().asInt());
        assertEquals(101, entry.getAfter().asInt());
    }

    private static JIPipeTreeDiff.Entry entryOfType(List<JIPipeTreeDiff.Entry> entries, JIPipeTreeDiff.Type type) {
        for (JIPipeTreeDiff.Entry entry : entries) {
            if (entry.getType() == type) {
                return entry;
            }
        }
        throw new AssertionError("no entry of type " + type + " in " + entries);
    }
}
