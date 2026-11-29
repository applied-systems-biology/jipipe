package org.hkijena.jipipe.plugins.filesystem.desktop;

import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.desktop.api.dataviewer.JIPipeDesktopDataViewer;
import org.hkijena.jipipe.desktop.api.dataviewer.JIPipeDesktopDataViewerWindow;
import org.hkijena.jipipe.desktop.commons.components.panels.JIPipeDesktopFormPanel;
import org.hkijena.jipipe.desktop.commons.components.toolbar.JIPipeDesktopToolBar;
import org.hkijena.jipipe.desktop.commons.components.toolbar.JIPipeDesktopToolBarAction;
import org.hkijena.jipipe.desktop.commons.components.textfield.JIPipeDesktopFancyReadOnlyTextField;
import org.hkijena.jipipe.plugins.filesystem.dataypes.PathData;
import org.hkijena.jipipe.utils.UIUtils;

import javax.swing.*;
import java.awt.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.hkijena.jipipe.desktop.commons.components.toolbar.JIPipeDesktopToolBarSolver.Tier;

public class PathDataViewer extends JIPipeDesktopDataViewer {

    private final JIPipeDesktopFancyReadOnlyTextField pathTextField = new JIPipeDesktopFancyReadOnlyTextField(LOADING_PLACEHOLDER_TEXT, true);
    private final JIPipeDesktopFancyReadOnlyTextField pathParentTextField = new JIPipeDesktopFancyReadOnlyTextField(LOADING_PLACEHOLDER_TEXT, true);
    private final JLabel pathTypeLabel = new JLabel();
    private String currentPath;

    public PathDataViewer(JIPipeDesktopDataViewerWindow dataViewerWindow) {
        super(dataViewerWindow);
        initialize();
    }

    private void initialize() {
        JIPipeDesktopFormPanel formPanel = new JIPipeDesktopFormPanel(JIPipeDesktopFormPanel.WITH_SCROLLING);
        formPanel.addToForm(pathTextField, new JLabel("Path"));
        formPanel.addToForm(pathParentTextField, new JLabel("Parent path"));
        formPanel.addToForm(pathTypeLabel, new JLabel("Type"));
        add(formPanel, BorderLayout.CENTER);
    }

    @Override
    public void rebuildToolBar(JIPipeDesktopToolBar toolBar) {
        JIPipeDesktopToolBar.Group path = toolBar.getOrCreateGroup("path", "Path", Tier.PRIMARY);
        path.addAction(JIPipeDesktopToolBarAction.button("Open path", "Opens the path", JIPipe.RESOURCES.getIcon16("actions/document-open.png"), this::openPath));
        path.addAction(JIPipeDesktopToolBarAction.button("Open parent", "Opens the path's parent directory", JIPipe.RESOURCES.getIcon16("actions/go-parent-folder.png"), this::openParentPath));
    }

    private void openParentPath() {
        UIUtils.desktopOpenFile(Paths.get(currentPath).getParent());
    }

    private void openPath() {
        UIUtils.desktopOpenFile(Paths.get(currentPath));
    }

    @Override
    public void postOnDataChanged() {
        awaitToSwing(getDataBrowser().getData(PathData.class), data -> {
            currentPath = data.getPath();
            pathTextField.setText(currentPath);
            try {
                Path path = Paths.get(currentPath);
                pathParentTextField.setText(path.getParent().toString());
                if (Files.isRegularFile(path)) {
                    pathTypeLabel.setText("File");
                    pathTypeLabel.setIcon(JIPipe.RESOURCES.getIcon16("actions/file.png"));
                } else if (Files.isDirectory(path)) {
                    pathTypeLabel.setText("Folder");
                    pathTypeLabel.setIcon(JIPipe.RESOURCES.getIcon16("actions/folder.png"));
                } else {
                    pathTypeLabel.setText("Unknown");
                    pathTypeLabel.setIcon(JIPipe.RESOURCES.getIcon16("actions/circle-question.png"));
                }
            } catch (Exception e) {
                pathParentTextField.setText(ERROR_PLACEHOLDER_TEXT);
                pathTypeLabel.setText(ERROR_PLACEHOLDER_TEXT);
            }
        });
    }
}
