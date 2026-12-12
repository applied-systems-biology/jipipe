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

package org.hkijena.jipipe.desktop.commons.components.statusbar;

import java.util.ArrayList;
import java.util.List;

/**
 * Pure solver for the adaptive status bar layout (issue #1482).
 * <p>
 * Given the available width and the measured item widths, decides which
 * collapsible items degrade to icon-only and how much width the status
 * message gets. The message ellipsizes first and always wins the remaining
 * space; collapsible items degrade right-to-left when the message would fall
 * below the floor; anchored items (the AI item and the memory meter, which
 * host notification bubbles) are part of the fixed width and are never
 * degraded. All inputs are measured widths: nothing here depends on rendered
 * text or hardcoded sizes.
 */
public final class JIPipeDesktopStatusBarLayoutSolver {

    private JIPipeDesktopStatusBarLayoutSolver() {
    }

    /**
     * A collapsible item in bar order (left to right).
     *
     * @param index          the index of the item within the collapsibles list
     * @param expandedWidth  the measured width with the full text
     * @param collapsedWidth the measured width icon-only
     */
    public record CollapsibleItem(int index, int expandedWidth, int collapsedWidth) {
    }

    /**
     * The solved layout.
     *
     * @param collapsedIndexes indexes of the collapsibles that must render collapsed
     * @param messageWidth     the width available for the status message (never negative;
     *                         the message is ellipsized when smaller than its full width)
     */
    public record Solution(List<Integer> collapsedIndexes, int messageWidth) {
    }

    /**
     * Solves the layout.
     *
     * @param availableWidth   the width available for all items (container width minus insets)
     * @param fixedWidth       the summed width of the non-collapsible items (left fixed items,
     *                         anchored right items, gaps)
     * @param fullMessageWidth the measured width of the full status message
     * @param collapsibles     the collapsible items in bar order (left to right)
     * @param messageFloor     the minimum width the message should get before collapsibles degrade
     * @return the solution
     */
    public static Solution solve(int availableWidth,
                                 int fixedWidth,
                                 int fullMessageWidth,
                                 List<CollapsibleItem> collapsibles,
                                 int messageFloor) {
        List<Integer> collapsedIndexes = new ArrayList<>();
        int collapsiblesWidth = 0;
        for (CollapsibleItem item : collapsibles) {
            collapsiblesWidth += item.expandedWidth();
        }
        int messageWidth = Math.min(fullMessageWidth, Math.max(0, availableWidth - fixedWidth - collapsiblesWidth));

        // Degrade right-to-left while the message would fall below the floor
        for (int i = collapsibles.size() - 1; i >= 0; i--) {
            if (messageWidth >= messageFloor) {
                break;
            }
            CollapsibleItem item = collapsibles.get(i);
            collapsiblesWidth += item.collapsedWidth() - item.expandedWidth();
            collapsedIndexes.add(item.index());
            messageWidth = Math.min(fullMessageWidth, Math.max(0, availableWidth - fixedWidth - collapsiblesWidth));
        }
        return new Solution(List.copyOf(collapsedIndexes), messageWidth);
    }
}
