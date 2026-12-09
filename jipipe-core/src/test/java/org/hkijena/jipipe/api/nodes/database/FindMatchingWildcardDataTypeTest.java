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

package org.hkijena.jipipe.api.nodes.database;

import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.JIPipeMutableDependency;
import org.hkijena.jipipe.api.ConfigureJIPipeNode;
import org.hkijena.jipipe.api.JIPipeProgressInfo;
import org.hkijena.jipipe.api.SetJIPipeDocumentation;
import org.hkijena.jipipe.api.data.JIPipeData;
import org.hkijena.jipipe.api.data.JIPipeDataTable;
import org.hkijena.jipipe.api.data.JIPipeSlotType;
import org.hkijena.jipipe.api.nodes.AddJIPipeInputSlot;
import org.hkijena.jipipe.api.nodes.AddJIPipeOutputSlot;
import org.hkijena.jipipe.api.nodes.JIPipeGraphNode;
import org.hkijena.jipipe.api.nodes.JIPipeGraphNodeRunContext;
import org.hkijena.jipipe.api.nodes.JIPipeNodeInfo;
import org.hkijena.jipipe.api.nodes.database.entries.CreateNewNodeByInfoDatabaseEntry;
import org.hkijena.jipipe.api.nodes.infos.JIPipeJavaNodeInfo;
import org.hkijena.jipipe.api.service.components.JIPipeNodesServiceComponent;
import org.hkijena.jipipe.api.validation.JIPipeValidationReport;
import org.hkijena.jipipe.api.validation.JIPipeValidationReportContext;
import org.hkijena.jipipe.api.validation.JIPipeValidationReportSettings;
import org.hkijena.jipipe.plugins.strings.StringData;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Pins the wildcard data type contract of #1468: a slot typed
 * {@link JIPipeData} (the generic base type, rendered with the "?" badge)
 * must match EVERYTHING in the "Find matching source/target" flow, in both
 * directions.
 *
 * <p>The reporter's rationale (added to #1468 as a note): the concrete data
 * type is lost workflow-side when data flows through a JIPipeData-typed slot
 * (e.g. "Annotate with file/directory name" produces FileData/PathData that
 * passes through "Set/Edit annotations", whose slots are statically typed
 * JIPipeData). So a JIPipeData-typed query slot is a wildcard: the user is
 * responsible for connecting it correctly. Concretely:
 * <ul>
 * <li>query slot typed JIPipeData (INPUT, the reporter's original screenshot):
 * every candidate output is a source; a concrete output node must be found,
 * and a node with NO input slots (an import node, e.g. "Import image") must
 * NOT be dropped by the absence of a compatible input slot;</li>
 * <li>query slot typed JIPipeData (OUTPUT): every candidate input is a
 * target; a node whose only input is a concrete type (e.g. "Import image"
 * with a FileData input) must be found, and must not be clamped to
 * JIPipeData-input nodes;</li>
 * <li>concrete (non-wildcard) query types keep the existing
 * conversion-based filtering, pinned in both directions: a compatible
 * output stays in the results (positive pin) and an incompatible one is
 * filtered out (negative pin).</li>
 * </ul>
 *
 * <p>This exercises the SAME query path the dialog uses
 * ({@code JIPipeNodeDatabase.query(text, role, allowExisting, allowNew,
 * slotType, dataClass)}), headless: the slot-targeted overload of the
 * configured search implementation. No Swing components.
 */
class FindMatchingWildcardDataTypeTest {

    private static final String IMPORT_NODE_ID = "find-matching-test:import-image";
    private static final String CONSUMER_NODE_ID = "find-matching-test:table-consumer";
    private static final String WILDCARD_NODE_ID = "find-matching-test:wildcard-node";
    private static final String STRING_SOURCE_NODE_ID = "find-matching-test:string-source";
    private static final String TEST_STRING_DATA_TYPE_ID = "string";

    private static final JIPipeMutableDependency TEST_DEPENDENCY =
            new JIPipeMutableDependency("find-matching-test", "1.0.0", "find-matching-test");

    private static TestNodeDatabase database;
    private static boolean stringDataTypeRegisteredHere;

    @BeforeAll
    static void boot() {
        JIPipe.ensureInstance();
        JIPipeNodesServiceComponent nodes = JIPipe.getNodes();
        registerNode(ImportImageStub.class, IMPORT_NODE_ID, nodes);
        registerNode(TableConsumerStub.class, CONSUMER_NODE_ID, nodes);
        registerNode(WildcardStub.class, WILDCARD_NODE_ID, nodes);
        registerNode(StringSourceStub.class, STRING_SOURCE_NODE_ID, nodes);
        // The jipipe-core test JVM loads only the core plugins: the
        // production data type id "string" is registered by the
        // StringsPlugin of the jipipe-plugin-strings module, which is not on
        // this module's test classpath. Register the class (it lives in
        // jipipe-core) under its production id when absent, so the
        // non-wildcard (negative) cases have a concrete data type and the
        // conversion graph can be consulted. QueryOperationsTest does the
        // same registration (kept for the rest of the JVM), so in full-suite
        // runs it usually owns the id already; the ownership flag below
        // exists so cleanup only removes registrations made here, never
        // another class's. JIPipeDataTable is already registered by the
        // core plugin.
        stringDataTypeRegisteredHere = false;
        if (!JIPipe.getDataTypes().hasDatatypeWithId(TEST_STRING_DATA_TYPE_ID)) {
            JIPipe.getDataTypes().register(TEST_STRING_DATA_TYPE_ID, StringData.class, TEST_DEPENDENCY);
            stringDataTypeRegisteredHere = true;
        }

        database = new TestNodeDatabase();
        List<JIPipeNodeDatabaseEntry> entries = new ArrayList<>();
        entries.add(nodeEntry(IMPORT_NODE_ID));
        entries.add(nodeEntry(CONSUMER_NODE_ID));
        entries.add(nodeEntry(WILDCARD_NODE_ID));
        entries.add(nodeEntry(STRING_SOURCE_NODE_ID));
        database.setEntries(entries);
    }

    @AfterAll
    static void cleanup() {
        JIPipe.getNodes().unregister(IMPORT_NODE_ID);
        JIPipe.getNodes().unregister(CONSUMER_NODE_ID);
        JIPipe.getNodes().unregister(WILDCARD_NODE_ID);
        JIPipe.getNodes().unregister(STRING_SOURCE_NODE_ID);
        // Only remove the "string" data type registration if it was made
        // here: the id is shared with the production registration and with
        // QueryOperationsTest, so an ownership-tracked cleanup must never
        // drop a registration owned by another class.
        if (stringDataTypeRegisteredHere) {
            JIPipe.getDataTypes().unregister(TEST_STRING_DATA_TYPE_ID);
            stringDataTypeRegisteredHere = false;
        }
    }

    private static void registerNode(Class<? extends JIPipeGraphNode> klass, String id, JIPipeNodesServiceComponent nodes) {
        if (nodes.hasNodeInfoWithId(id)) {
            nodes.unregister(id);
        }
        JIPipeNodeInfo info = new JIPipeJavaNodeInfo(id, klass);
        nodes.register(info, TEST_DEPENDENCY);
    }

    private static JIPipeNodeDatabaseEntry nodeEntry(String nodeId) {
        JIPipeNodeInfo info = JIPipe.getNodes().getRegisteredNodeInfos().get(nodeId);
        return new CreateNewNodeByInfoDatabaseEntry("create-node-by-info:" + nodeId, info);
    }

    private static List<String> names(List<JIPipeNodeDatabaseEntry> results) {
        List<String> names = new ArrayList<>();
        for (JIPipeNodeDatabaseEntry entry : results) {
            names.add(entry.getName());
        }
        return names;
    }

    private static int indexOfName(List<JIPipeNodeDatabaseEntry> results, String name) {
        for (int i = 0; i < results.size(); i++) {
            if (name.equals(results.get(i).getName())) {
                return i;
            }
        }
        return -1;
    }

    // ------------------------------------------------------------------
    // Wildcard INPUT slot (reporter's original screenshot)
    // ------------------------------------------------------------------

    /**
     * Searching "import" for a JIPipeData-typed INPUT slot must return the
     * concrete-output node (Import image). Any output is convertible into a
     * JIPipeData input, so the type must not gate the candidate.
     */
    @Test
    void wildcardInputQueryFindsConcreteOutputNode() {
        List<JIPipeNodeDatabaseEntry> results = database.query("import",
                JIPipeNodeDatabasePipelineVisibility.Pipeline, false, true,
                JIPipeSlotType.Input, JIPipeData.class);
        assertThat(indexOfName(results, "Import image"))
                .as("results: %s", names(results))
                .isNotNegative();
    }

    /**
     * The mirror of the reporter's original: a JIPipeData INPUT query for
     * "table" must find the concrete-input consumer node, whose single
     * output (JIPipeData) trivially feeds a JIPipeData input.
     */
    @Test
    void wildcardInputQueryFindsConsumerNode() {
        List<JIPipeNodeDatabaseEntry> results = database.query("table",
                JIPipeNodeDatabasePipelineVisibility.Pipeline, false, true,
                JIPipeSlotType.Input, JIPipeData.class);
        assertThat(indexOfName(results, "Table consumer"))
                .as("results: %s", names(results))
                .isNotNegative();
    }

    // ------------------------------------------------------------------
    // Wildcard OUTPUT slot (reporter's clarification)
    // ------------------------------------------------------------------

    /**
     * Searching "import" for a JIPipeData-typed OUTPUT slot must return the
     * Import image node. That node has NO input slots at all (it reads its
     * data from a parameter), so the "best type distance" over its input
     * slots is undefined; the wildcard must not clamp candidates to nodes
     * that happen to accept JIPipeData as input.
     */
    @Test
    void wildcardOutputQueryFindsNodeWithoutInputSlots() {
        List<JIPipeNodeDatabaseEntry> results = database.query("import",
                JIPipeNodeDatabasePipelineVisibility.Pipeline, false, true,
                JIPipeSlotType.Output, JIPipeData.class);
        assertThat(indexOfName(results, "Import image"))
                .as("results: %s", names(results))
                .isNotNegative();
    }

    /**
     * The reporter's literal "next node" case: searching "consumer" for a
     * JIPipeData-typed OUTPUT slot must offer the node whose only input is a
     * CONCRETE type (JIPipeDataTable). A wildcard output matches any
     * candidate input type.
     */
    @Test
    void wildcardOutputQueryFindsConcreteInputNode() {
        List<JIPipeNodeDatabaseEntry> results = database.query("consumer",
                JIPipeNodeDatabasePipelineVisibility.Pipeline, false, true,
                JIPipeSlotType.Output, JIPipeData.class);
        assertThat(indexOfName(results, "Table consumer"))
                .as("results: %s", names(results))
                .isNotNegative();
    }

    // ------------------------------------------------------------------
    // Non-wildcard (concrete) query types keep their filtering
    // ------------------------------------------------------------------

    /**
     * Positive pin: a concrete (non-wildcard) INPUT query for "string source"
     * (the exact name of the String source node) must return it - its
     * StringData output is exactly convertible into a StringData input, so
     * the concrete gate must keep compatible outputs. Without a convertible
     * candidate the result would be empty even if the concrete path were
     * broken, which is why the negative pin below is paired with this one.
     */
    @Test
    void concreteInputQueryReturnsCompatibleOutput() {
        List<JIPipeNodeDatabaseEntry> results = database.query("string source",
                JIPipeNodeDatabasePipelineVisibility.Pipeline, false, true,
                JIPipeSlotType.Input, StringData.class);
        assertThat(results)
                .as("concrete StringData INPUT query with a compatible output must not be empty, results: %s",
                        names(results))
                .isNotEmpty();
        assertThat(results.get(0).getName())
                .as("the exact-name match with a compatible output ranks first, results: %s", names(results))
                .isEqualTo("String source");
    }

    /**
     * Negative pin: a concrete (non-wildcard) INPUT query for "import" (the
     * name prefix of the Import image node, which text ranking alone would
     * rank first) must still exclude Import image - its only output is
     * JIPipeDataTable, not convertible into StringData. Together with
     * {@link #concreteInputQueryReturnsCompatibleOutput()} this proves the
     * wildcard rule is applied ONLY to JIPipeData and does not widen
     * concrete types.
     */
    @Test
    void concreteQueryTypeStillFilters() {
        List<JIPipeNodeDatabaseEntry> results = database.query("import",
                JIPipeNodeDatabasePipelineVisibility.Pipeline, false, true,
                JIPipeSlotType.Input, StringData.class);
        assertThat(indexOfName(results, "Import image"))
                .as("concrete StringData INPUT query must keep filtering out incompatible outputs, results: %s",
                        names(results))
                .isEqualTo(-1);
    }

    /**
     * A concrete OUTPUT query (JIPipeDataTable) must still find the
     * consumer node (its input accepts JIPipeDataTable) but must NOT widen
     * to the wildcard node in a way that a non-convertible concrete output
     * query would not - i.e. the existing conversion-based behavior for
     * concrete types is preserved (the consumer's input is a JIPipeDataTable
     * so it matches; the import node has no inputs so it is excluded).
     */
    @Test
    void concreteOutputQueryKeepsConversionBehavior() {
        List<JIPipeNodeDatabaseEntry> results = database.query("table",
                JIPipeNodeDatabasePipelineVisibility.Pipeline, false, true,
                JIPipeSlotType.Output, JIPipeDataTable.class);
        assertThat(indexOfName(results, "Table consumer"))
                .as("concrete OUTPUT query should still find a node whose input accepts it, results: %s",
                        names(results))
                .isNotNegative();
        assertThat(indexOfName(results, "Import image"))
                .as("a node with no input slots cannot be a target for a concrete OUTPUT query, results: %s",
                        names(results))
                .isEqualTo(-1);
    }

    /**
     * The legacy search implementation (user-selectable in the node search
     * settings) applies the same type-distance gate in its slot-targeted
     * query. The JIPipeData OUTPUT wildcard must pass it there too: a node
     * with no input slots has an undefined best distance, which the legacy
     * gate used to drop (the enhanced search's version of this case is
     * pinned by the {@code database.query} cases above, which run the
     * configured implementation - Enhanced).
     */
    @Test
    void legacySearchWildcardOutputQueryFindsNodeWithoutInputSlots() {
        JIPipeLegacyNodeDatabaseSearch legacy = new JIPipeLegacyNodeDatabaseSearch(database);
        List<JIPipeNodeDatabaseEntry> results = legacy.query("import",
                JIPipeNodeDatabasePipelineVisibility.Pipeline, false, true,
                JIPipeSlotType.Output, JIPipeData.class);
        assertThat(indexOfName(results, "Import image"))
                .as("results: %s", names(results))
                .isNotNegative();
    }

    // ------------------------------------------------------------------
    // Fixture
    // ------------------------------------------------------------------

    /**
     * A database whose entries are supplied directly (no builder run) - the
     * same pattern as {@link EnhancedNodeDatabaseSearchRankingTest}.
     */
    private static class TestNodeDatabase extends JIPipeNodeDatabase {
        private TestNodeDatabase() {
            super();
        }

        @Override
        public void rebuildImmediately() {
            // No-op: the test supplies the entries directly.
        }
    }

    /**
     * Mirror of the real "Import image" node: a data source with a CONCRETE
     * output (JIPipeDataTable stands in for the image type) and NO input
     * slots at all (its file parameter is not a data slot). The name
     * "Import image" carries the query token "import".
     */
    @SetJIPipeDocumentation(name = "Import image", description = "Imports each image file into image data that can be analyzed downstream.")
    @AddJIPipeOutputSlot(value = JIPipeDataTable.class, name = "Image", description = "Imported image", create = true)
    @ConfigureJIPipeNode
    public static class ImportImageStub extends JIPipeGraphNode {
        public ImportImageStub(JIPipeNodeInfo info) {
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

    /**
     * A node with a single CONCRETE input (JIPipeDataTable) and a single
     * JIPipeData output - the shape of the reporter's downstream consumers.
     * The name carries the query tokens "table" and "consumer".
     */
    @SetJIPipeDocumentation(name = "Table consumer", description = "Consumes a table and passes the data through as generic data.")
    @AddJIPipeInputSlot(value = JIPipeDataTable.class, name = "Input", description = "The table", create = true)
    @AddJIPipeOutputSlot(value = JIPipeData.class, name = "Output", description = "The data", create = true)
    @ConfigureJIPipeNode
    public static class TableConsumerStub extends JIPipeGraphNode {
        public TableConsumerStub(JIPipeNodeInfo info) {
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

    /**
     * A node with a single JIPipeData input and a single JIPipeData output
     * (the "Set/Edit annotations" shape). The name carries the query token
     * "wildcard".
     */
    @SetJIPipeDocumentation(name = "Wildcard node", description = "Generic data pass-through, like Set/Edit annotations.")
    @AddJIPipeInputSlot(value = JIPipeData.class, name = "Input", description = "Input", create = true)
    @AddJIPipeOutputSlot(value = JIPipeData.class, name = "Output", description = "Output", create = true)
    @ConfigureJIPipeNode
    public static class WildcardStub extends JIPipeGraphNode {
        public WildcardStub(JIPipeNodeInfo info) {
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

    /**
     * A data source whose single output is the concrete {@link StringData}
     * type and which has NO input slots. Used as the POSITIVE pin for the
     * concrete INPUT query: its StringData output is exactly convertible into
     * a StringData input, so it must be returned where the non-convertible
     * Import image node is filtered out. The name carries the query token
     * "source".
     */
    @SetJIPipeDocumentation(name = "String source", description = "Produces a string value that can be read downstream.")
    @AddJIPipeOutputSlot(value = StringData.class, name = "String", description = "The string", create = true)
    @ConfigureJIPipeNode
    public static class StringSourceStub extends JIPipeGraphNode {
        public StringSourceStub(JIPipeNodeInfo info) {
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
}
