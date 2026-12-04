package org.hkijena.jipipe.desktop.commons.components.toolbar;

import org.junit.jupiter.api.Test;

import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JPanel;
import java.awt.Dimension;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests the layout contract of the toolbar's row and expanded-wrapper layout: children are
 * laid out left-packed at their preferred sizes (a stretchable control never absorbs the
 * leftover width), a content-driven preferred-width change applies on the next pass, and the
 * vertical behavior mirrors the BoxLayout behavior the layout replaced (stretchable children
 * fill the row height, rigid children center).
 */
class JIPipeDesktopToolBarPreferredSizeLayoutTest {

    @Test
    void stretchableControlDoesNotExceedItsPreferredWidth() {
        JPanel row = new JPanel(new JIPipeDesktopToolBar.PreferredSizeLayout());
        JComboBox<String> combo = new JComboBox<>(new String[]{"Only pinned progress during the run"});
        row.add(combo);
        row.setSize(600, 30);
        row.doLayout();
        assertEquals(combo.getPreferredSize().width, combo.getWidth());
    }

    @Test
    void childrenAreLeftPackedAndLeftoverWidthStaysTrailing() {
        JPanel row = new JPanel(new JIPipeDesktopToolBar.PreferredSizeLayout());
        JComboBox<String> combo = new JComboBox<>(new String[]{"Combined"});
        JButton button = new JButton("info");
        button.setMaximumSize(button.getPreferredSize());
        row.add(combo);
        row.add(button);
        row.setSize(600, 30);
        row.doLayout();
        assertEquals(0, combo.getX());
        assertEquals(combo.getPreferredSize().width, button.getX());
        assertTrue(button.getX() + button.getWidth() < 600);
    }

    @Test
    void preferredWidthGrowthAppliesOnTheNextPass() {
        JPanel row = new JPanel(new JIPipeDesktopToolBar.PreferredSizeLayout());
        JButton button = new JButton("info");
        button.setMaximumSize(button.getPreferredSize());
        row.add(button);
        row.setSize(600, 30);
        row.doLayout();
        int before = button.getWidth();
        button.setText("warning (1234)");
        row.doLayout();
        assertEquals(button.getPreferredSize().width, button.getWidth());
        assertTrue(button.getWidth() > before);
    }

    @Test
    void rigidHeightChildCentersAndStretchableChildFills() {
        JPanel row = new JPanel(new JIPipeDesktopToolBar.PreferredSizeLayout());
        JButton rigid = new JButton("x");
        rigid.setMaximumSize(new Dimension(rigid.getMaximumSize().width, rigid.getPreferredSize().height));
        JPanel stretchable = new JPanel();
        row.add(rigid);
        row.add(stretchable);
        row.setSize(300, 40);
        row.doLayout();
        assertEquals(40, stretchable.getHeight());
        assertEquals(0, rigid.getX());
        assertEquals(rigid.getPreferredSize().width, stretchable.getX());
        assertEquals((40 - rigid.getPreferredSize().height) / 2, rigid.getY());
    }
}
