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

import org.hkijena.jipipe.desktop.app.chat.api.JIPipeDesktopAcpChatLogEntry;
import org.hkijena.jipipe.desktop.app.chat.api.JIPipeDesktopAcpEntryType;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

/**
 * Headless tests of the chat log host's live tool-call update routing
 * ({@link JIPipeDesktopAcpChatLogUI#routeToolCallUpdate(Map, JIPipeDesktopAcpChatLogEntry, boolean)}).
 * <p>
 * The rows are constructed directly (creating Swing components headless is
 * fine; the tests assert the routing, not painting) and the routing helper is
 * the pure seam: a TOOL_CALL_UPDATE applies to the row whose tool call id
 * matches and is silently dropped when no rendered row matches (the row
 * scrolled out of the window, a history boundary, or an unknown id).
 */
class ChatToolCallRoutingTest {

    @BeforeAll
    static void headless() {
        System.setProperty("java.awt.headless", "true");
    }

    @Test
    void updateRoutesToTheRowWithTheSameId() {
        // Build the map with a live ToolCallRow for "tc-1" (the row class is
        // instantiated here; this is construction, not interaction).
        ToolCallRow row = (ToolCallRow) ChatRowRenderers.forType(JIPipeDesktopAcpEntryType.TOOL_CALL)
                .render(call("tc-1"), true);
        Map<String, ToolCallRow> rows = new HashMap<>();
        rows.put("tc-1", row);
        ToolCallRow routed = JIPipeDesktopAcpChatLogUI.routeToolCallUpdate(rows, update("tc-1", "completed"), true);
        assertSame(row, routed);
    }

    @Test
    void updateForAnUnknownIdIsDropped() {
        assertNull(JIPipeDesktopAcpChatLogUI.routeToolCallUpdate(new HashMap<>(), update("tc-x", "completed"), true));
    }

    @Test
    void updateForNullIdRoutesToTheNullIdRow() {
        // Defensive: an agent that never names a tool call id still routes
        // its updates to the row rendered without an id (null matches null).
        ToolCallRow row = (ToolCallRow) ChatRowRenderers.forType(JIPipeDesktopAcpEntryType.TOOL_CALL)
                .render(call(null), true);
        Map<String, ToolCallRow> rows = new HashMap<>();
        rows.put("", row);
        ToolCallRow routed = JIPipeDesktopAcpChatLogUI.routeToolCallUpdate(rows, update(null, "completed"), true);
        assertSame(row, routed);
    }

    private static JIPipeDesktopAcpChatLogEntry call(String toolCallId) {
        JIPipeDesktopAcpChatLogEntry entry = new JIPipeDesktopAcpChatLogEntry(JIPipeDesktopAcpEntryType.TOOL_CALL, null);
        entry.setToolCallUpdate(false);
        entry.setToolCallId(toolCallId);
        return entry;
    }

    private static JIPipeDesktopAcpChatLogEntry update(String toolCallId, String status) {
        JIPipeDesktopAcpChatLogEntry entry = new JIPipeDesktopAcpChatLogEntry(JIPipeDesktopAcpEntryType.TOOL_CALL, null);
        entry.setToolCallUpdate(true);
        entry.setToolCallId(toolCallId);
        entry.setSecondaryTitle(capitalize(status));
        return entry;
    }

    private static String capitalize(String status) {
        return Character.toUpperCase(status.charAt(0)) + status.substring(1);
    }
}
