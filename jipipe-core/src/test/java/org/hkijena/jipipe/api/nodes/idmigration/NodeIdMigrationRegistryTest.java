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

package org.hkijena.jipipe.api.nodes.idmigration;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.JIPipeMutableDependency;
import org.hkijena.jipipe.api.ConfigureJIPipeNode;
import org.hkijena.jipipe.api.JIPipeProgressInfo;
import org.hkijena.jipipe.api.SetJIPipeDocumentation;
import org.hkijena.jipipe.api.data.JIPipeDataSlotInfo;
import org.hkijena.jipipe.api.data.JIPipeDataTable;
import org.hkijena.jipipe.api.data.JIPipeDataTypeIdMigration;
import org.hkijena.jipipe.api.data.JIPipeDefaultMutableSlotConfiguration;
import org.hkijena.jipipe.api.data.JIPipeSlotType;
import org.hkijena.jipipe.api.nodes.JIPipeGraph;
import org.hkijena.jipipe.api.nodes.JIPipeGraphNode;
import org.hkijena.jipipe.api.nodes.JIPipeGraphNodeRunContext;
import org.hkijena.jipipe.api.nodes.JIPipeNodeIdMigration;
import org.hkijena.jipipe.api.nodes.JIPipeNodeInfo;
import org.hkijena.jipipe.api.nodes.infos.JIPipeJavaNodeInfo;
import org.hkijena.jipipe.api.nodes.taxonomy.functions.images.ColorStackFunction;
import org.hkijena.jipipe.api.notifications.JIPipeNotificationInbox;
import org.hkijena.jipipe.api.parameters.JIPipeParameter;
import org.hkijena.jipipe.api.validation.JIPipeValidationReport;
import org.hkijena.jipipe.api.validation.JIPipeValidationReportContext;
import org.hkijena.jipipe.api.validation.JIPipeValidationReportEntryLevel;
import org.hkijena.jipipe.api.validation.JIPipeValidationReportSettings;
import org.hkijena.jipipe.api.validation.JIPipeValidationRuntimeException;
import org.hkijena.jipipe.utils.json.JsonUtils;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Verifies the registry-level id migration API: migrations are registered on
 * the service components (mirroring the {@code registerMetadataObjectType}
 * alternative-id precedent), resolve fail-safe, and are applied when a graph
 * is loaded through {@link JIPipeGraph#fromJson(JsonNode,
 * JIPipeValidationReportContext, JIPipeValidationReport,
 * JIPipeNotificationInbox)}.
 * <p>
 * The tests register their own namespaced stub nodes and migrations so the
 * core test JVM stays independent of any plugin.
 */
class NodeIdMigrationRegistryTest {

    private static final String TARGET_NODE_ID = "node-migration-test:target-node";
    private static final String LEGACY_NODE_ID = "node-migration-test:legacy-node";
    private static final String UNRESOLVED_SOURCE_ID = "node-migration-test:unresolved-source";
    private static final String UNRESOLVED_TARGET_ID = "node-migration-test:unresolved-target";
    private static final String HOOK_TARGET_NODE_ID = "node-migration-test:hook-target-node";
    private static final String LEGACY_HOOK_NODE_ID = "node-migration-test:legacy-hook-node";
    private static final String SLOT_TARGET_NODE_ID = "node-migration-test:slot-target-node";
    private static final String LEGACY_SLOT_NODE_ID = "node-migration-test:legacy-slot-node";
    private static final String LEGACY_DATA_TYPE_ID = "node-migration-test:legacy-data-type";
    private static final String TARGET_DATA_TYPE_ID = "jipipe:data-table";

    private static final JIPipeMutableDependency TEST_DEPENDENCY =
            new JIPipeMutableDependency("node-migration-test", "1.0.0", "node-migration-test");

    /**
     * Set by {@link FlagFlippingHook}: the hook records the node JSON it was
     * given, so the test can verify that the hook sees the saved values.
     */
    private static final AtomicReference<JsonNode> HOOK_SEEN_JSON = new AtomicReference<>();

    @BeforeAll
    static void boot() {
        JIPipe.ensureInstance();
        registerNode(TARGET_NODE_ID, TargetNode.class);
        registerNode(HOOK_TARGET_NODE_ID, HookTargetNode.class);
        registerNode(SLOT_TARGET_NODE_ID, SlotTargetNode.class);

        JIPipe.getNodes().registerNodeIdMigration(JIPipeNodeIdMigration.of(LEGACY_NODE_ID, TARGET_NODE_ID));
        JIPipe.getNodes().registerNodeIdMigration(JIPipeNodeIdMigration.of(UNRESOLVED_SOURCE_ID, UNRESOLVED_TARGET_ID));
        JIPipe.getNodes().registerNodeIdMigration(JIPipeNodeIdMigration.of(LEGACY_HOOK_NODE_ID, HOOK_TARGET_NODE_ID)
                .withHook(new FlagFlippingHook()));
        JIPipe.getNodes().registerNodeIdMigration(JIPipeNodeIdMigration.of(LEGACY_SLOT_NODE_ID, SLOT_TARGET_NODE_ID));

        JIPipe.getDataTypes().registerDataTypeIdMigration(
                JIPipeDataTypeIdMigration.of(LEGACY_DATA_TYPE_ID, TARGET_DATA_TYPE_ID));
    }

    @AfterAll
    static void cleanup() {
        JIPipe.getNodes().unregisterNodeIdMigration(LEGACY_NODE_ID);
        JIPipe.getNodes().unregisterNodeIdMigration(UNRESOLVED_SOURCE_ID);
        JIPipe.getNodes().unregisterNodeIdMigration(LEGACY_HOOK_NODE_ID);
        JIPipe.getNodes().unregisterNodeIdMigration(LEGACY_SLOT_NODE_ID);
        JIPipe.getDataTypes().unregisterDataTypeIdMigration(LEGACY_DATA_TYPE_ID);
        JIPipe.getNodes().unregister(TARGET_NODE_ID);
        JIPipe.getNodes().unregister(HOOK_TARGET_NODE_ID);
        JIPipe.getNodes().unregister(SLOT_TARGET_NODE_ID);
    }

    private static void registerNode(String id, Class<? extends JIPipeGraphNode> nodeClass) {
        if (!JIPipe.getNodes().hasNodeInfoWithId(id)) {
            JIPipe.getNodes().register(new JIPipeJavaNodeInfo(id, nodeClass), TEST_DEPENDENCY);
        }
    }

    /**
     * Builds a minimal graph JSON with exactly one node and no edges.
     */
    private static ObjectNode singleNodeGraphJson(ObjectNode nodeJson) {
        ObjectNode root = JsonUtils.getObjectMapper().createObjectNode();
        ObjectNode nodes = root.putObject("nodes");
        nodes.set(UUID.randomUUID().toString(), nodeJson);
        root.putArray("edges");
        return root;
    }

    private static ObjectNode legacyNodeJson(String infoId) {
        ObjectNode nodeJson = JsonUtils.getObjectMapper().createObjectNode();
        nodeJson.put("jipipe:node-info-id", infoId);
        nodeJson.put("jipipe:graph-compartment", "DEFAULT");
        return nodeJson;
    }

    /**
     * Loads the graph JSON and returns the single loaded node (the graph must load exactly one).
     */
    private static JIPipeGraphNode loadSingle(JsonNode graphJson, JIPipeValidationReport issues) {
        JIPipeGraph graph = new JIPipeGraph();
        graph.fromJson(graphJson, JIPipeValidationReportContext.UNSPECIFIED, issues, new JIPipeNotificationInbox());
        assertEquals(1, graph.getNodeCount(), "the migrated node must load");
        return graph.getGraphNodes().iterator().next();
    }

    @Test
    void testRegisterAndResolve() {
        // The legacy id resolves to the registered replacement
        assertEquals(TARGET_NODE_ID, JIPipe.getNodes().migrateNodeId(LEGACY_NODE_ID));
        // A registered (non-legacy) id is returned unchanged
        assertEquals(TARGET_NODE_ID, JIPipe.getNodes().migrateNodeId(TARGET_NODE_ID));
        // Unknown ids are returned unchanged
        assertEquals("node-migration-test:unknown", JIPipe.getNodes().migrateNodeId("node-migration-test:unknown"));
    }

    @Test
    void testUnregisteredReplacementIsIgnored() {
        // A migration whose replacement is not registered must not fire (fail-safe
        // for partially loaded plugins): the input id is returned unchanged
        assertEquals(UNRESOLVED_SOURCE_ID, JIPipe.getNodes().migrateNodeId(UNRESOLVED_SOURCE_ID));
    }

    @Test
    void testRegisteredLegacyIdIsNotMigrated() {
        // An installation that still provides the real legacy node must keep
        // loading it: the migration only fires when the legacy id is not registered
        JIPipe.getNodes().register(new JIPipeJavaNodeInfo(LEGACY_NODE_ID, TargetNode.class), TEST_DEPENDENCY);
        try {
            assertEquals(LEGACY_NODE_ID, JIPipe.getNodes().migrateNodeId(LEGACY_NODE_ID));
        } finally {
            JIPipe.getNodes().unregister(LEGACY_NODE_ID);
        }
    }

    @Test
    void testMigratedSlotDatatype() {
        ObjectNode nodeJson = legacyNodeJson(LEGACY_SLOT_NODE_ID);
        ObjectNode slotConfiguration = nodeJson.putObject("jipipe:slot-configuration");
        ObjectNode input = slotConfiguration.putObject("input");
        ObjectNode inputSlot = input.putObject("Input");
        inputSlot.put("slot-data-type", LEGACY_DATA_TYPE_ID);
        inputSlot.put("slot-type", JIPipeSlotType.Input.name());
        inputSlot.put("name", "Input");

        JIPipeValidationReport issues = new JIPipeValidationReport();
        JIPipeGraphNode node = loadSingle(singleNodeGraphJson(nodeJson), issues);
        assertTrue(issues.isValid(), "the migrated node must load without errors: " + issues);

        assertInstanceOf(SlotTargetNode.class, node);
        JIPipeDataSlotInfo slot = node.getSlotConfiguration().getInputSlots().get("Input");
        assertNotNull(slot, "the slot defined with the legacy data type must exist after the load");
        assertEquals(JIPipeDataTable.class, slot.getDataClass(),
                "the legacy slot data type must be rewritten to the registered replacement");
    }

    @Test
    void testMigrationHookRunsAfterParameterLoad() {
        // The hook flips the loaded 'flag' parameter. The saved JSON carries
        // 'flag: true': if the hook ran BEFORE the parameter load, fromJson
        // would set 'flag' back to true and the assertion below would fail
        HOOK_SEEN_JSON.set(null);
        ObjectNode nodeJson = legacyNodeJson(LEGACY_HOOK_NODE_ID);
        nodeJson.put("flag", true);

        JIPipeValidationReport issues = new JIPipeValidationReport();
        JIPipeGraphNode node = loadSingle(singleNodeGraphJson(nodeJson), issues);
        assertInstanceOf(HookTargetNode.class, node);
        assertFalse(((HookTargetNode) node).isFlag(),
                "the hook must run after the parameter load (the saved 'true' was flipped)");
        assertNotNull(HOOK_SEEN_JSON.get(), "the hook must receive the serialized node JSON");
        assertTrue(HOOK_SEEN_JSON.get().path("flag").asBoolean(),
                "the hook must see the saved parameter value");
    }

    @Test
    void testMigrationReportsInfoNote() {
        JIPipeValidationReport issues = new JIPipeValidationReport();
        loadSingle(singleNodeGraphJson(legacyNodeJson(LEGACY_NODE_ID)), issues);

        assertTrue(issues.stream().anyMatch(entry -> entry.getLevel() == JIPipeValidationReportEntryLevel.Info
                        && entry.getTitle().contains(LEGACY_NODE_ID)
                        && entry.getTitle().contains(TARGET_NODE_ID)),
                "one INFO-level note per migrated node naming from -> to is required: " + issues);
        assertTrue(issues.isValid());
    }

    @Test
    void testDataTypeMigrationResolvesFailSafe() {
        assertEquals(TARGET_DATA_TYPE_ID, JIPipe.getDataTypes().migrateDataTypeId(LEGACY_DATA_TYPE_ID));
        assertEquals(TARGET_DATA_TYPE_ID, JIPipe.getDataTypes().migrateDataTypeId(TARGET_DATA_TYPE_ID));
        assertEquals("node-migration-test:unknown-type", JIPipe.getDataTypes().migrateDataTypeId("node-migration-test:unknown-type"));
    }

    @Test
    void testUnknownSlotDataTypeStillFailsClosed() {
        // The slot info deserializer must still reject a data type id that is
        // neither registered nor migrated: the migration must not swallow real unknowns
        String json = "{\"slot-data-type\":\"node-migration-test:not-a-known-type\",\"slot-type\":\"Input\",\"name\":\"Input\"}";
        assertThrows(JIPipeValidationRuntimeException.class,
                () -> JsonUtils.getObjectMapper().readerFor(JIPipeDataSlotInfo.class).readValue(json));
    }

    @SetJIPipeDocumentation(name = "Node migration target", description = "A target for the node id migration test.")
    @ConfigureJIPipeNode(function = ColorStackFunction.class)
    public static class TargetNode extends JIPipeGraphNode {

        public TargetNode(JIPipeNodeInfo info) {
            super(info);
        }

        @Override
        public void run(JIPipeGraphNodeRunContext runContext, JIPipeProgressInfo progressInfo) {

        }

        @Override
        public void reportValidity(JIPipeValidationReportContext reportContext,
                                   JIPipeValidationReportSettings reportSettings,
                                   JIPipeValidationReport report,
                                   JIPipeProgressInfo progressInfo) {
        }
    }

    @SetJIPipeDocumentation(name = "Node migration hook target", description = "A target with a boolean parameter for the migration hook test.")
    @ConfigureJIPipeNode(function = ColorStackFunction.class)
    public static class HookTargetNode extends JIPipeGraphNode {

        private boolean flag = false;

        public HookTargetNode(JIPipeNodeInfo info) {
            super(info);
        }

        @SetJIPipeDocumentation(name = "Flag", description = "A boolean parameter")
        @JIPipeParameter("flag")
        public boolean isFlag() {
            return flag;
        }

        @JIPipeParameter("flag")
        public void setFlag(boolean flag) {
            this.flag = flag;
        }

        @Override
        public void run(JIPipeGraphNodeRunContext runContext, JIPipeProgressInfo progressInfo) {

        }

        @Override
        public void reportValidity(JIPipeValidationReportContext reportContext,
                                   JIPipeValidationReportSettings reportSettings,
                                   JIPipeValidationReport report,
                                   JIPipeProgressInfo progressInfo) {
        }
    }

    /**
     * Flips the loaded 'flag' parameter and records the node JSON it was
     * given. Registered for {@code LEGACY_HOOK_NODE_ID}: the saved JSON
     * carries {@code flag: true}, so the flip only survives when the hook
     * runs AFTER the parameter load.
     */
    private static class FlagFlippingHook implements JIPipeNodeIdMigration.JIPipeNodeMigration {

        @Override
        public void migrate(JIPipeGraphNode node, JsonNode serializedNodeJson) {
            HOOK_SEEN_JSON.set(serializedNodeJson);
            if (node instanceof HookTargetNode) {
                ((HookTargetNode) node).setFlag(!((HookTargetNode) node).isFlag());
            }
        }
    }

    /**
     * A target whose slot configuration is not sealed: the slot defined in the
     * loaded JSON (with the migrated data type) is added as-is.
     */
    @SetJIPipeDocumentation(name = "Node migration slot target", description = "A target with an open slot configuration for the datatype migration test.")
    @ConfigureJIPipeNode(function = ColorStackFunction.class)
    public static class SlotTargetNode extends JIPipeGraphNode {

        public SlotTargetNode(JIPipeNodeInfo info) {
            super(info, JIPipeDefaultMutableSlotConfiguration.builder().build());
        }

        @Override
        public void run(JIPipeGraphNodeRunContext runContext, JIPipeProgressInfo progressInfo) {

        }

        @Override
        public void reportValidity(JIPipeValidationReportContext reportContext,
                                   JIPipeValidationReportSettings reportSettings,
                                   JIPipeValidationReport report,
                                   JIPipeProgressInfo progressInfo) {
        }
    }
}
