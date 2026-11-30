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

package org.hkijena.jipipe.desktop.app.ai.assistant;

import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.api.JIPipeProgressInfo;
import org.hkijena.jipipe.api.acp.AcpAgentConventions;
import org.hkijena.jipipe.api.acp.AcpAgentContextDirectories;
import org.hkijena.jipipe.api.acp.AcpAgentContextProvisioner;
import org.hkijena.jipipe.api.acp.AcpAgentRuntime;
import org.hkijena.jipipe.api.acp.AcpAuthenticationRequiredException;
import org.hkijena.jipipe.api.acp.AcpConnection;
import org.hkijena.jipipe.api.acp.AcpDebugAgent;
import org.hkijena.jipipe.api.acp.AcpLaunchConfig;
import org.hkijena.jipipe.api.acp.AcpRestoreResult;
import org.hkijena.jipipe.api.acp.AcpSessionManager;
import org.hkijena.jipipe.api.acp.AcpSessionRecord;
import org.hkijena.jipipe.api.acp.AcpTranscriptEntry;
import org.hkijena.jipipe.api.acp.AcpTranscriptEntryType;
import org.hkijena.jipipe.api.acp.AcpTranscriptExport;
import org.hkijena.jipipe.api.capabilities.JIPipeCapability;
import org.hkijena.jipipe.api.capabilities.JIPipeCapabilityQuery;
import org.hkijena.jipipe.api.capabilities.JIPipeCapabilityStatus;
import org.hkijena.jipipe.api.run.JIPipeRunnable;
import org.hkijena.jipipe.api.run.JIPipeRunnableExecutor;
import org.hkijena.jipipe.api.settings.SettingsScope;
import org.hkijena.jipipe.desktop.JIPipeDesktop;
import org.hkijena.jipipe.desktop.app.JIPipeDesktopProjectWorkbench;
import org.hkijena.jipipe.desktop.app.JIPipeDesktopProjectWorkbenchPanel;
import org.hkijena.jipipe.desktop.app.chat.api.JIPipeDesktopAcpChatLogEntry;
import org.hkijena.jipipe.desktop.app.chat.api.JIPipeDesktopAcpEntryType;
import org.hkijena.jipipe.api.acp.AcpAttachment;
import org.hkijena.jipipe.api.acp.AcpPromptComposer;
import org.hkijena.jipipe.api.acp.AcpPromptSubmission;
import org.hkijena.jipipe.desktop.app.chat.api.AcpChatContext;
import org.hkijena.jipipe.desktop.app.chat.ui.JIPipeDesktopAcpChatUI;
import org.hkijena.jipipe.desktop.app.chat.ui.JIPipeDesktopChatUsage;
import org.hkijena.jipipe.desktop.commons.components.ai.JIPipeDesktopAgentTermsDialog;
import org.hkijena.jipipe.desktop.commons.dialogs.Button;
import org.hkijena.jipipe.desktop.commons.dialogs.JIPipeDesktopDialogs;
import org.hkijena.jipipe.plugins.ai.AIApplicationSettings;
import org.hkijena.jipipe.plugins.parameters.library.markup.HTMLText;
import org.hkijena.jipipe.plugins.settings.application.JIPipeFileChooserApplicationSettings;
import org.hkijena.jipipe.utils.PathUtils;
import org.hkijena.jipipe.utils.ThemeUtils;
import org.hkijena.jipipe.utils.UIUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.swing.*;
import java.awt.*;
import java.awt.event.ComponentAdapter;
import java.awt.event.ComponentEvent;
import java.awt.event.WindowEvent;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import com.agentclientprotocol.sdk.spec.AcpSchema.CreateElicitationRequest;
import com.agentclientprotocol.sdk.spec.AcpSchema.PermissionOption;
import com.agentclientprotocol.sdk.spec.AcpSchema.ToolCallUpdate;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * The AI assistant dock panel: a card layout with the session list card (the
 * starting view, including the agent picker for a new session) and the chat
 * card (the active conversation, backed by the
 * {@link JIPipeDesktopAcpChatUI}). The header carries the settings gear and
 * "New" button on the session list card and a single "More actions" menu on
 * the chat card.
 * <p>
 * <b>Session lifecycle.</b> Starting a session creates an
 * {@link AcpSessionRecord} (cwd = the project folder, the user-visible work
 * directory holding the project file and the user's data - see
 * {@link AcpAgentContextDirectories}; its additional directories carry the
 * project's user paths), adds it
 * to {@code project.getAiSessions()} (persisted as the JIPX {@code ai-sessions}
 * part on save), and opens it on the workbench's {@link AcpAgentRuntime}
 * (blocking, on a background job). Sending a prompt runs the handle's
 * blocking {@code sendPrompt} on a background job with the chat input
 * disabled while the turn is in flight (the busy supplier); the session
 * manager's {@code onUpdate} sink appends every transcript entry to the chat
 * UI (the chat UI hops to the EDT for rendering itself). Switching sessions
 * loads the record's transcript into the chat log (on the EDT) and re-opens
 * the record (which runs the restore ladder).
 * <p>
 * <b>Threading.</b> Every public entry point of this panel must be called on
 * the EDT except {@link #update(AcpTranscriptEntry)} (the session manager's
 * update sink, which runs on the SDK update-delivery thread and only touches
 * the chat UI's off-EDT-safe {@code append} API and the chat log model).
 * {@code setChatLog} / {@code reloadChatLog} of the chat log UI mutate Swing
 * synchronously, so they are only called on the EDT (here).
 */
public class JIPipeDesktopAIAssistantPanel extends JIPipeDesktopProjectWorkbenchPanel
        implements JIPipeDesktopAcpPermissionPresenter.AskSink,
        JIPipeDesktopAcpElicitationPresenter.ElicitationSink {

    private static final Logger log = LoggerFactory.getLogger(JIPipeDesktopAIAssistantPanel.class);

    private static final String CARD_LIST = "list";
    private static final String CARD_CHAT = "chat";
    private static final DateTimeFormatter TIME_FORMAT =
            DateTimeFormatter.ofPattern("HH:mm:ss").withZone(ZoneId.systemDefault());

    private final JIPipeDesktopAcpSessionListPanel sessionListPanel;
    private final JIPipeDesktopAcpChatUI chatUI;
    private final JPanel cardPanel = new JPanel(new CardLayout());

    /**
     * Shows one of the card panel's cards. The layout is read from the
     * panel: adding the cards and showing them must use the same
     * CardLayout instance, or Swing answers with "wrong parent for
     * CardLayout".
     */
    private void showCard(String name) {
        // The header's action buttons are card-specific: the session list
        // keeps the former settings gear and "New" button, the chat card uses
        // the single "More actions" menu. Toggle before the card shows so the
        // correct set is visible the moment the card appears.
        boolean chat = CARD_CHAT.equals(name);
        headerSettingsButton.setVisible(!chat);
        headerNewButton.setVisible(!chat);
        headerMenuButton.setVisible(chat);
        ((CardLayout) cardPanel.getLayout()).show(cardPanel, name);
    }

    /** The chat card's title line (the session title, bold). */
    private final JLabel activeSessionTitle = new JLabel("", SwingConstants.LEFT);
    /** The chat card's meta line (agent display name + restore badge, gray). */
    private final JLabel activeSessionMeta = new JLabel("", SwingConstants.LEFT);
    /** The header's title line ("AI sessions" on the list card, the title in chat). */
    private final JLabel headerTitle = new JLabel("", SwingConstants.LEFT);
    /** The header's meta line (the session count on the list card, agent + badge in chat). */
    private final JLabel headerMeta = new JLabel("", SwingConstants.LEFT);
    /** The header's "More actions" menu (chat card only). */
    private JButton headerMenuButton;
    /** The header's settings gear (session list card only). */
    private JButton headerSettingsButton;
    /** The header's "New" button (session list card only). */
    private JButton headerNewButton;
    private final JButton backToSessionListButton;

    /**
     * The hosting workbench, held so the panel can reach the workbench's
     * SHARED ACP runtime (every AI panel of a workbench opens sessions on the
     * same agent connections; see
     * {@link JIPipeDesktopProjectWorkbench#getAcpAgentRuntime()}).
     */
    private final JIPipeDesktopProjectWorkbench workbench;
    /**
     * The record currently shown in the chat card, or null on the list card.
     * Volatile: written on the EDT (openSession / showSessionList) and read on
     * the SDK update-delivery thread (the {@link #update} sink).
     */
    private volatile AcpSessionRecord activeRecord;
    /**
     * Bumped on every new/switched session: an open job that finishes after
     * the switch compares its captured generation with the current one and
     * drops its UI effects (a restore for the OLD session must not badge the
     * NEW session's title).
     */
    private final AtomicInteger openGeneration = new AtomicInteger();
    /** True while a prompt turn is in flight (drives the chat busy state). */
    private final AtomicBoolean promptInFlight = new AtomicBoolean(false);

    /**
     * Messages that arrived while a turn was in flight: the permission
     * card's free-text answers (the ask's answer cannot carry text, so the
     * ask ends cancelled and the text follows as the user's next prompt)
     * and composer submissions sent mid-turn. Delivered one per ended turn
     * from the turn's EDT completion callback; cleared when the user
     * cancels the running turn (a queued message belongs to the turn the
     * user just stopped).
     */
    private final ArrayDeque<AcpPromptSubmission> pendingAfterTurn = new ArrayDeque<>();
    /**
     * The number of opens currently in flight (the blocking restore ladder,
     * on the background job). Non-zero means the chat input stays disabled
     * until a handle exists, so a prompt cannot race the open. A counter
     * (not a boolean) so overlapping opens (switching to session B while A's
     * open is still running) each increment/decrement independently.
     */
    private final AtomicInteger openCount = new AtomicInteger(0);
    /** The active handle's session id, for the busy supplier and the title. */
    private final AtomicReference<AcpSessionManager.AcpSession> activeHandle = new AtomicReference<>();
    /**
     * The session title the chat header currently shows (feature #1416). EDT
     * only: written by {@link #updateActiveTitle}, compared by
     * {@link #onAcpMetadataChange} so a title that changed without an open or
     * restore re-renders the header.
     */
    private String lastShownTitle;

    /**
     * Whether the one automatic retry after a login was already spent for the
     * open sequence currently running. EDT only: a first
     * {@code AcpAuthenticationRequiredException} shows the login dialog and
     * enqueues one fresh open job; a SECOND one (the login did not fix the
     * agent's demand) appends the error notice instead of looping the dialog.
     * Reset when the user starts or switches a session, and when an open
     * succeeds.
     */
    private boolean authRetryUsed;
    /**
     * This panel's transcript sink, registered on the workbench's shared
     * session manager. Held as a stable object so the add (constructor) and
     * remove ({@link #dispose()}) use the SAME reference - a fresh
     * {@code this::update} method reference each call would not match the
     * registered one (lambda identity) and the listener would leak.
     */
    private final Consumer<AcpTranscriptEntry> transcriptSink = this::update;

    /**
     * This panel's metadata sink on the shared session manager, held as a
     * stable object so the add (constructor) and the remove ({@link #dispose()})
     * use the SAME reference (the same stable-reference rule as
     * {@link #transcriptSink}: a fresh method reference each call would not
     * match and the listener would leak). It re-evaluates the chat's busy
     * state when the active record's turn ends; see
     * {@link #onAcpMetadataChange}.
     */
    private final Consumer<String> metadataSink = this::onAcpMetadataChange;

    /**
     * The ACP session id of the ask currently rendered as the inline
     * permission card, or null. The card belongs to one session: it is
     * cleared on an answer, on a revoke (cancel/death), and on a session
     * switch. Written and read on the EDT only.
     */
    private String shownAskSessionId;

    /**
     * The ACP session id of the currently shown inline elicitation card, or
     * null. Same lifecycle as {@link #shownAskSessionId}: set on adopt,
     * cleared on an answer, on a revoke (cancel/death), and on a session
     * switch. Written and read on the EDT only.
     */
    private String shownElicitationSessionId;

    /**
     * The pending elicitation the shown card belongs to, or null: the panel
     * cancels it when it supersedes the card (a session switch, or a second
     * question arriving) so no request is left invisible and unanswerable.
     * Written and read on the EDT only.
     */
    private JIPipeDesktopAcpElicitationPresenter.PendingElicitationView shownElicitationAsk;

    /**
     * @param workbench the hosting workbench
     */
    public JIPipeDesktopAIAssistantPanel(JIPipeDesktopProjectWorkbench workbench) {
        super(workbench);
        this.workbench = workbench;
        this.sessionListPanel = new JIPipeDesktopAcpSessionListPanel(workbench);
        this.chatUI = new JIPipeDesktopAcpChatUI(workbench);
        this.chatUI.setOffEDTRunner(this::runOffEDT);
        this.chatUI.setContextProvider(this::buildChatContext);
        this.backToSessionListButton = UIUtils.createIconOnlyButton("Back to session list",
                JIPipe.RESOURCES.getIcon16("actions/arrow-left.png"), this::showSessionList);
        this.backToSessionListButton.setVisible(false);
        initialize();
        // This panel's transcript sink: the workbench's shared session manager
        // fans every entry out to the registered panel sinks; this panel
        // filters by its own active record (see update). The same reference is
        // removed in dispose().
        workbench.addAcpSessionListener(transcriptSink);
        // This panel's metadata sink: the shared session manager fans a
        // record's id out when its agent-side metadata changes and when one
        // of its prompt turns ends; this panel filters by its own active
        // record and re-evaluates the chat's busy state (an adopted panel
        // learns the shared handle's turn has finished this way). The runtime
        // already exists here (addAcpSessionListener created it), so this
        // subscription creates no new side effect. The same reference is
        // removed in dispose().
        workbench.getAcpAgentRuntime().getSessions().onMetadataChange(metadataSink);
        // This panel renders permission asks inline in its chat while it shows
        // the asked session (RooCode-style); the presenter falls back to the
        // floating dialog when no panel matches. The presenter is created with
        // the runtime (lazily), so register here only when it already exists -
        // openSession registers on the later paths that ensure the runtime.
        JIPipeDesktopAcpPermissionPresenter presenter = workbench.getAcpPermissionPresenter();
        if (presenter != null) {
            presenter.setAskSink(this);
        }
    }

    /**
     * Starts a new session with the default agent: the last agent used
     * (remembered in the application settings) when it still resolves;
     * otherwise the agent picker opens (it always offers the built-in debug
     * agent, so a session can always be started). Only when even the debug
     * agent cannot be resolved does a guidance dialog point to the AI
     * settings.
     * <p>
     * This is the main action of the header menu's "New session" submenu
     * (when a last-used agent resolves) and the entry point of the
     * {@code ai.new-session} shortcut action.
     * <p>
     * Must be called on the EDT.
     */
    public void startNewSessionDefault() {
        String lastAgent = AIApplicationSettings.getInstance().getLastAcpAgent();
        AcpLaunchConfig config = lastAgent != null && !lastAgent.isBlank()
                ? ensureRuntime().resolveConfig(lastAgent)
                : null;
        if (config != null) {
            startNewSession(config);
            return;
        }
        // No usable last agent: open the chooser. The built-in debug agent is
        // always resolvable, so the guidance dialog below is the rare fallback
        // (an environment where even the argfile cannot be written).
        if (ensureRuntime().resolveConfig(AcpDebugAgent.LAUNCH_CONFIG_ID) == null) {
            Window window = getDesktopProjectWorkbench().getWindow();
            Button openSettings = Button.custom("Open AI settings").asDefault();
            java.util.Optional<Button> choice = JIPipeDesktopDialogs.choose(window, "No agent is set up",
                    "No ACP agent is ready. Install one in Settings > AI > Setup.", openSettings, Button.CANCEL);
            if (choice.isPresent() && choice.get() == openSettings) {
                getDesktopProjectWorkbench().openSettingsSection(
                        SettingsScope.APPLICATION, "org.hkijena.jipipe:ai-store");
            }
            return;
        }
        startNewSessionWithPicker();
    }

    /**
     * Fills the per-agent new-session items: the first item starts a session
     * with the last-used agent (the same default
     * {@link #startNewSessionDefault()} resolves); "Choose agent..." opens
     * the agent picker. When no last agent resolves, only the picker item
     * remains. Serves the session list card's "New" button popup and the
     * chat card's "New session" submenu.
     *
     * @param menu the container to fill
     */
    private void populateNewSessionMenu(Container menu) {
        menu.removeAll();
        String lastAgent = AIApplicationSettings.getInstance().getLastAcpAgent();
        AcpLaunchConfig config = lastAgent != null && !lastAgent.isBlank()
                ? ensureRuntime().resolveConfig(lastAgent)
                : null;
        if (config != null) {
            JMenuItem last = new JMenuItem("New session (" + config.getName() + ")",
                    JIPipe.RESOURCES.getIcon16("actions/document-new.png"));
            last.addActionListener(e -> startNewSession(config));
            menu.add(last);
        }
        JMenuItem choose = new JMenuItem("Choose agent...",
                JIPipe.RESOURCES.getIcon16("actions/comments.png"));
        choose.addActionListener(e -> startNewSessionWithPicker());
        menu.add(choose);
    }

    /**
     * Rebuilds the header's "More actions" menu, run before every show:
     * the "New session" submenu (filled by
     * {@link #populateNewSessionMenu(java.awt.Container)}), "Open AI
     * settings" (the deep link the header's former settings gear ran), a
     * separator, and the four session actions. The session actions are
     * enabled only while a session is open (they operate on the active
     * record); "Open session folder" additionally needs the record's cwd.
     *
     * @param menu the popup to rebuild
     */
    private void reloadHeaderMenu(JPopupMenu menu) {
        menu.removeAll();
        JMenu newSession = new JMenu("New session");
        newSession.setIcon(JIPipe.RESOURCES.getIcon16("actions/document-new.png"));
        populateNewSessionMenu(newSession.getPopupMenu());
        menu.add(newSession);
        JMenuItem openSettings = new JMenuItem("Open AI settings",
                JIPipe.RESOURCES.getIcon16("actions/configure.png"));
        openSettings.addActionListener(e -> getDesktopProjectWorkbench().openSettingsSection(
                SettingsScope.APPLICATION, "org.hkijena.jipipe:ai-store"));
        menu.add(openSettings);
        menu.addSeparator();
        boolean hasSession = activeRecord != null;
        JMenuItem transfer = new JMenuItem("Transfer to another agent");
        transfer.addActionListener(e -> openHandOverPicker());
        transfer.setEnabled(hasSession);
        menu.add(transfer);
        JMenu export = new JMenu("Export session transcript");
        JMenuItem exportJson = new JMenuItem("Export as JSON");
        exportJson.addActionListener(e -> exportTranscript(AcpTranscriptExportFormat.JSON));
        JMenuItem exportMarkdown = new JMenuItem("Export as Markdown");
        exportMarkdown.addActionListener(e -> exportTranscript(AcpTranscriptExportFormat.MARKDOWN));
        exportJson.setEnabled(hasSession);
        exportMarkdown.setEnabled(hasSession);
        export.getPopupMenu().add(exportJson);
        export.getPopupMenu().add(exportMarkdown);
        export.setEnabled(hasSession);
        menu.add(export);
        String cwd = hasSession ? activeRecord.getCwd() : null;
        JMenuItem openFolder = new JMenuItem("Open session folder");
        openFolder.addActionListener(e -> openSessionFolder());
        openFolder.setEnabled(hasSession && cwd != null && !cwd.isBlank());
        menu.add(openFolder);
        JMenuItem rename = new JMenuItem("Rename session");
        rename.addActionListener(e -> renameActiveSession());
        rename.setEnabled(hasSession);
        menu.add(rename);
    }

    /**
     * Opens the active session's working directory in the file manager.
     * A blank cwd makes this a no-op (the menu item is disabled in that
     * case anyway).
     * <p>
     * Must be called on the EDT.
     */
    private void openSessionFolder() {
        AcpSessionRecord record = activeRecord;
        if (record == null || record.getCwd() == null || record.getCwd().isBlank()) {
            return;
        }
        UIUtils.desktopOpenFile(Path.of(record.getCwd()));
    }

    /**
     * Renames the active session: asks for a new title seeded with the
     * current one, and on a non-blank CHANGED value applies it to the
     * record, marks the project modified, refreshes the session list, and
     * refreshes the header title through the chat card's title path.
     * A blank (counted as dismiss by the dialog), unchanged, or cancelled
     * input changes nothing and never marks the project modified.
     * <p>
     * Must be called on the EDT.
     */
    private void renameActiveSession() {
        AcpSessionRecord record = activeRecord;
        if (record == null) {
            return;
        }
        java.util.Optional<String> input = JIPipeDesktopDialogs.inputText(
                this, "Rename session",
                "Enter the new title of the session",
                record.getTitle());
        String title = input.orElse(null);
        if (title == null || title.equals(record.getTitle())) {
            return;
        }
        record.setTitle(title);
        getDesktopProjectWorkbench().setProjectModified(true);
        sessionListPanel.refresh();
        // The restore badge, if shown, is carried over from the open handle
        // (the rename does not re-open the session).
        AcpSessionManager.AcpSession handle = activeHandle.get();
        updateActiveTitle(record, handle == null ? null : handle.getRestoreResult());
    }

    /**
     * Deletes a session (the session list's context menu): after a
     * confirmation, the record is removed from the project, the session's
     * runtime handle is closed (the session may be open in another document
     * tab, which then shows its closed state), and when the deleted record
     * is this panel's active one, the panel falls back to the session list
     * card (a full reset, not a ghost chat of a session that no longer
     * exists). An in-flight turn of the deleted session is cancelled first:
     * closing the handle alone does not stop the turn, which would keep
     * streaming into the discarded record. The next save prunes the
     * session's storage file.
     * <p>
     * Must be called on the EDT.
     *
     * @param record the record to delete
     */
    private void deleteSession(AcpSessionRecord record) {
        String name = record.getTitle() != null && !record.getTitle().isBlank()
                ? record.getTitle() : record.getId();
        if (!JIPipeDesktopDialogs.confirm(this, "Delete session",
                "Do you really want to delete the AI session '" + name + "'?\n" +
                        "The transcript cannot be recovered.")) {
            return;
        }
        // Close the handle AFTER cancelling its in-flight turn, and BEFORE
        // the record leaves the project (the close path may still want to
        // look at it).
        AcpAgentRuntime runtime = workbench.peekAcpAgentRuntime();
        if (runtime != null) {
            AcpSessionManager.AcpSession handle = runtime.getSessions().peekSession(record.getId());
            if (handle != null) {
                if (handle.isTurnInFlight()) {
                    handle.cancel();
                }
                handle.close();
            }
        }
        List<AcpSessionRecord> sessions = new ArrayList<>(getProject().getAiSessions());
        sessions.removeIf(session -> session.getId().equals(record.getId()));
        getProject().setAiSessions(sessions);
        getDesktopProjectWorkbench().setProjectModified(true);
        if (record.equals(activeRecord)) {
            // The deleted session is this panel's active one: fall back to
            // the session list (the full reset: the header, the ask and
            // elicitation cards, the busy state).
            showSessionList();
        } else {
            sessionListPanel.refresh();
        }
    }

    /**
     * Opens the agent chooser dialog unconditionally (the public entry point
     * for an explicit agent choice): the picker is modal, so the current view
     * (session list or an open chat) stays put and is left unchanged when the
     * picker is cancelled; the chosen agent's launch config goes through
     * {@link #startNewSession(AcpLaunchConfig)}.
     * <p>
     * Must be called on the EDT.
     */
    public void startNewSessionWithPicker() {
        JIPipeDesktopAgentPickerPanel picker =
                new JIPipeDesktopAgentPickerPanel(getDesktopProjectWorkbench(), ensureRuntime());
        picker.setConfigSelectedCallback(this::startNewSession);
        showComponentInDialog(picker);
    }

    /**
     * Opens the agent picker for a HAND-OVER: the current conversation moves
     * to the chosen agent (a new session whose transcript is the current
     * one; the restore ladder's reinject primer carries it into the new
     * agent). No active session makes the control a no-op.
     * <p>
     * Must be called on the EDT.
     */
    public void openHandOverPicker() {
        if (activeRecord == null) {
            return;
        }
        JIPipeDesktopAgentPickerPanel picker =
                new JIPipeDesktopAgentPickerPanel(getDesktopProjectWorkbench(), ensureRuntime());
        picker.setActionLabel("Switch");
        picker.setConfigSelectedCallback(this::handOverTo);
        showComponentInDialog(picker);
    }

    /**
     * Exports a session record's transcript to a user-chosen file: the
     * content is rendered first (a render failure shows the error without
     * opening a dialog), then the save dialog asks for the target
     * (JIPipeDesktop's save wrapper: chooser settings, fallback,
     * last-directory memory), then the file is written as UTF-8. A write
     * failure shows an error dialog. The record does not need to be the
     * active one: the session list's context menu exports any row's
     * transcript through this method.
     * <p>
     * Must be called on the EDT.
     *
     * @param record the session record to export (null returns silently)
     * @param format the document type to export (JSON or Markdown)
     */
    public void exportTranscript(AcpSessionRecord record, AcpTranscriptExportFormat format) {
        if (record == null) {
            return;
        }
        String content;
        try {
            content = format.asJson() ? AcpTranscriptExport.toJson(record) : AcpTranscriptExport.toUserMarkdown(record);
        } catch (Exception e) {
            UIUtils.showErrorDialog(getDesktopWorkbench(), this, e);
            return;
        }
        Path target = JIPipeDesktop.saveFile(this, getWorkbench(),
                JIPipeFileChooserApplicationSettings.LastDirectoryKey.Data,
                "Export transcript",
                new HTMLText("Exports the transcript of the AI session."),
                AcpTranscriptExport.suggestFileName(record, format.extension().substring(1)),
                format.asJson() ? PathUtils.EXTENSION_FILTER_JSON : PathUtils.EXTENSION_FILTER_MD);
        if (target == null) {
            return;
        }
        try {
            Files.writeString(target, content, StandardCharsets.UTF_8);
        } catch (IOException e) {
            UIUtils.showErrorDialog(getDesktopWorkbench(), this, e);
        }
    }

    /**
     * Exports the transcript of the session shown in the chat. No active
     * record returns silently (the menu item that triggers this is disabled
     * on the session list card).
     * <p>
     * Must be called on the EDT.
     *
     * @param format the document type to export (JSON or Markdown)
     */
    public void exportTranscript(AcpTranscriptExportFormat format) {
        exportTranscript(activeRecord, format);
    }

    /**
     * Hands the current conversation over to the agent of {@code config}: a
     * new session record that carries the current transcript (the new agent
     * is primed with it), opened like any other session. The old session
     * stays in the list, unchanged and closed. The agent terms gate runs
     * first; declining it leaves the current session open and performs no
     * transfer.
     *
     * @param config the chosen agent's launch config (never null)
     */
    private void handOverTo(AcpLaunchConfig config) {
        // The terms are the back-off switch for agent sessions: asked once,
        // persisted; declining aborts the transfer before anything happens.
        if (!JIPipeDesktopAgentTermsDialog.ensureAccepted(getDesktopProjectWorkbench().getWindow())) {
            return;
        }
        if (config == null || config.getId() == null || config.getId().isBlank()) {
            return;
        }
        if (!ensureProjectDirectoryForAgent()) {
            return;
        }
        AIApplicationSettings.getInstance().setLastAcpAgent(config.getId());
        AcpSessionRecord previous = activeRecord;
        AcpSessionRecord record = AcpSessionRecord.create(
                UUID.randomUUID().toString(),
                "New session",
                config.getId(),
                cwd().toString());
        // The sandbox can reach the project's user paths (the folders the
        // user linked into the project in the project settings): users steer
        // workflows to those datasets, so every new session record carries
        // them as additional directories.
        record.setAdditionalDirectories(AcpAgentContextDirectories.userPathDirectories(getProject()));
        if (previous != null && previous.getTranscript() != null && !previous.getTranscript().isEmpty()) {
            record.setTranscript(previous.getTranscript());
        }
        getProject().getAiSessions().add(record);
        getDesktopProjectWorkbench().setProjectModified(true);
        sessionListPanel.refresh();
        openSession(record);
    }

    /**
     * The chat's busy state: true while a prompt turn is in flight, or while
     * the active session is still being opened (the handle does not exist
     * yet, so a prompt cannot be sent), or while the shared handle's own
     * turn is in flight (the session was adopted from another panel that is
     * streaming a turn on the same handle: sending a second concurrent
     * prompt on it would be a protocol error).
     */
    private boolean isBusy() {
        AcpSessionManager.AcpSession handle = activeHandle.get();
        return promptInFlight.get() || openCount.get() > 0
                || (handle != null && handle.isTurnInFlight());
    }

    /**
     * A session record's metadata changed (or one of its prompt turns ended)
     * on the shared session manager. When the record is this panel's active
     * one, re-evaluate the chat's busy state: the turn-end event is how an
     * adopted panel learns that the shared handle's in-flight turn (started
     * by the other panel) has finished. Runs on the SDK's update-delivery
     * thread or the prompt-sending thread: the EDT hop mirrors
     * {@code JIPipeDesktopAcpSessionListPanel.onSessionMetadata}. Re-setting
     * the SAME handle re-runs the chat UI's busy refresh without resetting
     * the session controls' state (a null-then-re-set would).
     *
     * @param recordId the changed session record's id
     */
    private void onAcpMetadataChange(String recordId) {
        SwingUtilities.invokeLater(() -> {
            AcpSessionRecord record = activeRecord;
            if (record == null || !record.getId().equals(recordId)) {
                return;
            }
            AcpSessionManager.AcpSession handle = activeHandle.get();
            if (handle != null) {
                chatUI.setSessionControls(handle);
            }
            // Feature #1416: the record's title can change without an open or
            // restore (the agent-side adoption after a turn), and the session
            // list is not the only surface showing it - re-render the header.
            if (!java.util.Objects.equals(record.getTitle(), lastShownTitle)) {
                updateActiveTitle(record, handle == null ? null : handle.getRestoreResult());
            }
        });
    }

    /**
     * Opens the chat card for the given existing session record: loads its
     * transcript into the chat log (on the EDT) and re-opens the record on
     * the runtime (the restore ladder applies, on a background job). The
     * session manager's restore result is shown as a badge in the title.
     * <p>
     * Must be called on the EDT.
     *
     * @param record the session to open, may be null (shows the list instead)
     */
    public void openSession(AcpSessionRecord record) {
        if (record == null) {
            showSessionList();
            return;
        }
        activeRecord = record;
        // This open makes the session the project's current one (every
        // session-opening path funnels through here; idempotent when this
        // panel adopted it from another panel's open).
        workbench.setCurrentAcpSession(record);
        // Opening a session needs the runtime (and the runtime creates the
        // permission presenter): ensure both exist, then register this panel
        // as the presenter's inline ask sink.
        ensureRuntime();
        registerPermissionSink();
        // A switch abandons the previous session's inline ask card: it showed
        // a question of a session this panel no longer displays. Its ask (if
        // still pending) is answered by the bridge's timeout (fail-closed) or
        // by the session close path.
        shownAskSessionId = null;
        chatUI.clearPermissionCard();
        // A pending elicitation of the previous session ends cancelled: its
        // card is gone, and an invisible request must not linger (the agent
        // treats it as dismissed).
        abandonShownElicitation();
        // The new session has not seen any context yet: its first prompt
        // carries the context resource link again.
        chatUI.resetContextAttachment();
        chatUI.setSessionControls(null);
        // The previous handle stops being promptable immediately: a prompt
        // sent while the new open job is in flight would otherwise reach the
        // OLD session while the chat shows the new one. The handle itself
        // stays open (its in-flight turn, if any, keeps streaming into the
        // record); only the panel's prompt target and busy state move.
        activeHandle.set(null);
        promptInFlight.set(false);
        AcpSessionManager.AcpSession existing = ensureRuntime().getSessions().peekSession(record.getId());
        boolean adopt = existing != null;
        if (!adopt) {
            // The input stays disabled while the (blocking) restore ladder runs.
            openCount.incrementAndGet();
        }
        chatUI.setBusySupplier(this::isBusy);
        showCard(CARD_CHAT);
        backToSessionListButton.setVisible(true);
        chatUI.getChatLog().setEntries(transcriptEntries(record));
        // An empty transcript (a fresh session) renders one guidance entry:
        // without it the chat is a blank wall and the prompt window is not
        // discoverable. UI-only: it never enters the record's transcript, so
        // a restored session does not repeat it. The companion context-files
        // notice renders only AFTER a successful open (the open job's success
        // callback): claiming the provisioner wrote files before the open
        // finished would be a false claim for a failed open.
        if (record.getTranscript() == null || record.getTranscript().isEmpty()) {
            chatUI.appendUiEntry(JIPipeDesktopAcpEntryType.NOTICE,
                    "You can now type into the prompt window below to talk to "
                            + agentNameOf(record) + ".");
        }
        // The context indicator reflects the last usage the record saw
        // (usage updates are not transcript rows; see update()).
        AcpTranscriptEntry storedUsage = lastUsageEntry(record);
        chatUI.setUsage(lastUsageText(record),
                storedUsage != null ? usageFraction(usedOf(storedUsage), sizeOf(storedUsage)) : -1.0);
        if (adopt) {
            // Another AI panel (another document tab) already has this session open
            // on the shared runtime: adopt the live handle instead of re-opening
            // (re-opening would close the other panel's handle and restart the
            // restore ladder). No open job runs, so the busy state is untouched.
            openGeneration.incrementAndGet();
            authRetryUsed = false;
            activeHandle.set(existing);
            chatUI.setSessionControls(existing);
            updateActiveTitle(record, existing.getRestoreResult());
        } else {
            updateActiveTitle(record, null);
            authRetryUsed = false;
            int generation = openGeneration.incrementAndGet();
            startOpenJob(record, generation);
        }
    }

    /**
     * Adopts the project's current agent session into this panel's chat card:
     * the workbench's pointer ({@link JIPipeDesktopProjectWorkbench#getCurrentAcpSessionRecord()})
     * resolves to a record this panel does not yet show, so
     * {@link #openSession} opens it (the peek/adopt branch attaches to the
     * live handle when another panel already has the session open). A null
     * pointer or the already-shown record is a no-op. Called on creation
     * (so a panel created after a session exists shows the conversation, not
     * the list) and on front-tab activation.
     * <p>
     * Must be called on the EDT.
     */
    public void adoptCurrentSession() {
        AcpSessionRecord current = workbench.getCurrentAcpSessionRecord();
        if (current == null || current == activeRecord) {
            return;
        }
        openSession(current);
    }

    /**
     * Runs when this panel's document tab becomes the front tab: adopts the
     * project's current session (a session opened in another tab's panel) and
     * re-registers this panel as the presenter's inline ask sink, so the front
     * tab's panel is the one that renders asks in-chat.
     * <p>
     * Must be called on the EDT.
     */
    public void onFrontTabActivated() {
        adoptCurrentSession();
        registerPermissionSink();
    }

    /**
     * @return whether the project currently has an agent session (the
     * workbench's pointer resolves to a live record)
     */
    public boolean hasCurrentSession() {
        return workbench.getCurrentAcpSessionRecord() != null;
    }

    /**
     * Starts a new session with the given agent launch config: creates the
     * record, adds it to the project (persisted with the project), and opens
     * it (blocking, on a background job). A blank or null config shows the
     * session list; only an actual session start asks the agent terms gate
     * first, and declining it performs no session start at all (the view is
     * left unchanged).
     * <p>
     * Must be called on the EDT.
     *
     * @param config the agent's launch config (from the agent picker), may be
     *               null (the session list is shown instead)
     */
    public void startNewSession(AcpLaunchConfig config) {
        if (config == null || config.getId() == null || config.getId().isBlank()) {
            showSessionList();
            return;
        }
        // The terms are the back-off switch for agent sessions: asked once,
        // persisted; declining aborts the session start before anything
        // happens.
        if (!JIPipeDesktopAgentTermsDialog.ensureAccepted(getDesktopProjectWorkbench().getWindow())) {
            return;
        }
        if (!ensureProjectDirectoryForAgent()) {
            showSessionList();
            return;
        }
        // Remember the agent so the next "New session" defaults to it.
        AIApplicationSettings.getInstance().setLastAcpAgent(config.getId());
        AcpSessionRecord record = AcpSessionRecord.create(
                UUID.randomUUID().toString(),
                "New session",
                config.getId(),
                cwd().toString());
        // The sandbox can reach the project's user paths (the folders the
        // user linked into the project in the project settings): users steer
        // workflows to those datasets, so every new session record carries
        // them as additional directories.
        record.setAdditionalDirectories(AcpAgentContextDirectories.userPathDirectories(getProject()));
        getProject().getAiSessions().add(record);
        getDesktopProjectWorkbench().setProjectModified(true);
        sessionListPanel.refresh();
        openSession(record);
    }

    /**
     * Ensures the agent will work in a project directory: an UNSAVED project
     * has no work directory, so the session cwd falls back to a GLOBAL
     * temporary folder where the agent cannot see any project files. Offers
     * the save flow first (saving sets the work directory synchronously, so
     * the session created right after picks the project-local directory).
     *
     * @return whether to proceed with the session start
     */
    private boolean ensureProjectDirectoryForAgent() {
        if (getProject() != null && getProject().getWorkDirectory() != null) {
            return true;
        }
        Button save = Button.custom("Save project...").asDefault();
        Button anyway = Button.custom("Start anyway");
        java.util.Optional<Button> choice = JIPipeDesktopDialogs.choose(
                getDesktopProjectWorkbench().getWindow(),
                "Unsaved project",
                "For unsaved projects, some agents may have trouble working correctly "
                        + "due to permissions. "
                        + "Save the project first?",
                save, anyway);
        if (choice.isPresent() && choice.get() == save) {
            getDesktopProjectWorkbench().getProjectWindow().saveProjectAs(false, true);
            // Saving sets the work directory before the (async) save runs;
            // a cancelled save dialog leaves it unset.
            return getProject() != null && getProject().getWorkDirectory() != null;
        }
        return !choice.isEmpty() && choice.get() == anyway;
    }

    /**
     * Plain-text entry point (the workbench-level "send to AI" routes here):
     * delegates to the unified submission path as a single text block -
     * slash commands travel as-is, no context, no attachments.
     *
     * <p>Must be called on the EDT.
     *
     * @param text the user's message
     */
    public void sendPrompt(String text) {
        if (text == null || text.isBlank()) {
            return;
        }
        sendPrompt(new AcpPromptSubmission(AcpPromptComposer.toBlocks(text, List.of()), text));
    }

    /**
     * Inserts an attachment into the chat composer as an inline entity (the
     * workbench-level "attach as context" entry point routed through the
     * workbench's {@code attachToAIChat}). Must be called on the EDT.
     *
     * @param attachment the attachment (null is ignored)
     */
    public void insertAttachmentEntity(AcpAttachment attachment) {
        if (attachment == null) {
            return;
        }
        chatUI.insertAttachment(attachment);
    }

    /**
     * Sends a prompt to the active session: runs the handle's blocking
     * {@code sendPrompt} on a background job, with the chat input disabled
     * while the turn is in flight (the busy supplier). A null active handle
     * (the session is not open yet, or open failed) appends an error line to
     * the chat instead of silently dropping the prompt.
     * <p>
     * Must be called on the EDT.
     *
     * @param submission the blocks plus their transcript line
     */
    public void sendPrompt(AcpPromptSubmission submission) {
        if (submission == null || activeRecord == null
                || (submission.transcriptText().isBlank() && submission.blocks().isEmpty())) {
            return;
        }
        AcpSessionManager.AcpSession handle = activeHandle.get();
        if (handle == null) {
            // No live handle: either the session is still opening (the input
            // is disabled while the restore ladder runs, so this is a no-op,
            // not an error) or the open failed / was never opened (show the
            // failure in the chat, the prompt is not dropped).
            if (openCount.get() == 0) {
                chatUI.appendUiEntry(JIPipeDesktopAcpEntryType.ERROR,
                        "The session is not open. Select the session again or start a new one.");
            }
            return;
        }
        if (isBusy()) {
            // A turn is in flight (this panel's own, or an adopted session's)
            // and ACP rejects concurrent prompts: queue the message. It is
            // delivered when the current turn ends (the turn's EDT completion
            // callback runs deliverAfterTurn).
            pendingAfterTurn.add(submission);
            chatUI.appendUiEntry(JIPipeDesktopAcpEntryType.NOTICE,
                    "Message queued - it is sent when the current turn finishes.");
            return;
        }
        promptInFlight.set(true);
        // A fresh session's title derives from its first prompt (the session
        // list is title-first; "New session" is only the pre-first-turn state).
        if (activeRecord.getTitle() == null || activeRecord.getTitle().isBlank()
                || "New session".equals(activeRecord.getTitle())) {
            String derived = AcpSessionRecord.deriveTitle(submission.transcriptText());
            if (derived != null) {
                activeRecord.setTitle(derived);
                getDesktopProjectWorkbench().setProjectModified(true);
                sessionListPanel.refresh();
                // Feature #1416: the chat header shows the same title now,
                // without waiting for the turn's metadata fan-out.
                updateActiveTitle(activeRecord, handle.getRestoreResult());
            }
        }
        // The input is disabled from the moment the prompt is sent (including
        // the queue wait), not only once the job thread starts running.
        chatUI.setBusySupplier(this::isBusy);
        JIPipeRunnableExecutor executor = ensureRuntime().getExecutor();
        JIPipeRunnable runnable = new JIPipeRunnable() {
            private final UUID uuid = UUID.randomUUID();
            private JIPipeProgressInfo progressInfo = new JIPipeProgressInfo();

            @Override
            public UUID getRunUUID() {
                return uuid;
            }

            @Override
            public JIPipeProgressInfo getProgressInfo() {
                return progressInfo;
            }

            @Override
            public String getTaskLabel() {
                return "AI prompt turn";
            }

            @Override
            public void setProgressInfo(JIPipeProgressInfo progressInfo) {
                this.progressInfo = progressInfo;
            }

            @Override
            public void run() {
                try {
                    // A closed handle (its connection died) throws
                    // IllegalStateException, caught and logged below.
                    handle.sendPrompt(submission);
                } catch (RuntimeException e) {
                    // The session manager appends a NOTICE with the error to
                    // the transcript (and the chat UI shows it); the exception
                    // is not rethrown (a prompt failure dialog would be
                    // redundant with the chat line).
                    progressInfo.log("AI prompt failed: " + e.getMessage());
                } finally {
                    // Only clear the busy state when THIS session is still
                    // the active one: if the user switched away mid-turn, the
                    // turn keeps streaming into the old record in the
                    // background, but the chat view (now showing the new
                    // session) is already un-busy from the switch.
                    if (activeHandle.get() == handle) {
                        promptInFlight.set(false);
                    }
                    // The agent may have named the session during the turn
                    // (agents such as OpenCode generate a title after the
                    // first prompt and never push it through
                    // session_info_update): adopt it so the sessions list
                    // shows the agent's name, not the first-prompt prefix.
                    // Runs on this background thread (blocking session/list);
                    // the metadata fan-out moves the UI update to the EDT.
                    try {
                        if (handle.refreshTitleFromAgent() && activeHandle.get() == handle) {
                            SwingUtilities.invokeLater(() ->
                                    getDesktopProjectWorkbench().setProjectModified(true));
                        }
                    } catch (RuntimeException e) {
                        // A title is cosmetic; the record keeps its current one.
                    }
                    // Re-arm the chat UI's busy supplier (it re-evaluates
                    // isBusy) so the input re-enables immediately when the
                    // turn ends and no open is in flight. A free-text answer
                    // queued during the turn is delivered right after (same
                    // EDT pass, so the input flips busy again for its turn).
                    SwingUtilities.invokeLater(() -> {
                        chatUI.setBusySupplier(JIPipeDesktopAIAssistantPanel.this::isBusy);
                        deliverAfterTurn();
                    });
                }
            }
        };
        executor.enqueue(runnable);
    }

    /**
     * Cancels the running prompt turn of the active session (the stop button).
     * Must be called on the EDT.
     */
    public void cancelPrompt() {
        AcpSessionManager.AcpSession handle = activeHandle.get();
        if (handle != null) {
            // A queued free-text answer belongs to the turn the user just
            // stopped: dropping it is the stop's intent, not a silent loss.
            pendingAfterTurn.clear();
            handle.cancel();
        }
    }

    /**
     * The chat UI's update sink: the session manager fires every transcript
     * entry of every open session here, exactly once, on the SDK update
     * delivery thread (not the EDT). Only entries of the ACTIVE record are
     * rendered (the chat log shows one session at a time); the record's
     * transcript itself is updated by the session manager independently of
     * this sink, so no data is lost for non-active sessions.
     *
     * @param entry the transcript entry (any open session)
     */
    public void update(AcpTranscriptEntry entry) {
        AcpSessionRecord record = activeRecord;
        if (entry == null || record == null) {
            return;
        }
        // Usage updates feed the toolbar's context indicator instead of the
        // transcript (the log drops them; see JIPipeDesktopAcpChatLog).
        if (entry.type() == AcpTranscriptEntryType.USAGE) {
            final AcpSessionRecord decisionRecord = record;
            boolean isEntryOfActiveRecord;
            synchronized (record) {
                List<AcpTranscriptEntry> transcript = record.getTranscript();
                isEntryOfActiveRecord = !transcript.isEmpty() && transcript.get(transcript.size() - 1) == entry;
            }
            if (isEntryOfActiveRecord) {
                String text = JIPipeDesktopChatUsage.format(usedOf(entry), sizeOf(entry));
                double fraction = usageFraction(usedOf(entry), sizeOf(entry));
                SwingUtilities.invokeLater(() -> {
                    if (activeRecord == decisionRecord) {
                        chatUI.setUsage(text, fraction);
                    }
                });
            }
            return;
        }
        // Only the active session's entries are rendered (the chat log shows
        // one session at a time). The entry's owning record is identified
        // O(1) by the tail identity: the session manager appends the entry to
        // exactly one record and fans it out, synchronously on the same
        // delivery thread (appendAndFanOut), so by the time this sink runs
        // the entry is always that record's transcript's LAST element.
        // Identity (==) is exact here: the entries are immutable and each is
        // delivered once, so identity == value equality (their ids are UUIDs).
        // The read is synchronized on the record: the manager appends under
        // that lock (a concurrent add is never seen as a torn/partial list).
        // The append is deferred to the EDT and RE-CHECKED there (finding: a
        // session switch landing between this decision and the EDT hop must
        // not land this entry into the NEW session's log).
        final AcpSessionRecord decisionRecord = record;
        boolean isEntryOfActiveRecord;
        synchronized (record) {
            List<AcpTranscriptEntry> transcript = record.getTranscript();
            isEntryOfActiveRecord = !transcript.isEmpty() && transcript.get(transcript.size() - 1) == entry;
        }
        if (isEntryOfActiveRecord) {
            // The decision (this entry belongs to decisionRecord) was made
            // here; verify decisionRecord is still the active record at apply
            // time. The chat UI's log is owned by this panel for its whole
            // life (a session switch replaces its ENTRIES via setEntries, not
            // the log), so a stale hop would otherwise append into the new
            // session's log.
            SwingUtilities.invokeLater(() -> {
                if (activeRecord == decisionRecord) {
                    chatUI.append(entry);
                }
            });
        }
    }

    /**
     * Closes the panel: detaches this panel's update sink from the
     * workbench's shared session manager and releases the panel's reference
     * to the active handle (the handle itself is NOT closed: the workbench's
     * shared ACP runtime owns handle and process lifetime and outlives
     * individual editors, so closing one AI panel does not kill the agent
     * sessions another open panel - or the session list - still uses).
     * Idempotent. Must be called on the EDT.
     */
    /**
     * Builds the "chat sees what user sees" context: the project, the
     * hosting editor (compartment), and the current graph selection. The
     * selection also becomes the "Current selection" attachment payload.
     */
    private AcpChatContext buildChatContext() {
        String projectName = null;
        if (getProject() != null && getProject().getProjectFile() != null) {
            projectName = getProject().getProjectFile().getFileName().toString();
        } else if (getProject() != null) {
            projectName = "(unsaved project)";
        }
        String location = null;
        String selectionText = null;
        AcpAttachment selectionAttachment = null;
        Component editorComponent = SwingUtilities.getAncestorOfClass(
                org.hkijena.jipipe.desktop.app.grapheditor.commons.JIPipeDesktopGraphEditorUI.class, this);
        if (editorComponent instanceof org.hkijena.jipipe.desktop.app.grapheditor.commons.JIPipeDesktopGraphEditorUI editorUI) {
            location = describeEditor(editorUI);
            int nodeCount = 0;
            int edgeCount = 0;
            List<String> names = new ArrayList<>();
            List<String> edgeDescriptions = new ArrayList<>();
            for (org.hkijena.jipipe.desktop.app.grapheditor.commons.JIPipeDesktopGraphInteractiveObjectUI selected
                    : editorUI.getSelectionManager().getSelection()) {
                if (selected instanceof org.hkijena.jipipe.desktop.app.grapheditor.commons.nodeui.JIPipeDesktopGraphNodeUI nodeUI) {
                    nodeCount++;
                    names.add(nodeUI.getNode().getDisplayName());
                } else if (selected instanceof org.hkijena.jipipe.desktop.app.grapheditor.commons.edgeui.JIPipeDesktopGraphEdgeUI edgeUI) {
                    edgeCount++;
                    edgeDescriptions.add(edgeUI.getSource().getName() + " -> " + edgeUI.getTarget().getName());
                }
            }
            String selectionLabel = describeSelectionSize(nodeCount, edgeCount);
            if (selectionLabel != null) {
                List<String> details = new ArrayList<>(names);
                details.addAll(edgeDescriptions);
                selectionText = selectionLabel + ": " + String.join(", ", details);
                selectionAttachment = AcpAttachment.of(AcpAttachment.Kind.Selection,
                        selectionLabel, null, String.join("\n", details));
            }
        }
        return new AcpChatContext(projectName, location, selectionText, selectionAttachment);
    }

    /**
     * Builds the selection's display label from its counts (never the
     * generic "Selection"): "n Nodes", "n Edges", or "n Nodes, k Edges".
     *
     * @param nodeCount the selected node count
     * @param edgeCount the selected edge count
     * @return the label, or null when nothing is selected
     */
    private static String describeSelectionSize(int nodeCount, int edgeCount) {
        String nodes = nodeCount > 0
                ? nodeCount + (nodeCount == 1 ? " Node" : " Nodes")
                : null;
        String edges = edgeCount > 0
                ? edgeCount + (edgeCount == 1 ? " Edge" : " Edges")
                : null;
        if (nodes != null && edges != null) {
            return nodes + ", " + edges;
        }
        return nodes != null ? nodes : edges;
    }

    /**
     * @param editorUI the hosting editor
     * @return the human-readable location (compartment name for a pipeline
     *         editor, the project graph for the compartments editor)
     */
    private String describeEditor(org.hkijena.jipipe.desktop.app.grapheditor.commons.JIPipeDesktopGraphEditorUI editorUI) {
        if (editorUI instanceof org.hkijena.jipipe.desktop.app.grapheditor.flavors.compartments.JIPipeDesktopCompartmentsGraphEditorUI) {
            return "Compartments editor (project graph)";
        }
        if (getProject() != null && editorUI.getCompartment() != null) {
            try {
                org.hkijena.jipipe.api.nodes.JIPipeGraphNode node =
                        getProject().getGraph().getNodeByUUID(editorUI.getCompartment());
                if (node != null) {
                    return "Compartment pipeline: " + node.getDisplayName();
                }
            } catch (Exception ignored) {
                // The compartment no longer exists; the generic label below
                // still tells the agent which editor is open.
            }
        }
        return "Pipeline editor";
    }

    public void dispose() {
        workbench.removeAcpSessionListener(transcriptSink);
        // Unregister this panel's metadata sink from the shared session
        // manager (the same stable reference the constructor added), so a
        // disposed panel neither leaks its component tree through the
        // consumer list nor re-evaluates its chat busy state on later
        // turn-end events. Null-safe: peek (not get) so dispose never builds
        // a runtime as a side effect.
        AcpAgentRuntime runtime = workbench.peekAcpAgentRuntime();
        if (runtime != null) {
            runtime.getSessions().removeMetadataChange(metadataSink);
        }
        // The session list card holds its own metadata sink on the shared
        // session manager: dispose it with this panel, so a disposed editor
        // UI leaves no ghost repaint sink behind (the panels are created and
        // disposed repeatedly within one project window).
        sessionListPanel.dispose();
        // Detach the inline ask sink only when this panel is still the current
        // sink: a newer panel (another tab) may have re-registered itself, and
        // a disposed tab must not tear down that newer registration.
        JIPipeDesktopAcpPermissionPresenter presenter = workbench.getAcpPermissionPresenter();
        if (presenter != null && presenter.getAskSink() == this) {
            presenter.setAskSink(null);
        }
        JIPipeDesktopAcpElicitationPresenter elicitationPresenter = workbench.getAcpElicitationPresenter();
        if (elicitationPresenter != null && elicitationPresenter.getElicitationSink() == this) {
            elicitationPresenter.setElicitationSink(null);
        }
        activeHandle.set(null);
    }

    // ==================== Permission asks (presenter's inline sink) ====================

    /**
     * Registers this panel as the presenter's inline ask sink. Called on the
     * lazy paths: the presenter is created with the runtime, so a panel
     * constructed before any session exists registers on its first
     * {@link #openSession} (which ensures the runtime first). Idempotent.
     */
    private void registerPermissionSink() {
        JIPipeDesktopAcpPermissionPresenter presenter = workbench.getAcpPermissionPresenter();
        if (presenter != null) {
            presenter.setAskSink(this);
        }
        registerElicitationSink();
    }

    @Override
    public boolean tryPresent(JIPipeDesktopAcpPermissionPresenter.PendingAskView ask,
                              ToolCallUpdate toolCall, List<PermissionOption> options,
                              Map<String, Object> meta) {
        AcpSessionRecord record = activeRecord;
        if (record == null || ask.isFinished()) {
            return false;
        }
        // Only the session this panel currently displays asks inline; an ask
        // of any other (background) session falls back to the dialog.
        if (!Objects.equals(record.getAgentSideSessionId(), ask.sessionId())) {
            return false;
        }
        shownAskSessionId = ask.sessionId();
        chatUI.showPermissionCard(new JIPipeDesktopAcpPermissionCard(
                toolCall,
                JIPipeDesktopAcpPermissionPresenter.byKind(options),
                meta,
                option -> {
                    // Answered: the card goes away; the agent's
                    // tool_call_update row records the outcome in the
                    // transcript.
                    chatUI.clearPermissionCard();
                    shownAskSessionId = null;
                    ask.choose(option);
                },
                text -> answerWithFreeText(ask, text),
                () -> {
                    // Discard (or, with no options offered, the only action):
                    // the ask ends cancelled and the card goes away.
                    chatUI.clearPermissionCard();
                    shownAskSessionId = null;
                    ask.cancel();
                }));
        return true;
    }

    /**
     * The card's "Other" answer: the protocol's selected outcome must name
     * one of the agent's option ids, so free text cannot travel inside the
     * permission answer. The ask ends cancelled - the agent's turn continues
     * or ends on its own - and the text is sent as the user's next prompt,
     * which the agent reads as a fresh message. Queued while a turn (or an
     * open) is still in flight and delivered the moment it ends, so the busy
     * guard never silently drops it.
     *
     * @param ask  the pending ask the free text answers (ends cancelled)
     * @param text the user's own answer (non-blank, checked by the card)
     */
    private void answerWithFreeText(JIPipeDesktopAcpPermissionPresenter.PendingAskView ask, String text) {
        chatUI.clearPermissionCard();
        shownAskSessionId = null;
        ask.cancel();
        enqueueOrSendAfterTurn(text);
    }

    /**
     * Sends a message that arrived while a turn was in flight (the card's
     * free-text answer): queued by {@link #sendPrompt(AcpPromptSubmission)}
     * when busy, sent immediately otherwise.
     */
    private void enqueueOrSendAfterTurn(String text) {
        sendPrompt(text);
    }

    /**
     * Delivers the queued after-turn messages (one per ended turn). Runs on
     * the EDT from the prompt turn's completion callback; the send goes to
     * the session that is active at delivery time (a switched-away session's
     * answer follows the user).
     */
    private void deliverAfterTurn() {
        if (isBusy() || activeHandle.get() == null) {
            return;
        }
        AcpPromptSubmission submission = pendingAfterTurn.poll();
        if (submission != null) {
            sendPrompt(submission);
        }
    }

    @Override
    public void revokeAsks(String sessionId) {
        // The ask was answered cancelled behind the panel's back (session
        // close, agent death, or the bridge's timeout): drop the card.
        if (sessionId != null && sessionId.equals(shownAskSessionId)) {
            shownAskSessionId = null;
            chatUI.clearPermissionCard();
        }
    }

    // ==================== Elicitations (presenter's inline sink) ====================

    @Override
    public boolean tryPresentElicitation(JIPipeDesktopAcpElicitationPresenter.PendingElicitationView ask,
                                         CreateElicitationRequest request) {
        AcpSessionRecord record = activeRecord;
        if (record == null || ask.isFinished()) {
            return false;
        }
        // Only the session this panel currently displays asks inline; an ask
        // of any other (background) session falls back to the dialog.
        if (!Objects.equals(record.getAgentSideSessionId(), ask.sessionId())) {
            return false;
        }
        // A second question replaces the shown one: the hidden request would
        // be invisible and unanswerable, so it is answered cancelled first
        // (the agent treats it as dismissed).
        if (shownElicitationAsk != null && !shownElicitationAsk.isFinished()) {
            shownElicitationAsk.cancel();
        }
        shownElicitationAsk = ask;
        shownElicitationSessionId = ask.sessionId();
        chatUI.showElicitationCard(new JIPipeDesktopAcpElicitationCard(
                request,
                content -> {
                    // Submitted: the card goes away and the agent's turn
                    // continues with the user's answer.
                    chatUI.clearElicitationCard();
                    shownElicitationSessionId = null;
                    shownElicitationAsk = null;
                    ask.choose(content);
                },
                () -> {
                    // Declined: an explicit no, distinct from a dismissal.
                    chatUI.clearElicitationCard();
                    shownElicitationSessionId = null;
                    shownElicitationAsk = null;
                    ask.decline();
                },
                () -> {
                    // Discarded: the ask ends cancelled (no answer sent).
                    chatUI.clearElicitationCard();
                    shownElicitationSessionId = null;
                    shownElicitationAsk = null;
                    ask.cancel();
                }));
        return true;
    }

    /**
     * Appends the transcript notice for an elicitation the user answered:
     * the outcome (answered / declined / cancelled) stays visible in the
     * exported transcript even though the card itself is transient.
     */
    private void appendElicitationNotice(String text) {
        chatUI.appendUiEntry(JIPipeDesktopAcpEntryType.NOTICE, text);
    }

    @Override
    public void revokeElicitations(String sessionId) {
        // The request was answered cancelled behind the panel's back (session
        // close, agent death, or the bridge's timeout): drop the card.
        if (sessionId != null && sessionId.equals(shownElicitationSessionId)) {
            shownElicitationSessionId = null;
            shownElicitationAsk = null;
            chatUI.clearElicitationCard();
        }
    }

    /**
     * Cancels the shown pending elicitation, if any: a session switch (or the
     * session list) abandons the card, and a request nobody can see must not
     * linger until its timeout - it ends cancelled instead (the agent treats
     * it as dismissed).
     */
    private void abandonShownElicitation() {
        if (shownElicitationAsk != null && !shownElicitationAsk.isFinished()) {
            shownElicitationAsk.cancel();
        }
        shownElicitationAsk = null;
        shownElicitationSessionId = null;
        chatUI.clearElicitationCard();
    }

    /**
     * Registers this panel as the elicitation presenter's inline sink. Same
     * contract as {@link #registerPermissionSink()}: idempotent, called on
     * the lazy paths.
     */
    private void registerElicitationSink() {
        JIPipeDesktopAcpElicitationPresenter presenter = workbench.getAcpElicitationPresenter();
        if (presenter != null) {
            presenter.setElicitationSink(this);
            // Every finished request (inline card or fallback dialog) is
            // reported into the asked session's transcript: the outcome stays
            // visible in the export even though the card is transient.
            presenter.setOutcomeListener((sessionId, text) ->
                    workbench.getAcpAgentRuntime().getSessions().appendUiNotice(sessionId, text));
        }
    }

    private void initialize() {
        setLayout(new BorderLayout());

        // The single header row of both cards: back button, title block, and
        // the "More actions" menu. No capability chip: the ACP state lives
        // in the AI settings, not as a permanently visible label.
        JPanel header = new JPanel(new BorderLayout(8, 0));
        header.setOpaque(false);
        header.add(backToSessionListButton, BorderLayout.WEST);
        JPanel titleBlock = new JPanel();
        titleBlock.setOpaque(false);
        titleBlock.setLayout(new BoxLayout(titleBlock, BoxLayout.Y_AXIS));
        headerTitle.setFont(headerTitle.getFont().deriveFont(Font.BOLD));
        headerMeta.setForeground(UIManager.getColor("Label.disabledForeground"));
        titleBlock.add(headerTitle);
        titleBlock.add(headerMeta);
        header.add(titleBlock, BorderLayout.CENTER);
        // The bottom border separates the header row from the card below it
        // (the session list read as one block with the header before it).
        header.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(0, 0, 1, 0, ThemeUtils.getCurrentStyle().getBorderColor()),
                UIUtils.createEmptyBorder(6)));
        // The header's action buttons: the session list card keeps the former
        // settings gear and "New" button; the chat card uses a single "More
        // actions" menu instead. showCard toggles which set is visible.
        this.headerSettingsButton = UIUtils.createIconOnlyButton("Open AI settings",
                JIPipe.RESOURCES.getIcon16("actions/configure.png"), () ->
                        getDesktopProjectWorkbench().openSettingsSection(
                                SettingsScope.APPLICATION, "org.hkijena.jipipe:ai-store"));
        this.headerNewButton = UIUtils.createButton("New",
                JIPipe.RESOURCES.getIcon16("actions/document-new.png"), null);
        this.headerNewButton.setToolTipText("Start a new AI session");
        UIUtils.addReloadablePopupMenuToButton(this.headerNewButton, new JPopupMenu(),
                this::populateNewSessionMenu);
        this.headerMenuButton = UIUtils.createIconOnlyButton("More actions",
                JIPipe.RESOURCES.getIcon16("actions/hamburger-menu.png"), null);
        UIUtils.addReloadablePopupMenuToButton(headerMenuButton, new JPopupMenu(),
                this::reloadHeaderMenu);
        JPanel headerActions = new JPanel(new FlowLayout(FlowLayout.RIGHT, 4, 0));
        headerActions.setOpaque(false);
        headerActions.add(headerSettingsButton);
        headerActions.add(headerNewButton);
        headerActions.add(headerMenuButton);
        header.add(headerActions, BorderLayout.EAST);
        add(header, BorderLayout.NORTH);

        // Session list card
        sessionListPanel.setSessionSelectedCallback(this::openSession);
        sessionListPanel.setExportHandler(this::exportTranscript);
        sessionListPanel.setDeleteHandler(this::deleteSession);
        cardPanel.add(sessionListPanel, CARD_LIST);

        // Chat card (the header row above is shared; no second chat header)
        JPanel chatCard = new JPanel(new BorderLayout(8, 8));
        chatCard.setOpaque(false);
        chatCard.setBorder(UIUtils.createEmptyBorder(6));
        chatUI.setSendCallback(this::sendPrompt);
        chatUI.setCancelCallback(v -> cancelPrompt());
        chatCard.add(chatUI, BorderLayout.CENTER);
        cardPanel.add(chatCard, CARD_CHAT);
        add(cardPanel, BorderLayout.CENTER);

        // Start on the session list, with the project's sessions loaded.
        sessionListPanel.refresh();
        showCard(CARD_LIST);
        adoptCurrentSession(); // a panel created after a session exists shows the conversation, not the list
    }

    /**
     * @param record the session record
     * @return the record's last USAGE entry, or null when none was recorded
     */
    private static AcpTranscriptEntry lastUsageEntry(AcpSessionRecord record) {
        AcpTranscriptEntry lastUsage = null;
        synchronized (record) {
            for (AcpTranscriptEntry entry : record.getTranscript()) {
                if (entry.type() == AcpTranscriptEntryType.USAGE) {
                    lastUsage = entry;
                }
            }
        }
        return lastUsage;
    }

    /**
     * The formatted context usage of the record's last USAGE entry, or an
     * empty string when none was recorded.
     */
    private static String lastUsageText(AcpSessionRecord record) {
        AcpTranscriptEntry lastUsage = lastUsageEntry(record);
        if (lastUsage == null) {
            return "";
        }
        return JIPipeDesktopChatUsage.format(usedOf(lastUsage), sizeOf(lastUsage));
    }

    /**
     * The "used tokens" field of a USAGE entry, null-safe.
     */
    private static Long usedOf(AcpTranscriptEntry entry) {
        try {
            return entry.usageUsed() != null ? Long.parseLong(entry.usageUsed()) : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /**
     * The "context window size" field of a USAGE entry, null-safe.
     */
    private static Long sizeOf(AcpTranscriptEntry entry) {
        try {
            return entry.usageSize() != null ? Long.parseLong(entry.usageSize()) : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /**
     * @param used the used tokens, may be null
     * @param size the context window size, may be null
     * @return the used fraction (0..1), or -1 when unknown
     */
    private static double usageFraction(Long used, Long size) {
        if (used == null || size == null || size <= 0) {
            return -1.0;
        }
        return Math.min(1.0, used / (double) size);
    }

    private void showSessionList() {
        activeRecord = null;
        activeHandle.set(null);
        shownAskSessionId = null;
        chatUI.clearPermissionCard();
        abandonShownElicitation();
        // The chat input is hidden on the list card; reset the per-session
        // prompt flag so reopening a session starts from a clean busy state.
        // (A turn in flight on the previous handle finishes in the
        // background; its finally block only clears the flag when that handle
        // is still the active one, which it no longer is.)
        promptInFlight.set(false);
        chatUI.setBusySupplier(this::isBusy);
        openGeneration.incrementAndGet();
        backToSessionListButton.setVisible(false);
        headerTitle.setText("AI sessions");
        int count = getProject().getAiSessions() != null ? getProject().getAiSessions().size() : 0;
        headerMeta.setText(count + (count == 1 ? " session" : " sessions"));
        chatUI.setSessionControls(null);
        sessionListPanel.refresh();
        showCard(CARD_LIST);
    }

    /**
     * @return the working directory for a new session: the workbench's shared
     *         ACP runtime resolves it from the project (the project folder,
     *         the user-visible work directory, else the project's temporary
     *         base directory; see {@link AcpAgentContextDirectories}).
     *         Never null.
     */
    private Path cwd() {
        return ensureRuntime().cwd();
    }

    private AcpAgentRuntime ensureRuntime() {
        return workbench.getAcpAgentRuntime();
    }

    /**
     * Resolves the launch config of a session record's agent: the record's
     * launch config id through the runtime's cache. A blank id or a
     * resolution failure yields null, and the caller maps that to the GENERIC
     * conventions ({@link AcpAgentConventions#forLaunchConfig} accepts a
     * null config). The record's own id is used here, not
     * {@link #agentNameOf(AcpSessionRecord)} (which reads the cached catalog
     * only for display names), so the notice names the files of the agent
     * the record actually launched.
     *
     * @param record the record to resolve
     * @return the launch config, or null when the id is blank or unresolvable
     */
    private AcpLaunchConfig resolveConfigFor(AcpSessionRecord record) {
        String id = record.getLaunchConfigId();
        if (id == null || id.isBlank()) {
            return null;
        }
        try {
            return ensureRuntime().resolveConfig(id);
        } catch (RuntimeException e) {
            log.debug("Resolving the launch config for the context-files notice failed: {}", e.toString(), e);
            return null;
        }
    }

    /**
     * Runs one blocking session call (a mode or model switch) as a job on the
     * runtime's dedicated ACP executor (never the EDT).
     *
     * @param blockingCall the call
     */
    private void runOffEDT(Runnable blockingCall) {
        AcpAgentRuntime rt = ensureRuntime();
        JIPipeRunnable runnable = new JIPipeRunnable() {
            private final UUID uuid = UUID.randomUUID();
            private JIPipeProgressInfo progressInfo = new JIPipeProgressInfo();

            @Override
            public UUID getRunUUID() {
                return uuid;
            }

            @Override
            public JIPipeProgressInfo getProgressInfo() {
                return progressInfo;
            }

            @Override
            public String getTaskLabel() {
                return "Applying the session setting";
            }

            @Override
            public void setProgressInfo(JIPipeProgressInfo progressInfo) {
                this.progressInfo = progressInfo;
            }

            @Override
            public void run() {
                blockingCall.run();
            }
        };
        rt.getExecutor().enqueue(runnable);
    }

    /**
     * The blocking open (restore ladder) of a record, on a background job.
     * The result badges the active session title; a failed open (e.g. the
     * agent could not start) shows an error line in the chat instead of
     * failing silently.
     */
    private void startOpenJob(AcpSessionRecord record, int generation) {
        AcpAgentRuntime rt = ensureRuntime();
        JIPipeRunnable runnable = new JIPipeRunnable() {
            private final UUID uuid = UUID.randomUUID();
            private JIPipeProgressInfo progressInfo = new JIPipeProgressInfo();

            @Override
            public UUID getRunUUID() {
                return uuid;
            }

            @Override
            public JIPipeProgressInfo getProgressInfo() {
                return progressInfo;
            }

            @Override
            public String getTaskLabel() {
                return "Opening AI session";
            }

            @Override
            public void setProgressInfo(JIPipeProgressInfo progressInfo) {
                this.progressInfo = progressInfo;
            }

            @Override
            public void run() {
                try {
                    AcpSessionManager.AcpSession handle = rt.getSessions().open(record);
                    if (openGeneration.get() != generation) {
                        // The user switched to (or started) another session
                        // while this open was in flight: do not adopt this
                        // handle. Close it so it does not linger; the
                        // manager's open() may have already closed it if the
                        // newer open reused the same record (close is
                        // idempotent).
                        handle.close();
                        return;
                    }
                    activeHandle.set(handle);
                    SwingUtilities.invokeLater(() -> {
                        // The open succeeded: its login retry budget is spent
                        // cleanly (EDT-only field).
                        authRetryUsed = false;
                        updateActiveTitle(record, handle.getRestoreResult());
                        chatUI.setSessionControls(handle);
                        // The context-files notice renders only now, after a
                        // successful open: the claim that the provisioner
                        // wrote the agent's instruction file and skills is
                        // true only here (a failed open throws before
                        // provisioning or without a server-side session).
                        // The transcript is still empty for a fresh session;
                        // a restored session carries content, so shouldShow
                        // is false there and the notice never repeats.
                        if (AcpContextFilesNotice.shouldShow(record)) {
                            chatUI.appendUiEntry(JIPipeDesktopAcpEntryType.NOTICE,
                                    AcpContextFilesNotice.text(
                                            AcpAgentConventions.forLaunchConfig(resolveConfigFor(record)),
                                            AcpAgentContextProvisioner.SKILL_IDS.size()));
                        }
                    });
                } catch (RuntimeException e) {
                    if (openGeneration.get() != generation) {
                        return;
                    }
                    if (e instanceof AcpAuthenticationRequiredException authException) {
                        // The agent demands a login. The dialog (and the one
                        // automatic retry) is EDT work; the config and the
                        // live connection are resolved here, off the EDT.
                        handleAuthenticationRequired(record, generation, authException);
                        return;
                    }
                    progressInfo.log("Opening the AI session failed: " + e.getMessage());
                    SwingUtilities.invokeLater(() -> chatUI.appendUiEntry(
                            JIPipeDesktopAcpEntryType.ERROR,
                            "Could not open the AI session: " + e.getMessage()));
                } finally {
                    // Release this open's hold on the busy state (exactly
                    // once, on every path), and re-arm the chat UI so it
                    // re-evaluates isBusy() (e.g. re-enables the input once
                    // no opens are in flight).
                    openCount.decrementAndGet();
                    SwingUtilities.invokeLater(() -> chatUI.setBusySupplier(JIPipeDesktopAIAssistantPanel.this::isBusy));
                }
            }
        };
        rt.getExecutor().enqueue(runnable);
    }

    /**
     * The agent answered the open with authentication required. Resolves the
     * launch config and the live connection off the EDT (this runs on the
     * open job's worker thread), then shows the modal login dialog on the EDT.
     * On success exactly one fresh open job is enqueued (the automatic
     * retry); a SECOND auth failure (the flag spent) and a cancelled dialog
     * append the error notice instead of looping the dialog.
     * <p>
     * Threading ruling: no worker thread ever blocks on the dialog - the open
     * job ends with the typed exception, and everything from the dialog on
     * runs on the EDT or in fresh jobs.
     *
     * @param record     the record whose open demanded the login
     * @param generation the open's generation (the retry must not fight a
     *                   session switch that happened meanwhile)
     * @param e          the typed exception (carries the advertised methods)
     */
    private void handleAuthenticationRequired(AcpSessionRecord record, int generation,
                                              AcpAuthenticationRequiredException e) {
        AcpAgentRuntime rt = ensureRuntime();
        AcpLaunchConfig config = rt.resolveConfig(record.getLaunchConfigId());
        AcpConnection connection = config == null ? null : rt.getConnections().connectionFor(config);
        SwingUtilities.invokeLater(() -> {
            if (openGeneration.get() != generation) {
                // The user switched away while the hop was queued: the dialog
                // would ask for a session that is no longer shown.
                return;
            }
            if (authRetryUsed || connection == null || config == null) {
                chatUI.appendUiEntry(JIPipeDesktopAcpEntryType.ERROR,
                        "Could not open the AI session: " + e.getMessage()
                                + " Log in to the agent (for example with its own login command) "
                                + "and open the session again.");
                return;
            }
            authRetryUsed = true;
            boolean loginOk = JIPipeDesktopAcpAuthDialog.showLogin(
                    getDesktopProjectWorkbench().getWindow(),
                    connection,
                    rt.getConnections(),
                    config,
                    e.getMethods());
            if (!loginOk) {
                chatUI.appendUiEntry(JIPipeDesktopAcpEntryType.NOTICE,
                        "Could not open the AI session: " + e.getMessage()
                                + " Open the session again to log in.");
                return;
            }
            retryOpenAfterLogin(record);
        });
    }

    /**
     * Enqueues the one automatic open retry after a successful login. Must be
     * called on the EDT; the retry runs on the runtime executor like every
     * open (the fresh open creates a fresh connection where the terminal
     * login evicted the old one, and re-initializes it).
     *
     * @param record the record to open again
     */
    private void retryOpenAfterLogin(AcpSessionRecord record) {
        openCount.incrementAndGet();
        chatUI.setBusySupplier(this::isBusy);
        int generation = openGeneration.incrementAndGet();
        startOpenJob(record, generation);
    }

    private void updateActiveTitle(AcpSessionRecord record, AcpRestoreResult restore) {
        String base = record.getTitle() != null && !record.getTitle().isBlank()
                ? record.getTitle()
                : record.getId();
        String badge = restore == null ? "" : "  [" + badgeLabel(restore) + "]";
        headerTitle.setText(base);
        headerMeta.setText(agentNameOf(record) + badge);
        // The chat card has no header row of its own; the fields stay for the
        // future in-chat title editing.
        activeSessionTitle.setText(base);
        activeSessionMeta.setText(agentNameOf(record) + badge);
        // Feature #1416: remember what the header shows, so onAcpMetadataChange
        // can detect a title that changed without an open/restore (the first-
        // prompt derivation, or the agent-side adoption after a turn).
        lastShownTitle = record.getTitle();
    }

    /**
     * The display name of the agent the record runs on (resolved from the
     * runtime's cached catalog).
     */
    private String agentNameOf(AcpSessionRecord record) {
        List<org.hkijena.jipipe.api.acp.AcpAgentCatalogEntry> cachedEntries =
                org.hkijena.jipipe.api.acp.AcpAgentCatalog.loadCached(
                        ensureRuntime().getUserDir().resolve("ai/acp-registry.json"));
        return JIPipeDesktopAcpSessionListPanel.agentDisplayName(cachedEntries, record.getLaunchConfigId());
    }

    /**
     * The human-readable label of a restore rung (the AcpRestoreResult's
     * badge keys are i18n placeholders not registered with any resource
     * bundle, so the panel renders the rung directly).
     */
    private static String badgeLabel(AcpRestoreResult restore) {
        return switch (restore.mode()) {
            case AcpRestoreResult.MODE_NATIVE -> "restored";
            case AcpRestoreResult.MODE_REINJECT -> "history re-injected";
            default -> "new session";
        };
    }

    /**
     * The record's transcript as chat log display entries. Replayed through a
     * throwaway log so the streaming merge (same message id + mergeable type
     * appends to the last entry) is applied: a reloaded session shows one
     * merged agent row, exactly as the live stream rendered it, not one row
     * per chunk.
     * <p>
     * The transcript list is SNAPSHOT under the record lock first: a session
     * that is mid-turn keeps its handle alive (the switch design), so the
     * manager can be appending to the live list on the SDK delivery thread
     * while this runs on the EDT. Iterating the list without the snapshot
     * would throw ConcurrentModificationException mid-openSession, and the
     * chat card would be shown with no entries while {@code openCount} stayed
     * incremented (the open job's finally-decrement then runs after the
     * failure, but the render never happens). The list returned by
     * {@link AcpSessionRecord#getTranscript()} is never null (the record
     * normalizes it).
     */
    private static List<JIPipeDesktopAcpChatLogEntry> transcriptEntries(AcpSessionRecord record) {
        List<AcpTranscriptEntry> snapshot;
        synchronized (record) {
            snapshot = new ArrayList<>(record.getTranscript());
        }
        if (snapshot.isEmpty()) {
            return List.of();
        }
        org.hkijena.jipipe.desktop.app.chat.api.JIPipeDesktopAcpChatLog mergeLog =
                new org.hkijena.jipipe.desktop.app.chat.api.JIPipeDesktopAcpChatLog();
        for (AcpTranscriptEntry entry : snapshot) {
            mergeLog.appendStreaming(entry);
        }
        return new ArrayList<>(mergeLog.getEntries());
    }

    /**
     * Shows a component in a modal dialog centered on the workbench's window.
     * The dialog is sized like every other app dialog (a sensible fixed size,
     * capped at a proportion of the window), never from measured content: the
     * scroll pane absorbs overflow (see the AGENTS.md dialog sizing rule).
     */
    private void showComponentInDialog(JComponent component) {
        Window window = getDesktopProjectWorkbench().getWindow();
        Frame frame = window instanceof Frame frameWindow ? frameWindow : null;
        JDialog dialog = new JDialog(frame, "Choose an agent", true);
        if (component instanceof JIPipeDesktopAgentPickerPanel picker) {
            picker.setHostDialog(dialog);
        }
        Dimension size = new Dimension(640, 560);
        JScrollPane scroll = new JScrollPane(component,
                JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED, JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
        scroll.setBorder(BorderFactory.createEmptyBorder());
        dialog.getContentPane().add(scroll, BorderLayout.CENTER);
        dialog.setSize(size);
        dialog.setLocationRelativeTo(getDesktopProjectWorkbench().getWindow());
        UIUtils.addEscapeListener(dialog);
        // The picker is opened repeatedly (one dialog per "New session");
        // dispose on close so hidden dialogs do not accumulate. The dispose is
        // deferred to the next EDT event: the window close button of a modal
        // dialog is dispatched by its own modal pump, and disposing there
        // corrupts the parent modal dialog's stacking (#1399).
        UIUtils.installDeferredDisposeOnClose(dialog);
        dialog.setVisible(true);
    }
}
