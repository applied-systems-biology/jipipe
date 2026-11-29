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

package org.hkijena.jipipe.api.automation.placement;

import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.JIPipeMutableDependency;
import org.hkijena.jipipe.api.JIPipeProgressInfo;
import org.hkijena.jipipe.api.data.JIPipeData;
import org.hkijena.jipipe.api.nodes.AddJIPipeInputSlot;
import org.hkijena.jipipe.api.nodes.AddJIPipeOutputSlot;
import org.hkijena.jipipe.api.nodes.JIPipeGraphNode;
import org.hkijena.jipipe.api.nodes.JIPipeGraphNodeRunContext;
import org.hkijena.jipipe.api.nodes.JIPipeNodeInfo;
import org.hkijena.jipipe.api.nodes.algorithm.JIPipeSimpleIteratingAlgorithm;
import org.hkijena.jipipe.api.nodes.infos.JIPipeJavaNodeInfo;
import org.hkijena.jipipe.api.nodes.iterationstep.JIPipeIterationContext;
import org.hkijena.jipipe.api.nodes.iterationstep.JIPipeSingleIterationStep;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.awt.*;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The node footprint cache feeding the agent placement protocol's validator:
 * the footprint width must come from a real layout pass of an off-view node UI
 * (a wider slot label must yield a wider footprint), the height is 3 cells, and
 * the measurement is cached per node info id until {@link NodeFootprintCache#invalidate()}.
 */
class NodeFootprintCacheTest {

    /** Exactly 3 characters. */
    private static final String SHORT_SLOT_LABEL = "abc";

    /** Exactly 60 characters. */
    private static final String LONG_SLOT_LABEL = "abcdefghijklmnopqrstuvwxyz0123456789ABCDEFGHIJKLMNOPQRSTUVWX";

    private static final String NARROW_NODE_ID = "test-footprint-narrow-node";
    private static final String WIDE_NODE_ID = "test-footprint-wide-node";

    @AddJIPipeInputSlot(value = JIPipeData.class, name = SHORT_SLOT_LABEL, create = true)
    @AddJIPipeOutputSlot(value = JIPipeData.class, name = "Out", create = true)
    public static class NarrowFootprintNode extends JIPipeSimpleIteratingAlgorithm {
        public NarrowFootprintNode(JIPipeNodeInfo info) {
            super(info);
        }

        public NarrowFootprintNode(NarrowFootprintNode other) {
            super(other);
        }

        @Override
        protected void runIteration(JIPipeSingleIterationStep iterationStep, JIPipeIterationContext iterationContext,
                                    JIPipeGraphNodeRunContext runContext, JIPipeProgressInfo progressInfo) {
            iterationStep.addOutputData(getFirstOutputSlot(), iterationStep.getInputData(getFirstInputSlot(), JIPipeData.class, progressInfo), progressInfo);
        }
    }

    @AddJIPipeInputSlot(value = JIPipeData.class, name = LONG_SLOT_LABEL, create = true)
    @AddJIPipeOutputSlot(value = JIPipeData.class, name = "Out", create = true)
    public static class WideFootprintNode extends JIPipeSimpleIteratingAlgorithm {
        public WideFootprintNode(JIPipeNodeInfo info) {
            super(info);
        }

        public WideFootprintNode(WideFootprintNode other) {
            super(other);
        }

        @Override
        protected void runIteration(JIPipeSingleIterationStep iterationStep, JIPipeIterationContext iterationContext,
                                    JIPipeGraphNodeRunContext runContext, JIPipeProgressInfo progressInfo) {
            iterationStep.addOutputData(getFirstOutputSlot(), iterationStep.getInputData(getFirstInputSlot(), JIPipeData.class, progressInfo), progressInfo);
        }
    }

    /** Counts the real measurements to verify the cache actually caches and actually clears. */
    private static class CountingFootprintCache extends NodeFootprintCache {
        private int measurements;

        @Override
        protected Dimension measureFootprint(JIPipeNodeInfo info) {
            measurements++;
            return super.measureFootprint(info);
        }
    }

    @BeforeAll
    static void ensureJIPipe() {
        JIPipe.ensureInstance();
        registerIfAbsent(NARROW_NODE_ID, NarrowFootprintNode.class);
        registerIfAbsent(WIDE_NODE_ID, WideFootprintNode.class);
    }

    private static void registerIfAbsent(String id, Class<? extends JIPipeGraphNode> nodeClass) {
        if (!JIPipe.getNodes().hasNodeInfoWithId(id)) {
            JIPipe.getNodes().register(new JIPipeJavaNodeInfo(id, nodeClass),
                    new JIPipeMutableDependency("footprint-cache-test", "1.0.0", "footprint-cache-test"));
        }
    }

    private static JIPipeNodeInfo infoOf(String id) {
        return JIPipe.getNodes().getInfoById(id);
    }

    @Test
    void footprintHeightIsThreeCells() {
        NodeFootprintCache cache = new NodeFootprintCache();
        assertEquals(3, cache.footprintOf(infoOf(NARROW_NODE_ID)).height,
                "the narrow node's footprint height");
        assertEquals(3, cache.footprintOf(infoOf(WIDE_NODE_ID)).height,
                "the wide node's footprint height");
    }

    @Test
    void footprintReflectsSlotLabelWidth() {
        NodeFootprintCache cache = new NodeFootprintCache();
        Dimension narrow = cache.footprintOf(infoOf(NARROW_NODE_ID));
        Dimension wide = cache.footprintOf(infoOf(WIDE_NODE_ID));
        assertTrue(wide.width > narrow.width,
                "the 60-char slot label must yield a wider footprint than the 3-char one (got " + wide.width + " vs " + narrow.width + ")");
    }

    @Test
    void repeatedCallsReturnEqualFootprints() {
        NodeFootprintCache cache = new NodeFootprintCache();
        assertEquals(cache.footprintOf(infoOf(NARROW_NODE_ID)), cache.footprintOf(infoOf(NARROW_NODE_ID)),
                "two calls for the narrow node must return equal values (cached, deterministic)");
        assertEquals(cache.footprintOf(infoOf(WIDE_NODE_ID)), cache.footprintOf(infoOf(WIDE_NODE_ID)),
                "two calls for the wide node must return equal values (cached, deterministic)");
    }

    @Test
    void footprintIsMeasuredOnceAndRecomputedAfterInvalidate() {
        CountingFootprintCache cache = new CountingFootprintCache();
        cache.footprintOf(infoOf(NARROW_NODE_ID));
        cache.footprintOf(infoOf(NARROW_NODE_ID));
        assertEquals(1, cache.measurements, "the second call must be served from the cache");
        cache.invalidate();
        cache.footprintOf(infoOf(NARROW_NODE_ID));
        assertEquals(2, cache.measurements, "invalidate() must clear the cache so the next call remeasures");
    }

    /**
     * GridRect's overlap contract that the placement validator builds its
     * verdicts on: a rectangle with a non-positive size covers no cells and
     * must therefore never intersect, even where the raw inequality test
     * would report an overlap.
     */
    @Test
    void emptyGridRectsNeverIntersect() {
        GridRect real = new GridRect(3, 0, 4, 3);
        assertFalse(new GridRect(5, 0, 0, 3).intersects(real), "a zero-width rect must not intersect");
        assertFalse(new GridRect(5, 0, -2, 3).intersects(real), "a negative-width rect must not intersect");
        assertEquals(Optional.empty(), new GridRect(5, 0, 0, 3).intersection(real),
                "the intersection with an empty rect must be empty");
        assertTrue(real.intersects(new GridRect(5, 0, 2, 3)), "a positive-size overlap must still intersect");
    }
}
