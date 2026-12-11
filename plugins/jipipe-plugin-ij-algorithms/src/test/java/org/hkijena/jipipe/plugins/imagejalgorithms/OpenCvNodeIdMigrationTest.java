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
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.JIPipeDependency;
import org.hkijena.jipipe.JIPipeMutableDependency;
import org.hkijena.jipipe.api.data.JIPipeDataTypeIdMigration;
import org.hkijena.jipipe.api.data.JIPipeDataSlot;
import org.hkijena.jipipe.api.nodes.JIPipeGraph;
import org.hkijena.jipipe.api.nodes.JIPipeGraphNode;
import org.hkijena.jipipe.api.nodes.JIPipeNodeIdMigration;
import org.hkijena.jipipe.api.notifications.JIPipeNotificationInbox;
import org.hkijena.jipipe.api.service.components.JIPipePluginsServiceComponent;
import org.hkijena.jipipe.api.validation.JIPipeValidationReport;
import org.hkijena.jipipe.api.validation.JIPipeValidationReportContext;
import org.hkijena.jipipe.api.validation.JIPipeValidationReportEntryLevel;
import org.hkijena.jipipe.plugins.imagejalgorithms.nodes.blur.GaussianBlur2DAlgorithm;
import org.hkijena.jipipe.plugins.imagejalgorithms.nodes.convert.ConvertImageTo16BitAlgorithm;
import org.hkijena.jipipe.plugins.imagejalgorithms.nodes.convert.ConvertImageTo32BitAlgorithm;
import org.hkijena.jipipe.plugins.imagejalgorithms.nodes.convert.ConvertImageTo8BitAlgorithm;
import org.hkijena.jipipe.plugins.imagejalgorithms.nodes.inpaint.InpaintTelea2DAlgorithm;
import org.hkijena.jipipe.utils.ParameterUtils;
import org.hkijena.jipipe.utils.json.JsonUtils;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.Collections;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Verifies the load-time migrations that rewrite saved {@code opencv-*} ids
 * onto the native replacement nodes owned by {@link ImageJAlgorithmsPlugin}
 * (issue #1477). The test JVM does not have the retired opencv plugin on its
 * classpath, so the migrations fire like they will after the module removal.
 * Also pins that the live registry provides the retired plugin's dependency
 * id, so saved projects that list it keep loading.
 */
class OpenCvNodeIdMigrationTest {

    @BeforeAll
    static void init() {
        JIPipe.ensureInstance();
    }

    /**
     * Asserts that {@code fromId} migrates to {@code toId}, that the
     * replacement is registered, and that its input slots cover the input
     * slots of the retired node (so the edge endpoints of saved graphs
     * survive).
     */
    private static void assertMigratesTo(String fromId, String toId, Set<String> expectedOldInputSlots) {
        assertEquals(toId, JIPipe.getNodes().migrateNodeId(fromId, null),
                "the retired id must migrate to its native replacement");
        assertTrue(JIPipe.getNodes().hasNodeInfoWithId(toId), "the replacement must be registered");
        Set<String> replacementInputSlots = JIPipe.getNodes().getInfoById(toId).getInputSlots().stream()
                .map(slot -> slot.name())
                .collect(Collectors.toSet());
        assertTrue(replacementInputSlots.containsAll(expectedOldInputSlots),
                "the replacement's input slots " + replacementInputSlots + " must cover the retired node's slots "
                        + expectedOldInputSlots + " so edge endpoints survive");
    }

    @Test
    void testEveryOpencvIdMigratesToARegisteredNode() {
        assertMigratesTo("opencv-filter-bilateral", "ij1-filter-bilateral2d", Set.of("Input"));
        assertMigratesTo("opencv-generate-gabor", "ij1-generate-gabor-kernel2d", Set.of());
        assertMigratesTo("opencv-generate-gaussian", "ij1-generate-gaussian-kernel2d", Set.of());
        assertMigratesTo("opencv-photo-inpainting", "ij1-inpaint-telea2d", Set.of("Input", "Mask"));
        assertMigratesTo("opencv-convert-type", "ij-convert-image-to-rgb-colors", Set.of("Input"));
        // The convert-depth replacement depends on the saved 'depth' parameter;
        // without node JSON the documented fallback applies
        assertMigratesTo("opencv-convert-depth", "ij-convert-image-to-8-bit", Set.of("Input"));
    }

    @Test
    void testDataTypeMigration() {
        Map<String, JIPipeDataTypeIdMigration> migrations = JIPipe.getDataTypes().getRegisteredDataTypeIdMigrations();
        assertTrue(migrations.containsKey("opencv-image"), "the retired slot data type must have a migration");
        assertEquals("imagej-imgplus", migrations.get("opencv-image").getToId());
        assertEquals("imagej-imgplus", JIPipe.getDataTypes().migrateDataTypeId("opencv-image"));
    }

    @Test
    void testSavedGraphLoadsMigrated() {
        // Build a native two-node graph, then rewrite its JSON into the shape an
        // old JIPipe would have saved: the inpaint node carries its retired
        // opencv id and opencv-image slot data types, plus a parameter that only
        // the retired node had ('method')
        JIPipeGraph original = new JIPipeGraph();
        JIPipeGraphNode blur = JIPipe.createNode("ij1-blur-gaussian2d");
        JIPipeGraphNode inpaint = JIPipe.createNode("ij1-inpaint-telea2d");
        ParameterUtils.setParameter(inpaint, "radius", 7);
        original.insertNode(blur);
        original.insertNode(inpaint);
        original.connect(blur.getOutputSlot("Output"), inpaint.getInputSlot("Input"));
        original.connect(blur.getOutputSlot("Output"), inpaint.getInputSlot("Mask"));

        ObjectNode root = (ObjectNode) JsonUtils.toJsonNode(original);
        ObjectNode nodes = (ObjectNode) root.get("nodes");
        String inpaintUuid = inpaint.getUUIDInParentGraph().toString();
        ObjectNode inpaintJson = (ObjectNode) nodes.get(inpaintUuid);
        inpaintJson.put("jipipe:node-info-id", "opencv-photo-inpainting");
        inpaintJson.put("method", "ShiftMap");
        ObjectNode slotConfiguration = (ObjectNode) inpaintJson.get("jipipe:slot-configuration");
        for (String slotType : Set.of("input", "output")) {
            ObjectNode slots = (ObjectNode) slotConfiguration.get(slotType);
            slots.fieldNames().forEachRemaining(slotName ->
                    ((ObjectNode) slots.get(slotName)).put("slot-data-type", "opencv-image"));
        }

        JIPipeValidationReport issues = new JIPipeValidationReport();
        JIPipeGraph loaded = new JIPipeGraph();
        loaded.fromJson(root, JIPipeValidationReportContext.UNSPECIFIED, issues, new JIPipeNotificationInbox());
        assertTrue(issues.isValid(), "a mixed opencv/non-opencv graph must load fully: " + issues);
        assertEquals(2, loaded.getNodeCount());

        JIPipeGraphNode migrated = loaded.findNode(inpaintUuid);
        assertInstanceOf(InpaintTelea2DAlgorithm.class, migrated,
                "the retired opencv node must load as its native replacement");
        assertEquals(7, ((InpaintTelea2DAlgorithm) migrated).getRadius(),
                "the legacy parameter keys must transfer verbatim");

        JIPipeGraphNode loadedBlur = loaded.findNode(blur.getUUIDInParentGraph().toString());
        assertInstanceOf(GaussianBlur2DAlgorithm.class, loadedBlur, "the non-opencv node must load untouched");
        assertEquals("ij1-blur-gaussian2d", loadedBlur.getInfo().getId());

        // Both edges must exist and land on the replacement's Input/Mask slots
        Set<String> connectedTargetSlots = loaded.getSlotEdges().stream()
                .filter(edge -> edge.getValue().getNode() == migrated)
                .map(edge -> edge.getValue().getName())
                .collect(Collectors.toSet());
        assertEquals(Set.of("Input", "Mask"), connectedTargetSlots);

        assertTrue(issues.stream().anyMatch(entry -> entry.getLevel() == JIPipeValidationReportEntryLevel.Info
                        && entry.getTitle().contains("opencv-photo-inpainting")
                        && entry.getTitle().contains("ij1-inpaint-telea2d")),
                "the migration must be reported: " + issues);
    }

    @Test
    void testConvertDepthUsesSavedDepth() {
        assertInstanceOf(ConvertImageTo16BitAlgorithm.class,
                loadConvertDepthNode("CV_16U"),
                "the saved depth parameter must select the 16-bit converter");
        assertInstanceOf(ConvertImageTo32BitAlgorithm.class,
                loadConvertDepthNode("CV_32F"),
                "the saved depth parameter must select the 32-bit converter");
        assertInstanceOf(ConvertImageTo8BitAlgorithm.class,
                loadConvertDepthNode("CV_8U"),
                "the default depth CV_8U maps to the 8-bit converter");
        assertInstanceOf(ConvertImageTo8BitAlgorithm.class,
                loadConvertDepthNode("CV_8S"),
                "8-bit signed depths map to the 8-bit converter");
        assertInstanceOf(ConvertImageTo8BitAlgorithm.class,
                loadConvertDepthNode(null),
                "a missing depth parameter falls back to the 8-bit converter");
    }

    /**
     * Loads a single node whose JSON carries the retired {@code opencv-convert-depth}
     * id and the given saved {@code depth} parameter value.
     */
    private static JIPipeGraphNode loadConvertDepthNode(String depthValue) {
        ObjectNode nodeJson = JsonUtils.getObjectMapper().createObjectNode();
        nodeJson.put("jipipe:node-info-id", "opencv-convert-depth");
        nodeJson.put("jipipe:graph-compartment", "DEFAULT");
        if (depthValue != null) {
            nodeJson.put("depth", depthValue);
        }

        ObjectNode root = JsonUtils.getObjectMapper().createObjectNode();
        root.putObject("nodes").set(UUID.randomUUID().toString(), nodeJson);
        root.putArray("edges");

        JIPipeValidationReport issues = new JIPipeValidationReport();
        JIPipeGraph graph = new JIPipeGraph();
        graph.fromJson(root, JIPipeValidationReportContext.UNSPECIFIED, issues, new JIPipeNotificationInbox());
        assertTrue(issues.isValid(), "the migrated node must load without errors: " + issues);
        assertEquals(1, graph.getNodeCount());
        return graph.getGraphNodes().iterator().next();
    }

    @Test
    void testUnknownIdStillFailsClosed() {
        ObjectNode nodeJson = JsonUtils.getObjectMapper().createObjectNode();
        nodeJson.put("jipipe:node-info-id", "not-a-node");
        nodeJson.put("jipipe:graph-compartment", "DEFAULT");

        ObjectNode root = JsonUtils.getObjectMapper().createObjectNode();
        root.putObject("nodes").set(UUID.randomUUID().toString(), nodeJson);
        root.putArray("edges");

        JIPipeValidationReport issues = new JIPipeValidationReport();
        JIPipeGraph graph = new JIPipeGraph();
        graph.fromJson(root, JIPipeValidationReportContext.UNSPECIFIED, issues, new JIPipeNotificationInbox());
        assertEquals(0, graph.getNodeCount(), "an unknown node must not load");
        assertTrue(issues.stream().anyMatch(entry -> entry.getLevel() == JIPipeValidationReportEntryLevel.Error
                        && entry.getTitle().contains("Unable to find node type 'not-a-node'!")),
                "the migration must not swallow real unknown ids: " + issues);
    }

    @Test
    void testStillRegisteredNodeWithRetiredSlotDataTypeLoadsRewired() {
        // A node whose NODE id is still registered (no node migration fires)
        // but whose slot configuration references the retired opencv-image
        // data type: the slot must load and be rewired to the native data
        // type, and the node must keep its identity. Without this the slot
        // deserializer fails on the unknown data type and the node's edge is
        // silently dropped (the shipped dag-mined-cluster-0276 pattern
        // exposed this).
        JIPipeGraph original = new JIPipeGraph();
        JIPipeGraphNode blur = JIPipe.createNode("ij1-blur-gaussian2d");
        original.insertNode(blur);
        ObjectNode root = (ObjectNode) JsonUtils.toJsonNode(original);
        String uuid = blur.getUUIDInParentGraph().toString();
        ObjectNode blurJson = (ObjectNode) root.get("nodes").get(uuid);
        ObjectNode outputSlot = (ObjectNode) blurJson.get("jipipe:slot-configuration").get("output").get("Output");
        outputSlot.put("slot-data-type", "opencv-image");

        JIPipeValidationReport issues = new JIPipeValidationReport();
        JIPipeGraph loaded = new JIPipeGraph();
        loaded.fromJson(root, JIPipeValidationReportContext.UNSPECIFIED, issues, new JIPipeNotificationInbox());
        assertTrue(issues.isValid(), "a node with a retired slot data type must load fully: " + issues);
        assertEquals(1, loaded.getNodeCount());

        JIPipeGraphNode reloaded = loaded.findNode(uuid);
        assertInstanceOf(GaussianBlur2DAlgorithm.class, reloaded,
                "the non-opencv node must keep its identity");
        assertEquals("ij1-blur-gaussian2d", reloaded.getInfo().getId());
        JIPipeDataSlot output = reloaded.getOutputSlot("Output");
        assertEquals("imagej-imgplus", JIPipe.getDataTypes().getIdOf(output.getInfo().getDataClass()),
                "the retired slot data type must be rewired to its native replacement");
    }

    @Test
    void testMigrationsAreRegisteredByThePlugin() {
        Map<String, JIPipeNodeIdMigration> migrations = JIPipe.getNodes().getRegisteredNodeIdMigrations();
        for (String fromId : Set.of("opencv-filter-bilateral", "opencv-generate-gabor", "opencv-generate-gaussian",
                "opencv-photo-inpainting", "opencv-convert-type", "opencv-convert-depth")) {
            assertTrue(migrations.containsKey(fromId),
                    "the retired id must be registered as a migration: " + fromId);
        }
        // Registered replacements must not be migrated onto themselves by accident:
        // a migration only fires when the legacy id is unregistered
        assertEquals("ij1-inpaint-telea2d", JIPipe.getNodes().migrateNodeId("ij1-inpaint-telea2d", null));
    }

    @Test
    void testRetiredOpencvDependencyIdIsProvided() {
        // Projects saved while the opencv plugin existed list its dependency id;
        // after its retirement (issue #1477) the live registry must still
        // satisfy that id, or project open raises the missing-plugins dialog
        assertTrue(new ImageJAlgorithmsPlugin().getDependencyProvides().contains("org.hkijena.jipipe:opencv"),
                "the ij-algorithms plugin must provide the retired opencv dependency id");

        JIPipeDependency saved = new JIPipeMutableDependency("org.hkijena.jipipe:opencv", "5.2.1", "OpenCV Integration");
        Set<JIPipeDependency> missing = JIPipePluginsServiceComponent.findUnsatisfiedDependencies(Collections.singleton(saved));
        assertTrue(missing.isEmpty(),
                "the retired opencv dependency id must be satisfied by the live registry, but was reported missing");
    }
}
