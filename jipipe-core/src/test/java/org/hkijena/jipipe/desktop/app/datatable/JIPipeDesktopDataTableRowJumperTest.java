package org.hkijena.jipipe.desktop.app.datatable;

import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.api.JIPipeProgressInfo;
import org.hkijena.jipipe.api.data.JIPipeEmptyData;
import org.hkijena.jipipe.api.data.JIPipeOutputDataSlot;
import org.hkijena.jipipe.api.nodes.AddJIPipeOutputSlot;
import org.hkijena.jipipe.api.nodes.JIPipeGraphNode;
import org.hkijena.jipipe.api.nodes.JIPipeGraphNodeRunContext;
import org.hkijena.jipipe.api.nodes.JIPipeNodeInfo;
import org.hkijena.jipipe.api.nodes.infos.JIPipeJavaNodeInfo;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class JIPipeDesktopDataTableRowJumperTest {

    @BeforeAll
    static void ensureJIPipe() {
        // The node constructor builds its slot configuration through the JIPipe datatype registry
        JIPipe.ensureInstance();
    }

    @Test
    void zeroRowsYieldsZeroLinks() {
        assertEquals(0, JIPipeDesktopDataTableRowJumper.computeRowCount(0, 50, true, false));
    }

    @Test
    void pageSizeBoundsTheLinks() {
        assertEquals(50, JIPipeDesktopDataTableRowJumper.computeRowCount(1000, 50, true, false));
        assertEquals(7, JIPipeDesktopDataTableRowJumper.computeRowCount(7, 50, true, false));
    }

    @Test
    void annotationsModeNeverListsNegativeCount() {
        assertEquals(0, JIPipeDesktopDataTableRowJumper.computeRowCount(-3, 50, true, false));
    }

    @Test
    void groupedModeIgnoresPageSizeWhenThereAreNoGroups() {
        assertEquals(0, JIPipeDesktopDataTableRowJumper.computeRowCount(100, 50, false, true));
    }

    @Test
    void findOutputSlotIndexReturnsIndexOfMembership() {
        JIPipeGraphNode node = createNode();
        assertEquals(0, JIPipeDesktopDataTableRowJumper.findOutputSlotIndex(node, node.getOutputSlots().get(0)));
        assertEquals(1, JIPipeDesktopDataTableRowJumper.findOutputSlotIndex(node, node.getOutputSlots().get(1)));
    }

    @Test
    void findOutputSlotIndexReturnsMinusOneWhenTheSlotDoesNotBelongToTheNode() {
        JIPipeGraphNode node = createNode();
        JIPipeOutputDataSlot foreign = new JIPipeOutputDataSlot(node.getOutputSlots().get(0).getInfo(), node);
        assertEquals(-1, JIPipeDesktopDataTableRowJumper.findOutputSlotIndex(node, foreign));
        assertEquals(-1, JIPipeDesktopDataTableRowJumper.findOutputSlotIndex(null, node.getOutputSlots().get(0)));
        assertEquals(-1, JIPipeDesktopDataTableRowJumper.findOutputSlotIndex(node, null));
    }

    /**
     * Creates a minimal node with two output slots without initializing the full JIPipe registry.
     */
    private static JIPipeGraphNode createNode() {
        JIPipeJavaNodeInfo info = new JIPipeJavaNodeInfo("test-two-output-slots", TwoOutputSlotsAlgorithm.class);
        return new TwoOutputSlotsAlgorithm(info);
    }

    @AddJIPipeOutputSlot(value = JIPipeEmptyData.class, name = "first", create = true)
    @AddJIPipeOutputSlot(value = JIPipeEmptyData.class, name = "second", create = true)
    private static class TwoOutputSlotsAlgorithm extends JIPipeGraphNode {

        public TwoOutputSlotsAlgorithm(JIPipeNodeInfo info) {
            super(info);
        }

        @Override
        public void run(JIPipeGraphNodeRunContext runContext, JIPipeProgressInfo progressInfo) {
            // Never run: the tests only exercise the slot lookup
        }
    }
}
