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

package org.hkijena.jipipe.plugins.utils.algorithms.debug;

import org.hkijena.jipipe.api.ConfigureJIPipeNode;
import org.hkijena.jipipe.api.JIPipeProgressInfo;
import org.hkijena.jipipe.api.SetJIPipeDocumentation;
import org.hkijena.jipipe.api.annotation.JIPipeTextAnnotation;
import org.hkijena.jipipe.api.data.JIPipeData;
import org.hkijena.jipipe.api.nodes.AddJIPipeInputSlot;
import org.hkijena.jipipe.api.nodes.AddJIPipeOutputSlot;
import org.hkijena.jipipe.api.nodes.JIPipeGraphNodeRunContext;
import org.hkijena.jipipe.api.nodes.JIPipeNodeInfo;
import org.hkijena.jipipe.api.nodes.algorithm.JIPipeParameterSlotAlgorithm;
import org.hkijena.jipipe.api.nodes.taxonomy.functions.DebuggingFunction;
import org.hkijena.jipipe.api.parameters.JIPipeParameter;
import org.hkijena.jipipe.api.progress.JIPipeProgressNodeState;

import java.util.List;

/**
 * A test vehicle for the progress display (work item 1432 and the node-row virtualization of
 * work item 1381): resolves {@code items per level} child progress nodes on each of
 * {@code levels} nesting depths, with a determinate progress bar at EVERY level. While it runs,
 * several ancestors are RUNNING at once with live bars - the multi-item scenario the pinned
 * progress zone must render - and the finished branches collapse into the R47 "Finished items"
 * gates. With {@code levels = 1} and a large item count it doubles as the wide-row stress case
 * for the node-row virtualization. The node itself is otherwise a pass-through.
 */
@SetJIPipeDocumentation(name = "Progress tester", description = "Creates N levels of nested progress with determinate progress bars at every level, for testing the progress display. The tester passes the input to the output unchanged.")
@ConfigureJIPipeNode(function = DebuggingFunction.class)
@AddJIPipeInputSlot(value = JIPipeData.class, name = "Input", create = true, optional = true)
@AddJIPipeOutputSlot(value = JIPipeData.class, name = "Output", create = true)
public class ProgressTesterAlgorithm extends JIPipeParameterSlotAlgorithm {

    private int levels = 3;
    private int itemsPerLevel = 4;
    private int stepDelayMs = 250;

    public ProgressTesterAlgorithm(JIPipeNodeInfo info) {
        super(info);
    }

    public ProgressTesterAlgorithm(ProgressTesterAlgorithm other) {
        super(other);
        this.levels = other.levels;
        this.itemsPerLevel = other.itemsPerLevel;
        this.stepDelayMs = other.stepDelayMs;
    }

    @Override
    public void runParameterSet(JIPipeGraphNodeRunContext runContext, JIPipeProgressInfo progressInfo, List<JIPipeTextAnnotation> parameterAnnotations) {
        runLevel(0, progressInfo);
        getFirstOutputSlot().addDataFromSlot(getFirstInputSlot(), progressInfo);
    }

    private void runLevel(int depth, JIPipeProgressInfo progressInfo) {
        progressInfo.setMaxProgress(itemsPerLevel);
        for (int i = 0; i < itemsPerLevel; i++) {
            if (progressInfo.isCancelled()) {
                return;
            }
            JIPipeProgressInfo child = progressInfo.resolve("Level " + (depth + 1), i, itemsPerLevel);
            // R48: finish at operation end (OK after the work, FAILED in the finally; the
            // success path keeps OK because finishNode is idempotent)
            try {
                if (depth + 1 < levels) {
                    runLevel(depth + 1, child);
                } else if (stepDelayMs > 0) {
                    Thread.sleep(stepDelayMs);
                }
                child.finishNode(JIPipeProgressNodeState.OK);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new RuntimeException(e);
            } finally {
                child.finishNode(JIPipeProgressNodeState.FAILED);
            }
            progressInfo.setProgress(i + 1, itemsPerLevel);
        }
    }

    @SetJIPipeDocumentation(name = "Levels", description = "The nesting depth of the generated progress tree. 1 creates flat items directly under the node.")
    @JIPipeParameter("levels")
    public int getLevels() {
        return levels;
    }

    @JIPipeParameter("levels")
    public void setLevels(int levels) {
        this.levels = Math.max(1, levels);
    }

    @SetJIPipeDocumentation(name = "Items per level", description = "The number of child progress items each level creates.")
    @JIPipeParameter("items-per-level")
    public int getItemsPerLevel() {
        return itemsPerLevel;
    }

    @JIPipeParameter("items-per-level")
    public void setItemsPerLevel(int itemsPerLevel) {
        this.itemsPerLevel = Math.max(1, itemsPerLevel);
    }

    @SetJIPipeDocumentation(name = "Step delay (ms)", description = "Milliseconds the leaf items sleep, so bars move visibly and the run lasts long enough to observe.")
    @JIPipeParameter("step-delay-ms")
    public int getStepDelayMs() {
        return stepDelayMs;
    }

    @JIPipeParameter("step-delay-ms")
    public void setStepDelayMs(int stepDelayMs) {
        this.stepDelayMs = Math.max(0, stepDelayMs);
    }
}
