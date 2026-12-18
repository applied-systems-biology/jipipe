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

package org.hkijena.jipipe.desktop.commons.components.editor;

import org.fife.ui.autocomplete.Completion;
import org.hkijena.jipipe.utils.UIUtils;

import javax.swing.*;
import java.awt.*;

/**
 * The completion popup row of the code editors (#1124, IntelliJ-style):
 * one flat row per completion with the kind's glyph, the name and signature
 * on the first line, the description in a smaller, dimmed second line, and
 * the app's flat selection colors. Replaces the default renderer's single
 * plain line (which mixed definition strings and description junk).
 */
public class JIPipeCompletionCellRenderer extends JPanel implements ListCellRenderer<Object> {

    private final JLabel iconLabel = new JLabel();
    private final JLabel nameLabel = new JLabel();
    private final JLabel descriptionLabel = new JLabel();

    public JIPipeCompletionCellRenderer() {
        setLayout(new BoxLayout(this, BoxLayout.LINE_AXIS));
        setBorder(BorderFactory.createEmptyBorder(2, 6, 2, 6));
        setOpaque(false);
        iconLabel.setOpaque(false);
        add(iconLabel);
        add(Box.createHorizontalStrut(6));
        nameLabel.setOpaque(false);
        add(nameLabel);
        add(Box.createHorizontalStrut(8));
        descriptionLabel.setOpaque(false);
        descriptionLabel.setFont(descriptionLabel.getFont()
                .deriveFont(Font.PLAIN, (float) (descriptionLabel.getFont().getSize() - 1)));
        descriptionLabel.setForeground(UIManager.getColor("Label.disabledForeground"));
        add(descriptionLabel);
        add(Box.createHorizontalGlue());
    }

    @Override
    public Component getListCellRendererComponent(JList<?> list, Object value, int index,
                                                  boolean selected, boolean hasFocus) {
        if (value instanceof Completion completion) {
            iconLabel.setIcon(completion.getIcon());
            if (completion instanceof JIPipeFunctionCompletion function) {
                setRow(function.getTypeText(), function.getDescriptionText());
            } else if (completion instanceof JIPipeCompletionData.VariableCompletionWithReplacement variable) {
                setRow(variable.getTypeText(), variable.getDescriptionText());
            } else {
                // Keywords and every other completion kind: the plain text
                String text = String.valueOf(completion);
                setRow(text, null);
            }
        } else {
            iconLabel.setIcon(null);
            setRow(String.valueOf(value), null);
        }
        if (selected) {
            // The app's flat selection: filled background, no outline (the
            // list paints the full row; the padding keeps the text off the edge)
            setBackground(UIManager.getColor("List.selectionBackground"));
            nameLabel.setForeground(UIManager.getColor("List.selectionForeground"));
            descriptionLabel.setForeground(UIManager.getColor("List.selectionForeground"));
            setOpaque(true);
        } else {
            nameLabel.setForeground(UIManager.getColor("Label.foreground"));
            descriptionLabel.setForeground(UIManager.getColor("Label.disabledForeground"));
            setOpaque(false);
        }
        return this;
    }

    private void setRow(String name, String description) {
        nameLabel.setText(name);
        descriptionLabel.setText(description);
        descriptionLabel.setVisible(description != null && !description.isEmpty());
    }
}
