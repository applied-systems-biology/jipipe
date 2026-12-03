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

import org.junit.jupiter.api.Test;

import javax.swing.JButton;
import javax.swing.JMenuItem;
import javax.swing.JPopupMenu;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests the reusable zoom control: the status text follows the binding and
 * refreshes when the binding fires its zoom-changed listener, the plus and
 * minus buttons call the binding, and the menu is populated at construction.
 * The child order is part of the contract: index 0 is zoom-out, 1 is the
 * status button, 2 is zoom-in.
 */
class JIPipeDesktopZoomControlUITest {

    @Test
    void statusTextFollowsTheBindingAndRefreshesOnZoomChanged() {
        RecordingBinding binding = new RecordingBinding();   // local class: zoom=0.25, status "25%"
        JIPipeDesktopZoomControlUI control = new JIPipeDesktopZoomControlUI(binding);
        assertEquals("25%", ((JButton) control.getComponents()[1]).getText());
        binding.zoom = 0.5;
        binding.changeListener.run();                        // externally triggered zoom change
        assertEquals("50%", ((JButton) control.getComponents()[1]).getText());
        control.refreshStatus();                             // manual refresh re-reads the binding
        assertEquals("50%", ((JButton) control.getComponents()[1]).getText());
    }

    @Test
    void plusAndMinusCallTheBindingAndMenuIsPopulated() {
        RecordingBinding binding = new RecordingBinding();
        JIPipeDesktopZoomControlUI control = new JIPipeDesktopZoomControlUI(binding);
        ((JButton) control.getComponents()[0]).doClick();
        ((JButton) control.getComponents()[2]).doClick();
        assertTrue(binding.zoomOutCalled);
        assertTrue(binding.zoomInCalled);
        assertTrue(control.getZoomMenu().getComponentCount() >= 3);
    }

    /**
     * Records the binding interactions. The status text is derived from the
     * mutable {@code zoom} field, exactly as the graph editor's zoom panel
     * derives its label from the canvas zoom.
     */
    private static class RecordingBinding implements JIPipeDesktopZoomControlUI.Binding {
        public double zoom = 0.25;
        public boolean zoomInCalled;
        public boolean zoomOutCalled;
        public Runnable changeListener;

        @Override
        public double getZoom() {
            return zoom;
        }

        @Override
        public void setZoom(double zoom) {
            this.zoom = zoom;
            if (changeListener != null) {
                changeListener.run();
            }
        }

        @Override
        public void zoomIn() {
            zoomInCalled = true;
            setZoom(Math.min(3.0, zoom + 0.25));
        }

        @Override
        public void zoomOut() {
            zoomOutCalled = true;
            setZoom(Math.max(0.05, zoom - 0.25));
        }

        @Override
        public String getStatusText() {
            return (int) (zoom * 100) + "%";
        }

        @Override
        public void addZoomChangedListener(Runnable listener) {
            changeListener = listener;
        }

        @Override
        public void populateMenu(JPopupMenu menu) {
            for (double value = 0.1; value <= 3.0; value += 0.25) {
                double finalValue = value;
                JMenuItem item = new JMenuItem((int) (finalValue * 100) + "%");
                item.addActionListener(e -> setZoom(finalValue));
                menu.add(item);
            }
            menu.addSeparator();
            JMenuItem custom = new JMenuItem("Set zoom value ...");
            custom.addActionListener(e -> setZoom(1.0));
            menu.add(custom);
        }
    }
}
