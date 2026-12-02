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

package org.hkijena.jipipe.desktop.app.chat.ui;

import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.desktop.app.chat.api.JIPipeDesktopAcpChatLogEntry;
import org.hkijena.jipipe.desktop.app.chat.api.JIPipeDesktopAcpEntryType;
import org.hkijena.jipipe.utils.ThemeUtils;

import javax.swing.*;
import java.awt.*;
import java.awt.event.ComponentAdapter;
import java.awt.event.ComponentEvent;

/**
 * One {@link JIPipeDesktopAcpEntryType#NOTICE}, {@link
 * JIPipeDesktopAcpEntryType#ERROR}, or {@link
 * JIPipeDesktopAcpEntryType#COMPACTION} entry, as a bordered block (the
 * style the old log UI used for notices and the prototype validated): a
 * tinted panel with a one-pixel semantic border, holding the entry's icon,
 * a bold title (the entry's title or the type's), and the entry's content
 * below (wrapped).
 * <p>
 * The block's tint and border follow the entry's semantic type: errors take
 * the theme's danger colors, notices and compactions take the info colors.
 * The content is rendered as plain text (these entries carry prose or a
 * short note, not markdown).
 * <p>
 * Notice blocks are static: they render once and never update in place, so
 * the contract's no-op {@code update} default applies. The class is the
 * stateless renderer the registry holds (its no-arg instance);
 * {@link #render} returns a fresh row per entry.
 */
public class NoticeRow extends JPanel implements ChatRowRenderer {

    /**
     * The nominal seed height for a width-aware height measurement: a
     * realistic layout hint, not a maximum (the measured height is the
     * wrapped text's height at the width, whatever it is).
     */
    private static final int SEED_HEIGHT = 100;

    public NoticeRow() {
        super(new BorderLayout());
        setOpaque(false);
    }

    /**
     * Creates a rendered row for one notice entry.
     *
     * @param entry the NOTICE/ERROR/COMPACTION entry to render
     */
    public NoticeRow(JIPipeDesktopAcpChatLogEntry entry) {
        this();
        build(entry);
    }

    @Override
    public JComponent render(JIPipeDesktopAcpChatLogEntry entry, boolean live) {
        // A fresh row per entry (the registry instance is a stateless
        // factory).
        return new NoticeRow(entry);
    }

    /**
     * Builds the bordered, tinted block from the entry.
     */
    private void build(JIPipeDesktopAcpChatLogEntry entry) {
        var style = ThemeUtils.getCurrentStyle();
        boolean isError = entry.getType() == JIPipeDesktopAcpEntryType.ERROR;
        Color borderColor = isError ? style.getDangerColor() : style.getInfoColor();
        Color background = isError ? style.getDangerBackground() : style.getInfoBackground();

        JPanel block = new JPanel(new BorderLayout(8, 0));
        block.setOpaque(true);
        block.setBackground(background);
        block.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(borderColor, 1),
                BorderFactory.createEmptyBorder(8, 12, 8, 12)));

        String iconName = entry.getIcon() != null && !entry.getIcon().isEmpty()
                ? entry.getIcon()
                : entry.getType().getIconName();
        JLabel iconLabel = new JLabel(JIPipe.RESOURCES.getIcon16(iconName));

        String title = entry.getTitle() != null && !entry.getTitle().isEmpty()
                ? entry.getTitle()
                : entry.getType().getTitle();
        JLabel titleLabel = new JLabel(title, JLabel.LEFT);
        titleLabel.setForeground(style.getTextForeground());
        titleLabel.setFont(titleLabel.getFont().deriveFont(Font.BOLD));

        JPanel head = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        head.setOpaque(false);
        head.add(iconLabel);
        head.add(titleLabel);
        block.add(head, BorderLayout.NORTH);

        String content = entry.getContent();
        if (content != null && !content.isBlank()) {
            // The content is a wrapped plain-text area. Like every wrapped
            // text component in the transcript, its preferred size is pinned
            // to (layout width, wrapped height measured at that width): the
            // width is the area's current width (the block fills the row
            // width, so this is the row width minus the block's border) and
            // the height is measured width-aware. A width change re-wraps
            // the text, so the pin is refreshed on resize whose width
            // changed; the re-measure converges (a height-only change fires
            // no further resize).
            final PinnedArea contentArea = new PinnedArea(content);
            contentArea.setEditable(false);
            contentArea.setOpaque(false);
            contentArea.setLineWrap(true);
            contentArea.setWrapStyleWord(true);
            contentArea.setForeground(style.getTextForeground());
            contentArea.addComponentListener(new ComponentAdapter() {
                @Override
                public void componentResized(ComponentEvent e) {
                    if (contentArea.getWidth() != contentArea.measuredWidth) {
                        pinArea(contentArea);
                    }
                }
            });
            pinArea(contentArea);
            block.add(contentArea, BorderLayout.CENTER);
        }

        add(block, BorderLayout.CENTER);
    }

    /**
     * Pins a wrapped content area's preferred size at its current width (see
     * the content comment in {@link #build} for the rationale): the height is
     * the wrapped height at that width, measured by a detached probe area
     * (same text, wrap settings, font, and border) so the live area is never
     * sized for measurement. A width below 2 means "not laid out yet": the
     * area's own preferred size stands until the first layout re-measures it.
     * <p>
     * The method ends with a layout pass mark of the row (see
     * {@link JIPipeDesktopAcpChatLogUI#markRowForLayout}): the resize event
     * that triggered this re-measure lands AFTER the layout pass that changed
     * the width, so the row's own preferred-size cache is stale until
     * invalidated (without it, a narrowed row clips its last lines and a
     * widened row keeps a blank band). The row itself is invalidated, not
     * only revalidated, so a pending add or remove cannot swallow the
     * re-layout (#1423).
     *
     * @param area the pinned area
     */
    private void pinArea(PinnedArea area) {
        int width = area.getWidth();
        if (width < 2) {
            area.measuredWidth = 0;
        } else {
            JTextArea probe = new JTextArea(area.getText());
            probe.setLineWrap(true);
            probe.setWrapStyleWord(true);
            probe.setFont(area.getFont());
            probe.setBorder(area.getBorder());
            probe.setSize(width, SEED_HEIGHT);
            int height = probe.getPreferredSize().height;
            area.setPreferredSize(new Dimension(width, height));
            area.measuredWidth = width;
        }
        JIPipeDesktopAcpChatLogUI.markRowForLayout(this);
    }

    /**
     * A wrapped text area that remembers the width its preferred size was
     * last pinned at, so a height-only resize (the text grew by one line)
     * does not re-run the width-aware measurement.
     */
    private static final class PinnedArea extends JTextArea {
        private int measuredWidth;

        private PinnedArea(String text) {
            super(text);
        }
    }
}
