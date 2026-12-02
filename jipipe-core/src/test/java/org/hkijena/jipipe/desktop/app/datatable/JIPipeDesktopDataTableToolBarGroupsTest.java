package org.hkijena.jipipe.desktop.app.datatable;

import org.hkijena.jipipe.desktop.commons.components.toolbar.JIPipeDesktopToolBar;
import org.junit.jupiter.api.Test;

import javax.swing.AbstractButton;
import javax.swing.Icon;
import javax.swing.ImageIcon;
import java.awt.Component;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * Duplicate-icon guard for the shared data table toolbar builder (work item #1400,
 * UX round 7 icon de-duplication sweep): the table row renders icon-only buttons,
 * so two adjacent actions must never share one icon or the pair becomes
 * unreadable.
 */
class JIPipeDesktopDataTableToolBarGroupsTest {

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
