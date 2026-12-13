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

package org.hkijena.jipipe.api;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.plugins.parameters.library.markup.HTMLText;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Verifies the deterministic plugin-template UUID contract of #1469: the
 * derivation is a pure function of the template's stable content (name,
 * description, data), so the search entry id "node-template:&lt;uuid&gt;" is
 * stable across launches and matches the prebuilt embedding bundle's keys.
 */
class JIPipeNodeTemplateDeterministicIdTest {

    @BeforeAll
    static void boot() {
        JIPipe.ensureInstance();
    }

    private static JIPipeNodeTemplate template(String name, String description, String data) {
        JIPipeNodeTemplate t = new JIPipeNodeTemplate();
        t.setName(name);
        t.setDescription(new HTMLText(description));
        t.setData(data);
        return t;
    }

    @Test
    void derivationIsPureAndContentSensitive() {
        JIPipeNodeTemplate a = template("Name A", "Desc", "{\"nodes\": []}");
        JIPipeNodeTemplate a2 = template("Name A", "Desc", "{\"nodes\": []}");
        JIPipeNodeTemplate b = template("Name A", "Desc", "{\"nodes\": [1]}");
        UUID derived = JIPipeNodeTemplate.deterministicPluginTemplateUUID(a);
        assertThat(derived)
                .isEqualTo(JIPipeNodeTemplate.deterministicPluginTemplateUUID(a2))
                .isNotEqualTo(JIPipeNodeTemplate.deterministicPluginTemplateUUID(b))
                .isNotNull();
    }

    /**
     * Loads one real bundled system-template pattern (the exact content that
     * ships in the app and is registered through the production funnel).
     */
    private static String loadFirstBundledPatternData() throws Exception {
        String sidecarPath = "org/hkijena/jipipe/plugins/nodetemplate/patterns/system-templates.json";
        String sidecar;
        try (InputStream in = JIPipeNodeTemplateDeterministicIdTest.class.getClassLoader().getResourceAsStream(sidecarPath)) {
            Objects.requireNonNull(in, "sidecar resource missing");
            sidecar = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        TreeMap<String, JsonNode> entries = new TreeMap<>();
        new ObjectMapper().readTree(sidecar).fields().forEachRemaining(e -> entries.put(e.getKey(), e.getValue()));
        String file = entries.firstEntry().getValue().path("file").asText();
        String patternPath = "org/hkijena/jipipe/plugins/nodetemplate/patterns/" + file;
        try (InputStream in = JIPipeNodeTemplateDeterministicIdTest.class.getClassLoader().getResourceAsStream(patternPath)) {
            Objects.requireNonNull(in, "pattern resource missing: " + patternPath);
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @Test
    void derivedUuidIsStableAfterTheGraphIsParsed() throws Exception {
        // #1469 regression: registerTemplate checks getGraph() BEFORE addFromPlugin
        // stamps the id, so in the real registration order the graph is already
        // parsed when the id is derived. getData() then re-serializes the graph,
        // and pattern graphs mint fresh node UUIDs on every parse - so hashing
        // getData() produced a different id on every launch.
        String rawData = loadFirstBundledPatternData();
        UUID fromRawData = JIPipeNodeTemplate.deterministicPluginTemplateUUID(template("Name A", "Desc", rawData));

        JIPipeNodeTemplate parsedFirst = template("Name A", "Desc", rawData);
        assertThat(parsedFirst.getGraph()).as("the bundled pattern must parse").isNotNull();
        UUID fromFirstParse = JIPipeNodeTemplate.deterministicPluginTemplateUUID(parsedFirst);

        JIPipeNodeTemplate parsedAgain = template("Name A", "Desc", rawData);
        parsedAgain.getGraph(); // a later launch: a different set of node UUIDs
        UUID fromSecondParse = JIPipeNodeTemplate.deterministicPluginTemplateUUID(parsedAgain);

        assertThat(fromFirstParse).as("independent parses must derive the same id").isEqualTo(fromSecondParse);
        assertThat(fromFirstParse).as("parsing must not change the derived id").isEqualTo(fromRawData);
    }

    @Test
    void derivedUuidReflectsGraphContentChangesAfterParsing() throws Exception {
        String rawData = loadFirstBundledPatternData();
        JsonNode pattern = new ObjectMapper().readTree(rawData);
        // Content change that keeps the graph parseable: bump a location x
        ObjectNode metadata = (ObjectNode) pattern.get("nodes").fields().next().getValue().get("jipipe:metadata-v1");
        Iterator<String> names = metadata.fieldNames();
        String xKey = names.next();
        while (!xKey.endsWith("/x")) {
            xKey = names.next();
        }
        metadata.put(xKey, metadata.get(xKey).intValue() + 7);
        String modifiedData = new ObjectMapper().writeValueAsString(pattern);

        JIPipeNodeTemplate a = template("Name A", "Desc", rawData);
        JIPipeNodeTemplate b = template("Name A", "Desc", modifiedData);
        assertThat(a.getGraph()).isNotNull();
        assertThat(b.getGraph()).isNotNull();
        assertThat(JIPipeNodeTemplate.deterministicPluginTemplateUUID(a))
                .as("content changes still change the id")
                .isNotEqualTo(JIPipeNodeTemplate.deterministicPluginTemplateUUID(b));
    }

    @Test
    void pluginTemplatesCarryTheDerivedUuidAndAreUnique() {
        List<JIPipeNodeTemplate> templates = JIPipe.getNodeTemplates().getAllTemplates(null).stream()
                .filter(t -> JIPipeNodeTemplate.SOURCE_EXTENSION.equals(t.getSource()))
                .toList();
        assertThat(templates).as("test profile ships the sidecar patterns").hasSizeGreaterThan(400);
        Set<UUID> ids = new HashSet<>();
        for (JIPipeNodeTemplate t : templates) {
            assertThat(t.getUUID()).isEqualTo(JIPipeNodeTemplate.deterministicPluginTemplateUUID(t));
            ids.add(t.getUUID());
        }
        assertThat(ids).as("no content collisions in the shipped set").hasSize(templates.size());
    }
}
