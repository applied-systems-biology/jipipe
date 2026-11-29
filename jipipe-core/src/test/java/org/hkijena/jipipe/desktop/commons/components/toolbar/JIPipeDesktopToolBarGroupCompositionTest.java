package org.hkijena.jipipe.desktop.commons.components.toolbar;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.hkijena.jipipe.desktop.commons.components.toolbar.JIPipeDesktopToolBarSolver.Tier;
import static org.junit.jupiter.api.Assertions.*;

class JIPipeDesktopToolBarGroupCompositionTest {

    @Test
    void getOrCreateGroupIsIdempotentByStableId() {
        JIPipeDesktopToolBar toolBar = new JIPipeDesktopToolBar(JIPipeDesktopToolBar.Mode.INLINE);
        JIPipeDesktopToolBar.Group a = toolBar.getOrCreateGroup("cache", "Cache", Tier.PRIMARY);
        JIPipeDesktopToolBar.Group b = toolBar.getOrCreateGroup("cache", "Cache", Tier.PRIMARY);
        assertSame(a, b);
        assertEquals(1, toolBar.getGroups().size());
    }

    @Test
    void clearDropsGroupsAndIdsAreReusable() {
        JIPipeDesktopToolBar toolBar = new JIPipeDesktopToolBar(JIPipeDesktopToolBar.Mode.INLINE);
        toolBar.getOrCreateGroup("data", "Data", Tier.ANCHOR);
        toolBar.clear();
        assertTrue(toolBar.getGroups().isEmpty());
        assertNotSame(null, toolBar.getOrCreateGroup("data", "Data", Tier.ANCHOR));
    }

    @Test
    void groupsSortByTierThenOrder() {
        JIPipeDesktopToolBar toolBar = new JIPipeDesktopToolBar(JIPipeDesktopToolBar.Mode.INLINE);
        toolBar.getOrCreateGroup("tertiary", "T", Tier.TERTIARY, 0);
        toolBar.getOrCreateGroup("anchor", "A", Tier.ANCHOR, 0);
        toolBar.getOrCreateGroup("primary2", "P2", Tier.PRIMARY, 2);
        toolBar.getOrCreateGroup("primary1", "P1", Tier.PRIMARY, 1);
        List<String> ids = toolBar.getGroups().stream().map(JIPipeDesktopToolBar.Group::getId).toList();
        assertEquals(List.of("anchor", "primary1", "primary2", "tertiary"), ids);
    }

    @Test
    void invisibleGroupsAreNotLaidOut() {
        JIPipeDesktopToolBar toolBar = new JIPipeDesktopToolBar(JIPipeDesktopToolBar.Mode.INLINE);
        JIPipeDesktopToolBar.Group group = toolBar.getOrCreateGroup("export", "Export", Tier.PRIMARY);
        group.setVisible(false);
        assertEquals(List.of(), toolBar.getVisibleGroups());
    }
}
