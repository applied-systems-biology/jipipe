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

package org.hkijena.jipipe.desktop.app;

import net.imagej.ui.swing.updater.ImageJUpdater;
import net.java.balloontip.BalloonTip;
import net.java.balloontip.styles.EdgedBalloonStyle;
import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.api.JIPipeProgressInfo;
import org.hkijena.jipipe.api.JIPipeWorkbench;
import org.hkijena.jipipe.api.compartments.algorithms.JIPipeProjectCompartment;
import org.hkijena.jipipe.api.data.thumbnails.JIPipeThumbnailGenerationQueue;
import org.hkijena.jipipe.api.environments.JIPipeEnvironment;
import org.hkijena.jipipe.api.environments.JIPipeEnvironmentConfigurationCache;
import org.hkijena.jipipe.api.environments.JIPipeEnvironmentConfigurator;
import org.hkijena.jipipe.api.events.AbstractJIPipeEvent;
import org.hkijena.jipipe.api.events.JIPipeEventEmitter;
import org.hkijena.jipipe.api.nodes.JIPipeGraph;
import org.hkijena.jipipe.api.nodes.JIPipeGraphNode;
import org.hkijena.jipipe.api.nodes.database.JIPipeNodeDatabase;
import org.hkijena.jipipe.api.notifications.JIPipeNotificationInbox;
import org.hkijena.jipipe.api.parameters.JIPipeParameterCollection;
import org.hkijena.jipipe.api.project.JIPipeArchiveProjectToDirectoryRun;
import org.hkijena.jipipe.api.project.JIPipeArchiveProjectToZIPRun;
import org.hkijena.jipipe.api.project.JIPipeProject;
import org.hkijena.jipipe.api.acp.AcpAgentRuntime;
import org.hkijena.jipipe.api.acp.AcpAgentContextDirectories;
import org.hkijena.jipipe.api.acp.AcpLaunchConfig;
import org.hkijena.jipipe.api.acp.AcpSessionActivity;
import org.hkijena.jipipe.api.acp.AcpSessionRecord;
import org.hkijena.jipipe.api.acp.AcpTranscriptEntry;
import org.hkijena.jipipe.api.acp.AcpTranscriptEntryType;
import org.hkijena.jipipe.api.project.jipx.JIPipeProjectFairCheck;
import org.hkijena.jipipe.api.run.JIPipeQueuedRunnableExecutor;
import org.hkijena.jipipe.api.service.events.JIPipePluginRegisteredEvent;
import org.hkijena.jipipe.api.service.events.JIPipePluginRegisteredEventListener;
import org.hkijena.jipipe.api.settings.SettingsScope;
import org.hkijena.jipipe.api.shortcuts.JIPipeShortcutActions;
import org.hkijena.jipipe.api.shortcuts.JIPipeShortcutRegistry;
import org.hkijena.jipipe.api.shortcuts.JIPipeShortcutSettings;
import org.hkijena.jipipe.api.shortcuts.KeymapSettings;
import org.hkijena.jipipe.api.validation.JIPipeValidationReport;
import org.hkijena.jipipe.desktop.JIPipeDesktop;
import org.hkijena.jipipe.desktop.api.JIPipeMenuExtensionTarget;
import org.hkijena.jipipe.desktop.app.backups.JIPipeDesktopBackupManagerPanel;
import org.hkijena.jipipe.desktop.app.shortcuts.JIPipeDesktopShortcutDispatcher;
import org.hkijena.jipipe.desktop.app.cache.JIPipeDesktopCacheBrowserUI;
import org.hkijena.jipipe.desktop.app.cache.JIPipeDesktopCacheManagerUI;
import org.hkijena.jipipe.desktop.app.components.JIPipeDesktopAuthorProfileButton;
import org.hkijena.jipipe.desktop.app.components.JIPipeDesktopProjectSaveManagerButton;
import org.hkijena.jipipe.desktop.app.customizer.JIPipeDesktopThemeManager;
import org.hkijena.jipipe.desktop.app.documentation.JIPipeDataTypeCompendiumUI;
import org.hkijena.jipipe.desktop.app.documentation.JIPipeDesktopAlgorithmCompendiumUI;
import org.hkijena.jipipe.desktop.app.documentation.JIPipeDesktopWelcomePanel;
import org.hkijena.jipipe.api.acp.AcpAttachment;
import org.hkijena.jipipe.desktop.app.automation.JIPipeDesktopMCPIntegration;
import org.hkijena.jipipe.desktop.app.automation.MCPCallEvent;
import org.hkijena.jipipe.desktop.app.automation.MCPCallEventListener;
import org.hkijena.jipipe.desktop.app.ai.assistant.JIPipeDesktopAIAssistantPanel;
import org.hkijena.jipipe.desktop.app.ai.assistant.JIPipeDesktopAcpElicitationPresenter;
import org.hkijena.jipipe.desktop.app.ai.assistant.JIPipeDesktopAcpPermissionPresenter;
import org.hkijena.jipipe.desktop.app.grapheditor.commons.JIPipeDesktopGraphEditorUI;
import org.hkijena.jipipe.desktop.app.grapheditor.flavors.compartments.JIPipeDesktopCompartmentsGraphEditorUI;
import org.hkijena.jipipe.desktop.app.grapheditor.flavors.pipeline.JIPipeDesktopPipelineGraphEditorUI;
import org.hkijena.jipipe.desktop.app.history.JIPipeDesktopDocumentHistoryPanel;
import org.hkijena.jipipe.desktop.app.plugins.JIPipeDesktopPluginValidityCheckerPanel;
import org.hkijena.jipipe.desktop.app.plugins.artifactsmanager.JIPipeDesktopArtifactManagerUI;
import org.hkijena.jipipe.desktop.app.plugins.pluginsmanager.JIPipeDesktopPluginManagerUI;
import org.hkijena.jipipe.desktop.app.project.JIPipeDesktopJIPipeProjectTabMetadata;
import org.hkijena.jipipe.desktop.app.project.JIPipeDesktopLoadResultDirectoryIntoCacheRun;
import org.hkijena.jipipe.desktop.app.project.JIPipeDesktopLoadResultZipIntoCacheRun;
import org.hkijena.jipipe.desktop.app.quickrun.JIPipeDesktopQuickRun;
import org.hkijena.jipipe.desktop.app.quickrun.JIPipeDesktopQuickRunSettings;
import org.hkijena.jipipe.desktop.app.running.JIPipeDesktopRunExecuteUI;
import org.hkijena.jipipe.desktop.app.running.JIPipeDesktopRunNextWindow;
import org.hkijena.jipipe.desktop.app.running.logs.JIPipeDesktopLogViewer;
import org.hkijena.jipipe.desktop.app.running.logs.JIPipeDesktopRunnableLogsButton;
import org.hkijena.jipipe.desktop.app.running.logs.JIPipeDesktopRunnableLogsCollection;
import org.hkijena.jipipe.desktop.app.running.queue.JIPipeDesktopRunnableBackgroundQueuesIndicator;
import org.hkijena.jipipe.desktop.app.running.queue.JIPipeDesktopRunnableQueueButton;
import org.hkijena.jipipe.desktop.app.running.queue.JIPipeDesktopRunnableQueueNotifier;
import org.hkijena.jipipe.desktop.app.settings.JIPipeDesktopAppearanceSection;
import org.hkijena.jipipe.desktop.app.settings.JIPipeDesktopProjectOverviewUI;
import org.hkijena.jipipe.desktop.app.settings.JIPipeDesktopRawSettingsSection;
import org.hkijena.jipipe.desktop.app.settings.JIPipeDesktopSettingsTab;
import org.hkijena.jipipe.desktop.commons.components.SplitButton;
import org.hkijena.jipipe.desktop.commons.components.ai.JIPipeDesktopAgentTermsDialog;
import org.hkijena.jipipe.desktop.commons.components.ai.statusbar.JIPipeDesktopAIManager;
import org.hkijena.jipipe.desktop.commons.components.markup.JIPipeDesktopMarkdownReader;
import org.hkijena.jipipe.desktop.commons.components.project.JIPipeDesktopAccelerationOptionsControl;
import org.hkijena.jipipe.desktop.commons.components.project.JIPipeDesktopArtifactsOptionsControl;
import org.hkijena.jipipe.desktop.commons.components.project.JIPipeDesktopRecentProjectsMenu;
import org.hkijena.jipipe.desktop.commons.components.servers.JIPipeDesktopServerStatusControl;
import org.hkijena.jipipe.desktop.commons.components.statusbar.JIPipeDesktopStatusBarLayout;
import org.hkijena.jipipe.desktop.commons.components.support.JIPipeDesktopSupportAssistantWindow;
import org.hkijena.jipipe.desktop.commons.components.tabs.JIPipeDesktopTabPane;
import org.hkijena.jipipe.desktop.commons.components.tools.JIPipeDesktopMemoryManager;
import org.hkijena.jipipe.desktop.commons.components.validation.JIPipeDesktopReloadableValidityChecker;
import org.hkijena.jipipe.desktop.commons.dialogs.Button;
import org.hkijena.jipipe.desktop.commons.dialogs.JIPipeDesktopDialogs;
import org.hkijena.jipipe.desktop.commons.notifications.JIPipeDesktopNotificationButton;
import org.hkijena.jipipe.desktop.commons.notifications.JIPipeDesktopWorkbenchNotificationInboxUI;
import org.hkijena.jipipe.plugins.ai.AIApplicationSettings;
import org.hkijena.jipipe.plugins.cef.JIPipeCefClientService;
import org.hkijena.jipipe.plugins.parameters.library.markup.HTMLText;
import org.hkijena.jipipe.plugins.parameters.library.markup.MarkdownText;
import org.hkijena.jipipe.plugins.settings.application.*;
import org.hkijena.jipipe.plugins.statistics.settings.JIPipeStatisticsApplicationSettings;
import org.hkijena.jipipe.plugins.statistics.ui.JIPipeDesktopStatisticsButton;
import org.hkijena.jipipe.plugins.statistics.ui.JIPipeDesktopStatisticsUI;
import org.hkijena.jipipe.utils.*;
import org.hkijena.jipipe.utils.json.JsonUtils;
import org.hkijena.jipipe.utils.ui.JIPipeDesktopDockPanel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.scijava.Disposable;
import org.jdesktop.swingx.JXStatusBar;
import org.jdesktop.swingx.plaf.basic.BasicStatusBarUI;
import org.scijava.Context;

import javax.swing.*;
import javax.swing.Timer;
import java.awt.*;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.net.URI;
import java.nio.file.Files;
import java.lang.ref.WeakReference;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * UI around an {@link JIPipeProject}
 */
public class JIPipeDesktopProjectWorkbench extends JPanel implements JIPipeDesktopWorkbench, JIPipeProject.CompartmentRemovedEventListener, JIPipePluginRegisteredEventListener, Disposable {

    private static final Logger logger = LoggerFactory.getLogger(JIPipeDesktopProjectWorkbench.class);

    public static final String TAB_INTRODUCTION = "INTRODUCTION";
    public static final String TAB_LICENSE = "LICENSE";
    public static final String TAB_COMPARTMENT_EDITOR = "COMPARTMENT_EDITOR";
    public static final String TAB_VALIDITY_CHECK = "VALIDITY_CHECK";
    public static final String TAB_PLUGIN_VALIDITY_CHECK = "PLUGIN_VALIDITY_CHECK";
    public static final String TAB_NOTIFICATIONS = "NOTIFICATIONS";
    public static final String TAB_PROJECT_OVERVIEW = "PROJECT_OVERVIEW";
    public static final String TAB_STATISTICS = "STATISTICS";
    public static final String TAB_LOG = "LOG";
    public static final String TAB_SETTINGS = "SETTINGS";
    public static final String TAB_DOCUMENT_HISTORY = "DOCUMENT_HISTORY";
    private final JIPipeDesktopProjectWindow window;
    private final JIPipeProject project;
    private final Context context;
    private final JIPipeNotificationInbox notificationInbox = new JIPipeNotificationInbox();
    private final JIPipeDesktopNotificationButton notificationButton = new JIPipeDesktopNotificationButton(this);
    private final Map<JIPipeGraphNode, Timer> algorithmUpdateTimers = new WeakHashMap<>();
    private final JIPipeNodeDatabase nodeDatabase;
    private final ProjectSavedEventEmitter projectSavedEventEmitter = new ProjectSavedEventEmitter();
    private final ProjectSavingEventEmitter projectSavingEventEmitter = new ProjectSavingEventEmitter();
    public JIPipeDesktopTabPane documentTabPane;
    /**
     * Whether {@link #dispose()} already ran (it is idempotent; the window
     * creates a fresh workbench per project, but a double dispose must be safe).
     */
    private boolean disposed;
    /**
     * The live subscription over the keymap settings, kept so
     * {@link #dispose()} can release it. The dispatcher already rebuilds its
     * stroke maps on keymap changes; this subscription re-applies the menu
     * accelerators, which are a display-only convenience.
     */
    private Consumer<KeymapSettings> keymapBindingSubscriber;
    /**
     * The status text sink installed in the shortcut dispatcher for this
     * workbench; kept as a field so {@link #dispose()} can remove it only
     * when this workbench still owns it (several project windows may be
     * open at once).
     */
    private Consumer<String> shortcutStatusSink;
    /**
     * The Project menu items whose accelerators are driven by the shortcut
     * registry, keyed by their action id (New, Open, Save, Save as).
     */
    private final Map<String, JMenuItem> shortcutMenuItems = new LinkedHashMap<>();
    private JLabel statusText;
    private JIPipeDesktopReloadableValidityChecker validityCheckerPanel;
    private JIPipeDesktopPluginValidityCheckerPanel pluginValidityCheckerPanel;
    private boolean projectModified;
    /**
     * The project metadata's JSON at the last clean (loaded or saved) state,
     * the reference for the metadata commit guard in the constructor (feature
     * #1416 follow-up): the parameter-access commit path of the Project-metadata
     * settings sheet carries no old value in its event, so the guard compares
     * the current metadata JSON against this snapshot instead. Reset whenever
     * the project becomes clean again ({@link #setProjectModified(boolean)}),
     * so reverts compare correctly against the saved state.
     */
    private String metadataCleanSnapshot;
    private JButton openProjectOverviewButton;
    /**
     * The status bar of this workbench. Held as a field so the live AI feature toggle
     * can add/remove the unified AI item ({@link #updateAiStatusBarItem()}).
     */
    private JXStatusBar statusBar;
    /**
     * The adaptive layout of the status bar (issue #1482): ellipsizes the status
     * message and degrades the collapsible controls to icon-only, so the right-hand
     * controls (and their notification bubbles) are never pushed off-screen. Held as
     * a field so {@link #sendStatusBarText(String)} can update the full message.
     */
    private JIPipeDesktopStatusBarLayout statusBarLayout;
    /**
     * The unified AI status bar item, or null while the AI feature is disabled. The AI
     * toggle adds/removes it live ({@link #updateAiStatusBarItem()}): a user who turned
     * AI off does not keep seeing the AI/MCP item.
     */
    private JIPipeDesktopAIManager aiStatusBarItem;
    /**
     * The status bar item the unified AI item sits before (the memory meter); the
     * anchor keeps the item order stable across live add/remove cycles.
     */
    private JIPipeDesktopMemoryManager aiStatusBarItemAnchor;
    /**
     * The ACP agent runtime of this workbench (one shared {@code AcpConnectionManager}
     * + {@code AcpSessionManager} per project window, so every AI panel of the
     * workbench - pipeline editor, compartments editor, project overview - opens
     * sessions on the SAME shared connections and the transcript is not appended
     * twice). Created lazily on first use (the EDT, from an AI panel) and
     * shut down in {@link #dispose()}.
     */
    private AcpAgentRuntime acpAgentRuntime;
    /**
     * The id of the project's current agent session record, or null. Published
     * by any AI panel's open (a session opening in one tab makes it current for
     * the whole project) and adopted by panels on creation and front-tab
     * activation. "Back to session list" is a view action and does not clear
     * it. Cleared in {@link #dispose()} with the ACP runtime.
     */
    private volatile String currentAcpSessionId;

    /**
     * This workbench's MCP call sink on the integration's call events, held
     * as a stable object so the add ({@link #initialize}) and the remove
     * ({@link #dispose()}) use the SAME reference. ONE sink per window: every
     * AI panel of this window shows the same current session, so a per-panel
     * subscription would append one transcript entry per live panel per
     * dispatch (persisted duplicates). The sink records into the project's
     * current session record - the authoritative pointer
     * {@link #getCurrentAcpSessionRecord} resolves.
     */
    private final MCPCallEventListener mcpCallSink = this::onMCPCall;

    /**
     * The desktop permission presenter of this workbench (task 13): the UI that
     * shows the agent's permission requests. Created together with the ACP
     * runtime (lazily, on the EDT) and wired into the runtime's connection
     * manager; disposed in {@link #dispose()} with the runtime.
     */
    private JIPipeDesktopAcpPermissionPresenter acpPermissionPresenter;

    /**
     * The desktop elicitation presenter (the agent's {@code elicitation/create}
     * questions): created with the permission presenter, wired into the
     * runtime's connection manager the same way; disposed in
     * {@link #dispose()} with the runtime.
     */
    private JIPipeDesktopAcpElicitationPresenter acpElicitationPresenter;
    /**
     * The short-lived daemon thread running this workbench's ACP runtime
     * shutdown (set by {@link #dispose()}). Exposed so an orderly app-exit
     * path can join it with a bounded wait (the shutdown is off-EDT, so the
     * exit must not halt the JVM before the agent processes are reaped).
     */
    private volatile Thread acpShutdownThread;
    /**
     * The AI panels' update sinks of this workbench, fanned out by the one
     * session-manager {@code onUpdate} subscription (each panel filters by its
     * own active session record). A workbench can host several AI panels
     * simultaneously, so the list is copy-on-write (no external locking).
     */
    private final java.util.concurrent.CopyOnWriteArrayList<Consumer<AcpTranscriptEntry>> acpSessionListeners =
            new java.util.concurrent.CopyOnWriteArrayList<>();
    /**
     * The live "Enable AI functionality" toggle listener. The settings sheet is a
     * global singleton that outlives every workbench, so the subscription must be
     * weak and the listener must be a reachable field (a temporary lambda could be
     * collected before it is ever invoked). Marshals to the EDT.
     */
    private final JIPipeParameterCollection.ParameterChangedEventListener aiSettingListener = event -> {
        if ("enable-ai".equals(event.getKey())) {
            SwingUtilities.invokeLater(this::updateAiStatusBarItem);
        }
    };
    /**
     * The publish toolbar button (feature #753). Only created when the
     * publish menu has at least one entry. Carries the static FAIR badge:
     * the share icon when FAIR-complete, the warning emblem when metadata
     * needs work.
     */
    private JButton publishProjectButton;

    /**
     * @param window           Parent window
     * @param context          SciJava context
     * @param project          The project
     * @param showIntroduction whether to show the introduction
     * @param isNewProject     if the project is an empty project
     */
    public JIPipeDesktopProjectWorkbench(JIPipeDesktopProjectWindow window, Context context, JIPipeProject project, boolean showIntroduction, boolean isNewProject) {
        this.window = window;
        this.project = project;
        this.context = context;
        this.nodeDatabase = new JIPipeNodeDatabase(project);
        initialize(showIntroduction, isNewProject);

        // Receive the shortcut dispatcher's status text (chord hints, the
        // "Executed: ..." confirmation) in this workbench's status bar; the
        // sink is removed again in dispose() when this workbench still owns
        // it.
        shortcutStatusSink = this::sendStatusBarText;
        JIPipeDesktopShortcutDispatcher.setStatusTextSink(shortcutStatusSink);

        // Keep the menu accelerators in sync with the keymap: the menu
        // accelerators are display-only, the dispatcher fires the actions.
        keymapBindingSubscriber = settings -> applyMenuAccelerators();
        JIPipeShortcutSettings.binding().subscribe(keymapBindingSubscriber);

        // Feature #753: recompute the publish button's static FAIR badge when
        // project metadata changes and on open/load (the initial call below).
        //  - The parameter-access commit path (JIPipeReflectionParameterAccess.set,
        //    used by the Project-metadata settings sheet) fires a ParameterChangedEvent
        //    on the metadata emitter for BOTH scalar fields (license, summary) and the
        //    authors list (verified empirically: the list editor's access.set fires it
        //    even though it mutates the JIPipeListParameter in place).
        //  - JIPipeProject#addAuthorsFromGlobalList (auto-save) mutates the authors
        //    list in place and fires NO emitter, so we ALSO subscribe to the
        //    dedicated authors-changed emitter that it fires (guarded to no-ops).
        // We do NOT use the parameter-structure-changed emitter: it never fires for
        // the fields the badge cares about (no registerSubParameter is wired for
        // authors, and list mutation is a plain ArrayList change).
        // Strong lambdas (like the adjacent graph-changed watchers below) are
        // correct and leak-free: the workbench, project and window form one GC-able
        // cluster that dies together. A weak lambda would be unsafe (the temporary
        // lambda can be collected before it is ever invoked, silently dropping the
        // subscription). The recompute hops to the EDT so a future off-EDT metadata
        // commit cannot touch the publish button from a worker thread.
        project.getMetadata().getParameterChangedEventEmitter().subscribeLambda((emitter, event) -> SwingUtilities.invokeLater(this::updatePublishFairBadge));
        project.getMetadata().getAuthorsChangedEventEmitter().subscribeLambda((emitter, event) -> SwingUtilities.invokeLater(this::updatePublishFairBadge));
        // Any actual metadata change (feature #1416: the automation layer's
        // set_project_metadata, or the auto-save author merge) marks the project
        // modified - the graph-changed watchers below are the equivalent for
        // graph writes
        project.getMetadata().getMetadataChangedEventEmitter().subscribeLambda((emitter, event) -> SwingUtilities.invokeLater(() -> setProjectModified(true)));
        // Manual metadata edits committed through the project settings sheet's
        // parameter editors fire the parameter-changed emitter (reflection
        // parameter access). The event carries no old value, so the guard
        // compares the metadata JSON against the snapshot of the last clean
        // state: a commit that changes nothing (retried keystroke, focus loss
        // without change) does not spam the modified flag (#753 pattern,
        // consumer-side). Feature #1416 follow-up.
        metadataCleanSnapshot = JsonUtils.toJsonString(project.getMetadata());
        project.getMetadata().getParameterChangedEventEmitter().subscribeLambda((emitter, event) -> SwingUtilities.invokeLater(() -> {
            String current = JsonUtils.toJsonString(project.getMetadata());
            if (!current.equals(metadataCleanSnapshot)) {
                setProjectModified(true);
            }
        }));
        updatePublishFairBadge();

        project.getCompartmentRemovedEventEmitter().subscribe(this);
        JIPipe.getInstance().getExtensionRegisteredEventEmitter().subscribeWeak(this);

        validatePlugins(true);

        restoreStandardTabs(showIntroduction, isNewProject);
        if (JIPipeProjectDefaultsApplicationSettings.getInstance().isRestoreTabs()) {
            restoreTabs(isNewProject);
        }
        if (JIPipeGeneralUIApplicationSettings.getInstance().isShowIntroduction() && showIntroduction) {
            documentTabPane.selectSingletonTab(TAB_INTRODUCTION);
        }

        // Register modification state watchers
        project.getGraph().getGraphChangedEventEmitter().subscribeLambda((emitter, event) -> setProjectModified(true));
        project.getCompartmentGraph().getGraphChangedEventEmitter().subscribeLambda((emitter, event) -> setProjectModified(true));

        // Install the run notifier
        JIPipeDesktopRunnableQueueNotifier.install();

        // Start indexing
        nodeDatabase.rebuildImmediately();

        // Do cleanup
        if (JIPipeRuntimeApplicationSettings.getInstance().isAutoCleanOldTemporaryDirectories()) {
            JIPipe.getInstance().getCleanup().scheduleProjectTemporaryFilesCleanup(project);
        }
    }


    /**
     * Attempts to find a workbench
     *
     * @param graph  the graph
     * @param orElse if no workbench could be found
     * @return the workbench
     */
    public static JIPipeDesktopProjectWorkbench tryFindProjectWorkbench(JIPipeGraph graph, JIPipeWorkbench orElse) {
        JIPipeProject project = graph.getAttachment(JIPipeProject.class);
        if (project != null) {
            JIPipeDesktopProjectWindow window = JIPipeDesktopProjectWindow.getWindowFor(project);
            if (window != null) {
                return window.getProjectWorkbench();
            }
        }
        if (orElse instanceof JIPipeDesktopProjectWorkbench) {
            return (JIPipeDesktopProjectWorkbench) orElse;
        } else {
            return null;
        }
    }

    public static boolean canAddOrDeleteNodes(JIPipeWorkbench workbench) {
        if (workbench instanceof JIPipeDesktopProjectWorkbench) {
            JIPipeProject project = workbench.getProject();
            if (project.getMetadata().getPermissions().isPreventAddingDeletingNodes()) {
                workbench.showMessageDialog("Deleting nodes & compartments is disabled for this project. " +
                                "\n\nIf this is not intentional, change this setting in Project > Project settings > Prevent adding/deleting nodes",
                        "Permissions denied");
                return false;
            }
        }
        return true;
    }

    public static boolean canModifySlots(JIPipeWorkbench workbench) {
        if (workbench instanceof JIPipeDesktopProjectWorkbench) {
            JIPipeProject project = ((JIPipeDesktopProjectWorkbench) workbench).getProject();
            if (project.getMetadata().getPermissions().isPreventModifyingSlots()) {
                workbench.showMessageDialog("Modifying slots is disabled for this project. " +
                                "\n\nIf this is not intentional, change this setting in Project > Project settings > Prevent modifying slots",
                        "Permissions denied");
                return false;
            }
        }
        return true;
    }

    public JIPipeNodeDatabase getNodeDatabase() {
        return nodeDatabase;
    }

    public void restoreStandardTabs(boolean showIntroduction, boolean isNewProject) {
        if (JIPipeGeneralUIApplicationSettings.getInstance().isShowIntroduction() && showIntroduction)
            documentTabPane.selectSingletonTab(TAB_INTRODUCTION);
        else {
            if (JIPipeGeneralUIApplicationSettings.getInstance().isShowProjectInfo() && !isNewProject) {
                documentTabPane.selectSingletonTab(TAB_PROJECT_OVERVIEW);
            } else {
                documentTabPane.selectSingletonTab(TAB_COMPARTMENT_EDITOR);
            }
        }
    }

    private void restoreTabs(boolean isNewProject) {
        if (isNewProject || !JIPipeGeneralUIApplicationSettings.getInstance().isSwitchToProjectInfoOnUnknownProject()) {
            restoreTabsFromProjectMetadata();
        } else {
            if (!project.getMetadata().hasKnownGlobalAuthor()) {
                documentTabPane.closeAllTabs(false);
                documentTabPane.selectSingletonTab(TAB_COMPARTMENT_EDITOR);
                documentTabPane.selectSingletonTab(TAB_PROJECT_OVERVIEW);

                // Display message popup for the user
                EdgedBalloonStyle style = new EdgedBalloonStyle(UIManager.getColor("TextField.background"), ThemeUtils.getCurrentStyle().getPrimaryColor());
                JPanel content = new JPanel(new BorderLayout(8, 8));
                content.setOpaque(false);
                content.add(UIUtils.createJLabel("JIPipe switched you to the project overview", 16), BorderLayout.NORTH);
                content.add(new JLabel("<html>" +
                        "You are not in the list of project authors, so JIPipe assumed that you are new to this project.<br/>" +
                        "<i>If you setup yourself as an author (see status bar), projects are automatically tagged with<br/>" +
                        "your info on saving them.</i></html>"), BorderLayout.CENTER);
                JPanel buttons = UIUtils.boxHorizontal();
                buttons.setOpaque(false);
                content.add(buttons, BorderLayout.SOUTH);
                BalloonTip balloonTip = new BalloonTip(
                        openProjectOverviewButton,
                        content,
                        style,
                        BalloonTip.Orientation.LEFT_ABOVE,
                        BalloonTip.AttachLocation.ALIGNED,
                        30, 10,
                        true
                );
                balloonTip.setVisible(false);

                buttons.add(UIUtils.createButton("Never do this again", JIPipe.RESOURCES.getIcon16("actions/cancel.png"), () -> {
                    balloonTip.closeBalloon();
                    JIPipeGeneralUIApplicationSettings.getInstance().setSwitchToProjectInfoOnUnknownProject(false);
                    JIPipe.getInstance().getApplicationSettings().saveLater();
                    restoreTabsFromProjectMetadata();
                }));
                buttons.add(Box.createHorizontalGlue());
                buttons.add(UIUtils.createButton("This is my project", JIPipe.RESOURCES.getIcon16("actions/im-user-online.png"), () -> {
                    balloonTip.closeBalloon();
                    restoreTabsFromProjectMetadata();

                    if (!JIPipeProjectAuthorsApplicationSettings.getInstance().isConfigured()) {
                        if (JIPipeDesktopDialogs.confirm(this, "Missing author information", "<html>You did not setup the application-wide authors yet,<br/>" +
                                        "meaning that JIPipe will be unable to associate your projects to you.<br/><br/>" +
                                        "Do you want to setup the authors now (you only need to do this once!)?</html>")) {
                            openSettingsSection(SettingsScope.APPLICATION, "org.hkijena.jipipe:project-authors");
                        }
                    } else {
                        if (JIPipeDesktopDialogs.confirm(this, "Update author information", "<html>The project needs to be saved to update the author information.<br/>" +
                                        "Do you want to save the project now?</html>")) {
                            getProjectWindow().saveProjectAs(true, true);
                        }
                    }
                }));
                buttons.add(UIUtils.createButton("Thanks!", JIPipe.RESOURCES.getIcon16("actions/checkbox.png"), balloonTip::closeBalloon));

                JButton closeButton = new JButton(JIPipe.RESOURCES.getIcon16("actions/window-close.png"));
                closeButton.setBorder(BorderFactory.createEmptyBorder(4, 4, 4, 4));
                closeButton.setOpaque(false);
                balloonTip.setCloseButton(closeButton, false);

                UIUtils.invokeMuchLater(500, () -> {
                    getProjectWindow().registerBalloon(balloonTip);
                    balloonTip.setVisible(true);
                });
            } else {
                // Author is known. Proceed as usual.
                restoreTabsFromProjectMetadata();
            }
        }
    }

    private void restoreTabsFromProjectMetadata() {
        if (project.getMetadata().isRestoreTabs()) {
            try {
                Object metadata = project.getAdditionalMetadata().getOrDefault(JIPipeDesktopJIPipeProjectTabMetadata.METADATA_KEY, null);
                if (metadata instanceof JIPipeDesktopJIPipeProjectTabMetadata) {
                    ((JIPipeDesktopJIPipeProjectTabMetadata) metadata).restore(this);
                }
            } catch (Exception e) {
                e.printStackTrace();
            }

            // Prevent "Getting started" tab
            if (TAB_INTRODUCTION.equals(documentTabPane.getCurrentlySelectedSingletonTabId())) {
                documentTabPane.selectSingletonTab(TAB_COMPARTMENT_EDITOR);
                documentTabPane.selectSingletonTab(TAB_PROJECT_OVERVIEW);
            }

        } else {
            documentTabPane.selectSingletonTab(TAB_COMPARTMENT_EDITOR);
            documentTabPane.selectSingletonTab(TAB_PROJECT_OVERVIEW);
        }
    }

    private void initialize(boolean showIntroduction, boolean isNewProject) {
        setLayout(new BorderLayout());
        setBackground(ThemeUtils.getCurrentStyle().getWindowBackground());

        // Initialize JIPipe logger
        JIPipeDesktopRunnableLogsCollection.getInstance();

        documentTabPane = new JIPipeDesktopTabPane(true, JIPipeDesktopTabPane.Style.TopPill);
        documentTabPane.getTabbedPane().addChangeListener(e -> onDocumentTabSelectionChanged());
        // Commit point of the parameter journal: switching document tabs flushes any open
        // parameter burst into the history journal, so the surface the user leaves is
        // recorded before the next one is shown (strong lambda: the workbench, project,
        // and tab pane form one GC-able cluster that dies together)
        documentTabPane.getTabActivatedEventEmitter().subscribeLambda((source, event) -> {
            if (project != null) {
                project.flushParameterHistory();
            }
        });
        // The single MCP call recorder of this window (see mcpCallSink): weak
        // subscription, so the closed window's workbench is collected instead
        // of lingering on the static emitter.
        JIPipeDesktopMCPIntegration.CALL_EVENTS.subscribeWeak(mcpCallSink);
        documentTabPane.setTabPanelBorder(BorderFactory.createEmptyBorder(12, 4, 12, 4));
        documentTabPane.registerSingletonTab(TAB_INTRODUCTION,
                "Getting started",
                JIPipe.RESOURCES.getIcon16("actions/help-info.png"),
                () -> new JIPipeDesktopWelcomePanel(this),
                (JIPipeGeneralUIApplicationSettings.getInstance().isShowIntroduction() && showIntroduction) ? JIPipeDesktopTabPane.SingletonTabMode.Present : JIPipeDesktopTabPane.SingletonTabMode.Hidden);
        documentTabPane.registerSingletonTab(TAB_PROJECT_OVERVIEW,
                "Project overview",
                JIPipe.RESOURCES.getIcon16("actions/view-list-icons.png"),
                () -> new JIPipeDesktopProjectOverviewUI(this),
                (JIPipeGeneralUIApplicationSettings.getInstance().isShowProjectInfo() && !isNewProject) ? JIPipeDesktopTabPane.SingletonTabMode.Present : JIPipeDesktopTabPane.SingletonTabMode.Hidden);
        documentTabPane.registerSingletonTab(TAB_LICENSE,
                "License",
                JIPipe.RESOURCES.getIcon16("actions/license.png"),
                () -> UIUtils.wrapInIslandPanelIfNeeded(new JIPipeDesktopMarkdownReader(true, MarkdownText.fromPluginResource("documentation/license.md", new HashMap<>()))),
                JIPipeDesktopTabPane.SingletonTabMode.Hidden);
        documentTabPane.registerSingletonTab(TAB_COMPARTMENT_EDITOR,
                "Compartments",
                JIPipe.RESOURCES.getIcon16("actions/graph-compartments.png"),
                () -> new JIPipeDesktopCompartmentsGraphEditorUI(this),
                JIPipeDesktopTabPane.SingletonTabMode.Hidden);
        validityCheckerPanel = new JIPipeDesktopReloadableValidityChecker(this, project);
        documentTabPane.registerSingletonTab(TAB_VALIDITY_CHECK,
                "Project validation",
                JIPipe.RESOURCES.getIcon16("actions/checkmark.png"),
                () -> validityCheckerPanel,
                JIPipeDesktopTabPane.SingletonTabMode.Hidden);
        pluginValidityCheckerPanel = new JIPipeDesktopPluginValidityCheckerPanel(this);
        documentTabPane.registerSingletonTab(TAB_PLUGIN_VALIDITY_CHECK,
                "Plugin validation",
                JIPipe.RESOURCES.getIcon16("actions/plugins.png"),
                () -> pluginValidityCheckerPanel,
                JIPipeDesktopTabPane.SingletonTabMode.Hidden);
        documentTabPane.registerSingletonTab(TAB_LOG,
                "Log viewer",
                JIPipe.RESOURCES.getIcon16("actions/show_log.png"),
                () -> new JIPipeDesktopLogViewer(this),
                JIPipeDesktopTabPane.SingletonTabMode.Hidden);
        documentTabPane.registerSingletonTab(TAB_NOTIFICATIONS,
                "Notifications",
                JIPipe.RESOURCES.getIcon16("emblems/warning.png"),
                () -> new JIPipeDesktopWorkbenchNotificationInboxUI(this),
                JIPipeDesktopTabPane.SingletonTabMode.Hidden);
        documentTabPane.registerSingletonTab(TAB_STATISTICS,
                "Statistics",
                JIPipe.RESOURCES.getIcon16("actions/chart-bar.png"),
                () -> new JIPipeDesktopStatisticsUI(this),
                JIPipeDesktopTabPane.SingletonTabMode.Hidden);
        documentTabPane.registerSingletonTab(TAB_SETTINGS,
                "Settings",
                JIPipe.RESOURCES.getIcon16("actions/configure.png"),
                () -> new JIPipeDesktopSettingsTab(this),
                JIPipeDesktopTabPane.SingletonTabMode.Hidden);
        documentTabPane.registerSingletonTab(TAB_DOCUMENT_HISTORY,
                "Document history",
                JIPipe.RESOURCES.getIcon16("actions/view-history.png"),
                () -> new JIPipeDesktopDocumentHistoryPanel(this),
                JIPipeDesktopTabPane.SingletonTabMode.Hidden);
        add(documentTabPane, BorderLayout.CENTER);

        initializeMenu();
        initializeStatusBar();
        sendStatusBarText("Welcome to JIPipe");
    }

    public void runUpdateCacheLater(JIPipeGraphNode algorithm) {
        Timer timer = algorithmUpdateTimers.getOrDefault(algorithm, null);
        if (timer == null) {
            timer = new Timer(250, e -> runUpdateCache(algorithm));
            timer.setRepeats(false);
            algorithmUpdateTimers.put(algorithm, timer);
        }
        timer.restart();
    }

    public void runCacheIntermediateResults(JIPipeGraphNode algorithm) {
        JIPipeDesktopQuickRunSettings settings = new JIPipeDesktopQuickRunSettings(getProject());
        settings.setLoadFromCache(true);
        settings.setStoreIntermediateResults(true);
        settings.setSaveToDisk(false);
        settings.setStoreToCache(true);
        JIPipeDesktopQuickRun testBench = new JIPipeDesktopQuickRun(getProject(), algorithm, settings);
        JIPipeQueuedRunnableExecutor.getInstance().enqueue(testBench);
    }

    public void runUpdateCache(JIPipeGraphNode algorithm) {
        JIPipeDesktopQuickRunSettings settings = new JIPipeDesktopQuickRunSettings(getProject());
        settings.setSilent(true);
        settings.setLoadFromCache(true);
        settings.setStoreIntermediateResults(false);
        settings.setSaveToDisk(false);
        settings.setStoreToCache(true);
        JIPipeDesktopQuickRun testBench = new JIPipeDesktopQuickRun(getProject(), algorithm, settings);
        JIPipeQueuedRunnableExecutor.getInstance().enqueue(testBench);
    }

    /**
     * Finds open {@link JIPipeDesktopPipelineGraphEditorUI} tabs
     *
     * @param compartment Targeted compartment
     * @return List of UIs
     */
    public List<JIPipeDesktopPipelineGraphEditorUI> findOpenPipelineEditorTabs(JIPipeProjectCompartment compartment) {
        List<JIPipeDesktopPipelineGraphEditorUI> result = new ArrayList<>();
        for (JIPipeDesktopTabPane.DocumentTab tab : documentTabPane.getTabs()) {
            if (tab.getContent() instanceof JIPipeDesktopPipelineGraphEditorUI) {
                if (Objects.equals(((JIPipeDesktopPipelineGraphEditorUI) tab.getContent()).getCompartment(), compartment.getProjectCompartmentUUID()))
                    result.add((JIPipeDesktopPipelineGraphEditorUI) tab.getContent());
            }
        }
        return result;
    }

    /**
     * Finds open {@link JIPipeDesktopPipelineGraphEditorUI} tabs
     *
     * @param compartmentUUID Targeted compartment
     * @return List of UIs
     */
    public List<JIPipeDesktopPipelineGraphEditorUI> findOpenPipelineEditorTabs(UUID compartmentUUID) {
        List<JIPipeDesktopPipelineGraphEditorUI> result = new ArrayList<>();
        for (JIPipeDesktopTabPane.DocumentTab tab : documentTabPane.getTabs()) {
            if (tab.getContent() instanceof JIPipeDesktopPipelineGraphEditorUI) {
                if (Objects.equals(((JIPipeDesktopPipelineGraphEditorUI) tab.getContent()).getCompartment(), compartmentUUID))
                    result.add((JIPipeDesktopPipelineGraphEditorUI) tab.getContent());
            }
        }
        return result;
    }


    /**
     * Opens the graph editor for specified compartment
     *
     * @param compartment The compartment
     * @param switchToTab If true, switch to the tab
     * @return the tab. its content is a {@link JIPipeDesktopPipelineGraphEditorUI}
     */
    public JIPipeDesktopTabPane.DocumentTab getOrOpenPipelineEditorTab(JIPipeProjectCompartment compartment, boolean switchToTab) {
        List<JIPipeDesktopPipelineGraphEditorUI> compartmentUIs = findOpenPipelineEditorTabs(compartment);
        if (compartmentUIs.isEmpty()) {
            JIPipeDesktopPipelineGraphEditorUI compartmentUI = new JIPipeDesktopPipelineGraphEditorUI(this, compartment.getRuntimeProject().getGraph(), compartment.getProjectCompartmentUUID());
            JIPipeDesktopTabPane.DocumentTab documentTab = documentTabPane.addTab(compartment.getName(),
                    JIPipe.RESOURCES.getIcon16("actions/graph-compartment.png"),
                    compartmentUI,
                    JIPipeDesktopTabPane.CloseMode.withSilentCloseButton,
                    false);
            // The emitters live as long as the project, but the tab (and its editor) must
            // not: subscribeLambda subscribers cannot be unsubscribed (they match by
            // identity only for named listeners), so a strong lambda would retain every
            // closed tab - one leaked editor shell per screenshot auto-open/close cycle.
            // The tab is therefore held only weakly here: while the tab is open the tab
            // pane holds it strongly, and after a close the weak references clear and the
            // subscriptions become no-ops until the next emit garbage-collects them.
            WeakReference<JIPipeDesktopTabPane.DocumentTab> titleTabRef = new WeakReference<>(documentTab);
            compartment.getParameterChangedEventEmitter().subscribeLambda((emitter, event) -> {
                JIPipeDesktopTabPane.DocumentTab tab = titleTabRef.get();
                if (tab == null) {
                    return;
                }
                if (event.getKey().equals("jipipe:node:name")) {
                    tab.setTitle(compartment.getName());
                    tab.emitParameterChangedEvent("title");
                }
            });
            WeakReference<JIPipeDesktopTabPane.DocumentTab> removedTabRef = new WeakReference<>(documentTab);
            project.getCompartmentRemovedEventEmitter().subscribeLambda((emitter, event) -> {
                if (event.getCompartment() == compartment) {
                    JIPipeDesktopTabPane.DocumentTab tab = removedTabRef.get();
                    if (tab != null) {
                        documentTabPane.closeTab(tab);
                    }
                }
            });
            if (switchToTab)
                documentTabPane.switchToLastTab();
            return documentTab;
        } else if (switchToTab) {
            JIPipeDesktopTabPane.DocumentTab tab = documentTabPane.getTabContainingContent(compartmentUIs.getFirst());
            documentTabPane.switchToContent(compartmentUIs.getFirst());
            return tab;
        }
        return null;
    }

    private void initializeStatusBar() {
        statusBar = new JXStatusBar();
        statusBar.putClientProperty(BasicStatusBarUI.AUTO_ADD_SEPARATOR, false);
        statusBarLayout = new JIPipeDesktopStatusBarLayout();
        statusBar.setLayout(statusBarLayout);

        // Background processes
        JIPipeDesktopRunnableBackgroundQueuesIndicator backgroundQueuesIndicator = new JIPipeDesktopRunnableBackgroundQueuesIndicator();
        backgroundQueuesIndicator.addQueue(JIPipe.getInstance().getProjectBackup().getQueue(), JIPipe.RESOURCES.getIcon16Inverted("actions/document-save-all.png"));
        backgroundQueuesIndicator.addQueue(JIPipeThumbnailGenerationQueue.getInstance().getRunnerQueue(), JIPipe.RESOURCES.getIcon16Inverted("actions/document-preview.png"));
        backgroundQueuesIndicator.addQueue(nodeDatabase.getQueue(), JIPipe.RESOURCES.getIcon16Inverted("actions/search.png"));
        backgroundQueuesIndicator.addQueue(JIPipe.getInstance().getCleanup().getCleanupQueue(), JIPipe.RESOURCES.getIcon16Inverted("actions/clear-brush.png"));
        statusBar.add(backgroundQueuesIndicator);
        statusBar.add(Box.createHorizontalStrut(16));

        // Status bar text: the adaptive layout ellipsizes it as needed and keeps the
        // full text as the tooltip (issue #1482)
        statusText = new JLabel("Ready ...");
        statusBar.add(statusText, JIPipeDesktopStatusBarLayout.MESSAGE);

        // Author control (collapsible: degrades to icon-only when the window is narrow)
        JIPipeDesktopAuthorProfileButton authorProfileButton = new JIPipeDesktopAuthorProfileButton(this);
        authorProfileButton.setBorder(BorderFactory.createEmptyBorder(2, 8, 2, 8));
        statusBar.add(authorProfileButton, JIPipeDesktopStatusBarLayout.COLLAPSIBLE);

        // Statistics button (only shown on first launch)
        JIPipeStatisticsApplicationSettings statsSettings = JIPipeStatisticsApplicationSettings.getInstance();
        if (statsSettings.isShowFirstTimePrompt() && statsSettings.isEnabled()) {
            JIPipeDesktopStatisticsButton statisticsButton = new JIPipeDesktopStatisticsButton(this);
            statisticsButton.setBorder(BorderFactory.createEmptyBorder(2, 8, 2, 8));
            statusBar.add(statisticsButton, JIPipeDesktopStatusBarLayout.COLLAPSIBLE);
        }

        // Artifacts control
        statusBar.add(new JIPipeDesktopArtifactsOptionsControl(this), JIPipeDesktopStatusBarLayout.COLLAPSIBLE);

        // Acceleration control
        statusBar.add(new JIPipeDesktopAccelerationOptionsControl(this), JIPipeDesktopStatusBarLayout.COLLAPSIBLE);

        // Server control
        statusBar.add(new JIPipeDesktopServerStatusControl(this), JIPipeDesktopStatusBarLayout.COLLAPSIBLE);

        // The memory meter doubles as the anchor of the live AI item toggle: the unified
        // AI item sits directly before it, and add/remove keeps that position.
        JIPipeDesktopMemoryManager memoryManager = new JIPipeDesktopMemoryManager(this);

        // Unified AI item: activity graph (AI phases + MCP indicator), embedding model
        // popup entries, and the MCP Ask bubble. Replaces the former AI status control
        // and MCP status control; the MCP layer controls and logs live in the AI monitor.
        // The AI feature toggle is the absolute opt-out: the item exists only while the
        // AI feature is enabled, and the live toggle adds/removes it
        // (updateAiStatusBarItem). Both items are anchored: they host notification
        // bubbles and are never degraded by the layout (issue #1482).
        aiStatusBarItemAnchor = memoryManager;
        if (AIApplicationSettings.getInstance().isEnableAI()) {
            aiStatusBarItem = new JIPipeDesktopAIManager(this);
            statusBar.add(aiStatusBarItem);
        }

        // Memory meter
        statusBar.add(memoryManager);

        add(statusBar, BorderLayout.SOUTH);

        // Live AI toggle: add/remove the AI status bar item while the app runs. Weak
        // subscription (the settings sheet outlives every workbench); the listener is a
        // field so the weak reference stays reachable.
        AIApplicationSettings.getInstance().getParameterChangedEventEmitter().subscribeWeak(aiSettingListener);
    }

    /**
     * Adds or removes the unified AI status bar item according to the live AI feature
     * toggle (the absolute "no AI" opt-out: with AI off the user gets no AI item and no
     * MCP status controls). The item is re-added at its original position (directly
     * before the memory meter anchor). Runs on the EDT (marshalled from the settings
     * event).
     */
    private void updateAiStatusBarItem() {
        boolean aiEnabled = AIApplicationSettings.getInstance().isEnableAI();
        if (aiEnabled && aiStatusBarItem == null) {
            aiStatusBarItem = new JIPipeDesktopAIManager(this);
            if (statusBar != null) {
                int anchorIndex = aiStatusBarItemAnchor != null
                        ? statusBar.getComponentZOrder(aiStatusBarItemAnchor) : -1;
                statusBar.add(aiStatusBarItem, anchorIndex);
                statusBar.revalidate();
                statusBar.repaint();
            }
        } else if (!aiEnabled && aiStatusBarItem != null) {
            // Tear the item down BEFORE dropping the reference: without this, a shown
            // ask bubble survives as a stale orphan (visible, unsubscribed, answering
            // nothing) - the 2026-11-27 field repro's silent "Allow always".
            aiStatusBarItem.dispose();
            if (statusBar != null) {
                statusBar.remove(aiStatusBarItem);
                statusBar.revalidate();
                statusBar.repaint();
            }
            aiStatusBarItem = null;
        }
    }

    /**
     * The ACP agent runtime shared by every AI panel of this workbench
     * (pipeline editor, compartments editor, project overview). One
     * {@code AcpConnectionManager} + {@code AcpSessionManager} per project
     * window: the session manager's {@code onUpdate} sink is wired ONCE here
     * (not per panel) and fanned out to the panels' update consumers, so a
     * transcript entry is never appended twice when two panels are open.
     * <p>
     * Created lazily on the EDT (from an AI panel); the project's cwd is
     * resolved through a supplier so it follows the project's work directory.
     *
     * @return the runtime, never null
     */
    public AcpAgentRuntime getAcpAgentRuntime() {
        if (acpAgentRuntime == null) {
            acpAgentRuntime = new AcpAgentRuntime(
                    JIPipe.getJIPipeUserDir(false),
                    this::resolveAcpCwd,
                    this::resolveAcpUserPaths);
            // The desktop permission presenter (task 13): answers the agent's
            // session/request_permission prompts. Created here (on the EDT, the
            // only place getAcpAgentRuntime runs) and wired into the runtime's
            // connection manager so every connection the runtime creates - and
            // any already live - routes its permission prompts through it.
            acpPermissionPresenter = new JIPipeDesktopAcpPermissionPresenter(this);
            acpAgentRuntime.getConnections().setPermissionPresenter(acpPermissionPresenter);
            acpElicitationPresenter = new JIPipeDesktopAcpElicitationPresenter(this);
            acpAgentRuntime.getConnections().setElicitationPresenter(acpElicitationPresenter);
            acpAgentRuntime.getSessions().onUpdate(entry -> {
                for (Consumer<AcpTranscriptEntry> listener : acpSessionListeners) {
                    try {
                        listener.accept(entry);
                    } catch (RuntimeException e) {
                        // One panel's sink failing must not stop the others.
                        logger.warn("ACP session listener failed: {}", e.toString(), e);
                    }
                }
            });
        }
        return acpAgentRuntime;
    }

    /**
     * @return the desktop permission presenter (created with the runtime), or
     * null when the runtime was never created on this workbench
     */
    public JIPipeDesktopAcpPermissionPresenter getAcpPermissionPresenter() {
        return acpPermissionPresenter;
    }

    /**
     * @return the desktop elicitation presenter (created with the runtime), or
     * null when the runtime was never created on this workbench
     */
    public JIPipeDesktopAcpElicitationPresenter getAcpElicitationPresenter() {
        return acpElicitationPresenter;
    }

    /**
     * The ACP agent runtime of this workbench WITHOUT creating it: the live
     * runtime when the AI panel has already built one, or null otherwise. The
     * monitor page uses this to list the active ACP connections and open
     * sessions without side effects (building the runtime just to read its
     * state would spawn the agent process). Null is a normal state (the AI
     * panel has not been opened yet), not an error.
     *
     * @return the live runtime, or null when it has not been created yet
     */
    public AcpAgentRuntime peekAcpAgentRuntime() {
        return acpAgentRuntime;
    }

    /**
     * The ACP activity snapshot for the status overlay: the session manager's
     * per-record states with pending permission asks AND pending elicitations
     * upgraded to AWAITING_PERMISSION. Empty when the runtime was never
     * created (AI off or no AI panel used yet); never null.
     */
    public List<AcpSessionActivity> getAcpActivitySnapshot() {
        AcpAgentRuntime runtime = peekAcpAgentRuntime();
        if (runtime == null) {
            return List.of();
        }
        JIPipeDesktopAcpPermissionPresenter presenter = getAcpPermissionPresenter();
        Set<String> pending = presenter != null
                ? new HashSet<>(presenter.pendingAcpSessionIds())
                : new HashSet<>();
        JIPipeDesktopAcpElicitationPresenter elicitationPresenter = getAcpElicitationPresenter();
        if (elicitationPresenter != null) {
            pending.addAll(elicitationPresenter.pendingAcpSessionIds());
        }
        return runtime.getSessions().activitySnapshot(pending);
    }

    /**
     * Handles a document tab selection change (EDT). The front tab's AI
     * panel adopts the project's current agent session and becomes the
     * permission ask sink; a front tab without an AI panel detaches the
     * sink so asks fall back to the floating dialog. The AI dock reveals
     * when the show-dock-for-active-sessions setting is on and a session is
     * current. Exactly these three UIs host an AI panel; add a branch here
     * when a new host appears.
     */
    private void onDocumentTabSelectionChanged() {
        Component content = documentTabPane.getCurrentContent();
        JIPipeDesktopAIAssistantPanel panel = null;
        JIPipeDesktopDockPanel dock = null;
        if (content instanceof JIPipeDesktopPipelineGraphEditorUI ui) {
            panel = ui.getAiAssistantPanel();
            dock = ui.getDockPanel();
        } else if (content instanceof JIPipeDesktopCompartmentsGraphEditorUI ui) {
            panel = ui.getAiAssistantPanel();
            dock = ui.getDockPanel();
        } else if (content instanceof JIPipeDesktopProjectOverviewUI ui) {
            panel = ui.getAiAssistantPanel();
            dock = ui.getDockPanel();
        }
        JIPipeDesktopAcpPermissionPresenter presenter = getAcpPermissionPresenter();
        if (panel == null) {
            if (presenter != null) {
                presenter.setAskSink(null);
            }
            return;
        }
        panel.onFrontTabActivated();
        if (dock != null
                && AIApplicationSettings.getInstance().isShowAiDockForActiveSession()
                && panel.hasCurrentSession()) {
            dock.activatePanel(JIPipeDesktopGraphEditorUI.DOCK_AI_ASSISTANT, true);
        }
    }

    /**
     * The project's current agent session: the id stored by
     * {@link #setCurrentAcpSession} resolved against the project's session
     * records.
     *
     * @return the current session record, or null when none is set or the
     * record no longer exists (a deleted record clears the stored id lazily)
     */
    public AcpSessionRecord getCurrentAcpSessionRecord() {
        String id = currentAcpSessionId;
        if (id == null || getProject() == null || getProject().getAiSessions() == null) {
            return null;
        }
        AcpSessionRecord record = getProject().getAiSessions().stream()
                .filter(r -> id.equals(r.getId()))
                .findFirst().orElse(null);
        if (record == null) {
            currentAcpSessionId = null; // the record was deleted
        }
        return record;
    }

    /**
     * Makes the given session the project's current agent session.
     *
     * @param record the session record, or null to clear the pointer
     */
    public void setCurrentAcpSession(AcpSessionRecord record) {
        currentAcpSessionId = record != null ? record.getId() : null;
    }

    /**
     * Records one MCP operation dispatch attempt in the project's current
     * session transcript: an {@link AcpTranscriptEntryType#MCP_CALL} entry
     * whose tool name is the operation id, whose text is the outcome line
     * plus the compact request summary (what the agent called with; the
     * ground truth when an exported transcript is used to debug agent
     * mistakes), and whose status carrier maps the dispatch outcome ("ok"
     * completed, everything else failed) so the row never renders a finished
     * call as
     * "Running". Only this window's project is recorded (the event's project
     * key against this window's session id), and only when a session is
     * current - calls with no open session stay in the MCP operation log and
     * the broker log. ONE recorder per window (see {@link #mcpCallSink}).
     * <p>
     * The record resolution and the append join the EDT: the session pointer
     * and the project's session list are EDT-managed GUI state (the same
     * threading the pointer's other readers use), and the session manager's
     * append is thread-safe with its fan-out hopping to the EDT itself.
     */
    private void onMCPCall(MCPCallEvent event) {
        if (event.getProjectKey() == null || !event.getProjectKey()
                .equals(((JIPipeDesktopProjectWindow) getWindow()).getSessionId().toString())) {
            return;
        }
        String outcomeLine = event.getOutcome() + " (" + event.getDurationMs() + " ms)";
        String text = event.getRequestSummary() != null
                ? outcomeLine + " " + event.getRequestSummary()
                : outcomeLine;
        String status = "ok".equals(event.getOutcome()) ? "completed" : "failed";
        SwingUtilities.invokeLater(() -> {
            AcpSessionRecord record = getCurrentAcpSessionRecord();
            if (record == null) {
                return;
            }
            // Peek (not get): an MCP call must never create an ACP runtime as
            // a side effect. No runtime means no sessions to record into.
            AcpAgentRuntime runtime = peekAcpAgentRuntime();
            if (runtime == null) {
                return;
            }
            runtime.getSessions().appendSystemEntry(record, new AcpTranscriptEntry(
                    null, null, AcpTranscriptEntryType.MCP_CALL, text, null, status,
                    event.getOperationId(), null, null, null, null, null));
        });
    }

    /**
     * The working directory for new ACP sessions: the project folder (the
     * user-visible work directory holding the project file and the user's
     * data), else the project's temporary base directory while the project
     * has no work directory. Delegates to the shared ACP context directory
     * helper, so the agent cwd and the automation read-backs resolve the
     * same tree. NEVER the JIPX workspace folder: that is internal data
     * inside the project's temporary directory, invisible to the user and
     * useless to the agent.
     */
    private Path resolveAcpCwd() {
        return AcpAgentContextDirectories.contextDirectory(getProject());
    }

    /**
     * The named user paths of the project (project settings) for the agent
     * context provisioning: the folders the user linked into the project,
     * rendered into the provisioned instruction block so the agent knows
     * they exist and what the user calls them. Delegates to the shared ACP
     * context directory helper.
     */
    private Map<String, Path> resolveAcpUserPaths() {
        return AcpAgentContextDirectories.namedUserPaths(getProject());
    }

    /**
     * Registers an AI panel's transcript-entry sink with this workbench's
     * shared session manager (see {@link #getAcpAgentRuntime()}).
     *
     * @param listener the sink, called on the SDK update-delivery thread
     */
    public void addAcpSessionListener(Consumer<AcpTranscriptEntry> listener) {
        getAcpAgentRuntime();
        acpSessionListeners.addIfAbsent(listener);
    }

    /**
     * Unregisters an AI panel's transcript-entry sink.
     *
     * @param listener the sink
     */
    public void removeAcpSessionListener(Consumer<AcpTranscriptEntry> listener) {
        acpSessionListeners.remove(listener);
    }

    /**
     * Routes to this workbench's AI assistant panel, reveals its dock, and
     * starts a new session with the given agent. This is the workbench-level
     * entry point the brief names ({@code startAIChatSession}).
     * <p>
     * <b>Brief deviation:</b> the brief's signature is
     * {@code startAIChatSession(AcpLaunchConfig, String projectWindowId)}. The
     * {@code projectWindowId} parameter is dropped: a
     * {@code JIPipeDesktopProjectWorkbench} IS one project window, and the
     * ACP runtime is per-workbench (see {@link #getAcpAgentRuntime()}), so a
     * separate window id would be redundant. The method is called on the
     * workbench that should host the session.
     *
     * @param config the agent's launch config (from the agent picker)
     *
     * <p>Must be called on the EDT (it activates dock tabs and panel cards).
     */
    public void startAIChatSession(AcpLaunchConfig config) {
        // The terms are the back-off switch for agent sessions: asked once,
        // persisted; declining aborts the session before anything starts.
        if (!JIPipeDesktopAgentTermsDialog.ensureAccepted(getWindow())) {
            return;
        }
        JIPipeDesktopAIAssistantPanel panel = routeToAIAssistantPanel();
        if (panel != null) {
            panel.startNewSession(config);
        }
    }

    /**
     * Sends a prompt to the workbench's active AI session (the workbench-level
     * "send to AI" entry point the brief names). Routes to the AI panel and
     * reveals its dock; the prompt is delivered only when a session is active
     * in that panel (a panel on the session list is left unchanged).
     *
     * @param text the user's message
     *
     * <p>Must be called on the EDT (it activates dock tabs and panel cards).
     */
    public void sendToAI(String text) {
        if (text == null || text.isBlank()) {
            return;
        }
        JIPipeDesktopAIAssistantPanel panel = routeToAIAssistantPanel();
        if (panel != null) {
            panel.sendPrompt(text);
        }
    }

    /**
     * Inserts an attachment into the AI chat's composer as an inline entity
     * (the workbench-level "attach as context" entry point used by the log,
     * error, and results panels). Routes to the AI panel and reveals its
     * dock; a panel on the session list is left unchanged.
     *
     * <p>Must be called on the EDT (it activates dock tabs and panel cards).
     *
     * @param attachment the attachment (null is ignored)
     */
    public void attachToAIChat(AcpAttachment attachment) {
        if (attachment == null) {
            return;
        }
        JIPipeDesktopAIAssistantPanel panel = routeToAIAssistantPanel();
        if (panel != null) {
            panel.insertAttachmentEntity(attachment);
        }
    }

    /**
     * Routes to this workbench's AI assistant panel: switches to the tab that
     * hosts the AI dock (the current graph editor first, then any graph
     * editor, then the project overview as the fallback view) and activates
     * the AI dock.
     *
     * @return the AI panel, or null when no host with an AI dock is available
     *         (the AI feature is disabled)
     */
    private JIPipeDesktopAIAssistantPanel routeToAIAssistantPanel() {
        JIPipeDesktopTabPane.DocumentTab target = null;
        // 1. The current graph editor, when it hosts the AI dock (avoids an
        //    unnecessary tab jump).
        Component current = documentTabPane.getCurrentContent();
        if (current instanceof JIPipeDesktopGraphEditorUI editor
                && editor.getDockPanel().containsPanel(JIPipeDesktopGraphEditorUI.DOCK_AI_ASSISTANT)) {
            target = documentTabPane.getTabContainingContent(current);
        }
        // 2. Any graph-editor tab that hosts the AI dock.
        if (target == null) {
            for (JIPipeDesktopTabPane.DocumentTab tab : documentTabPane.getTabs()) {
                Component content = tab.getContent();
                if (content instanceof JIPipeDesktopGraphEditorUI editor
                        && editor.getDockPanel().containsPanel(JIPipeDesktopGraphEditorUI.DOCK_AI_ASSISTANT)) {
                    target = tab;
                    break;
                }
            }
        }
        if (target != null) {
            documentTabPane.switchToContent(target.getContent());
            if (target.getContent() instanceof JIPipeDesktopGraphEditorUI editor) {
                editor.getDockPanel().activatePanel(JIPipeDesktopGraphEditorUI.DOCK_AI_ASSISTANT, true);
                return editor.getDockPanel().getPanelComponent(
                        JIPipeDesktopGraphEditorUI.DOCK_AI_ASSISTANT, JIPipeDesktopAIAssistantPanel.class);
            }
        }
        // 3. Fallback: the project overview (the AI view when no editor is
        //    open).
        documentTabPane.selectSingletonTab(TAB_PROJECT_OVERVIEW);
        Component overviewContent = documentTabPane.getCurrentContent();
        if (overviewContent instanceof JIPipeDesktopProjectOverviewUI overview
                && overview.getDockPanel().containsPanel(JIPipeDesktopGraphEditorUI.DOCK_AI_ASSISTANT)) {
            overview.getDockPanel().activatePanel(JIPipeDesktopGraphEditorUI.DOCK_AI_ASSISTANT, true);
            return overview.getDockPanel().getPanelComponent(
                    JIPipeDesktopGraphEditorUI.DOCK_AI_ASSISTANT, JIPipeDesktopAIAssistantPanel.class);
        }
        return null;
    }


    /**
     * Sends a text to the status bar
     *
     * @param text The text
     */
    public void sendStatusBarText(String text) {
        LocalDateTime localDateTime = LocalDateTime.now();
        String fullText = localDateTime.format(DateTimeFormatter.ISO_LOCAL_DATE) + " " + localDateTime.format(DateTimeFormatter.ofPattern("HH:mm:ss")) + " " + text;
        if (statusBarLayout != null) {
            // The adaptive layout applies the (ellipsized) text at layout time and
            // keeps the full text as the tooltip (issue #1482)
            statusBarLayout.setMessageText(fullText);
            statusBar.revalidate();
            statusBar.repaint();
        } else if (statusText != null) {
            statusText.setText(fullText);
        }
    }

    private void initializeMenu() {
        JMenuBar menu = new JMenuBar();
        menu.setBorderPainted(false);

        initializeProjectMenu(menu);

        // Tools menu
        initializeToolsMenu(menu);

        menu.add(Box.createHorizontalGlue());

        // ImageJ button
        JButton imageJButton = UIUtils.createButton("ImageJ", JIPipe.RESOURCES.getIcon16("actions/imagej.png"), JIPipeUtils::showImageJ);
        UIUtils.setStandardButtonBorder(imageJButton);
        menu.add(imageJButton);

        // Overview link
        openProjectOverviewButton = new JButton("Project", JIPipe.RESOURCES.getIcon16("actions/view-list-icons.png"));
        openProjectOverviewButton.setToolTipText("Opens the project info & settings tab or jumps to the existing tab if it is already open.");
        openProjectOverviewButton.addActionListener(e -> documentTabPane.selectSingletonTab(TAB_PROJECT_OVERVIEW));
        UIUtils.setStandardButtonBorder(openProjectOverviewButton);
        menu.add(openProjectOverviewButton);

        // Compartments link
        initializeCompartmentsMenu(menu);

        // Cache monitor
        JIPipeDesktopCacheManagerUI cacheManagerUI = new JIPipeDesktopCacheManagerUI(this);
        UIUtils.setStandardButtonBorder(cacheManagerUI);
        menu.add(cacheManagerUI);

        // Queue monitor
        JIPipeDesktopRunnableQueueButton taskManagerButton = new JIPipeDesktopRunnableQueueButton(this);
        taskManagerButton.setReadyLabel("Tasks");
        taskManagerButton.setTasksFinishedLabel("Tasks");
        menu.add(taskManagerButton);

        // Logs button
        menu.add(new JIPipeDesktopRunnableLogsButton(this));

        // "Run" entry
        JButton runProjectButton = new JButton("Run", JIPipe.RESOURCES.getIcon16("actions/play.png"));
        runProjectButton.setToolTipText("Runs the whole pipeline");
        UIUtils.setStandardButtonBorder(runProjectButton);

        runProjectButton.addActionListener(e -> runWholeProject());
        menu.add(runProjectButton);

        // Notification panel
        menu.add(notificationButton);

        // Publish button
        initializePublishMenu(menu);

        // Save manager
        menu.add(new JIPipeDesktopProjectSaveManagerButton(this));

        // Help menu
        initializeHelpMenu(menu);

        add(menu, BorderLayout.NORTH);
    }

    private void initializeCompartmentsMenu(JMenuBar menu) {
        SplitButton openCompartmentsButton = new SplitButton("Compartments", JIPipe.RESOURCES.getIcon16("actions/graph-compartments.png"));
        openCompartmentsButton.setOpaque(false);
        openCompartmentsButton.setToolTipText("Opens the compartment editor if it was closed or switches to the existing tab if it is currently open.");
        openCompartmentsButton.addActionListener(e -> documentTabPane.selectSingletonTab(TAB_COMPARTMENT_EDITOR));
        Consumer<JPopupMenu> reloadFunction = (JPopupMenu targetMenu) -> {
            targetMenu.removeAll();
            for (JIPipeGraphNode node : project.getCompartmentGraph().traverse()) {
                if (node instanceof JIPipeProjectCompartment) {
                    targetMenu.add(UIUtils.createMenuItem(StringUtils.orElse(node.getName(), "Unnamed"),
                            StringUtils.orElse(node.getCustomDescription().toPlainText(), "No description provided"),
                            JIPipe.RESOURCES.getIcon16("actions/graph-compartment.png"),
                            () -> {
                                getOrOpenPipelineEditorTab((JIPipeProjectCompartment) node, true);
                            }));
                }
            }
        };
        openCompartmentsButton.setPopupMenuReloadFunction(reloadFunction);
        menu.add(openCompartmentsButton);
    }

    private void initializePublishMenu(JMenuBar menu) {
        JPopupMenu publishMenu = new JPopupMenu("Publish");
        UIUtils.installMenuExtension(this, publishMenu, JIPipeMenuExtensionTarget.ProjectPublishMenu, false);
        if (publishMenu.getComponentCount() > 0) {
            publishProjectButton = new JButton("Publish", JIPipe.RESOURCES.getIcon16("actions/share-nodes.png"));
            publishProjectButton.setToolTipText("Publishes or shares the project");
            UIUtils.setStandardButtonBorder(publishProjectButton);

            UIUtils.addPopupMenuToButton(publishProjectButton, publishMenu);

            // Feature #753: a "FAIR checker" entry that opens a NON-MODAL
            // dialog listing the metadata items the project is still missing
            // for FAIR sharing (replaces the old post-save modal compliance
            // warning). The FAIR item is appended on every popup-show so it
            // sits alongside the plugin-contributed publish entries and
            // always reflects the current metadata.
            publishMenu.addPopupMenuListener(new javax.swing.event.PopupMenuListener() {
                @Override
                public void popupMenuWillBecomeVisible(javax.swing.event.PopupMenuEvent e) {
                    addFairCheckerItem(publishMenu);
                }

                @Override
                public void popupMenuWillBecomeInvisible(javax.swing.event.PopupMenuEvent e) {
                }

                @Override
                public void popupMenuCanceled(javax.swing.event.PopupMenuEvent e) {
                }
            });

            menu.add(publishProjectButton);
        }
    }

    /**
     * Appends (idempotently) the "FAIR checker" item to the publish popup
     * (feature #753).
     */
    private void addFairCheckerItem(JPopupMenu publishMenu) {
        // Remove any previous FAIR item so re-showing doesn't duplicate it.
        for (java.awt.Component component : publishMenu.getComponents()) {
            if (component instanceof JMenuItem && Boolean.TRUE.equals(((JMenuItem) component).getClientProperty("jipipe.fairChecker"))) {
                publishMenu.remove(component);
            }
        }
        List<String> missing = JIPipeProjectFairCheck.missing(getProject());
        String label = missing.isEmpty()
                ? "FAIR checker (FAIR-ready)"
                : "FAIR checker (" + missing.size() + " item" + (missing.size() > 1 ? "s" : "") + " to complete)";
        publishMenu.addSeparator();
        JMenuItem item = UIUtils.createMenuItem(label,
                "Checks the project metadata for the items needed to share the project (license, summary, authors).",
                JIPipe.RESOURCES.getIcon16("emblems/warning.png"),
                () -> openFairCheckerDialog());
        item.putClientProperty("jipipe.fairChecker", true);
        publishMenu.add(item);
    }

    /**
     * Recomputes the publish button's static FAIR badge (feature #753): the
     * normal share icon when the project is FAIR-complete (license + summary
     * + at least one author), the warning emblem when it is missing items -
     * i.e. user interaction is needed. The tooltip names the missing items.
     * Must be called on the EDT. No-op if the publish button was not created
     * (the publish menu was empty).
     */
    private void updatePublishFairBadge() {
        if (publishProjectButton == null) {
            return;
        }
        List<String> missing = JIPipeProjectFairCheck.missing(getProject());
        publishProjectButton.setIcon(JIPipe.RESOURCES.getIcon16(missing.isEmpty()
                ? "actions/share-nodes.png"
                : "emblems/emblem-warning.png"));
        String tooltip = missing.isEmpty()
                ? "Publishes or shares the project. The project is FAIR-ready (license, summary and authors are set)."
                : "Publishes or shares the project. Metadata incomplete for FAIR sharing:\n- " + String.join("\n- ", missing);
        publishProjectButton.setToolTipText(tooltip);
    }

    /**
     * Opens the NON-MODAL "FAIR checker" dialog (feature #753). Lists the
     * metadata items the project is still missing for FAIR sharing, or
     * "All good - the project is FAIR-ready".
     */
    private void openFairCheckerDialog() {
        List<String> missing = JIPipeProjectFairCheck.missing(getProject());
        JDialog dialog = new JDialog(window, "FAIR checker", false);
        dialog.setModal(false);

        JPanel content = new JPanel(new BorderLayout(8, 8));
        content.setBorder(BorderFactory.createEmptyBorder(12, 12, 12, 12));

        JLabel header;
        if (missing.isEmpty()) {
            header = UIUtils.createJLabel("All good - the project is FAIR-ready.", 14);
            header.setIcon(JIPipe.RESOURCES.getIcon16("actions/circle-check.png"));
            header.putClientProperty("swing.iconTextGap", 8);
        } else {
            header = UIUtils.createJLabel("The project is missing items for FAIR sharing:", 14);
            header.setIcon(JIPipe.RESOURCES.getIcon16("actions/circle-exclamation.png"));
            header.putClientProperty("swing.iconTextGap", 8);
        }
        content.add(header, BorderLayout.NORTH);

        JPanel listPanel = new JPanel();
        listPanel.setLayout(new BoxLayout(listPanel, BoxLayout.Y_AXIS));
        listPanel.setOpaque(false);
        if (missing.isEmpty()) {
            listPanel.add(UIUtils.createJLabel("A license, a summary and at least one author are all set.", 12));
        } else {
            for (String item : missing) {
                JLabel label = UIUtils.createJLabel("•  " + item, 12);
                label.setAlignmentX(Component.LEFT_ALIGNMENT);
                listPanel.add(label);
            }
            listPanel.add(Box.createVerticalStrut(8));
            JButton openMeta = UIUtils.createButton("Open project metadata",
                    JIPipe.RESOURCES.getIcon16("actions/circle-info.png"),
                    () -> openSettingsSection(SettingsScope.PROJECT, "jipipe:project-metadata"));
            listPanel.add(openMeta);
        }
        content.add(listPanel, BorderLayout.CENTER);

        JButton close = UIUtils.createButton("Close", JIPipe.RESOURCES.getIcon16("actions/cancel.png"), () -> dialog.dispose());
        JPanel south = UIUtils.boxHorizontal();
        south.setOpaque(false);
        south.add(Box.createHorizontalGlue());
        south.add(close);
        content.add(south, BorderLayout.SOUTH);

        dialog.setContentPane(content);
        dialog.pack();
        dialog.setSize(Math.max(420, (int) content.getPreferredSize().getWidth() + 48), 320);
        dialog.setLocationRelativeTo(window);
        dialog.setVisible(true);
    }

    /**
     * Creates a Project menu item whose accelerator is driven by the shortcut
     * registry instead of a hardcoded keystroke. The accelerator is a
     * display-only convenience: the keypresses themselves are fired by the
     * shortcut dispatcher through the window scope, so a chord-assigned
     * action (whose binding cannot be rendered as a single accelerator)
     * simply has no visible accelerator. The item is tracked in
     * {@link #shortcutMenuItems} so {@link #applyMenuAccelerators()} can
     * update it live when the keymap changes.
     *
     * @param actionId the shortcut action id, e.g. {@link JIPipeShortcutActions#PROJECT_NEW}
     * @param text     the menu label
     * @param icon     the menu icon
     * @param tooltip  the tooltip
     * @param action   the menu action
     * @return the configured menu item
     */
    private JMenuItem createShortcutMenuItem(String actionId, String text, Icon icon, String tooltip, Runnable action) {
        JMenuItem item = new JMenuItem(text, icon);
        item.setToolTipText(tooltip);
        item.addActionListener(e -> action.run());
        item.setAccelerator(menuAcceleratorFor(actionId));
        shortcutMenuItems.put(actionId, item);
        return item;
    }

    /**
     * Resolves the menu accelerator of a shortcut action from the effective
     * binding: a length-1 variant renders as the accelerator, anything else
     * (chords, unassigned) renders as none.
     */
    private KeyStroke menuAcceleratorFor(String actionId) {
        List<List<KeyStroke>> variants = JIPipeShortcutRegistry.getInstance()
                .bindingFor(actionId, JIPipeShortcutSettings.current()).variants();
        if (variants.isEmpty() || variants.get(0).size() != 1) {
            return null;
        }
        return variants.get(0).get(0);
    }

    /**
     * Re-applies the accelerators of all tracked menu items. Called on
     * keymap changes (via {@link #keymapBindingSubscriber}) and from
     * {@link #dispose()} to clear them off the disposed items.
     */
    private void applyMenuAccelerators() {
        for (Map.Entry<String, JMenuItem> entry : shortcutMenuItems.entrySet()) {
            entry.getValue().setAccelerator(menuAcceleratorFor(entry.getKey()));
        }
    }

    private void initializeProjectMenu(JMenuBar menu) {
        JMenu projectMenu = new JMenu("Project");

        // Add "New project" toolbar entry
        projectMenu.add(createShortcutMenuItem(JIPipeShortcutActions.PROJECT_NEW.id(), "New", JIPipe.RESOURCES.getIcon16("actions/document-new.png"), "Creates a new project", () -> window.newProject()));

        JMenuItem newProjectFromTemplateButton = new JMenuItem("New from template", JIPipe.RESOURCES.getIcon16("actions/dialog-templates.png"));
        newProjectFromTemplateButton.setToolTipText("Creates a new project from a template");
        newProjectFromTemplateButton.addActionListener(e -> window.newProjectFromTemplate());
        projectMenu.add(newProjectFromTemplateButton);

        UIUtils.installMenuExtension(this, projectMenu, JIPipeMenuExtensionTarget.ProjectMainMenu, true);
        projectMenu.addSeparator();

        // "Open project" entry
        projectMenu.add(createShortcutMenuItem(JIPipeShortcutActions.PROJECT_OPEN.id(), "Open ...", JIPipe.RESOURCES.getIcon16("actions/document-open-folder.png"), "Opens a project from a parameter file", () -> window.openProject()));

        // "Open project" entry
        JMenuItem importROCrateButton = new JMenuItem("Import RO-Crate ...", JIPipe.RESOURCES.getIcon16("actions/document-open-folder.png"));
        importROCrateButton.setToolTipText("Imports a project from a RO-Crate");
        importROCrateButton.addActionListener(e -> window.importROCrate());
        projectMenu.add(importROCrateButton);

        // "Open output" entry
        JMenuItem openProjectOutputButton = new JMenuItem("Open analysis output ...", JIPipe.RESOURCES.getIcon16("actions/document-open-folder.png"));
        openProjectOutputButton.setToolTipText("<html>Opens a project and its analysis output from an output folder.<br/>" +
                "<i>Note: The output folder must contain a project.jip file</i></html>");
        openProjectOutputButton.addActionListener(e -> window.openProjectAndOutput());
        projectMenu.add(openProjectOutputButton);

        // Recent projects entry
        projectMenu.add(new JIPipeDesktopRecentProjectsMenu("Recent projects", JIPipe.RESOURCES.getIcon16("actions/clock.png"), (JIPipeDesktopProjectWindow) getWindow()));

        JMenuItem restoreMenuItem = new JMenuItem("Restore/manage backups ...", JIPipe.RESOURCES.getIcon16("actions/reload.png"));
        restoreMenuItem.setToolTipText("Restores an automatically created backup and manages the collection of backups");
        restoreMenuItem.addActionListener(e -> JIPipeDesktopBackupManagerPanel.openNewWindow(this));
        projectMenu.add(restoreMenuItem);

        projectMenu.add(UIUtils.createMenuItem("Create backup now", "Creates a backup of the current project", JIPipe.RESOURCES.getIcon16("actions/backup.png"), () -> JIPipe.getInstance().getProjectBackup().backup(getProjectWindow())));

        JMenuItem documentHistoryMenuItem = new JMenuItem("Document history ...", JIPipe.RESOURCES.getIcon16("actions/view-history.png"));
        documentHistoryMenuItem.setToolTipText("Opens the persistent document history timeline. It records a snapshot with every save of a project in the .jipx format.");
        documentHistoryMenuItem.addActionListener(e -> documentTabPane.selectSingletonTab(TAB_DOCUMENT_HISTORY));
        projectMenu.add(documentHistoryMenuItem);

        projectMenu.addSeparator();

        // "Save project" entry
        projectMenu.add(createShortcutMenuItem(JIPipeShortcutActions.PROJECT_SAVE.id(), "Save ...", JIPipe.RESOURCES.getIcon16("actions/filesave.png"),
                "Saves the project. If the project was opened from a file or previously saved, the file will be overwritten.",
                () -> {
                    window.saveProjectAs(true, true);
                    if (JIPipeGeneralUIApplicationSettings.getInstance().isValidateOnSave()) {
                        validateAndOpenReport(true);
                    }
                }));

        // "Save project" entry
        projectMenu.add(createShortcutMenuItem(JIPipeShortcutActions.PROJECT_SAVE_AS.id(), "Save as ...", JIPipe.RESOURCES.getIcon16("actions/filesave.png"), "Saves the project to a new file.",
                () -> {
                    window.saveProjectAs(false, true);
                    if (JIPipeGeneralUIApplicationSettings.getInstance().isValidateOnSave()) {
                        validateAndOpenReport(true);
                    }
                }));

        // "Save project" entry
        JMenuItem saveProjectCopyAsButton = new JMenuItem("Save copy as ...", JIPipe.RESOURCES.getIcon16("actions/filesave.png"));
        saveProjectCopyAsButton.setToolTipText("Saves the project to a new file without changing the path of the current project");
        saveProjectCopyAsButton.addActionListener(e -> {
            window.saveProjectAs(false, false);
            if (JIPipeGeneralUIApplicationSettings.getInstance().isValidateOnSave()) {
                validateAndOpenReport(true);
            }
        });
        projectMenu.add(saveProjectCopyAsButton);

        // "Save project" entry
        JMenuItem saveProjectAndCache = new JMenuItem("Save project and cache ...", JIPipe.RESOURCES.getIcon16("actions/document-export.png"));
        saveProjectAndCache.setToolTipText("Saves the project and all current cached data into a folder.");
        saveProjectAndCache.addActionListener(e -> {
            saveProjectAndCache("Save project and cache", true);
        });
        projectMenu.add(saveProjectAndCache);

        // "Restore cache" entry
        JMenuItem restoreCache = new JMenuItem("Restore cache ...", JIPipe.RESOURCES.getIcon16("actions/document-import.png"));
        restoreCache.setToolTipText("Restores the cache of the current project from a directory or ZIP file.");
        restoreCache.addActionListener(e -> {
            restoreCacheFromZIPOrDirectory();
        });
        projectMenu.add(restoreCache);

        projectMenu.addSeparator();

        JMenuItem editCompartmentsButton = new JMenuItem("Edit compartments", JIPipe.RESOURCES.getIcon16("actions/graph-compartments.png"));
        editCompartmentsButton.setToolTipText("Opens an editor that allows to add more compartments and edit connections");
//        editCompartmentsButton.setAccelerator(KeyStroke.getKeyStroke(KeyEvent.VK_C, KeyEvent.CTRL_DOWN_MASK + KeyEvent.ALT_DOWN_MASK));
        editCompartmentsButton.addActionListener(e -> openCompartmentEditor());
        projectMenu.add(editCompartmentsButton);

        JMenuItem applicationSettingsButton = new JMenuItem("Application settings", JIPipe.RESOURCES.getIcon16("actions/configure.png"));
        applicationSettingsButton.setToolTipText("Opens the application settings");
        applicationSettingsButton.addActionListener(e -> openSettingsTab(SettingsScope.APPLICATION, null));
        projectMenu.add(applicationSettingsButton);

        projectMenu.addSeparator();

        JMenuItem projectInfo = new JMenuItem("Project overview", JIPipe.RESOURCES.getIcon16("actions/view-list-icons.png"));
        projectInfo.setToolTipText("Opens the project overview");
        projectInfo.addActionListener(e -> documentTabPane.selectSingletonTab(TAB_PROJECT_OVERVIEW));
        projectMenu.add(projectInfo);

        JMenuItem projectSettings = new JMenuItem("Project settings", JIPipe.RESOURCES.getIcon16("actions/configure.png"));
        projectSettings.setToolTipText("Opens the project settings");
        projectSettings.addActionListener(e -> openSettingsTab(SettingsScope.PROJECT, null));
        projectMenu.add(projectSettings);

        {
            JMenu publishMenu = new JMenu("Publish");
            UIUtils.installMenuExtension(this, publishMenu, JIPipeMenuExtensionTarget.ProjectPublishMenu, false);
            if (publishMenu.getItemCount() > 0) {
                projectMenu.add(publishMenu);
            }
        }

        JMenuItem openProjectFolderItem = new JMenuItem("Open project folder", JIPipe.RESOURCES.getIcon16("actions/document-open-folder.png"));
        openProjectFolderItem.setToolTipText("Opens the folder that contains the project file");
        openProjectFolderItem.addActionListener(e -> openProjectFolder());
        projectMenu.add(openProjectFolderItem);

        JMenuItem validateProjectItem = new JMenuItem("Validate project", JIPipe.RESOURCES.getIcon16("actions/checkmark.png"));
        validateProjectItem.setToolTipText("Checks if the project and the parameters are valid");
        validateProjectItem.addActionListener(e -> validateAndOpenReport(false));
        projectMenu.add(validateProjectItem);

        projectMenu.addSeparator();

        JMenuItem exitButton = new JMenuItem("Exit", JIPipe.RESOURCES.getIcon16("actions/exit.png"));
        exitButton.addActionListener(e -> getWindow().dispatchEvent(new WindowEvent(getWindow(), WindowEvent.WINDOW_CLOSING)));
        projectMenu.add(exitButton);

        menu.add(projectMenu);
    }

    private void initializeToolsMenu(JMenuBar menu) {
        JMenu toolsMenu = new JMenu("Tools");

        toolsMenu.add(UIUtils.createMenuItem("Customize JIPipe ...", "Allows to customize JIPipe using themes", JIPipe.RESOURCES.getIcon16("actions/palette.png"), this::openCustomizer));
        toolsMenu.add(UIUtils.createMenuItem("Raw settings ...", "Lists and edits every setting, including values without a dedicated editor", JIPipe.RESOURCES.getIcon16("actions/configure.png"), this::openRawSettings));
        toolsMenu.add(UIUtils.createMenuItem("Theme manager/editor", "Allows to create custom JIPipe theme", JIPipe.RESOURCES.getIcon16("actions/palette.png"), this::openThemeManagerAndEditor));

        JMenu pluginsMenu = new JMenu("Plugins");
        pluginsMenu.add(UIUtils.createMenuItem("JIPipe plugins",
                "Opens the JIPipe plugin manager",
                hasNewExtensions() ? JIPipe.RESOURCES.getIcon16("emblems/emblem-important-blue.png") : JIPipe.RESOURCES.getIcon16("apps/jipipe.png"),
                this::openJIPipePluginManager));
        pluginsMenu.add(UIUtils.createMenuItem("Artifacts", "Opens the artifacts manager for external dependencies", JIPipe.RESOURCES.getIcon16("actions/run-install.png"), this::openArtifactManager));
        pluginsMenu.addSeparator();
        pluginsMenu.add(UIUtils.createMenuItem("ImageJ plugins", "Opens the ImageJ update manager", JIPipe.RESOURCES.getIcon16("apps/imagej.png"), this::openImageJPluginManager));
        toolsMenu.add(pluginsMenu);

        JMenuItem openCacheBrowserButton = new JMenuItem("Cache browser", JIPipe.RESOURCES.getIcon16("actions/database.png"));
        openCacheBrowserButton.addActionListener(e -> openCacheBrowser());
        toolsMenu.add(openCacheBrowserButton);

        JMenuItem openLogsButton = new JMenuItem("Logs", JIPipe.RESOURCES.getIcon16("actions/show_log.png"));
        openLogsButton.addActionListener(e -> documentTabPane.selectSingletonTab(TAB_LOG));
        toolsMenu.add(openLogsButton);

        JMenuItem openNotificationsButton = new JMenuItem("Notifications", JIPipe.RESOURCES.getIcon16("actions/preferences-desktop-notification.png"));
        openNotificationsButton.addActionListener(e -> documentTabPane.selectSingletonTab(TAB_NOTIFICATIONS));
        toolsMenu.add(openNotificationsButton);

        UIUtils.installMenuExtension(this, toolsMenu, JIPipeMenuExtensionTarget.ProjectToolsMenu, false);
        if (toolsMenu.getItemCount() > 0)
            menu.add(toolsMenu);
    }

    private void initializeHelpMenu(JMenuBar menu) {
        // "Help" entry
        JMenu helpMenu = new JMenu("Help");
        helpMenu.setIcon(JIPipe.RESOURCES.getIcon16("actions/help.png"));

        helpMenu.add(UIUtils.createMenuItem("Report issue/feature request", "Shows options on how to report issues or issue a feature request", JIPipe.RESOURCES.getIcon16("actions/stock_mail-send.png"), () -> {
            JIPipeDesktopSupportAssistantWindow.show(getWindow());
        }));

        JMenuItem offlineManual = new JMenuItem("Manual", JIPipe.RESOURCES.getIcon16("actions/help.png"));
        offlineManual.setToolTipText("Opens the online manual in a browser.");
        offlineManual.addActionListener(e -> openManual());
        helpMenu.add(offlineManual);

        JMenuItem quickHelp = new JMenuItem("Getting started", JIPipe.RESOURCES.getIcon16("actions/help-info.png"));
        quickHelp.addActionListener(e -> documentTabPane.selectSingletonTab(TAB_INTRODUCTION));
        helpMenu.add(quickHelp);

        JMenuItem projectInfo2 = new JMenuItem("Project overview", JIPipe.RESOURCES.getIcon16("actions/help-info.png"));
        projectInfo2.addActionListener(e -> documentTabPane.selectSingletonTab(TAB_PROJECT_OVERVIEW));
        helpMenu.add(projectInfo2);

        JMenuItem algorithmCompendiumButton = new JMenuItem("Open node documentation", JIPipe.RESOURCES.getIcon16("data-types/node.png"));
        algorithmCompendiumButton.addActionListener(e -> {
            getDocumentTabPane().addTab("Node documentation",
                    JIPipe.RESOURCES.getIcon16("actions/help.png"),
                    new JIPipeDesktopAlgorithmCompendiumUI(),
                    JIPipeDesktopTabPane.CloseMode.withSilentCloseButton,
                    true);
            getDocumentTabPane().switchToLastTab();
        });
        helpMenu.add(algorithmCompendiumButton);

        JMenuItem datatypeCompendiumButton = new JMenuItem("Open data type documentation", JIPipe.RESOURCES.getIcon16("data-types/data-type.png"));
        datatypeCompendiumButton.addActionListener(e -> {
            getDocumentTabPane().addTab("Data type documentation",
                    JIPipe.RESOURCES.getIcon16("actions/help.png"),
                    new JIPipeDataTypeCompendiumUI(),
                    JIPipeDesktopTabPane.CloseMode.withSilentCloseButton,
                    true);
            getDocumentTabPane().switchToLastTab();
        });
        helpMenu.add(datatypeCompendiumButton);

        JMenuItem license = new JMenuItem("License", JIPipe.RESOURCES.getIcon16("actions/license.png"));
        license.addActionListener(e -> documentTabPane.selectSingletonTab(TAB_LICENSE));
        helpMenu.add(license);

        menu.add(helpMenu);

        UIUtils.installMenuExtension(this, helpMenu, JIPipeMenuExtensionTarget.ProjectHelpMenu, true);
    }

    private void openThemeManagerAndEditor() {
        new JIPipeDesktopThemeManager(this).setVisible(true);
    }

    private void openImageJPluginManager() {
        ImageJUpdater updater = new ImageJUpdater();
        JIPipe.getInstance().getContext().inject(updater);
        updater.run();
    }

    /**
     * Opens the settings tab on the merged Appearance section (the former
     * "Customize JIPipe" dialog, which the tab replaced).
     */
    private void openCustomizer() {
        JIPipeDesktopAppearanceSection.openAppearance(this);
    }

    /**
     * Opens the settings tab on the raw settings editor (Task 20).
     */
    private void openRawSettings() {
        JIPipeDesktopRawSettingsSection.openRawSection(this);
    }

    private void openArtifactManager() {
        JIPipeDesktopArtifactManagerUI.show(this);
    }

    private void openJIPipePluginManager() {
        JIPipeDesktopPluginManagerUI.show(this);
    }

    private boolean hasNewExtensions() {
        return !JIPipe.getInstance().getPlugins().getNewPlugins().isEmpty();
    }


    /**
     * Opens the non-modal settings tab (creating it on first use) and selects a section.
     *
     * @param scope         the scope to show ({@code APPLICATION}, {@code PROJECT} or {@code RUNTIME})
     * @param sectionSearch optional initial search text for the section list; {@code null} keeps the
     *                      current search
     * @return the tab content component
     */
    public Component openSettingsTab(SettingsScope scope, String sectionSearch) {
        SettingsScope effectiveScope = scope != null ? scope : SettingsScope.APPLICATION;
        JIPipeDesktopTabPane.DocumentTab documentTab = documentTabPane.selectSingletonTab(TAB_SETTINGS);
        if (documentTab == null) {
            return null;
        }
        Component content = documentTab.getContent();
        if (content instanceof JIPipeDesktopSettingsTab settingsTab) {
            settingsTab.setActiveScope(effectiveScope);
            if (sectionSearch != null) {
                settingsTab.setSectionSearch(sectionSearch);
            }
        }
        return content;
    }

    /**
     * Opens the non-modal settings tab on a specific section.
     *
     * @param scope           the scope the section belongs to
     * @param settingsSheetId the registered sheet id of the section (e.g. the
     *                        merged Appearance section); if unknown, the tab is
     *                        opened on its default selection
     * @return the tab content component, or {@code null}
     */
    public Component openSettingsSection(SettingsScope scope, String settingsSheetId) {
        Component content = openSettingsTab(scope, null);
        if (content instanceof JIPipeDesktopSettingsTab settingsTab && settingsSheetId != null) {
            // Clear a stale search so the section is selectable in the tree.
            settingsTab.setSectionSearch("");
            // The section is addressed by (scope, id): ids are shared across scopes
            // (org.hkijena.jipipe:default-environments is a RUNTIME application sheet
            // and a PROJECT sheet), so the scope disambiguates.
            SettingsScope effectiveScope = scope != null ? scope : SettingsScope.APPLICATION;
            if (!settingsTab.selectSheet(effectiveScope, settingsSheetId)) {
                logger.warn("Settings deep link to unknown sheet id '{}' (scope {}): fell back to the default selection",
                        settingsSheetId, effectiveScope);
                // selectSheet() may have cleared the search; restore a section list.
                settingsTab.setSectionSearch("");
            }
        }
        return content;
    }

    public void openProjectReport() {
        JIPipeDesktopProjectReportUI reportUI = new JIPipeDesktopProjectReportUI(this);
        documentTabPane.addTab("Project report",
                JIPipe.RESOURCES.getIcon16("actions/document-preview.png"),
                reportUI,
                JIPipeDesktopTabPane.CloseMode.withSilentCloseButton);
        documentTabPane.switchToLastTab();
    }

    private void openManual() {
        UIUtils.desktopOpenURL(URI.create("https://www.jipipe.org/documentation"), true);
    }

    public void archiveProjectLegacy() {
        if (getProject().getWorkDirectory() == null) {
            JIPipeDesktopDialogs.message(this, "Archive project", "Please save the project once before using the archive function.");
            return;
        }
        Button zipFile = Button.custom("ZIP file").asDefault();
        Button directory = Button.custom("Directory");
        Optional<Button> selected = JIPipeDesktopDialogs.choose(this,
                "Archive project",
                "You can archive the project as directory or ZIP file. Please choose the most convenient option.\nPlease note that the archiving function cannot currently handle projects that involve advanced path processing.",
                zipFile, directory);
        if (selected.orElse(null) == zipFile) {
            archiveProjectAsZIP();
        } else if (selected.orElse(null) == directory) {
            archiveProjectAsDirectory();
        }
    }

    private void archiveProjectAsDirectory() {
        Path directory = JIPipeDesktop.saveDirectory(this, this, JIPipeFileChooserApplicationSettings.LastDirectoryKey.Projects, "Archive project as directory", HTMLText.EMPTY);
        if (directory != null) {
            JIPipeDesktopRunExecuteUI.runInDialog(this, this, new JIPipeArchiveProjectToDirectoryRun(getProject(), directory, Path.of("inputs")));
        }
    }

    private void archiveProjectAsZIP() {
        Path file = JIPipeDesktop.saveFile(this, this, JIPipeFileChooserApplicationSettings.LastDirectoryKey.Projects, "Archive project as ZIP", HTMLText.EMPTY, PathUtils.EXTENSION_FILTER_ZIP);
        if (file != null) {
            JIPipeDesktopRunExecuteUI.runInDialog(this, this, new JIPipeArchiveProjectToZIPRun(getProject(), file));
        }
    }

    public void saveProjectAndCache(String title, boolean addAsRecentProject) {
        Button zipFile = Button.custom("ZIP file").asDefault();
        Button directory = Button.custom("Directory");
        Optional<Button> selected = JIPipeDesktopDialogs.choose(this,
                title,
                "You can save cached data as directory or ZIP file. Please choose the most convenient option.",
                zipFile, directory);
        if (selected.orElse(null) == zipFile) {
            saveProjectAndCacheToZIP(title);
        } else if (selected.orElse(null) == directory) {
            saveProjectAndCacheToDirectory(title, addAsRecentProject);
        }
    }

    public void saveProjectAndCacheToDirectory(String title, boolean addAsRecentProject) {
        window.saveProjectAndCacheToDirectory(title, addAsRecentProject);
    }

    public void saveProjectAndCacheToZIP(String title) {
        window.saveProjectAndCacheToZIP(title);
    }


    public void restoreCacheFromZIPOrDirectory() {
        Path path = JIPipeDesktop.openPath(this, this, JIPipeFileChooserApplicationSettings.LastDirectoryKey.Projects, "Select exported cache (ZIP/directory)", HTMLText.EMPTY);
        if (path != null) {
            if (Files.isRegularFile(path)) {
                // Load into cache with a run
                JIPipeDesktopRunExecuteUI.runInDialog(this, this, new JIPipeDesktopLoadResultZipIntoCacheRun(this, project, path, true));
            } else {
                // Load into cache with a run
                JIPipeDesktopRunExecuteUI.runInDialog(this, this, new JIPipeDesktopLoadResultDirectoryIntoCacheRun(this, project, path, true));
            }
        }
    }

    private void openProjectFolder() {
        if (getProject().getWorkDirectory() == null || !Files.isDirectory(getProject().getWorkDirectory())) {
            JIPipeDesktopDialogs.message(this, "Open project folder", "This project does not have a folder. Please save it first.");
            return;
        }
        UIUtils.desktopOpenFile(getProject().getWorkDirectory());
    }

    public void openCacheBrowser() {
        JIPipeDesktopCacheBrowserUI cacheTable = new JIPipeDesktopCacheBrowserUI(this);
        getDocumentTabPane().addTab("Cache browser",
                JIPipe.RESOURCES.getIcon16("actions/database.png"),
                cacheTable,
                JIPipeDesktopTabPane.CloseMode.withSilentCloseButton,
                true);
        getDocumentTabPane().switchToLastTab();
    }

    /**
     * Validates the project
     *
     * @param avoidSwitching Do not switch to the validity checker tab if the project is OK
     */
    public JIPipeValidationReport validateAndOpenReport(boolean avoidSwitching) {
        validityCheckerPanel.recheckValidity();
        if (!avoidSwitching || !validityCheckerPanel.getReport().isValid()) {
            documentTabPane.selectSingletonTab(TAB_VALIDITY_CHECK);
        }
        return validityCheckerPanel.getReport();
    }

    /**
     * Validates the project
     */
    public JIPipeValidationReport validateProject() {
        validityCheckerPanel.recheckValidity();
        return validityCheckerPanel.getReport();
    }

    /**
     * Validates the plugins
     *
     * @param avoidSwitching Do not switch to the validity checker tab if the plugins are OK
     */
    public void validatePlugins(boolean avoidSwitching) {
        pluginValidityCheckerPanel.recheckValidity();
        if (!avoidSwitching || !pluginValidityCheckerPanel.getReport().isValid())
            documentTabPane.selectSingletonTab(TAB_PLUGIN_VALIDITY_CHECK);
    }

    private void openCompartmentEditor() {
        documentTabPane.selectSingletonTab("COMPARTMENT_EDITOR");
    }

    private void newCompartmentAfterCurrent() {
        if (documentTabPane.getCurrentContent() instanceof JIPipeDesktopPipelineGraphEditorUI) {
            JIPipeDesktopPipelineGraphEditorUI ui = (JIPipeDesktopPipelineGraphEditorUI) documentTabPane.getCurrentContent();
            // The former wrapper pre-uniquified the initial value; preserved here
            Predicate<String> compartmentExists = s -> project.getCompartments().containsKey(s);
            Optional<String> compartmentName = JIPipeDesktopDialogs.inputUniqueText(this, "Input", "Please enter the name of the compartment",
                    StringUtils.makeUniqueString("Compartment", " ", compartmentExists),
                    compartmentExists, null);
            if (compartmentName.isPresent()) {
                JIPipeProjectCompartment compartment = project.addCompartment(compartmentName.get());
                project.connectCompartments(project.getCompartments().get(ui.getCompartment()), compartment);
                getOrOpenPipelineEditorTab(compartment, true);
            }
        } else {
            JIPipeDesktopDialogs.message(this, "New compartment after current", "Please switch to a graph compartment editor.");
        }
    }

    public void runWholeProject() {
//        JIPipeDesktopCustomRunSettingsUI ui = new JIPipeDesktopCustomRunSettingsUI(this);
//        documentTabPane.addTab("Run", JIPipe.RESOURCES.getIcon16("actions/run-build.png"), ui,
//                JIPipeDesktopTabPane.CloseMode.withAskOnCloseButton, true);
//        documentTabPane.switchToLastTab();
        JIPipeDesktopRunNextWindow runNextWindow = new JIPipeDesktopRunNextWindow(this);
        runNextWindow.setVisible(true);
    }

    @Override
    public JIPipeCefClientService getCefClientService() {
        return window.getCefClientService();
    }

    /**
     * @return The tab pane
     */
    public JIPipeDesktopTabPane getDocumentTabPane() {
        return documentTabPane;
    }

    /**
     * @return The project
     */
    @Override
    public JIPipeProject getProject() {
        return project;
    }

    /**
     * @return The parent window
     */
    public Window getWindow() {
        return window;
    }

    public JIPipeDesktopProjectWindow getProjectWindow() {
        return window;
    }

    /**
     * @return SciJava context
     */
    @Override
    public Context getContext() {
        return context;
    }

    public boolean isProjectModified() {
        return projectModified;
    }

    public void setProjectModified(boolean projectModified) {
        if (this.projectModified != projectModified) {
            this.projectModified = projectModified;
            if (!projectModified && project != null && metadataCleanSnapshot != null) {
                // The save paths mark the project clean here: the metadata as
                // just saved is the new reference state for the settings-sheet
                // commit guard (feature #1416 follow-up)
                metadataCleanSnapshot = JsonUtils.toJsonString(project.getMetadata());
            }
            window.updateTitle();
        }
    }

    @Override
    public JIPipeNotificationInbox getNotificationInbox() {
        return notificationInbox;
    }

    @Override
    public void showMessageDialog(String message, String title) {
        JIPipeDesktopDialogs.message(getWindow(), title, message);
    }

    @Override
    public void showErrorDialog(String message, String title) {
        JIPipeDesktopDialogs.message(getWindow(), title, message);
    }

    /**
     * Gets a fully configured environment
     *
     * @param klass              the environment class
     * @param configurationCache the environment cache
     * @param progressInfo       the progress info
     * @param <T>                the environment class
     * @return the environment
     */
    @Override
    public <T extends JIPipeEnvironment> T getEnvironment(Class<T> klass, JIPipeEnvironmentConfigurationCache configurationCache, JIPipeProgressInfo progressInfo) {
        return getProject().getEnvironment(klass, configurationCache, progressInfo);
    }

    /**
     * Returns the environment reference for the environment class
     *
     * @param klass the environment class
     * @param <T>   the environment type
     * @return the environment reference
     */
    @Override
    public <T extends JIPipeEnvironment> JIPipeEnvironmentConfigurator<T> getEnvironmentConfigurator(Class<T> klass, JIPipeEnvironmentConfigurationCache configurationCache) {
        return getProject().getEnvironmentConfigurator(klass, configurationCache);
    }

    /**
     * Triggered when a compartment is deleted.
     * Closes corresponding tabs.
     *
     * @param event Generated event
     */
    @Override
    public void onProjectCompartmentRemoved(JIPipeProject.CompartmentRemovedEvent event) {
        for (JIPipeDesktopPipelineGraphEditorUI compartmentUI : findOpenPipelineEditorTabs(event.getCompartmentUUID())) {
            documentTabPane.remove(compartmentUI);
        }
    }

    @Override
    public void onJIPipePluginRegistered(JIPipePluginRegisteredEvent event) {
        sendStatusBarText("Registered extension: '" + event.getExtension().getMetadata().getName() + "' with id '" + event.getExtension().getDependencyId() + "'. We recommend to restart ImageJ.");
    }

    public ProjectSavedEventEmitter getProjectSavedEventEmitter() {
        return projectSavedEventEmitter;
    }

    public ProjectSavingEventEmitter getProjectSavingEventEmitter() {
        return projectSavingEventEmitter;
    }

    public interface ProjectSavedEventListener {
        void onProjectSaved(ProjectSavedEvent event);
    }

    /**
     * Fired by the project window to tell the save button (and any other
     * interested component) about the NON-MODAL JIPX save (feature #753):
     * {@code saving=true} when the save started (stage = current phase, e.g.
     * "writing"), {@code saving=false} when it finished (stage = the result
     * flash text, e.g. "Saved ✓" / "Save failed ✗" / "Save cancelled").
     * Emitted on the EDT (start) or from a worker thread for the live stage
     * (the save button hops to the EDT before touching its components).
     */
    public interface ProjectSavingEventListener {
        void onProjectSaving(ProjectSavingEvent event);
    }

    public static class ProjectSavedEvent extends AbstractJIPipeEvent {
        public ProjectSavedEvent(JIPipeDesktopProjectWorkbench source) {
            super(source);
        }
    }

    public static class ProjectSavedEventEmitter extends JIPipeEventEmitter<ProjectSavedEvent, ProjectSavedEventListener> {

        @Override
        protected void call(ProjectSavedEventListener listener, ProjectSavedEvent event) {
            listener.onProjectSaved(event);
        }
    }

    public static class ProjectSavingEvent extends AbstractJIPipeEvent {
        private final boolean saving;
        private final String stage;

        public ProjectSavingEvent(JIPipeDesktopProjectWorkbench source, boolean saving, String stage) {
            super(source);
            this.saving = saving;
            this.stage = stage;
        }

        public boolean isSaving() {
            return saving;
        }

        public String getStage() {
            return stage;
        }
    }

    /**
     * Releases the UI this workbench owns when its window closes. The workbench
     * is per-window ({@code JIPipeDesktopProjectWindow#loadProject} creates a
     * new one), so this is the single release point for the whole per-project
     * UI tree.
     * <p>
     * <b>The tab pane is the load-bearing link:</b>
     * {@link JIPipeDesktopTabPane#dispose()} iterates every registered tab and
     * calls {@link Disposable#dispose()} on each {@link Disposable} content -
     * which includes the settings tab (unsubscribes its
     * {@code SettingsChangedEvent} listener) and every graph editor
     * ({@link JIPipeDesktopPipelineGraphEditorUI}, the compartment editor),
     * whose dispose closes their settings bindings and nested node browsers.
     * Editors and sections are docked <em>inside</em> tab contents, so they are
     * released through the same cascade. Without this hook the closed window
     * pins that whole tree on the JVM-lifetime settings document.
     * <p>
     * Idempotent: a second call is a no-op.
     */
    @Override
    public void dispose() {
        if (disposed) {
            return;
        }
        disposed = true;
        // Release the MCP call sink (the same stable reference initialize
        // added): a disposed workbench must not record calls into a dead
        // session pointer.
        JIPipeDesktopMCPIntegration.CALL_EVENTS.unsubscribe(mcpCallSink);
        // Release the keymap subscription; the menu accelerators are
        // display-only, so clear them as well (the dispatcher still fires
        // the actions regardless).
        if (keymapBindingSubscriber != null) {
            JIPipeShortcutSettings.binding().unsubscribe(keymapBindingSubscriber);
            keymapBindingSubscriber = null;
            applyMenuAccelerators();
        }
        // This workbench is no longer the status text owner; a sink left
        // pointing at a disposed workbench would pin its whole UI tree.
        if (JIPipeDesktopShortcutDispatcher.currentStatusTextSink() == shortcutStatusSink) {
            JIPipeDesktopShortcutDispatcher.setStatusTextSink(null);
        }
        shortcutStatusSink = null;
        if (acpAgentRuntime != null) {
            // Shut down the workbench's ACP agent processes + sessions so a
            // closed window does not leave spawned agent CLIs running. The
            // runtime is a workbench field (not a panel), so this is the
            // single owner that releases it. The shutdown is BLOCKING (it
            // closes SDK clients and terminates the agent processes), so it
            // runs on a short-lived DAEMON thread, not the EDT (the same
            // pattern the window's "Project cleanup" close run uses). A daemon
            // thread is used instead of a new JIPipeQueuedRunnableExecutor
            // because that executor's SwingWorker pool is non-daemon and would
            // never be shut down, leaking a live thread per window close; and
            // a daemon cannot hold the JVM open during app exit.
            AcpAgentRuntime runtime = acpAgentRuntime;
            acpAgentRuntime = null;
            currentAcpSessionId = null;
            acpSessionListeners.clear();
            // Answer the presenter's still-pending asks cancelled and dispose
            // its dialogs first (on the EDT, where this runs), so a closing
            // window leaves no permission dialogs and no blocked handler. The
            // session-close path already cancels asks per session; this is the
            // workbench-level sweep for any ask outlived by the teardown.
            if (acpPermissionPresenter != null) {
                acpPermissionPresenter.dispose();
                acpPermissionPresenter = null;
            }
            if (acpElicitationPresenter != null) {
                acpElicitationPresenter.dispose();
                acpElicitationPresenter = null;
            }
            Thread shutdown = new Thread(() -> runtime.shutdown(), "ACP shutdown");
            shutdown.setDaemon(true);
            acpShutdownThread = shutdown;
            shutdown.start();
        }
        if (documentTabPane != null) {
            documentTabPane.dispose();
        }
    }

    /**
     * The daemon thread running this workbench's ACP runtime shutdown, or null
     * when there is no pending shutdown (the runtime was never created, or the
     * shutdown thread has already been joined / finished). An orderly
     * app-exit path uses this to join the shutdown with a bounded wait so the
     * agent processes are reaped before the JVM halts (the shutdown is
     * off-EDT and must not be cut off by the exit).
     *
     * @return the shutdown thread, or null
     */
    public Thread getAcpShutdownThread() {
        return acpShutdownThread;
    }

    public static class ProjectSavingEventEmitter extends JIPipeEventEmitter<ProjectSavingEvent, ProjectSavingEventListener> {

        @Override
        protected void call(ProjectSavingEventListener listener, ProjectSavingEvent event) {
            listener.onProjectSaving(event);
        }
    }
}
