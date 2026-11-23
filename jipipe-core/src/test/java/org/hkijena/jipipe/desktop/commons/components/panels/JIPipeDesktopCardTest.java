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
import javax.swing.JLabel;
import javax.swing.JTextArea;
import javax.swing.JPanel;
import java.awt.Component;
import java.awt.Container;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The card scaffold's height-for-width contract: the measured geometry the
 * grid's layout math builds on.
 */
class JIPipeDesktopCardTest {

    private static String longText() {
        return "MCP service exposing JIPipe operations to agents and a very long unbreakablewordthatmustnotoverflowthecontainerwithoutwrappinginsomeway";
    }

    @Test
    void bodyTextCardIsTallerAtNarrowWidthThanAtWideWidth() {
        JIPipeDesktopCard card = new JIPipeDesktopCard();
        card.setHeader(null, "MCP");
        card.setBodyText(longText());
        int narrow = card.getPreferredHeight(220);
        int wide = card.getPreferredHeight(600);
        assertTrue(narrow > wide, "narrow " + narrow + " must exceed wide " + wide);
    }

    @Test
    void unbreakableLongWordStillGrowsTheHeightWithoutNegativeSize() {
        JIPipeDesktopCard card = new JIPipeDesktopCard();
        card.setBodyText("aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa");
        int height = card.getPreferredHeight(120);
        assertTrue(height > 0);
        // Larger than the same card with a short text at the same width.
        JIPipeDesktopCard shortCard = new JIPipeDesktopCard();
        shortCard.setBodyText("ok");
        assertTrue(height >= shortCard.getPreferredHeight(120));
    }

    @Test
    void headerSubtitleAndFooterAffectTheHeight() {
        JIPipeDesktopCard plain = new JIPipeDesktopCard();
        plain.setHeader(null, "Title");
        JIPipeDesktopCard withSubtitle = new JIPipeDesktopCard();
        withSubtitle.setHeader(null, "Title", "1.0.5");
        JIPipeDesktopCard withFooter = new JIPipeDesktopCard();
        withFooter.setHeader(null, "Title");
        withFooter.addFooterComponent(new JLabel("Ready"));
        assertTrue(withSubtitle.getPreferredHeight(400) > plain.getPreferredHeight(400));
        assertTrue(withFooter.getPreferredHeight(400) > plain.getPreferredHeight(400));
    }

    @Test
    void listModeBodyIsMeasuredWithTheFooterAndBothGapsTaken() {
        // The collapsed capability card's shape: header west, wrapping body
        // center, footer with wide buttons east. The body must be measured at
        // the width the layout actually gives it (the footer's width and BOTH
        // BorderLayout gaps taken), or the text clips.
        JIPipeDesktopCard card = new JIPipeDesktopCard();
        card.setHeader(null, "MCP");
        card.setBodyText("The combined prompt contains both attach transports and the agent picks whichever its client supports, so this description wraps across several lines at narrow row widths.");
        JButton button = new JButton("Copy instructions for agent");
        card.addFooterComponent(button);
        card.setEffectiveMode(JIPipeDesktopCardGrid.Mode.LIST);
        int width = 480;
        card.setSize(width, card.getPreferredHeight(width));
        layoutAll(card); // headless: no peer, so validate() is a no-op
        JTextArea body = findTextArea(card);
        int laidOutWidth = body.getWidth();
        int laidOutHeight = body.getHeight();
        assertTrue(laidOutWidth > 0 && laidOutWidth < width,
                "the body shares the row with header and footer (laid out at " + laidOutWidth + ")");
        // The laid-out body shows its whole text at the width it actually got.
        body.setSize(laidOutWidth, Short.MAX_VALUE);
        int needed = body.getPreferredSize().height;
        assertTrue(needed <= laidOutHeight,
                "no clipped text: needed " + needed + " but the body is " + laidOutHeight + " tall");
    }

    private static JTextArea findTextArea(Container container) {
        for (Component child : container.getComponents()) {
            if (child instanceof JTextArea textArea) {
                return textArea;
            }
            if (child instanceof Container nested) {
                JTextArea found = findTextArea(nested);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    /**
     * Headless layout cascade: a container without a native peer cannot
     * {@code validate()}, so the levels are laid out explicitly, parents
     * before children.
     */
    private static void layoutAll(Container container) {
        container.doLayout();
        for (Component child : container.getComponents()) {
            if (child instanceof Container nested) {
                layoutAll(nested);
            }
        }
    }
}
