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

import javax.swing.JLabel;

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
}
