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

package org.hkijena.jipipe.desktop.app.chat.ui;

import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.api.acp.AcpSessionManager;
import org.hkijena.jipipe.api.acp.AcpSessionRecord;
import org.hkijena.jipipe.api.acp.AcpTranscriptEntry;
import org.hkijena.jipipe.api.acp.AcpTranscriptExport;
import com.agentclientprotocol.sdk.spec.AcpSchema;
import org.hkijena.jipipe.desktop.app.JIPipeDesktopWorkbench;
import org.hkijena.jipipe.desktop.app.JIPipeDesktopWorkbenchPanel;
import org.hkijena.jipipe.desktop.app.chat.api.ChatContextTracker;
import org.hkijena.jipipe.desktop.app.chat.api.JIPipeDesktopAcpChatLog;
import org.hkijena.jipipe.desktop.app.chat.api.AcpChatContext;
import org.hkijena.jipipe.desktop.app.chat.api.JIPipeDesktopAcpChatLogEntry;
import org.hkijena.jipipe.desktop.app.chat.api.JIPipeDesktopAcpEntryType;
import org.hkijena.jipipe.desktop.app.shortcuts.JIPipeDesktopShortcutDispatcher;
import org.hkijena.jipipe.desktop.app.shortcuts.ShortcutScope;
import org.hkijena.jipipe.api.shortcuts.JIPipeShortcutActions;
import org.hkijena.jipipe.api.shortcuts.JIPipeShortcutRegistry;
import org.hkijena.jipipe.api.shortcuts.JIPipeShortcutSettings;
import org.hkijena.jipipe.utils.PathUtils;
import org.hkijena.jipipe.utils.ThemeUtils;
import org.hkijena.jipipe.utils.UIUtils;

import org.hkijena.jipipe.api.acp.AcpAttachment;
import org.hkijena.jipipe.api.acp.AcpPromptSubmission;
import org.hkijena.jipipe.api.acp.AcpPromptComposer;
import org.hkijena.jipipe.desktop.JIPipeDesktop;
import org.hkijena.jipipe.plugins.settings.application.JIPipeFileChooserApplicationSettings;
import org.hkijena.jipipe.utils.ui.CircularProgressIcon;
import org.hkijena.jipipe.plugins.parameters.library.markup.HTMLText;

import javax.swing.*;
import java.awt.datatransfer.DataFlavor;
import java.awt.datatransfer.Transferable;
import java.awt.dnd.DnDConstants;
import java.awt.dnd.DropTarget;
import java.awt.dnd.DropTargetAdapter;
import java.awt.dnd.DropTargetDropEvent;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.awt.*;
import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;

/**
 * The top-level ACP chat component: the chat log on top, a plain-text input
 * box and a send/stop toolbar at the bottom.
 * <p>
 * The component is transport-agnostic: it takes an injectable
 * {@link #setSendCallback(Consumer) send callback} (Task 12 wires
 * {@code handle::sendPrompt}) and a {@link #setBusySupplier(Supplier)
 * busy-state supplier} (the input is disabled and the stop button shown while
 * a prompt runs). Engine-callable hooks stay {@code Consumer}/{@code Supplier}
 * (no engine-to-Swing calls). The donated component's structured-input model
 * (attachments, message events, input renderers) is not ported: an ACP prompt
 * is plain text.
 */
public class JIPipeDesktopAcpChatUI extends JIPipeDesktopWorkbenchPanel {

    private final JIPipeDesktopAcpChatLogUI chatLogUI;
    /** The prompt composer: text with inline attachment entities, history. */
    private final AcpChatComposer composer = new AcpChatComposer();
    private final JButton sendButton;
    private final JButton stopButton;
    private final JToolBar chatToolBar;
    private final JPanel permissionCardSlot = new JPanel(new BorderLayout());
    /** The input row: attach and commands on the left, mode/model/agent and send on the right. */
    private final JPanel sessionControlsPanel = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
    /** The attach (+) action: picks files whose paths become inline entities. */
    private final JButton attachButton;
    /** The commands action: a popup with the agent's slash commands. */
    private final JButton commandsButton;
    /**
     * The export action: a popup offering the transcript as JSON or
     * Markdown. Hidden while no session record is shown (the export always
     * needs the record).
     */
    private final JButton exportButton;
    /** The mode control (OpenChamber-style flat button with a popup menu). */
    private final JButton modeButton = new JButton();
    /** The model control (the agent's model picker). */
    private final JButton modelButton = new JButton();
    /** The agent hand-over control (shows the current agent, opens the picker). */
    private final JButton agentButton = new JButton();
    private final JLabel usageLabel = new JLabel("");
    /** The context-usage ring (the fill is the used fraction). */
    private final CircularProgressIcon usageIcon = new CircularProgressIcon(16);
    /** The session the controls currently drive, or null. */
    private AcpSessionManager.AcpSession sessionControlsHandle;
    /**
     * The display name of the agent the displayed session runs on (pushed
     * by the owning panel, which resolves it from the agent catalog - the
     * session handle only carries a launch config id, not a name), or null
     * when unknown. Feeds the working row's label; the busy state also
     * covers session OPENING, where the name arrives after the supplier
     * was set, so a name change re-pushes the working label.
     */
    private String agentName;
    /** Runs a blocking session call off the EDT (set by the owning panel). */
    private Consumer<Runnable> offEDTRunner;
    /** The agent hand-over action (set by the owning panel; opens the picker). */
    private Runnable handOverCallback;
    /** Builds the "chat sees what user sees" context (set by the owning panel). */
    private Supplier<AcpChatContext> contextProvider;

    /**
     * Tracks whether the session context changed since it last rode along
     * with a prompt (the context resource link is only attached on change).
     */
    private final ChatContextTracker contextTracker = new ChatContextTracker();

    /**
     * The file name of the session context file inside the context
     * directory.
     */
    private static final String CONTEXT_FILE_NAME = "session-context.md";
    /** The shortcut scope of the chat input (history keys); registered while shown. */
    private ShortcutScope shortcutScope;
    /** Guards the scope's register/unregister across add/remove notify cycles. */
    private boolean scopeRegistered;

    private Consumer<AcpPromptSubmission> sendCallback;
    private Consumer<Void> cancelCallback;
    private Supplier<Boolean> busySupplier = () -> false;
    /**
     * The active session record's supplier (set by the owning panel, which
     * owns the record): the export action reads the record through it. Null
     * or a null record hides the export button.
     */
    private Supplier<AcpSessionRecord> activeRecordSupplier;

    /**
     * Creates the chat UI.
     *
     * @param desktopWorkbench the hosting workbench
     */
    public JIPipeDesktopAcpChatUI(JIPipeDesktopWorkbench desktopWorkbench) {
        super(desktopWorkbench);
        this.chatLogUI = new JIPipeDesktopAcpChatLogUI(desktopWorkbench);
        this.sendButton = UIUtils.createIconOnlyButton("Send",
                JIPipe.RESOURCES.getIcon16("actions/document-send.png"), this::sendChatInput);
        this.stopButton = UIUtils.createIconOnlyButton("Stop",
                JIPipe.RESOURCES.getIcon16("actions/media-playback-stop.png"), this::stopRequested);
        this.stopButton.setVisible(false);
        this.attachButton = UIUtils.createIconOnlyButton("Add context",
                JIPipe.RESOURCES.getIcon16("actions/mail-attachment.png"), this::showAttachMenu);
        UIUtils.makeButtonBorderlessWithoutMargin(attachButton);
        this.commandsButton = UIUtils.createIconOnlyButton("Commands",
                JIPipe.RESOURCES.getIcon16("actions/terminal.png"), this::showCommandsMenu);
        UIUtils.makeButtonBorderlessWithoutMargin(commandsButton);
        this.exportButton = UIUtils.createIconOnlyButton("Export transcript",
                JIPipe.RESOURCES.getIcon16("actions/document-save.png"), this::showExportMenu);
        UIUtils.makeButtonBorderlessWithoutMargin(exportButton);
        this.exportButton.setVisible(false);
        this.chatToolBar = new JToolBar();
        initialize();
    }

    /**
     * Shows the inline permission card (the pending ask) between the
     * transcript and the input. Any previously shown card is replaced.
     * Must be called on the EDT.
     *
     * @param card the card component (built by the assistant panel)
     */
    public void showPermissionCard(JComponent card) {
        permissionCardSlot.removeAll();
        permissionCardSlot.add(card, BorderLayout.CENTER);
        permissionCardSlot.setVisible(true);
        permissionCardSlot.revalidate();
        permissionCardSlot.repaint();
    }

    /**
     * Removes the inline permission card (answered, cancelled, or the
     * session was switched). Must be called on the EDT.
     */
    public void clearPermissionCard() {
        permissionCardSlot.removeAll();
        permissionCardSlot.setVisible(false);
        permissionCardSlot.revalidate();
        permissionCardSlot.repaint();
    }

    /**
     * @return true while a permission card is shown
     */
    public boolean isPermissionCardShown() {
        return permissionCardSlot.isVisible() && permissionCardSlot.getComponentCount() > 0;
    }

    private void initialize() {
        setLayout(new BorderLayout(8, 8));

        // The log with an optional inline permission card between the
        // transcript and the input: the pending ask is the last thing in the
        // conversation (RooCode-style in-chat permission), not a floating
        // dialog.
        JPanel logArea = new JPanel(new BorderLayout());
        logArea.setOpaque(false);
        logArea.add(chatLogUI, BorderLayout.CENTER);
        // The slot aligns the card with the chat box below it (the same 8 px
        // side inset), separates it from the transcript by 8 px on top, and
        // leaves the bottom to the chat box's own outer border.
        permissionCardSlot.setBorder(BorderFactory.createEmptyBorder(8, 8, 0, 8));
        permissionCardSlot.setOpaque(false);
        permissionCardSlot.setVisible(false);
        logArea.add(permissionCardSlot, BorderLayout.SOUTH);
        add(logArea, BorderLayout.CENTER);

        JPanel chatPanel = new JPanel(new BorderLayout(8, 8));
        chatPanel.setBorder(BorderFactory.createCompoundBorder(
                UIUtils.createEmptyBorder(8), UIUtils.createControlBorder()));
        chatPanel.setBackground(ThemeUtils.getCurrentStyle().getPanelBackground());

        composer.setBorder(UIUtils.createEmptyBorder(4));
        JScrollPane composerScrollPane = new JScrollPane(composer);
        composerScrollPane.setHorizontalScrollBarPolicy(JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
        composerScrollPane.setPreferredSize(new Dimension(Short.MAX_VALUE, 80));
        composerScrollPane.setMaximumSize(new Dimension(Short.MAX_VALUE, 150));
        composerScrollPane.setBorder(null);
        chatPanel.add(composerScrollPane, BorderLayout.CENTER);

        // Ctrl+Enter to send.
        composer.registerKeyboardAction(e -> sendChatInput(),
                KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, InputEvent.CTRL_DOWN_MASK),
                JComponent.WHEN_FOCUSED);

        chatToolBar.setFloatable(false);
        chatToolBar.setBorder(BorderFactory.createMatteBorder(1, 0, 0, 0,
                ThemeUtils.getCurrentStyle().getBorderColor()));
        // The session controls live on the left side of the toolbar: the
        // commands, attach, mode and model selectors plus the usage label.
        sessionControlsPanel.setOpaque(false);
        UIUtils.makeButtonFlat(modeButton);
        modeButton.setIcon(JIPipe.RESOURCES.getIcon16("actions/dialog-layers.png"));
        modeButton.setVisible(false);
        modeButton.addActionListener(e -> showModeMenu());
        UIUtils.makeButtonFlat(modelButton);
        modelButton.setIcon(JIPipe.RESOURCES.getIcon16("actions/ai.png"));
        modelButton.setVisible(false);
        modelButton.addActionListener(e -> showModelMenu());
        UIUtils.makeButtonFlat(agentButton);
        agentButton.setIcon(JIPipe.RESOURCES.getIcon16("actions/comments.png"));
        agentButton.setVisible(false);
        agentButton.addActionListener(e -> {
            if (handOverCallback != null) {
                handOverCallback.run();
            }
        });
        usageLabel.setForeground(UIManager.getColor("Label.disabledForeground"));
        usageLabel.setIcon(usageIcon);
        usageLabel.setVisible(false);
        sessionControlsPanel.add(attachButton);
        sessionControlsPanel.add(commandsButton);
        sessionControlsPanel.add(exportButton);
        sessionControlsPanel.add(Box.createHorizontalStrut(4));
        sessionControlsPanel.add(modeButton);
        sessionControlsPanel.add(modelButton);
        sessionControlsPanel.add(agentButton);
        sessionControlsPanel.add(usageLabel);
        sessionControlsPanel.setVisible(true);
        chatToolBar.add(sessionControlsPanel);
        chatToolBar.add(Box.createHorizontalGlue());
        UIUtils.makeButtonFlat25x25(stopButton);
        chatToolBar.add(stopButton);
        UIUtils.makeButtonFlat25x25(sendButton);
        chatToolBar.add(sendButton);
        chatPanel.add(chatToolBar, BorderLayout.SOUTH);

        add(chatPanel, BorderLayout.SOUTH);

        installAttachmentDragAndDrop();
    }

    /**
     * The commands popup: one item per slash command the agent advertised
     * through the protocol's {@code available_commands_update} (read live
     * from the session handle - the list can arrive after the session
     * opened, and each update replaces the previous one). Picking one
     * inserts it into the composer (the agent parses the command from the
     * prompt's first token). An agent that advertised nothing shows a
     * disabled note instead of another agent's commands.
     */
    private void showCommandsMenu() {
        AcpSessionManager.AcpSession handle = sessionControlsHandle;
        if (handle == null) {
            return;
        }
        JPopupMenu menu = new JPopupMenu();
        List<AcpSchema.AvailableCommand> commands = handle.getCommands();
        if (commands.isEmpty()) {
            javax.swing.JMenuItem item = new javax.swing.JMenuItem("The agent offers no commands");
            item.setEnabled(false);
            menu.add(item);
        } else {
            for (AcpSchema.AvailableCommand command : commands) {
                String label = "/" + command.name()
                        + (command.description() == null || command.description().isBlank()
                        ? "" : "  -  " + command.description());
                javax.swing.JMenuItem item = new javax.swing.JMenuItem(label,
                        JIPipe.RESOURCES.getIcon16("actions/terminal.png"));
                if (command.input() != null && command.input().hint() != null) {
                    item.setToolTipText(command.input().hint());
                }
                item.addActionListener(e -> insertCommand("/" + command.name()));
                menu.add(item);
            }
        }
        menu.show(commandsButton, 0, commandsButton.getHeight());
    }

    /**
     * Inserts a slash command into the composer: replaces the content when
     * it is empty or already a command, appends on a new line otherwise
     * (a command must be the prompt's first token).
     *
     * @param command the command (e.g. "/help")
     */
    private void insertCommand(String command) {
        String current = composer.getTranscriptText();
        if (current.isBlank() || AcpPromptComposer.isCommand(current)) {
            composer.setFromPlaceholders(command + " ");
        } else {
            composer.setFromPlaceholders(current.stripTrailing() + "\n" + command + " ");
        }
        composer.requestFocusInWindow();
    }

    /**
     * The attach dropdown: files, directories, or the current selection (the
     * selection attachment is built by the owning editor's context provider).
     * Each becomes an inline entity in the composer.
     */
    private void showAttachMenu() {
        JPopupMenu menu = new JPopupMenu();
        javax.swing.JMenuItem files = new javax.swing.JMenuItem("Files...",
                JIPipe.RESOURCES.getIcon16("actions/file.png"));
        files.addActionListener(e -> chooseAttachPaths(false, "Attach files",
                AcpAttachment::file));
        menu.add(files);
        javax.swing.JMenuItem directories = new javax.swing.JMenuItem("Directories...",
                JIPipe.RESOURCES.getIcon16("actions/folder-open.png"));
        directories.addActionListener(e -> chooseAttachPaths(true, "Attach directories",
                AcpAttachment::directory));
        menu.add(directories);
        javax.swing.JMenuItem selection = new javax.swing.JMenuItem("Current selection",
                JIPipe.RESOURCES.getIcon16("actions/arrow-pointer.png"));
        selection.addActionListener(e -> attachCurrentSelection());
        menu.add(selection);
        menu.show(attachButton, 0, attachButton.getHeight());
    }

    /**
     * Opens files or directories through the project's file chooser
     * (JIPipeDesktop's wrappers: native/safe chooser settings, fallback,
     * last-directory memory) and inserts each as an inline entity.
     */
    private void chooseAttachPaths(boolean directories, String title,
                                   java.util.function.Function<Path, AcpAttachment> factory) {
        List<Path> paths = directories
                ? JIPipeDesktop.openDirectories(this, getWorkbench(),
                JIPipeFileChooserApplicationSettings.LastDirectoryKey.Data, title,
                new HTMLText("The paths are referenced in the prompt."))
                : JIPipeDesktop.openFiles(this, getWorkbench(),
                JIPipeFileChooserApplicationSettings.LastDirectoryKey.Data, title,
                new HTMLText("The paths are referenced in the prompt."));
        if (paths == null || paths.isEmpty()) {
            return;
        }
        for (Path path : paths) {
            composer.insertAttachment(factory.apply(path));
        }
    }

    /** Attaches the current selection (built by the context provider). */
    private void attachCurrentSelection() {
        if (contextProvider == null) {
            return;
        }
        AcpChatContext context = contextProvider.get();
        if (context != null && context.selectionAttachment() != null) {
            composer.insertAttachment(context.selectionAttachment());
        }
    }

    /**
     * The export dropdown: the shown session's transcript as JSON or as
     * Markdown. Each entry opens a save dialog (JIPipeDesktop's save
     * wrapper: chooser settings, fallback, last-directory memory) and
     * writes the rendered document as UTF-8.
     */
    private void showExportMenu() {
        AcpSessionRecord record = activeRecordSupplier == null ? null : activeRecordSupplier.get();
        if (record == null) {
            return;
        }
        JPopupMenu menu = new JPopupMenu();
        javax.swing.JMenuItem json = new javax.swing.JMenuItem("Export as JSON",
                JIPipe.RESOURCES.getIcon16("actions/code.png"));
        json.addActionListener(e -> exportTranscript(record, true));
        menu.add(json);
        javax.swing.JMenuItem markdown = new javax.swing.JMenuItem("Export as Markdown",
                JIPipe.RESOURCES.getIcon16("actions/document-save-as.png"));
        markdown.addActionListener(e -> exportTranscript(record, false));
        menu.add(markdown);
        menu.show(exportButton, 0, exportButton.getHeight());
    }

    /**
     * Renders and saves the transcript of the given record: the content is
     * rendered first (a render failure shows the error without opening a
     * dialog), then the save dialog asks for the target, then the file is
     * written as UTF-8. A write failure shows an error dialog.
     *
     * @param record the session record to export
     * @param asJson true for the JSON document, false for Markdown
     */
    private void exportTranscript(AcpSessionRecord record, boolean asJson) {
        String content;
        try {
            content = asJson ? AcpTranscriptExport.toJson(record) : AcpTranscriptExport.toUserMarkdown(record);
        } catch (Exception e) {
            UIUtils.showErrorDialog(getDesktopWorkbench(), this, e);
            return;
        }
        String extension = asJson ? "json" : "md";
        Path target = JIPipeDesktop.saveFile(this, getWorkbench(),
                JIPipeFileChooserApplicationSettings.LastDirectoryKey.Data,
                "Export transcript",
                new HTMLText("Exports the transcript of the session shown in the chat."),
                AcpTranscriptExport.suggestFileName(record, extension),
                asJson ? PathUtils.EXTENSION_FILTER_JSON : PathUtils.EXTENSION_FILTER_MD);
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
     * Accepts dropped files and folders anywhere on the chat (the transcript
     * and the input): each becomes an inline entity in the composer. The
     * user then says what to do with them ("Analyze those files").
     */
    private void installAttachmentDragAndDrop() {
        DropTargetAdapter listener = new DropTargetAdapter() {
            @Override
            public void drop(DropTargetDropEvent event) {
                event.acceptDrop(DnDConstants.ACTION_COPY);
                Transferable transferable = event.getTransferable();
                try {
                    if (!transferable.isDataFlavorSupported(DataFlavor.javaFileListFlavor)) {
                        event.dropComplete(false);
                        return;
                    }
                    @SuppressWarnings("unchecked")
                    List<File> files = (List<File>) transferable.getTransferData(DataFlavor.javaFileListFlavor);
                    for (File file : files) {
                        Path path = file.toPath();
                        composer.insertAttachment(file.isDirectory()
                                ? AcpAttachment.directory(path)
                                : AcpAttachment.file(path));
                    }
                    event.dropComplete(true);
                } catch (Exception e) {
                    event.dropComplete(false);
                }
            }
        };
        setDropTarget(new DropTarget(this, listener));
        composer.setDropTarget(new DropTarget(composer, listener));
    }

    /**
     * The mode control's popup: one item per available mode, the current one
     * checked. Empty (hidden button) when the agent offers no modes.
     */
    private void showModeMenu() {
        AcpSessionManager.AcpSession handle = sessionControlsHandle;
        if (handle == null || handle.getModes() == null) {
            return;
        }
        JPopupMenu menu = new JPopupMenu();
        String current = handle.getModes().currentModeId();
        for (AcpSchema.SessionMode mode : handle.getModes().availableModes()) {
            String name = mode.name() != null ? mode.name() : mode.id();
            JCheckBoxMenuItem item = new JCheckBoxMenuItem(name, mode.id().equals(current));
            item.addActionListener(e -> applyMode(mode.id()));
            menu.add(item);
        }
        menu.show(modeButton, 0, modeButton.getHeight());
    }

    /**
     * The model control's popup: one item per option of the agent's model
     * config select, the current value checked.
     */
    private void showModelMenu() {
        AcpSessionManager.AcpSession handle = sessionControlsHandle;
        if (handle == null) {
            return;
        }
        AcpSchema.SessionConfigOption option = AcpSessionManager.modelOptionOf(handle.getConfigOptions());
        if (!(option instanceof AcpSchema.SessionConfigSelect select)) {
            return;
        }
        JPopupMenu menu = new JPopupMenu();
        for (AcpSchema.SessionConfigSelectOption entry : select.options().allOptions()) {
            String name = entry.name() != null ? entry.name() : entry.value();
            JCheckBoxMenuItem item = new JCheckBoxMenuItem(name, entry.value().equals(select.currentValue()));
            item.addActionListener(e -> applyModel(select.id(), entry.value()));
            menu.add(item);
        }
        menu.show(modelButton, 0, modelButton.getHeight());
    }

    /**
     * Sets the runner that executes a blocking session call (a mode or model
     * switch) off the EDT. The owning panel enqueues it on the runtime's
     * dedicated executor.
     *
     * @param offEDTRunner the runner, may be null (the switch then runs inline)
     */
    public void setOffEDTRunner(Consumer<Runnable> offEDTRunner) {
        this.offEDTRunner = offEDTRunner;
    }

    /**
     * (Re)builds the toolbar's session controls for the given handle: a mode
     * selector when the agent offers modes, a model selector when it offers a
     * model config option, both removed when the handle is null (no session
     * or the list card).
     * <p>
     * Must be called on the EDT.
     *
     * @param handle the session handle, or null
     */
    public void setSessionControls(AcpSessionManager.AcpSession handle) {
        sessionControlsHandle = handle;
        boolean hasControls = false;
        if (handle != null) {
            AcpSchema.SessionModeState modes = handle.getModes();
            if (modes != null && modes.availableModes() != null && !modes.availableModes().isEmpty()) {
                modeButton.setText(currentModeName(modes));
                modeButton.setVisible(true);
                hasControls = true;
            } else {
                modeButton.setVisible(false);
            }
            AcpSchema.SessionConfigOption modelOption = AcpSessionManager.modelOptionOf(handle.getConfigOptions());
            if (modelOption instanceof AcpSchema.SessionConfigSelect select) {
                modelButton.setText(currentModelName(select));
                modelButton.setVisible(true);
                hasControls = true;
            } else {
                modelButton.setVisible(false);
            }
        } else {
            modeButton.setVisible(false);
            modelButton.setVisible(false);
        }
        sessionControlsPanel.revalidate();
        sessionControlsPanel.repaint();
        refreshBusyState();
    }

    /**
     * @return the current mode's display name, or null (no modes)
     */
    private static String currentModeName(AcpSchema.SessionModeState modes) {
        String current = modes.currentModeId();
        for (AcpSchema.SessionMode mode : modes.availableModes()) {
            if (mode.id().equals(current)) {
                return mode.name() != null ? mode.name() : mode.id();
            }
        }
        return current;
    }

    /**
     * @return the current value's display name of the model select, or null
     */
    private static String currentModelName(AcpSchema.SessionConfigSelect select) {
        for (AcpSchema.SessionConfigSelectOption option : select.options().allOptions()) {
            if (option.value().equals(select.currentValue())) {
                return option.name() != null ? option.name() : option.value();
            }
        }
        return select.currentValue();
    }

    /**
     * The mode selector's action: hands the blocking {@code setMode} to the
     * off-EDT runner, then re-syncs the selector from the handle on the EDT.
     */
    private void applyMode(String modeId) {
        AcpSessionManager.AcpSession handle = sessionControlsHandle;
        if (handle == null || handle.getModes() == null) {
            return;
        }
        if (modeId.equals(handle.getModes().currentModeId())) {
            return;
        }
        runOffEDT(() -> {
            handle.setMode(modeId);
            // Re-sync the button label from the session's updated state;
            // without this the switch looks like a no-op.
            SwingUtilities.invokeLater(() -> setSessionControls(handle));
        });
    }

    /**
     * The model selector's action: hands the blocking
     * {@code setConfigOption} to the off-EDT runner, then re-syncs the
     * selector from the handle on the EDT.
     */
    private void applyModel(String configId, String value) {
        AcpSessionManager.AcpSession handle = sessionControlsHandle;
        if (handle == null) {
            return;
        }
        runOffEDT(() -> {
            handle.setConfigOption(configId, value);
            // Re-sync the controls from the answer's option list.
            SwingUtilities.invokeLater(() -> setSessionControls(handle));
        });
    }

    /**
     * Runs one blocking session call off the EDT (the panel's executor job);
     * failures surface as a UI notice instead of crashing the toolbar.
     */
    private void runOffEDT(Runnable blockingCall) {
        Runnable guarded = () -> {
            try {
                blockingCall.run();
            } catch (RuntimeException e) {
                SwingUtilities.invokeLater(() -> appendUiEntry(
                        org.hkijena.jipipe.desktop.app.chat.api.JIPipeDesktopAcpEntryType.NOTICE,
                        "The agent rejected the change: " + e.getMessage()));
            }
        };
        if (offEDTRunner != null) {
            offEDTRunner.accept(guarded);
        } else {
            new Thread(guarded, "chat-session-control").start();
        }
    }

    /**
     * Sets the agent hand-over action: invoked when the agent control is
     * clicked (the owning panel opens the picker and hands the conversation
     * over to the chosen agent).
     *
     * @param callback the action, may be null (the control then does nothing)
     */
    public void setHandOverCallback(Runnable callback) {
        this.handOverCallback = callback;
    }

    /**
     * Shows the current session's agent name on the hand-over control; a
     * null or empty name hides the control (no session open).
     *
     * @param name the agent's display name, or null/empty to hide
     */
    public void setAgentName(String name) {
        this.agentName = name;
        agentButton.setText(name != null && !name.isEmpty() ? name : "");
        agentButton.setVisible(name != null && !name.isEmpty());
        sessionControlsPanel.revalidate();
        sessionControlsPanel.repaint();
        // The working row's label names the agent: re-push the working
        // supplier so a row that is already shown while busy picks the new
        // name up (the busy state covers session OPENING, where the name
        // arrives after the supplier was first set).
        chatLogUI.setWorkingSupplier(busySupplier.get() ? () -> workingLabel() : null);
    }

    /**
     * Inserts an attachment as an inline entity into the composer (the
     * workbench-level "attach as context" entry point used by the log,
     * error, and results panels).
     *
     * @param attachment the attachment (null is ignored)
     */
    public void insertAttachment(AcpAttachment attachment) {
        composer.insertAttachment(attachment);
    }

    /**
     * Sets the context provider ("chat sees what user sees"): called at
     * prompt time and to build the "Current selection" attachment.
     *
     * @param contextProvider the provider, or null
     */
    public void setContextProvider(Supplier<AcpChatContext> contextProvider) {
        this.contextProvider = contextProvider;
    }


    /**
     * Shows the context usage (tokens used vs. window size) in the toolbar:
     * a circular progress ring (the fill is the used fraction) plus the
     * formatted text; an empty text hides the label.
     *
     * @param text     the formatted usage, or null/empty to hide
     * @param fraction the used fraction (0..1), or a negative value (unknown)
     */
    public void setUsage(String text, double fraction) {
        usageLabel.setText(text != null ? text : "");
        usageLabel.setVisible(text != null && !text.isEmpty());
        usageIcon.setFraction(fraction >= 0.0 ? Math.min(1.0, fraction) : 0.0);
        usageLabel.repaint();
        sessionControlsPanel.revalidate();
        sessionControlsPanel.repaint();
    }

    /**
     * Sends the composer's content: text segments and inline attachment
     * entities in document order. A slash command travels as-is (the agent
     * parses the command from the prompt's first token, so no context may
     * precede it). Otherwise the session context rides along as a
     * user-invisible resource link to a project-local file (the IntelliJ
     * pattern: the agent follows the link and reads the file itself) - and
     * only when the context changed since it last rode along.
     */
    private void sendChatInput() {
        List<Object> parts = composer.getParts();
        if (parts.isEmpty()) {
            return;
        }
        String transcriptText = composer.getTranscriptText();
        boolean command = AcpPromptComposer.isCommand(transcriptText);
        List<AcpSchema.ContentBlock> blocks;
        if (command) {
            // The whole command line travels as one text block.
            blocks = AcpPromptComposer.toBlocks(transcriptText, List.of());
        } else {
            blocks = AcpPromptComposer.toPromptBlocks(parts, buildContextAttachment());
        }
        composer.recordSent(transcriptText);
        composer.clearInput();
        if (sendCallback != null) {
            sendCallback.accept(new AcpPromptSubmission(blocks, transcriptText));
        }
        refreshBusyState();
    }

    /**
     * Builds the session context's user-invisible attachment: a File
     * attachment pointing at the project-local context file. The file is
     * (re)written only when the context changed since it last rode along, so
     * unchanged turns carry no duplicate link. A null or empty context, or a
     * failed write, attaches nothing (and leaves the tracker untouched, so
     * the next turn retries).
     *
     * @return the context attachment, or null
     */
    private AcpAttachment buildContextAttachment() {
        if (contextProvider == null) {
            return null;
        }
        AcpChatContext context = contextProvider.get();
        if (context == null || !contextTracker.isChanged(context)) {
            return null;
        }
        Path file = writeSessionContextFile(context);
        if (file == null) {
            return null;
        }
        contextTracker.markAttached(context);
        return AcpAttachment.file(file);
    }

    /**
     * Writes the session context file (a short markdown-ish text with the
     * project, the open editor location, and the current selection).
     *
     * @param context the current context
     * @return the written file's path, or null when the write failed (the
     *         prompt then travels without the context link)
     */
    private Path writeSessionContextFile(AcpChatContext context) {
        try {
            Path directory = contextDirectory();
            if (directory == null) {
                return null;
            }
            Files.createDirectories(directory);
            Path file = directory.resolve(CONTEXT_FILE_NAME);
            Files.writeString(file, context.toFileContent() + "\n");
            return file;
        } catch (IOException e) {
            return null;
        }
    }

    /**
     * @return the directory the session context file lives in: the saved
     *         project's directory (its {@code .jipipe} subdirectory, next to
     *         the project file), or the global temporary directory for an
     *         unsaved project; null when neither is available
     */
    private Path contextDirectory() {
        if (getWorkbench() == null || getWorkbench().getProject() == null) {
            return null;
        }
        if (getWorkbench().getProject().getProjectFile() != null) {
            return getWorkbench().getProject().getProjectFile().getParent().resolve(".jipipe");
        }
        return JIPipe.getTemporaryBaseDirectory().resolve("ai-context");
    }

    /**
     * Forgets the last attached context (a session switch): the new
     * session's first prompt carries the context again. Must be called on
     * the EDT.
     */
    public void resetContextAttachment() {
        contextTracker.reset();
    }

    private void stopRequested() {
        if (cancelCallback != null) {
            cancelCallback.accept(null);
        }
        refreshBusyState();
    }

    /**
     * @return the chat log UI (for entry rendering)
     */
    public JIPipeDesktopAcpChatLogUI getChatLogUI() {
        return chatLogUI;
    }

    /**
     * @return the chat log model
     */
    public JIPipeDesktopAcpChatLog getChatLog() {
        return chatLogUI.getChatLog();
    }

    /**
     * Appends one engine transcript entry to the log, honoring the streaming
     * merge (same message id + mergeable type appends to the last entry).
     * <p>
     * May be called off the EDT: the log emits its entries event synchronously
     * on the calling thread, and the log UI hops to the EDT for rendering, so
     * Task 12 can wire this straight to the session's
     * {@code AcpSessionManager.onUpdate} (the SDK update-delivery thread)
     * without guarding it.
     *
     * @param entry the engine entry
     */
    public void append(AcpTranscriptEntry entry) {
        chatLogUI.getChatLog().appendStreaming(entry);
    }

    /**
     * Replaces the log's contents with the given display entries (a history
     * load) and re-renders.
     * <p>
     * May be called off the EDT: the log UI hops to the EDT for rendering
     * (see {@link #append(AcpTranscriptEntry)}).
     *
     * @param entries the entries to show
     */
    public void setEntries(java.util.List<JIPipeDesktopAcpChatLogEntry> entries) {
        chatLogUI.getChatLog().setEntries(entries);
    }

    /**
     * Appends a UI-only state entry (the engine does not produce these).
     * <p>
     * May be called off the EDT: the log UI hops to the EDT for rendering
     * (see {@link #append(AcpTranscriptEntry)}).
     *
     * @param type    the display type (e.g. {@code COMPLETE})
     * @param content the content, may be null
     */
    public void appendUiEntry(JIPipeDesktopAcpEntryType type, String content) {
        chatLogUI.getChatLog().add(new JIPipeDesktopAcpChatLogEntry(type, content));
    }

    /**
     * Sets the send callback (Task 12 wires {@code handle::sendPrompt}).
     *
     * @param sendCallback the callback, or null to disable sending
     */
    public void setSendCallback(Consumer<AcpPromptSubmission> sendCallback) {
        this.sendCallback = sendCallback;
    }

    /**
     * Sets the cancel callback invoked by the stop button (Task 12 wires
     * {@code handle::cancel}).
     *
     * @param cancelCallback the callback, or null to disable stopping
     */
    public void setCancelCallback(Consumer<Void> cancelCallback) {
        this.cancelCallback = cancelCallback;
    }

    /**
     * Sets the busy-state supplier: while it reports true the input is
     * disabled and the stop button is shown. Task 12 wires it to the session
     * handle's running-prompt state.
     *
     * @param busySupplier the supplier, or null (treated as never busy)
     */
    public void setBusySupplier(Supplier<Boolean> busySupplier) {
        this.busySupplier = busySupplier != null ? busySupplier : () -> false;
        refreshBusyState();
    }

    /**
     * Sets the active session record's supplier: the export action renders
     * the record it returns. The owning panel feeds the record currently
     * shown in the chat card (null on the session list card).
     *
     * @param activeRecordSupplier the supplier, or null (the export button
     *                             stays hidden)
     */
    public void setActiveRecordSupplier(Supplier<AcpSessionRecord> activeRecordSupplier) {
        this.activeRecordSupplier = activeRecordSupplier;
        refreshBusyState();
    }

    private void refreshBusyState() {
        boolean busy = busySupplier.get();
        setInputEnabled(!busy);
        stopButton.setVisible(busy);
        sendButton.setVisible(!busy);
        // The session selectors mirror the input's enabled state: a switch
        // mid-turn is not meaningful.
        modeButton.setEnabled(!busy);
        modelButton.setEnabled(!busy);
        agentButton.setEnabled(!busy);
        attachButton.setEnabled(!busy);
        commandsButton.setEnabled(!busy);
        exportButton.setEnabled(!busy);
        // The export needs a record: visible only while one is shown (the
        // panel pushes this via setSessionControls/setBusySupplier on every
        // session switch).
        exportButton.setVisible(activeRecordSupplier != null && activeRecordSupplier.get() != null);
        // The visible working feedback: a render-only spinner row at the
        // end of the transcript while the agent works (or the session is
        // still opening); a null supplier removes it.
        chatLogUI.setWorkingSupplier(busy ? () -> workingLabel() : null);
    }

    /**
     * @return the working row's label: the agent's display name when known
     * (pushed by the owning panel via {@link #setAgentName(String)}; the
     * session handle itself only carries a launch config id, not a display
     * name), the generic form otherwise
     */
    private String workingLabel() {
        return agentName != null && !agentName.isEmpty()
                ? agentName + " is working..."
                : "The agent is working...";
    }

    /**
     * Enables or disables the input and send button.
     *
     * @param enabled whether the input is editable
     */
    public void setInputEnabled(boolean enabled) {
        composer.setEnabled(enabled);
        sendButton.setEnabled(enabled);
        if (enabled) {
            composer.requestFocusInWindow();
        }
    }

    /**
     * Inserts a component into the input toolbar before the send/stop
     * buttons (a mode selector, a permission button, ...).
     *
     * @param component the component to add
     */
    public void addToolBarComponent(JComponent component) {
        int insertIndex = 0;
        for (int i = 0; i < chatToolBar.getComponentCount(); i++) {
            if (chatToolBar.getComponent(i) instanceof Box.Filler) {
                insertIndex = i;
                break;
            }
        }
        chatToolBar.add(component, insertIndex);
    }

    @Override
    public void addNotify() {
        super.addNotify();
        registerShortcutScope();
    }

    @Override
    public void removeNotify() {
        unregisterShortcutScope();
        super.removeNotify();
    }

    /**
     * Registers the chat input's shortcut scope: the history actions (Up/Down)
     * are available only while the composer has the focus, and only when the
     * caret sits on the first (Up) or last (Down) row - inside a multi-row
     * prompt the keys keep their caret-movement job. The scope is registered
     * once per attach; the dispatcher ignores duplicate registrations, so the
     * guard here keeps the register/unregister pairs balanced.
     */
    private void registerShortcutScope() {
        if (scopeRegistered) {
            return;
        }
        if (shortcutScope == null) {
            shortcutScope = new ShortcutScope(composer, this::resolveChatShortcut);
        }
        JIPipeDesktopShortcutDispatcher.getInstance().registerScope(shortcutScope);
        scopeRegistered = true;
    }

    /** Unregisters the chat input's shortcut scope (a no-op when absent). */
    private void unregisterShortcutScope() {
        if (!scopeRegistered) {
            return;
        }
        JIPipeDesktopShortcutDispatcher.getInstance().unregisterScope(shortcutScope);
        scopeRegistered = false;
    }

    /**
     * The scope's resolver: answers the input-history actions when they can
     * fire here (the composer is focused by the scope's containment; the row
     * position decides per key), everything else declines so the global
     * scopes keep answering.
     *
     * @param actionId the shortcut action id
     * @return the action to fire, or null (not available here)
     */
    private Runnable resolveChatShortcut(String actionId) {
        if (JIPipeShortcutActions.AI_INPUT_HISTORY_PREVIOUS.id().equals(actionId)
                && composer.atFirstRow()) {
            return composer::historyPrevious;
        }
        if (JIPipeShortcutActions.AI_INPUT_HISTORY_NEXT.id().equals(actionId)
                && composer.atLastRow()) {
            return composer::historyNext;
        }
        return null;
    }
}
