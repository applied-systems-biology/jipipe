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

import javax.swing.JButton;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.ScrollPaneConstants;
import java.awt.BorderLayout;
import java.awt.Container;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The viewport-tracking scroll content: the width must follow the viewport
 * in BOTH directions. Regression pin for the AI store page's ratchet: its
 * plain GridBag content kept the view at the historical maximum width (the
 * wrapping text areas' self-referential preferred widths), so the page - and
 * with it the agents search row - grew with the pane and never shrank back.
 * All tests run headless (no windows): the layout is driven manually, the
 * same two passes a real scroll pane runs.
 */
class JIPipeDesktopViewportTrackingPanelTest {

    @Test
    void contentShrinksAndGrowsWithItsViewport() {
        JIPipeDesktopViewportTrackingPanel content = new JIPipeDesktopViewportTrackingPanel();
        content.setLayout(new GridBagLayout());
        GridBagConstraints constraints = new GridBagConstraints();
        constraints.gridx = 0;
        constraints.weightx = 1;
        constraints.fill = GridBagConstraints.HORIZONTAL;
        content.add(sectionWithWrappingText(), constraints);

        JScrollPane scrollPane = new JScrollPane(content,
                ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED,
                ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
        scrollPane.setSize(1700, 400);
        layoutFully(scrollPane);
        assertTrue(content.getWidth() <= 1700, "tracks the wide viewport: " + content.getWidth());

        // Shrink: the view must follow (a plain panel pins at the historical
        // maximum width here - the pinned ratchet).
        scrollPane.setSize(900, 400);
        layoutFully(scrollPane);
        assertTrue(content.getWidth() <= 900,
                "the content must shrink with the viewport: " + content.getWidth());
    }

    /**
     * One section like the AI store page's: a BorderLayout body hosting a
     * wrapping read-only text area (the card body pattern) whose preferred
     * width is self-referential, plus a wide action button.
     */
    private static JPanel sectionWithWrappingText() {
        JPanel section = new JPanel(new BorderLayout(8, 8));
        section.setOpaque(false);
        JTextArea body = new JTextArea("a wrapping description body whose preferred width is dominated by "
                + "the full unwrapped text, which makes a plain scroll view pin at its historical width");
        body.setLineWrap(true);
        body.setWrapStyleWord(true);
        body.setEditable(false);
        body.setBorder(null);
        body.setOpaque(false);
        section.add(body, BorderLayout.CENTER);
        section.add(new JButton("Action"), BorderLayout.EAST);
        return section;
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
