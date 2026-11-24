package org.hkijena.jipipe.desktop.app.settings.ai;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Pins the agent list item's geometry contract: the rows sit in BoxLayout
 * Y_AXIS columns (the agent picker's row stack), which stretches components
 * vertically to fill the container. The item's maximum size must cap the
 * height at the preferred height (each row keeps its measured height, the
 * extra space stays below the last row), while the width stays unbounded so
 * the row still fills its container horizontally.
 */
class JIPipeDesktopAgentListItemTest {

    @Test
    void listItemDoesNotStretchVertically() {
        JIPipeDesktopAgentListItem item = new JIPipeDesktopAgentListItem(
                "Debug agent (mock)", "built-in",
                JIPipeDesktopAgentListItem.State.READY, "Start", null);
        assertEquals(item.getPreferredSize().height, item.getMaximumSize().height,
                "the maximum height must be capped at the preferred height");
        assertEquals(Integer.MAX_VALUE, item.getMaximumSize().width,
                "the width must stay unbounded so the row fills its container");
    }
}
