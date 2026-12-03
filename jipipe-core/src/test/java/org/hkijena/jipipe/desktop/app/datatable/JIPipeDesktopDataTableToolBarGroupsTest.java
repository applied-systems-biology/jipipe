package org.hkijena.jipipe.desktop.app.datatable;

import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.desktop.commons.components.project.JIPipeDesktopDataPreviewControlUI;
import org.hkijena.jipipe.desktop.commons.components.toolbar.JIPipeDesktopToolBar;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import javax.swing.AbstractButton;
import javax.swing.Icon;
import javax.swing.ImageIcon;
import javax.swing.JButton;
import javax.swing.JToggleButton;
import java.awt.Component;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import static org.hkijena.jipipe.desktop.commons.components.toolbar.JIPipeDesktopToolBarSolver.Tier;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * Duplicate-icon guard for the shared data table toolbar builder (work item #1400,
 * UX round 7 icon de-duplication sweep): the table row renders icon-only buttons,
 * so two adjacent actions must never share one icon or the pair becomes
 * unreadable. Also covers the result-analysis table group builder (work item #1428):
 * its group id, its exact action set, and its idempotency across a re-call.
 */
class JIPipeDesktopDataTableToolBarGroupsTest {

    @BeforeAll
    static void ensureJIPipe() {
        // The result-analysis builder reads the general data settings and constructs the
        // preview size control, both of which need the JIPipe instance
        JIPipe.ensureInstance();
    }

    @Test
    void tableGroupActionsNeverShareAnAdjacentIcon() {
        JIPipeDesktopToolBar toolBar = new JIPipeDesktopToolBar(JIPipeDesktopToolBar.Mode.INLINE);
        JIPipeDesktopDataTableToolBarGroups.installToolBarGroups(toolBar, () -> {
        }, () -> {
        }, () -> {
        }, () -> {
        });
        JIPipeDesktopToolBar.Group table = toolBar.getGroup("table");
        assertFalse(table.getItems().isEmpty());

        // Each icon is compared by instance (the shared icon cache hands out one
        // instance per icon path) and by its image source (the resolved resource
        // URL), so the pair is caught no matter which of the two holds
        List<Icon> baseIcons = new ArrayList<>();
        for (JIPipeDesktopToolBar.Item item : table.getItems()) {
            Component component = item.getFirstComponent();
            assertInstanceOf(AbstractButton.class, component,
                    "expected a button item: " + component);
            Icon icon = ((AbstractButton) component).getIcon();
            assertNotNull(icon, "table group action without an icon: " + component);
            baseIcons.add(icon);
        }
        for (int i = 1; i < baseIcons.size(); i++) {
            Icon previous = baseIcons.get(i - 1);
            Icon current = baseIcons.get(i);
            assertFalse(previous == current,
                    "adjacent table group actions share the same base icon: " + previous);
            assertFalse(Objects.equals(iconSource(previous), iconSource(current)),
                    "adjacent table group actions resolve to the same icon: " + iconSource(previous));
        }
    }

    @Test
    void resultTableGroupInstallsFourRowActionsAndIsIdempotentAcrossReCall() {
        JIPipeDesktopToolBar toolBar = new JIPipeDesktopToolBar(JIPipeDesktopToolBar.Mode.INLINE);
        JIPipeDesktopDataTableToolBarGroups.installResultTableGroups(toolBar, () -> {
        }, () -> {
        }, () -> {
        });

        // The stable result-analysis table group, on the tertiary tier
        JIPipeDesktopToolBar.Group table = toolBar.getGroup("table");
        assertEquals(Tier.TERTIARY, table.getTier());
        List<Component> components = new ArrayList<>();
        for (JIPipeDesktopToolBar.Item item : table.getItems()) {
            components.add(item.getFirstComponent());
        }
        // Exactly the four row actions, in order: Fit columns and Compact columns as flat
        // buttons, the Enable previews toggle, and the preview size control. The toggle is
        // the only interactive state control and the last item is the shared preview control,
        // not a button
        assertEquals(4, components.size());
        assertInstanceOf(JButton.class, components.get(0));
        assertFalse(components.get(0) instanceof JToggleButton);
        assertInstanceOf(JButton.class, components.get(1));
        assertFalse(components.get(1) instanceof JToggleButton);
        assertInstanceOf(JToggleButton.class, components.get(2));
        assertInstanceOf(JIPipeDesktopDataPreviewControlUI.class, components.get(3));

        // A re-call on the same toolbar (a rebuild that re-runs the caller without clearing
        // it) must not duplicate the actions
        JIPipeDesktopDataTableToolBarGroups.installResultTableGroups(toolBar, () -> {
        }, () -> {
        }, () -> {
        });
        assertEquals(4, table.getItems().size());
    }

    /**
     * @param icon the icon
     * @return the source of the icon's image (the resolved resource URL), or null
     * when the icon is not an image icon
     */
    private static Object iconSource(Icon icon) {
        return icon instanceof ImageIcon imageIcon
                ? imageIcon.getImage().getSource()
                : null;
    }
}
