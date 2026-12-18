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

import org.fife.ui.rsyntaxtextarea.PopupWindowDecorator;

import javax.swing.*;
import java.awt.*;

/**
 * Flattens the chrome of the autocomplete windows (#1124, user round 4):
 * both the completion popup and the description window get the app's flat
 * hairline border, the resize grips are removed, and the description
 * window's history navigation row (the arrow buttons, the separator line
 * above it and its grip) is removed entirely. Installed once per JVM; the
 * autocomplete library calls it for every window it creates.
 */
public class JIPipeCompletionPopupDecorator extends PopupWindowDecorator {

    private static final String DECORATION_PROPERTY = "org.fife.ui.autocomplete.allowDecoratedAutoCompleteWindows";
    private static boolean installed;

    /**
     * Installs the decorator (idempotent): enables the library's decoration
     * hook and registers this decorator globally.
     */
    public static synchronized void install() {
        if (installed) {
            return;
        }
        installed = true;
        System.setProperty(DECORATION_PROPERTY, "true");
        PopupWindowDecorator.set(new JIPipeCompletionPopupDecorator());
    }

    @Override
    public void decorate(JWindow window) {
        Container contentPane = window.getContentPane();
        if (contentPane instanceof JComponent component) {
            component.setBorder(BorderFactory.createLineBorder(lineColor(), 1));
            // The description window carries the history navigation row at
            // SOUTH (the arrow buttons, the line above them and the size
            // grip): removing it is the flat design
            if (component.getLayout() instanceof BorderLayout layout) {
                Component south = layout.getLayoutComponent(BorderLayout.SOUTH);
                if (south instanceof JComponent) {
                    component.remove(south);
                }
            }
        }
        removeSizeGrips(window);
    }

    /**
     * Removes the library's resize grips (they sit in the scroll pane's
     * corner of the popup window).
     */
    private void removeSizeGrips(Container container) {
        for (Component child : container.getComponents()) {
            if (child instanceof JScrollPane scrollPane) {
                for (String key : new String[]{JScrollPane.LOWER_RIGHT_CORNER, JScrollPane.LOWER_LEFT_CORNER}) {
                    Component corner = scrollPane.getCorner(key);
                    if (corner != null && (corner.getClass().getSimpleName().contains("SizeGrip")
                            || "SizeGrip".equals(corner.getName()))) {
                        scrollPane.setCorner(key, null);
                    }
                }
            }
            if (child instanceof Container nested) {
                removeSizeGrips(nested);
            }
        }
    }

    private static Color lineColor() {
        Color color = UIManager.getColor("Component.borderColor");
        if (color == null) {
            color = UIManager.getColor("controlShadow");
        }
        return color != null ? color : new Color(180, 180, 180);
    }
}
