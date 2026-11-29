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

package org.hkijena.jipipe.desktop.app.settings;

import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.api.JIPipeProgressInfo;
import org.hkijena.jipipe.api.compartments.algorithms.JIPipeProjectCompartment;
import org.hkijena.jipipe.api.compartments.algorithms.JIPipeProjectCompartmentOutput;
import org.hkijena.jipipe.api.data.JIPipeDataTable;
import org.hkijena.jipipe.api.environments.JIPipeArtifactEnvironment;
import org.hkijena.jipipe.api.grouping.parameters.GraphNodeParameterReferenceGroupCollection;
import org.hkijena.jipipe.api.metadata.JIPipeAuthorMetadata;
import org.hkijena.jipipe.api.nodes.JIPipeAlgorithm;
import org.hkijena.jipipe.api.nodes.JIPipeGraphNode;
import org.hkijena.jipipe.api.parameters.JIPipeParameterAccess;
import org.hkijena.jipipe.api.parameters.JIPipeParameterCollection;
import org.hkijena.jipipe.api.parameters.JIPipeParameterTree;
import org.hkijena.jipipe.api.project.JIPipeProjectRunSetsConfiguration;
import org.hkijena.jipipe.api.project.JIPipeProjectMetadata;
import org.hkijena.jipipe.desktop.app.ai.assistant.JIPipeDesktopAIAssistantPanel;
import org.hkijena.jipipe.plugins.ai.AIApplicationSettings;
import org.scijava.Disposable;
import org.hkijena.jipipe.api.project.JIPipeProjectUserPaths;
import org.hkijena.jipipe.api.run.JIPipeProjectRunSet;
import org.hkijena.jipipe.api.run.JIPipeQueuedRunnableExecutor;
import org.hkijena.jipipe.api.run.JIPipeRunnable;
import org.hkijena.jipipe.api.settings.JIPipeProjectSettingsSheet;
import org.hkijena.jipipe.api.settings.SettingsScope;
import org.hkijena.jipipe.desktop.JIPipeDesktop;
import org.hkijena.jipipe.desktop.app.JIPipeDesktopProjectWorkbench;
import org.hkijena.jipipe.desktop.app.JIPipeDesktopProjectWorkbenchPanel;
import org.hkijena.jipipe.desktop.app.bookmarks.JIPipeDesktopBookmarkListPanel;
import org.hkijena.jipipe.desktop.app.cache.JIPipeDesktopMultiAlgorithmCacheBrowserUI;
import org.hkijena.jipipe.desktop.app.grapheditor.commons.JIPipeDesktopGraphEditorLogPanel;
import org.hkijena.jipipe.desktop.app.grapheditor.commons.JIPipeDesktopGraphEditorUI;
import org.hkijena.jipipe.desktop.app.grapheditor.commons.properties.JIPipeDesktopGraphEditorErrorPanel;
import org.hkijena.jipipe.desktop.app.parameterreference.JIPipeDesktopGraphNodeParameterReferenceGroupCollectionEditorUI;
import org.hkijena.jipipe.desktop.app.settings.project.JIPipeDesktopMergedProjectSettings;
import org.hkijena.jipipe.desktop.app.settings.project.JIPipeDesktopProjectOverviewRunManager;
import org.hkijena.jipipe.desktop.commons.components.icons.SolidColorIcon;
import org.hkijena.jipipe.desktop.commons.components.markup.JIPipeDesktopHTMLEditor;
import org.hkijena.jipipe.desktop.commons.components.markup.JIPipeDesktopHTMLEditorKit;
import org.hkijena.jipipe.desktop.commons.components.markup.JIPipeDesktopMarkdownReader;
import org.hkijena.jipipe.desktop.commons.components.panels.JIPipeDesktopFormHelpPanel;
import org.hkijena.jipipe.desktop.commons.components.panels.JIPipeDesktopCard;
import org.hkijena.jipipe.desktop.commons.components.panels.JIPipeDesktopCardGrid;
import org.hkijena.jipipe.desktop.commons.components.panels.JIPipeDesktopFormPanel;
import org.hkijena.jipipe.desktop.commons.components.parameters.JIPipeDesktopDynamicParameterEditorDialog;
import org.hkijena.jipipe.desktop.commons.components.parameters.JIPipeDesktopParameterFormPanel;
import org.hkijena.jipipe.desktop.commons.components.project.ArtifactUpgrade;
import org.hkijena.jipipe.desktop.commons.components.project.ArtifactUpgradeUtils;
import org.hkijena.jipipe.desktop.commons.components.toolbar.JIPipeDesktopToolBar;
import org.hkijena.jipipe.desktop.commons.components.toolbar.JIPipeDesktopToolBarAction;
import org.hkijena.jipipe.desktop.commons.dialogs.Button;
import org.hkijena.jipipe.desktop.commons.dialogs.JIPipeDesktopDialogs;
import org.hkijena.jipipe.plugins.parameters.api.optional.JIPipeOptionalParameter;
import org.hkijena.jipipe.plugins.parameters.library.markup.HTMLText;
import org.hkijena.jipipe.plugins.parameters.library.markup.MarkdownText;
import org.hkijena.jipipe.plugins.settings.application.JIPipeFileChooserApplicationSettings;
import org.hkijena.jipipe.utils.*;
import org.hkijena.jipipe.utils.ui.JIPipeDesktopDockPanel;
import org.hkijena.jipipe.utils.ui.RoundedLineBorder;

import javax.swing.*;
import java.awt.*;
import java.awt.datatransfer.Clipboard;
import java.awt.datatransfer.StringSelection;
import java.nio.file.Path;
import java.util.*;
import java.util.List;

import static org.hkijena.jipipe.desktop.commons.components.toolbar.JIPipeDesktopToolBarSolver.Tier;

import static org.hkijena.jipipe.desktop.app.grapheditor.flavors.pipeline.JIPipeDesktopPipelineGraphEditorUI.DOCK_NODE_CONTEXT_HELP;

/**
 * UI that gives an overview of a pipeline (shows parameters, etc.)
 */
public class JIPipeDesktopProjectOverviewUI extends JIPipeDesktopProjectWorkbenchPanel implements JIPipeRunnable.FinishedEventListener, JIPipeRunnable.InterruptedEventListener, JIPipeProjectRunSetsConfiguration.RunSetsModifiedEventListener, Disposable {

    /**
     * The AI assistant panel, held so {@link #dispose()} can release this
     * overview's AI session listener with the tab (the panel's update sink is
     * registered on the workbench's shared ACP runtime, which outlives
     * individual tabs).
     */
    private JIPipeDesktopAIAssistantPanel aiAssistantPanel;
    /** Whether {@link #dispose()} already ran (it is idempotent). */
    private boolean disposed;
    /**
     * Refreshes this overview when the project metadata changes outside this
     * panel's own edit dialogs (feature #1416): the automation layer's
     * set_project_metadata, the auto-save author merge, or a commit through the
     * project settings sheet (reflection parameter access). A named object so
     * {@link #dispose()} can unsubscribe both emitters.
     */
    private final ProjectMetadataReloadListener metadataReloadListener = new ProjectMetadataReloadListener();

    private final JIPipeDesktopFormPanel centerPanel;
    private final JTextPane descriptionReader;
    private final JTextPane summaryReader;

    private final JPanel runtimePartitionsPanel;
    private final JIPipeDesktopRunSetsListEditor runSetsEditor;
    private final JIPipeDesktopParameterFormPanel userParametersPanel;
    private final JIPipeDesktopMultiAlgorithmCacheBrowserUI resultsPanel;
    private final JIPipeDesktopToolBar userParametersToolBar = new JIPipeDesktopToolBar();
    private final JIPipeDesktopDockPanel dockPanel = new JIPipeDesktopDockPanel();
    private JTextField licenseInfo;
    private JTextField projectName;
    private JTextField projectStats;
    private JPanel projectAuthors;
    private JPanel headerPanel;
    private JButton openWebsiteButton;
    private JButton copyCitationButton;
    private JButton copyDependencyCitationsButton;
    private JButton showAcknowledgedAuthorsButton;

    /**
     * Creates a new instance
     *
     * @param workbench The workbench UI
     */
    public JIPipeDesktopProjectOverviewUI(JIPipeDesktopProjectWorkbench workbench) {
        super(workbench);

        // Run sets
        runSetsEditor = new JIPipeDesktopRunSetsListEditor(workbench);
        workbench.getProject().getRunSetsConfiguration().getModifiedEventEmitter().subscribe(this);
        // Project metadata changes (feature #1416)
        getProject().getMetadata().getMetadataChangedEventEmitter().subscribe(metadataReloadListener);
        getProject().getMetadata().getParameterChangedEventEmitter().subscribe(metadataReloadListener);

        // Description
        descriptionReader = new JTextPane();
        descriptionReader.setContentType("text/html");
        descriptionReader.setEditorKit(new JIPipeDesktopHTMLEditorKit());
        descriptionReader.setEditable(false);
        UIUtils.registerHyperlinkHandler(descriptionReader);

        // Summary (feature #1416: same pattern as the description reader)
        summaryReader = new JTextPane();
        summaryReader.setContentType("text/html");
        summaryReader.setEditorKit(new JIPipeDesktopHTMLEditorKit());
        summaryReader.setEditable(false);
        UIUtils.registerHyperlinkHandler(summaryReader);

        // Center panel
        centerPanel = new JIPipeDesktopFormPanel(JIPipeDesktopFormPanel.WITH_SCROLLING);
        resultsPanel = new JIPipeDesktopMultiAlgorithmCacheBrowserUI(getDesktopProjectWorkbench());
        userParametersPanel = new JIPipeDesktopParameterFormPanel(getDesktopWorkbench(),
                new JIPipeDesktopMergedProjectSettings(getProject()),
                MarkdownText.fromPluginResource("documentation/project-user-parameters.md"),
                JIPipeDesktopParameterFormPanel.WITH_SEARCH_BAR | JIPipeDesktopParameterFormPanel.WITH_SCROLLING | JIPipeDesktopParameterFormPanel.WITH_DOCUMENTATION | JIPipeDesktopParameterFormPanel.DOCUMENTATION_EXTERNAL);
        runtimePartitionsPanel = new JPanel(new BorderLayout());

        initialize();
        refreshAll();

        JIPipeQueuedRunnableExecutor.getInstance().getFinishedEventEmitter().subscribe(this);
        JIPipeQueuedRunnableExecutor.getInstance().getInterruptedEventEmitter().subscribe(this);
    }

    /**
     * Releases this overview's subscriptions and the AI panel (which detaches
     * its session-listener from the workbench's shared ACP runtime). Called by
     * the tab pane's teardown and by {@code forceCloseTab}; idempotent.
     */
    @Override
    public void dispose() {
        if (disposed) {
            return;
        }
        disposed = true;
        getProject().getMetadata().getMetadataChangedEventEmitter().unsubscribe(metadataReloadListener);
        getProject().getMetadata().getParameterChangedEventEmitter().unsubscribe(metadataReloadListener);
        if (aiAssistantPanel != null) {
            aiAssistantPanel.dispose();
            aiAssistantPanel = null;
        }
        JIPipeQueuedRunnableExecutor.getInstance().getFinishedEventEmitter().unsubscribe(this);
        JIPipeQueuedRunnableExecutor.getInstance().getInterruptedEventEmitter().unsubscribe(this);
    }

    /**
     * The metadata reload listener of this overview (feature #1416): refreshes
     * the whole panel when the project metadata changes outside this panel's
     * own edit dialogs. Runs on the emitter's thread; the refresh hops to the
     * EDT.
     */
    private class ProjectMetadataReloadListener implements JIPipeProjectMetadata.MetadataChangedEventListener,
            JIPipeParameterCollection.ParameterChangedEventListener {
        @Override
        public void onMetadataChanged(JIPipeProjectMetadata.MetadataChangedEvent event) {
            SwingUtilities.invokeLater(JIPipeDesktopProjectOverviewUI.this::refreshAll);
        }

        @Override
        public void onParameterChanged(JIPipeParameterCollection.ParameterChangedEvent event) {
            SwingUtilities.invokeLater(JIPipeDesktopProjectOverviewUI.this::refreshAll);
        }
    }

    public JIPipeDesktopDockPanel getDockPanel() {
        return dockPanel;
    }

    /**
     * @return the AI assistant panel, or null when AI was disabled at build
     * time
     */
    public JIPipeDesktopAIAssistantPanel getAiAssistantPanel() {
        return aiAssistantPanel;
    }

    private void refreshAll() {
        refreshCenterPanel();
        refreshHeaderText();
        refreshTechnicalInfo();
        refreshHeaderButtons();
        refreshParameters();
    }

    private void refreshParameters() {
        userParametersPanel.reloadForm();
        if (userParametersPanel.getParameterTree().getParameters().isEmpty()) {
            userParametersPanel.clear();
            userParametersPanel.addWideToForm(UIUtils.createInfoLabel("This project has no parameters",
                    "Use the options above to add or link parameters into this panel."));
            userParametersPanel.addVerticalGlue();
        }
    }

    private void refreshHeaderText() {
        projectName.setText(StringUtils.orElse(getProject().getMetadata().getName(), "Unnamed project"));
        projectAuthors.removeAll();
        if (getProject().getMetadata().getAuthors().isEmpty()) {
            JButton authorButton = new JButton("No authors", JIPipe.RESOURCES.getIcon16("actions/im-invisible-user.png"));
            authorButton.setToolTipText("Click to edit the authors");
            authorButton.addActionListener(e -> {
                editProjectMetadata();
            });
            authorButton.setOpaque(false);
            authorButton.setBorder(BorderFactory.createEmptyBorder(4, 4, 4, 4));
            authorButton.setBackground(new Color(0, 0, 0, 0));
            projectAuthors.add(authorButton);
        } else {
            for (JIPipeAuthorMetadata author : getProject().getMetadata().getAuthors()) {
                JButton authorButton = new JButton(author.toString(), JIPipe.RESOURCES.getIcon16("actions/im-user.png"));
                authorButton.setToolTipText("Click to show more information");
                authorButton.addActionListener(e -> {
                    JIPipeAuthorMetadata.openAuthorInfoWindow(getDesktopWorkbench().getWindow(), getProject().getMetadata().getAuthors(), author);
                });
                authorButton.setOpaque(false);
                authorButton.setBorder(BorderFactory.createEmptyBorder(4, 4, 4, 4));
                authorButton.setBackground(new Color(0, 0, 0, 0));
                projectAuthors.add(authorButton);
            }
        }
        projectAuthors.revalidate();
        projectAuthors.repaint();
    }


    private void refreshHeaderButtons() {
        if (!StringUtils.isNullOrEmpty(getProject().getMetadata().getWebsite())) {
            openWebsiteButton.setToolTipText(getProject().getMetadata().getWebsite());
            openWebsiteButton.setVisible(true);
        } else {
            openWebsiteButton.setVisible(false);
        }
        if (!StringUtils.isNullOrEmpty(getProject().getMetadata().getCitation())) {
            copyCitationButton.setToolTipText(getProject().getMetadata().getCitation());
            copyCitationButton.setVisible(true);
        } else {
            copyCitationButton.setVisible(false);
        }
        if (getProject().getMetadata().getDependencyCitations().isEmpty()) {
            copyDependencyCitationsButton.setVisible(false);
        } else {
            StringBuilder stringBuilder = new StringBuilder();
            for (String dependencyCitation : getProject().getMetadata().getDependencyCitations()) {
                stringBuilder.append(dependencyCitation).append("\n\n");
            }
            copyDependencyCitationsButton.setToolTipText(stringBuilder.toString());
            copyDependencyCitationsButton.setVisible(true);
        }
        showAcknowledgedAuthorsButton.setVisible(!getProject().getMetadata().getAcknowledgements().isEmpty());
    }

    private void refreshTechnicalInfo() {
        licenseInfo.setText(StringUtils.orElse(getProject().getMetadata().getLicense(), "No license"));
        projectStats.setText(StringUtils.formatPluralS(getProject().getGraph().getNodeCount(), "node") + " in " + StringUtils.formatPluralS(getProject().getCompartments().size(), "compartment"));
    }

    private void refreshCenterPanel() {
        centerPanel.clear();

        JIPipeDesktopCardGrid tipsGrid = new JIPipeDesktopCardGrid();
        tipsGrid.setMinCardWidth(260);

        // Summary (feature #1416: above the description, the same card pattern)
        if (!StringUtils.isNullOrEmpty(getProject().getMetadata().getSummary().toPlainText())) {
            addPanelToCenterPanel(JIPipe.RESOURCES.getIcon32("actions/document-properties.png"), "Summary", summaryReader,
                    UIUtils.makeButtonTransparent(UIUtils.createButton("", JIPipe.RESOURCES.getIcon16("actions/edit.png"), this::editProjectSummary)));
            summaryReader.setText(getProject().getMetadata().getSummary().getHtml());
        } else {
            addToTipsPanel(tipsGrid, "Write a summary", "Write a short summary of what the workflow does. A summary is required for the FAIR check.",
                    UIUtils.makeButtonTransparent(UIUtils.createButton("Edit metadata", JIPipe.RESOURCES.getIcon16("actions/edit.png"), this::editProjectSummary)));
        }

        if (!StringUtils.isNullOrEmpty(getProject().getMetadata().getDescription().toPlainText())) {
            addPanelToCenterPanel(JIPipe.RESOURCES.getIcon32("status/messagebox_info.png"), "Description", descriptionReader, UIUtils.makeButtonTransparent(UIUtils.createButton("", JIPipe.RESOURCES.getIcon16("actions/edit.png"), this::editProjectDescription)));
            descriptionReader.setText(getProject().getMetadata().getDescription().getHtml());
        } else {
            addToTipsPanel(tipsGrid, "Write a description", "Write a workflow description to help people who are unfamiliar with your pipeline.",
                    UIUtils.makeButtonTransparent(UIUtils.createButton("Edit metadata", JIPipe.RESOURCES.getIcon16("actions/edit.png"), this::editProjectDescription)));
        }

        if (StringUtils.isNullOrEmpty(getProject().getMetadata().getLicense())) {
            createLicenseTip(tipsGrid);
        }

        createRunSetsPanel();
        createRunCompartmentsPanel();
        createCompartmentsPanel();

        createCompartmentsTipIfNeeded(tipsGrid);
        createCompartmentsOutputTipIfNeeded(tipsGrid);
        createArtifactUpgradeTipsIfNeeded(tipsGrid);

        // Handle the tips grid: the page's own scroll takes over (the old
        // nested scroll pane with its hardcoded minimum size is gone).
        if (tipsGrid.getComponentCount() > 0) {
            centerPanel.addWideToForm(tipsGrid);
        }
        centerPanel.addVerticalGlue();

    }

    private void editProjectDescription() {
        JIPipeDesktopHTMLEditor editor = new JIPipeDesktopHTMLEditor(getDesktopProjectWorkbench(), JIPipeDesktopHTMLEditor.Mode.Full, JIPipeDesktopHTMLEditor.WITH_SCROLL_BAR);
        editor.setText(getProject().getMetadata().getDescription().getHtml());
        Optional<Button> result = JIPipeDesktopDialogs.builder(this, "Edit project description")
                .content(editor)
                .buttons(Button.OK, Button.CANCEL)
                .size(800, 600)
                .show();
        if (result.orElse(null) == Button.OK) {
            getProject().getMetadata().setDescription(new HTMLText(editor.getHTML()));
            // The close guard keys off this flag - without it the edit is lost
            // silently when the window closes (review of feature #1416)
            getDesktopProjectWorkbench().setProjectModified(true);
            refreshCenterPanel();
        }
    }

    /**
     * Edits the project summary (feature #1416): the same dialog flow as
     * {@link #editProjectDescription()}.
     */
    private void editProjectSummary() {
        JIPipeDesktopHTMLEditor editor = new JIPipeDesktopHTMLEditor(getDesktopProjectWorkbench(), JIPipeDesktopHTMLEditor.Mode.Full, JIPipeDesktopHTMLEditor.WITH_SCROLL_BAR);
        editor.setText(getProject().getMetadata().getSummary().getHtml());
        Optional<Button> result = JIPipeDesktopDialogs.builder(this, "Edit project summary")
                .content(editor)
                .buttons(Button.OK, Button.CANCEL)
                .size(800, 600)
                .show();
        if (result.orElse(null) == Button.OK) {
            getProject().getMetadata().setSummary(new HTMLText(editor.getHTML()));
            // The close guard keys off this flag - without it the edit is lost
            // silently when the window closes (review of feature #1416)
            getDesktopProjectWorkbench().setProjectModified(true);
            refreshCenterPanel();
        }
    }

    private void createArtifactUpgradeTipsIfNeeded(JIPipeDesktopCardGrid tipsGrid) {
        // Collect all environments
        List<JIPipeArtifactEnvironment> environments = new ArrayList<>();
        for (JIPipeProjectSettingsSheet settingsSheet : getProject().getSettingsSheets().values()) {
            JIPipeParameterTree parameterTree = new JIPipeParameterTree(settingsSheet);
            for (JIPipeParameterAccess access : parameterTree.getParameters().values()) {
                Object o = access.get(Object.class);
                if (o instanceof JIPipeOptionalParameter) {
                    if (((JIPipeOptionalParameter<?>) o).isEnabled() && ((JIPipeOptionalParameter<?>) o).getContent() instanceof JIPipeArtifactEnvironment) {
                        environments.add((JIPipeArtifactEnvironment) ((JIPipeOptionalParameter<?>) o).getContent());
                    }
                } else if (o instanceof JIPipeArtifactEnvironment) {
                    environments.add((JIPipeArtifactEnvironment) o);
                }
            }
        }
        List<ArtifactUpgrade> upgrades = new ArrayList<>();
        for (JIPipeArtifactEnvironment environment : environments) {
            upgrades.addAll(ArtifactUpgradeUtils.findAvailableUpgrades(environment));
        }

        if (!upgrades.isEmpty()) {
            addToTipsPanel(tipsGrid, "Update third-party artifacts", "Your project has some non-optimal configurations regarding " + StringUtils.formatPluralS(upgrades.size(), "third-party artifact") +
                            ". Alternatives were detected that may allow to utilize your hardware better or contain important bugfixes.",
                    UIUtils.makeButtonTransparent(UIUtils.createButton("Review updates", JIPipe.RESOURCES.getIcon16("actions/list-check.png"), () -> upgradeArtifacts(upgrades))));
        }
    }

    private void upgradeArtifacts(List<ArtifactUpgrade> upgrades) {
        ArtifactUpgradeUtils.showUpgradeDialog(getDesktopWorkbench(), upgrades);
        refreshCenterPanel();
    }

    @Override
    public void onRunSetsModified(JIPipeProjectRunSetsConfiguration.RunSetsModifiedEvent event) {
        refreshCenterPanel();
    }

    private void createRunSetsPanel() {
        if (!getProject().getRunSetsConfiguration().getRunSets().isEmpty()) {
            JPanel listPanel = UIUtils.boxVertical();
            for (JIPipeProjectRunSet runSet : getProject().getRunSetsConfiguration().getRunSets()) {
                JPanel outputPanel = new JPanel(new BorderLayout(16, 0));
                outputPanel.setBorder(BorderFactory.createCompoundBorder(
                        BorderFactory.createEmptyBorder(4, 4, 4, 4),
                        new RoundedLineBorder(UIUtils.getControlBorderColor(), 1, 4)
                ));
                Color color = null;
                if (runSet.getColor().isEnabled()) {
                    color = runSet.getColor().getContent();
                }
                outputPanel.add(new JLabel(new SolidColorIcon(8, 32, color != null ? color : UIManager.getColor("Panel.background"), UIUtils.getControlBorderColor())), BorderLayout.WEST);
                outputPanel.add(new JLabel(runSet.getDisplayName(), JIPipe.RESOURCES.getIcon16("actions/debug-run.png"), JLabel.LEFT), BorderLayout.CENTER);

                JButton runButton = new JButton("Run", JIPipe.RESOURCES.getIcon16("actions/run-play.png"));
                JPopupMenu runMenu = UIUtils.addPopupMenuToButton(runButton);
                runMenu.add(UIUtils.createMenuItem("Update cache (default)", "Runs the output and stores the results in the memory cache", JIPipe.RESOURCES.getIcon16("actions/update-cache.png"), () -> {
                    doUpdateCache(runSet, false);
                }));
                runMenu.add(UIUtils.createMenuItem("Cache intermediate results", "Runs the output and stores the results and intermediate" +
                        " results in the memory cache (memory-intensive for large workflows!)", JIPipe.RESOURCES.getIcon16("actions/cache-intermediate-results.png"), () -> {
                    doUpdateCache(runSet, true);
                }));
                runMenu.addSeparator();
                runMenu.add(UIUtils.createMenuItem("Run (no cache)", "Runs the output without caching any results in memory", JIPipe.RESOURCES.getIcon16("actions/play.png"), () -> {
                    doRun(runSet);
                }));

                outputPanel.add(UIUtils.boxHorizontal(
                        UIUtils.createButton("Help", JIPipe.RESOURCES.getIcon16("actions/help.png"), () -> {
                            dockPanel.activatePanel(DOCK_NODE_CONTEXT_HELP, true);
                            JIPipeDesktopFormHelpPanel helpPanel = dockPanel.getPanelComponent(DOCK_NODE_CONTEXT_HELP, JIPipeDesktopFormHelpPanel.class);
                            if (!StringUtils.isNullOrEmpty(runSet.getDescription().toPlainText())) {
                                helpPanel.showContent(new MarkdownText("# " + runSet.getDisplayName() + "\n\n" + runSet.getDescription().getBody()));
                            } else {
                                helpPanel.showContent(new MarkdownText("# " + runSet.getDisplayName() + "\n\n*No description provided*"));
                            }
                        }),
                        UIUtils.createButton("Show results", JIPipe.RESOURCES.getIcon16("actions/update-cache.png"), () -> {
                            doShowResults(runSet);
                        }),
                        runButton
                ), BorderLayout.EAST);

                listPanel.add(outputPanel);
            }
            addPanelToCenterPanel(JIPipe.RESOURCES.getIcon32("actions/run-play.png"), "Run predefined node sets", listPanel);
        }
    }

    private void doRun(JIPipeProjectRunSet runSet) {
        List<JIPipeAlgorithm> nodes = JIPipeUtils.filterAlgorithmsList(runSet.resolveNodes(getProject()));
        if (nodes.isEmpty()) {
            JIPipeDesktopDialogs.message(this, "Run set", "Unable to run the set '" + runSet.getDisplayName() + "'. No nodes found.");
            return;
        }
        doRun(nodes);
    }

    private void doShowResults(JIPipeProjectRunSet runSet) {
        List<JIPipeAlgorithm> nodes = JIPipeUtils.filterAlgorithmsList(runSet.resolveNodes(getProject()));
        if (nodes.isEmpty()) {
            JIPipeDesktopDialogs.message(this, "Run set", "Unable to run the set '" + runSet.getDisplayName() + "'. No nodes found.");
            return;
        }

        List<JIPipeAlgorithm> nodesToDo = new ArrayList<>();
        for (JIPipeAlgorithm node : nodes) {
            Map<String, JIPipeDataTable> cachedData = getProject().getCache().query(node, node.getUUIDInParentGraph(), JIPipeProgressInfo.SILENT);
            if (cachedData == null || cachedData.isEmpty()) {
                nodesToDo.add(node);
            }
        }

        if (nodesToDo.isEmpty()) {
            showResults(nodes);
        } else {
            JComboBox<String> options = new JComboBox<>(new String[]{"Update cache (default)", "Cache intermediate results"});
            JIPipeDesktopFormPanel formPanel = new JIPipeDesktopFormPanel(JIPipeDesktopFormPanel.NONE);
            formPanel.addWideToForm(new JLabel("<html>" +
                    "There are missing cached results.<br/>" +
                    "Do you want to run the pipeline to generate them?" +
                    "</html>"));
            formPanel.addToForm(options, new JLabel("Operation"));

            Optional<Button> confirmed = JIPipeDesktopDialogs.builder(this,
                            "Show results")
                    .content(formPanel)
                    .buttons(Button.YES, Button.NO)
                    .cancelable(false)
                    .show();
            if (confirmed.orElse(null) == Button.YES) {
                doUpdateCache(nodesToDo, Objects.equals(options.getSelectedItem(), "Cache intermediate results"));
            }
        }

    }

    private void doUpdateCache(JIPipeProjectRunSet runSet, boolean intermediateResults) {
        List<JIPipeAlgorithm> nodes = JIPipeUtils.filterAlgorithmsList(runSet.resolveNodes(getProject()));
        if (nodes.isEmpty()) {
            JIPipeDesktopDialogs.message(this, "Run set", "Unable to run the set '" + runSet.getDisplayName() + "'. No nodes found.");
            return;
        }
        doUpdateCache(nodes, intermediateResults);
    }

    private void createRunCompartmentsPanel() {
        if (!getProject().getMetadata().isShowCompartmentsRunPanelInOverview()) {
            return;
        }
        List<JIPipeProjectCompartmentOutput> outputList = new ArrayList<>();
        for (JIPipeGraphNode graphNode : getProject().getCompartmentGraph().traverse()) {
            if (graphNode instanceof JIPipeProjectCompartment) {
                if (((JIPipeProjectCompartment) graphNode).isShowInProjectOverview()) {
                    for (JIPipeProjectCompartmentOutput output : ((JIPipeProjectCompartment) graphNode).getOutputNodes().values()) {
                        if (output.isShowInProjectOverview()) {
                            outputList.add(output);
                        }
                    }
                }
            }
        }
        if (!outputList.isEmpty()) {
            JPanel listPanel = UIUtils.boxVertical();

            for (JIPipeProjectCompartmentOutput output : outputList) {
                JPanel outputPanel = new JPanel(new BorderLayout(16, 0));
                outputPanel.setBorder(BorderFactory.createCompoundBorder(
                        BorderFactory.createEmptyBorder(4, 4, 4, 4),
                        new RoundedLineBorder(UIUtils.getControlBorderColor(), 1, 4)
                ));
                Color color = null;
                if (output.getProjectCompartment().getProjectOverviewColor().isEnabled()) {
                    color = output.getProjectCompartment().getProjectOverviewColor().getContent();
                }
                if (output.getProjectOverviewColor().isEnabled()) {
                    color = output.getProjectOverviewColor().getContent();
                }
                outputPanel.add(new JLabel(new SolidColorIcon(8, 32, color != null ? color : UIManager.getColor("Panel.background"), UIUtils.getControlBorderColor())), BorderLayout.WEST);
                outputPanel.add(new JLabel(output.getDisplayName(), JIPipe.RESOURCES.getIcon16("actions/graph-compartment.png"), JLabel.LEFT), BorderLayout.CENTER);

                JButton runButton = new JButton("Run", JIPipe.RESOURCES.getIcon16("actions/run-play.png"));
                JPopupMenu runMenu = UIUtils.addPopupMenuToButton(runButton);
                runMenu.add(UIUtils.createMenuItem("Update cache (default)", "Runs the output and stores the results in the memory cache", JIPipe.RESOURCES.getIcon16("actions/update-cache.png"), () -> {
                    doUpdateCache(Collections.singletonList(output), false);
                }));
                runMenu.add(UIUtils.createMenuItem("Cache intermediate results", "Runs the output and stores the results and intermediate" +
                        " results in the memory cache (memory-intensive for large workflows!)", JIPipe.RESOURCES.getIcon16("actions/cache-intermediate-results.png"), () -> {
                    doUpdateCache(Collections.singletonList(output), true);
                }));
                runMenu.addSeparator();
                runMenu.add(UIUtils.createMenuItem("Run (no cache)", "Runs the output without caching any results in memory", JIPipe.RESOURCES.getIcon16("actions/play.png"), () -> {
                    doRun(Collections.singletonList(output));
                }));

                outputPanel.add(UIUtils.boxHorizontal(
                        UIUtils.createButton("Go to", JIPipe.RESOURCES.getIcon16("actions/go-jump.png"), () -> {
                            getDesktopProjectWorkbench().getOrOpenPipelineEditorTab(output.getProjectCompartment(), true);
                        }),
                        Box.createHorizontalStrut(16),
                        UIUtils.createButton("Help", JIPipe.RESOURCES.getIcon16("actions/help.png"), () -> {
                            dockPanel.activatePanel(DOCK_NODE_CONTEXT_HELP, true);
                            JIPipeDesktopFormHelpPanel helpPanel = dockPanel.getPanelComponent(DOCK_NODE_CONTEXT_HELP, JIPipeDesktopFormHelpPanel.class);
                            if (!StringUtils.isNullOrEmpty(output.getProjectCompartment().getCustomDescription().toPlainText().trim()) || !StringUtils.isNullOrEmpty(output.getCustomDescription().toPlainText().trim())) {
                                helpPanel.showContent(new MarkdownText("# " + output.getDisplayName() + "\n\n" + output.getProjectCompartment().getCustomDescription().getBody() + "\n\n" + output.getCustomDescription().getBody()));
                            } else {
                                helpPanel.showContent(new MarkdownText("# " + output.getDisplayName() + "\n\n*No description provided*"));
                            }

                        }),
                        UIUtils.createButton("Show results", JIPipe.RESOURCES.getIcon16("actions/update-cache.png"), () -> {
                            doShowResults(output);
                        }),
                        runButton
                ), BorderLayout.EAST);

                listPanel.add(outputPanel);
            }

            addPanelToCenterPanel(JIPipe.RESOURCES.getIcon32("actions/run-play.png"), "Run compartment", listPanel);
        }
    }

    private void createCompartmentsPanel() {
        if (!getProject().getMetadata().isShowCompartmentsInOverview()) {
            return;
        }

        if (!getProject().getCompartments().isEmpty()) {
            JPanel listPanel = UIUtils.boxVertical();

            for (JIPipeProjectCompartment compartment : getProject().getCompartments().values()) {
                JPanel compartmentPanel = new JPanel(new BorderLayout(16, 0));
                compartmentPanel.setBorder(BorderFactory.createCompoundBorder(
                        BorderFactory.createEmptyBorder(4, 4, 4, 4),
                        new RoundedLineBorder(UIUtils.getControlBorderColor(), 1, 4)
                ));
                Color color = null;
                if (compartment.getProjectOverviewColor().isEnabled()) {
                    color = compartment.getProjectOverviewColor().getContent();
                }
                compartmentPanel.add(new JLabel(new SolidColorIcon(8, 32, color != null ? color : UIManager.getColor("Panel.background"), UIUtils.getControlBorderColor())), BorderLayout.WEST);
                compartmentPanel.add(new JLabel(compartment.getName(), JIPipe.RESOURCES.getIcon16("actions/graph-compartment.png"), JLabel.LEFT), BorderLayout.CENTER);

                compartmentPanel.add(UIUtils.boxHorizontal(
                        UIUtils.createButton("Go to", JIPipe.RESOURCES.getIcon16("actions/go-jump.png"), () -> {
                            getDesktopProjectWorkbench().getOrOpenPipelineEditorTab(compartment, true);
                        }),
                        UIUtils.createButton("Help", JIPipe.RESOURCES.getIcon16("actions/help.png"), () -> {
                            dockPanel.activatePanel(DOCK_NODE_CONTEXT_HELP, true);
                            JIPipeDesktopFormHelpPanel helpPanel = dockPanel.getPanelComponent(DOCK_NODE_CONTEXT_HELP, JIPipeDesktopFormHelpPanel.class);
                            if (!StringUtils.isNullOrEmpty(compartment.getCustomDescription().toPlainText().trim())) {
                                helpPanel.showContent(new MarkdownText("# " + compartment.getName() + "\n\n" + compartment.getCustomDescription().getBody()));
                            } else {
                                helpPanel.showContent(new MarkdownText("# " + compartment.getName() + "\n\n*No description provided*"));
                            }

                        })
                ), BorderLayout.EAST);

                listPanel.add(compartmentPanel);
            }

            addPanelToCenterPanel(JIPipe.RESOURCES.getIcon32("actions/graph-compartments.png"), "Compartments", listPanel);
        }
    }

    private void doRun(List<JIPipeAlgorithm> nodes) {
        JIPipeDesktopProjectOverviewRunManager runManager = new JIPipeDesktopProjectOverviewRunManager(getProject(),
                dockPanel,
                this,
                nodes,
                true);
        runManager.run(false, false, false, false);
    }

    private void doShowResults(JIPipeProjectCompartmentOutput output) {
        Map<String, JIPipeDataTable> cachedData = getProject().getCache().query(output, output.getUUIDInParentGraph(), JIPipeProgressInfo.SILENT);
        if (cachedData == null || cachedData.isEmpty()) {

            JComboBox<String> options = new JComboBox<>(new String[]{"Update cache (default)", "Cache intermediate results"});
            JIPipeDesktopFormPanel formPanel = new JIPipeDesktopFormPanel(JIPipeDesktopFormPanel.NONE);
            formPanel.addWideToForm(new JLabel("<html>" +
                    "The output " + output.getDisplayName() + " currently has no cached results.<br/>" +
                    "Do you want to run the pipeline to generate them?" +
                    "</html>"));
            formPanel.addToForm(options, new JLabel("Operation"));

            Optional<Button> confirmed = JIPipeDesktopDialogs.builder(this,
                            "Show results")
                    .content(formPanel)
                    .buttons(Button.YES, Button.NO)
                    .cancelable(false)
                    .show();
            if (confirmed.orElse(null) == Button.YES) {
                doUpdateCache(Collections.singletonList(output), Objects.equals(options.getSelectedItem(), "Cache intermediate results"));
            }
        } else {
            showResults(Collections.singletonList(output));
        }
    }

    public void showResults(List<JIPipeAlgorithm> nodes) {
        resultsPanel.setDisplayedAlgorithms(nodes);
        dockPanel.activatePanel("RESULTS", true);
    }

    private void doUpdateCache(List<JIPipeAlgorithm> output, boolean intermediateResults) {
        JIPipeDesktopProjectOverviewRunManager runManager = new JIPipeDesktopProjectOverviewRunManager(getProject(),
                dockPanel,
                this,
                output,
                true);
        runManager.run(true, false, intermediateResults, false);
    }

    @Override
    public void onRunnableFinished(JIPipeRunnable.FinishedEvent event) {

    }

    @Override
    public void onRunnableInterrupted(JIPipeRunnable.InterruptedEvent event) {

    }

    private void createCompartmentsOutputTipIfNeeded(JIPipeDesktopCardGrid tipsGrid) {
        int numHits = 0;
        for (JIPipeProjectCompartment compartment : getProject().getCompartments().values()) {
            if (compartment.getOutputNodes().isEmpty()) {
                numHits++;
            }
        }
        if (numHits > 0) {
            addToTipsPanel(tipsGrid, "Let compartments output data", "If you setup at least one output for each compartment, you can pass data to other compartments. " +
                            "Additionally, you will be able to run the outputs from the Compartments view and from here.",
                    UIUtils.makeButtonTransparent(UIUtils.createButton("Show compartments", JIPipe.RESOURCES.getIcon16("actions/graph-compartments.png"), this::openCompartmentsEditor)));
        }
    }

    private void createCompartmentsTipIfNeeded(JIPipeDesktopCardGrid tipsGrid) {
        int nodeCount = getProject().getGraph().getNodeCount();
        int compartmentCount = getProject().getCompartments().size();

        if (nodeCount > 30 && compartmentCount == 1) {
            addToTipsPanel(tipsGrid, "Consider organizing your project", "Use compartments to split your pipeline into smaller units, so it is easier " +
                            "to navigate through your project.",
                    UIUtils.makeButtonTransparent(UIUtils.createButton("Show compartments", JIPipe.RESOURCES.getIcon16("actions/graph-compartments.png"), this::openCompartmentsEditor)));
        }
    }

    private void openCompartmentsEditor() {
        getDesktopProjectWorkbench().getDocumentTabPane().selectSingletonTab(JIPipeDesktopProjectWorkbench.TAB_COMPARTMENT_EDITOR);
    }

    private void createLicenseTip(JIPipeDesktopCardGrid tipsGrid) {
        JButton button = UIUtils.makeButtonTransparent(UIUtils.createButton("Choose a license", JIPipe.RESOURCES.getIcon16("actions/edit.png"), () -> {
        }));
        JPopupMenu popupMenu = UIUtils.addPopupMenuToButton(button);
        for (String license : Arrays.asList(
                "CC-BY-4.0",
                "MIT",
                "Apache-2.0",
                "GPL-3.0",
                "GPL-2.0",
                "LGPL-3.0",
                "LGPL-2.1",
                "AGPL-3.0",
                "BSD-2-Clause",
                "BSD-3-Clause",
                "MPL-2.0",
                "EPL-2.0",
                "Unlicense"
        )) {
            popupMenu.add(UIUtils.createMenuItem(license, "Set the license to " + license, JIPipe.RESOURCES.getIcon16("actions/copyright.png"), () -> {
                getProject().getMetadata().setLicense(license);
                refreshAll();
            }));
        }
        popupMenu.add(UIUtils.createMenuItem("Custom ...", "Enter a custom ID", JIPipe.RESOURCES.getIcon16("actions/edit.png"), () -> {
            // "Set license" was the third argument of the former 3-arg
            // showInputDialog call, i.e. the initial field value (not a title).
            // Preserved verbatim.
            JIPipeDesktopDialogs.inputText(this, "Input", "Please enter a valid license ID:", "Set license")
                    .ifPresent(newLicense -> {
                        getProject().getMetadata().setLicense(newLicense);
                        refreshAll();
                    });
        }));

        popupMenu.addSeparator();
        popupMenu.add(UIUtils.createMenuItem("Learn more ...", "Open https://choosealicense.com/", JIPipe.RESOURCES.getIcon16("actions/web-browser.png"), () -> {
            UIUtils.desktopOpenURL("https://choosealicense.com/", true);
        }));

        addToTipsPanel(tipsGrid, "Make your project reusable", "Set the license of your project (preferably to CC-BY-4.0), " +
                "so others can reuse it.", button);
    }

    /**
     * One tip card: the star icon + bold title in the header, the tip text as
     * the wrapping body, and the call-to-action buttons in the footer. The
     * card sizes itself from its content; the grid decides the columns.
     */
    private void addToTipsPanel(JIPipeDesktopCardGrid tipsGrid, String title, String text, Component... ctaComponents) {
        JIPipeDesktopCard card = new JIPipeDesktopCard();
        card.setHeader(JIPipe.RESOURCES.getIcon32("status/starred.png"), title);
        card.setBodyText(text);
        for (Component component : ctaComponents) {
            card.addFooterComponent(component);
        }
        tipsGrid.addCard(card);
    }

    private void addPanelToCenterPanel(Icon icon, String title, Component center, Component... titleBarComponents) {
        JPanel panel = new JPanel(new BorderLayout());
        panel.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createEmptyBorder(16, 16, 16, 16),
                new RoundedLineBorder(UIUtils.getControlBorderColor(), 1, 4)
        ));

        JLabel titleLabel = new JLabel(title, icon, JLabel.LEFT);
        titleLabel.setBorder(UIUtils.createEmptyBorder(8));
        titleLabel.setFont(titleLabel.getFont().deriveFont(Font.BOLD, ThemeUtils.getCurrentStyle().getFontSizeLarge()));

        JToolBar toolBar = new JToolBar();
        toolBar.setFloatable(false);
        toolBar.add(titleLabel);
        toolBar.add(Box.createHorizontalGlue());
        for (Component titleBarComponent : titleBarComponents) {
            toolBar.add(titleBarComponent);
        }
        toolBar.add(Box.createHorizontalStrut(8));
        toolBar.setBorder(BorderFactory.createMatteBorder(0, 0, 1, 0, UIUtils.getControlBorderColor()));
        toolBar.setBackground(ColorUtils.mix(ThemeUtils.getCurrentStyle().getPrimaryColor(), ColorUtils.scaleHSV(UIManager.getColor("Panel.background"), 1, 1, 0.98f), 0.92));

        panel.add(toolBar, BorderLayout.NORTH);
        panel.add(center, BorderLayout.CENTER);

        centerPanel.addWideToForm(panel);

    }

    private void initialize() {
        setLayout(new BorderLayout());

        initializeRuntimePartitionsPanel();
        initializeUserParametersPanel();
        initializeHeaderPanel();

        userParametersPanel.getScrollPane().setBorder(null);

        JPanel userParametersContainer = new JPanel(new BorderLayout());
        userParametersContainer.add(userParametersToolBar, BorderLayout.NORTH);
        userParametersContainer.add(userParametersPanel, BorderLayout.CENTER);

        dockPanel.addDockPanel("PARAMETERS",
                "Parameters",
                JIPipe.RESOURCES.getIcon24("actions/configure3.png"),
                JIPipeDesktopDockPanel.PanelLocation.TopRight,
                true,
                0,
                userParametersContainer);
        dockPanel.addDockPanel("RESULTS", "Results", JIPipe.RESOURCES.getIcon32("actions/network-server-database.png"),
                JIPipeDesktopDockPanel.PanelLocation.TopRight,
                false,
                0,
                resultsPanel);
        dockPanel.addDockPanel("PARTITIONS",
                "Partitions",
                JIPipe.RESOURCES.getIcon24("actions/runtime-partition.png"),
                JIPipeDesktopDockPanel.PanelLocation.BottomLeft,
                false,
                0,
                runtimePartitionsPanel);
        dockPanel.addDockPanel("RUN_SETS",
                "Run sets",
                JIPipe.RESOURCES.getIcon24("actions/debug-run.png"),
                JIPipeDesktopDockPanel.PanelLocation.BottomLeft,
                false,
                0,
                runSetsEditor);
        dockPanel.addDockPanel("BOOKMARKS",
                "Bookmarks",
                JIPipe.RESOURCES.getIcon24("actions/bookmark.png"),
                JIPipeDesktopDockPanel.PanelLocation.BottomLeft,
                false,
                0,
                new JIPipeDesktopBookmarkListPanel(getDesktopWorkbench(), getProject().getGraph(), null, null));
        dockPanel.addDockPanel(JIPipeDesktopGraphEditorUI.DOCK_LOG,
                "Log",
                JIPipe.RESOURCES.getIcon24("actions/rabbitvcs-show_log.png"),
                JIPipeDesktopDockPanel.PanelLocation.BottomBottom,
                false,
                0, new JIPipeDesktopGraphEditorLogPanel(getDesktopWorkbench()));
        dockPanel.addDockPanel(JIPipeDesktopGraphEditorUI.DOCK_ERRORS,
                "Errors",
                JIPipe.RESOURCES.getIcon24("actions/dialog-warning-2.png"),
                JIPipeDesktopDockPanel.PanelLocation.BottomRight,
                false,
                0, new JIPipeDesktopGraphEditorErrorPanel(getDesktopWorkbench(), null));
        dockPanel.addDockPanel(DOCK_NODE_CONTEXT_HELP,
                "Documentation",
                JIPipe.RESOURCES.getIcon24("actions/help-question.png"),
                JIPipeDesktopDockPanel.PanelLocation.BottomRight,
                true,
                0, userParametersPanel.getHelpPanel());
        userParametersPanel.getContextHelpEventEmitter().subscribeLambda((source, event) -> {
            dockPanel.activatePanel(DOCK_NODE_CONTEXT_HELP, true);
        });

        // The AI assistant dock (same guard and location as the graph editors).
        // The overview is the AI fallback view when no graph editor is open.
        if (AIApplicationSettings.getInstance().isEnableAI()) {
            aiAssistantPanel = new JIPipeDesktopAIAssistantPanel(getDesktopProjectWorkbench());
            dockPanel.addDockPanel(JIPipeDesktopGraphEditorUI.DOCK_AI_ASSISTANT,
                    "AI",
                    JIPipe.RESOURCES.getIcon24("actions/ai.png"),
                    JIPipeDesktopDockPanel.PanelLocation.TopRight,
                    false,
                    1,
                    aiAssistantPanel);
        }

        dockPanel.setMainComponent(centerPanel);
        add(dockPanel, BorderLayout.CENTER);
    }

    private void initializeRuntimePartitionsPanel() {
        JIPipeDesktopSplitPane splitPane = new JIPipeDesktopSplitPane(JIPipeDesktopSplitPane.TOP_BOTTOM,
                new JIPipeDesktopRuntimePartitionListEditor(getDesktopProjectWorkbench()),
                new JIPipeDesktopMarkdownReader(false, MarkdownText.fromPluginResource("documentation/project-info-runtime-partitions.md")),
                JIPipeDesktopSplitPane.RATIO_3_TO_1);
        runtimePartitionsPanel.add(splitPane, BorderLayout.CENTER);
    }

    private void initializeUserParametersPanel() {
        JIPipeDesktopToolBar.Group parameters = userParametersToolBar.getOrCreateGroup("parameters", "Parameters", Tier.PRIMARY);

        // Modify band
        parameters.addAction(JIPipeDesktopToolBarAction.button("Global", "Add/edit custom global parameters", JIPipe.RESOURCES.getIcon16("actions/configure.png"), this::editGlobalParameters));
        parameters.addAction(JIPipeDesktopToolBarAction.button("References", "Reference parameters from the pipeline", JIPipe.RESOURCES.getIcon16("actions/edit-link.png"), this::editReferencedParameters));
        parameters.addAction(JIPipeDesktopToolBarAction.menuButton("User paths", "Modify project-wide files and directories", JIPipe.RESOURCES.getIcon16("actions/document-open-folder.png"),
                UIUtils.createMenuItem("Add new file/directory ...", "Adds an existing path/directory as new entry into the directory list", JIPipe.RESOURCES.getIcon16("actions/add.png"), this::addDirectoryParameter),
                UIUtils.createMenuItem("Configure ...", "Opens the relevant page in the project settings", JIPipe.RESOURCES.getIcon16("actions/configure.png"), this::editDirectoryParameters)));

        // View band
        JIPipeDesktopToolBar.Group parametersView = userParametersToolBar.getOrCreateGroup("parameters-view", "View", Tier.SECONDARY);
        parametersView.addAction(JIPipeDesktopToolBarAction.button("Refresh", "Refreshes the parameters", JIPipe.RESOURCES.getIcon16("actions/stock_refresh.png"), this::refreshAll));
        userParametersToolBar.rebuild();
    }

    private void addDirectoryParameter() {
        Path path = JIPipeDesktop.openPath(this, getDesktopProjectWorkbench(), JIPipeFileChooserApplicationSettings.LastDirectoryKey.Data, "Add new project-wide path/directory", HTMLText.EMPTY);
        if (path != null) {
            JIPipeProjectUserPaths.UserPathEntry entry = new JIPipeProjectUserPaths.UserPathEntry();
            entry.setPath(path);
            entry.setName(path.getFileName().toString());
            while (true) {
                if (JIPipeDesktopParameterFormPanel.showDialog(getDesktopProjectWorkbench(), entry, new MarkdownText("# Add new project-wide path/directory\n\n" +
                        "Please provide at least a unique key that identifies the path and allows to recall it from within the workflow. " +
                        "You can also request that the path must exist."), "Add new project-wide path/directory", JIPipeDesktopParameterFormPanel.DEFAULT_DIALOG_FLAGS)) {
                    if (StringUtils.isNullOrEmpty(entry.getKey())) {
                        JIPipeDesktopDialogs.message(this, "Add new project-wide path/directory", "No key was provided");
                        continue;
                    }
                    if (getProject().getMetadata().getUserPaths().getUserPathsAsInstance().stream().anyMatch(e -> Objects.equals(e.getKey(), entry.getKey()))) {
                        JIPipeDesktopDialogs.message(this, "Add new project-wide path/directory", "The key already exists");
                        continue;
                    }
                    getProject().getMetadata().getUserPaths().getPaths().addFromTemplate(entry);
                    refreshParameters();
                    break;
                } else {
                    break;
                }
            }
        }
    }

    private void editDirectoryParameters() {
        getDesktopProjectWorkbench().openSettingsSection(SettingsScope.PROJECT, "jipipe:project-directories");
        refreshParameters();
    }

    private void editGlobalParameters() {
        JIPipeDesktopDynamicParameterEditorDialog dialog = new JIPipeDesktopDynamicParameterEditorDialog(SwingUtilities.getWindowAncestor(this),
                getDesktopProjectWorkbench(),
                getProject().getMetadata().getGlobalParameters());
        dialog.setLocationRelativeTo(SwingUtilities.getWindowAncestor(this));
        dialog.setModal(true);
        dialog.setVisible(true);
        refreshParameters();
    }

    private void editReferencedParameters() {
        GraphNodeParameterReferenceGroupCollection copy = new GraphNodeParameterReferenceGroupCollection(getProject().getPipelineParameters().getExportedParameters());
        copy.setGraph(getProject().getGraph());
        JIPipeDesktopGraphNodeParameterReferenceGroupCollectionEditorUI graphNodeParameterReferenceGroupCollectionEditorUI = new JIPipeDesktopGraphNodeParameterReferenceGroupCollectionEditorUI(getDesktopWorkbench(),
                copy,
                MarkdownText.fromPluginResource("documentation/project-settings-parameters.md", new HashMap<>()),
                false);

        JDialog dialog = new JDialog(SwingUtilities.getWindowAncestor(this));
        dialog.setTitle("Edit user parameters");
        dialog.setIconImage(UIUtils.getJIPipeIcon128());
        dialog.setModal(true);
        JPanel contentPane = new JPanel(new BorderLayout());
        dialog.setContentPane(contentPane);

        JPanel buttonPanel = new JPanel();
        buttonPanel.setLayout(new BoxLayout(buttonPanel, BoxLayout.X_AXIS));
        buttonPanel.add(Box.createHorizontalGlue());

        JButton cancelButton = new JButton("Cancel", JIPipe.RESOURCES.getIcon16("actions/cancel.png"));
        cancelButton.addActionListener(e -> dialog.setVisible(false));
        buttonPanel.add(cancelButton);

        JButton confirmButton = new JButton("Save", JIPipe.RESOURCES.getIcon16("actions/filesave.png"));
        confirmButton.addActionListener(e -> {
            getProject().getPipelineParameters().setExportedParameters(copy);
            dialog.setVisible(false);
            refreshParameters();
        });
        buttonPanel.add(confirmButton);

        contentPane.add(graphNodeParameterReferenceGroupCollectionEditorUI, BorderLayout.CENTER);
        contentPane.add(buttonPanel, BorderLayout.SOUTH);
        dialog.pack();
        dialog.setSize(1024, 768);
        dialog.setLocationRelativeTo(getDesktopProjectWorkbench().getWindow());
        dialog.setVisible(true);
    }

    private void initializeHeaderPanel() {
        headerPanel = new JPanel();
        headerPanel.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createEmptyBorder(0, 0, 16, 0),
                BorderFactory.createMatteBorder(1, 0, 1, 0, ThemeUtils.getCurrentStyle().getBorderColor())));
        headerPanel.setBackground(ThemeUtils.getCurrentStyle().getWindowBackground());
        headerPanel.setLayout(new BorderLayout());
        headerPanel.setPreferredSize(new Dimension(headerPanel.getPreferredSize().width, 150));

        JIPipeDesktopFormPanel nameAndAuthorPanel = new JIPipeDesktopFormPanel(null, JIPipeDesktopFormPanel.TRANSPARENT_BACKGROUND);
        nameAndAuthorPanel.setLayout(new BoxLayout(nameAndAuthorPanel, BoxLayout.Y_AXIS));

        projectName = UIUtils.createReadonlyBorderlessTextField("Unnamed project");
        projectName.setOpaque(false);
        projectName.setFont(new Font(Font.DIALOG, Font.PLAIN, ThemeUtils.getCurrentStyle().getFontSizeHuge()));
        projectName.setBorder(UIUtils.createEmptyBorder(4));

        nameAndAuthorPanel.addWideToForm(UIUtils.makeNonOpaque(UIUtils.boxHorizontal(projectName,
                UIUtils.makeButtonTransparent(UIUtils.createButton("", JIPipe.RESOURCES.getIcon16("actions/edit.png"), this::editProjectMetadata)))), null);

        projectAuthors = new JPanel();
        projectAuthors.setOpaque(false);
        projectAuthors.setLayout(new BoxLayout(projectAuthors, BoxLayout.X_AXIS));
        projectAuthors.setBorder(UIUtils.createEmptyBorder(4));
        nameAndAuthorPanel.addWideToForm(projectAuthors, null);

        nameAndAuthorPanel.addVerticalGlue();
        headerPanel.add(nameAndAuthorPanel, BorderLayout.WEST);

        JIPipeDesktopFormPanel technicalInfo = new JIPipeDesktopFormPanel(null, JIPipeDesktopFormPanel.TRANSPARENT_BACKGROUND);

        licenseInfo = UIUtils.createReadonlyBorderlessTextField("No license");
        technicalInfo.addToForm(licenseInfo, new JLabel("Licensed under"), null);
        projectStats = UIUtils.createReadonlyBorderlessTextField("No information");
        technicalInfo.addToForm(projectStats, new JLabel("Project statistics"), null);
        technicalInfo.addVerticalGlue();

        headerPanel.add(technicalInfo, BorderLayout.EAST);

        initializeToolbar(headerPanel);

        add(headerPanel, BorderLayout.NORTH);
    }

    private void editProjectMetadata() {
        getDesktopProjectWorkbench().openSettingsSection(SettingsScope.PROJECT, "jipipe:project-metadata");
        refreshAll();
    }

    private void initializeToolbar(JPanel topPanel) {
        JPanel toolBar = new JPanel();
        toolBar.setBorder(UIUtils.createEmptyBorder(4));
        toolBar.setLayout(new BoxLayout(toolBar, BoxLayout.X_AXIS));
        toolBar.setOpaque(false);

        openWebsiteButton = new JButton("Visit website", JIPipe.RESOURCES.getIcon16("actions/web-browser.png"));
        openWebsiteButton.addActionListener(e -> UIUtils.desktopOpenURL(getProject().getMetadata().getWebsite(), true));
        openWebsiteButton.setOpaque(false);
        openWebsiteButton.setBackground(new Color(0, 0, 0, 0));
        toolBar.add(openWebsiteButton);
        toolBar.add(Box.createHorizontalStrut(4));

        copyCitationButton = new JButton("Copy citation", JIPipe.RESOURCES.getIcon16("actions/edit-copy.png"));
        copyCitationButton.addActionListener(e -> {
            StringSelection selection = new StringSelection(getProject().getMetadata().getCitation());
            Clipboard clipboard = Toolkit.getDefaultToolkit().getSystemClipboard();
            clipboard.setContents(selection, selection);
        });
        copyCitationButton.setOpaque(false);
        copyCitationButton.setBackground(new Color(0, 0, 0, 0));
        toolBar.add(copyCitationButton);
        toolBar.add(Box.createHorizontalStrut(4));

        copyDependencyCitationsButton = new JButton("Copy cited sources", JIPipe.RESOURCES.getIcon16("actions/edit-copy.png"));
        copyDependencyCitationsButton.addActionListener(e -> {
            StringBuilder stringBuilder = new StringBuilder();
            for (String dependencyCitation : getProject().getMetadata().getDependencyCitations()) {
                stringBuilder.append(dependencyCitation).append("\n\n");
            }
            StringSelection selection = new StringSelection(stringBuilder.toString());
            Clipboard clipboard = Toolkit.getDefaultToolkit().getSystemClipboard();
            clipboard.setContents(selection, selection);
        });
        copyDependencyCitationsButton.setOpaque(false);
        copyDependencyCitationsButton.setBackground(new Color(0, 0, 0, 0));
        toolBar.add(copyDependencyCitationsButton);
        toolBar.add(Box.createHorizontalStrut(4));

        showAcknowledgedAuthorsButton = new JButton("Show acknowledgements", JIPipe.RESOURCES.getIcon16("actions/view-process-users.png"));
        showAcknowledgedAuthorsButton.addActionListener(e -> {
            JIPipeAuthorMetadata.openAuthorInfoWindow(this,
                    getProject().getMetadata().getAcknowledgements(),
                    getProject().getMetadata().getAcknowledgements().get(0));
        });
        showAcknowledgedAuthorsButton.setOpaque(false);
        showAcknowledgedAuthorsButton.setBackground(new Color(0, 0, 0, 0));
        toolBar.add(showAcknowledgedAuthorsButton);
        toolBar.add(Box.createHorizontalStrut(4));

        toolBar.add(Box.createHorizontalGlue());

        JButton reportButton = new JButton("Generate report", JIPipe.RESOURCES.getIcon16("actions/document-preview.png"));
        reportButton.setOpaque(false);
        reportButton.setBackground(new Color(0, 0, 0, 0));
        reportButton.setToolTipText("Opens a report that contains information about this project.");
        reportButton.addActionListener(e -> openProjectReport());
        toolBar.add(reportButton);

        JButton refreshButton = new JButton("Refresh", JIPipe.RESOURCES.getIcon16("actions/view-refresh.png"));
        refreshButton.setOpaque(false);
        refreshButton.setBackground(new Color(0, 0, 0, 0));
        refreshButton.setToolTipText("Updates the contents of this page.");
        refreshButton.addActionListener(e -> refreshAll());
        toolBar.add(refreshButton);

        JButton openSettingsButton = new JButton("Application settings", JIPipe.RESOURCES.getIcon16("actions/open-in-new-window.png"));
        openSettingsButton.setOpaque(false);
        openSettingsButton.setBackground(new Color(0, 0, 0, 0));
        openSettingsButton.setToolTipText("Opens the JIPipe application settings");
        openSettingsButton.addActionListener(e -> getDesktopProjectWorkbench().openSettingsTab(SettingsScope.APPLICATION, null));
        toolBar.add(openSettingsButton);

        JButton projectSettingsButton = new JButton("Project settings", JIPipe.RESOURCES.getIcon16("actions/configure.png"));
        projectSettingsButton.setOpaque(false);
        projectSettingsButton.setBackground(new Color(0, 0, 0, 0));
        projectSettingsButton.setToolTipText("Opens the project settings");
        projectSettingsButton.addActionListener(e -> {
            getDesktopProjectWorkbench().openSettingsTab(SettingsScope.PROJECT, null);
            refreshAll();
        });
        toolBar.add(projectSettingsButton);

        JButton runProjectButton = new JButton("Run project", JIPipe.RESOURCES.getIcon16("actions/play.png"));
        runProjectButton.setOpaque(false);
        runProjectButton.setBackground(new Color(0, 0, 0, 0));
        runProjectButton.setBorder(UIUtils.createButtonBorder(ThemeUtils.getCurrentStyle().getSuccessColor()));
        runProjectButton.setToolTipText("Runs the whole project");
        runProjectButton.addActionListener(e -> getDesktopProjectWorkbench().runWholeProject());
        toolBar.add(runProjectButton);

        topPanel.add(toolBar, BorderLayout.SOUTH);
    }

    private void openProjectReport() {
        getDesktopProjectWorkbench().openProjectReport();
    }


}
