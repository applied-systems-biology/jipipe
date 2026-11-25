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

import org.hkijena.jipipe.desktop.commons.theme.JIPipeDesktopModernThemeStyle;
import org.hkijena.jipipe.utils.ColorUtils;
import org.hkijena.jipipe.utils.ThemeUtils;
import org.hkijena.jipipe.utils.UIUtils;

import javax.swing.*;
import java.awt.*;

/**
 * One card of the card toolkit: a uniform scaffold with an optional header
 * (icon + bold title, optional subtitle line), a body (a wrapping read-only
 * text via {@link #setBodyText} or an arbitrary component via {@link
 * #setBody}), and an optional footer row (status chips, action buttons)
 * separated by a top border line.
 * <p>
 * The card renders in two effective modes (driven by the owning {@link
 * JIPipeDesktopCardGrid}): CARD stacks the blocks vertically (the Bootstrap
 * card look), LIST arranges them as one row (header left, body flexible
 * middle, footer right). The blocks are shared between the two internal
 * layouts: switching the mode re-parents them, so buttons stay wired and no
 * content is rebuilt.
 * <p>
 * The card reports its height for a given width ({@link
 * #getPreferredHeight(int)}): the wrapping body is measured at the width the
 * grid's column gives it, so a card in a narrow column is taller than the
 * same card in a wide one. No text size is ever assumed.
 */
public class JIPipeDesktopCard extends JPanel {

    /**
     * The gap between the header and the body, and around the footer (a pure
     * gap, not a text size).
     */
    private static final int BLOCK_GAP = 8;

    /**
     * The LIST row's gap between header, body, and footer (the content
     * pane's BorderLayout hgap, on BOTH sides of the body).
     */
    private static final int LIST_ROW_GAP = 12;

    private final JLabel iconLabel = new JLabel();
    private final JLabel titleLabel = new JLabel();
    private final JLabel subtitleLabel = new JLabel();
    private final JLabel inlineMetaLabel = new JLabel();
    private final JPanel titleRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
    private final JPanel headerBlock = new JPanel();
    private JComponent body;
    private JTextArea bodyText;
    private FooterPanel footerBlock;
    private final JPanel cardContentPane = new JPanel();
    private final JPanel listContentPane = new JPanel();
    private JIPipeDesktopCardGrid.Mode effectiveMode = JIPipeDesktopCardGrid.Mode.CARD;
    private JIPipeDesktopCardVariant variant = JIPipeDesktopCardVariant.Default;

    /**
     * Creates an empty card (no header, body, or footer until set).
     */
    public JIPipeDesktopCard() {
        super(new BorderLayout());
        setOpaque(false);
        setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(ThemeUtils.getCurrentStyle().getBorderColor(), 1),
                BorderFactory.createEmptyBorder(10, 10, 10, 10)));
        titleLabel.setFont(titleLabel.getFont().deriveFont(Font.BOLD));
        titleLabel.setForeground(UIManager.getColor("Label.foreground"));
        subtitleLabel.setForeground(UIManager.getColor("Label.disabledForeground"));
        inlineMetaLabel.setForeground(UIManager.getColor("Label.disabledForeground"));
        iconLabel.setVerticalAlignment(SwingConstants.CENTER);

        titleRow.setOpaque(false);
        headerBlock.setOpaque(false);
        headerBlock.setLayout(new BoxLayout(headerBlock, BoxLayout.Y_AXIS));
        headerBlock.setBorder(BorderFactory.createEmptyBorder(0, 0, BLOCK_GAP, 0));
        // BoxLayout lays a child out relative to the LARGEST alignment among
        // the siblings (the container's own alignmentX is not consulted): one
        // child at the default 0.5 shifts the group's alignment frame to the
        // center, floating narrow children (subtitle, value label) away from
        // the padding inset. Every child of the two BoxLayouts therefore
        // carries the left alignment; the containers carry it too so they
        // stay left-aligned as children of the content pane.
        titleRow.setAlignmentX(LEFT_ALIGNMENT);
        subtitleLabel.setAlignmentX(LEFT_ALIGNMENT);
        headerBlock.setAlignmentX(LEFT_ALIGNMENT);
        cardContentPane.setOpaque(false);
        cardContentPane.setLayout(new BoxLayout(cardContentPane, BoxLayout.Y_AXIS));
        cardContentPane.setAlignmentX(LEFT_ALIGNMENT);
        listContentPane.setOpaque(false);
        listContentPane.setLayout(new BorderLayout(LIST_ROW_GAP, 0));
        applyVariantTint();
        assemble();
    }

    /**
     * Sets the header (no subtitle). Null values omit their part.
     *
     * @param icon  the header icon, or null for none
     * @param title the header title
     */
    public void setHeader(Icon icon, String title) {
        setHeader(icon, title, null);
    }

    /**
     * Sets the header. Null values omit their part; the subtitle renders as a
     * muted second line (the list-mode rows' meta line).
     *
     * @param icon     the header icon, or null for none
     * @param title    the header title
     * @param subtitle the subtitle line, or null for none
     */
    public void setHeader(Icon icon, String title, String subtitle) {
        iconLabel.setIcon(icon);
        titleLabel.setText(title != null ? title : "");
        subtitleLabel.setText(subtitle != null ? subtitle : "");
        inlineMetaLabel.setText("");
        assemble();
    }

    /**
     * Sets the header with the meta rendered INLINE after the title (a muted
     * label on the title row, e.g. a version next to an agent name) instead
     * of the stacked subtitle line. Null values omit their part; any stacked
     * subtitle is cleared.
     *
     * @param icon       the header icon, or null for none
     * @param title      the header title
     * @param inlineMeta the inline meta text, or null for none
     */
    public void setHeaderInlineMeta(Icon icon, String title, String inlineMeta) {
        iconLabel.setIcon(icon);
        titleLabel.setText(title != null ? title : "");
        subtitleLabel.setText("");
        inlineMetaLabel.setText(inlineMeta != null ? inlineMeta : "");
        assemble();
    }

    /**
     * Sets the body to a wrapping read-only text (the standard description
     * body): it is measured height-for-width, so a narrow column grows the
     * card's height instead of clipping the text.
     *
     * @param text the body text
     */
    public void setBodyText(String text) {
        JTextArea textArea = UIUtils.createReadonlyBorderlessTextArea(text);
        textArea.setForeground(UIManager.getColor("Label.disabledForeground"));
        setBody(textArea);
        this.bodyText = textArea;
    }

    /**
     * Sets the body to an arbitrary component (replaces any previous body).
     * The component is measured with its own preferred size; a component that
     * wraps text must be height-for-width aware to grow in narrow columns.
     *
     * @param body the body component, or null for none
     */
    public void setBody(JComponent body) {
        this.body = body;
        this.bodyText = null;
        if (body != null) {
            body.setAlignmentX(LEFT_ALIGNMENT);
        }
        assemble();
    }

    /**
     * Appends one component to the footer row (a status chip, an action
     * button). The footer (and its top separator in CARD mode) appears with
     * the first component.
     *
     * @param component the footer component
     */
    public void addFooterComponent(Component component) {
        if (footerBlock == null) {
            // No layout margins: FlowLayout's hgap also applies BEFORE the
            // first and AFTER the last component, which would inset the row
            // against the card's padding. The spacing lives in the struts
            // between the components.
            footerBlock = new FooterPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
            footerBlock.setOpaque(false);
            // A sibling at the default 0.5 alignment would shift the content
            // pane's alignment frame (see the constructor comment)
            footerBlock.setAlignmentX(LEFT_ALIGNMENT);
        }
        if (footerBlock.getComponentCount() > 0) {
            footerBlock.add(Box.createHorizontalStrut(BLOCK_GAP));
        }
        footerBlock.add(component);
        applyFooterMode();
        assemble();
    }

    /**
     * Switches the card's internal layout. The blocks are re-parented (not
     * rebuilt), so footer components stay wired. Package-private: the owning
     * grid drives the mode.
     *
     * @param mode the effective mode
     */
    void setEffectiveMode(JIPipeDesktopCardGrid.Mode mode) {
        if (this.effectiveMode == mode) {
            return;
        }
        this.effectiveMode = mode;
        assemble();
    }

    /**
     * @return the card's currently rendered mode
     */
    JIPipeDesktopCardGrid.Mode getEffectiveMode() {
        return effectiveMode;
    }

    /**
     * The card's height at the given total width (the grid's layout math
     * measures every card at its column width before positioning it).
     *
     * @param width the total width the card would occupy (border included)
     * @return the preferred height at that width
     */
    public int getPreferredHeight(int width) {
        Insets insets = getInsets();
        int available = Math.max(0, width - insets.left - insets.right);
        Dimension headerSize = headerBlock.getPreferredSize();
        Dimension footerSize = footerBlock != null ? footerBlock.getPreferredSize() : new Dimension();
        if (effectiveMode == JIPipeDesktopCardGrid.Mode.CARD) {
            int bodyHeight = measuredBodyHeight(available);
            int footerHeight = measuredFooterHeight(available);
            return insets.top + headerSize.height + bodyHeight + footerHeight + insets.bottom;
        }
        // LIST: one row; its height is the tallest block. The body wraps at
        // the width the layout actually gives it: the header's (west) and the
        // footer's (east) widths and the row gaps on BOTH sides of the body
        // are taken, or a row with wide footer buttons would measure its text
        // far wider than it renders and clip it.
        int bodyAvailable = Math.max(0,
                available - headerSize.width - footerSize.width - 2 * LIST_ROW_GAP);
        int bodyHeight = measuredBodyHeight(bodyAvailable);
        int rowHeight = Math.max(headerSize.height, Math.max(bodyHeight, footerSize.height));
        return insets.top + rowHeight + insets.bottom;
    }

    @Override
    public Dimension getPreferredSize() {
        Insets insets = getInsets();
        Dimension headerSize = headerBlock.getPreferredSize();
        Dimension bodySize = body != null ? body.getPreferredSize() : new Dimension();
        Dimension footerSize = footerBlock != null ? footerBlock.getPreferredSize() : new Dimension();
        int naturalWidth;
        if (effectiveMode == JIPipeDesktopCardGrid.Mode.CARD) {
            naturalWidth = Math.max(headerSize.width, Math.max(bodySize.width, footerSize.width));
        } else {
            naturalWidth = headerSize.width + LIST_ROW_GAP + bodySize.width + LIST_ROW_GAP + footerSize.width;
        }
        int totalWidth = naturalWidth + insets.left + insets.right;
        // The height must be measured at the width the card will ACTUALLY get.
        // Once the grid has sized the card, the natural width (often the
        // footer's single-row width) can be wider than the column, and a
        // footer that fits one row at its natural width wraps at the narrower
        // column width: measuring at the natural width reported a height
        // without that row and clipped it.
        int height = getPreferredHeight(totalWidth);
        if (getWidth() > 0 && getWidth() < totalWidth) {
            // Never report less than the height the card needs at the width it
            // actually occupies: the parent may keep the card narrower than its
            // natural width, and there a wrapping footer needs more rows.
            height = Math.max(height, getPreferredHeight(getWidth()));
        }
        return new Dimension(totalWidth, height);
    }

    /**
     * A card never consents to being smaller than its content: its minimum
     * size is its preferred size (the same contract the grid's layout already
     * applies). Form-panel hosts run a GridBagLayout minimum-size pass when
     * the content is momentarily measured taller than the container (the
     * first layout after a rebuild); with the layout default minimum the
     * cards collapsed to bare header strips for that pass.
     */
    @Override
    public Dimension getMinimumSize() {
        return getPreferredSize();
    }

    /**
     * Measures the body's height at the given available width: the wrapping
     * text area is measured height-for-width (laid out at the width, then the
     * wrapped height is read back); other bodies report their natural
     * preferred height.
     */
    private int measuredBodyHeight(int availableWidth) {
        if (body == null) {
            return 0;
        }
        if (body == bodyText) {
            Dimension previous = bodyText.getSize();
            bodyText.setSize(Math.max(1, availableWidth), Short.MAX_VALUE);
            int height = bodyText.getPreferredSize().height;
            bodyText.setSize(previous);
            return height;
        }
        return body.getPreferredSize().height;
    }

    /**
     * Measures the footer's height at the given width by the same row
     * breaking FlowLayout performs: a footer whose components need more width
     * than the card offers grows to a second row. Measuring its single-row
     * preferred height clipped the wrapped components (the MCP capability
     * card's "Copy instructions" button disappeared entirely).
     *
     * @param availableWidth the card content width
     * @return the footer's height, 0 without a footer
     */
    private int measuredFooterHeight(int availableWidth) {
        return footerBlock != null ? footerBlock.getWrappedHeight(availableWidth) : 0;
    }

    /**
     * Sets the card's variant: a semantic accent color that tints the header
     * block (the theme's color mixed into the panel background, the old
     * statistics card's rule). {@link JIPipeDesktopCardVariant#Default} tints
     * nothing.
     *
     * @param variant the variant
     */
    public void setVariant(JIPipeDesktopCardVariant variant) {
        this.variant = variant != null ? variant : JIPipeDesktopCardVariant.Default;
        applyVariantTint();
        revalidate();
        repaint();
    }

    /**
     * Applies the variant's header tint (build-time theme colors, per the
     * codebase's constraint).
     */
    private void applyVariantTint() {
        JIPipeDesktopModernThemeStyle style = ThemeUtils.getCurrentStyle();
        Color variantColor = variant.resolveColor(style);
        if (variantColor != null) {
            headerBlock.setBackground(ColorUtils.mix(variantColor,
                    UIManager.getColor("Panel.background"), 0.92));
            headerBlock.setOpaque(true);
        } else {
            headerBlock.setOpaque(false);
        }
    }

    /**
     * Rebuilds the header block's content from the current icon, title, and
     * subtitle fields (labels are reused; the block is small, so the rebuild
     * on every set is not a concern).
     */
    private void rebuildHeader() {
        headerBlock.removeAll();
        titleRow.removeAll();
        if (iconLabel.getIcon() != null) {
            titleRow.add(iconLabel);
            titleRow.add(Box.createHorizontalStrut(BLOCK_GAP));
        }
        titleRow.add(titleLabel);
        if (!inlineMetaLabel.getText().isEmpty()) {
            titleRow.add(Box.createHorizontalStrut(BLOCK_GAP));
            titleRow.add(inlineMetaLabel);
        }
        headerBlock.add(titleRow);
        if (!subtitleLabel.getText().isEmpty()) {
            headerBlock.add(subtitleLabel);
        }
    }

    /**
     * The footer's look follows the mode: left-aligned below a separator
     * line in CARD mode, right-aligned without a separator in LIST mode.
     */
    private void applyFooterMode() {
        if (footerBlock == null) {
            return;
        }
        FlowLayout layout = (FlowLayout) footerBlock.getLayout();
        if (effectiveMode == JIPipeDesktopCardGrid.Mode.CARD) {
            layout.setAlignment(FlowLayout.LEFT);
            footerBlock.setBorder(BorderFactory.createCompoundBorder(
                    BorderFactory.createMatteBorder(1, 0, 0, 0, UIUtils.getControlBorderColor()),
                    BorderFactory.createEmptyBorder(BLOCK_GAP, 0, 0, 0)));
        } else {
            layout.setAlignment(FlowLayout.RIGHT);
            footerBlock.setBorder(null);
        }
    }

    /**
     * Assembles the active content container from the shared blocks (add
     * re-parents a component, removing it from its previous container).
     */
    private void assemble() {
        removeAll();
        rebuildHeader();
        if (effectiveMode == JIPipeDesktopCardGrid.Mode.CARD) {
            cardContentPane.removeAll();
            cardContentPane.add(headerBlock);
            if (body != null) {
                cardContentPane.add(body);
            }
            if (footerBlock != null) {
                cardContentPane.add(footerBlock);
            }
            add(cardContentPane, BorderLayout.CENTER);
        } else {
            listContentPane.removeAll();
            listContentPane.add(headerBlock, BorderLayout.WEST);
            if (body != null) {
                listContentPane.add(body, BorderLayout.CENTER);
            }
            if (footerBlock != null) {
                listContentPane.add(footerBlock, BorderLayout.EAST);
            }
            add(listContentPane, BorderLayout.CENTER);
        }
        applyFooterMode();
        revalidate();
        repaint();
    }

    /**
     * The footer row: a FlowLayout panel that reports the height of its
     * WRAPPED rows for a given width. A plain FlowLayout panel always reports
     * its single-row preferred height, so a BoxLayout parent (the card's
     * content pane) would give it one row and the wrapped components were
     * laid out below its bottom edge - the MCP capability card's "Copy
     * instructions" button disappeared that way.
     */
    private static final class FooterPanel extends JPanel {

        private static final long serialVersionUID = 1L;

        FooterPanel(FlowLayout layout) {
            super(layout);
        }

        /**
         * The height of the rows the footer wraps into at the given width.
         * Mirrors FlowLayout.layoutContainer's own row breaking exactly
         * (it wraps against width - insets - hgap*2 and advances by
         * vgap + rowHeight per row).
         *
         * @param availableWidth the width the footer will be laid out at
         * @return the wrapped height, at least the single-row height
         */
        int getWrappedHeight(int availableWidth) {
            FlowLayout layout = (FlowLayout) getLayout();
            Insets insets = getInsets();
            int maxWidth = Math.max(1, availableWidth - insets.left - insets.right - layout.getHgap() * 2);
            int x = 0;
            int rowHeight = 0;
            int totalHeight = 0;
            for (Component component : getComponents()) {
                if (!component.isVisible()) {
                    continue;
                }
                Dimension pref = component.getPreferredSize();
                if (x == 0 || x + pref.width <= maxWidth) {
                    if (x > 0) {
                        x += layout.getHgap();
                    }
                    x += pref.width;
                    rowHeight = Math.max(rowHeight, pref.height);
                } else {
                    x = pref.width;
                    totalHeight += layout.getVgap() + rowHeight;
                    rowHeight = pref.height;
                }
            }
            totalHeight += rowHeight + insets.top + insets.bottom;
            return totalHeight;
        }

        @Override
        public Dimension getPreferredSize() {
            Dimension preferred = super.getPreferredSize();
            // The hosting BoxLayout queries this BEFORE laying the footer out,
            // so the footer's own width is still 0: use the width the
            // container is about to give it, or a wrapping footer reports one
            // row and its last components are clipped below its bottom edge.
            int width = getWidth();
            if (width <= 0 && getParent() != null) {
                width = getParent().getWidth();
            }
            if (width > 0) {
                preferred.height = Math.max(preferred.height, getWrappedHeight(width));
            }
            return preferred;
        }

        @Override
        public Dimension getMinimumSize() {
            return getPreferredSize();
        }
    }
}
