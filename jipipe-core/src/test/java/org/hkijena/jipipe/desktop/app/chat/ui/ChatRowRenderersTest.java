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

package org.hkijena.jipipe.desktop.app.chat.ui;

import org.hkijena.jipipe.desktop.app.chat.api.JIPipeDesktopAcpEntryType;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

/**
 * Headless tests of the chat row renderer registry and the pure formatting
 * helpers. No row components are instantiated: the registry only resolves
 * renderer instances, and the helpers are static string functions.
 */
class ChatRowRenderersTest {

    @Test
    void everyEntryTypeResolvesToARenderer() {
        for (JIPipeDesktopAcpEntryType type : JIPipeDesktopAcpEntryType.values()) {
            assertNotNull(ChatRowRenderers.forType(type), type.name());
        }
    }

    @Test
    void unknownTypeResolvesToTheFallback() {
        assertSame(ChatRowRenderers.fallback(), ChatRowRenderers.forType(null));
    }

    @Test
    void mcpTypeIsRegisteredWithItsOwnRow() {
        // The declared-type loop above passes even for an unregistered type
        // (the fallback is not null): pin the MCP row's registration itself,
        // so a new MCP entry renders as its own row, not the fallback.
        assertNotSame(ChatRowRenderers.fallback(),
                ChatRowRenderers.forType(JIPipeDesktopAcpEntryType.MCP));
    }

    @Test
    void truncateMiddleKeepsHeadAndTail() {
        // The brief's example ("abcdefghijk" at 10) is internally
        // inconsistent (its expected tail "xyz" is not in the input); this
        // pins the same shape against a consistent input: 13 chars at
        // limit 10 keep head 4, the ellipsis, and tail 5 (the head gets
        // half the room, rounded down, the tail the remainder).
        assertEquals("abcd…ijklm", ChatRowRenderers.truncateMiddle("abcdefghijklm", 10));
        assertEquals("short", ChatRowRenderers.truncateMiddle("short", 10));
        // Below a limit of 3 there is no room for a middle ellipsis, so the
        // helper degrades to a plain prefix.
        assertEquals("he", ChatRowRenderers.truncateMiddle("hello", 2));
    }

    @Test
    void truncateMiddleIsNullAndEmptySafe() {
        assertNull(ChatRowRenderers.truncateMiddle(null, 10));
        assertEquals("", ChatRowRenderers.truncateMiddle("", 10));
        // No truncation when the limit is met or exceeded, and a
        // non-positive limit means "no limit": the input is returned
        // unchanged.
        assertEquals("abcdef", ChatRowRenderers.truncateMiddle("abcdef", 6));
        assertEquals("abcdef", ChatRowRenderers.truncateMiddle("abcdef", 7));
        assertEquals("abcdef", ChatRowRenderers.truncateMiddle("abcdef", -1));
    }

    @Test
    void durationOnlyWhenSeenLive() {
        assertEquals("Running", ChatRowRenderers.formatToolStatus("in_progress", null, true));
        assertEquals("Completed", ChatRowRenderers.formatToolStatus("completed", null, false));
        assertEquals("0:03", ChatRowRenderers.formatDuration(3500L));
        assertEquals("Completed (0:03)", ChatRowRenderers.formatToolStatus("completed", 3500L, true));
    }

    @Test
    void toolStatusLabelsMatchTheEntryModelsStatusIconCases() {
        assertEquals("Completed", ChatRowRenderers.formatToolStatus("completed", 3500L, false));
        assertEquals("Failed", ChatRowRenderers.formatToolStatus("failed", 3500L, false));
        // The duration suffix applies to every terminal status, but only
        // when the row saw the pending state live.
        assertEquals("Failed (0:03)", ChatRowRenderers.formatToolStatus("failed", 3500L, true));
        assertEquals("Cancelled", ChatRowRenderers.formatToolStatus("cancelled", null, true));
        assertEquals("Running", ChatRowRenderers.formatToolStatus("pending", null, true));
        assertEquals("Running", ChatRowRenderers.formatToolStatus(null, null, true));
        assertEquals("Running", ChatRowRenderers.formatToolStatus("in_progress", 3500L, false));
    }

    @Test
    void formatDurationIsMSecLikeTheWorkingRow() {
        assertEquals("0:00", ChatRowRenderers.formatDuration(0L));
        assertEquals("0:05", ChatRowRenderers.formatDuration(5_000L));
        assertEquals("1:00", ChatRowRenderers.formatDuration(60_000L));
        assertEquals("9:59", ChatRowRenderers.formatDuration(599_000L));
        // Whole seconds; a partial second does not tip into the next one.
        assertEquals("0:03", ChatRowRenderers.formatDuration(3_999L));
    }
}
