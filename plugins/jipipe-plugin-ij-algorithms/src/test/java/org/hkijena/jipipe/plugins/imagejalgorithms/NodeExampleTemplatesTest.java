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

package org.hkijena.jipipe.plugins.imagejalgorithms;

import com.fasterxml.jackson.databind.JsonNode;
import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.api.nodes.JIPipeGraph;
import org.hkijena.jipipe.api.nodes.JIPipeGraphNode;
import org.hkijena.jipipe.utils.ParameterUtils;
import org.hkijena.jipipe.utils.json.JsonUtils;
import org.junit.jupiter.api.Test;

import java.awt.Color;
import java.nio.charset.StandardCharsets;
import java.util.Scanner;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Ship-set contract for the bundled node example templates: an example must
 * load against the CURRENT node registry without losing its parameter values.
 *
 * <p>The examples predate node re-registrations: ij1-color-overlay-channels
 * moved from the deprecated OverlayImagesAlgorithm (per-channel {color,
 * opacity} settings) to MergeChannelsCompositeAlgorithm (per-channel plain
 * color). A stale parameter format inside an example fails silently per
 * parameter: the value falls back to the registry default (here white) and a
 * stack trace is dumped into the application log at every startup (issue
 * #1436). This test pins the example's intended channel colors so a format
 * drift fails here instead of in the application log.
 */
class NodeExampleTemplatesTest {

    private static final String EXAMPLE_RESOURCE =
            "/org/hkijena/jipipe/plugins/imagejalgorithms/examples/ ij1-color-overlay-channels.json";

    @Test
    void overlayExampleChannelColorsSurviveLoad() throws Exception {
        JIPipe.ensureInstance();
        String json;
        try (Scanner scanner = new Scanner(getClass().getResourceAsStream(EXAMPLE_RESOURCE), StandardCharsets.UTF_8.name())) {
            assertNotNull(scanner, "the bundled example resource is missing");
            json = scanner.useDelimiter("\\A").next();
        }
        JsonNode doc = JsonUtils.getObjectMapper().readTree(json);
        assertTrue(doc.isArray() && doc.size() >= 2, "the example bundle should contain its two example graphs");
        for (JsonNode item : doc) {
            JIPipeGraph graph = JsonUtils.getObjectMapper().readValue(item.get("data").textValue(), JIPipeGraph.class);
            boolean foundOverlayNode = false;
            for (JIPipeGraphNode node : graph.getGraphNodes()) {
                if (!"ij1-color-overlay-channels".equals(node.getInfo().getId())) {
                    continue;
                }
                foundOverlayNode = true;
                assertEquals(new Color(0xFFFF00), ParameterUtils.getParameter(node, "channel-color-assignments/C1", Color.class),
                        "channel C1 keeps its yellow");
                assertEquals(new Color(0xFF0000), ParameterUtils.getParameter(node, "channel-color-assignments/C2", Color.class),
                        "channel C2 keeps its red");
                if (node.getInputSlots().size() >= 3) {
                    assertEquals(new Color(0x00FF00), ParameterUtils.getParameter(node, "channel-color-assignments/C3", Color.class),
                            "channel C3 keeps its green");
                }
            }
            assertTrue(foundOverlayNode, "the example graph should contain the overlay node");
        }
    }
}
