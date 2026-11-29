package org.hkijena.jipipe.desktop.app.settings.ai;

import org.hkijena.jipipe.api.capabilities.JIPipeCapability;
import org.hkijena.jipipe.api.capabilities.JIPipeCapabilityRegistry;
import org.hkijena.jipipe.api.capabilities.JIPipeCapabilityRequirementPlan;
import org.junit.jupiter.api.Test;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class JIPipeDesktopCapabilityInstallDialogTest {

    private static JIPipeCapabilityRequirementPlan chainPlan() {
        JIPipeCapabilityRegistry reg = new JIPipeCapabilityRegistry();
        reg.register(new JIPipeCapability("embedding", "ai", "Embedding", "", null, List.of()));
        reg.register(new JIPipeCapability("mcp", "ai", "MCP", "", null, List.of("embedding")));
        reg.register(new JIPipeCapability("acp", "ai", "ACP", "", null, List.of("mcp", "embedding")));
        return reg.planInstall("acp");
    }

    @Test
    void installTargetsOfLeafPlanContainTheRequestedCapability() {
        JIPipeCapabilityRegistry reg = new JIPipeCapabilityRegistry();
        reg.register(new JIPipeCapability("embedding", "ai", "Embedding", "", null, List.of()));
        JIPipeCapabilityRequirementPlan plan = reg.planInstall("embedding");
        assertEquals(List.of("embedding"), JIPipeDesktopCapabilityInstallDialog.installTargetIds(plan));
    }

    @Test
    void installTargetsOfChainPlanAppendTheRequestedCapabilityLast() {
        assertEquals(List.of("embedding", "mcp", "acp"),
                JIPipeDesktopCapabilityInstallDialog.installTargetIds(chainPlan()));
    }
}
