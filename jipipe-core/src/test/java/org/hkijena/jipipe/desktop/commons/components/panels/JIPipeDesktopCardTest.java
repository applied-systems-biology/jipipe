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
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JTextArea;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.Container;
import java.awt.Rectangle;

import static org.junit.jupiter.api.Assertions.assertEquals;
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

    private static JLabel findLabel(Container container, String text) {
        for (Component child : container.getComponents()) {
            if (child instanceof JLabel label && text.equals(label.getText())) {
                return label;
            }
            if (child instanceof Container nested) {
                JLabel found = findLabel(nested, text);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    private static Rectangle boundsIn(JComponent root, JComponent child) {
        return SwingUtilities.convertRectangle(child.getParent(), child.getBounds(), root);
    }

    @Test
    void headerTitleAndSubtitleStartAtTheCardPaddingInset() {
        // The agent row's reported spacing: FlowLayout's leading gap pushed
        // the title right of the card's padding, and the BoxLayout centered
        // the subtitle under the title's midpoint. Both must sit at the
        // content's left edge (the 10 px padding + 1 px border = 11 px).
        JIPipeDesktopCard card = new JIPipeDesktopCard();
        card.setHeader(null, "Debug agent", "built-in");
        card.setEffectiveMode(JIPipeDesktopCardGrid.Mode.LIST);
        int width = 480;
        card.setSize(width, card.getPreferredHeight(width));
        layoutAll(card);
        JLabel title = findLabel(card, "Debug agent");
        JLabel subtitle = findLabel(card, "built-in");
        assertEquals(11, boundsIn(card, title).x, "the title starts at the card's padding inset");
        assertEquals(11, boundsIn(card, subtitle).x,
                "the subtitle is left-aligned under the title, not centered");
    }

    @Test
    void customBodyComponentsSitAtTheLeftEdgeInCardMode() {
        // The statistics value card's reported composition: a short body
        // JLabel was centered horizontally by the content pane's BoxLayout,
        // rendering "CUDA" at the card's middle. Body components must sit at
        // the left edge with the card's padding.
        JIPipeDesktopCard card = new JIPipeDesktopCard();
        card.setHeader(null, "Acceleration");
        JLabel value = new JLabel("CUDA");
        card.setBody(value);
        int width = 560;
        card.setSize(width, card.getPreferredHeight(width));
        layoutAll(card);
        assertEquals(11, boundsIn(card, value).x, "the body value sits at the card's padding inset");
    }

    @Test
    void aWrappingFooterGrowsTheCardInsteadOfClippingItsButtons() {
        // The MCP capability card's reported bug: chip + Configure + "Copy
        // instructions for agent" need more width than a narrow column gives
        // the footer, so FlowLayout wraps the last component onto a second
        // row. The card's height must include that row: measured as a single
        // row, the wrapped button was laid out at y=36 inside a 36px footer
        // and clipped away entirely.
        JIPipeDesktopCard card = new JIPipeDesktopCard();
        card.setHeader(null, "MCP");
        card.setBodyText("MCP service exposing JIPipe operations to agents");
        card.addFooterComponent(new JLabel("Ready"));
        card.addFooterComponent(new JButton("Configure"));
        JButton copy = new JButton("Copy instructions for agent to connect this server");
        card.addFooterComponent(copy);
        int width = 325;
        int height = card.getPreferredHeight(width);
        card.setSize(width, height);
        layoutAll(card);

        assertTrue(copy.getWidth() > 0, "the copy button must be laid out");
        assertEquals(height, card.getPreferredSize().height,
                "the card's preferred size at its laid-out width must equal its measured height");
        // The footer is the copy button's parent (the card content pane hosts
        // the footer block directly)
        Container footer = copy.getParent();
        Rectangle footerInCard = SwingUtilities.convertRectangle(footer.getParent(), footer.getBounds(), card);
        Rectangle buttonInCard = SwingUtilities.convertRectangle(footer, copy.getBounds(), card);
        int bottomInCard = buttonInCard.y + buttonInCard.height;
        assertTrue(bottomInCard <= card.getHeight(),
                "the wrapped footer row must fit inside the card: button " + buttonInCard
                        + " (footer " + footerInCard + ") vs card height " + card.getHeight());
    }

    @Test
    void cardsSurviveTheFirstFormPanelLayoutPassUnclipped() {
        // The statistics page's reported whitespace: the page nests the grid
        // and full-width chart cards in a FormPanel (GridBagLayout, scroll).
        // On the FIRST layout pass after a rebuild the content is momentarily
        // measured taller than the container, GridBagLayout recomputes with
        // the components' MINIMUM sizes and (no row weights) centers the
        // block: the cards collapsed to bare header strips and a large
        // whitespace appeared above them, until a resize forced a second
        // pass. The card's minimum size must equal its preferred size so the
        // minimum-size pass cannot clip it.
        JIPipeDesktopCardGrid grid = new JIPipeDesktopCardGrid();
        grid.setMinCardWidth(260);
        JIPipeDesktopCard value = new JIPipeDesktopCard();
        value.setHeader(null, "Machine ID");
        value.setBody(new JLabel("value"));
        grid.addCard(value);

        JIPipeDesktopFormPanel formPanel = new JIPipeDesktopFormPanel(JIPipeDesktopFormPanel.WITH_SCROLLING);
        formPanel.addWideToForm(grid);
        JIPipeDesktopCard chart = new JIPipeDesktopCard();
        chart.setHeader(null, "History");
        JPanel fakeChart = new JPanel();
        fakeChart.setPreferredSize(new java.awt.Dimension(400, 250));
        JPanel chartBody = new JPanel(new java.awt.BorderLayout());
        chartBody.setOpaque(false);
        chartBody.add(fakeChart, java.awt.BorderLayout.CENTER);
        chart.setBody(chartBody);
        formPanel.addWideToForm(chart);
        formPanel.addVerticalGlue();

        JPanel wrapper = new JPanel(new java.awt.BorderLayout());
        wrapper.add(formPanel, java.awt.BorderLayout.CENTER);
        wrapper.setSize(1600, 900);
        wrapper.doLayout();
        layoutAll(wrapper);

        assertEquals(chart.getPreferredSize().height, chart.getHeight(),
                "the chart card keeps its preferred height on the first pass");
        assertTrue(boundsIn(formPanel, grid).y < 40,
                "the content block is top-aligned, not centered (grid y = " + boundsIn(formPanel, grid).y + ")");
    }
}
