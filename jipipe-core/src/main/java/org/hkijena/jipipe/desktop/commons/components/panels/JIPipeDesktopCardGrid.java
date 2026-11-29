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

import javax.swing.*;
import java.awt.*;
import java.util.ArrayList;
import java.util.List;

/**
 * The responsive card grid: a panel whose layout manager reflows the cards
 * on every resize.
 * <ul>
 * <li><b>CARD mode</b> (the default): the cards render as a grid - the column
 * count derives from the grid's current width and {@code minCardWidth} (or a
 * fixed upper bound), every card in a row gets the same width and the row's
 * tallest height (the Bootstrap card look).</li>
 * <li><b>LIST mode</b>: one full-width row per card (header left, body
 * flexible middle, actions right).</li>
 * </ul>
 * A CARD grid that is too narrow for two columns (available width below
 * {@code 2 * minCardWidth + hgap}) automatically collapses to LIST - a
 * single full-width card with a footer below wastes space that a list row
 * uses better. LIST never upgrades back; the hosting section decides the
 * default mode.
 * <p>
 * Inside a {@link JScrollPane} (with {@code HORIZONTAL_SCROLLBAR_NEVER}) the
 * preferred size is computed against the viewport's width, so vertical
 * scrolling stays correct - the same contract {@code JIPipeDesktopWrapLayout}
 * uses.
 */
public class JIPipeDesktopCardGrid extends JPanel implements Scrollable {

    /**
     * The grid's view modes. The hosting section sets the default: CARD
     * renders the cards as a responsive grid (actions below the body), LIST
     * renders one row per card (actions flowing right).
     */
    public enum Mode {
        CARD, LIST
    }

    private Mode mode = Mode.CARD;
    /**
     * The last mode the layout actually applied (a CARD grid that collapsed
     * to LIST reports LIST here). Initialized to the requested mode.
     */
    private Mode lastEffectiveMode = Mode.CARD;
    private int minCardWidth = 260;
    private int columns;
    private boolean forceVertical;
    private boolean uniformHeight;
    private int hgap = 12;
    private int vgap = 12;

    /**
     * Creates a card grid in CARD mode.
     */
    public JIPipeDesktopCardGrid() {
        setOpaque(false);
        setLayout(new CardGridLayout());
    }

    /**
     * Sets the grid's default view mode.
     *
     * @param mode CARD (grid) or LIST (rows)
     */
    public void setMode(Mode mode) {
        this.mode = mode != null ? mode : Mode.CARD;
        revalidate();
        repaint();
    }

    /**
     * @return the mode the cards currently render in (a CARD grid that
     *         collapsed to LIST reports LIST; before the first layout this is
     *         the requested mode)
     */
    public Mode getMode() {
        return lastEffectiveMode;
    }

    /**
     * Sets the minimum card width: the driver of the auto column count (as
     * many columns as fit at this width) and of the collapse threshold (a
     * CARD grid narrower than two columns collapses to LIST).
     *
     * @param minCardWidth the minimum card width in pixels
     */
    public void setMinCardWidth(int minCardWidth) {
        this.minCardWidth = Math.max(1, minCardWidth);
        revalidate();
        repaint();
    }

    /**
     * Sets a fixed upper bound on the column count (0 = auto: as many columns
     * as fit at {@code minCardWidth}).
     *
     * @param columns the upper bound, or 0
     */
    public void setColumns(int columns) {
        this.columns = Math.max(0, columns);
        revalidate();
        repaint();
    }

    /**
     * Forces CARD mode into a single full-width column (the cards keep their
     * vertical arrangement and never collapse to LIST).
     *
     * @param forceVertical whether to render one column
     */
    public void setForceVertical(boolean forceVertical) {
        this.forceVertical = forceVertical;
        revalidate();
        repaint();
    }

    /**
     * Makes every row as tall as the tallest card in the grid (instead of the
     * tallest card in the row).
     *
     * @param uniformHeight whether all rows share one height
     */
    public void setUniformHeight(boolean uniformHeight) {
        this.uniformHeight = uniformHeight;
        revalidate();
        repaint();
    }

    /**
     * Sets the gaps between the cards.
     *
     * @param hgap the horizontal gap
     * @param vgap the vertical gap
     */
    public void setGaps(int hgap, int vgap) {
        this.hgap = Math.max(0, hgap);
        this.vgap = Math.max(0, vgap);
        revalidate();
        repaint();
    }

    /**
     * Appends a card to the grid.
     *
     * @param card the card
     */
    public void addCard(JIPipeDesktopCard card) {
        add(card);
        revalidate();
        repaint();
    }

    /**
     * Removes one card from the grid.
     *
     * @param card the card
     */
    public void removeCard(JIPipeDesktopCard card) {
        remove(card);
        revalidate();
        repaint();
    }

    /**
     * Removes every card from the grid.
     */
    public void removeAllCards() {
        removeAll();
        revalidate();
        repaint();
    }

    /**
     * The column count for an available width: as many columns as fit at
     * {@code minCardWidth} (each column at least that wide, gaps between),
     * capped by the upper bound, at least one; forced vertical always
     * renders one column.
     */
    static int columnCount(int availableWidth, int minCardWidth, int hgap, int columnsUpperBound, boolean forceVertical) {
        if (forceVertical) {
            return 1;
        }
        int fit = (availableWidth + hgap) / (minCardWidth + hgap);
        if (columnsUpperBound > 0) {
            fit = Math.min(fit, columnsUpperBound);
        }
        return Math.max(1, fit);
    }

    /**
     * The mode the cards effectively render in: a CARD grid collapses to LIST
     * when fewer than two columns fit (and forceVertical is off); LIST never
     * upgrades.
     */
    static Mode effectiveMode(Mode requested, boolean forceVertical, int columnCount) {
        if (requested == Mode.LIST) {
            return Mode.LIST;
        }
        if (!forceVertical && columnCount < 2) {
            return Mode.LIST;
        }
        return Mode.CARD;
    }

    /**
     * Resolves the width the layout works with: the grid's own current width,
     * else the enclosing viewport's width (the WrapLayout pattern - the
     * first preferred-size query happens before the grid has bounds), else 0
     * (the caller falls back to the single-row size).
     */
    private int resolveAvailableWidth(Container target) {
        if (target.getWidth() > 0) {
            return target.getWidth();
        }
        Container parent = target.getParent();
        while (parent != null) {
            if (parent instanceof JViewport && parent.getWidth() > 0) {
                return parent.getWidth();
            }
            if (parent.getWidth() > 0) {
                return parent.getWidth();
            }
            parent = parent.getParent();
        }
        return 0;
    }

    /**
     * The cards' heights at the given width, stacked with the vertical gaps
     * (the shared math of {@link #preferredLayoutSize} and {@link
     * #layoutContainer}). The cards' effective mode is updated first: it
     * decides the measurement arrangement inside each card.
     */
    private int stackHeight(int availableWidth, boolean applyBounds) {
        int inner = Math.max(0, availableWidth);
        Mode effective = effectiveMode(mode, forceVertical,
                columnCount(inner, minCardWidth, hgap, columns, forceVertical));
        lastEffectiveMode = effective;
        List<JIPipeDesktopCard> cards = cards();
        for (JIPipeDesktopCard card : cards) {
            card.setEffectiveMode(effective);
        }
        if (cards.isEmpty() || inner <= 0) {
            return 0;
        }
        int totalHeight = 0;
        if (effective == Mode.CARD) {
            int cols = columnCount(inner, minCardWidth, hgap, columns, forceVertical);
            int colWidth = (inner - (cols - 1) * hgap) / cols;
            // The uniform-height option measures every card first so all rows
            // share the tallest card's height.
            int uniform = 0;
            if (uniformHeight) {
                for (JIPipeDesktopCard card : cards) {
                    uniform = Math.max(uniform, card.getPreferredHeight(colWidth));
                }
            }
            int index = 0;
            while (index < cards.size()) {
                int rowEnd = Math.min(cards.size(), index + cols);
                int rowHeight = uniform;
                if (!uniformHeight) {
                    for (int i = index; i < rowEnd; i++) {
                        rowHeight = Math.max(rowHeight, cards.get(i).getPreferredHeight(colWidth));
                    }
                }
                if (applyBounds) {
                    for (int i = index; i < rowEnd; i++) {
                        int col = i - index;
                        cards.get(i).setBounds(col * (colWidth + hgap), totalHeight, colWidth, rowHeight);
                    }
                }
                totalHeight += rowHeight + vgap;
                index = rowEnd;
            }
            totalHeight = Math.max(0, totalHeight - vgap);
        } else {
            for (JIPipeDesktopCard card : cards) {
                int rowHeight = card.getPreferredHeight(inner);
                if (applyBounds) {
                    card.setBounds(0, totalHeight, inner, rowHeight);
                }
                totalHeight += rowHeight + vgap;
            }
            totalHeight = Math.max(0, totalHeight - vgap);
        }
        return totalHeight;
    }

    private List<JIPipeDesktopCard> cards() {
        List<JIPipeDesktopCard> result = new ArrayList<>();
        for (Component component : getComponents()) {
            if (component instanceof JIPipeDesktopCard card) {
                result.add(card);
            }
        }
        return result;
    }

    /**
     * A grid always takes the viewport's width: the layout derives its
     * columns from that width, so a horizontal scrollbar never appears and
     * the grid reflows (and shrinks) with the pane. Without this, the
     * viewport would keep the view at its historical preferred width and the
     * grid could never shrink below the width it once had.
     *
     * @return true: the viewport width drives the view's width
     */
    @Override
    public boolean getScrollableTracksViewportWidth() {
        return true;
    }

    /**
     * @return false: the grid's content height must scroll vertically
     */
    @Override
    public boolean getScrollableTracksViewportHeight() {
        return false;
    }

    @Override
    public Dimension getPreferredScrollableViewportSize() {
        return getPreferredSize();
    }

    @Override
    public int getScrollableUnitIncrement(Rectangle visibleRect, int orientation, int direction) {
        return 16;
    }

    @Override
    public int getScrollableBlockIncrement(Rectangle visibleRect, int orientation, int direction) {
        return orientation == SwingConstants.VERTICAL ? visibleRect.height : visibleRect.width;
    }

    private class CardGridLayout implements LayoutManager2 {

        @Override
        public void addLayoutComponent(Component comp, Object constraints) {
            // The cards' order is the container's child order.
        }

        @Override
        public void removeLayoutComponent(Component comp) {
            // The container's child order is the single source.
        }

        @Override
        public Dimension preferredLayoutSize(Container target) {
            synchronized (target.getTreeLock()) {
                List<JIPipeDesktopCard> children = cards();
                if (children.isEmpty()) {
                    return new Dimension(0, 0);
                }
                int width = resolveAvailableWidth(target);
                if (width <= 0) {
                    // No width known yet: FlowLayout parity - every card on
                    // one row at its natural size (the summed width, the
                    // row's tallest height). Both real hosts replace this
                    // path with a viewport width.
                    int naturalWidth = 0;
                    int maxHeight = 0;
                    for (JIPipeDesktopCard card : children) {
                        Dimension pref = card.getPreferredSize();
                        naturalWidth += pref.width;
                        maxHeight = Math.max(maxHeight, pref.height);
                    }
                    naturalWidth += Math.max(0, children.size() - 1) * hgap;
                    return new Dimension(naturalWidth + getInsets().left + getInsets().right,
                            maxHeight + getInsets().top + getInsets().bottom);
                }
                Insets insets = target.getInsets();
                int inner = width - insets.left - insets.right;
                return new Dimension(width, stackHeight(inner, false) + insets.top + insets.bottom);
            }
        }

        @Override
        public Dimension minimumLayoutSize(Container target) {
            return preferredLayoutSize(target);
        }

        @Override
        public Dimension maximumLayoutSize(Container target) {
            return new Dimension(Integer.MAX_VALUE, Integer.MAX_VALUE);
        }

        @Override
        public void layoutContainer(Container target) {
            synchronized (target.getTreeLock()) {
                Insets insets = target.getInsets();
                int inner = target.getWidth() - insets.left - insets.right;
                int totalHeight = stackHeight(Math.max(0, inner), true);
                if (target.getParent() instanceof JViewport
                        && target.getHeight() != totalHeight) {
                    // The viewport sized this grid from the preferred height
                    // of the PREVIOUS width (the width tracks the viewport on
                    // every pass, the height lags one pass): request one more
                    // pass with the fresh width. Converges: the next pass
                    // computes the same height from the same width.
                    target.revalidate();
                }
            }
        }

        @Override
        public void addLayoutComponent(String name, Component comp) {
            // Unused (LayoutManager2's constraint variant is used).
        }

        @Override
        public float getLayoutAlignmentX(Container target) {
            return 0;
        }

        @Override
        public float getLayoutAlignmentY(Container target) {
            return 0;
        }

        @Override
        public void invalidateLayout(Container target) {
            // All geometry is computed on demand; nothing cached.
        }
    }
}
