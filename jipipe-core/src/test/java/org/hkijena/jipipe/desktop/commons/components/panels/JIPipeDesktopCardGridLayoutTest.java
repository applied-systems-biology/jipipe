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

package org.hkijena.jipipe.desktop.commons.components.panels;

import org.junit.jupiter.api.Test;

import javax.swing.JScrollPane;
import javax.swing.ScrollPaneConstants;
import java.awt.Container;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The card grid's responsive layout math: the column formula, the
 * card/list mode collapse, the equal sizing within rows, and the scroll-pane
 * integration. All tests run headless (no windows): the grid is sized and
 * laid out directly.
 */
class JIPipeDesktopCardGridLayoutTest {

    private static JIPipeDesktopCard card(String title, String text) {
        JIPipeDesktopCard card = new JIPipeDesktopCard();
        card.setHeader(null, title);
        card.setBodyText(text);
        return card;
    }

    @Test
    void columnCountFollowsTheMinWidthFormula() {
        // minCardWidth 260, hgap 12: two cards need 260*2 + 12 = 532 px.
        assertEquals(1, JIPipeDesktopCardGrid.columnCount(531, 260, 12, 0, false));
        assertEquals(2, JIPipeDesktopCardGrid.columnCount(532, 260, 12, 0, false));
        assertEquals(3, JIPipeDesktopCardGrid.columnCount(804, 260, 12, 0, false));
        // The upper bound caps the count.
        assertEquals(2, JIPipeDesktopCardGrid.columnCount(900, 260, 12, 2, false));
        // At least one column, even at absurd widths.
        assertEquals(1, JIPipeDesktopCardGrid.columnCount(50, 260, 12, 0, false));
        // Forced vertical always renders one column.
        assertEquals(1, JIPipeDesktopCardGrid.columnCount(900, 260, 12, 0, true));
    }

    @Test
    void cardModeCollapsesToListBelowTwoColumns() {
        assertEquals(JIPipeDesktopCardGrid.Mode.LIST,
                JIPipeDesktopCardGrid.effectiveMode(JIPipeDesktopCardGrid.Mode.CARD, false, 1));
        assertEquals(JIPipeDesktopCardGrid.Mode.CARD,
                JIPipeDesktopCardGrid.effectiveMode(JIPipeDesktopCardGrid.Mode.CARD, false, 2));
        // Forced vertical stays a (single-column) card grid.
        assertEquals(JIPipeDesktopCardGrid.Mode.CARD,
                JIPipeDesktopCardGrid.effectiveMode(JIPipeDesktopCardGrid.Mode.CARD, true, 1));
        // LIST never upgrades.
        assertEquals(JIPipeDesktopCardGrid.Mode.LIST,
                JIPipeDesktopCardGrid.effectiveMode(JIPipeDesktopCardGrid.Mode.LIST, false, 3));
    }

    @Test
    void gridGivesRowCardsEqualWidthAndEqualHeight() {
        JIPipeDesktopCardGrid grid = new JIPipeDesktopCardGrid();
        grid.setMinCardWidth(260);
        grid.setGaps(12, 12);
        JIPipeDesktopCard a = card("A", "short");
        JIPipeDesktopCard b = card("B", "a considerably longer body text that needs several lines when wrapped at moderate widths to make the row taller than its neighbor");
        grid.addCard(a);
        grid.addCard(b);
        grid.addCard(card("C", "medium body text"));
        grid.setSize(804, 10);
        grid.doLayout();
        assertEquals(JIPipeDesktopCardGrid.Mode.CARD, grid.getMode());
        // Three equal columns of width (804 - 24) / 3 = 260.
        assertEquals(260, a.getWidth());
        assertEquals(260, b.getWidth());
        assertEquals(a.getHeight(), b.getHeight(), "equal row height");
        assertTrue(b.getHeight() > a.getPreferredSize().height, "the taller card drives the row");
    }

    @Test
    void gridCollapsesToListWhenTooNarrow() {
        JIPipeDesktopCardGrid grid = new JIPipeDesktopCardGrid();
        grid.setMinCardWidth(260);
        grid.addCard(card("A", "one"));
        grid.addCard(card("B", "two"));
        grid.setSize(500, 10);
        grid.doLayout();
        assertEquals(JIPipeDesktopCardGrid.Mode.LIST, grid.getMode());
        // One card per row at full width, stacked.
        assertEquals(500, grid.getComponent(0).getWidth());
        assertEquals(500, grid.getComponent(1).getWidth());
        assertTrue(grid.getComponent(0).getY() + grid.getComponent(0).getHeight()
                <= grid.getComponent(1).getY());
    }

    @Test
    void listModeAlwaysStacksFullWidthRows() {
        JIPipeDesktopCardGrid grid = new JIPipeDesktopCardGrid();
        grid.setMode(JIPipeDesktopCardGrid.Mode.LIST);
        grid.addCard(card("A", "one"));
        grid.addCard(card("B", "two"));
        grid.setSize(900, 10);
        grid.doLayout();
        assertEquals(900, grid.getComponent(0).getWidth());
        assertEquals(900, grid.getComponent(1).getWidth());
    }

    @Test
    void uniformHeightMakesAllRowsAsTallAsTheTallestCard() {
        JIPipeDesktopCardGrid grid = new JIPipeDesktopCardGrid();
        grid.setMinCardWidth(260);
        grid.setUniformHeight(true);
        JIPipeDesktopCard shortFirstRow = card("A", "one line");
        JIPipeDesktopCard tallSecondRow = card("B", "a considerably longer body text that needs several lines when wrapped at moderate widths so its row is taller than the first row's cards");
        grid.addCard(shortFirstRow);
        grid.addCard(tallSecondRow);
        grid.addCard(card("C", "another one line card"));
        grid.setSize(532, 10);
        grid.doLayout();
        // Two rows of two columns: the first row's card is as tall as the
        // second row's driving card.
        assertEquals(tallSecondRow.getHeight(), shortFirstRow.getHeight());
    }

    @Test
    void emptyGridHasZeroPreferredSizeAndDoesNotThrow() {
        JIPipeDesktopCardGrid grid = new JIPipeDesktopCardGrid();
        grid.setSize(400, 10);
        grid.doLayout();
        assertEquals(0, grid.getPreferredSize().width);
        assertEquals(0, grid.getPreferredSize().height);
    }

    @Test
    void preferredSizeInsideAViewportUsesTheViewportWidth() {
        JIPipeDesktopCardGrid grid = new JIPipeDesktopCardGrid();
        grid.setMinCardWidth(260);
        // 12 cards: 2 columns at a 600 px viewport = 6 rows, which must
        // overflow the 400 px viewport vertically (the plan's draft used 6
        // cards, whose 3 rows fit - a test-arithmetic defect, ruled in the
        // ledger).
        for (int i = 0; i < 12; i++) {
            grid.addCard(card("Card " + i, "body text " + i));
        }
        JScrollPane scrollPane = new JScrollPane(grid,
                ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED,
                ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
        scrollPane.setSize(600, 400);
        scrollPane.doLayout();
        assertTrue(grid.getPreferredSize().height > 400, "vertical content, height " + grid.getPreferredSize().height);
        assertTrue(grid.getPreferredSize().width <= 600, "no horizontal overflow");
    }

    @Test
    void gridShrinksWhenItsViewportShrinks() {
        JIPipeDesktopCardGrid grid = new JIPipeDesktopCardGrid();
        grid.setMinCardWidth(260);
        for (int i = 0; i < 12; i++) {
            grid.addCard(card("Card " + i, "body text " + i));
        }
        JScrollPane scrollPane = new JScrollPane(grid,
                ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED,
                ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
        scrollPane.setSize(800, 400);
        layoutFully(scrollPane);
        assertTrue(grid.getWidth() > 0);

        // Shrink the pane: the grid must follow (it must never pin at its
        // historical maximum width) and collapse to list rows at 500 px
        // (below two columns of 260 + one gap of 12 = 532).
        scrollPane.setSize(500, 400);
        layoutFully(scrollPane);
        assertTrue(grid.getWidth() <= 500, "grid follows the viewport shrink: " + grid.getWidth());
        assertEquals(JIPipeDesktopCardGrid.Mode.LIST, grid.getMode());
    }

    /**
     * Two layout cascades (headless: no peer, so validate() is a no-op): the
     * viewport assigns the width and sizes the view, then the reflowed
     * preferred height settles the next pass - the same two passes a real
     * scroll pane runs.
     */
    private static void layoutFully(JScrollPane scrollPane) {
        for (int pass = 0; pass < 2; pass++) {
            scrollPane.doLayout();
            if (scrollPane.getViewport().getView() instanceof Container view) {
                view.doLayout();
            }
            scrollPane.getViewport().doLayout();
        }
    }
}
