package org.hkijena.jipipe.desktop.commons.components;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests the display-mode contract of {@link JIPipeDesktopProgressTreePanel} (work item 1432):
 * when the pinned zone and the log list are visible per mode and run state. Pure predicates,
 * no Swing, no store.
 */
class JIPipeDesktopProgressTreePanelDisplayModeTest {

    @Test
    void pinnedZoneVisibilityPerMode() {
        // Combined: the zone shows only while items are pinned
        assertTrue(JIPipeDesktopProgressTreePanel.isPinnedZoneVisible(JIPipeProgressDisplayMode.Combined, true, true));
        assertFalse(JIPipeDesktopProgressTreePanel.isPinnedZoneVisible(JIPipeProgressDisplayMode.Combined, true, false));
        // ProgressOnly: the zone shows while the run is active, with or without pinned rows
        assertTrue(JIPipeDesktopProgressTreePanel.isPinnedZoneVisible(JIPipeProgressDisplayMode.ProgressOnly, true, false));
        assertFalse(JIPipeDesktopProgressTreePanel.isPinnedZoneVisible(JIPipeProgressDisplayMode.ProgressOnly, false, true));
        // LogOnly: never
        assertFalse(JIPipeDesktopProgressTreePanel.isPinnedZoneVisible(JIPipeProgressDisplayMode.LogOnly, true, true));
    }

    @Test
    void logListVisibilityPerMode() {
        // ProgressOnly hides the log while the run is active (the end-of-run flip restores it)
        assertFalse(JIPipeDesktopProgressTreePanel.isLogListVisible(JIPipeProgressDisplayMode.ProgressOnly, true, true));
        assertTrue(JIPipeDesktopProgressTreePanel.isLogListVisible(JIPipeProgressDisplayMode.ProgressOnly, false, true));
        // Otherwise the log follows the existing Show log switch
        assertTrue(JIPipeDesktopProgressTreePanel.isLogListVisible(JIPipeProgressDisplayMode.Combined, true, true));
        assertFalse(JIPipeDesktopProgressTreePanel.isLogListVisible(JIPipeProgressDisplayMode.Combined, true, false));
        assertTrue(JIPipeDesktopProgressTreePanel.isLogListVisible(JIPipeProgressDisplayMode.LogOnly, true, true));
    }
}
