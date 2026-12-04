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

package org.hkijena.jipipe.desktop.app.grapheditor.commons;

import com.google.common.collect.BiMap;
import com.google.common.collect.HashBiMap;
import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.api.grapheditortool.JIPipeDesktopActionGraphEditorTool;
import org.hkijena.jipipe.api.grapheditortool.JIPipeDesktopGraphEditorTool;
import org.hkijena.jipipe.api.grapheditortool.JIPipeDesktopToggleableGraphEditorTool;
import org.hkijena.jipipe.api.grapheditortool.tools.ConnectGraphEditorTool;
import org.hkijena.jipipe.api.grapheditortool.tools.CropViewGraphEditorTool;
import org.hkijena.jipipe.api.grapheditortool.tools.DefaultGraphEditorTool;
import org.hkijena.jipipe.api.grapheditortool.tools.MoveNodesGraphEditorTool;
import org.hkijena.jipipe.api.grapheditortool.tools.RewireGraphEditorTool;
import org.hkijena.jipipe.api.history.JIPipeHistoryJournal;
import org.hkijena.jipipe.api.nodes.*;
import org.hkijena.jipipe.api.nodes.taxonomy.TaxonomyView;
import org.hkijena.jipipe.api.parameters.JIPipeParameterCollection;
import org.hkijena.jipipe.api.settings.JIPipeSettingKey;
import org.hkijena.jipipe.api.settings.SettingsBinding;
import org.hkijena.jipipe.api.shortcuts.JIPipeShortcutAction;
import org.hkijena.jipipe.api.shortcuts.JIPipeShortcutActions;
import org.hkijena.jipipe.api.shortcuts.JIPipeShortcutBinding;
import org.hkijena.jipipe.api.shortcuts.JIPipeShortcutRegistry;
import org.hkijena.jipipe.api.shortcuts.JIPipeShortcutSettings;
import org.hkijena.jipipe.api.shortcuts.KeymapSettings;
import org.hkijena.jipipe.desktop.JIPipeDesktop;
import org.hkijena.jipipe.desktop.app.JIPipeDesktopWorkbench;
import org.hkijena.jipipe.desktop.app.ai.assistant.JIPipeDesktopAIAssistantPanel;
import org.hkijena.jipipe.desktop.app.JIPipeDesktopWorkbenchPanel;
import org.hkijena.jipipe.desktop.app.grapheditor.commons.canvas.JIPipeDesktopGraphCanvasGrid;
import org.hkijena.jipipe.desktop.app.grapheditor.commons.canvas.events.JIPipeDesktopGraphCanvasUINodeSelectedEvent;
import org.hkijena.jipipe.desktop.app.grapheditor.commons.canvas.events.JIPipeDesktopGraphCanvasUINodeSelectedEventListener;
import org.hkijena.jipipe.desktop.app.grapheditor.commons.canvas.events.JIPipeDesktopGraphCanvasUINodeSelectionChangedEvent;
import org.hkijena.jipipe.desktop.app.grapheditor.commons.canvas.events.JIPipeDesktopGraphCanvasUINodeSelectionChangedEventListener;
import org.hkijena.jipipe.desktop.app.grapheditor.commons.canvas.managers.JIPipeDesktopGraphCanvasSelectionManager;
import org.hkijena.jipipe.desktop.app.grapheditor.commons.contextmenu.GraphInteractiveObjectUIContextAction;
import org.hkijena.jipipe.desktop.app.grapheditor.commons.nodeui.JIPipeDesktopGraphNodeUI;
import org.hkijena.jipipe.desktop.app.grapheditor.commons.nodeui.events.DefaultNodeUIActionRequestedEvent;
import org.hkijena.jipipe.desktop.app.grapheditor.commons.nodeui.events.DefaultNodeUIActionRequestedEventListener;
import org.hkijena.jipipe.desktop.app.grapheditor.commons.nodeui.events.NodeUIActionRequestedEvent;
import org.hkijena.jipipe.desktop.app.grapheditor.commons.nodeui.events.NodeUIActionRequestedEventListener;
import org.hkijena.jipipe.desktop.app.grapheditor.contextpanel.JIPipeDesktopGraphEditorContextPanel;
import org.hkijena.jipipe.desktop.app.history.JIPipeDesktopCrossContextUndoDialog;
import org.hkijena.jipipe.desktop.app.shortcuts.JIPipeDesktopShortcutDispatcher;
import org.hkijena.jipipe.desktop.app.shortcuts.ShortcutScope;
import org.hkijena.jipipe.desktop.commons.components.icons.SolidColorIcon;
import org.hkijena.jipipe.desktop.commons.components.renderers.JIPipeDesktopGenericListCellRenderer;
import org.hkijena.jipipe.desktop.commons.components.toolbar.JIPipeDesktopToolBar;
import org.hkijena.jipipe.desktop.commons.components.toolbar.JIPipeDesktopToolBarAction;
import org.hkijena.jipipe.desktop.commons.components.zoom.JIPipeDesktopZoomControlUI;
import org.hkijena.jipipe.desktop.commons.dialogs.JIPipeDesktopDialogs;
import org.hkijena.jipipe.plugins.canvasnotes.tools.ArrowNoteGraphNodeTool;
import org.hkijena.jipipe.plugins.canvasnotes.tools.EditNotesGraphNodeTool;
import org.hkijena.jipipe.plugins.canvasnotes.tools.ImageBoxNoteGraphNodeTool;
import org.hkijena.jipipe.plugins.canvasnotes.tools.TextBoxNoteGraphNodeTool;
import org.hkijena.jipipe.plugins.parameters.library.markup.HTMLText;
import org.hkijena.jipipe.plugins.parameters.library.pairs.StringAndStringPairParameter;
import org.hkijena.jipipe.plugins.parameters.library.pairs.StringAndStringPairParameterList;
import org.hkijena.jipipe.plugins.settings.application.JIPipeFileChooserApplicationSettings;
import org.hkijena.jipipe.plugins.settings.application.JIPipeGraphEditorUIApplicationSettings;
import org.hkijena.jipipe.plugins.settings.SettingsKeys;
import org.hkijena.jipipe.utils.*;
import org.hkijena.jipipe.utils.json.JIPipePathMetadataStore;
import org.hkijena.jipipe.utils.json.JsonUtils;
import org.hkijena.jipipe.utils.ui.CopyImageToClipboard;
import org.hkijena.jipipe.utils.ui.JIPipeDesktopDockPanel;
import org.hkijena.jipipe.utils.ui.ListSelectionMode;
import org.jfree.graphics2d.svg.SVGGraphics2D;
import org.jfree.graphics2d.svg.SVGUtils;
import org.scijava.Disposable;

import javax.imageio.ImageIO;
import javax.swing.*;
import java.awt.*;
import java.awt.event.*;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Path;
import java.util.*;
import java.util.List;

import javax.swing.event.PopupMenuEvent;
import javax.swing.event.PopupMenuListener;

import static org.hkijena.jipipe.desktop.commons.components.toolbar.JIPipeDesktopToolBarSolver.Tier;

/**
 * A panel around {@link JIPipeDesktopGraphCanvasUI} that comes with scrolling/panning, properties panel,
 * and a menu bar
 */
public abstract class JIPipeDesktopGraphEditorUI extends JIPipeDesktopWorkbenchPanel implements MouseListener, MouseMotionListener, Disposable, JIPipeGraph.GraphChangedEventListener,
        JIPipeDesktopGraphCanvasUINodeSelectionChangedEventListener,
        JIPipeDesktopGraphCanvasUINodeSelectedEventListener,
        DefaultNodeUIActionRequestedEventListener,
        NodeUIActionRequestedEventListener,
        JIPipeDesktopDockPanel.StateSavedEventListener, JIPipeDesktopDockPanel.PanelSideVisibilityChangedEventListener {

    public static final String DOCK_LOG = "LOG_v2";
    public static final String DOCK_HISTORY = "HISTORY";
    public static final String DOCK_ERRORS = "ERRORS";
    public static final String DOCK_CALCULATOR = "CALCULATOR";
    public static final String DOCK_CONTEXT_PANEL = "CONTEXT_PANEL";
    public static final String DOCK_FIND = "FIND";
    public static final String DOCK_RELATIONS = "RELATIONS";
    /**
     * The AI assistant dock. Shared by the pipeline and compartments editors
     * (and the project overview), registered when the AI feature is enabled,
     * and answered by the editor's shortcut scope for the {@code ai.open-panel}
     * / {@code ai.new-session} actions.
     */
    public static final String DOCK_AI_ASSISTANT = "AI_ASSISTANT";

    /**
     * Maps the graph editor tool classes to the ids of the shortcut actions
     * that select them: the five core tools and the four canvas notes tools
     * (registered by the canvasnotes plugin).
     */
    private static final Map<Class<? extends JIPipeDesktopGraphEditorTool>, String> TOOL_SHORTCUT_IDS = Map.of(
            DefaultGraphEditorTool.class, JIPipeShortcutActions.TOOL_DEFAULT.id(),
            MoveNodesGraphEditorTool.class, JIPipeShortcutActions.TOOL_MOVE.id(),
            ConnectGraphEditorTool.class, JIPipeShortcutActions.TOOL_CONNECT.id(),
            RewireGraphEditorTool.class, JIPipeShortcutActions.TOOL_REWIRE.id(),
            CropViewGraphEditorTool.class, JIPipeShortcutActions.TOOL_CROP_VIEW.id(),
            EditNotesGraphNodeTool.class, EditNotesGraphNodeTool.SHORTCUT_ACTION_ID,
            TextBoxNoteGraphNodeTool.class, TextBoxNoteGraphNodeTool.SHORTCUT_ACTION_ID,
            ArrowNoteGraphNodeTool.class, ArrowNoteGraphNodeTool.SHORTCUT_ACTION_ID,
            ImageBoxNoteGraphNodeTool.class, ImageBoxNoteGraphNodeTool.SHORTCUT_ACTION_ID);

    private final JIPipeGraphEditorUIApplicationSettings graphUISettings;
    private final JIPipeDesktopGraphCanvasUI canvasUI;
    private final JIPipeGraph graph;
    private final JIPipeHistoryJournal historyJournal;
    private final List<JIPipeDesktopGraphEditorTool> tools = new ArrayList<>();
    private final Map<Class<? extends JIPipeDesktopGraphEditorTool>, JIPipeDesktopGraphEditorTool> toolMap = new HashMap<>();
    private final BiMap<JIPipeDesktopToggleableGraphEditorTool, JToggleButton> toolToggles = HashBiMap.create();
    private final JIPipeDesktopToolBar toolBar = new JIPipeDesktopToolBar();
    private final JIPipeDesktopDockPanel dockPanel = new JIPipeDesktopDockPanel();
    private final JIPipeDesktopGraphEditorContextPanel contextPanel = new JIPipeDesktopGraphEditorContextPanel(this);
    /**
     * The live binding to {@link SettingsKeys#SHOW_DOCK_TOOLBAR_LABELS}. Bound
     * once with this editor, subscribed for live updates and written through
     * when the dock panel's own toggle changes. Released in {@link #dispose()}
     * - a binding registers a document path listener, so its owner must close
     * it when the owner dies.
     */
    private SettingsBinding<Boolean> showDockToolbarLabelsBinding;
    /**
     * The dock panel's "show toolbar labels" toggle listener, held as a field
     * so {@link #dispose()} can unsubscribe it. (A subscription made with
     * {@code subscribeLambda} cannot be removed: the emitter's
     * {@code LambdaSubscriber} never matches a listener.)
     */
    private final JIPipeParameterCollection.ParameterChangedEventListener
            showDockToolbarLabelsParameterListener = this::onDockPanelParameterChanged;
    /**
     * The single live binding to {@link SettingsKeys#DOCK_LAYOUT_TEMPLATES},
     * shared by the read ({@link #getDockStateTemplates()}) and the write
     * ({@link #saveDockStateTemplates()}) path of both graph editor flavors,
     * created lazily and released in {@link #dispose()}. Binding per action
     * instead would leak one document listener per "Save layout" click.
     */
    private SettingsBinding<StringAndStringPairParameterList> dockLayoutTemplatesBinding;
    /**
     * The shortcut scope of this editor, registered with the application
     * shortcut dispatcher in {@link #initializeShortcutScope()} and
     * unregistered in {@link #dispose()}. One scope per editor instance: the
     * flavors inherit the scope from this base class and do not register
     * their own.
     */
    private ShortcutScope shortcutScope;
    /**
     * The window-root shortcut scope of this editor's dock panel toggles,
     * installed in {@link #addNotify()} (the enclosing window's root pane
     * exists only once this editor is displayable) and unregistered in
     * {@link #removeNotify()} and {@link #dispose()}. Its resolver answers
     * only {@code dock:<panel-id>} ids and only while this editor is
     * showing, so dock toggles fire regardless of where inside the window
     * the focus is, while a hidden editor tab declines.
     */
    private ShortcutScope dockShortcutScope;
    /**
     * The per-chord tool cycle state of the scope resolver: for every shared
     * effective chord (an immutable variant list, e.g. the LEGACY preset's
     * ESC on the default tool and the notes-edit tool), the id of the tool
     * whose selection the most recent cycle fire selected. The next fire of
     * the same chord advances to the next tool in the chord group
     * (deterministic registry order, wrapping); a chord that never fired is
     * cold and starts from the currently selected tool. Updated by
     * {@link #selectTool} for any selection through a tool that carries the
     * chord, so manual selections also steer the cycle.
     */
    private final Map<List<List<KeyStroke>>, String> lastFiredToolIdByChord = new LinkedHashMap<>();
    private JScrollPane scrollPane;
    /**
     * The floating map panel over the canvas, placed on the overlay's drag
     * layer. Created in {@link #initialize()} before the toolbar, so the
     * map toggle can bind to it.
     */
    private JIPipeDesktopFloatingMapPanel floatingMapPanel;
    /**
     * The toolbar toggle that shows or hides {@link #floatingMapPanel}.
     */
    private JToggleButton mapToggle;
    /**
     * The live binding to {@link #getMapStateKey()}. Created lazily (the
     * editor may be built before the settings service exists) and closed in
     * {@link #closeDockStateBinding()} when the editor is disposed. A
     * binding registers a document path listener, so its owner must close it
     * when the owner dies.
     */
    private SettingsBinding<JIPipeDesktopMapState> mapStateBinding;
    private Point panningOffset = null;
    private Point panningScrollbarOffset = null;
    private boolean isPanning = false;
    /** Whether {@link #dispose()} already ran (it is idempotent). */
    private boolean disposed;
    private Set<JIPipeNodeInfo> addableAlgorithms = new HashSet<>();
    private JIPipeDesktopToggleableGraphEditorTool currentTool;

    /**
     * @param workbenchUI    the workbench
     * @param graph          the algorithm graph
     * @param compartment    the graph compartment to display. Set to null to display all compartments
     * @param historyJournal object that tracks the history of this graph. Set to null to disable the undo feature.
     */
    public JIPipeDesktopGraphEditorUI(JIPipeDesktopWorkbench workbenchUI, JIPipeGraph graph, UUID compartment, JIPipeHistoryJournal historyJournal, JIPipeGraphEditorUIApplicationSettings settings) {
        super(workbenchUI);
        this.graph = graph;
        this.historyJournal = historyJournal;
        this.canvasUI = new JIPipeDesktopGraphCanvasUI(getDesktopWorkbench(), this, graph, compartment, historyJournal);
        this.graphUISettings = settings;

        initialize();
        graph.getGraphChangedEventEmitter().subscribeWeak(this);

        initializeShortcutScope();
        SwingUtilities.invokeLater(() -> {
            canvasUI.crop(true);
            selectDefaultTool();
        });

        restoreDockStateFromSettings();
        // Without a settings service there is no stored or default dock state
        // to restore; the default Tools pin still applies
        if (!JIPipe.isInstantiated()) {
            dockPanel.pinDock(DOCK_CONTEXT_PANEL);
        }
        initializeMapStateFromSettings();

        dockPanel.getPanelSideVisibilityChangedEventEmitter().subscribe(this);
        rebuildContextPanel();
    }

    /**
     * @param workbenchUI    the workbench
     * @param graph          the algorithm graph
     * @param compartment    the graph compartment to display. Set to null to display all compartments
     * @param historyJournal object that tracks the history of this graph. Set to null to disable the undo feature.
     */
    public JIPipeDesktopGraphEditorUI(JIPipeDesktopWorkbench workbenchUI, JIPipeGraph graph, UUID compartment, JIPipeHistoryJournal historyJournal) {
        this(workbenchUI, graph, compartment, historyJournal, JIPipeGraphEditorUIApplicationSettings.getInstance());
    }

    protected abstract void restoreDockStateFromSettings();

    protected abstract void saveDockStateToSettings();

    /**
     * @return the settings key that stores this flavor's floating map state
     * (the counterpart of the flavor's dock state). A flavor that does not
     * persist its map (see
     * {@link org.hkijena.jipipe.desktop.app.compat.JIPipeDesktopRunSingleAlgorithmSettingsPanelIOEditor})
     * returns null and keeps {@link #initializeMapStateFromSettings()} and
     * {@link #saveMapStateToSettings()} inert, so the key is never read or
     * written.
     */
    protected abstract JIPipeSettingKey<JIPipeDesktopMapState> getMapStateKey();

    /**
     * Connects the floating map panel to {@link #getMapStateKey()}, using the
     * same binding pattern as the flavor dock states: the stored value is
     * applied to the panel, every change made by another view (a second
     * graph editor, the settings UI, a merged foreign write) is re-applied
     * live, and the panel's own changes are written through by
     * {@link #saveMapStateToSettings()}.
     */
    protected void initializeMapStateFromSettings() {
        if (!JIPipe.isInstantiated()) {
            return;
        }
        mapStateBinding = JIPipe.getSettingsService().bind(getMapStateKey());
        applyMapState(mapStateBinding.get());
        mapStateBinding.subscribe(this::applyMapState);
    }

    /**
     * Applies a map state to the floating map panel and syncs the toolbar
     * toggle. The panel itself ignores states equal to the current one, so
     * the echo of our own write is inert.
     *
     * @param state the (new) map state
     */
    private void applyMapState(JIPipeDesktopMapState state) {
        floatingMapPanel.applyState(state);
        mapToggle.setSelected(state.isVisible());
    }

    /**
     * Writes the floating map panel's state through to
     * {@link #getMapStateKey()}. Called after every user change of the map
     * (move, resize, lock, layers, visibility), never per mouse move.
     */
    protected void saveMapStateToSettings() {
        if (JIPipe.isInstantiated()) {
            if (mapStateBinding == null) {
                mapStateBinding = JIPipe.getSettingsService().bind(getMapStateKey());
            }
            mapStateBinding.set(floatingMapPanel.getState());
        }
    }

    /**
     * Shows or hides the floating map: the shared path of the toolbar toggle
     * and the map header's hide button (the map panel invokes this method).
     *
     * @param visible whether the map is shown
     */
    void setMapVisible(boolean visible) {
        floatingMapPanel.setVisibleInCanvas(visible);
        mapToggle.setSelected(visible);
        saveMapStateToSettings();
    }

    @Override
    public void dispose() {
        // Idempotent: an editor tab is disposed when the user closes the tab
        // (forceCloseTab) and again when the project window closes (the tab
        // pane's teardown). The bindings' close() is idempotent, but the
        // unsubscribe/canvas work must not repeat.
        if (disposed) {
            return;
        }
        disposed = true;
        graph.getGraphChangedEventEmitter().unsubscribe(this);
        dockPanel.getParameterChangedEventEmitter().unsubscribe(showDockToolbarLabelsParameterListener);
        // The scopes must not outlive the editor: a disposed scope would
        // still resolve runnables against the dead canvas. The dock scope
        // is normally removed in removeNotify(); unregistering it here as
        // well covers dispose paths that do not detach the editor (both
        // unregister calls are no-ops for an already-removed scope).
        if (shortcutScope != null) {
            JIPipeDesktopShortcutDispatcher.getInstance().unregisterScope(shortcutScope);
            shortcutScope = null;
        }
        if (dockShortcutScope != null) {
            JIPipeDesktopShortcutDispatcher.getInstance().unregisterScope(dockShortcutScope);
            dockShortcutScope = null;
        }
        // Each binding owns a document path listener: release the ones this
        // editor created, so opening and closing editors does not accumulate
        // listeners for the life of the JVM.
        if (showDockToolbarLabelsBinding != null) {
            showDockToolbarLabelsBinding.close();
            showDockToolbarLabelsBinding = null;
        }
        if (dockLayoutTemplatesBinding != null) {
            dockLayoutTemplatesBinding.close();
            dockLayoutTemplatesBinding = null;
        }
        closeDockStateBinding();
        canvasUI.dispose();
    }

    /**
     * Releases the base-owned map-state binding, then lets the flavor
     * release its own dock-state binding. Overridden by every flavor that
     * binds a dock state: the override must call
     * {@code super.closeDockStateBinding()} (the map binding is owned by
     * this base class) and close its own dock-state binding field.
     */
    protected void closeDockStateBinding() {
        if (mapStateBinding != null) {
            mapStateBinding.close();
            mapStateBinding = null;
        }
    }

    @Override
    public void onDockPanelStateSaved(JIPipeDesktopDockPanel.StateSavedEvent event) {
        saveDockStateToSettings();
    }

    public JIPipeGraphEditorUIApplicationSettings getGraphUISettings() {
        return graphUISettings;
    }

    /**
     * Registers the editor's shortcut scope with the application-wide
     * shortcut dispatcher (which is installed there as well). The resolver
     * answers, for a shortcut action id:
     * <ul>
     *     <li>context action ids: the canvas context action with this id,
     *     only when it matches the current selection (mirroring the old
     *     per-canvas hotkey dispatcher)</li>
     *     <li>tool ids: selecting the mapped graph editor tool</li>
     *     <li>editor-level ids: undo, redo, zoom, and selection moves</li>
     * </ul>
     * Anything else resolves to null, so the dispatcher falls through to the
     * next scope. Dock toggle ids are deliberately not answered here: this
     * scope stays focus-bound (context actions and tools are
     * selection/canvas-dependent), while dock toggles must fire regardless
     * of the focus location and resolve through the window-root dock scope
     * installed by {@link #installDockShortcutScope()}.
     */
    private void initializeShortcutScope() {
        shortcutScope = new ShortcutScope(this, actionId -> {
            // Context actions: the first action carrying the id must match
            // the current selection, otherwise the action is unavailable
            Set<JIPipeDesktopGraphInteractiveObjectUI> selection = canvasUI.getSelectionManager().getSelection();
            for (GraphInteractiveObjectUIContextAction action : canvasUI.getContextActions()) {
                if (action == null || !actionId.equals(action.getShortcutActionId()))
                    continue;
                if (!action.matches(selection))
                    return null;
                return () -> {
                    // Mirror the old canvas hotkey dispatcher: place the
                    // graph edit cursor at the mouse position, so
                    // cursor-relative actions ("add node here") act there
                    Point mousePosition = canvasUI.getMousePosition(true);
                    if (mousePosition != null) {
                        canvasUI.setGraphEditCursor(mousePosition);
                    }
                    action.run(canvasUI, selection);
                };
            }
            // Tools: selecting the mapped graph editor tool. Tools that
            // share one effective chord (design Section 7: cycling on a
            // repeated press of a shared chord is kept, e.g. the LEGACY
            // preset's ESC on the default tool and the notes-edit tool)
            // cycle on repeated presses; a solo chord re-selects its own
            // tool. The cycle target differs from this candidate id when the
            // chord belongs to another tool of the group, in which case this
            // resolver returns null so the dispatcher falls through to that
            // candidate (the status bar then reports the action that fired)
            for (Map.Entry<Class<? extends JIPipeDesktopGraphEditorTool>, String> toolEntry : TOOL_SHORTCUT_IDS.entrySet()) {
                if (toolEntry.getValue().equals(actionId)) {
                    JIPipeDesktopGraphEditorTool tool = toolMap.get(toolEntry.getKey());
                    if (tool == null) {
                        return null;
                    }
                    if (!actionId.equals(resolveToolCycleTarget(actionId))) {
                        // This press cycles to the next tool of the chord
                        // group: let the dispatcher fall through to that
                        // candidate, so the status bar reports the action
                        // that actually fires.
                        return null;
                    }
                    return () -> selectTool(tool);
                }
            }
            // Editor-level actions
            if (JIPipeShortcutActions.EDITOR_UNDO.id().equals(actionId)) {
                return this::undo;
            } else if (JIPipeShortcutActions.EDITOR_REDO.id().equals(actionId)) {
                return this::redo;
            } else if (JIPipeShortcutActions.EDITOR_ZOOM_IN.id().equals(actionId)) {
                return canvasUI::zoomIn;
            } else if (JIPipeShortcutActions.EDITOR_ZOOM_OUT.id().equals(actionId)) {
                return canvasUI::zoomOut;
            } else if (JIPipeShortcutActions.EDITOR_ZOOM_RESET.id().equals(actionId)) {
                return canvasUI::resetZoom;
            } else if (JIPipeShortcutActions.EDITOR_MOVE_SELECTION_LEFT.id().equals(actionId)) {
                return () -> canvasUI.moveSelection(-1, 0, false);
            } else if (JIPipeShortcutActions.EDITOR_MOVE_SELECTION_RIGHT.id().equals(actionId)) {
                return () -> canvasUI.moveSelection(1, 0, false);
            } else if (JIPipeShortcutActions.EDITOR_MOVE_SELECTION_UP.id().equals(actionId)) {
                return () -> canvasUI.moveSelection(0, -1, false);
            } else if (JIPipeShortcutActions.EDITOR_MOVE_SELECTION_DOWN.id().equals(actionId)) {
                return () -> canvasUI.moveSelection(0, 1, false);
            } else if (JIPipeShortcutActions.AI_OPEN_PANEL.id().equals(actionId)) {
                // The AI dock: activate the panel when this editor holds one
                // (it is registered only when the AI feature is enabled AND
                // this editor is hosted on a project workbench). A non-project
                // editor (a bare graph tab) declines, so the action stays
                // listed in the command bar but unresolvable there.
                if (getDockPanel().containsPanel(DOCK_AI_ASSISTANT)) {
                    return () -> getDockPanel().activatePanel(DOCK_AI_ASSISTANT, true);
                }
                return null;
            } else if (JIPipeShortcutActions.AI_NEW_SESSION.id().equals(actionId)) {
                // A new AI session: the default agent (last used) or the
                // picker. The panel is reached through the dock component; a
                // missing panel (AI disabled) declines the action.
                JIPipeDesktopAIAssistantPanel panel = getDockPanel().getPanelComponent(DOCK_AI_ASSISTANT,
                        JIPipeDesktopAIAssistantPanel.class);
                if (panel != null) {
                    return panel::startNewSessionDefault;
                }
                return null;
            } else {
                return null;
            }
        });
        JIPipeDesktopShortcutDispatcher.getInstance().registerScope(shortcutScope);
    }

    /**
     * Installs the window-root shortcut scope of this editor's dock panel
     * toggles. Called from {@link #addNotify()}: the enclosing window's root
     * pane exists only once this editor is displayable, so the
     * constructor-time registration of the editor scope cannot host it.
     * <p>
     * The scope is rooted at the enclosing window's root pane (the same root
     * resolution as the dock panel's own scope, see
     * {@link JIPipeDesktopDockPanel#installShortcutScope()}): dock toggles
     * are window-level UI (show/hide a panel) and must fire no matter where
     * inside the window the focus is, unlike the editor scope's context
     * actions and tools, which stay focus-bound by design. Containment is
     * window-level ({@link ShortcutScope#windowLevel(JComponent, Resolver)}),
     * so the scope contains the focus in every focus state of the window,
     * including a focus owner that is the window itself or {@code null}
     * (transient states, e.g. right after a tab switch); the focus owner of
     * a modal dialog has a different window ancestor and stays excluded.
     * <p>
     * The resolver answers only {@code dock:<panel-id>} ids, delegating to
     * {@link JIPipeDesktopDockPanel#resolveDockToggle(String)}, and only
     * while this editor is showing: hidden editor tabs stay in the component
     * hierarchy, so their window-root scopes would still contain the focus,
     * and since all window-root scopes share the same depth the
     * registration-order tie-break would let a hidden tab hijack the id from
     * the visible tab. The {@code isShowing()} guard makes hidden tabs
     * decline (visible tab wins). Multi-window safe: a window's root pane
     * never contains another window's focus owner.
     * <p>
     * Degenerate fallback: without a root pane (a component hierarchy never
     * attached to a window, e.g. some headless test hierarchies) no dock
     * scope can be rooted, so the dock toggles of this editor stay
     * unresolvable by the dispatcher instead of firing from the wrong
     * context.
     */
    private void installDockShortcutScope() {
        JRootPane rootPane = SwingUtilities.getRootPane(this);
        if (rootPane == null) {
            return;
        }
        dockShortcutScope = ShortcutScope.windowLevel(rootPane, actionId -> {
            if (actionId == null || !actionId.startsWith("dock:")) {
                return null;
            }
            if (!JIPipeDesktopGraphEditorUI.this.isShowing()) {
                return null;
            }
            return dockPanel.resolveDockToggle(actionId);
        });
        JIPipeDesktopShortcutDispatcher.getInstance().registerScope(dockShortcutScope);
    }

    @Override
    public void addNotify() {
        super.addNotify();
        // A disposed editor must never hold a scope; addNotify after
        // dispose has no production path, the guard only pins the invariant
        if (!disposed && dockShortcutScope == null) {
            installDockShortcutScope();
        }
    }

    @Override
    public void removeNotify() {
        // The dock scope is rooted at the window's root pane: it must not
        // outlive this editor's attachment to that window (removeNotify
        // also fires on window teardown). addNotify() reinstalls it if the
        // editor is attached to a window again.
        if (dockShortcutScope != null) {
            JIPipeDesktopShortcutDispatcher.getInstance().unregisterScope(dockShortcutScope);
            dockShortcutScope = null;
        }
        super.removeNotify();
    }

    public JScrollPane getScrollPane() {
        return scrollPane;
    }

    public JIPipeDesktopGraphCanvasUI getCanvasUI() {
        return canvasUI;
    }

    public JIPipeDesktopFloatingMapPanel getFloatingMapPanel() {
        return floatingMapPanel;
    }

    private void initialize() {
        // The application-wide shortcut dispatcher: installed once (idempotent),
        // before any scope registers itself
        JIPipeDesktopShortcutDispatcher.install();
        setLayout(new BorderLayout());

        canvasUI.updateInteractiveObjects(true);
        canvasUI.getSelectionManager().getNodeUISelectedEventEmitter().subscribe(this);
        canvasUI.getSelectionManager().getNodeSelectionChangedEventEmitter().subscribe(this);
        canvasUI.getDefaultAlgorithmUIActionRequestedEventEmitter().subscribe(this);
        canvasUI.getNodeUIActionRequestedEventEmitter().subscribe(this);
        canvasUI.addMouseListener(this);
        canvasUI.addMouseMotionListener(this);
        scrollPane = new JScrollPane(canvasUI);
        scrollPane.getVerticalScrollBar().setUnitIncrement(25);
        scrollPane.getHorizontalScrollBar().setUnitIncrement(25);
        scrollPane.setHorizontalScrollBarPolicy(JScrollPane.HORIZONTAL_SCROLLBAR_AS_NEEDED);
        scrollPane.setVerticalScrollBarPolicy(JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED);

        JLayeredPane mapOverlay = new JLayeredPane();
        mapOverlay.add(scrollPane, JLayeredPane.DEFAULT_LAYER);
        floatingMapPanel = new JIPipeDesktopFloatingMapPanel(this);
        mapOverlay.add(floatingMapPanel, JLayeredPane.DRAG_LAYER);
        // A layered pane has no layout manager: keep the scroll pane
        // covering the overlay at all times
        mapOverlay.addComponentListener(new ComponentAdapter() {
            @Override
            public void componentResized(ComponentEvent e) {
                scrollPane.setBounds(0, 0, mapOverlay.getWidth(), mapOverlay.getHeight());
                // Manual bounds trigger no layout pass: revalidate and repaint
                // explicitly so the viewport follows the grown scroll pane
                scrollPane.revalidate();
                scrollPane.repaint();
                // The canvas preferred size is content-driven: it does not
                // follow the overlay when the content exceeds the viewport,
                // so the map re-clamps against the resized overlay here
                floatingMapPanel.reclampToOverlay();
            }
        });
        JPanel mainPanel = new JPanel(new BorderLayout());
        // The toolbar stays outside the overlay, so the floating map can
        // never cover it; the overlay wraps only the scroll pane
        mainPanel.add(mapOverlay, BorderLayout.CENTER);
        mainPanel.add(toolBar, BorderLayout.NORTH);

        dockPanel.setMainComponent(mainPanel);
        dockPanel.getStateSavedEventEmitter().subscribe(this);
        initializeShowDockToolbarLabels();
        dockPanel.addDockPanel(DOCK_CONTEXT_PANEL,
                "Tools",
                JIPipe.RESOURCES.getIcon24("actions/tools-wizard.png"),
                JIPipeDesktopDockPanel.PanelLocation.TopRight,
                false,
                -100,
                contextPanel);

        add(dockPanel, BorderLayout.CENTER);

        initializeToolBar();
    }

    /**
     * Connects the dock panel's "show toolbar labels" toggle to
     * {@link SettingsKeys#SHOW_DOCK_TOOLBAR_LABELS}.
     * <p>
     * The binding is the single source of truth: the stored value is applied
     * to the panel at construction, every change made by any other view (a
     * second graph editor, the settings UI, a merged foreign write) is
     * re-applied live, and the panel's own toggle is written through. The
     * echo of an applied value is inert: the binding never reports a value
     * equal to the current one, and applying compares before it touches the
     * panel.
     */
    private void initializeShowDockToolbarLabels() {
        if (!JIPipe.isInstantiated()) {
            return;
        }
        showDockToolbarLabelsBinding = JIPipe.getSettingsService().bind(SettingsKeys.SHOW_DOCK_TOOLBAR_LABELS);
        applyShowDockToolbarLabels(showDockToolbarLabelsBinding.get());
        showDockToolbarLabelsBinding.subscribe(this::applyShowDockToolbarLabels);
        dockPanel.getParameterChangedEventEmitter().subscribe(showDockToolbarLabelsParameterListener);
    }

    /**
     * Writes the dock panel's own toggle state through the binding. A stable
     * field (not a lambda) so {@link #dispose()} can unsubscribe it.
     *
     * @param event the parameter change event of the dock panel
     */
    private void onDockPanelParameterChanged(JIPipeParameterCollection.ParameterChangedEvent event) {
        if ("show-toolbar-labels".equals(event.getKey()) && showDockToolbarLabelsBinding != null) {
            showDockToolbarLabelsBinding.set(dockPanel.isShowToolbarLabels());
        }
    }

    /**
     * @param showLabels the stored value; applied to the dock panel only when
     *                   it differs from what the panel shows
     */
    private void applyShowDockToolbarLabels(boolean showLabels) {
        if (dockPanel.isShowToolbarLabels() != showLabels) {
            dockPanel.setShowToolbarLabels(showLabels);
        }
    }

    /**
     * Builds the toolbar groups (work item #1433). The flat sort order is both the row
     * order and the degradation order (higher tier degrades first), so the tiers and the
     * right-aligned flags are chosen jointly: the tools and the selection context buttons
     * form the left run, and the right-aligned right run renders edit, view, zoom with the
     * zoom control at the row's right edge (eye-pass ruling 2026-12-04: the zoom control
     * sits right-most as it did before the port; within the P1 coupling this makes it the
     * first right-cluster group to collapse under width pressure, where its zoom menu
     * mirrors into the collapsed presentation). Under width pressure the context group
     * gives way first, then zoom, then view, then edit; the tools (ANCHOR) never degrade.
     */
    private void initializeToolBar() {
        JIPipeDesktopToolBar.Group toolsGroup = toolBar.getOrCreateGroup("tools", "Tools", Tier.ANCHOR, 0);
        for (JIPipeDesktopGraphEditorTool tool : collectTools(JIPipeDesktopToggleableGraphEditorTool.class)) {
            JIPipeDesktopToolBarAction action = JIPipeDesktopToolBarAction.toggle(tool.getName(),
                    TooltipUtils.createTooltipWithShortcutText(tool.getName(), tool.getTooltip(),
                            shortcutVariantsText(TOOL_SHORTCUT_IDS.get(tool.getClass()))),
                    tool.getIcon(), false, button -> selectTool(tool));
            toolToggles.put((JIPipeDesktopToggleableGraphEditorTool) tool, (JToggleButton) action.getFirstComponent());
            toolsGroup.addAction(action);
        }

        JIPipeDesktopToolBar.Group contextGroup = toolBar.getOrCreateGroup("context", "Selection", Tier.TERTIARY, 0);
        contextGroup.setVisible(false); // rebuilt by updateContextToolbar() on selection changes

        JIPipeDesktopToolBar.Group zoomGroup = toolBar.getOrCreateGroup("zoom", "Zoom", Tier.PRIMARY, 2);
        zoomGroup.setRightAligned(true);
        zoomGroup.addAction(JIPipeDesktopToolBarAction.zoomControl(new JIPipeDesktopZoomControlUI(new GraphCanvasZoomBinding())));

        if (getHistoryJournal() != null) {
            JIPipeDesktopToolBar.Group editGroup = toolBar.getOrCreateGroup("edit", "Edit", Tier.PRIMARY, 0);
            editGroup.setRightAligned(true);
            editGroup.addAction(JIPipeDesktopToolBarAction.button("Undo",
                    TooltipUtils.createTooltipWithShortcutText("Undo", null, shortcutVariantsText(JIPipeShortcutActions.EDITOR_UNDO.id())),
                    JIPipe.RESOURCES.getIcon16("actions/undo.png"), this::undo));
            editGroup.addAction(JIPipeDesktopToolBarAction.button("Redo",
                    TooltipUtils.createTooltipWithShortcutText("Redo", null, shortcutVariantsText(JIPipeShortcutActions.EDITOR_REDO.id())),
                    JIPipe.RESOURCES.getIcon16("actions/edit-redo.png"), this::redo));
        }

        JIPipeDesktopToolBar.Group viewGroup = toolBar.getOrCreateGroup("view", "View", Tier.PRIMARY, 1);
        viewGroup.setRightAligned(true);
        for (JIPipeDesktopGraphEditorTool tool : collectTools(JIPipeDesktopActionGraphEditorTool.class)) {
            viewGroup.addAction(JIPipeDesktopToolBarAction.button(tool.getName(),
                    TooltipUtils.createTooltipWithShortcutText(tool.getName(), tool.getTooltip(),
                            shortcutVariantsText(TOOL_SHORTCUT_IDS.get(tool.getClass()))),
                    tool.getIcon(), () -> selectTool(tool)));
        }
        viewGroup.addAction(createLayoutMenuAction());
        viewGroup.addAction(createSnapshotMenuAction());
        JIPipeDesktopToolBarAction mapAction = JIPipeDesktopToolBarAction.toggle("Show map", "Show or hide the floating map",
                JIPipe.RESOURCES.getIcon16("actions/map.png"), false, button -> setMapVisible(button.isSelected()));
        mapToggle = (JToggleButton) mapAction.getFirstComponent();
        viewGroup.addAction(mapAction);

        toolBar.rebuild();
    }

    /**
     * Collects the registered tools of the given base class that support this editor,
     * registers them in {@link #toolMap} and {@link #tools}, and returns them sorted by
     * category and priority (the tool-collection half of the old initializeEditingToolbar).
     *
     * @param baseClass the tool base class
     * @return the new tools, sorted by category and priority
     */
    private List<JIPipeDesktopGraphEditorTool> collectTools(Class<? extends JIPipeDesktopGraphEditorTool> baseClass) {
        List<JIPipeDesktopGraphEditorTool> newTools = new ArrayList<>();
        for (Class<? extends JIPipeDesktopGraphEditorTool> klass : JIPipe.getInstance().getGraphEditorTools().getRegisteredTools()) {
            if (baseClass.isAssignableFrom(klass) && !toolMap.containsKey(klass)) {
                JIPipeDesktopGraphEditorTool tool = (JIPipeDesktopGraphEditorTool) ReflectionUtils.newInstance(klass);
                if (tool.supports(this)) {
                    tool.setGraphEditor(this);
                    toolMap.put(klass, tool);
                    newTools.add(tool);
                }
            }
        }
        newTools.sort(Comparator.comparing(JIPipeDesktopGraphEditorTool::getCategory).thenComparing(JIPipeDesktopGraphEditorTool::getPriority));
        tools.addAll(newTools);
        return newTools;
    }

    /**
     * Creates the layout menu action of the view group: a menu button whose popup is
     * refilled on every show (dock state templates can change at runtime), and whose
     * refill also runs when the rows are mirrored into a collapsed-menu or drawer popup,
     * so the mirror is as fresh as the expanded popup.
     *
     * @return the action
     */
    private JIPipeDesktopToolBarAction createLayoutMenuAction() {
        JIPipeDesktopToolBarAction action = JIPipeDesktopToolBarAction.menuButton("Layout", "Layout",
                JIPipe.RESOURCES.getIcon16("actions/sidebar.png"));
        Runnable refill = () -> fillLayoutMenu(action.getPopupMenu());
        action.getPopupMenu().addPopupMenuListener(new PopupMenuListener() {
            @Override
            public void popupMenuWillBecomeVisible(PopupMenuEvent e) {
                refill.run();
            }

            @Override
            public void popupMenuWillBecomeInvisible(PopupMenuEvent e) {

            }

            @Override
            public void popupMenuCanceled(PopupMenuEvent e) {

            }
        });
        action.setPopupRefill(refill);
        return action;
    }

    /**
     * Refills the layout menu: the exact items of the old reloadable layout button.
     *
     * @param layoutMenu the popup to refill
     */
    private void fillLayoutMenu(JPopupMenu layoutMenu) {
        layoutMenu.removeAll();

        layoutMenu.add(UIUtils.createMenuItem("Reset layout", "Resets the layout", JIPipe.RESOURCES.getIcon16("actions/edit-clear-history.png"), () -> {
            restoreDefaultDockState();
            saveDockStateToSettings();
        }));

        if (getDockStateTemplates() != null) {

            for (StringAndStringPairParameter template : getDockStateTemplates()) {
                layoutMenu.add(UIUtils.createMenuItem(template.getKey(), "Loads the layout", JIPipe.RESOURCES.getIcon16("actions/sidebar.png"), () -> restoreDockStateTemplate(template.getValue())));
            }

            layoutMenu.addSeparator();

            layoutMenu.add(UIUtils.createMenuItem("Save layout ...", "Saves the current layout", JIPipe.RESOURCES.getIcon16("actions/filesave.png"), this::createDockStateTemplate));
            layoutMenu.add(UIUtils.createMenuItem("Manage layouts ...", "Manages the list of layouts", JIPipe.RESOURCES.getIcon16("actions/configure.png"), this::manageDockStateTemplates));
        }

        layoutMenu.addSeparator();

        JMenuItem autoLayoutItem = new JMenuItem("Auto-layout all nodes", JIPipe.RESOURCES.getIcon16("actions/distribute-unclump.png"));
        autoLayoutItem.addActionListener(e -> {
            if (getHistoryJournal() != null) {
                getHistoryJournal().snapshot("Auto-layout", "Apply auto-layout", getEditingContext(), JIPipe.RESOURCES.getIcon16("actions/distribute-unclump.png"));
            }
            canvasUI.autoLayoutAll();
        });
        layoutMenu.add(autoLayoutItem);

        JCheckBoxMenuItem layoutOnConnectItem = new JCheckBoxMenuItem("Layout nodes on connect",
                JIPipe.RESOURCES.getIcon16("actions/connector-avoid.png"),
                JIPipeGraphEditorUIApplicationSettings.getInstance().isLayoutAfterConnect());
        layoutOnConnectItem.setToolTipText("Auto-layout layout on making data slot connections");
        layoutOnConnectItem.addActionListener(e -> {
            JIPipeGraphEditorUIApplicationSettings.getInstance().setLayoutAfterConnect(layoutOnConnectItem.isSelected());
        });

        layoutMenu.add(layoutOnConnectItem);

        JCheckBoxMenuItem layoutOnAlgorithmFinderItem = new JCheckBoxMenuItem("Layout nodes on 'Find matching node'",
                JIPipe.RESOURCES.getIcon16("actions/connector-avoid.png"),
                JIPipeGraphEditorUIApplicationSettings.getInstance().isLayoutAfterAlgorithmFinder());
        layoutOnAlgorithmFinderItem.setToolTipText("Auto-layout layout on utilizing the 'Find matching node' feature");
        layoutOnAlgorithmFinderItem.addActionListener(e -> {
            JIPipeGraphEditorUIApplicationSettings.getInstance().setLayoutAfterAlgorithmFinder(layoutOnAlgorithmFinderItem.isSelected());
        });
        layoutMenu.add(layoutOnAlgorithmFinderItem);
    }

    /**
     * Creates the snapshot menu action of the view group: the export items of the old
     * snapshot button (clipboard, PNG, SVG).
     *
     * @return the action
     */
    private JIPipeDesktopToolBarAction createSnapshotMenuAction() {
        JMenuItem exportToClipboardItem = new JMenuItem("Copy snapshot to clipboard", JIPipe.RESOURCES.getIcon16("actions/edit-copy.png"));
        exportToClipboardItem.addActionListener(e -> createScreenshotClipboard());
        JMenuItem exportAsPngItem = new JMenuItem("Export as *.png", JIPipe.RESOURCES.getIcon16("actions/viewimage.png"));
        exportAsPngItem.addActionListener(e -> createScreenshotPNG());
        JMenuItem exportAsSvgItem = new JMenuItem("Export as *.svg", JIPipe.RESOURCES.getIcon16("actions/viewimage.png"));
        exportAsSvgItem.addActionListener(e -> createScreenshotSVG());
        return JIPipeDesktopToolBarAction.menuButton("Snapshot", "Snapshot",
                JIPipe.RESOURCES.getIcon16("actions/camera.png"),
                exportToClipboardItem, exportAsPngItem, exportAsSvgItem);
    }

    private void restoreDockStateTemplate(String value) {
        try {
            JIPipeDesktopDockPanel.State state = JsonUtils.readFromString(value, JIPipeDesktopDockPanel.State.class);
            // Legacy templates migrate their always-show flag to the Tools pin (#1367)
            getDockPanel().restoreState(state.migrated(JIPipeDesktopGraphEditorUI.DOCK_CONTEXT_PANEL).withoutContextDockVisibilities());
            saveDockStateToSettings();
        } catch (Throwable e) {
            e.printStackTrace();
            JIPipeDesktopDialogs.message(this, "Load template", "Unable to restore template!");
        }
    }

    /**
     * The saved dock layout templates: the live value of
     * {@link SettingsKeys#DOCK_LAYOUT_TEMPLATES}, read through the one binding
     * this editor holds for that key (created on first use, closed in
     * {@link #dispose()}). Used by both graph editor flavors.
     *
     * @return the templates, or {@code null} when the settings service does
     * not exist yet
     */
    protected StringAndStringPairParameterList getDockStateTemplates() {
        if (JIPipe.isInstantiated()) {
            return dockLayoutTemplatesBinding().get();
        }
        return null;
    }

    /**
     * @return the editor's single template binding, created lazily (the
     * editor may be built before the settings service exists)
     */
    private SettingsBinding<StringAndStringPairParameterList> dockLayoutTemplatesBinding() {
        if (dockLayoutTemplatesBinding == null) {
            dockLayoutTemplatesBinding = JIPipe.getSettingsService().bind(SettingsKeys.DOCK_LAYOUT_TEMPLATES);
        }
        return dockLayoutTemplatesBinding;
    }

    private void manageDockStateTemplates() {
        List<StringAndStringPairParameter> toDelete = UIUtils.getSelectionByDialog(this,
                getDockStateTemplates(),
                Collections.emptyList(),
                "Delete layout templates",
                "Please select the layout to delete",
                new JIPipeDesktopGenericListCellRenderer<>(kv -> new JIPipeDesktopGenericListCellRenderer.RenderedItem(JIPipe.RESOURCES.getIcon16("actions/sidebar.png"), kv.getKey())),
                ListSelectionMode.MultipleInterval);
        getDockStateTemplates().removeAll(toDelete);
        saveDockStateTemplates();
    }

    private void createDockStateTemplate() {
        JIPipeDesktopDialogs.inputText(this, "Input", "Please input the name of the layout:", null)
                .map(String::trim)
                .ifPresent(newValue -> {
                    JIPipeDesktopDockPanel.State currentState = getDockPanel().getCurrentState().withoutContextDockVisibilities();
                    getDockStateTemplates().add(new StringAndStringPairParameter(newValue, JsonUtils.toJsonString(currentState)));
                    saveDockStateTemplates();
                });
    }

    /**
     * Writes the layout template list modified in place by
     * {@link #manageDockStateTemplates()}/{@link #createDockStateTemplate()} to
     * its setting. The list is the live value read from the setting, so it has
     * to go back through the editor's binding - an explicit settings save alone
     * does not see the in-place change. Reuses the binding created by the read
     * path: repeated saves never add a document listener.
     */
    private void saveDockStateTemplates() {
        StringAndStringPairParameterList templates = getDockStateTemplates();
        if (templates == null) {
            return;
        }
        dockLayoutTemplatesBinding().set(templates);
        JIPipe.getSettings().save();
    }

    protected abstract void restoreDefaultDockState();

    /**
     * The binding of the common toolbar's zoom control: delegates to the graph canvas UI and
     * carries the canvas zoom menu rows and the shortcut-aware button tooltips.
     */
    private class GraphCanvasZoomBinding implements JIPipeDesktopZoomControlUI.Binding {

        @Override
        public double getZoom() {
            return canvasUI.getZoom();
        }

        @Override
        public void setZoom(double zoom) {
            canvasUI.setZoom(zoom);
        }

        @Override
        public void zoomIn() {
            canvasUI.zoomIn();
        }

        @Override
        public void zoomOut() {
            canvasUI.zoomOut();
        }

        @Override
        public String getStatusText() {
            return (int) (canvasUI.getZoom() * 100) + "%";
        }

        @Override
        public void populateMenu(JPopupMenu menu) {
            for (double zoom = 0.1; zoom <= 3; zoom += 0.25) {
                JMenuItem changeZoomItem = new JMenuItem((int) (zoom * 100) + "%", JIPipe.RESOURCES.getIcon16("actions/zoom.png"));
                double finalZoom = zoom;
                changeZoomItem.addActionListener(e -> canvasUI.setZoom(finalZoom));
                menu.add(changeZoomItem);
            }
            menu.addSeparator();
            menu.add(UIUtils.createMenuItem("Reset zoom", "Resets the zoom to 100%",
                    JIPipe.RESOURCES.getIcon16("actions/edit-reset.png"), () -> canvasUI.setZoom(1)));
            JMenuItem changeZoomToItem = new JMenuItem("Set zoom value ...");
            changeZoomToItem.addActionListener(e -> {
                // String input (not inputInteger): the value carries a "%" suffix
                JIPipeDesktopDialogs.inputText(JIPipeDesktopGraphEditorUI.this, "Input", "Please enter a new zoom value (in %)", (int) (canvasUI.getZoom() * 100) + "%")
                        .ifPresent(zoomInput -> {
                            String percentageString = zoomInput.replace("%", "");
                            try {
                                int percentage = Integer.parseInt(percentageString);
                                canvasUI.setZoom(percentage / 100.0);
                            } catch (NumberFormatException ex) {
                                ex.printStackTrace();
                            }
                        });
            });
            menu.add(changeZoomToItem);
        }

        @Override
        public String getZoomInTooltip() {
            return TooltipUtils.createTooltipWithShortcutText("Zoom in", null, shortcutVariantsText(JIPipeShortcutActions.EDITOR_ZOOM_IN.id()));
        }

        @Override
        public String getZoomOutTooltip() {
            return TooltipUtils.createTooltipWithShortcutText("Zoom out", null, shortcutVariantsText(JIPipeShortcutActions.EDITOR_ZOOM_OUT.id()));
        }

        @Override
        public String getStatusTooltip() {
            return TooltipUtils.createTooltipWithShortcutText("Change zoom", "Reset zoom", shortcutVariantsText(JIPipeShortcutActions.EDITOR_ZOOM_RESET.id()));
        }

        @Override
        public void addZoomChangedListener(Runnable listener) {
            canvasUI.getZoomChangedEventEmitter().subscribeLambda((emitter, event) -> listener.run());
        }
    }

    public JIPipeDesktopDockPanel getDockPanel() {
        return dockPanel;
    }

    /**
     * Renders the effective variants of a shortcut action for display, e.g.
     * "Ctrl+= or Ctrl+Num+". Unassigned or unknown ids render as null, so
     * the tooltip shows no shortcut.
     *
     * @param actionId the shortcut action id, may be null
     * @return the rendered variants or null
     */
    private String shortcutVariantsText(String actionId) {
        if (actionId == null) {
            return null;
        }
        JIPipeShortcutBinding binding = JIPipeShortcutRegistry.getInstance().bindingFor(actionId, JIPipeShortcutSettings.current());
        if (binding.variants().isEmpty()) {
            return null;
        }
        return JIPipeShortcutRegistry.formatVariants(binding.variants());
    }

    /**
     * Computes the id of the tool that a press of the given tool action's
     * effective chord must select (design Section 7: cycling on a repeated
     * press of a shared chord is kept).
     * <p>
     * A solo chord selects its own tool. A shared chord selects the tool
     * AFTER the last one the cycle fired for that chord (the entry of
     * {@code lastFiredToolIdByChord} keyed by the chord); a cold cycle (no
     * recorded fire, or the recorded id no longer in the group) starts from
     * the currently selected tool when that one is in the group, else from
     * the group's first tool, and advances one step. The result is the group
     * member at the target position, wrapping around. The {@code chordGroup}
     * is built by the caller as the tool action ids (see
     * {@link #TOOL_SHORTCUT_IDS}) whose effective variants equal the
     * pressed chord, in the deterministic order of
     * {@link JIPipeShortcutRegistry#all()} (category, then name).
     * <p>
     * Pure with respect to the cycle state: the state is recorded by
     * {@link #selectTool} (via {@link #recordToolChordCycle}) when the
     * selection this computation drove actually happens, so the next press
     * advances from the tool that was selected.
     * <p>
     * Package-private static so the computation is testable without
     * building an editor.
     *
     * @param actionId the tool action id of the pressed chord; must be a
     *                 member of {@code chordGroup}
     * @param chord the effective variants of the pressed chord (the
     *              cycle-state key; compare by content)
     * @param chordGroup the tool action ids sharing the pressed chord,
     *                   deterministic order; never empty (at least
     *                   {@code actionId} itself)
     * @param lastFiredToolIdByChord the recorded cycle state of the pressing
     *                               editor, may be empty
     * @param currentToolId the id of the currently selected tool, or
     *                      {@code null} when none is selected
     * @return the id of the tool to select for this press
     */
    static String computeToolCycleTarget(String actionId, List<List<KeyStroke>> chord,
                                         List<String> chordGroup,
                                         Map<List<List<KeyStroke>>, String> lastFiredToolIdByChord,
                                         String currentToolId) {
        Objects.requireNonNull(actionId, "actionId");
        Objects.requireNonNull(chord, "chord");
        Objects.requireNonNull(chordGroup, "chordGroup");
        Objects.requireNonNull(lastFiredToolIdByChord, "lastFiredToolIdByChord");
        if (chordGroup.size() == 1 || !chordGroup.contains(actionId)) {
            return actionId;
        }
        String lastFired = lastFiredToolIdByChord.get(chord);
        int base;
        if (lastFired != null) {
            base = chordGroup.indexOf(lastFired);
        } else if (currentToolId != null) {
            base = chordGroup.indexOf(currentToolId);
        } else {
            base = -1;
        }
        if (base == -1) {
            // Cold cycle whose start tool is not in the group (or no tool
            // selected): start from the group's first tool, then advance.
            base = 0;
        }
        int target = (base + 1) % chordGroup.size();
        return chordGroup.get(target);
    }

    /**
     * The tool action id of this editor's currently selected tool (per
     * {@link #TOOL_SHORTCUT_IDS}), or {@code null} when no tool is selected
     * or the selected tool carries no shortcut action.
     */
    private String currentToolActionId() {
        if (currentTool == null) {
            return null;
        }
        return TOOL_SHORTCUT_IDS.get(currentTool.getClass());
    }

    /**
     * The tool action ids that share the given effective chord: every id in
     * {@link #TOOL_SHORTCUT_IDS} whose effective variants (override-aware,
     * per {@link JIPipeShortcutRegistry#bindingFor}) are equal to it, in the
     * deterministic order of {@link JIPipeShortcutRegistry#all()} (category,
     * then name).
     * <p>
     * Tools that are not registered in this editor are still members of the
     * group: the dispatcher never proposes their candidate id in this scope
     * (their resolver answers null), so they are simply skipped in the
     * cycle, and the group shrinks automatically if the chord is re-bound to
     * another tool's chord.
     *
     * @param effective the effective variants of the pressed chord
     * @return the deterministic group
     */
    private List<String> toolChordGroup(List<List<KeyStroke>> effective) {
        JIPipeShortcutRegistry registry = JIPipeShortcutRegistry.getInstance();
        KeymapSettings keymap = JIPipeShortcutSettings.current();
        List<String> group = new ArrayList<>();
        for (JIPipeShortcutAction action : registry.all()) {
            if (TOOL_SHORTCUT_IDS.containsValue(action.id())
                    && effective.equals(registry.bindingFor(action.id(), keymap).variants())) {
                group.add(action.id());
            }
        }
        return group;
    }

    /**
     * The id of the tool that the press of the given tool action's chord
     * must select, per {@link #computeToolCycleTarget}, over this editor's
     * chord group and cycle state.
     *
     * @param actionId the tool action id of the pressed chord
     */
    private String resolveToolCycleTarget(String actionId) {
        JIPipeShortcutRegistry registry = JIPipeShortcutRegistry.getInstance();
        KeymapSettings keymap = JIPipeShortcutSettings.current();
        List<List<KeyStroke>> effective = registry.bindingFor(actionId, keymap).variants();
        return computeToolCycleTarget(actionId, effective, toolChordGroup(effective),
                lastFiredToolIdByChord, currentToolActionId());
    }

    /**
     * Records, for the given tool selection, the cycle state of the chord
     * that selects it (the action's effective variants form the chord key),
     * so the next press of that chord cycles from this tool.
     *
     * @param tool the tool that was selected
     */
    private void recordToolChordCycle(JIPipeDesktopGraphEditorTool tool) {
        String toolId = TOOL_SHORTCUT_IDS.get(tool.getClass());
        if (toolId == null) {
            return;
        }
        List<List<KeyStroke>> chordKey = JIPipeShortcutRegistry.getInstance()
                .bindingFor(toolId, JIPipeShortcutSettings.current()).variants();
        lastFiredToolIdByChord.put(chordKey, toolId);
    }

    public List<JIPipeDesktopGraphEditorTool> getTools() {
        return Collections.unmodifiableList(tools);
    }

    /**
     * @param toolClass the exact tool class
     * @return the tool instance of this editor that was registered for the
     * given class, or null when the class is not registered or the tool
     * does not support this editor
     */
    public <T extends JIPipeDesktopGraphEditorTool> T getTool(Class<T> toolClass) {
        return toolClass.cast(toolMap.get(toolClass));
    }

    public JIPipeDesktopGraphEditorTool getDefaultTool() {
        return tools.stream().filter(tool -> tool instanceof DefaultGraphEditorTool).findFirst().orElse(null);
    }

    public void selectDefaultTool() {
        selectTool(getDefaultTool());
    }

    public void selectTool(JIPipeDesktopGraphEditorTool tool) {
        if (tool == null) {
            tool = getDefaultTool();
        }
        if (tool instanceof JIPipeDesktopToggleableGraphEditorTool toggleableTool) {

            if (tool == currentTool) {
                JToggleButton toggleButton = toolToggles.get(currentTool);
                toggleButton.setSelected(true);
                return;
            }
            if (currentTool != null) {
                // Deselect current tool
                JToggleButton toggleButton = toolToggles.get(currentTool);
                toggleButton.setSelected(false);
                currentTool.deactivate();
                currentTool = null;
                canvasUI.getToolManager().setToDefaultTool();
            }

            JToggleButton toggleButton = toolToggles.get(toggleableTool);
            toggleButton.setSelected(true);
            currentTool = toggleableTool;

            canvasUI.getToolManager().setCurrentTool(currentTool);
            // Steer the shared-chord cycle state so the next press of a
            // chord that also selects this tool cycles from here (design
            // Section 7). Covers every selection path: toolbar buttons,
            // the shortcut resolver, and selectToolByClass.
            recordToolChordCycle(tool);
            tool.activate();
            getDesktopWorkbench().sendStatusBarText("Activated tool '" + tool.getName() + "'");
        } else {
            tool.activate();
            getDesktopWorkbench().sendStatusBarText("Activated tool '" + tool.getName() + "'");
        }
        canvasUI.repaintLowLag();
        rebuildContextPanel();
    }

    public void rebuildContextPanel() {
        contextPanel.rebuild();
    }

    public JIPipeDesktopToggleableGraphEditorTool getCurrentTool() {
        return currentTool;
    }

    public JIPipeDesktopGraphCanvasSelectionManager getSelectionManager() {
        return canvasUI.getSelectionManager();
    }

    public void createScreenshotClipboard() {
        BufferedImage screenshot = canvasUI.createScreenshotPNG();
        CopyImageToClipboard copyImageToClipboard = new CopyImageToClipboard();
        copyImageToClipboard.copyImage(screenshot);
        getDesktopWorkbench().sendStatusBarText("Copied screenshot to clipboard");
    }

    private void redo() {
        if (getHistoryJournal() == null) {
            return;
        }
        // The cross-context warning gate: a redo whose entry belongs to several editing
        // contexts is confirmed before it is dispatched (Cancel aborts)
        if (!JIPipeDesktopCrossContextUndoDialog.confirmUndoRedo(this, getHistoryJournal(), getEditingContext(), false)) {
            return;
        }
        int scrollX = scrollPane.getHorizontalScrollBar().getValue();
        int scrollY = scrollPane.getVerticalScrollBar().getValue();
        if (getHistoryJournal().redo(getEditingContext())) {
            getDesktopWorkbench().sendStatusBarText("Redo successful");
        } else {
            String refusalReason = getHistoryJournal().getRefusalReason();
            if (refusalReason != null) {
                getDesktopWorkbench().sendStatusBarText("Redo refused: " + refusalReason);
            } else {
                getDesktopWorkbench().sendStatusBarText("Redo unsuccessful");
            }
        }
        SwingUtilities.invokeLater(() -> {
            scrollPane.getHorizontalScrollBar().setValue(scrollX);
            scrollPane.getVerticalScrollBar().setValue(scrollY);
        });
    }

    private void undo() {
        if (getHistoryJournal() == null) {
            return;
        }
        // The cross-context warning gate: an undo whose entry belongs to several editing
        // contexts is confirmed before it is dispatched (Cancel aborts)
        if (!JIPipeDesktopCrossContextUndoDialog.confirmUndoRedo(this, getHistoryJournal(), getEditingContext(), true)) {
            return;
        }
        int scrollX = scrollPane.getHorizontalScrollBar().getValue();
        int scrollY = scrollPane.getVerticalScrollBar().getValue();
        if (getHistoryJournal().undo(getEditingContext())) {
            getDesktopWorkbench().sendStatusBarText("Undo successful");
        } else {
            String refusalReason = getHistoryJournal().getRefusalReason();
            if (refusalReason != null) {
                getDesktopWorkbench().sendStatusBarText("Undo refused: " + refusalReason);
            } else {
                getDesktopWorkbench().sendStatusBarText("Undo unsuccessful");
            }
        }
        SwingUtilities.invokeLater(() -> {
            scrollPane.getHorizontalScrollBar().setValue(scrollX);
            scrollPane.getVerticalScrollBar().setValue(scrollY);
        });
    }

    /**
     * @return The edited graph
     */
    public JIPipeGraph getGraph() {
        return graph;
    }

    private void createScreenshotSVG() {
        SVGGraphics2D screenshot = canvasUI.createScreenshotSVG();
        Path selectedPath = JIPipeDesktop.saveFile(this, getDesktopWorkbench(), JIPipeFileChooserApplicationSettings.LastDirectoryKey.Projects, "Export graph as SVG (*.svg)", HTMLText.EMPTY, PathUtils.EXTENSION_FILTER_SVG);
        if (selectedPath != null) {
            try {
                SVGUtils.writeToSVG(selectedPath.toFile(), screenshot.getSVGElement());
                getDesktopWorkbench().sendStatusBarText("Exported graph as " + selectedPath);
            } catch (IOException e) {
                throw new RuntimeException(e);
            }
        }
    }

    private void createScreenshotPNG() {
        BufferedImage screenshot = canvasUI.createScreenshotPNG();
        Path selectedPath = JIPipeDesktop.saveFile(this, getDesktopWorkbench(), JIPipeFileChooserApplicationSettings.LastDirectoryKey.Projects, "Export graph as PNG (*.png)", HTMLText.EMPTY, PathUtils.EXTENSION_FILTER_PNG);
        if (selectedPath != null) {
            try {
                ImageIO.write(screenshot, "PNG", selectedPath.toFile());
                getDesktopWorkbench().sendStatusBarText("Exported graph as " + selectedPath);
            } catch (IOException e) {
                throw new RuntimeException(e);
            }
        }
    }

    protected void updateSelection() {
        updateContextToolbar();
    }

    public void updateContextToolbar() {
        JIPipeDesktopToolBar.Group contextGroup = toolBar.getGroup("context");
        if (contextGroup == null) {
            return; // initializeToolBar() has not run yet
        }
        contextGroup.clear();

        Set<JIPipeDesktopGraphInteractiveObjectUI> selection = getSelectionManager().getSelection();
        boolean any = false;
        for (GraphInteractiveObjectUIContextAction contextAction : canvasUI.getContextActions()) {
            if (contextAction != null && contextAction.isDisplayedInToolbar() && contextAction.matches(selection)) {
                contextGroup.addAction(JIPipeDesktopToolBarAction.button(contextAction.getName(),
                        TooltipUtils.createTooltipWithShortcutText(contextAction.getName(), contextAction.getDescription(),
                                shortcutVariantsText(contextAction.getShortcutActionId())),
                        contextAction.getIcon(), () -> {
                            contextAction.run(canvasUI, selection);
                            if (contextAction.isDisplayedInToolbar()) {
                                updateContextToolbar();
                            }
                        }));
                any = true;
            }
        }
        contextGroup.setVisible(any);
        toolBar.rebuild();
    }


    /**
     * Scrolls to the specified algorithm UI
     *
     * @param ui the algorithm
     */
    public void scrollToAlgorithm(JIPipeDesktopGraphNodeUI ui) {
        if (scrollPane == null) {
            return;
        }
        if (ui == null) {
            return;
        }
        int minViewX = scrollPane.getHorizontalScrollBar().getValue();
        int maxViewX = minViewX + scrollPane.getHorizontalScrollBar().getVisibleAmount();
        int minViewY = scrollPane.getVerticalScrollBar().getValue();
        int maxViewY = minViewY + scrollPane.getVerticalScrollBar().getVisibleAmount();
        if (ui.getX() < minViewX || ui.getX() > maxViewX) {
            scrollPane.getHorizontalScrollBar().setValue(ui.getX());
        }
        if (ui.getY() < minViewY || ui.getY() > maxViewY) {
            scrollPane.getVerticalScrollBar().setValue(ui.getY());
        }
    }

    @Override
    public void mouseClicked(MouseEvent e) {
    }

    @Override
    public void mousePressed(MouseEvent e) {
        if (SwingUtilities.isMiddleMouseButton(e)) {
            isPanning = true;
            int x = e.getX() - scrollPane.getHorizontalScrollBar().getValue();
            int y = e.getY() - scrollPane.getVerticalScrollBar().getValue();
            panningOffset = new Point(x, y);
            panningScrollbarOffset = new Point(scrollPane.getHorizontalScrollBar().getValue(),
                    scrollPane.getVerticalScrollBar().getValue());
            canvasUI.setCursor(Cursor.getPredefinedCursor(Cursor.MOVE_CURSOR));
        }
    }

    @Override
    public void mouseReleased(MouseEvent e) {
        if (isPanning) {
            canvasUI.setCursor(Cursor.getPredefinedCursor(Cursor.DEFAULT_CURSOR));
        }
        isPanning = false;
    }

    @Override
    public void mouseEntered(MouseEvent e) {

    }

    @Override
    public void mouseExited(MouseEvent e) {

    }

    @Override
    public void mouseDragged(MouseEvent e) {
        if (isPanning && panningOffset != null && panningScrollbarOffset != null) {
            int x = e.getX() - scrollPane.getHorizontalScrollBar().getValue();
            int y = e.getY() - scrollPane.getVerticalScrollBar().getValue();
            int dx = x - panningOffset.x;
            int dy = y - panningOffset.y;
            if (!graphUISettings.isSwitchPanningDirection()) {
                dx = -dx;
                dy = -dy;
            }
            int nx = panningScrollbarOffset.x + dx;
            int ny = panningScrollbarOffset.y + dy;

            // Infinite scroll (left, top)
            {
                int ex = 0;
                int ey = 0;
                if (nx < 0) {
                    ex = (int) Math.ceil(1.0 * -nx / (JIPipeDesktopGraphCanvasGrid.GRID_WIDTH * canvasUI.getZoom()));
                }
                if (ny < 0) {
                    ey = (int) Math.ceil(1.0 * -ny / (JIPipeDesktopGraphCanvasGrid.GRID_HEIGHT * canvasUI.getZoom()));
                }
                if (ex > 0 || ey > 0) {
                    canvasUI.expandLeftTop(ex, ey);
                    if (ex > 0) {
                        nx = JIPipeDesktopGraphCanvasGrid.GRID_WIDTH;
                        panningOffset.x += JIPipeDesktopGraphCanvasGrid.GRID_WIDTH;
                    }
                    if (ey > 0) {
                        ny = JIPipeDesktopGraphCanvasGrid.GRID_HEIGHT;
                        panningOffset.y += JIPipeDesktopGraphCanvasGrid.GRID_HEIGHT;
                    }
                }
            }
            // Infinite scroll (right, bottom)
            {
                int mnx = nx + scrollPane.getHorizontalScrollBar().getVisibleAmount();
                int mny = ny + scrollPane.getVerticalScrollBar().getVisibleAmount();
                boolean ex = mnx > scrollPane.getHorizontalScrollBar().getMaximum();
                boolean ey = mny > scrollPane.getVerticalScrollBar().getMaximum();
                if (ex || ey) {
                    int exv = Math.max(0, mnx - scrollPane.getHorizontalScrollBar().getMaximum());
                    int eyv = Math.max(0, mny - scrollPane.getVerticalScrollBar().getMaximum());
                    canvasUI.expandRightBottom(exv, eyv);
                }
            }

            scrollPane.getHorizontalScrollBar().setValue(nx);
            scrollPane.getVerticalScrollBar().setValue(ny);
        }
    }

    @Override
    public void mouseMoved(MouseEvent e) {

    }

    /**
     * @return The displayed graph compartment
     */
    public UUID getCompartment() {
        return canvasUI.getCompartmentUUID();
    }

    /**
     * @return The editing context that this editor's journal actions (undo, redo, auto-layout,
     * and the entries it writes) act on. Defaults to the displayed compartment. The compartments
     * editor overrides this with the session-scope compartments sentinel: it displays no
     * compartment, and a null context would refuse every undo and leave every written entry
     * unattributed. This is deliberately a separate accessor and not an override of
     * {@link #getCompartment()}: the displayed compartment is also used as a graph membership
     * argument (for example when the node browser or a canvas note tool inserts a node) and as a
     * per-compartment UI key, and writing the session-scope sentinel there would leak it into
     * the project.
     */
    public UUID getEditingContext() {
        return getCompartment();
    }

    public Set<JIPipeNodeInfo> getAddableAlgorithms() {
        return addableAlgorithms;
    }

    public void setAddableAlgorithms(Set<JIPipeNodeInfo> addableAlgorithms) {
        this.addableAlgorithms = addableAlgorithms;
//        updateNavigation();
    }

    public JIPipeHistoryJournal getHistoryJournal() {
        return historyJournal;
    }

    @Override
    public void onGraphChanged(JIPipeGraph.GraphChangedEvent event) {
//        updateNavigation();
    }

    @Override
    public void onGraphCanvasNodeSelectionChanged(JIPipeDesktopGraphCanvasUINodeSelectionChangedEvent event) {
        updateSelection();
        rebuildContextPanel();
    }

    @Override
    public void onNodeUISelected(JIPipeDesktopGraphCanvasUINodeSelectedEvent event) {
//        if (event.getNodeUI() != null) {
//            if (event.isAddToSelection()) {
//                if (getSelectionManager().getSelection().contains(event.getNodeUI())) {
//                    getSelectionManager().removeFromSelection(event.getNodeUI());
//                } else {
//                    getSelectionManager().addToSelection(event.getNodeUI());
//                }
//            } else {
//                getSelectionManager().selectOnly(event.getNodeUI());
//            }
//        } else {
//            getSelectionManager().clearSelection();
//        }
    }

    @Override
    public void onDefaultNodeUIActionRequested(DefaultNodeUIActionRequestedEvent event) {
        if (event.getUi() != null && event.getUi().getNode() instanceof JIPipeDesktopInteractiveDefaultActionGraphNode node) {
            node.onDefaultNodeUIActionRequested(this, event);
        }
    }

    @Override
    public void onNodeUIActionRequested(NodeUIActionRequestedEvent event) {

    }

    @Override
    public void onPanelSideVisibilityChanged(JIPipeDesktopDockPanel.PanelSideVisibilityChangedEvent event) {
        if (event.getPanelSide() == JIPipeDesktopDockPanel.PanelSide.Right && !event.isVisible()) {
            JScrollBar horizontalScrollBar = scrollPane.getHorizontalScrollBar();
            int oldVisibleAmount = horizontalScrollBar.getVisibleAmount();
            int oldValue = horizontalScrollBar.getValue();
//            System.out.println("old_value: " + horizontalScrollBar.getValue() + "/" + horizontalScrollBar.getMaximum() + " [" + horizontalScrollBar.getVisibleAmount() + "]");
            SwingUtilities.invokeLater(() -> {
//                System.out.println("new_value: " + horizontalScrollBar.getValue() + "/" + horizontalScrollBar.getMaximum() + " [" + horizontalScrollBar.getVisibleAmount() + "]");

                if (horizontalScrollBar.getValue() != oldValue) {
                    int newVisibleAmount = horizontalScrollBar.getVisibleAmount();
                    int shift = Math.max(0, newVisibleAmount - oldVisibleAmount);

                    if (shift > 0) {
                        canvasUI.expandRightBottom(shift, 0);
                        SwingUtilities.invokeLater(() -> {
                            horizontalScrollBar.setValue(horizontalScrollBar.getValue() + shift);
                        });
                    }
                }

            });
        }
    }

    /**
     * Executed before opening the context menu
     * Right before adding the partition entries and after all auto-generated items
     *
     * @param menu the menu
     */
    public abstract void beforeOpenContextMenu(JPopupMenu menu);

    /**
     * Triggered by the canvas if an empty region is double-clicked
     *
     * @param mouseEvent the mouse event
     */
    public abstract void onCanvasEmptyDoubleClick(MouseEvent mouseEvent);

    public JIPipeDesktopGraphEditorContextPanel getContextPanel() {
        return contextPanel;
    }

    public void selectToolByClass(Class<? extends JIPipeDesktopToggleableGraphEditorTool> toolClass) {
        for (JIPipeDesktopGraphEditorTool tool : tools) {
            if (toolClass.isInstance(tool)) {
                selectTool(tool);
                return;
            }
        }
    }


//    @Override
//    public void onSearchBoxSelectedEvent(JIPipeDesktopNodeDatabaseSearchBox.SelectedEvent event) {
//        JIPipeNodeDatabaseEntry entry = event.getValue();
//
//        if (entry instanceof CreateNewNodeByInfoDatabaseEntry) {
//
//            if (!JIPipeDesktopProjectWorkbench.canAddOrDeleteNodes(getDesktopWorkbench()))
//                return;
//            JIPipeNodeInfo info = ((CreateNewNodeByInfoDatabaseEntry) entry).getNodeInfo();
//            JIPipeGraphNode node = info.newInstance();
//            if (getHistoryJournal() != null) {
//                getHistoryJournal().snapshotBeforeAddNode(node, getCompartment());
//            }
//            canvasUI.getScheduledSelection().clear();
//            canvasUI.getScheduledSelection().add(node);
//            graph.insertNode(node, getCompartment());
//            nodeDatabaseSearchBox.setSelectedItem(null);
//        } else if (entry instanceof CreateNewNodeByExampleDatabaseEntry) {
//            if (!JIPipeDesktopProjectWorkbench.canAddOrDeleteNodes(getDesktopWorkbench()))
//                return;
//            JIPipeNodeExample example = ((CreateNewNodeByExampleDatabaseEntry) entry).getExample();
//            JIPipeNodeInfo info = example.getNodeInfo();
//            JIPipeGraphNode node = info.newInstance();
//            if (node instanceof JIPipeAlgorithm) {
//                ((JIPipeAlgorithm) node).loadExample(example);
//            }
//            if (getHistoryJournal() != null) {
//                getHistoryJournal().snapshotBeforeAddNode(node, getCompartment());
//            }
//            canvasUI.getScheduledSelection().clear();
//            canvasUI.getScheduledSelection().add(node);
//            graph.insertNode(node, getCompartment());
//            nodeDatabaseSearchBox.setSelectedItem(null);
//        } else if (entry instanceof ExistingPipelineNodeDatabaseEntry) {
//            JIPipeGraphNode graphNode = ((ExistingPipelineNodeDatabaseEntry) entry).getGraphNode();
//            selectOnly(canvasUI.getNodeUIs().get(graphNode));
//            nodeDatabaseSearchBox.setSelectedItem(null);
//        } else if (entry instanceof ExistingCompartmentDatabaseEntry) {
//            JIPipeGraphNode graphNode = ((ExistingCompartmentDatabaseEntry) entry).getCompartment();
//            selectOnly(canvasUI.getNodeUIs().get(graphNode));
//            nodeDatabaseSearchBox.setSelectedItem(null);
//        }
//    }

    /**
     * Renders items in the navigator
     */
    public static class NavigationRenderer extends JPanel implements ListCellRenderer<Object> {

        private final SolidColorIcon icon;
        private final JLabel actionLabel;

        private final JLabel alternativeLabel;
        private final JLabel algorithmLabel;
        private final JLabel menuLabel;

        /**
         * Creates a new instance
         */
        public NavigationRenderer() {
            setLayout(new GridBagLayout());
            setOpaque(true);
            setFont(new Font(Font.DIALOG, Font.PLAIN, ThemeUtils.getCurrentStyle().getFontSizeNormal()));
            setBorder(BorderFactory.createEmptyBorder(4, 4, 4, 4));


            icon = new SolidColorIcon(16, 50);
            JLabel iconLabel = new JLabel(icon);
            Insets border = new Insets(2, 4, 2, 2);
            add(iconLabel, new GridBagConstraints() {
                {
                    gridx = 0;
                    gridy = 0;
                    gridheight = 3;
                    anchor = WEST;
                    insets = border;
                }
            });

            actionLabel = new JLabel();
            add(actionLabel, new GridBagConstraints() {
                {
                    gridx = 1;
                    gridy = 0;
                    anchor = WEST;
                    insets = border;
                }
            });
            algorithmLabel = new JLabel();
            add(algorithmLabel, new GridBagConstraints() {
                {
                    gridx = 2;
                    gridy = 0;
                    anchor = WEST;
                    insets = border;
                }
            });
            menuLabel = new JLabel();
            menuLabel.setForeground(Color.GRAY);
            menuLabel.setFont(new Font(Font.DIALOG, Font.ITALIC, ThemeUtils.getCurrentStyle().getFontSizeNormal()));
            add(menuLabel, new GridBagConstraints() {
                {
                    gridx = 2;
                    gridy = 1;
                    anchor = WEST;
                    insets = border;
                }
            });

            alternativeLabel = new JLabel();
            alternativeLabel.setForeground(ThemeUtils.getCurrentStyle().getSecondaryColor());
            alternativeLabel.setFont(new Font(Font.DIALOG, Font.ITALIC, ThemeUtils.getCurrentStyle().getFontSizeNormal()));
            add(alternativeLabel, new GridBagConstraints() {
                {
                    gridx = 2;
                    gridy = 2;
                    anchor = WEST;
                    insets = border;
                }
            });

            JPanel glue = new JPanel();
            glue.setOpaque(false);
            add(glue, new GridBagConstraints() {
                {
                    gridx = 3;
                    weightx = 1;
                }
            });
        }

        @Override
        public Component getListCellRendererComponent(JList<?> list, Object value, int index, boolean isSelected, boolean cellHasFocus) {

            if (value instanceof JIPipeNodeInfo) {
                JIPipeNodeInfo info = (JIPipeNodeInfo) value;
                // Location (Task 21b): converted ⇒ "function chain > node",
                // unconverted ⇒ legacy "category [> menuPath] > node".
                String menuPath = TaxonomyView.locationPath(info);

                icon.setFillColor(Color.WHITE);
                icon.setBorderColor(ThemeUtils.getNodeFillColor(info));
                actionLabel.setText("Create");
                actionLabel.setForeground(new Color(0, 128, 0));
                algorithmLabel.setText(info.getName());
                algorithmLabel.setIcon(JIPipe.getNodes().getIconFor(info));
                menuLabel.setText(menuPath);

                alternativeLabel.setForeground(ThemeUtils.getCurrentStyle().getSecondaryColor());
                // Task 26a: alias rows removed (converted nodes have no aliases).
                alternativeLabel.setText("");

            } else if (value instanceof JIPipeDesktopGraphNodeUI) {
                JIPipeGraphNode node = ((JIPipeDesktopGraphNodeUI) value).getNode();
                JIPipeNodeInfo info = node.getInfo();
                // Location (Task 21b): converted ⇒ "function chain > node",
                // unconverted ⇒ legacy "category [> menuPath] > node".
                String menuPath = TaxonomyView.locationPath(info);

                icon.setFillColor(ThemeUtils.getNodeFillColor(info));
                icon.setBorderColor(ThemeUtils.getNodeBorderColor(info));
                actionLabel.setText("Navigate");
                actionLabel.setForeground(Color.BLUE);
                algorithmLabel.setText(node.getName());
                algorithmLabel.setIcon(JIPipe.getNodes().getIconFor(info));
                menuLabel.setText(menuPath);
                alternativeLabel.setText("");
            } else if (value instanceof JIPipeNodeExample) {
                JIPipeNodeExample example = (JIPipeNodeExample) value;
                JIPipeNodeInfo info = example.getNodeInfo();
                // Location (Task 21b): converted ⇒ "function chain > node",
                // unconverted ⇒ legacy "category [> menuPath] > node".
                String menuPath = TaxonomyView.locationPath(info);

                icon.setFillColor(Color.WHITE);
                icon.setBorderColor(ThemeUtils.getNodeFillColor(info));
                actionLabel.setText("Create");
                actionLabel.setForeground(new Color(0, 128, 0));
                algorithmLabel.setText(info.getName() + ": " + example.getNodeTemplate().getName());
                algorithmLabel.setIcon(JIPipe.getNodes().getIconFor(info));
                menuLabel.setText(menuPath);

                alternativeLabel.setForeground(ThemeUtils.getCurrentStyle().getPrimaryColor());
                alternativeLabel.setText("Example");

            }

            if (isSelected) {
                setBackground(UIManager.getColor("List.selectionBackground"));
            } else {
                setBackground(UIManager.getColor("List.background"));
            }
            return this;
        }
    }
}
