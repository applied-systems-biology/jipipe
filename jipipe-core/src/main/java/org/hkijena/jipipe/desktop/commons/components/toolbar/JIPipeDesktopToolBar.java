package org.hkijena.jipipe.desktop.commons.components.toolbar;

import javax.swing.*;
import java.awt.*;
import java.util.ArrayList;
import java.util.List;

/**
 * The adaptive toolbar (work item #1400).
 * <p>
 * Task 2 only introduces the nested {@link Item} base, the {@link Mode} enum, and the
 * constructors so that {@link JIPipeDesktopToolBarAction} can compile. Group management,
 * the row layout, the collapse rendering, and the drawer are filled in by the following task.
 */
public class JIPipeDesktopToolBar extends JPanel {

    public enum Mode {
        INLINE, PANEL
    }

    private final Mode mode;

    public JIPipeDesktopToolBar(Mode mode) {
        this.mode = mode;
    }

    public JIPipeDesktopToolBar() {
        this(Mode.INLINE);
    }

    /**
     * A single entry of the toolbar: one or more components plus an optional popup menu.
     * The components are instances owned by the consumer and are re-added on rebuild, never cloned.
     */
    public static class Item {
        private final List<Component> components;
        private JPopupMenu popupMenu;

        public Item(Component component) {
            this.components = new ArrayList<>(List.of(component));
        }

        public Item(List<Component> components) {
            this.components = new ArrayList<>(components);
        }

        public List<Component> getComponents() {
            return components;
        }

        public Component getFirstComponent() {
            return components.get(0);
        }

        public JPopupMenu getPopupMenu() {
            return popupMenu;
        }

        public void setPopupMenu(JPopupMenu popupMenu) {
            this.popupMenu = popupMenu;
        }
    }
}
