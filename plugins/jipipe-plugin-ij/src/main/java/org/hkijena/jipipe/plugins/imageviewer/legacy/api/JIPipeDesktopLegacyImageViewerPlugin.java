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

package org.hkijena.jipipe.plugins.imageviewer.legacy.api;

import ij.ImagePlus;
import org.hkijena.jipipe.api.JIPipeWorkbench;
import org.hkijena.jipipe.api.data.JIPipeDataSource;
import org.hkijena.jipipe.desktop.app.JIPipeDesktopWorkbench;
import org.hkijena.jipipe.desktop.app.JIPipeDesktopWorkbenchAccess;
import org.hkijena.jipipe.desktop.commons.components.panels.JIPipeDesktopFormPanel;
import org.hkijena.jipipe.desktop.commons.components.toolbar.JIPipeDesktopToolBar;
import org.hkijena.jipipe.plugins.imagejdatatypes.datatypes.ImagePlusData;
import org.hkijena.jipipe.plugins.imageviewer.legacy.JIPipeDesktopLegacyImageViewer;
import org.hkijena.jipipe.utils.ui.JIPipeDesktopDockPanel;
import org.scijava.Disposable;

import javax.swing.*;

public abstract class JIPipeDesktopLegacyImageViewerPlugin implements JIPipeDesktopWorkbenchAccess, Disposable {
    private final JIPipeDesktopLegacyImageViewer viewerPanel;
    private JIPipeDesktopToolBar panelToolBar;

    public JIPipeDesktopLegacyImageViewerPlugin(JIPipeDesktopLegacyImageViewer viewerPanel) {
        this.viewerPanel = viewerPanel;
    }

    public JIPipeDesktopLegacyImageViewer getViewerPanel() {
        return viewerPanel;
    }

    public ImagePlus getCurrentImagePlus() {
        return viewerPanel.getImagePlus();
    }

    public ImagePlusData getCurrentImage() {
        return viewerPanel.getImage();
    }

    public JIPipeDesktopWorkbench getDesktopWorkbench() {
        return getViewerPanel().getDesktopWorkbench();
    }

    @Override
    public JIPipeWorkbench getWorkbench() {
        return getViewerPanel().getWorkbench();
    }

    /**
     * Gets the current data source if any is set
     *
     * @return the data source or null
     */
    public JIPipeDataSource getDataSource() {
        return getViewerPanel().getDataSource();
    }

    /**
     * Called when the current image is changed
     */
    public void onImageChanged() {
    }

    /**
     * The tool panel category where this tool is shown
     *
     * @return the category
     */
    public abstract String getPanelName();

    public abstract JIPipeDesktopDockPanel.PanelLocation getPanelLocation();

    /**
     * The icon for the category if a new one must be created
     *
     * @return the icon
     */
    public abstract Icon getPanelIcon();

    /**
     * Called if an overlay was added
     *
     * @param overlay the overlay
     */
    public void onOverlayAdded(Object overlay) {

    }

    /**
     * Called if an overlay was removed
     *
     * @param overlay the overlay
     */
    public void onOverlayRemoved(Object overlay) {

    }

    /**
     * Called if the overlays were cleared
     */
    public void onOverlaysCleared() {

    }

    /**
     * Adds the groups of this plugin to the main toolbar of the image viewer. Plugins no longer
     * contribute operation groups to the main row (work item #1400): their operation sets live in
     * the panel toolbar of their dock panel ({@link #buildPanelToolBar(JIPipeDesktopToolBar)}).
     *
     * @param toolBar the toolbar
     */
    public void buildToolBar(JIPipeDesktopToolBar toolBar) {

    }

    public abstract void buildDock(JIPipeDesktopDockPanel dockPanel);

    public abstract void buildStatusBar(JToolBar statusBar);

    public void buildPanel(JIPipeDesktopFormPanel formPanel) {

    }

    public boolean isActive() {
        return true;
    }

    public JComponent buildCustomPanel() {
        return null;
    }

    public boolean isBuildingCustomPanel() {
        return false;
    }

    /**
     * Adds the groups of this plugin to its panel toolbar (work item #1400): an INLINE-mode
     * toolbar that the dock renders directly above the plugin's dock panel, in one row. When the
     * panel is too narrow, the toolbar solver degrades the groups by tier (round-5 ruling 2:
     * expanded, collapsed menu, drawer), so the groups that must stay visible are anchored
     * (Tier.ANCHOR) and the rest collapse. Called once when the toolbar is first requested, so the
     * implementation must not rely on being repeated. Groups follow the former ribbon bands
     * (labels keep the band names).
     *
     * @param toolBar the panel toolbar
     */
    public void buildPanelToolBar(JIPipeDesktopToolBar toolBar) {

    }

    /**
     * Returns the panel toolbar of this plugin, building it once via
     * {@link #buildPanelToolBar(JIPipeDesktopToolBar)}. The toolbar is created in INLINE mode:
     * one row, collapsing by tier when the dock panel is too narrow (round-5 ruling 2). The dock
     * picks the toolbar up when the plugin's panel is registered (via the dock panel's
     * setPanelToolBar) and renders it above the panel component; the toolbar itself is stable, so
     * toggle states and the registrations of canvas tools survive panel re-registrations.
     *
     * @return the panel toolbar
     */
    public JIPipeDesktopToolBar getPanelToolBar() {
        if (panelToolBar == null) {
            panelToolBar = new JIPipeDesktopToolBar(JIPipeDesktopToolBar.Mode.INLINE);
            buildPanelToolBar(panelToolBar);
            panelToolBar.rebuild();
        }
        return panelToolBar;
    }
}
