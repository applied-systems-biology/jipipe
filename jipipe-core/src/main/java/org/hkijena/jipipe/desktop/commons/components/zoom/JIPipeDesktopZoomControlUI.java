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

package org.hkijena.jipipe.desktop.commons.components.zoom;

import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.utils.UIUtils;

import javax.swing.*;

/**
 * A reusable zoom control in the shape of the graph editor's zoom panel:
 * a zoom-out button, a borderless status button with a popup menu, and a
 * zoom-in button, laid out left to right in that order.
 * <p>
 * All zoom behavior is delegated to a {@link Binding}: reading and writing
 * the zoom level, zooming in and out, providing the status label text,
 * populating the menu, and, optionally, notifying the control about
 * externally triggered zoom changes so the status text stays in sync.
 */
public class JIPipeDesktopZoomControlUI extends JPanel {

    /**
     * The binding that a zoom control delegates its zoom behavior to.
     */
    public interface Binding {
        /**
         * @return the current zoom level
         */
        double getZoom();

        /**
         * Sets the zoom level. Implementations that change the zoom outside the control
         * (shortcuts, wheel) must invoke the listener registered via
         * {@link #addZoomChangedListener} so the status text refreshes.
         *
         * @param zoom the new zoom level
         */
        void setZoom(double zoom);

        /**
         * Zooms in one step.
         */
        void zoomIn();

        /**
         * Zooms out one step.
         */
        void zoomOut();

        /**
         * @return the text to show in the status button, for example "25%" or "240 px"
         */
        String getStatusText();

        /**
         * Fills the status button's popup menu with zoom options.
         * Called once when the control is constructed.
         *
         * @param menu the popup menu to fill
         */
        void populateMenu(JPopupMenu menu);

        /**
         * @return the tooltip for the zoom-in button
         */
        default String getZoomInTooltip() {
            return "Increases the zoom";
        }

        /**
         * @return the tooltip for the zoom-out button
         */
        default String getZoomOutTooltip() {
            return "Decreases the zoom";
        }

        /**
         * @return the tooltip of the status button; null for none
         */
        default String getStatusTooltip() {
            return null;
        }

        /**
         * Registers a listener that is called whenever the zoom changes,
         * including changes triggered outside of this control. The control
         * uses it to re-read {@link #getStatusText()}. The listener is
         * invoked on the EDT.
         *
         * @param listener the listener
         */
        default void addZoomChangedListener(Runnable listener) {
        }
    }

    private final JButton zoomOutButton = new JButton(JIPipe.RESOURCES.getIcon16("actions/square-minus.png"));
    private final JButton zoomStatusButton = new JButton();
    private final JButton zoomInButton = new JButton(JIPipe.RESOURCES.getIcon16("actions/square-plus.png"));
    private final JPopupMenu zoomMenu = UIUtils.addPopupMenuToButton(zoomStatusButton);
    private final Binding binding;

    public JIPipeDesktopZoomControlUI(Binding binding) {
        this.binding = binding;
        initialize();
        binding.populateMenu(zoomMenu);
        binding.addZoomChangedListener(this::refreshStatus);
        refreshStatus();
    }

    /**
     * @return the popup menu attached to the status button.
     * Use it to mirror the menu content elsewhere, for example in a collapsed toolbar popup.
     */
    public JPopupMenu getZoomMenu() {
        return zoomMenu;
    }

    /**
     * Re-reads {@link Binding#getStatusText()} and updates the status button's label.
     */
    public void refreshStatus() {
        zoomStatusButton.setText(binding.getStatusText());
    }

    private void initialize() {
        // Regains the old canvas zoom panel's grouped look: the control border plus a small padding
        setBorder(BorderFactory.createCompoundBorder(UIUtils.createControlBorder(), BorderFactory.createEmptyBorder(2, 3, 2, 3)));
        setLayout(new BoxLayout(this, BoxLayout.X_AXIS));

        UIUtils.makeButtonFlat25x25(zoomOutButton);
        zoomOutButton.setToolTipText(binding.getZoomOutTooltip());
        zoomOutButton.addActionListener(e -> binding.zoomOut());
        add(zoomOutButton);

        UIUtils.makeButtonBorderlessWithoutMargin(zoomStatusButton);
        zoomStatusButton.setToolTipText(binding.getStatusTooltip());
        add(zoomStatusButton);

        UIUtils.makeButtonFlat25x25(zoomInButton);
        zoomInButton.setToolTipText(binding.getZoomInTooltip());
        zoomInButton.addActionListener(e -> binding.zoomIn());
        add(zoomInButton);
    }
}
