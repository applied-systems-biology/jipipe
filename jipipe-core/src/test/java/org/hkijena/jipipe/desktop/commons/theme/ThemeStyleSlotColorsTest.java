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

package org.hkijena.jipipe.desktop.commons.theme;

import com.fasterxml.jackson.databind.JsonNode;
import org.hkijena.jipipe.utils.ThemeUtils;
import org.hkijena.jipipe.utils.json.JsonUtils;
import org.junit.jupiter.api.Test;

import java.net.URL;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Work item 1429 housekeeping: the slot state colors (disconnected, cached,
 * cached with 0 rows) moved into the theme style. Every bundled style must
 * carry all three keys: a missing key silently falls back to the class
 * default (the light value), which would render wrong on dark themes. The
 * built-in "JIPipe Light" style is the class default and has no file.
 */
public class ThemeStyleSlotColorsTest {

    private static final String[] BUNDLED_STYLE_IDS = {
            "JIPipe Classic Light", "JIPipe Dark", "JIPipe Dark Neon", "JIPipe Dark High Contrast"
    };
    private static final String[] COLOR_KEYS = {
            "node-slot-cached", "node-slot-disconnected", "node-slot-cache-empty"
    };

    @Test
    void bundledStylesCarryTheSlotStateColors() throws Exception {
        for (String styleId : BUNDLED_STYLE_IDS) {
            URL resource = ThemeUtils.class.getResource(
                    "/org/hkijena/jipipe/styles/" + styleId + ".json");
            assertNotNull(resource, "bundled style '" + styleId + "' is missing");
            JsonNode node = JsonUtils.getObjectMapper().readTree(resource);
            for (String key : COLOR_KEYS) {
                assertTrue(node.has(key),
                        "bundled style '" + styleId + "' must define '" + key + "'");
            }
        }
    }

    @Test
    void styleDeserializationCarriesTheColors() {
        for (String styleId : BUNDLED_STYLE_IDS) {
            JIPipeDesktopModernThemeStyle style = ThemeUtils.getStyleFromId(styleId);
            assertNotNull(style, "bundled style '" + styleId + "' could not be read");
            assertNotNull(style.getNodeSlotCached(), styleId + " node-slot-cached");
            assertNotNull(style.getNodeSlotDisconnected(), styleId + " node-slot-disconnected");
            assertNotNull(style.getNodeSlotCacheEmpty(), styleId + " node-slot-cache-empty");
        }
    }
}
