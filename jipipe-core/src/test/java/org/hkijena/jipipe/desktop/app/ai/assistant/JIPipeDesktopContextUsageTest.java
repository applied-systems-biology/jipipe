package org.hkijena.jipipe.desktop.app.ai.assistant;

import org.hkijena.jipipe.desktop.app.chat.ui.JIPipeDesktopChatUsage;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class JIPipeDesktopContextUsageTest {

    @Test
    void formatUsesKUnderAMillionWithSize() {
        assertEquals("12.3k / 200k", JIPipeDesktopChatUsage.format(12345L, 200000L));
    }

    @Test
    void formatUsesMAboveAMillion() {
        assertEquals("1.2M", JIPipeDesktopChatUsage.format(1234567L, null));
    }

    @Test
    void formatShowsUsedAloneWithoutSize() {
        assertEquals("12.3k", JIPipeDesktopChatUsage.format(12345L, null));
    }

    @Test
    void formatZeroAndNegativeAreEmpty() {
        assertEquals("", JIPipeDesktopChatUsage.format(0L, 0L));
        assertEquals("", JIPipeDesktopChatUsage.format(null, null));
        assertEquals("", JIPipeDesktopChatUsage.format(-1L, 1000L));
    }

    @Test
    void formatHasNoDecimalsBelowTenThousand() {
        assertEquals("500 / 1000", JIPipeDesktopChatUsage.format(500L, 1000L));
    }
}
