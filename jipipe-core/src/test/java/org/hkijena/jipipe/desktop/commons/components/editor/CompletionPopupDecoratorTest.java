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

import org.junit.jupiter.api.Test;

import javax.swing.*;
import javax.swing.border.LineBorder;
import java.awt.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

/**
 * The autocomplete window chrome (#1124, user round 4): flat borders, no
 * resize grips, and the description window without the history navigation
 * row (its buttons, its separator line and its grip).
 */
class CompletionPopupDecoratorTest {

    @Test
    void decoratorFlattensTheWindowChrome() throws Exception {
        assumeFalse(GraphicsEnvironment.isHeadless(), "needs a display (JWindow)");
        SwingUtilities.invokeAndWait(() -> {
            JWindow window = new JWindow();
            try {
                JPanel contentPane = new JPanel(new BorderLayout());
                JScrollPane scrollPane = new JScrollPane(new JTextArea(4, 20));
                JPanel grip = new JPanel();
                grip.setName("SizeGrip");
                scrollPane.setCorner(JScrollPane.LOWER_RIGHT_CORNER, grip);
                JPanel bottomPanel = new JPanel(new BorderLayout());
                JToolBar navigationBar = new JToolBar();
                navigationBar.add(new JButton("back"));
                bottomPanel.add(navigationBar, BorderLayout.LINE_START);
                contentPane.add(scrollPane, BorderLayout.CENTER);
                contentPane.add(bottomPanel, BorderLayout.SOUTH);
                window.setContentPane(contentPane);

                new JIPipeCompletionPopupDecorator().decorate(window);

                assertInstanceOf(LineBorder.class, contentPane.getBorder(),
                        "the window has a flat border");
                assertNull(((BorderLayout) contentPane.getLayout()).getLayoutComponent(BorderLayout.SOUTH),
                        "the description window's navigation row is removed");
                assertNull(scrollPane.getCorner(JScrollPane.LOWER_RIGHT_CORNER),
                        "the resize grip is removed");
            } finally {
                window.dispose();
            }
        });
    }

    @Test
    void decoratorKeepsThePlainContentOfThePopupWindow() throws Exception {
        assumeFalse(GraphicsEnvironment.isHeadless(), "needs a display (JWindow)");
        SwingUtilities.invokeAndWait(() -> {
            JWindow window = new JWindow();
            try {
                JPanel contentPane = new JPanel(new BorderLayout());
                JScrollPane scrollPane = new JScrollPane(new JList<>(new String[]{"a"}));
                contentPane.add(scrollPane, BorderLayout.CENTER);
                window.setContentPane(contentPane);

                new JIPipeCompletionPopupDecorator().decorate(window);

                assertInstanceOf(LineBorder.class, contentPane.getBorder());
                assertEquals(1, contentPane.getComponentCount(), "the popup list stays");
            } finally {
                window.dispose();
            }
        });
    }
}
