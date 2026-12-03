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

/**
 * How the cache state of an output slot is displayed (work item 1429).
 * Selected by the "cache-indicator-view-mode" application setting.
 */
public enum JIPipeCacheIndicatorViewMode {
    /**
     * The legacy display: a database icon when the cache is present.
     */
    Icon,
    /**
     * A pre-sized badge with an abbreviated count (e.g. 1.3K). Nodes always
     * reserve the badge space, so they never resize based on the count.
     */
    CompactCount,
    /**
     * A badge with the exact count. Nodes may resize to fit the badge.
     */
    ExactCount;

    /**
     * Abbreviates an item count for the compact badge: exact below 1000,
     * then the K/M/B/T scale with one decimal below 10 and a floored integer
     * otherwise. The result never exceeds 4 characters.
     *
     * @param count the item count (non-negative)
     * @return the abbreviated label, e.g. "0", "921", "1.3K", "999M"
     */
    public static String formatCompactCount(int count) {
        if (count < 1000) {
            return Integer.toString(Math.max(count, 0));
        }
        String[] suffixes = {"K", "M", "B", "T"};
        double value = count;
        for (int i = 0; i < suffixes.length; i++) {
            value /= 1000.0;
            if (value >= 1000.0 && i < suffixes.length - 1) {
                continue;
            }
            if (value < 10.0) {
                int tenths = (int) Math.round(value * 10.0);
                if (tenths % 10 == 0) {
                    return (tenths / 10) + suffixes[i];
                }
                return (tenths / 10) + "." + (tenths % 10) + suffixes[i];
            }
            return ((int) value) + suffixes[i];
        }
        throw new IllegalStateException("unreachable");
    }
}
