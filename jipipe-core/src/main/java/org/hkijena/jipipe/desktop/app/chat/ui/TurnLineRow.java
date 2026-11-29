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
import org.hkijena.jipipe.utils.ThemeUtils;

import javax.swing.*;
import java.awt.*;

/**
 * One dim turn line: a {@code STATUS} entry (a turn-start or usage line) or
 * a {@code COMPLETE} entry (a turn end).
 * <p>
 * The row is a single muted line: the entry's icon, the entry's title
 * (falling back to the type's title, e.g. "Complete"), the entry's content
 * as an optional detail (the turn's label or the finished note, muted and
 * italic), and the secondary title as an optional right-aligned note (e.g.
 * a live turn end's measured time; a restored entry carries nothing, so
 * nothing renders).
 * <p>
 * Turn lines are static: they render once and never update in place, so the
 * contract's no-op {@code update} default applies. The class is the
 * stateless renderer the registry holds (its no-arg instance);
 * {@link #render} returns a fresh row per entry.
 */
public class TurnLineRow extends JPanel implements ChatRowRenderer {

    public TurnLineRow() {
        super(new BorderLayout(8, 0));
        setOpaque(false);
    }

    /**
     * Creates a rendered row for one turn line entry.
     *
     * @param entry the STATUS/COMPLETE entry to render
     */
    public TurnLineRow(JIPipeDesktopAcpChatLogEntry entry) {
        this();
        build(entry);
    }

    @Override
    public JComponent render(JIPipeDesktopAcpChatLogEntry entry, boolean live) {
        // A fresh row per entry (the registry instance is a stateless
        // factory).
        return new TurnLineRow(entry);
    }

    /**
     * Builds the muted line: icon, title, and detail in the left part (the
     * west cell), the optional secondary note right-aligned (the east cell).
     */
    private void build(JIPipeDesktopAcpChatLogEntry entry) {
        Color muted = ThemeUtils.getCurrentStyle().getTextMuted();

        JPanel left = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
        left.setOpaque(false);

        String iconName = entry.getIcon() != null && !entry.getIcon().isEmpty()
                ? entry.getIcon()
                : entry.getType().getIconName();
        JLabel iconLabel = new JLabel(JIPipe.RESOURCES.getIcon16(iconName));
        iconLabel.setForeground(muted);
        left.add(iconLabel);

        String title = entry.getTitle() != null && !entry.getTitle().isEmpty()
                ? entry.getTitle()
                : entry.getType().getTitle();
        JLabel titleLabel = new JLabel(title);
        titleLabel.setForeground(muted);
        titleLabel.setFont(titleLabel.getFont().deriveFont(Font.ITALIC));
        left.add(titleLabel);

        String detail = entry.getContent();
        if (detail != null && !detail.isBlank()) {
            JLabel detailLabel = new JLabel(detail);
            detailLabel.setForeground(muted);
            detailLabel.setFont(detailLabel.getFont().deriveFont(Font.ITALIC));
            left.add(detailLabel);
        }
        add(left, BorderLayout.CENTER);

        String secondary = entry.getSecondaryTitle();
        if (secondary != null && !secondary.isBlank()) {
            JPanel right = new JPanel(new FlowLayout(FlowLayout.RIGHT, 4, 0));
            right.setOpaque(false);
            if (entry.getSecondaryIcon() != null && !entry.getSecondaryIcon().isEmpty()) {
                JLabel secondaryIconLabel = new JLabel(JIPipe.RESOURCES.getIcon16(entry.getSecondaryIcon()));
                secondaryIconLabel.setForeground(muted);
                right.add(secondaryIconLabel);
            }
            JLabel secondaryLabel = new JLabel(secondary);
            secondaryLabel.setForeground(muted);
            right.add(secondaryLabel);
            add(right, BorderLayout.EAST);
        }
    }
}
