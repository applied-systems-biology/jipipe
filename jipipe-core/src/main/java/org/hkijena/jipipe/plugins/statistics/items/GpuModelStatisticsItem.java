package org.hkijena.jipipe.plugins.statistics.items;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.TextNode;
import org.hkijena.jipipe.plugins.statistics.JIPipeStatisticsItem;
import org.hkijena.jipipe.plugins.statistics.StatisticsPrivacyLevel;
import org.hkijena.jipipe.utils.HardwareDetector;

public class GpuModelStatisticsItem implements JIPipeStatisticsItem {
    @Override
    public String getId() {
        return "gpu-model";
    }

    @Override
    public String getName() {
        return "GPU model";
    }

    @Override
    public String getDescription() {
        return "The GPU model name";
    }

    @Override
    public StatisticsPrivacyLevel getRequiredPrivacyLevel() {
        return StatisticsPrivacyLevel.Everything;
    }

    @Override
    public JsonNode serialize() {
        return TextNode.valueOf(HardwareDetector.detect().getGpuType());
    }

    @Override
    public void deserialize(JsonNode node) {
    }

    @Override
    public void reset() {
    }

    @Override
    public String getIcon32() {
        return "actions/display.png";
    }

    @Override
    public org.hkijena.jipipe.desktop.commons.components.panels.JIPipeDesktopCardVariant getCardVariant() {
        return org.hkijena.jipipe.desktop.commons.components.panels.JIPipeDesktopCardVariant.Info;
    }
}
