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

package org.hkijena.jipipe.plugins.imageviewer.legacy.plugins2d.maskdrawer;

import ij.IJ;
import ij.ImagePlus;
import ij.gui.Roi;
import ij.plugin.filter.ThresholdToSelection;
import ij.process.ImageProcessor;
import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.api.SetJIPipeDocumentation;
import org.hkijena.jipipe.api.parameters.AbstractJIPipeParameterCollection;
import org.hkijena.jipipe.api.parameters.JIPipeParameter;
import org.hkijena.jipipe.desktop.JIPipeDesktop;
import org.hkijena.jipipe.desktop.app.JIPipeDesktopDummyWorkbench;
import org.hkijena.jipipe.desktop.app.tableeditor.JIPipeDesktopTableEditor;
import org.hkijena.jipipe.desktop.commons.components.panels.JIPipeDesktopFormPanel;
import org.hkijena.jipipe.desktop.commons.components.parameters.JIPipeDesktopParameterFormPanel;
import org.hkijena.jipipe.desktop.commons.components.toolbar.JIPipeDesktopToolBar;
import org.hkijena.jipipe.desktop.commons.components.toolbar.JIPipeDesktopToolBarAction;
import org.hkijena.jipipe.plugins.imagejdatatypes.datatypes.Roi2dListData;
import org.hkijena.jipipe.plugins.imagejdatatypes.util.measure.ImageJMeasurementsSetParameter;
import org.hkijena.jipipe.plugins.imageviewer.legacy.JIPipeDesktopLegacyImageViewer;
import org.hkijena.jipipe.plugins.parameters.library.markup.HTMLText;
import org.hkijena.jipipe.plugins.settings.application.JIPipeFileChooserApplicationSettings;
import org.hkijena.jipipe.plugins.tables.datatypes.ResultsTableData;
import org.hkijena.jipipe.utils.PathUtils;
import org.hkijena.jipipe.utils.UIUtils;
import org.jdesktop.swingx.JXTable;

import javax.swing.*;
import javax.swing.table.DefaultTableModel;
import java.awt.*;
import java.nio.file.Path;

import static org.hkijena.jipipe.desktop.commons.components.toolbar.JIPipeDesktopToolBarSolver.Tier;

/**
 * Mask drawer focuses on measurements (different category and icon)
 */
public class MeasurementDrawerPlugin2D extends MaskDrawerPlugin2D implements MaskDrawerPlugin2D.MaskChangedEventListener {

    public static final Settings SETTINGS = new Settings();
    private final JCheckBox autoMeasureToggle = new JCheckBox("Measure on changes");
    private final JXTable table = new JXTable();
    private ResultsTableData lastMeasurements;

    public MeasurementDrawerPlugin2D(JIPipeDesktopLegacyImageViewer viewerPanel) {
        super(viewerPanel);
        initialize();
        getMaskChangedEventEmitter().subscribe(this);
        setMaskGenerator(this::generateMask);
    }

    private ImagePlus generateMask(ImagePlus imagePlus) {
        return IJ.createHyperStack("Mask",
                getCurrentImagePlus().getWidth(),
                getCurrentImagePlus().getHeight(),
                1,
                1,
                1,
                8);
    }

    @Override
    public void buildPanel(JIPipeDesktopFormPanel formPanel) {
        super.buildPanel(formPanel);

        // Add the measurement table
        formPanel.addWideToForm(table);
    }

    private void showSettings() {
        JDialog dialog = new JDialog(SwingUtilities.getWindowAncestor(getViewerPanel()));
        dialog.setTitle("Measurement settings");
        dialog.setContentPane(new JIPipeDesktopParameterFormPanel(new JIPipeDesktopDummyWorkbench(), SETTINGS, null, JIPipeDesktopFormPanel.WITH_SCROLLING));
        UIUtils.addEscapeListener(dialog);
        dialog.setSize(640, 480);
        dialog.setLocationRelativeTo(getViewerPanel());
        dialog.revalidate();
        dialog.repaint();
        dialog.setVisible(true);
        if (autoMeasureToggle.isSelected()) {
            measureCurrentMask();
        }
    }

    private void initialize() {
        autoMeasureToggle.setSelected(true);
        autoMeasureToggle.setToolTipText("Determines whether the mask is measured on every change");
    }

    @Override
    public void buildPanelToolBar(JIPipeDesktopToolBar toolBar) {
        super.buildPanelToolBar(toolBar);

        JIPipeDesktopToolBar.Group measureGroup = toolBar.getOrCreateGroup("mask.measure", "Measure", Tier.PRIMARY, 20);
        measureGroup.addAction(JIPipeDesktopToolBarAction.button("Measure", "Measures the image/mask now", JIPipe.RESOURCES.getIcon16("actions/statistics.png"), this::measureCurrentMask));
        measureGroup.addAction(JIPipeDesktopToolBarAction.button("Settings ...", "Opens the settings for the measurement tool", JIPipe.RESOURCES.getIcon16("actions/configure.png"), this::showSettings));
        measureGroup.addAction(JIPipeDesktopToolBarAction.checkBox(autoMeasureToggle));

        measureGroup.addAction(JIPipeDesktopToolBarAction.button("Export to file", "Exports the measurements to *.csv/*.xlsx", JIPipe.RESOURCES.getIcon16("actions/document-export.png"), this::exportMeasurementsToFile));
        measureGroup.addAction(JIPipeDesktopToolBarAction.button("Open in editor", "Opens the measurements in a table editor", JIPipe.RESOURCES.getIcon16("actions/open-in-new-window.png"), this::exportMeasurementsToEditor));

    }

    private void exportMeasurementsToEditor() {
        if (lastMeasurements == null) {
            return;
        }
        JIPipeDesktopTableEditor.openWindow(getDesktopWorkbench(), new ResultsTableData(lastMeasurements), "Measurements");
    }

    private void exportMeasurementsToFile() {
        if (lastMeasurements == null) {
            return;
        }
        Path selectedPath = JIPipeDesktop.saveFile(getViewerPanel(), getWorkbench(), JIPipeFileChooserApplicationSettings.LastDirectoryKey.Projects, "Export table", HTMLText.EMPTY, PathUtils.EXTENSION_FILTER_CSV, PathUtils.EXTENSION_FILTER_XLSX);
        if (selectedPath != null) {
            if (PathUtils.EXTENSION_FILTER_XLSX.accept(selectedPath.toFile())) {
                lastMeasurements.saveAsXLSX(selectedPath);
            } else {
                lastMeasurements.saveAsCSV(selectedPath);
            }
        }
    }

    private void showNoMeasurements() {
        table.setModel(new DefaultTableModel());
    }

    public void measureCurrentMask() {
        if (getCurrentImagePlus() == null) {
            showNoMeasurements();
            return;
        }
        if (getViewerPanel2D().getCurrentSlice() == null) {
            showNoMeasurements();
            return;
        }
        ImageProcessor ip = getCurrentMaskSlice();
        if (ip == null) {
            showNoMeasurements();
            return;
        }
        int threshold = ip.isInvertedLut() ? 255 : 0;
        threshold = (threshold == 255) ? 0 : 255;
        ip.setThreshold(threshold, threshold, ImageProcessor.NO_LUT_UPDATE);
        Roi roi = ThresholdToSelection.run(new ImagePlus("slice", ip));
        if (roi == null) {
            roi = new Roi(0, 0, getCurrentImagePlus().getWidth(), getCurrentImagePlus().getHeight());
        }
        Roi2dListData data = new Roi2dListData();
        data.add(roi);
        ImagePlus dummy = new ImagePlus("Reference", getViewerPanel2D().getCurrentSlice().duplicate());
        dummy.setCalibration(getCurrentImagePlus().getCalibration());
        ResultsTableData measurements = data.measure(dummy,
                SETTINGS.statistics, false, SETTINGS.measureInPhysicalUnits);
        lastMeasurements = measurements;
        if (measurements.getRowCount() != 1) {
            showNoMeasurements();
            return;
        }
        ResultsTableData transposed = new ResultsTableData();
        transposed.addStringColumn("Measurement");
        transposed.addNumericColumn("Value");
        for (int col = 0; col < measurements.getColumnCount(); col++) {
            transposed.addRow();
            transposed.setValueAt(measurements.getColumnName(col), transposed.getRowCount() - 1, 0);
            transposed.setValueAt(measurements.getValueAt(0, col), transposed.getRowCount() - 1, 1);
        }
        table.setModel(transposed);
    }

    @Override
    public String getPanelName() {
        return "Measure";
    }

    @Override
    public Icon getPanelIcon() {
        return JIPipe.RESOURCES.getIcon24("actions/measure.png");
    }

    @Override
    public void onMaskDrawerPluginMaskChanged(MaskChangedEvent event) {
        if (autoMeasureToggle.isSelected()) {
            measureCurrentMask();
        }
    }

    public static class Settings extends AbstractJIPipeParameterCollection {

        private ImageJMeasurementsSetParameter statistics = new ImageJMeasurementsSetParameter();
        private boolean measureInPhysicalUnits = true;

        @SetJIPipeDocumentation(name = "Statistics", description = "The statistics to measure " + "<br/><br/>" + ImageJMeasurementsSetParameter.ALL_DESCRIPTIONS)
        @JIPipeParameter("statistics")
        public ImageJMeasurementsSetParameter getStatistics() {
            return statistics;
        }

        @JIPipeParameter("statistics")
        public void setStatistics(ImageJMeasurementsSetParameter statistics) {
            this.statistics = statistics;
        }

        @SetJIPipeDocumentation(name = "Measure in physical units", description = "If true, measurements will be generated in physical units if available")
        @JIPipeParameter("measure-in-physical-units")
        public boolean isMeasureInPhysicalUnits() {
            return measureInPhysicalUnits;
        }

        @JIPipeParameter("measure-in-physical-units")
        public void setMeasureInPhysicalUnits(boolean measureInPhysicalUnits) {
            this.measureInPhysicalUnits = measureInPhysicalUnits;
        }
    }
}
