package org.hkijena.jipipe.desktop.commons.components.toolbar;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.hkijena.jipipe.desktop.commons.components.toolbar.JIPipeDesktopToolBarSolver.Tier;
import static org.junit.jupiter.api.Assertions.*;

/** Tests the right-aligned run split of the adaptive toolbar (work item #1433). */
class JIPipeDesktopToolBarRightAlignmentTest {

    @Test
    void partitionSplitsTheFlatOrderIntoTheTwoRuns() {
        JIPipeDesktopToolBar toolBar = new JIPipeDesktopToolBar(JIPipeDesktopToolBar.Mode.INLINE);
        toolBar.getOrCreateGroup("tools", "Tools", Tier.ANCHOR, 0);
        toolBar.getOrCreateGroup("context", "Selection", Tier.TERTIARY, 0);
        toolBar.getOrCreateGroup("zoom", "Zoom", Tier.PRIMARY, 0).setRightAligned(true);
        toolBar.getOrCreateGroup("edit", "Edit", Tier.PRIMARY, 1).setRightAligned(true);
        toolBar.getOrCreateGroup("view", "View", Tier.SECONDARY, 0).setRightAligned(true);

        List<JIPipeDesktopToolBar.Group> flat = toolBar.getVisibleGroups();
        assertEquals(List.of("tools", "zoom", "edit", "view", "context"),
                flat.stream().map(JIPipeDesktopToolBar.Group::getId).toList());

        JIPipeDesktopToolBar.Runs runs = JIPipeDesktopToolBar.partitionRuns(flat);
        assertEquals(List.of("tools", "context"), runs.left().stream().map(JIPipeDesktopToolBar.Group::getId).toList());
        assertEquals(List.of("zoom", "edit", "view"), runs.right().stream().map(JIPipeDesktopToolBar.Group::getId).toList());
    }

    @Test
    void partitionYieldsAnEmptyCounterpartForASingleRun() {
        JIPipeDesktopToolBar toolBar = new JIPipeDesktopToolBar(JIPipeDesktopToolBar.Mode.INLINE);
        toolBar.getOrCreateGroup("a", "A", Tier.PRIMARY).setRightAligned(true);
        toolBar.getOrCreateGroup("b", "B", Tier.SECONDARY).setRightAligned(true);

        JIPipeDesktopToolBar.Runs runs = JIPipeDesktopToolBar.partitionRuns(toolBar.getVisibleGroups());
        assertTrue(runs.left().isEmpty());
        assertEquals(List.of("a", "b"), runs.right().stream().map(JIPipeDesktopToolBar.Group::getId).toList());
    }
}
