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

package org.hkijena.jipipe.desktop.commons.components.toolbar;

import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.desktop.commons.components.zoom.JIPipeDesktopZoomControlUI;
import org.junit.jupiter.api.Test;

import javax.swing.AbstractButton;
import javax.swing.Icon;
import javax.swing.ImageIcon;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPopupMenu;
import javax.swing.JToggleButton;
import javax.swing.SwingConstants;
import java.awt.image.BufferedImage;

import static org.hkijena.jipipe.desktop.commons.components.toolbar.JIPipeDesktopToolBarSolver.Tier;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests the peer-free presentation contracts of the managed toolbar actions: every factory
 * product is normalized to the standard control height, icon-only actions carry their label
 * as data on the wrapper, and a null icon falls back to inline text.
 */
class JIPipeDesktopToolBarActionPresentationTest {

    @Test
    void iconButtonsAreFixed25AndTheStandardAccommodatesThem() {
        // Icon-bearing buttons are fixed at the app's 25x25 flat convention; the standard
        // control height (the row height source) must accommodate them, and the natural-width
        // controls (combo) stay within the standard
        JIPipeDesktopToolBarAction button = JIPipeDesktopToolBarAction.button("Export", "Exports", testIcon16(), () -> { });
        JIPipeDesktopToolBarAction combo = JIPipeDesktopToolBarAction.comboBox(new JComboBox<String>());
        int standard = JIPipeDesktopToolBarAction.standardControlHeight();
        assertEquals(25, ((JComponent) button.getFirstComponent()).getPreferredSize().height);
        assertTrue(standard >= 25);
        assertTrue(standard >= ((JComponent) combo.getFirstComponent()).getPreferredSize().height);
    }

    @Test
    void iconOnlyActionsCarryTheLabelAsData() {
        JIPipeDesktopToolBarAction action = JIPipeDesktopToolBarAction.button("Export", "Exports the data", testIcon16(), () -> { });
        AbstractButton button = (AbstractButton) action.getFirstComponent();
        assertTrue(button.getText() == null || button.getText().isEmpty());
        assertEquals("Export", action.getLabel());
    }

    @Test
    void nullIconFallsBackToInlineText() {
        JIPipeDesktopToolBarAction action = JIPipeDesktopToolBarAction.button("Export", "Exports the data", null, () -> { });
        assertEquals("Export", ((AbstractButton) action.getFirstComponent()).getText());
    }

    @Test
    void checkBoxKeepsItsInlineLabel() {
        JIPipeDesktopToolBarAction action = JIPipeDesktopToolBarAction.checkBox("Measure on changes", "Tooltip", true, b -> { });
        assertEquals("Measure on changes", ((AbstractButton) action.getFirstComponent()).getText());
    }

    @Test
    void zoomControlWrapsTheLiveComponentAndTitlesFromTooltip() {
        JIPipeDesktopZoomControlUI control = new JIPipeDesktopZoomControlUI(new FixedBinding());  // status "25%"
        control.setToolTipText("Zoom");
        JIPipeDesktopToolBarAction action = JIPipeDesktopToolBarAction.zoomControl(control);
        assertSame(control, action.getFirstComponent());
        assertEquals("Zoom", action.getLabel());  // blank text and accessible name, tooltip wins
    }

    @Test
    void iconButtonsAreFixed25x25() {
        JButton b = (JButton) JIPipeDesktopToolBarAction.button("Export",
                "Exports the data", JIPipe.RESOURCES.getIcon16("actions/document-export.png"), () -> { })
                .getFirstComponent();
        assertEquals(25, b.getPreferredSize().width);
        assertEquals(25, b.getPreferredSize().height);
        assertEquals(25, b.getMaximumSize().height);
    }

    @Test
    void factoryIconButtonsCenterTheirContent() {
        Icon icon = JIPipe.RESOURCES.getIcon16("actions/zoom.png");
        JToggleButton toggle = (JToggleButton) JIPipeDesktopToolBarAction.toggle("Display ROI", "tooltip", icon, false, b -> {}).getFirstComponent();
        assertEquals(SwingConstants.CENTER, toggle.getHorizontalAlignment());
        JButton button = (JButton) JIPipeDesktopToolBarAction.button("Export", "tooltip", icon, () -> {}).getFirstComponent();
        assertEquals(SwingConstants.CENTER, button.getHorizontalAlignment());
    }

    @Test
    void menuButtonKeepsNaturalWidthAt25Height() {
        JButton b = (JButton) JIPipeDesktopToolBarAction.menuButton("Export",
                "Exports the data", JIPipe.RESOURCES.getIcon16("actions/document-export.png"))
                .getFirstComponent();
        assertEquals(25, b.getPreferredSize().height);
        assertTrue(b.getPreferredSize().width > 25);
    }

    @Test
    void wrappedIconOnlyControlsJoinThe25x25Convention() {
        JToggleButton toggle = new JToggleButton(JIPipe.RESOURCES.getIcon16("data-types/roi.png"));
        JIPipeDesktopToolBarAction.toggle(toggle);
        assertEquals(25, toggle.getPreferredSize().width);
        assertEquals(25, toggle.getPreferredSize().height);
        assertEquals(25, toggle.getMaximumSize().width);
        assertEquals(25, toggle.getMaximumSize().height);
    }

    @Test
    void wrappedTextBearingControlsKeepTheirNaturalWidth() {
        JCheckBox check = new JCheckBox("Show guide lines", true);
        JIPipeDesktopToolBarAction.checkBox(check);
        assertTrue(check.getPreferredSize().width > 25);
        JButton status = new JButton("25%");                       // the zoom status shape: text, no icon
        JIPipeDesktopToolBarAction.indicator(status);
        assertTrue(status.getMaximumSize().width > 25);            // not pinned to the 25x25 box
    }

    @Test
    void groupSeparatorWidthMatchesTheSolverBudgetConstant() {
        JComponent separator = JIPipeDesktopToolBar.createGroupSeparator();
        assertEquals(JIPipeDesktopToolBar.GROUP_SEPARATOR_WIDTH, separator.getPreferredSize().width);
        assertEquals(11, JIPipeDesktopToolBar.GROUP_SEPARATOR_WIDTH);
    }

    @Test
    void collapsedGroupButtonPrefersFirstActionIcon() {
        JIPipeDesktopToolBar toolBar = new JIPipeDesktopToolBar(JIPipeDesktopToolBar.Mode.INLINE);
        JIPipeDesktopToolBar.Group group = toolBar.getOrCreateGroup("export", "Export", Tier.SECONDARY, 2);
        group.setMenuOnly(true);
        group.addAction(JIPipeDesktopToolBarAction.menuButton("Export",
                "Exports the data", JIPipe.RESOURCES.getIcon16("actions/document-export.png")));
        JButton b = group.getCollapsedMenuButton();
        assertNull(b.getText());
        assertEquals("Export", b.getToolTipText());
        assertNotNull(b.getIcon());
    }

    /**
     * A fixed binding for the wrap-path test: the zoom stays at 25 percent and the status
     * text is derived from it. The zoom menu stays empty (the presentation contracts do not
     * read it).
     */
    private static class FixedBinding implements JIPipeDesktopZoomControlUI.Binding {

        @Override
        public double getZoom() {
            return 0.25;
        }

        @Override
        public void setZoom(double zoom) {
        }

        @Override
        public void zoomIn() {
        }

        @Override
        public void zoomOut() {
        }

        @Override
        public String getStatusText() {
            return "25%";
        }

        @Override
        public void populateMenu(JPopupMenu menu) {
        }
    }

    private static Icon testIcon16() {
        return new ImageIcon(new BufferedImage(16, 16, BufferedImage.TYPE_INT_ARGB));
    }

    @Test
    void normalizeHeightRaisesHeightAndKeepsThePreferredWidthLive() {
        // The height normalization must not pin a preferred size: a frozen width would clip a
        // label that grows after the normalization (the level toggles' record counts rendered
        // "warni...", owner report 2026-12-03). The width must follow the text on every
        // preferred-size read. A label stands in for the wrapped control: it is shorter than
        // the standard on every look and feel, so the normalization applies.
        JLabel label = new JLabel("warning");
        JIPipeDesktopToolBarAction.normalizeHeight(label);
        assertEquals(JIPipeDesktopToolBarAction.standardControlHeight(), label.getPreferredSize().height);
        int widthBefore = label.getPreferredSize().width;
        label.setText("warning (1234)");
        assertTrue(label.getPreferredSize().width > widthBefore);
        assertEquals(JIPipeDesktopToolBarAction.standardControlHeight(), label.getPreferredSize().height);
    }
}
