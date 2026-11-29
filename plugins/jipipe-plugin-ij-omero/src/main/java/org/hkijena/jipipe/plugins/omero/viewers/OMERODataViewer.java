package org.hkijena.jipipe.plugins.omero.viewers;

import com.formdev.flatlaf.util.StringUtils;
import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.api.data.JIPipeData;
import org.hkijena.jipipe.desktop.api.dataviewer.JIPipeDesktopDataViewer;
import org.hkijena.jipipe.desktop.api.dataviewer.JIPipeDesktopDataViewerWindow;
import org.hkijena.jipipe.desktop.commons.components.panels.JIPipeDesktopFormPanel;
import org.hkijena.jipipe.desktop.commons.components.toolbar.JIPipeDesktopToolBar;
import org.hkijena.jipipe.desktop.commons.components.toolbar.JIPipeDesktopToolBarAction;
import org.hkijena.jipipe.desktop.commons.components.textfield.JIPipeDesktopReadonlyCopyableTextField;
import org.hkijena.jipipe.plugins.omero.datatypes.*;
import org.hkijena.jipipe.utils.UIUtils;

import javax.swing.*;
import java.awt.*;

import static org.hkijena.jipipe.desktop.commons.components.toolbar.JIPipeDesktopToolBarSolver.Tier;

public class OMERODataViewer extends JIPipeDesktopDataViewer {

    private final JIPipeDesktopFormPanel formPanel;
    private String currentUrl = "";

    public OMERODataViewer(JIPipeDesktopDataViewerWindow dataViewerWindow) {
        super(dataViewerWindow);
        this.formPanel = new JIPipeDesktopFormPanel(JIPipeDesktopFormPanel.WITH_SCROLLING);
        add(formPanel, BorderLayout.CENTER);
    }

    @Override
    public void rebuildToolBar(JIPipeDesktopToolBar toolBar) {
        JIPipeDesktopToolBar.Group omero = toolBar.getOrCreateGroup("omero", "OMERO", Tier.PRIMARY);
        omero.addAction(JIPipeDesktopToolBarAction.button("Open URL", "Opens the URL to the OMERO entry in your web browser", JIPipe.RESOURCES.getIcon16("actions/internet-amarok.png"), this::openUrl));
    }

    private void openUrl() {
        if (!StringUtils.isEmpty(currentUrl)) {
            UIUtils.desktopOpenURL(currentUrl, false);
        }
    }

    @Override
    public void onDataDownloaded(JIPipeData data) {
        if (data instanceof OMEROAnnotationReferenceData) {
            this.currentUrl = ((OMEROAnnotationReferenceData) data).getUrl();
            formPanel.addToForm(new JIPipeDesktopReadonlyCopyableTextField(((OMEROAnnotationReferenceData) data).getName(), true), new JLabel("Name"));
            formPanel.addToForm(new JIPipeDesktopReadonlyCopyableTextField(((OMEROAnnotationReferenceData) data).getAnnotationId() + "", true), new JLabel("Annotation ID"));
            formPanel.addToForm(new JIPipeDesktopReadonlyCopyableTextField(((OMEROAnnotationReferenceData) data).getUrl(), true), new JLabel("URL"));
        } else if (data instanceof OMERODatasetReferenceData) {
            this.currentUrl = ((OMERODatasetReferenceData) data).getUrl();
            formPanel.addToForm(new JIPipeDesktopReadonlyCopyableTextField(((OMERODatasetReferenceData) data).getName(), true), new JLabel("Name"));
            formPanel.addToForm(new JIPipeDesktopReadonlyCopyableTextField(((OMERODatasetReferenceData) data).getDescription(), true), new JLabel("Description"));
            formPanel.addToForm(new JIPipeDesktopReadonlyCopyableTextField(((OMERODatasetReferenceData) data).getDatasetId() + "", true), new JLabel("Dataset ID"));
            formPanel.addToForm(new JIPipeDesktopReadonlyCopyableTextField(((OMERODatasetReferenceData) data).getUrl(), true), new JLabel("URL"));
        } else if (data instanceof OMEROGroupReferenceData) {
            this.currentUrl = "";
            formPanel.addToForm(new JIPipeDesktopReadonlyCopyableTextField(((OMEROGroupReferenceData) data).getGroupId() + "", true), new JLabel("Group ID"));
        } else if (data instanceof OMEROImageReferenceData) {
            this.currentUrl = ((OMEROImageReferenceData) data).getUrl();
            formPanel.addToForm(new JIPipeDesktopReadonlyCopyableTextField(((OMEROImageReferenceData) data).getName(), true), new JLabel("Name"));
            formPanel.addToForm(UIUtils.createReadonlyTextPane(((OMEROImageReferenceData) data).getDescription()), new JLabel("Description"));
            formPanel.addToForm(new JIPipeDesktopReadonlyCopyableTextField(((OMEROImageReferenceData) data).getImageId() + "", true), new JLabel("Image ID"));
            formPanel.addToForm(new JIPipeDesktopReadonlyCopyableTextField(((OMEROImageReferenceData) data).getUrl(), true), new JLabel("URL"));
        } else if (data instanceof OMEROProjectReferenceData) {
            this.currentUrl = ((OMEROProjectReferenceData) data).getUrl();
            formPanel.addToForm(new JIPipeDesktopReadonlyCopyableTextField(((OMEROProjectReferenceData) data).getName(), true), new JLabel("Name"));
            formPanel.addToForm(UIUtils.createReadonlyTextPane(((OMEROProjectReferenceData) data).getDescription()), new JLabel("Description"));
            formPanel.addToForm(new JIPipeDesktopReadonlyCopyableTextField(((OMEROProjectReferenceData) data).getProjectId() + "", true), new JLabel("Project ID"));
            formPanel.addToForm(new JIPipeDesktopReadonlyCopyableTextField(((OMEROProjectReferenceData) data).getUrl(), true), new JLabel("URL"));
        } else if (data instanceof OMEROPlateReferenceData) {
            this.currentUrl = ((OMEROPlateReferenceData) data).getUrl();
            formPanel.addToForm(new JIPipeDesktopReadonlyCopyableTextField(((OMEROPlateReferenceData) data).getName(), true), new JLabel("Name"));
            formPanel.addToForm(new JIPipeDesktopReadonlyCopyableTextField(((OMEROPlateReferenceData) data).getPlateId() + "", true), new JLabel("Plate ID"));
            formPanel.addToForm(new JIPipeDesktopReadonlyCopyableTextField(((OMEROPlateReferenceData) data).getUrl(), true), new JLabel("URL"));
        } else if (data instanceof OMEROScreenReferenceData) {
            this.currentUrl = ((OMEROScreenReferenceData) data).getUrl();
            formPanel.addToForm(new JIPipeDesktopReadonlyCopyableTextField(((OMEROScreenReferenceData) data).getName(), true), new JLabel("Name"));
            formPanel.addToForm(UIUtils.createReadonlyTextPane(((OMEROScreenReferenceData) data).getDescription()), new JLabel("Description"));
            formPanel.addToForm(new JIPipeDesktopReadonlyCopyableTextField(((OMEROScreenReferenceData) data).getProtocolIdentifier(), true), new JLabel("Protocol identifier"));
            formPanel.addToForm(UIUtils.createReadonlyTextPane(((OMEROScreenReferenceData) data).getProtocolDescription()), new JLabel("Protocol description"));
            formPanel.addToForm(new JIPipeDesktopReadonlyCopyableTextField(((OMEROScreenReferenceData) data).getReagentSetIdentifier(), true), new JLabel("Reagent set identifier"));
            formPanel.addToForm(UIUtils.createReadonlyTextPane(((OMEROScreenReferenceData) data).getReagentSetDescription()), new JLabel("Reagent set description"));
            formPanel.addToForm(new JIPipeDesktopReadonlyCopyableTextField(((OMEROScreenReferenceData) data).getScreenId() + "", true), new JLabel("Screen ID"));
            formPanel.addToForm(new JIPipeDesktopReadonlyCopyableTextField(((OMEROScreenReferenceData) data).getUrl(), true), new JLabel("URL"));
        } else if (data instanceof OMEROWellReferenceData) {
            this.currentUrl = ((OMEROWellReferenceData) data).getUrl();
            formPanel.addToForm(new JIPipeDesktopReadonlyCopyableTextField(((OMEROWellReferenceData) data).getName(), true), new JLabel("Name"));
            formPanel.addToForm(new JIPipeDesktopReadonlyCopyableTextField(((OMEROWellReferenceData) data).getWellId() + "", true), new JLabel("Well ID"));
            formPanel.addToForm(new JIPipeDesktopReadonlyCopyableTextField(((OMEROWellReferenceData) data).getWellType(), true), new JLabel("Well type"));
            formPanel.addToForm(new JIPipeDesktopReadonlyCopyableTextField(((OMEROWellReferenceData) data).getStatus(), true), new JLabel("Status"));
            formPanel.addToForm(new JIPipeDesktopReadonlyCopyableTextField(((OMEROWellReferenceData) data).getRow() + ", " + ((OMEROWellReferenceData) data).getColumn(), true), new JLabel("Row, Column"));
            formPanel.addToForm(new JIPipeDesktopReadonlyCopyableTextField(((OMEROWellReferenceData) data).getRed() + ", " + ((OMEROWellReferenceData) data).getGreen() + ", " + ((OMEROWellReferenceData) data).getBlue() + ", " + ((OMEROWellReferenceData) data).getAlpha(), true), new JLabel("RGBA color"));
            formPanel.addToForm(new JIPipeDesktopReadonlyCopyableTextField(((OMEROWellReferenceData) data).getUrl(), true), new JLabel("URL"));
        }

        formPanel.addVerticalGlue();
        formPanel.revalidate();
        formPanel.repaint();
    }

    @Override
    public void postOnDataChanged() {
        formPanel.clear();
        getDataViewerWindow().startDownloadFullData();
    }
}
