package org.hkijena.jipipe.desktop.commons.components.toolbar;

import org.junit.jupiter.api.Test;

import static org.hkijena.jipipe.desktop.commons.components.toolbar.JIPipeDesktopToolBarSolver.Tier;
import static org.junit.jupiter.api.Assertions.*;

class JIPipeDesktopToolBarTierOrderTest {

    @Test
    void anchorSortsBeforePrimary() {
        assertTrue(JIPipeDesktopToolBarAction.compareByTier(Tier.ANCHOR, 0, Tier.PRIMARY, 0) < 0);
    }

    @Test
    void tertiarySortsLast() {
        assertTrue(JIPipeDesktopToolBarAction.compareByTier(Tier.TERTIARY, 0, Tier.SECONDARY, 0) > 0);
    }

    @Test
    void sameTierOrdersNaturally() {
        assertTrue(JIPipeDesktopToolBarAction.compareByTier(Tier.PRIMARY, 1, Tier.PRIMARY, 2) < 0);
        assertEquals(0, JIPipeDesktopToolBarAction.compareByTier(Tier.PRIMARY, 2, Tier.PRIMARY, 2));
    }
}
