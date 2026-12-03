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

import org.junit.jupiter.api.Test;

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
        assertEquals("1M", JIPipeCacheIndicatorViewMode.formatCompactCount(1000000));
        assertEquals("2.5M", JIPipeCacheIndicatorViewMode.formatCompactCount(2500000));
        assertEquals("999M", JIPipeCacheIndicatorViewMode.formatCompactCount(999999999));
        assertEquals("1B", JIPipeCacheIndicatorViewMode.formatCompactCount(1000000000));
        assertEquals("2.1B", JIPipeCacheIndicatorViewMode.formatCompactCount(Integer.MAX_VALUE));
    }
}
