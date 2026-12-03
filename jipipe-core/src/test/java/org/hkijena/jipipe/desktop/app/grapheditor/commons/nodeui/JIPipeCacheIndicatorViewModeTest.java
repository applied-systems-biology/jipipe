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

package org.hkijena.jipipe.desktop.app.grapheditor.commons.nodeui;

import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.api.parameters.JIPipeParameterTypeInfo;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.awt.Canvas;
import java.awt.Font;
import java.awt.FontMetrics;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Tests the pure logic of the cache indicator view modes (work item 1429):
 * the compact count abbreviation. No Swing interaction.
 * <p>
 * Format contract: counts below 1000 are exact; larger counts use the K/M/B/T
 * scale with one decimal below 10 and a floored integer otherwise, so the
 * label never exceeds 4 characters. Floor (not round) keeps the bound: 999999
 * renders as "999K", 1000000 as "1M". Integer tenths math avoids locale
 * decimal commas (the primary user base runs a German locale).
 */
class JIPipeCacheIndicatorViewModeTest {

    @BeforeAll
    static void boot() {
        JIPipe.ensureInstance();
    }

    @Test
    void compactCountFormatsAbbreviated() {
        assertEquals("0", JIPipeCacheIndicatorViewMode.formatCompactCount(0));
        assertEquals("921", JIPipeCacheIndicatorViewMode.formatCompactCount(921));
        assertEquals("999", JIPipeCacheIndicatorViewMode.formatCompactCount(999));
        assertEquals("1K", JIPipeCacheIndicatorViewMode.formatCompactCount(1000));
        assertEquals("1.3K", JIPipeCacheIndicatorViewMode.formatCompactCount(1300));
        assertEquals("10K", JIPipeCacheIndicatorViewMode.formatCompactCount(10500));
        assertEquals("99K", JIPipeCacheIndicatorViewMode.formatCompactCount(99999));
        assertEquals("999K", JIPipeCacheIndicatorViewMode.formatCompactCount(999999));
        // Tenths rounding crosses the unit boundary without exceeding 4 chars
        assertEquals("10K", JIPipeCacheIndicatorViewMode.formatCompactCount(9999));
        assertEquals("1.1K", JIPipeCacheIndicatorViewMode.formatCompactCount(1050));
        assertEquals("1M", JIPipeCacheIndicatorViewMode.formatCompactCount(1000000));
        assertEquals("2.5M", JIPipeCacheIndicatorViewMode.formatCompactCount(2500000));
        assertEquals("999M", JIPipeCacheIndicatorViewMode.formatCompactCount(999999999));
        assertEquals("1B", JIPipeCacheIndicatorViewMode.formatCompactCount(1000000000));
        assertEquals("2.1B", JIPipeCacheIndicatorViewMode.formatCompactCount(Integer.MAX_VALUE));
    }

    /**
     * Presence, not exact counts: plugins may register more parameter types.
     */
    @Test
    void viewModeIsRegisteredAsParameterType() {
        JIPipeParameterTypeInfo info = JIPipe.getParameterTypes()
                .getInfoById("jipipe:ui:cache-indicator-view-mode");
        assertNotNull(info, "the cache indicator view mode parameter type is not registered");
        assertEquals(JIPipeCacheIndicatorViewMode.class, info.getFieldClass(),
                "the parameter type is bound to the wrong field class");
    }

    private static FontMetrics fontMetrics() {
        return new Canvas().getFontMetrics(new Font(Font.DIALOG, Font.PLAIN, 10));
    }

    @Test
    void iconModeKeepsTheCurrentFixedZone() {
        assertEquals(22, JIPipeDesktopGraphNodeUI.outputIndicatorZoneNativeWidth(
                fontMetrics(), JIPipeCacheIndicatorViewMode.Icon, null));
        assertEquals(22, JIPipeDesktopGraphNodeUI.outputIndicatorZoneNativeWidth(
                fontMetrics(), JIPipeCacheIndicatorViewMode.Icon, 921));
    }

    /**
     * The compact zone is pre-sized: identical for every count, so nodes
     * never resize based on the count.
     */
    @Test
    void compactModeZoneIsIndependentOfTheCount() {
        FontMetrics fm = fontMetrics();
        int reference = JIPipeDesktopGraphNodeUI.outputIndicatorZoneNativeWidth(
                fm, JIPipeCacheIndicatorViewMode.CompactCount, null);
        for (int count : new int[]{0, 1, 921, 1300, 999999, Integer.MAX_VALUE}) {
            assertEquals(reference, JIPipeDesktopGraphNodeUI.outputIndicatorZoneNativeWidth(
                    fm, JIPipeCacheIndicatorViewMode.CompactCount, count),
                    "the compact zone must not depend on the count");
        }
    }

    /**
     * Sizing contract: the badge is right-aligned with minimum space to the
     * slot name. The slot geometry gives a label-to-badge gap of
     * zone - badgeWidth - 3, so zone - badgeWidth >= 7 guarantees a gap of at
     * least 4px for every count.
     */
    @Test
    void zoneGuaranteesMinimumSpaceToTheSlotName() {
        FontMetrics fm = fontMetrics();
        for (JIPipeCacheIndicatorViewMode mode : JIPipeCacheIndicatorViewMode.values()) {
            for (Integer count : new Integer[]{null, 0, 9, 921, 1300, 999999, Integer.MAX_VALUE}) {
                int zone = JIPipeDesktopGraphNodeUI.outputIndicatorZoneNativeWidth(fm, mode, count);
                assertTrue(zone >= 22, "the zone must be at least the legacy icon zone");
                if (mode == JIPipeCacheIndicatorViewMode.Icon) {
                    continue;
                }
                String label = count == null ? "0"
                        : (mode == JIPipeCacheIndicatorViewMode.CompactCount
                                ? JIPipeCacheIndicatorViewMode.formatCompactCount(count)
                                : Integer.toString(count));
                int badgeWidth = JIPipeDesktopGraphNodeUI.cacheBadgeNativeWidth(fm, label);
                assertTrue(zone - badgeWidth >= 7,
                        "the zone must reserve the badge width plus the minimum gap");
            }
        }
    }

    @Test
    void exactModeZoneAdaptsToTheCount() {
        FontMetrics fm = fontMetrics();
        assertEquals(22, JIPipeDesktopGraphNodeUI.outputIndicatorZoneNativeWidth(
                fm, JIPipeCacheIndicatorViewMode.ExactCount, null));
        int small = JIPipeDesktopGraphNodeUI.outputIndicatorZoneNativeWidth(
                fm, JIPipeCacheIndicatorViewMode.ExactCount, 9);
        int large = JIPipeDesktopGraphNodeUI.outputIndicatorZoneNativeWidth(
                fm, JIPipeCacheIndicatorViewMode.ExactCount, 1234567);
        assertTrue(large > small, "the exact zone must grow for longer counts");
    }

    /**
     * A FontMetrics stub with distinct glyph widths (a wide "0", a narrow
     * "9") to prove the compact zone covers labels made of any digit, not
     * only the digits a fixed reference set happens to contain.
     */
    private static final class UnevenDigitMetrics extends FontMetrics {

        private UnevenDigitMetrics() {
            super(new Font(Font.DIALOG, Font.PLAIN, 10));
        }

        @Override
        public int stringWidth(String str) {
            int width = 0;
            for (int i = 0; i < str.length(); i++) {
                char c = str.charAt(i);
                if (c == '0') {
                    width += 10;
                } else if (c == '9') {
                    width += 4;
                } else if (c == '.') {
                    width += 2;
                } else {
                    width += 6;
                }
            }
            return width;
        }
    }

    /**
     * The compact reference must bound every label the format can produce,
     * whatever digit is widest. A fixed reference set containing only "9"
     * digits under-measures when another digit is wider.
     */
    @Test
    void compactZoneCoversLabelsWithAnyDigits() {
        FontMetrics uneven = new UnevenDigitMetrics();
        int zone = JIPipeDesktopGraphNodeUI.outputIndicatorZoneNativeWidth(
                uneven, JIPipeCacheIndicatorViewMode.CompactCount, null);
        int widest = JIPipeDesktopGraphNodeUI.cacheBadgeNativeWidth(uneven, "000K");
        assertTrue(zone - widest >= 7,
                "the compact zone must cover labels built from the widest digit");
    }
}
