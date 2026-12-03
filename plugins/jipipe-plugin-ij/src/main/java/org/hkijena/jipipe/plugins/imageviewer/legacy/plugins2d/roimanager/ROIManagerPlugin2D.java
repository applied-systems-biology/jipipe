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

package org.hkijena.jipipe.plugins.imageviewer.legacy.plugins2d.roimanager;

import com.google.common.primitives.Ints;
import gnu.trove.list.TIntList;
import gnu.trove.list.array.TIntArrayList;
import ij.gui.ImageCanvas;
import ij.gui.Roi;
import ij.plugin.frame.RoiManager;
import ij.process.ColorProcessor;
import ij.process.ImageProcessor;
import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.desktop.JIPipeDesktop;
import org.hkijena.jipipe.desktop.app.JIPipeDesktopDummyWorkbench;
import org.hkijena.jipipe.desktop.app.tableeditor.JIPipeDesktopTableEditor;
import org.hkijena.jipipe.desktop.commons.components.icons.SolidColorIcon;
import org.hkijena.jipipe.desktop.commons.components.panels.JIPipeDesktopFormPanel;
import org.hkijena.jipipe.desktop.commons.components.parameters.JIPipeDesktopParameterFormPanel;
import org.hkijena.jipipe.desktop.commons.components.toolbar.JIPipeDesktopToolBar;
import org.hkijena.jipipe.desktop.commons.components.toolbar.JIPipeDesktopToolBarAction;
import org.hkijena.jipipe.desktop.commons.components.tabs.JIPipeDesktopTabPane;
import org.hkijena.jipipe.desktop.commons.dialogs.Button;
import org.hkijena.jipipe.desktop.commons.dialogs.JIPipeDesktopDialogs;
import org.hkijena.jipipe.plugins.imagejdatatypes.datatypes.Roi2dListData;
import org.hkijena.jipipe.plugins.imagejdatatypes.settings.ImageViewerUIRoi2dDisplayApplicationSettings;
import org.hkijena.jipipe.plugins.imagejdatatypes.util.ImageJROIUtils;
import org.hkijena.jipipe.plugins.imagejdatatypes.util.ImageJUtils;
import org.hkijena.jipipe.plugins.imagejdatatypes.util.ROIEditor;
import org.hkijena.jipipe.plugins.imagejdatatypes.util.RoiDrawer;
import org.hkijena.jipipe.plugins.imagejdatatypes.util.dimensions.ImageSliceIndex;
import org.hkijena.jipipe.plugins.imageviewer.legacy.JIPipeDesktopLegacyImageViewer;
import org.hkijena.jipipe.plugins.imageviewer.legacy.api.JIPipeDesktopLegacyImageViewerPlugin2D;
import org.hkijena.jipipe.plugins.imageviewer.utils.RoiListCellRenderer;
import org.hkijena.jipipe.plugins.parameters.library.markup.HTMLText;
import org.hkijena.jipipe.plugins.parameters.library.markup.MarkdownText;
import org.hkijena.jipipe.plugins.settings.application.JIPipeFileChooserApplicationSettings;
import org.hkijena.jipipe.plugins.tables.datatypes.ResultsTableData;
import org.hkijena.jipipe.utils.PathUtils;
import org.hkijena.jipipe.utils.StringUtils;
import org.hkijena.jipipe.utils.UIUtils;
import org.hkijena.jipipe.utils.ui.JIPipeDesktopDockPanel;

import javax.swing.*;
import javax.swing.event.PopupMenuEvent;
import javax.swing.event.PopupMenuListener;
import javax.swing.filechooser.FileNameExtensionFilter;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.nio.file.Path;
import java.util.*;
import java.util.List;
import java.util.stream.Collectors;

import static org.hkijena.jipipe.desktop.commons.components.toolbar.JIPipeDesktopToolBarSolver.Tier;

public class ROIManagerPlugin2D extends JIPipeDesktopLegacyImageViewerPlugin2D {
    private final Roi2dListData overlayRois = new Roi2dListData();
    private final JList<Roi> roiListControl = new JList<>();
    private final RoiDrawer roiDrawer = new RoiDrawer();
    private final JToggleButton displayROIViewMenuItem = (JToggleButton) JIPipeDesktopToolBarAction.toggle("Display ROI", "Determines whether ROI are displayed", JIPipe.RESOURCES.getIcon16("data-types/roi.png"), false, button -> {
    }).getFirstComponent();
    private final JToggleButton renderROIAsOverlayViewMenuItem = (JToggleButton) JIPipeDesktopToolBarAction.toggle("Draw ROI as overlay", "If disabled, ROI are drawn as pixels directly into the displayed image.", JIPipe.RESOURCES.getIcon16("actions/path-break-apart.png"), false, button -> {
    }).getFirstComponent();
    private final List<ROIManagerPlugin2DSelectionContextPanel> selectionContextPanels = new ArrayList<>();
    private final JPanel selectionContentPanelUI = new JPanel();
    private Roi2dListData rois = new Roi2dListData();
    private boolean filterListHideInvisible = false;
    private boolean filterListOnlySelected = false;
    private JPanel mainPanel;

    public ROIManagerPlugin2D(JIPipeDesktopLegacyImageViewer viewerPanel) {
        super(viewerPanel);
        loadDefaults();
        initialize();
        addSelectionContextPanel(new ROIManagerPlugin2DInfoContextPanel(this));
    }

    private void loadDefaults() {
        ImageViewerUIRoi2dDisplayApplicationSettings settings = ImageViewerUIRoi2dDisplayApplicationSettings.getInstance();
        roiDrawer.copyFrom(settings.getRoiDrawer());
        displayROIViewMenuItem.setSelected(settings.isShowROI());
        renderROIAsOverlayViewMenuItem.setSelected(settings.isRenderROIAsOverlay());
    }

    @Override
    public void onImageChanged() {
        for (Roi roi : overlayRois) {
            rois.remove(roi);
        }
        if (getCurrentImagePlus() != null && getCurrentImagePlus().getOverlay() != null) {
            if (getCurrentImagePlus().getRoi() != null) {
                rois.add((Roi) getCurrentImagePlus().getRoi().clone());
            }
            for (Roi roi : getCurrentImagePlus().getOverlay()) {
                rois.add((Roi) roi.clone());
                overlayRois.add((Roi) roi.clone());
            }
        }
        for (Roi roi : rois) {
            ImageJROIUtils.setRoiCanvas(roi, getCurrentImagePlus(), getViewerPanel2D().getZoomedDummyCanvas());
        }
        updateListModel(true, Collections.emptySet());
    }

    @Override
    public void onOverlayAdded(Object overlay) {
        if (overlay instanceof Roi2dListData) {
            importROIs((Roi2dListData) overlay, false);
        }
    }

    @Override
    public void onOverlayRemoved(Object overlay) {
        // Currently not possible (creates copies of the ROI)
    }

    @Override
    public void onOverlaysCleared() {
        clearROIs(false);
    }


    @Override
    public boolean isActive() {
        return getViewerPanel().getOverlays().stream().anyMatch(Roi2dListData.class::isInstance);
    }

    @Override
    public boolean isBuildingCustomPanel() {
        return true;
    }

    @Override
    public JComponent buildCustomPanel() {
        return mainPanel;
    }

    public Roi2dListData getSelectedROIOrAll(String title, String message) {
        if (rois.isEmpty()) {
            JIPipeDesktopDialogs.message(getViewerPanel(), title, "There are no ROI in the list");
            return null;
        }
        if (!roiListControl.getSelectedValuesList().isEmpty()) {
            Button allRoi = Button.custom("All ROI (" + rois.size() + ")").asDefault();
            Button selectedRoi = Button.custom("Selected ROI (" + roiListControl.getSelectedValuesList().size() + ")");
            Optional<Button> result = JIPipeDesktopDialogs.choose(getViewerPanel(),
                    title,
                    message,
                    allRoi, selectedRoi);
            if (result.isEmpty())
                return null;
            else if (result.get() == allRoi)
                return rois;
            else
                return new Roi2dListData(roiListControl.getSelectedValuesList());
        }
        return rois;
    }

    public List<ROIManagerPlugin2DSelectionContextPanel> getSelectionContextPanels() {
        return Collections.unmodifiableList(selectionContextPanels);
    }

    public void addSelectionContextPanel(ROIManagerPlugin2DSelectionContextPanel panel) {
        selectionContextPanels.add(panel);
        selectionContentPanelUI.add(panel);
        selectionContentPanelUI.revalidate();
        selectionContentPanelUI.repaint();
    }

    public void removeSelectionContextPanel(ROIManagerPlugin2DSelectionContextPanel panel) {
        selectionContextPanels.remove(panel);
        selectionContentPanelUI.remove(panel);
        selectionContentPanelUI.revalidate();
        selectionContentPanelUI.repaint();
    }

    private void editROIInDialog() {
        List<Roi> selected = roiListControl.getSelectedValuesList();
        if (selected.isEmpty()) {
            JIPipeDesktopDialogs.message(getViewerPanel(), "Edit ROI", "You have not selected ROI to edit.");
        }
        if (selected.size() > 5) {
            if (!JIPipeDesktopDialogs.confirm(getViewerPanel(), "Edit ROI", "Do you really want to edit " + selected.size() + "ROI?")) {
                return;
            }
        }
        JIPipeDesktopTabPane documentTabPane = new JIPipeDesktopTabPane(true, JIPipeDesktopTabPane.Style.Top);
        List<ROIEditor> editors = new ArrayList<>();
        for (Roi roi : selected) {
            ROIEditor editor = new ROIEditor(roi);
            JIPipeDesktopParameterFormPanel parameterPanel = new JIPipeDesktopParameterFormPanel(getDesktopWorkbench(), editor, new MarkdownText("# Edit ROI"), JIPipeDesktopParameterFormPanel.WITH_SEARCH_BAR | JIPipeDesktopFormPanel.WITH_SCROLLING | JIPipeDesktopParameterFormPanel.WITH_DOCUMENTATION);
            documentTabPane.addTab(roi.getName() + "", JIPipe.RESOURCES.getIcon16("data-types/roi.png"), parameterPanel, JIPipeDesktopTabPane.CloseMode.withoutCloseButton, true);
            editors.add(editor);
        }
        Optional<Button> editResult = JIPipeDesktopDialogs.builder(getViewerPanel(), "Edit ROI")
                .content(documentTabPane)
                .buttons(Button.OK, Button.CANCEL)
                .size(800, 600)
                .show();
        if (editResult.orElse(null) == Button.OK) {
            for (int i = 0; i < selected.size(); i++) {
                Roi roi = editors.get(i).applyToRoi(selected.get(i));
                rois.set(i, roi);
            }
            updateListModel();
        }
    }

    private void openMeasurementSettings() {
        JDialog dialog = new JDialog(SwingUtilities.getWindowAncestor(getViewerPanel()));
        dialog.setTitle("Measurement settings");
        dialog.setContentPane(new JIPipeDesktopParameterFormPanel(new JIPipeDesktopDummyWorkbench(), Measurement2DSettings.INSTANCE, null, JIPipeDesktopFormPanel.WITH_SCROLLING));
        UIUtils.addEscapeListener(dialog);
        dialog.setSize(640, 480);
        dialog.setLocationRelativeTo(getViewerPanel());
        dialog.revalidate();
        dialog.repaint();
        dialog.setVisible(true);
    }

    private void showSelectedROIMetadata() {
        Roi2dListData rois = getSelectedROIOrAll("Show metadata", "Please select which ROI metadata you want displayed");
        ResultsTableData table = new ResultsTableData();
        table.addStringColumn("ROI Name");
        table.addStringColumn("ROI Index");
        for (int i = 0; i < rois.size(); i++) {
            Roi roi = rois.get(i);
            Map<String, String> map = ImageJROIUtils.getRoiProperties(roi);
            int row = table.addRow();
            table.setValueAt(StringUtils.orElse(roi.getName(), "Unnamed"), row, "ROI Name");
            table.setValueAt(i, row, "ROI Index");
            for (Map.Entry<String, String> entry : map.entrySet()) {
                table.setValueAt(entry.getValue(), row, entry.getKey());
            }
        }
        JIPipeDesktopTableEditor.openWindow(getViewerPanel().getDesktopWorkbench(), table, "ROI metadata");
    }

    private void measureSelectedROI() {
        Roi2dListData data = getSelectedROIOrAll("Measure", "Please select which ROI you want to measure");
        Measurement2DSettings settings = Measurement2DSettings.INSTANCE;
        ResultsTableData measurements = data.measure(ImageJUtils.duplicate(getViewerPanel().getImagePlus()),
                settings.getStatistics(), true, settings.isMeasureInPhysicalUnits());
        JIPipeDesktopTableEditor.openWindow(getViewerPanel().getDesktopWorkbench(), measurements, "Measurements");
    }

    private void selectNone() {
        roiListControl.clearSelection();
    }

    private void invertSelection() {
        Set<Integer> selectedIndices = Arrays.stream(roiListControl.getSelectedIndices()).boxed().collect(Collectors.toSet());
        roiListControl.clearSelection();
        Set<Integer> newSelectedIndices = new HashSet<>();
        for (int i = 0; i < roiListControl.getModel().getSize(); i++) {
            if (!selectedIndices.contains(i))
                newSelectedIndices.add(i);
        }
        roiListControl.setSelectedIndices(Ints.toArray(newSelectedIndices));
    }

    //    private void createButtons(JMenuBar menuBar) {
//        {
//            JButton removeButton = new JButton("Delete", JIPipe.RESOURCES.getIcon16("actions/delete.png"));
//            removeButton.setToolTipText("Remove selected ROIs");
//            removeButton.addActionListener(e -> {
//                if (roiListControl.getSelectedValuesList().isEmpty())
//                    return;
//                if (showConfirmDialog(getViewerPanel(), "Do you really want to remove " + roiListControl.getSelectedValuesList().size() + "ROI?", "Edit ROI", YES_NO_OPTION) == YES_OPTION) {
//                    removeSelectedROIs(false);
//                }
//            });
//            menuBar.add(removeButton);
//        }
//        {
//            JButton editButton = new JButton("Edit", JIPipe.RESOURCES.getIcon16("actions/edit.png"));
//            JPopupMenu editMenu = new JPopupMenu();
//            UIUtils.addReloadablePopupMenuToComponent(editButton, editMenu, () -> reloadEditRoiMenu(editMenu));
//            menuBar.add(editButton);
//        }
//    }

    private void saveDefaults() {
        if (JIPipeDesktopDialogs.confirm(getViewerPanel(),
                "Save settings as default",
                "Do you want to save the ROI display settings as default?")) {
            ImageViewerUIRoi2dDisplayApplicationSettings settings = ImageViewerUIRoi2dDisplayApplicationSettings.getInstance();
            settings.getRoiDrawer().copyFrom(roiDrawer);
            settings.setRenderROIAsOverlay(renderROIAsOverlayViewMenuItem.isSelected());
            settings.setShowROI(displayROIViewMenuItem.isSelected());
            JIPipe.autoSaveSettings();
        }
    }

    private void openRoiDrawingSettings() {
        JIPipeDesktopParameterFormPanel.showDialog(getDesktopWorkbench(), getViewerPanel(), roiDrawer, new MarkdownText("# ROI display settings\n\nPlease use the settings on the left to modify how ROI are visualized."), "ROI display settings", JIPipeDesktopParameterFormPanel.DEFAULT_DIALOG_FLAGS);
        uploadSliceToCanvas();
    }

    private void importROIsFromFile() {
        Path path = JIPipeDesktop.openFile(getViewerPanel(), getDesktopWorkbench(), JIPipeFileChooserApplicationSettings.LastDirectoryKey.Data, "Import ROI", HTMLText.EMPTY, PathUtils.EXTENSION_FILTER_ROIS);
        if (path != null) {
            Roi2dListData importedROIs = Roi2dListData.loadRoiListFromFile(path);
            importROIs(importedROIs, false);
        }
    }

    private void exportROIsToFile() {
        Roi2dListData result = getSelectedROIOrAll("Export ROI", "Do you want to export all ROI or only the selected ones?");
        if (result != null) {
            exportROIsToFile(result);
        }
    }

    private void exportROIsToFile(Roi2dListData rois) {
        FileNameExtensionFilter[] fileNameExtensionFilters;
        if (rois.size() == 1) {
            fileNameExtensionFilters = new FileNameExtensionFilter[]{PathUtils.EXTENSION_FILTER_ROI, PathUtils.EXTENSION_FILTER_ROI_ZIP};
        } else {
            fileNameExtensionFilters = new FileNameExtensionFilter[]{PathUtils.EXTENSION_FILTER_ROI_ZIP};
        }
        Path path = JIPipeDesktop.saveFile(getViewerPanel(), getDesktopWorkbench(), JIPipeFileChooserApplicationSettings.LastDirectoryKey.Data, "Export ROI", HTMLText.EMPTY, fileNameExtensionFilters);
        if (path != null) {
            rois.save(path);
        }
    }

    @Override
    public ImageProcessor draw(int c, int z, int t, ImageProcessor processor) {
        if (displayROIViewMenuItem.isSelected() && !renderROIAsOverlayViewMenuItem.isSelected()) {
            if (!rois.isEmpty()) {
                processor = new ColorProcessor(processor.getBufferedImage());
                roiDrawer.drawOnProcessor(rois, (ColorProcessor) processor, new ImageSliceIndex(c, z, t), new HashSet<>(roiListControl.getSelectedValuesList()));
            }
        }
        return processor;
    }

    @Override
    public void postprocessDraw(Graphics2D graphics2D, Rectangle renderArea, ImageSliceIndex sliceIndex) {
        if (displayROIViewMenuItem.isSelected() && renderROIAsOverlayViewMenuItem.isSelected()) {
            for (Roi roi : rois) {
                ImageJROIUtils.setRoiCanvas(roi, getCurrentImagePlus(), getViewerPanel2D().getZoomedDummyCanvas());
            }
            roiDrawer.drawOverlayOnGraphics(rois, graphics2D, renderArea, sliceIndex, new HashSet<>(roiListControl.getSelectedValuesList()), getViewerPanel2D().getCanvas().getZoom());
        }
    }

    public RoiDrawer getRoiDrawer() {
        return roiDrawer;
    }

    @Override
    public void postprocessDrawForExport(BufferedImage image, ImageSliceIndex sliceIndex, double magnification) {
        if (displayROIViewMenuItem.isSelected() && renderROIAsOverlayViewMenuItem.isSelected()) {
            Graphics2D graphics = image.createGraphics();
            Roi2dListData copy = new Roi2dListData();
            ImageCanvas canvas = ImageJUtils.createZoomedDummyCanvas(getCurrentImagePlus(), magnification);
            for (Roi roi : rois) {
                Roi clone = (Roi) roi.clone();
                ImageJROIUtils.setRoiCanvas(clone, getCurrentImagePlus(), canvas);
                copy.add(clone);
            }
            roiDrawer.drawOverlayOnGraphics(copy, graphics, new Rectangle(0, 0, image.getWidth(), image.getHeight()), sliceIndex, new HashSet<>(roiListControl.getSelectedValuesList()), magnification);
            graphics.dispose();
        }
    }

    @Override
    public void onSliceChanged(boolean deferUploadSlice) {
        updateListModel(deferUploadSlice, Collections.emptySet());
    }

    @Override
    public String getPanelName() {
        return "2D ROI";
    }

    @Override
    public JIPipeDesktopDockPanel.PanelLocation getPanelLocation() {
        return JIPipeDesktopDockPanel.PanelLocation.BottomRight;
    }

    @Override
    public void buildPanelToolBar(JIPipeDesktopToolBar toolBar) {
        // Select group: ANCHOR so the selection tools stay visible (round-5 ruling 2)
        JIPipeDesktopToolBar.Group selectGroup = toolBar.getOrCreateGroup("roi2d.select", "Select", Tier.ANCHOR, 0);
        JIPipeDesktopToolBar.Group modifyGroup = toolBar.getOrCreateGroup("roi2d.modify", "Modify", Tier.PRIMARY, 1);
        JIPipeDesktopToolBar.Group measureGroup = toolBar.getOrCreateGroup("roi2d.measure", "Measure", Tier.PRIMARY, 2);
        {
            ROIPicker2DTool pickerTool = new ROIPicker2DTool(this);
            JIPipeDesktopToolBarAction pickerToggle = JIPipeDesktopToolBarAction.toggle("Pick", "Allows to select ROI via the mouse", JIPipe.RESOURCES.getIcon16("actions/followmouse.png"), false, button -> {
            });
            pickerTool.addToggleButton((JToggleButton) pickerToggle.getFirstComponent(), getViewerPanel2D().getCanvas());
            selectGroup.addAction(pickerToggle);

            selectGroup.addAction(JIPipeDesktopToolBarAction.button("Select all", "Selects all ROI", JIPipe.RESOURCES.getIcon16("actions/edit-select-all.png"), this::selectAll));
            selectGroup.addAction(JIPipeDesktopToolBarAction.button("Clear selection", "Deselects all ROI", JIPipe.RESOURCES.getIcon16("actions/edit-select-none.png"), this::selectNone));
            selectGroup.addAction(JIPipeDesktopToolBarAction.button("Invert selection", "Inverts the current selection", JIPipe.RESOURCES.getIcon16("actions/edit-select-invert.png"), this::invertSelection));

            modifyGroup.addAction(JIPipeDesktopToolBarAction.button("Delete", "Deletes the selected ROI", JIPipe.RESOURCES.getIcon16("actions/delete.png"), () -> removeSelectedROIs(false)));

            JIPipeDesktopToolBarAction modifyEditAction = JIPipeDesktopToolBarAction.button("Modify", "Modifies the selected ROI", JIPipe.RESOURCES.getIcon16("actions/edit.png"), () -> {
            });
            JPopupMenu modifyEditMenu = new JPopupMenu();
            // Per-show rebuild: the menu is refilled whenever it is about to open (the
            // listener runs before the popup is realized, so the fresh content defines
            // the popup size)
            modifyEditMenu.addPopupMenuListener(new PopupMenuListener() {
                @Override
                public void popupMenuWillBecomeVisible(PopupMenuEvent e) {
                    reloadEditRoiMenu(modifyEditMenu);
                }

                @Override
                public void popupMenuWillBecomeInvisible(PopupMenuEvent e) {

                }

                @Override
                public void popupMenuCanceled(PopupMenuEvent e) {

                }
            });
            UIUtils.addPopupMenuToButton((JButton) modifyEditAction.getFirstComponent(), modifyEditMenu);
            modifyEditAction.setPopupMenu(modifyEditMenu);
            modifyGroup.addAction(modifyEditAction);

            measureGroup.addAction(JIPipeDesktopToolBarAction.button("Metadata", "Shows the metadata of the selected ROI as table", JIPipe.RESOURCES.getIcon16("actions/tag.png"), this::showSelectedROIMetadata));

            measureGroup.addAction(JIPipeDesktopToolBarAction.button("Measure", "Measures the ROI and displays the results as table", JIPipe.RESOURCES.getIcon16("actions/statistics.png"), this::measureSelectedROI));
            measureGroup.addAction(JIPipeDesktopToolBarAction.button("Settings ...", "Opens the measurement settings", JIPipe.RESOURCES.getIcon16("actions/configure.png"), this::openMeasurementSettings));

        }

        // List and view groups
        JIPipeDesktopToolBar.Group listGroup = toolBar.getOrCreateGroup("roi2d.list", "List", Tier.PRIMARY, 3);
        JIPipeDesktopToolBar.Group viewGroup = toolBar.getOrCreateGroup("roi2d.view", "View", Tier.PRIMARY, 4);
        {
            // List group
            listGroup.addAction(JIPipeDesktopToolBarAction.toggle("Hide invisible", "Show only visible ROI in list", JIPipe.RESOURCES.getIcon16("actions/eye-slash.png"), filterListHideInvisible, (toggle) -> {
                filterListHideInvisible = toggle.isSelected();
                updateListModel();
            }));
            listGroup.addAction(JIPipeDesktopToolBarAction.toggle("Only selection", "Show only ROI that are selected", JIPipe.RESOURCES.getIcon16("actions/object-select.png"), filterListOnlySelected, (toggle) -> {
                filterListOnlySelected = toggle.isSelected();
                updateListModel();
            }));

            // View group
            viewGroup.addAction(JIPipeDesktopToolBarAction.toggle("Ignore Z", "If enabled, ROI ignore the Z axis", JIPipe.RESOURCES.getIcon16("actions/layer-flatten-z.png"), roiDrawer.isIgnoreZ(), (toggle) -> {
                roiDrawer.setIgnoreZ(toggle.isSelected());
                uploadSliceToCanvas();
            }));
            viewGroup.addAction(JIPipeDesktopToolBarAction.toggle("Ignore C", "If enabled, ROI ignore the channel axis", JIPipe.RESOURCES.getIcon16("actions/layer-flatten-c.png"), roiDrawer.isIgnoreC(), (toggle) -> {
                roiDrawer.setIgnoreC(toggle.isSelected());
                uploadSliceToCanvas();
            }));
            viewGroup.addAction(JIPipeDesktopToolBarAction.toggle("Ignore T", "If enabled, ROI ignore the time/frame axis", JIPipe.RESOURCES.getIcon16("actions/layer-flatten-t.png"), roiDrawer.isIgnoreT(), (toggle) -> {
                roiDrawer.setIgnoreT(toggle.isSelected());
                uploadSliceToCanvas();
            }));

            viewGroup.addAction(JIPipeDesktopToolBarAction.toggle(displayROIViewMenuItem));

            viewGroup.addAction(JIPipeDesktopToolBarAction.toggle(renderROIAsOverlayViewMenuItem));
            viewGroup.addAction(JIPipeDesktopToolBarAction.button("More settings ...", "Opens more rendering settings", JIPipe.RESOURCES.getIcon16("actions/configure.png"), this::openRoiDrawingSettings));
            viewGroup.addAction(JIPipeDesktopToolBarAction.button("Save settings", "Saves the current settings as default", JIPipe.RESOURCES.getIcon16("actions/filesave.png"), this::saveDefaults));
        }

        // Import/Export group
        {
            JIPipeDesktopToolBar.Group importExportGroup = toolBar.getOrCreateGroup("roi2d.import-export", "Import/Export", Tier.PRIMARY, 5);
            importExportGroup.setMenuOnly(true);

            importExportGroup.addAction(JIPipeDesktopToolBarAction.button("To ROI Manager", "Exports the ROI into the ImageJ ROI manager", JIPipe.RESOURCES.getIcon16("apps/imagej2.png"), this::exportROIsToManager));

            importExportGroup.addAction(JIPipeDesktopToolBarAction.button("Import from file", "Imports ROI from a *.roi or *.zip file", JIPipe.RESOURCES.getIcon16("actions/fileopen.png"), this::importROIsFromFile));
            importExportGroup.addAction(JIPipeDesktopToolBarAction.button("Export to file", "Exports ROI to a *.zip file", JIPipe.RESOURCES.getIcon16("actions/document-export.png"), this::exportROIsToFile));
        }
    }

    @Override
    public void buildDock(JIPipeDesktopDockPanel dockPanel) {

    }

    @Override
    public void buildStatusBar(JToolBar statusBar) {

    }

    @Override
    public Icon getPanelIcon() {
        return JIPipe.RESOURCES.getIcon24("actions/ellipse-5pts.png");
    }

    private void reloadEditRoiMenu(JPopupMenu menu) {
        List<Roi> selectedRois = roiListControl.getSelectedValuesList();
        menu.removeAll();
        if (selectedRois.isEmpty()) {
            JMenuItem noSelection = new JMenuItem("No ROI selected");
            noSelection.setEnabled(false);
            menu.add(noSelection);
            return;
        }

        Color currentStrokeColor = selectedRois.stream().map(Roi::getStrokeColor).filter(Objects::nonNull).findAny().orElse(Color.YELLOW);
        JMenuItem setLineColorItem = new JMenuItem("Set line color ...", new SolidColorIcon(16, 16, currentStrokeColor));
        setLineColorItem.addActionListener(e -> {
            Color value = JIPipeDesktopDialogs.chooseColor(getViewerPanel(), "Set line color", currentStrokeColor, false).orElse(null);
            if (value != null) {
                for (Roi roi : selectedRois) {
                    roi.setStrokeColor(value);
                }
                roiListControl.repaint();
                uploadSliceToCanvas();
            }
        });
        menu.add(setLineColorItem);

        Color currentFillColor = selectedRois.stream().map(Roi::getFillColor).filter(Objects::nonNull).findAny().orElse(Color.RED);
        JMenuItem setFillColorItem = new JMenuItem("Set fill color ...", new SolidColorIcon(16, 16, currentFillColor));
        setFillColorItem.addActionListener(e -> {
            Color value = JIPipeDesktopDialogs.chooseColor(getViewerPanel(), "Set fill color", currentFillColor, false).orElse(null);
            if (value != null) {
                for (Roi roi : selectedRois) {
                    roi.setFillColor(value);
                }
                roiListControl.repaint();
                uploadSliceToCanvas();
            }
        });
        menu.add(setFillColorItem);

        int currentStrokeThickness = Math.max(1, selectedRois.stream().map(Roi::getStrokeWidth).min(Comparator.naturalOrder()).get().intValue());
        JMenuItem setStrokeThicknessItem = new JMenuItem("Set line width ...", JIPipe.RESOURCES.getIcon16("actions/transform-affect-stroke.png"));
        setStrokeThicknessItem.addActionListener(e -> {
            Optional<Integer> value = JIPipeDesktopDialogs.inputInteger(getViewerPanel(), "Set line width", "Please put the line width here:", currentStrokeThickness, 1, Integer.MAX_VALUE);
            if (value.isPresent()) {
                for (Roi roi : selectedRois) {
                    roi.setStrokeWidth(value.get());
                }
                roiListControl.repaint();
                uploadSliceToCanvas();
            }
        });
        menu.add(setStrokeThicknessItem);

        String currentName = selectedRois.stream().map(Roi::getName).filter(Objects::nonNull).findAny().orElse("");
        JMenuItem setNameItem = new JMenuItem("Set name ...", JIPipe.RESOURCES.getIcon16("actions/tag.png"));
        setNameItem.addActionListener(e -> {
            JIPipeDesktopDialogs.inputText(getViewerPanel(), "Input", "Please set the name of the ROIs:", currentName)
                    .ifPresent(value -> {
                        for (Roi roi : selectedRois) {
                            roi.setName(value);
                        }
                        roiListControl.repaint();
                        uploadSliceToCanvas();
                    });
        });
        menu.add(setNameItem);

        menu.addSeparator();

        int currentZPosition = Math.max(0, selectedRois.stream().map(Roi::getZPosition).min(Comparator.naturalOrder()).get());
        JMenuItem setZPositionItem = new JMenuItem("Set Z position ...", JIPipe.RESOURCES.getIcon16("actions/mark-location.png"));
        setZPositionItem.addActionListener(e -> {
            Optional<Integer> value = JIPipeDesktopDialogs.inputInteger(getViewerPanel(), "Set Z position", "The first index is 1. Set it to zero to make the ROI appear on all Z planes.", currentZPosition, 0, Integer.MAX_VALUE);
            if (value.isPresent()) {
                for (Roi roi : selectedRois) {
                    roi.setPosition(roi.getCPosition(), value.get(), roi.getTPosition());
                }
                roiListControl.repaint();
                uploadSliceToCanvas();
            }
        });
        menu.add(setZPositionItem);

        int currentCPosition = Math.max(0, selectedRois.stream().map(Roi::getZPosition).min(Comparator.naturalOrder()).get());
        JMenuItem setCPositionItem = new JMenuItem("Set C position ...", JIPipe.RESOURCES.getIcon16("actions/mark-location.png"));
        setCPositionItem.addActionListener(e -> {
            Optional<Integer> value = JIPipeDesktopDialogs.inputInteger(getViewerPanel(), "Set C position", "The first index is 1. Set it to zero to make the ROI appear on all channel planes.", currentCPosition, 0, Integer.MAX_VALUE);
            if (value.isPresent()) {
                for (Roi roi : selectedRois) {
                    roi.setPosition(value.get(), roi.getZPosition(), roi.getTPosition());
                }
                roiListControl.repaint();
                uploadSliceToCanvas();
            }
        });
        menu.add(setCPositionItem);

        int currentTPosition = Math.max(0, selectedRois.stream().map(Roi::getZPosition).min(Comparator.naturalOrder()).get());
        JMenuItem setTPositionItem = new JMenuItem("Set T position ...", JIPipe.RESOURCES.getIcon16("actions/mark-location.png"));
        setTPositionItem.addActionListener(e -> {
            Optional<Integer> value = JIPipeDesktopDialogs.inputInteger(getViewerPanel(), "Set T position", "The first index is 1. Set it to zero to make the ROI appear on all frame planes.", currentTPosition, 0, Integer.MAX_VALUE);
            if (value.isPresent()) {
                for (Roi roi : selectedRois) {
                    roi.setPosition(roi.getCPosition(), roi.getZPosition(), value.get());
                }
                roiListControl.repaint();
                uploadSliceToCanvas();
            }
        });
        menu.add(setTPositionItem);
    }

    private void initialize() {
        // Setup ROI list
        roiListControl.setCellRenderer(new RoiListCellRenderer());
        roiListControl.addListSelectionListener(e -> {
            updateContextPanels();
            uploadSliceToCanvas();
        });


        // Setup panel
        mainPanel = new JPanel(new BorderLayout());
//        mainPanel.setMinimumSize(new Dimension(100, 300));
//        mainPanel.setBorder(UIUtils.createControlBorder());

//        JMenuBar listMenuBar = new JMenuBar();
//        mainPanel.add(listMenuBar, BorderLayout.NORTH);
//
//        createViewMenu(listMenuBar);
////        createSelectionMenu(listMenuBar);
//
//        listMenuBar.add(Box.createHorizontalGlue());
//        createButtons(listMenuBar);

        JScrollPane scrollPane = new JScrollPane(roiListControl);
        mainPanel.add(scrollPane, BorderLayout.CENTER);

        // Info (bottom toolbar)
        selectionContentPanelUI.setLayout(new BoxLayout(selectionContentPanelUI, BoxLayout.Y_AXIS));
        mainPanel.add(selectionContentPanelUI, BorderLayout.SOUTH);

        // Toolbar items
        displayROIViewMenuItem.addActionListener(e -> uploadSliceToCanvas());
        renderROIAsOverlayViewMenuItem.addActionListener(e -> uploadSliceToCanvas());
    }

    public void importROIs(Roi2dListData rois, boolean deferUploadSlice) {
        for (Roi roi : rois) {
            Roi clone = (Roi) roi.clone();
            ImageJROIUtils.setRoiCanvas(clone, getCurrentImagePlus(), getViewerPanel2D().getZoomedDummyCanvas());
            this.rois.add(clone);
        }
        updateListModel(deferUploadSlice, Collections.emptySet());
        uploadSliceToCanvas();
    }

    public void removeSelectedROIs(boolean deferUploadSlice) {
        rois.removeAll(roiListControl.getSelectedValuesList());
        updateListModel(deferUploadSlice, Collections.emptySet());
    }

    public void clearROIs(boolean deferUploadSlice) {
        rois.clear();
        updateListModel(deferUploadSlice, Collections.emptySet());
    }

    public Roi2dListData getRois() {
        return rois;
    }

    public void setRois(Roi2dListData rois, boolean deferUploadSlice) {
        this.rois = rois;
        updateListModel(deferUploadSlice, Collections.emptySet());
    }

    public void exportROIsToManager() {
        Roi2dListData rois = getSelectedROIOrAll("Export ROI to ImageJ", "Please select which ROI should be exported.");
        if (rois != null) {
            exportROIsToManager(rois);
        }
    }

    public void exportROIsToManager(Roi2dListData rois) {
        rois.addToRoiManager(RoiManager.getRoiManager());
    }

    public void importROIsFromManager(boolean deferUploadSlice) {
        for (Roi roi : RoiManager.getRoiManager().getRoisAsArray()) {
            rois.add((Roi) roi.clone());
        }
        updateListModel(deferUploadSlice, Collections.emptySet());
    }

    public boolean isFilterListHideInvisible() {
        return filterListHideInvisible;
    }

    public void setFilterListHideInvisible(boolean filterListHideInvisible) {
        this.filterListHideInvisible = filterListHideInvisible;
        updateListModel();
    }

    public boolean isFilterListOnlySelected() {
        return filterListOnlySelected;
    }

    public void setFilterListOnlySelected(boolean filterListOnlySelected) {
        this.filterListOnlySelected = filterListOnlySelected;
        updateListModel();
    }

    public void updateListModel() {
        updateListModel(false, Collections.emptySet());
    }

    public void updateListModel(boolean deferUploadSlice, Collection<Roi> excludeFromFilter) {
        DefaultListModel<Roi> model = new DefaultListModel<>();
        List<Roi> selectedValuesList = roiListControl.getSelectedValuesList();
        ImageSliceIndex currentIndex = getCurrentSlicePosition();
        for (Roi roi : rois) {
            boolean excluded = excludeFromFilter.contains(roi);
            if (!excluded && (filterListHideInvisible && !Roi2dListData.isVisibleIn(roi, currentIndex, roiDrawer.isIgnoreZ(), roiDrawer.isIgnoreC(), roiDrawer.isIgnoreT())))
                continue;
            if (!excluded && !selectedValuesList.isEmpty() && (filterListOnlySelected && !selectedValuesList.contains(roi)))
                continue;
            model.addElement(roi);
        }
        roiListControl.setModel(model);
        setSelectedROI(selectedValuesList, false);
        updateContextPanels();
        if (!deferUploadSlice)
            uploadSliceToCanvas();
    }

    private void updateContextPanels() {
        List<Roi> selectedValuesList = roiListControl.getSelectedValuesList();
        for (ROIManagerPlugin2DSelectionContextPanel selectionContextPanel : selectionContextPanels) {
            selectionContextPanel.selectionUpdated(rois, selectedValuesList);
        }
    }

    public JList<Roi> getRoiListControl() {
        return roiListControl;
    }

    private void selectAll() {
        roiListControl.setSelectionInterval(0, roiListControl.getModel().getSize() - 1);
    }

    public void setSelectedROI(Collection<Roi> select, boolean force) {
        TIntList indices = new TIntArrayList();
        DefaultListModel<Roi> model = (DefaultListModel<Roi>) roiListControl.getModel();

        if (force) {
            boolean rebuild = false;
            for (Roi roi : select) {
                if (rois.contains(roi) && !model.contains(roi)) {
                    rebuild = true;
                    break;
                }
            }
            if (rebuild) {
                roiListControl.clearSelection();
                updateListModel(false, select);
                model = (DefaultListModel<Roi>) roiListControl.getModel();
            }
        }

        for (Roi roi : select) {
            int i = model.indexOf(roi);
            if (i >= 0) {
                indices.add(i);
            }
        }
        roiListControl.setSelectedIndices(indices.toArray());
    }
}
