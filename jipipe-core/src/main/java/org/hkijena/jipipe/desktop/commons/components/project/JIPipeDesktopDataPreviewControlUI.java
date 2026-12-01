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

package org.hkijena.jipipe.desktop.commons.components.project;

import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.api.parameters.JIPipeParameterCollection;
import org.hkijena.jipipe.desktop.commons.components.zoom.JIPipeDesktopZoomControlUI;
import org.hkijena.jipipe.desktop.commons.dialogs.JIPipeDesktopDialogs;
import org.hkijena.jipipe.plugins.settings.application.JIPipeGeneralDataApplicationSettings;
import org.hkijena.jipipe.utils.ParameterUtils;

import javax.swing.*;
import java.awt.*;
import java.util.Optional;

/**
 * The preview size control in the shape of the shared zoom control: a zoom-out button, a
 * status button with the size menu, and a zoom-in button, backed by the {@code preview-size}
 * parameter of the general data settings.
 */
public class JIPipeDesktopDataPreviewControlUI extends JIPipeDesktopZoomControlUI {

    public JIPipeDesktopDataPreviewControlUI() {
        super(new PreviewSizeBinding());
        setToolTipText("Preview size");
    }

    /**
     * The binding that carries the preview size behavior: reading and writing the
     * {@code preview-size} parameter of the general data settings, stepping it by 10 (clamped
     * to a minimum of 40), the size menu rows, and the weak subscription to the settings'
     * parameter-changed events. The control holds the binding strongly, so the weak
     * subscription stays alive as long as the control does (the same semantics as the
     * control subscribing to the settings itself).
     */
    private static class PreviewSizeBinding implements Binding, JIPipeParameterCollection.ParameterChangedEventListener {

        private final JIPipeGeneralDataApplicationSettings dataSettings = JIPipeGeneralDataApplicationSettings.getInstance();
        private Runnable zoomChangedListener;

        @Override
        public double getZoom() {
            return dataSettings.getPreviewSize();
        }

        @Override
        public void setZoom(double zoom) {
            ParameterUtils.setParameter(dataSettings, "preview-size", (int) zoom);
        }

        @Override
        public void zoomIn() {
            int current = dataSettings.getPreviewSize();
            int newSize = current + 10;
            if (newSize != current) {
                ParameterUtils.setParameter(dataSettings, "preview-size", newSize);
            }
        }

        @Override
        public void zoomOut() {
            int current = dataSettings.getPreviewSize();
            int newSize = Math.max(40, current - 10);
            if (newSize != current) {
                ParameterUtils.setParameter(dataSettings, "preview-size", newSize);
            }
        }

        @Override
        public String getStatusText() {
            return dataSettings.getPreviewSize() + "px";
        }

        @Override
        public void populateMenu(JPopupMenu menu) {
            addZoomOption(menu, 32);
            addZoomOption(menu, 48);
            addZoomOption(menu, 64);
            addZoomOption(menu, 120);
            addZoomOption(menu, 180);
            addZoomOption(menu, 240);
            addZoomOption(menu, 350);
            menu.addSeparator();
            JMenuItem menuItem = new JMenuItem("Custom preview size ...");
            menuItem.addActionListener(e -> setSizeManually(menu));
            menu.add(menuItem);
        }

        private void addZoomOption(JPopupMenu menu, int size) {
            JMenuItem menuItem = new JMenuItem(size + " px");
            menuItem.setIcon(JIPipe.RESOURCES.getIcon16("actions/zoom.png"));
            menuItem.addActionListener(e -> {
                ParameterUtils.setParameter(dataSettings, "preview-size", size);
            });
            menu.add(menuItem);
        }

        private void setSizeManually(JPopupMenu menu) {
            int current = dataSettings.getPreviewSize();
            // The binding is a static nested class, so it resolves the dialog's owner from
            // the control's status button (the menu's invoker) at dialog time.
            Component invoker = menu.getInvoker();
            Component parent = invoker != null ? SwingUtilities.getWindowAncestor(invoker) : null;
            Optional<Integer> selected = JIPipeDesktopDialogs.inputInteger(parent, "Set preview size", "Set the preview size in pixels:", current, 40, Integer.MAX_VALUE);
            if (selected.isPresent()) {
                int newSize = selected.get();
                if (newSize != current) {
                    ParameterUtils.setParameter(dataSettings, "preview-size", newSize);
                }
            }
        }

        @Override
        public void addZoomChangedListener(Runnable listener) {
            this.zoomChangedListener = listener;
            dataSettings.getParameterChangedEventEmitter().subscribeWeak(this);
        }

        @Override
        public void onParameterChanged(JIPipeParameterCollection.ParameterChangedEvent event) {
            if ("preview-size".equals(event.getKey()) && zoomChangedListener != null) {
                zoomChangedListener.run();
            }
        }
    }
}
