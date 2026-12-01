package org.hkijena.jipipe.desktop.api.dataviewer;

import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.api.DefaultJIPipeRunnable;
import org.hkijena.jipipe.api.JIPipeProgressInfo;
import org.hkijena.jipipe.api.JIPipeWorkbench;
import org.hkijena.jipipe.api.annotation.JIPipeTextAnnotation;
import org.hkijena.jipipe.api.cache.JIPipeCache;
import org.hkijena.jipipe.api.data.JIPipeData;
import org.hkijena.jipipe.api.data.JIPipeDataSlot;
import org.hkijena.jipipe.api.data.JIPipeDataTable;
import org.hkijena.jipipe.api.data.browser.JIPipeDataBrowser;
import org.hkijena.jipipe.api.data.browser.JIPipeDataTableBrowser;
import org.hkijena.jipipe.api.data.browser.JIPipeLocalDataTableBrowser;
import org.hkijena.jipipe.api.data.context.JIPipeDataContext;
import org.hkijena.jipipe.api.data.serialization.JIPipeDataTableInfo;
import org.hkijena.jipipe.api.data.serialization.JIPipeDataTableRowInfo;
import org.hkijena.jipipe.api.data.storage.JIPipeFileSystemWriteDataStorage;
import org.hkijena.jipipe.api.data.storage.JIPipeZIPWriteDataStorage;
import org.hkijena.jipipe.api.nodes.JIPipeGraphNode;
import org.hkijena.jipipe.api.run.JIPipeQueuedRunnableExecutor;
import org.hkijena.jipipe.api.run.JIPipeRunnable;
import org.hkijena.jipipe.desktop.JIPipeDesktop;
import org.hkijena.jipipe.desktop.app.JIPipeDesktopProjectWorkbench;
import org.hkijena.jipipe.desktop.app.JIPipeDesktopWorkbench;
import org.hkijena.jipipe.desktop.app.JIPipeDesktopWorkbenchAccess;
import org.hkijena.jipipe.desktop.app.commandbar.JIPipeDesktopCommandBar;
import org.hkijena.jipipe.desktop.app.datatable.JIPipeDesktopDataTableRowJumper;
import org.hkijena.jipipe.desktop.app.datatable.JIPipeDesktopDataTableToolBarGroups;
import org.hkijena.jipipe.desktop.app.datatracer.JIPipeDesktopDataTracerUI;
import org.hkijena.jipipe.desktop.app.quickrun.JIPipeDesktopQuickRun;
import org.hkijena.jipipe.desktop.app.quickrun.JIPipeDesktopQuickRunSettings;
import org.hkijena.jipipe.desktop.app.running.JIPipeDesktopRunExecuteUI;
import org.hkijena.jipipe.desktop.app.running.queue.JIPipeDesktopCompactRunnableQueueButton;
import org.hkijena.jipipe.desktop.commons.components.toolbar.JIPipeDesktopToolBar;
import org.hkijena.jipipe.desktop.commons.components.toolbar.JIPipeDesktopToolBarAction;
import org.hkijena.jipipe.desktop.commons.components.toolbar.JIPipeDesktopToolBarDesign;
import org.hkijena.jipipe.desktop.commons.components.toolbar.JIPipeDesktopToolBarSolver;
import org.hkijena.jipipe.desktop.commons.components.window.JIPipeDesktopAlwaysOnTopToggle;
import org.hkijena.jipipe.plugins.cef.JIPipeCefClientService;
import org.hkijena.jipipe.plugins.parameters.library.markup.HTMLText;
import org.hkijena.jipipe.plugins.settings.application.JIPipeFileChooserApplicationSettings;
import org.hkijena.jipipe.plugins.settings.application.JIPipeRuntimeApplicationSettings;
import org.hkijena.jipipe.plugins.tables.datatypes.ResultsTableData;
import org.hkijena.jipipe.utils.*;
import org.hkijena.jipipe.utils.debounce.StaticDebouncer;
import org.hkijena.jipipe.utils.ui.JIPipeDesktopDockPanel;
import org.jdesktop.swingx.JXStatusBar;
import org.jdesktop.swingx.plaf.basic.BasicStatusBarUI;
import org.scijava.Disposable;

import javax.swing.*;
import java.awt.*;
import java.awt.event.KeyEvent;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutionException;

/**
 * Window that displays data using {@link JIPipeDesktopDataViewer}
 */
public class JIPipeDesktopDataViewerWindow extends JFrame implements JIPipeDesktopWorkbenchAccess, Disposable, JIPipeRunnable.FinishedEventListener, JIPipeCache.ModifiedEventListener {

    private static boolean HOTKEYS_ENABLED = false;

    /**
     * All data viewer windows that are currently open. Mirrors the
     * lifecycle of {@code JIPipeDesktopProjectWindow.OPEN_WINDOWS}: added
     * in the constructor, removed at the start of {@link #dispose()}
     */
    private static final Set<JIPipeDesktopDataViewerWindow> OPEN_WINDOWS = new HashSet<>();

    private final JIPipeQueuedRunnableExecutor downloaderQueue = new JIPipeQueuedRunnableExecutor("Data download");

    private final JIPipeDesktopWorkbench workbench;
    /**
     * The adaptive toolbar (work item #1400): the single row of groups where the ribbon was,
     * rebuilt in {@link #rebuildUI()}.
     */
    private final JIPipeDesktopToolBar toolBar = new JIPipeDesktopToolBar();
    /**
     * The listener that re-lays out the toolbar when the dock's state (divider drag) or a
     * dock side visibility changes (work item #1400, round-5 ruling 1): the island row's
     * side paddings derive from the dock's column widths. A named object (not a lambda) so
     * {@link #dispose()} can unsubscribe it from the dock's emitters.
     */
    private final JIPipeDesktopDockPanel.StateSavedEventListener toolbarPaddingDockStateListener = this::onToolbarPaddingDockStateSaved;
    private final JIPipeDesktopDockPanel.PanelSideVisibilityChangedEventListener toolbarPaddingDockSideListener = this::onToolbarPaddingDockSideVisibilityChanged;
    /**
     * The content flex row: the toolbar at NORTH and the dock panel at CENTER. Attached to the
     * content pane's CENTER so the toolbar keeps the row slot where the ribbon was while the
     * dock panel fills the remaining window height.
     */
    private final JPanel flexContent = new JPanel(new BorderLayout());
    private final JIPipeDesktopDockPanel dockPanel = new JIPipeDesktopDockPanel();
    private final JPanel contentPane = new JPanel(new BorderLayout());
    private final JToolBar staticStatusBar = new JToolBar();
    private final JToolBar dynamicStatusBar = new JToolBar();
    private final JButton dataTypeInfoButton = new JButton();
    private final JToggleButton toggleFocusView = new JToggleButton(JIPipe.RESOURCES.getIcon16("actions/view-fullscreen.png"));
    private final JIPipeDesktopToolBarAction toggleAutoRefreshFromCache;
    private final StaticDebouncer refreshFromCacheDebouncer;
    private final JIPipeCefClientService cefClientService;
    /**
     * The per-window command bar (issue #1346, Task 6). Created in the
     * constructor (the shortcut dispatcher is installed globally at desktop
     * startup, so no per-window dispatcher install happens here) and
     * uninstalled in {@link #dispose()} before the content teardown.
     */
    private final JIPipeDesktopCommandBar commandBar;
    private JIPipeDataBrowser dataBrowser;
    private String displayName;
    private JIPipeLocalDataTableBrowser dataTableBrowser;
    private JIPipeDataTableInfo dataTableInfo;
    private List<String> dataAnnotations;
    private int currentDataRow = -1;
    private int currentDataAnnotationColumn = -1;
    private JIPipeDesktopDataViewer currentDataViewer;
    /**
     * The Row button of the Data group: a plain position indicator that hosts the row jump
     * menu of {@link JIPipeDesktopDataTableRowJumper}. Null when the window does not display
     * a data table. Recreated on every toolbar rebuild.
     */
    private JButton rowButton;
    /**
     * Stable per-window identity used by the automation operations to target a
     * specific viewer window (the viewer_id in their parameters and results).
     */
    private final String id = UUID.randomUUID().toString();
    /**
     * Whether connected AI agents may navigate and close this window. Default off;
     * the user toggles it via {@link #toggleAgentControl} in the status bar, and the
     * open_data_viewer automation operation turns it on for windows it opens. Plain
     * window state, never persisted.
     */
    private boolean agentControlled;
    /**
     * The status bar toggle of {@link #agentControlled} (icon-only). One instance per window;
     * added to the static status bar in {@link #initializeStatusBar()}.
     */
    private final JIPipeDesktopToolBarAction toggleAgentControl;

    public JIPipeDesktopDataViewerWindow(JIPipeDesktopWorkbench workbench) {
        this.workbench = workbench;
        this.cefClientService = new JIPipeCefClientService(this);
        this.toggleAutoRefreshFromCache = JIPipeDesktopToolBarAction.toggle("Auto-refresh", "If enabled, automatically update the displayed data when the cache changes", JIPipe.RESOURCES.getIcon16("actions/view-refresh.png"), true, (button) -> {
            if (button.isSelected()) {
                refreshFromLocalCache();
            }
        });
        this.toggleAgentControl = JIPipeDesktopToolBarAction.iconToggle("Agent control: allow connected AI agents to navigate and close this window",
                JIPipe.RESOURCES.getIcon16("actions/ai.png"), agentControlled,
                (button) -> this.agentControlled = button.isSelected());
        this.refreshFromCacheDebouncer = new StaticDebouncer(1500, this::refreshFromLocalCache);
        OPEN_WINDOWS.add(this);
        initialize();
        registerHotkeys();
        // The per-window command bar (issue #1346, Task 6). The shortcut
        // dispatcher is installed once at desktop startup (idempotent), so
        // the bar only needs its own per-window install here, after the root
        // pane exists.
        this.commandBar = new JIPipeDesktopCommandBar();
        this.commandBar.install(this);

        downloaderQueue.getFinishedEventEmitter().subscribe(this);

        // Listen to local cache
        if (workbench.getProject() != null) {
            workbench.getProject().getCache().getModifiedEventEmitter().subscribe(this);
        }

        onDataChanged();
    }

    /**
     * @return All open data viewer windows
     */
    public static Set<JIPipeDesktopDataViewerWindow> getOpenWindows() {
        return Collections.unmodifiableSet(OPEN_WINDOWS);
    }

    private void registerHotkeys() {
        if (!HOTKEYS_ENABLED) {
            KeyboardFocusManager.getCurrentKeyboardFocusManager().addKeyEventDispatcher(e -> {
                if (KeyboardFocusManager.getCurrentKeyboardFocusManager().getActiveWindow() instanceof JIPipeDesktopDataViewerWindow) {
                    JIPipeDesktopDataViewerWindow dataViewerWindow = (JIPipeDesktopDataViewerWindow) KeyboardFocusManager.getCurrentKeyboardFocusManager().getActiveWindow();
                    if (e.getID() == KeyEvent.KEY_PRESSED) {
                        if (e.getKeyCode() == KeyEvent.VK_DOWN && (e.getModifiersEx() & KeyEvent.CTRL_DOWN_MASK) != 0) {
                            dataViewerWindow.goToNextData();
                            return true;
                        }
                        if (e.getKeyCode() == KeyEvent.VK_UP && (e.getModifiersEx() & KeyEvent.CTRL_DOWN_MASK) != 0) {
                            dataViewerWindow.goToPreviousData();
                            return true;
                        }
                    }
                }
                return false;
            });
            HOTKEYS_ENABLED = true;
        }
    }

    private void initialize() {
        setIconImage(UIUtils.getJIPipeIcon128());
        setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
        setContentPane(contentPane);
        dockPanel.setRightPanelWidth(350);
        // The main toolbar adopts the island design (round-5 ruling 1): the island row spans
        // the content area between the dock columns, so its side paddings derive from the
        // dock's left/right column geometry. A side that is not showing contributes no
        // padding: the supplier reads the dock's live geometry on every toolbar layout pass.
        toolBar.setDesign(JIPipeDesktopToolBarDesign.Island.INSTANCE);
        toolBar.setLeftPaddingSupplier(() -> dockPanel.isLeftPanelVisible() ? dockPanel.getLeftPanelWidth() : 0);
        toolBar.setRightPaddingSupplier(() -> dockPanel.isRightPanelVisible() ? dockPanel.getRightPanelWidth() : 0);
        // The explicit change listener hook the ruling demands, smallest correct wiring:
        // the toolbar spans the full window width, so a dock divider drag never changes
        // the toolbar's own width and its layout pass would not re-read the padding
        // suppliers (the dock's updateSizes() re-lays only the dock subtree). The dock
        // saves its state (with the new column widths) on every drag movement, and that
        // state-saved event is the public hook the re-read listens on. It also fires on
        // ratio, panel placement, and activation changes where the supplier values do not
        // change and the re-layout is idempotent. Side visibility changes (a dock toggled
        // on or off) go through the dock's side visibility events to the same re-read. The
        // subscriptions use named listener objects (not lambdas: the dock's emitter cannot
        // match lambdas for unsubscription), so dispose() can detach them
        toolBar.setPaddingChangedListener(toolBar::rebuild);
        dockPanel.getStateSavedEventEmitter().subscribe(toolbarPaddingDockStateListener);
        dockPanel.getPanelSideVisibilityChangedEventEmitter().subscribe(toolbarPaddingDockSideListener);
        flexContent.add(toolBar, BorderLayout.NORTH);
        flexContent.add(dockPanel, BorderLayout.CENTER);
        contentPane.add(flexContent, BorderLayout.CENTER);

        JPanel statusBar = new JPanel(new BorderLayout());
        statusBar.setOpaque(true);
        statusBar.setBackground(ThemeUtils.getCurrentStyle().getWindowBackground());
        statusBar.setBorder(null);
        statusBar.add(dynamicStatusBar, BorderLayout.WEST);
        statusBar.add(staticStatusBar, BorderLayout.CENTER);
        contentPane.add(statusBar, BorderLayout.SOUTH);

        initializeStatusBar();

        pack();
        setSize(1280, 800);
    }

    private void initializeStatusBar() {

        dynamicStatusBar.setFloatable(false);
        dynamicStatusBar.setBorder(null);
        dynamicStatusBar.setOpaque(false);

        staticStatusBar.setFloatable(false);
        staticStatusBar.setOpaque(false);
        staticStatusBar.putClientProperty(BasicStatusBarUI.AUTO_ADD_SEPARATOR, false);
        staticStatusBar.setBorder(null);
        staticStatusBar.add(Box.createHorizontalGlue(), new JXStatusBar.Constraint(JXStatusBar.Constraint.ResizeBehavior.FILL));

        dataTypeInfoButton.setBorder(UIUtils.createEmptyBorder(3));
        dataTypeInfoButton.setOpaque(false);
        staticStatusBar.add(dataTypeInfoButton);
        staticStatusBar.addSeparator();

        staticStatusBar.add(new JIPipeDesktopCompactRunnableQueueButton(getDesktopWorkbench(), downloaderQueue, "actions/view-web-browser-dom-tree.png"));
        staticStatusBar.add(new JIPipeDesktopCompactRunnableQueueButton(getDesktopWorkbench(), "actions/run-build.png"));
        staticStatusBar.addSeparator();
        staticStatusBar.add(toggleAgentControl.getFirstComponent());
        staticStatusBar.add(toggleFocusView);
        staticStatusBar.add(new JIPipeDesktopAlwaysOnTopToggle(this));

        toggleFocusView.setToolTipText("Hide dock panels and toolbar");
        toggleFocusView.addActionListener(e -> updateFocusView());
    }

    private void updateFocusView() {
        if (toggleFocusView.isSelected()) {
            dockPanel.setHideToolbars(true);
            toolBar.setVisible(false);
        } else {
            dockPanel.setHideToolbars(false);
            toolBar.setVisible(true);
        }
        revalidate();
        repaint(50);
    }

    private void onDataChanged() {
        updateWindowTitle();
        updateDataTypeInfoButton();

        // Select the viewer
        Class<? extends JIPipeDesktopDataViewer> viewerClass;
        if (dataBrowser != null) {
            viewerClass = JIPipe.getDataTypes().getDefaultDataViewer(dataBrowser.getDataClass());
        } else {
            viewerClass = JIPipeDesktopDefaultDataViewer.class;
        }
        if (currentDataViewer != null && currentDataViewer.getClass() != viewerClass) {
            destroyCurrentViewer();
        }

        // Create all the standard docks
        createTextAnnotationsPanel();

        // Create a new viewer if needed
        boolean hasNewViewer = false;
        if (currentDataViewer == null) {
            currentDataViewer = (JIPipeDesktopDataViewer) ReflectionUtils.newInstance(viewerClass, this);
            dockPanel.setMainComponent(currentDataViewer);
            hasNewViewer = true;
        }

        rebuildUI();

        currentDataViewer.postOnDataChanged();

        // Force a full revalidate
        if (hasNewViewer) {
            revalidateDockLater();
        }
    }

    /**
     * Rebuilds the dock, toolbar, and status bar of the current data viewer
     */
    public void rebuildUI() {

        if (currentDataViewer == null) {
            return;
        }

        // Update the viewer
        currentDataViewer.preOnDataChanged();
        currentDataViewer.rebuildDock(dockPanel);

        // Update the toolbar: the window-level groups first, then the viewer hook
        // contributes its groups, then the row is recomposed once
        toolBar.clear();
        buildWindowToolBarGroups();
        currentDataViewer.rebuildToolBar(toolBar);
        toolBar.rebuild();
        new JIPipeDesktopDataTableRowJumper().install(this);

        // Update the status bar
        dynamicStatusBar.removeAll();
        currentDataViewer.rebuildStatusBar(dynamicStatusBar);
    }

    private void updateDataTypeInfoButton() {
        if (dataBrowser != null) {
            dataTypeInfoButton.setText(dataBrowser.getDataTypeInfo().getName());
            dataTypeInfoButton.setIcon(JIPipe.getDataTypes().getIconFor(dataBrowser.getDataClass()));
        } else {
            dataTypeInfoButton.setText("No data");
            dataTypeInfoButton.setIcon(JIPipe.RESOURCES.getIcon16("emblems/emblem-unavailable.png"));
        }
    }

    private void destroyCurrentViewer() {
        dockPanel.removeAllPanels();
        dockPanel.setMainComponent(new JPanel());
        currentDataViewer.dispose();
        currentDataViewer = null;
    }

    private void updateWindowTitle() {
        // Update the title
        if (dataBrowser != null) {
            if (dataTableBrowser != null) {
                if (currentDataAnnotationColumn >= 0) {
                    setTitle(String.format("%d/%d %s/$%s - JIPipe",
                            currentDataRow + 1,
                            dataTableInfo.getRowCount(),
                            displayName,
                            dataTableInfo.getDataAnnotationColumns().get(currentDataAnnotationColumn)));
                } else {
                    setTitle(String.format("%d/%d %s - JIPipe",
                            currentDataRow + 1,
                            dataTableInfo.getRowCount(),
                            displayName));
                }
            } else {
                setTitle(String.format("%s - JIPipe", displayName));
            }
        } else {
            setTitle("No data - JIPipe");
        }
    }

    private void createTextAnnotationsPanel() {
        if (dataTableInfo != null) {
            if (!dockPanel.containsPanel("TEXT_ANNOTATIONS")) {
                JIPipeDesktopDataViewerTextAnnotationsPanel panel = new JIPipeDesktopDataViewerTextAnnotationsPanel(getDesktopWorkbench());
                dockPanel.addDockPanel("TEXT_ANNOTATIONS", "Annotations",
                        JIPipe.RESOURCES.getIcon24("actions/tag.png"),
                        JIPipeDesktopDockPanel.PanelLocation.TopLeft,
                        false,
                        0,
                        panel);
            }
            JIPipeDesktopDataViewerTextAnnotationsPanel textAnnotationsPanel = dockPanel.getPanelComponent("TEXT_ANNOTATIONS",
                    JIPipeDesktopDataViewerTextAnnotationsPanel.class);
            JIPipeDataTableRowInfo row = dataTableInfo.getRow(currentDataRow);
            ResultsTableData tableData = new ResultsTableData();
            for (JIPipeTextAnnotation textAnnotation : row.getTextAnnotations()) {
                tableData.addAndModifyRow()
                        .set("Name", textAnnotation.getName())
                        .set("Value", textAnnotation.getValue())
                        .build();
            }
            textAnnotationsPanel.setCurrentData(tableData);
        }
    }

    /**
     * Adds the window-level toolbar groups (Data navigation, Cache, Export) to the toolbar.
     * The Export group is menu-only (via
     * {@link JIPipeDesktopDataTableToolBarGroups#buildExportMenu}): the data table UI's export
     * items and the window's own items merge into one permanent Export menu. Called by
     * {@link #rebuildUI()} before the viewer hook contributes its groups.
     */
    private void buildWindowToolBarGroups() {
        if (dataTableBrowser != null) {
            JIPipeDesktopToolBar.Group data = toolBar.getOrCreateGroup("data", "Data", JIPipeDesktopToolBarSolver.Tier.ANCHOR);

            // Browsing through rows
            data.addAction(JIPipeDesktopToolBarAction.button("Previous",
                    "Go to the previous data item",
                    JIPipe.RESOURCES.getIcon16("actions/caret-up.png"),
                    this::goToPreviousData));
            JIPipeDesktopToolBarAction rowIndicator = JIPipeDesktopToolBarAction.indicator(
                    String.format("Row %d/%d", currentDataRow + 1, dataTableInfo.getRowCount()), "More options");
            data.addAction(rowIndicator);
            rowButton = (JButton) rowIndicator.getFirstComponent();
            data.addAction(JIPipeDesktopToolBarAction.button("Next",
                    "Go to the next data item",
                    JIPipe.RESOURCES.getIcon16("actions/caret-down.png"),
                    this::goToNextData));
        } else {
            rowButton = null;
        }
        if (isDisplayingLocallyCachedData()) {
            JIPipeDesktopToolBar.Group cache = toolBar.getOrCreateGroup("cache", "Cache", JIPipeDesktopToolBarSolver.Tier.PRIMARY, 1);
            cache.addAction(JIPipeDesktopToolBarAction.menuButton("Update cache",
                    "Updates the cache of the node that generated the data",
                    JIPipe.RESOURCES.getIcon16("actions/database.png"),
                    UIUtils.createMenuItem("Update cache", "Runs the pipeline up until this algorithm and caches the results. Nothing is written to disk.", JIPipe.RESOURCES.getIcon16("actions/database.png"), this::doLocalUpdateCache),
                    UIUtils.createMenuItem("Cache intermediate results", "Runs the pipeline up until this algorithm and caches the results (including intermediate results). Nothing is written to disk.", JIPipe.RESOURCES.getIcon16("actions/cache-intermediate-results.png"), this::doLocalUpdateCacheIntermediateResults)));
            cache.addAction(JIPipeDesktopToolBarAction.button("Trace",
                    "Shows all predecessors of this data if available. Requires an unbroken chain of data (i.e. use Cache intermediate results)",
                    JIPipe.RESOURCES.getIcon16("actions/footsteps.png"),
                    this::traceData));
            cache.addAction(toggleAutoRefreshFromCache);
            cache.addAction(JIPipeDesktopToolBarAction.button("Refresh",
                    "Updates the current data with the newest in cache if possible",
                    JIPipe.RESOURCES.getIcon16("actions/view-refresh.png"),
                    this::refreshFromLocalCache));
        }
        if (dataBrowser != null) {
            // Single-owner composition: the window contributes the first items to the one
            // Export menu button; the data table UI appends its items on the same rebuild
            JIPipeDesktopDataTableToolBarGroups.buildExportMenu(toolBar, this::createWindowExportMenuItems);
        }
    }

    /**
     * Builds the window's export menu items: the data band for the displayed data and, for data
     * tables, the data table band. The items open the one Export menu button that
     * {@link JIPipeDesktopDataTableToolBarGroups#buildExportMenu} composes; the data table UI
     * appends its items on the same rebuild.
     *
     * @return the export menu items (null entries become separators)
     */
    private List<JMenuItem> createWindowExportMenuItems() {
        List<JMenuItem> exportItems = new ArrayList<>();
        exportItems.add(UIUtils.createMenuItem("As files", "Exports the data as file(s) according to a custom-set name", JIPipe.RESOURCES.getIcon16("actions/document-export.png"), this::exportAsFilesCustom));
        exportItems.add(UIUtils.createMenuItem("Into directory", "Exports the data as file(s) into a directory using JIPipe's standard naming", JIPipe.RESOURCES.getIcon16("actions/folder-new.png"), this::exportAsFilesIntoDirectory));
        if (dataTableBrowser != null) {
            exportItems.add(null);
            exportItems.add(UIUtils.createMenuItem("As *.zip", "Exports the data table into a *.zip file", JIPipe.RESOURCES.getIcon16("actions/document-export.png"), this::exportDataTableToZip));
            exportItems.add(UIUtils.createMenuItem("Into directory", "Exports the data table as file(s) into a directory using JIPipe's standard naming", JIPipe.RESOURCES.getIcon16("actions/folder-new.png"), this::exportDataTableToFolder));
        }
        return exportItems;
    }

    private void traceData() {
        if (isDisplayingLocallyCachedData()) {
            JIPipeDataContext dataContext = dataTableBrowser.getLocalDataTable().getDataContext(currentDataRow);
            if (dataContext != null) {
                JIPipeDesktopDataTracerUI.openWindow((JIPipeDesktopProjectWorkbench) getDesktopWorkbench(), dataContext.getId());
            } else {
                UIUtils.showErrorDialog(getDesktopWorkbench(), this, new NullPointerException("No data trace could be found!"));
            }
        }
    }

    private void doLocalUpdateCacheIntermediateResults() {
        if (isDisplayingLocallyCachedData()) {
            JIPipeGraphNode node = ((JIPipeDataSlot) dataTableBrowser.getLocalDataTable()).getNode();
            if (node != null) {
                // Generate settings
                JIPipeDesktopQuickRunSettings settings = new JIPipeDesktopQuickRunSettings(getWorkbench().getProject());
                settings.setSaveToDisk(false);
                settings.setExcludeSelected(false);
                settings.setLoadFromCache(true);
                settings.setStoreToCache(true);
                settings.setStoreIntermediateResults(true);

                // Run
                JIPipeDesktopQuickRun run = new JIPipeDesktopQuickRun(getWorkbench().getProject(), node, settings);
                JIPipeRuntimeApplicationSettings.getInstance().setDefaultQuickRunThreads(settings.getNumThreads());

                JIPipeQueuedRunnableExecutor.getInstance().enqueue(run);
            }
        }
    }

    private void doLocalUpdateCache() {
        if (isDisplayingLocallyCachedData()) {
            JIPipeGraphNode node = ((JIPipeDataSlot) dataTableBrowser.getLocalDataTable()).getNode();
            if (node != null) {
                // Generate settings
                JIPipeDesktopQuickRunSettings settings = new JIPipeDesktopQuickRunSettings(getWorkbench().getProject());
                settings.setSaveToDisk(false);
                settings.setExcludeSelected(false);
                settings.setLoadFromCache(true);
                settings.setStoreToCache(true);
                settings.setStoreIntermediateResults(false);

                // Run
                JIPipeDesktopQuickRun run = new JIPipeDesktopQuickRun(getWorkbench().getProject(), node, settings);
                JIPipeRuntimeApplicationSettings.getInstance().setDefaultQuickRunThreads(settings.getNumThreads());

                JIPipeQueuedRunnableExecutor.getInstance().enqueue(run);
            }
        }
    }

    private void refreshFromLocalCache() {
        if (isDisplayingLocallyCachedData()) {
            String slotName = ((JIPipeDataSlot) dataTableBrowser.getLocalDataTable()).getName();
            JIPipeGraphNode node = ((JIPipeDataSlot) dataTableBrowser.getLocalDataTable()).getNode();
            if (slotName != null && node != null) {
                Map<String, JIPipeDataTable> cacheResult = getWorkbench().getProject().getCache().query(node, node.getUUIDInParentGraph(), JIPipeProgressInfo.SILENT);
                if (cacheResult != null) {
                    JIPipeDataTable newTable = cacheResult.getOrDefault(slotName, null);
                    if (newTable != null) {
                        dataTableBrowser = new JIPipeLocalDataTableBrowser(newTable);
                        goToRow(currentDataRow, currentDataAnnotationColumn, true);
                    }
                }
            }
        }
    }

    private void exportDataTableToFolder() {
        Path path = JIPipeDesktop.saveDirectory(this, workbench, JIPipeFileChooserApplicationSettings.LastDirectoryKey.Data, "Export data table into directory", HTMLText.EMPTY);
        ExportDataTableIntoDirectoryRun run = new ExportDataTableIntoDirectoryRun(dataTableBrowser, path);
        JIPipeDesktopRunExecuteUI.runInDialog(getDesktopWorkbench(), this, run);
    }

    private void exportDataTableToZip() {
        Path path = JIPipeDesktop.saveFile(this, workbench, JIPipeFileChooserApplicationSettings.LastDirectoryKey.Data, "Export data table", HTMLText.EMPTY, PathUtils.EXTENSION_FILTER_ZIP);
        ExportDataTableToZipRun run = new ExportDataTableToZipRun(dataTableBrowser, path);
        JIPipeDesktopRunExecuteUI.runInDialog(getDesktopWorkbench(), this, run);
    }

    private void exportAsFilesIntoDirectory() {
        Path path = JIPipeDesktop.saveDirectory(this, workbench, JIPipeFileChooserApplicationSettings.LastDirectoryKey.Data, "Export data into directory", HTMLText.EMPTY);
        ExportDataIntoDirectoryRun run = new ExportDataIntoDirectoryRun(dataBrowser, path);
        JIPipeDesktopRunExecuteUI.runInDialog(getDesktopWorkbench(), this, run);
    }

    private void exportAsFilesCustom() {
        Path path = JIPipeDesktop.saveFile(this, workbench, JIPipeFileChooserApplicationSettings.LastDirectoryKey.Data, "Export data", HTMLText.EMPTY);
        ExportDataWithCustomNameRun run = new ExportDataWithCustomNameRun(dataBrowser, path);
        JIPipeDesktopRunExecuteUI.runInDialog(getDesktopWorkbench(), this, run);
    }

    private void goToRow(int row, int dataAnnotationColumn, boolean force) {
        boolean changed = false;
        if (force || row != currentDataRow || dataAnnotationColumn != currentDataAnnotationColumn) {
            this.currentDataRow = row;
            this.currentDataAnnotationColumn = dataAnnotationColumn;

            // Destroy old browser
            destroyCurrentDataBrowser();

            changed = true;
        }
        if (dataBrowser == null && dataTableBrowser != null) {
            if (currentDataAnnotationColumn >= 0) {
                dataBrowser = dataTableBrowser.browse(currentDataRow, dataTableInfo.getDataAnnotationColumns().get(currentDataAnnotationColumn));
            } else {
                dataBrowser = dataTableBrowser.browse(currentDataRow);
            }
        }
        if (changed) {
            onDataChanged();
        }
    }

    private void destroyCurrentDataBrowser() {
        if (dataBrowser != null) {
            try {
                dataBrowser.close();
            } catch (IOException e) {
                throw new RuntimeException(e);
            } finally {
                dataBrowser = null;
            }
        }
    }

    /**
     * Navigates this window to a 1-based data table row, keeping the current data
     * annotation column. The agent-facing navigation entry point (used by the
     * goto_viewer_row automation operation) around the private {@link #goToRow}.
     * Returns false when the window does not display a data table or the row is out
     * of range; callers that need the distinction check {@link #getDataTableRowCount()}
     * first.
     */
    public boolean navigateToRow(int oneBasedRow) {
        if (dataTableInfo == null || dataTableInfo.getRowCount() == 0) {
            return false;
        }
        int row = oneBasedRow - 1;
        if (row < 0 || row >= dataTableInfo.getRowCount()) {
            return false;
        }
        goToRow(row, currentDataAnnotationColumn, false);
        return true;
    }

    public JIPipeQueuedRunnableExecutor getDownloaderQueue() {
        return downloaderQueue;
    }

    public JIPipeDataBrowser getDataBrowser() {
        return dataBrowser;
    }

    public JIPipeLocalDataTableBrowser getDataTableBrowser() {
        return dataTableBrowser;
    }

    public JIPipeDesktopDockPanel getDockPanel() {
        return dockPanel;
    }

    /**
     * @return The adaptive toolbar of this window (work item #1400)
     */
    public JIPipeDesktopToolBar getToolBar() {
        return toolBar;
    }

    /**
     * @return The Row button of the Data group: a plain position indicator that hosts the row
     * jump menu, or null when the window does not display a data table
     */
    public JButton getRowButton() {
        return rowButton;
    }

    /**
     * Navigates this window to a zero-based data table row. Delegates to the 1-based
     * {@link #navigateToRow(int)}.
     *
     * @param zeroBasedIndex the zero-based row index
     */
    public void goToDataRow(int zeroBasedIndex) {
        navigateToRow(zeroBasedIndex + 1);
    }

    private void goToNextData() {
        if (dataTableInfo != null) {
            goToRow((currentDataRow + 1) % dataTableInfo.getRowCount(), currentDataAnnotationColumn, false);
        }
    }

    private void goToPreviousData() {
        int row = currentDataRow - 1;
        while (row < 0) {
            row += dataTableInfo.getRowCount();
        }
        goToRow(row, currentDataAnnotationColumn, false);
    }

    /**
     * Starts the download of the full data for the current data browser.
     * All enqueued downloads will be cancelled.
     * When the download is finished, the current data viewer is informed about this.
     */
    public void startDownloadFullData() {
        downloaderQueue.cancelAll();
        downloaderQueue.enqueue(new DownloadFullDataRun(dataBrowser, currentDataRow, currentDataAnnotationColumn));
    }

    @Override
    public JIPipeDesktopWorkbench getDesktopWorkbench() {
        return workbench;
    }

    @Override
    public JIPipeWorkbench getWorkbench() {
        return workbench;
    }

    public String getDisplayName() {
        return displayName;
    }

    /**
     * @return The stable id of this window (the viewer_id the automation operations use)
     */
    public String getId() {
        return id;
    }

    /**
     * @return Whether connected AI agents may navigate and close this window
     */
    public boolean isAgentControlled() {
        return agentControlled;
    }

    /**
     * Sets whether connected AI agents may navigate and close this window. Keeps the
     * status bar toggle in sync.
     */
    public void setAgentControlled(boolean agentControlled) {
        this.agentControlled = agentControlled;
        Object button = toggleAgentControl.getFirstComponent();
        if (button instanceof JToggleButton) {
            ((JToggleButton) button).setSelected(agentControlled);
        }
    }

    /**
     * @return The 0-based index of the currently displayed data table row, or -1 when
     * the window does not display a data table
     */
    public int getCurrentDataRow() {
        return currentDataRow;
    }

    /**
     * @return The row count of the displayed data table, or 0 when the window does not
     * display a data table
     */
    public int getDataTableRowCount() {
        return dataTableInfo != null ? dataTableInfo.getRowCount() : 0;
    }

    /**
     * @return The name of the currently displayed data annotation column, or null when
     * no annotation column is selected
     */
    public String getCurrentDataAnnotationColumn() {
        if (dataTableInfo == null || currentDataAnnotationColumn < 0
                || currentDataAnnotationColumn >= dataTableInfo.getDataAnnotationColumns().size()) {
            return null;
        }
        return dataTableInfo.getDataAnnotationColumns().get(currentDataAnnotationColumn);
    }

    public void browseData(JIPipeDataBrowser dataBrowser, String displayName) {
        this.dataBrowser = dataBrowser;
        this.displayName = displayName;
        this.dataTableBrowser = null;
        this.dataTableInfo = null;
        this.dataAnnotations = new ArrayList<>();
        this.currentDataRow = 0;
        this.currentDataAnnotationColumn = -1;
        onDataChanged();
    }

    public void browseDataTable(JIPipeLocalDataTableBrowser dataTableBrowser, int row, String dataAnnotation, String displayName) {
        try {
            JIPipeDataTableInfo info = dataTableBrowser.getDataTableInfo().get();
            this.dataBrowser = null;
            this.displayName = displayName;
            this.dataTableBrowser = dataTableBrowser;
            this.dataTableInfo = info;
            this.dataAnnotations = info.getDataAnnotationColumns();
            goToRow(row, dataAnnotation != null ? this.dataAnnotations.indexOf(dataAnnotation) : -1, false);
        } catch (InterruptedException | ExecutionException e) {
            throw new RuntimeException(e);
        }
    }

    @Override
    public void onRunnableFinished(JIPipeRunnable.FinishedEvent event) {
        if (event.getRun() instanceof DownloadFullDataRun) {
            DownloadFullDataRun run = (DownloadFullDataRun) event.getRun();
            if (run.getData() != null && run.getCurrentDataRow() == currentDataRow && run.getCurrentDataAnnotationColumn() == currentDataAnnotationColumn) {
                if (currentDataViewer != null) {
                    currentDataViewer.onDataDownloaded(run.getData());
                }
            }
            run.setData(null);
        }
    }

    public void revalidateDockLater() {
        Timer timer = new Timer(250, e -> {
            SwingUtilities.invokeLater(() -> {
                dockPanel.updateSizes();
            });
        });
        timer.setRepeats(false);
        timer.start();
    }

    @Override
    public void dispose() {
        // Mirror of JIPipeDesktopProjectWindow#dispose: the window leaves
        // the open set before its content is torn down
        OPEN_WINDOWS.remove(this);
        // Uninstall the per-window command bar (issue #1346, Task 6) before
        // the content teardown: its uninstall closes the overlay
        // defensively (a disposed bar must never leave the shortcut dispatch
        // suspended) and detaches the trigger scope from this window's root
        // pane.
        commandBar.uninstall();
        super.dispose();
        destroyCurrentViewer();
        destroyCurrentDataBrowser();
        // Detach the island toolbar's padding subscriptions from the dock's
        // emitters (work item #1400, round-5 ruling 1), so a dock state save or
        // side visibility change after the window is gone cannot push a re-layout
        // into a disposed toolbar
        dockPanel.getStateSavedEventEmitter().unsubscribe(toolbarPaddingDockStateListener);
        dockPanel.getPanelSideVisibilityChangedEventEmitter().unsubscribe(toolbarPaddingDockSideListener);
        workbench.getProject().getCache().getModifiedEventEmitter().unsubscribe(this);
    }

    /**
     * The island toolbar's padding re-read on the dock's state save (work item #1400,
     * round-5 ruling 1): the dock saves its state (with the new column widths) on every
     * divider drag movement, but the toolbar spans the full window width and so is never
     * resized by the drag, which would not re-read the padding suppliers without this hook.
     */
    private void onToolbarPaddingDockStateSaved(JIPipeDesktopDockPanel.StateSavedEvent event) {
        toolBar.notifyPaddingChanged();
    }

    /**
     * The island toolbar's padding re-read on a dock side visibility change (work item
     * #1400, round-5 ruling 1): a side that is no longer showing contributes no padding,
     * so the island row re-lays out at the supplier's new value.
     */
    private void onToolbarPaddingDockSideVisibilityChanged(JIPipeDesktopDockPanel.PanelSideVisibilityChangedEvent event) {
        toolBar.notifyPaddingChanged();
    }

    @Override
    public void onCacheModified(JIPipeCache.ModifiedEvent event) {
        if (isDisplayingLocallyCachedData() && autoRefreshFromCacheSelected()) {
            refreshFromCacheDebouncer.debounce();
        }
    }

    /**
     * @return Whether the Auto-refresh cache toggle of the Cache group is selected
     */
    private boolean autoRefreshFromCacheSelected() {
        Object button = toggleAutoRefreshFromCache.getFirstComponent();
        return button instanceof JToggleButton && ((JToggleButton) button).isSelected();
    }

    private boolean isDisplayingLocallyCachedData() {
        return getWorkbench().getProject() != null && dataTableBrowser != null && dataTableBrowser.getLocalDataTable() instanceof JIPipeDataSlot && ((JIPipeDataSlot) dataTableBrowser.getLocalDataTable()).getNode() != null;
    }

    public JIPipeCefClientService getCefClientService() {
        return cefClientService;
    }

    public static class DownloadFullDataRun extends DefaultJIPipeRunnable {
        private final JIPipeDataBrowser dataBrowser;
        private final int currentDataRow;
        private final int currentDataAnnotationColumn;
        private JIPipeData data;

        public DownloadFullDataRun(JIPipeDataBrowser dataBrowser, int currentDataRow, int currentDataAnnotationColumn) {
            this.dataBrowser = dataBrowser;
            this.currentDataRow = currentDataRow;
            this.currentDataAnnotationColumn = currentDataAnnotationColumn;
        }

        @Override
        public String getTaskLabel() {
            return "Download full data";
        }

        @Override
        public void run() {
            try {
                data = dataBrowser.getData(JIPipeData.class, getProgressInfo()).get();
            } catch (InterruptedException | ExecutionException e) {
                throw new RuntimeException(e);
            }
        }

        public JIPipeData getData() {
            return data;
        }

        public void setData(JIPipeData data) {
            this.data = data;
        }

        public int getCurrentDataRow() {
            return currentDataRow;
        }

        public int getCurrentDataAnnotationColumn() {
            return currentDataAnnotationColumn;
        }
    }

    private static class ExportDataIntoDirectoryRun extends DefaultJIPipeRunnable {
        private final JIPipeDataBrowser dataBrowser;
        private final Path path;

        public ExportDataIntoDirectoryRun(JIPipeDataBrowser dataBrowser, Path path) {
            this.dataBrowser = dataBrowser;
            this.path = path;
        }

        @Override
        public String getTaskLabel() {
            return "Export data into directory";
        }

        @Override
        public void run() {
            PathUtils.createDirectories(path);
            try {
                JIPipeData data = dataBrowser.getData(JIPipeData.class, getProgressInfo().resolve("Download data")).get();
                data.exportData(new JIPipeFileSystemWriteDataStorage(getProgressInfo(), path), "data", false, getProgressInfo().resolve("Export"));
            } catch (InterruptedException | ExecutionException e) {
                throw new RuntimeException(e);
            }
        }
    }

    private static class ExportDataWithCustomNameRun extends DefaultJIPipeRunnable {
        private final JIPipeDataBrowser dataBrowser;
        private final Path path;

        public ExportDataWithCustomNameRun(JIPipeDataBrowser dataBrowser, Path path) {
            this.dataBrowser = dataBrowser;
            this.path = path;
        }

        @Override
        public String getTaskLabel() {
            return "Export data into directory";
        }

        @Override
        public void run() {
            PathUtils.createDirectories(path.getParent());
            try {
                JIPipeData data = dataBrowser.getData(JIPipeData.class, getProgressInfo().resolve("Download data")).get();
                data.exportData(new JIPipeFileSystemWriteDataStorage(getProgressInfo(), path.getParent()), path.getFileName().toString(), false, getProgressInfo().resolve("Export"));
            } catch (InterruptedException | ExecutionException e) {
                throw new RuntimeException(e);
            }
        }
    }

    private static class ExportDataTableIntoDirectoryRun extends DefaultJIPipeRunnable {
        private final JIPipeDataTableBrowser dataTableBrowser;
        private final Path path;

        public ExportDataTableIntoDirectoryRun(JIPipeDataTableBrowser dataTableBrowser, Path path) {
            this.dataTableBrowser = dataTableBrowser;
            this.path = path;
        }

        @Override
        public String getTaskLabel() {
            return "Export data table into directory";
        }

        @Override
        public void run() {
            PathUtils.createDirectories(path);
            try {
                JIPipeDataTable dataTable = dataTableBrowser.getDataTable(getProgressInfo().resolve("Download data table")).get();
                dataTable.exportData(new JIPipeFileSystemWriteDataStorage(getProgressInfo(), path), "data", false, getProgressInfo().resolve("Export"));
            } catch (InterruptedException | ExecutionException e) {
                throw new RuntimeException(e);
            }
        }
    }

    private static class ExportDataTableToZipRun extends DefaultJIPipeRunnable {
        private final JIPipeDataTableBrowser dataTableBrowser;
        private final Path path;

        public ExportDataTableToZipRun(JIPipeDataTableBrowser dataTableBrowser, Path path) {
            this.dataTableBrowser = dataTableBrowser;
            this.path = path;
        }

        @Override
        public String getTaskLabel() {
            return "Export data table to ZIP";
        }

        @Override
        public void run() {
            PathUtils.createDirectories(path.getParent());
            try (JIPipeZIPWriteDataStorage storage = new JIPipeZIPWriteDataStorage(getProgressInfo().resolve("Storage"), path)) {
                JIPipeDataTable dataTable = dataTableBrowser.getDataTable(getProgressInfo().resolve("Download data table")).get();
                dataTable.exportData(storage, "data", false, getProgressInfo().resolve("Export"));
            } catch (IOException | InterruptedException | ExecutionException e) {
                throw new RuntimeException(e);
            }
        }
    }
}
