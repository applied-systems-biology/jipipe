package org.hkijena.jipipe.desktop.app.ai.assistant;

import org.hkijena.jipipe.api.acp.AcpAgentCatalog;
import org.hkijena.jipipe.api.acp.AcpAgentCatalogEntry;
import org.hkijena.jipipe.desktop.app.settings.ai.JIPipeDesktopAgentListItem;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class JIPipeDesktopAgentPickerRowTest {

    private static final String JSON = """
        {"agents":[
          {"id":"gemini-cli","name":"Gemini CLI","version":"1.0",
           "distribution":{"binary":{"linux-x86_64":{"archive":"https://example.com/g.tar.gz","cmd":"agent","sha256":"x"}}}},
          {"id":"installed-agent","name":"Installed Agent","version":"2.0",
           "distribution":{"binary":{"linux-x86_64":{"archive":"https://example.com/i.tar.gz","cmd":"agent","sha256":"x"}}}},
          {"id":"pkg-agent","name":"Pkg Agent","version":"3.0",
           "distribution":{"npx":{"package":"pkg-agent@3.0"}}}
        ]}
        """;

    private static AcpAgentCatalogEntry entry(String id) {
        for (AcpAgentCatalogEntry candidate : AcpAgentCatalog.parse(JSON)) {
            if (candidate.id().equals(id)) {
                return candidate;
            }
        }
        throw new IllegalArgumentException("no entry " + id);
    }

    private static JIPipeDesktopAgentPickerPanel.PickerRow row(AcpAgentCatalogEntry entry,
                                                               JIPipeDesktopAgentListItem.State state) {
        return new JIPipeDesktopAgentPickerPanel.PickerRow(entry, false, state, null);
    }

    @Test
    void filterMatchesNameIdAndKindCaseInsensitive() {
        AcpAgentCatalogEntry gemini = entry("gemini-cli");
        assertTrue(JIPipeDesktopAgentPickerPanel.matchesFilter(gemini, "gem"));
        assertTrue(JIPipeDesktopAgentPickerPanel.matchesFilter(gemini, "GEMINI"));
        assertTrue(JIPipeDesktopAgentPickerPanel.matchesFilter(gemini, "cli"));
        assertTrue(JIPipeDesktopAgentPickerPanel.matchesFilter(gemini, "gemini-cli"));
        assertFalse(JIPipeDesktopAgentPickerPanel.matchesFilter(gemini, "claude"));
        assertTrue(JIPipeDesktopAgentPickerPanel.matchesFilter(gemini, ""));
        assertTrue(JIPipeDesktopAgentPickerPanel.matchesFilter(gemini, "   "));
        assertTrue(JIPipeDesktopAgentPickerPanel.matchesFilter(gemini, null));
    }

    @Test
    void sortPutsDebugAgentFirstThenReadyThenInstallableThenUnavailable() {
        // Catalog order: gemini (ready binary), pkg (unavailable: no node on the
        // test path is irrelevant here because the tier is derived from the
        // distribution shape; see the installable/unavailable rows below).
        JIPipeDesktopAgentPickerPanel.PickerRow debug =
                new JIPipeDesktopAgentPickerPanel.PickerRow(null, true,
                        JIPipeDesktopAgentListItem.State.READY, null);
        JIPipeDesktopAgentPickerPanel.PickerRow ready = row(entry("installed-agent"),
                JIPipeDesktopAgentListItem.State.READY);
        JIPipeDesktopAgentPickerPanel.PickerRow installable = row(entry("gemini-cli"),
                JIPipeDesktopAgentListItem.State.NOT_INSTALLED);
        JIPipeDesktopAgentPickerPanel.PickerRow unavailable = row(entry("pkg-agent"),
                JIPipeDesktopAgentListItem.State.NOT_INSTALLED);

        List<JIPipeDesktopAgentPickerPanel.PickerRow> sorted = JIPipeDesktopAgentPickerPanel.sortedRows(
                List.of(unavailable, installable, ready, debug));

        assertSame(debug, sorted.get(0), "the debug agent pseudo-row is pinned first");
        assertSame(ready, sorted.get(1), "ready rows follow");
        assertSame(installable, sorted.get(2), "installable rows follow ready ones");
        assertSame(unavailable, sorted.get(3), "unavailable rows come last");
    }
}
