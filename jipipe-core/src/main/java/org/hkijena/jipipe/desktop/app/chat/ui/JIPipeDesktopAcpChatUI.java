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
import org.hkijena.jipipe.api.acp.AcpTranscriptEntry;
import com.agentclientprotocol.sdk.spec.AcpSchema;
import org.hkijena.jipipe.desktop.app.JIPipeDesktopWorkbench;
import org.hkijena.jipipe.desktop.app.JIPipeDesktopWorkbenchPanel;
import org.hkijena.jipipe.desktop.app.chat.api.ChatContextTracker;
import org.hkijena.jipipe.desktop.app.chat.api.JIPipeDesktopAcpChatLog;
import org.hkijena.jipipe.desktop.app.chat.api.AcpChatContext;
import org.hkijena.jipipe.desktop.app.chat.api.JIPipeDesktopAcpChatLogEntry;
import org.hkijena.jipipe.desktop.app.chat.api.JIPipeDesktopAcpEntryType;
import org.hkijena.jipipe.desktop.commons.components.selection.JIPipeDesktopRichSelectionBox;
import org.hkijena.jipipe.desktop.app.shortcuts.JIPipeDesktopShortcutDispatcher;
import org.hkijena.jipipe.desktop.app.shortcuts.ShortcutScope;
import org.hkijena.jipipe.api.shortcuts.JIPipeShortcutActions;
import org.hkijena.jipipe.api.shortcuts.JIPipeShortcutRegistry;
import org.hkijena.jipipe.api.shortcuts.JIPipeShortcutSettings;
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
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.awt.*;
import java.awt.event.ComponentAdapter;
import java.awt.event.ComponentEvent;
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
    /** The input row: attach and commands on the left, mode/model and send on the right. */
    private final JPanel sessionControlsPanel = new JPanel(new FlowLayout(FlowLayout.LEFT, SESSION_CONTROLS_GAP, 0));
    /** The gap between the session controls (the session panel's FlowLayout gap). */
    private static final int SESSION_CONTROLS_GAP = 4;
    /** The attach (+) action: picks files whose paths become inline entities. */
    private final JButton attachButton;
    /**
     * The commands control: a searchable selection popup with the agent's
     * slash commands (the list can be long; a plain menu would outgrow the
     * screen). Picking one inserts it and the button returns to its label.
     */
    private final JIPipeDesktopRichSelectionBox commandsBox;
    /** The mode control: a searchable selection popup with the agent's modes. */
    private final JIPipeDesktopRichSelectionBox modeBox;
    /** The model control: a searchable selection popup with the agent's model options. */
    private final JIPipeDesktopRichSelectionBox modelBox;
    private final JLabel usageLabel = new JLabel("");
    /** The context-usage ring (the fill is the used fraction). */
    private final CircularProgressIcon usageIcon = new CircularProgressIcon(16);
    /** The session the controls currently drive, or null. */
    private AcpSessionManager.AcpSession sessionControlsHandle;
    /** Runs a blocking session call off the EDT (set by the owning panel). */
    private Consumer<Runnable> offEDTRunner;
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
        this.commandsBox = new JIPipeDesktopRichSelectionBox("Commands", false,
                this::commandOptions, this::commandPicked);
        UIUtils.makeButtonFlat(commandsBox);
        // The icon replaces the text: the input row must not grow with a
        // second long-text control (the model name is the flexible one)
        // (#1424). The label stays as the tooltip.
        commandsBox.setIconOnly(JIPipe.RESOURCES.getIcon16("actions/new-command-alarm.png"));
        this.modeBox = new JIPipeDesktopRichSelectionBox("Mode", false,
                this::modeOptions, this::modePicked);
        UIUtils.makeButtonFlat(modeBox);
        this.modelBox = new JIPipeDesktopRichSelectionBox("Model", false,
                this::modelOptions, this::modelPicked);
        UIUtils.makeButtonFlat(modelBox);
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
        showCard(card, "permission");
    }

    /**
     * Removes the inline permission card (answered, cancelled, or the
     * session was switched). Must be called on the EDT.
     */
    public void clearPermissionCard() {
        clearCardOfKind("permission");
    }

    /**
     * Shows the inline elicitation card (the pending question) in the same
     * slot the permission card uses: both are the last thing in the
     * conversation, and an agent asks one thing at a time. Any previously
     * shown card is replaced. Must be called on the EDT.
     *
     * @param card the card component (built by the assistant panel)
     */
    public void showElicitationCard(JComponent card) {
        showCard(card, "elicitation");
    }

    /**
     * Removes the inline elicitation card, but only when one is shown: a
     * permission card must survive a stale elicitation clear. Must be called
     * on the EDT.
     */
    public void clearElicitationCard() {
        clearCardOfKind("elicitation");
    }

    /**
     * Shows one card in the slot, tagged with its kind so the clear methods
     * only remove their own kind.
     */
    private void showCard(JComponent card, String kind) {
        card.putClientProperty("cardKind", kind);
        permissionCardSlot.removeAll();
        permissionCardSlot.add(card, BorderLayout.CENTER);
        permissionCardSlot.setVisible(true);
        permissionCardSlot.revalidate();
        permissionCardSlot.repaint();
    }

    /**
     * Removes the slot's card when it is of the given kind (the client
     * property set by {@link #showCard}).
     */
    private void clearCardOfKind(String kind) {
        for (Component component : permissionCardSlot.getComponents()) {
            if (kind.equals(((JComponent) component).getClientProperty("cardKind"))) {
                permissionCardSlot.removeAll();
                permissionCardSlot.setVisible(false);
                permissionCardSlot.revalidate();
                permissionCardSlot.repaint();
                return;
            }
        }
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
        modeBox.setVisible(false);
        modelBox.setVisible(false);
        usageLabel.setForeground(UIManager.getColor("Label.disabledForeground"));
        usageLabel.setIcon(usageIcon);
        usageLabel.setVisible(false);
        sessionControlsPanel.add(attachButton);
        sessionControlsPanel.add(commandsBox);
        sessionControlsPanel.add(Box.createHorizontalStrut(4));
        sessionControlsPanel.add(modeBox);
        sessionControlsPanel.add(modelBox);
        sessionControlsPanel.add(usageLabel);
        sessionControlsPanel.setVisible(true);
        chatToolBar.add(sessionControlsPanel);
        chatToolBar.add(Box.createHorizontalGlue());
        UIUtils.makeButtonFlat25x25(stopButton);
        chatToolBar.add(stopButton);
        UIUtils.makeButtonFlat25x25(sendButton);
        chatToolBar.add(sendButton);
        chatPanel.add(chatToolBar, BorderLayout.SOUTH);

        // The session selectors yield before the send button can be pushed
        // out of the visible row: whenever the toolbar's size changes, the
        // selectors' width cap is recomputed from the actually available
        // space and their text is limited with an ellipsis to fit (#1424).
        chatToolBar.addComponentListener(new ComponentAdapter() {
            @Override
            public void componentResized(ComponentEvent e) {
                updateSessionControlsMaxWidth();
            }
        });

        add(chatPanel, BorderLayout.SOUTH);

        installAttachmentDragAndDrop();
    }

    /**
     * Caps the session selectors' width at the space the toolbar actually
     * has: the toolbar is a horizontal BoxLayout row and its children cannot
     * shrink below their preferred size (a button reports minimum =
     * preferred), so a long mode/model name would otherwise push the stop
     * and send buttons out of the visible row. The available width - the
     * toolbar minus every other visible child, measured, not assumed - is
     * split evenly between the visible selectors, which limit their text
     * with an ellipsis to fit. A no-op before the first layout (the width is
     * unknown). Must be called on the EDT.
     */
    private void updateSessionControlsMaxWidth() {
        int toolbarWidth = chatToolBar.getWidth();
        if (toolbarWidth <= 0) {
            return;
        }
        // The selectors' contribution to the session panel's preferred width
        // (the FlowLayout adds one gap per visible child).
        int selectorsPreferred = 0;
        int visibleSelectors = 0;
        if (modeBox.isVisible()) {
            selectorsPreferred += modeBox.getPreferredSize().width + SESSION_CONTROLS_GAP;
            ++visibleSelectors;
        }
        if (modelBox.isVisible()) {
            selectorsPreferred += modelBox.getPreferredSize().width + SESSION_CONTROLS_GAP;
            ++visibleSelectors;
        }
        // Everything else: the session panel's remaining children (attach,
        // commands, usage label) and the toolbar's other visible children
        // (external components, the glue, stop, send).
        int other = sessionControlsPanel.getPreferredSize().width - selectorsPreferred;
        for (Component component : chatToolBar.getComponents()) {
            if (component != sessionControlsPanel && component.isVisible()) {
                other += component.getPreferredSize().width;
            }
        }
        Insets insets = chatToolBar.getInsets();
        int available = toolbarWidth - other - insets.left - insets.right;
        // 1 = the smallest meaningful cap (the text floors at the ellipsis);
        // 0 = unbounded, used while no selector is visible.
        int cap = visibleSelectors > 0 ? Math.max(1, available / visibleSelectors) : 0;
        modeBox.setMaxComponentWidth(cap);
        modelBox.setMaxComponentWidth(cap);
    }

    /**
     * The commands control's options: one entry per slash command the agent
     * advertised through the protocol's {@code available_commands_update}
     * (read live from the session handle - the list can arrive after the
     * session opened, and each update replaces the previous one). The
     * description is part of the row text (commands are long), the input
     * hint is the row tooltip. An agent that advertised nothing shows a
     * disabled note instead of another agent's commands.
     */
    private List<JIPipeDesktopRichSelectionBox.Option<?>> commandOptions() {
        AcpSessionManager.AcpSession handle = sessionControlsHandle;
        if (handle == null) {
            return List.of();
        }
        List<AcpSchema.AvailableCommand> commands = handle.getCommands();
        if (commands.isEmpty()) {
            return List.of(new JIPipeDesktopRichSelectionBox.Option<>("$none$",
                    "The agent offers no commands", null, null));
        }
        List<JIPipeDesktopRichSelectionBox.Option<?>> options = new ArrayList<>();
        for (AcpSchema.AvailableCommand command : commands) {
            String label = "/" + command.name()
                    + (command.description() == null || command.description().isBlank()
                    ? "" : "  -  " + command.description());
            String tooltip = command.input() != null ? command.input().hint() : null;
            options.add(new JIPipeDesktopRichSelectionBox.Option<>(command.name(), label,
                    JIPipe.RESOURCES.getIcon16("actions/terminal.png"), null, tooltip));
        }
        return options;
    }

    /**
     * The commands control's action: inserts the picked command, then returns
     * the button to its label (a command is an action, not a state).
     */
    private void commandPicked(List<JIPipeDesktopRichSelectionBox.Option<?>> selection) {
        if (selection.isEmpty() || "$none$".equals(selection.get(0).getValue())) {
            return;
        }
        insertCommand("/" + selection.get(0).getValue());
        commandsBox.setSelectedValues(List.of());
        commandsBox.refreshDisplay();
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
     * The mode control's options: one entry per available mode (read live
     * from the session handle each time the popup opens). Empty (hidden
     * control) when the agent offers no modes.
     */
    private List<JIPipeDesktopRichSelectionBox.Option<?>> modeOptions() {
        AcpSessionManager.AcpSession handle = sessionControlsHandle;
        if (handle == null || handle.getModes() == null) {
            return List.of();
        }
        List<JIPipeDesktopRichSelectionBox.Option<?>> options = new ArrayList<>();
        for (AcpSchema.SessionMode mode : handle.getModes().availableModes()) {
            String name = mode.name() != null ? mode.name() : mode.id();
            options.add(new JIPipeDesktopRichSelectionBox.Option<>(mode.id(), name,
                    JIPipe.RESOURCES.getIcon16("actions/dialog-layers.png"), null, mode.description()));
        }
        return options;
    }

    /**
     * The mode control's action: switches to the picked mode (the re-sync of
     * the selector happens in {@link #applyMode}).
     */
    private void modePicked(List<JIPipeDesktopRichSelectionBox.Option<?>> selection) {
        if (!selection.isEmpty()) {
            applyMode((String) selection.get(0).getValue());
        }
    }

    /**
     * The model control's options: one entry per option of the agent's model
     * config select (read live from the session handle each time the popup
     * opens). Empty (hidden control) when the agent offers no model select.
     */
    private List<JIPipeDesktopRichSelectionBox.Option<?>> modelOptions() {
        AcpSessionManager.AcpSession handle = sessionControlsHandle;
        if (handle == null) {
            return List.of();
        }
        AcpSchema.SessionConfigOption option = AcpSessionManager.modelOptionOf(handle.getConfigOptions());
        if (!(option instanceof AcpSchema.SessionConfigSelect select)) {
            return List.of();
        }
        List<JIPipeDesktopRichSelectionBox.Option<?>> options = new ArrayList<>();
        for (AcpSchema.SessionConfigSelectOption entry : select.options().allOptions()) {
            String name = entry.name() != null ? entry.name() : entry.value();
            options.add(new JIPipeDesktopRichSelectionBox.Option<>(entry.value(), name,
                    JIPipe.RESOURCES.getIcon16("actions/ai.png"), null, entry.description()));
        }
        return options;
    }

    /**
     * The model control's action: switches to the picked model value (the
     * config option's id is read live from the session handle; the re-sync
     * of the selector happens in {@link #applyModel}).
     */
    private void modelPicked(List<JIPipeDesktopRichSelectionBox.Option<?>> selection) {
        if (selection.isEmpty()) {
            return;
        }
        AcpSessionManager.AcpSession handle = sessionControlsHandle;
        if (handle == null) {
            return;
        }
        AcpSchema.SessionConfigOption option = AcpSessionManager.modelOptionOf(handle.getConfigOptions());
        if (option instanceof AcpSchema.SessionConfigSelect select) {
            applyModel(select.id(), (String) selection.get(0).getValue());
        }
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
        if (handle != null) {
            AcpSchema.SessionModeState modes = handle.getModes();
            if (modes != null && modes.availableModes() != null && !modes.availableModes().isEmpty()) {
                modeBox.setSelectedValues(List.of(modes.currentModeId()));
                modeBox.refreshDisplay();
                modeBox.setVisible(true);
            } else {
                modeBox.setVisible(false);
            }
            AcpSchema.SessionConfigOption modelOption = AcpSessionManager.modelOptionOf(handle.getConfigOptions());
            if (modelOption instanceof AcpSchema.SessionConfigSelect select) {
                modelBox.setSelectedValues(List.of(select.currentValue()));
                modelBox.refreshDisplay();
                modelBox.setVisible(true);
            } else {
                modelBox.setVisible(false);
            }
        } else {
            modeBox.setVisible(false);
            modelBox.setVisible(false);
        }
        sessionControlsPanel.revalidate();
        sessionControlsPanel.repaint();
        refreshBusyState();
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
        updateSessionControlsMaxWidth();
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
     * Builds the session context's attachment: a File attachment pointing at
     * the project-local context file. The file is (re)written only when the
     * context changed since it last rode along, so unchanged turns carry no
     * duplicate link. A null or empty context, or a failed write, attaches
     * nothing (and leaves the tracker untouched, so the next turn retries).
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

    private void refreshBusyState() {
        boolean busy = busySupplier.get();
        stopButton.setVisible(busy);
        // The send button stays visible while a turn runs: sending queues
        // the message (the panel delivers it when the current turn ends),
        // so the composer must not flip into a disabled state mid-conversation.
        sendButton.setVisible(true);
        // The session selectors mirror the old input rule: a switch mid-turn
        // is not meaningful. The composer itself stays usable while a turn
        // runs (queueing); it is disabled only when no session handle is
        // active (opening, the list card, a closed session) - there is
        // nothing to queue against then.
        boolean inputEnabled = sessionControlsHandle != null;
        setInputEnabled(inputEnabled);
        modeBox.setEnabled(!busy);
        modelBox.setEnabled(!busy);
        attachButton.setEnabled(inputEnabled);
        commandsBox.setEnabled(inputEnabled);
        // The visible working feedback: a render-only spinner row at the
        // end of the transcript while the agent works (or the session is
        // still opening); a null supplier removes it.
        chatLogUI.setWorkingSupplier(busy ? () -> workingLabel() : null);
        // The stop button's visibility changes the toolbar's fixed part.
        updateSessionControlsMaxWidth();
    }

    /** @return the working row's label. */
    private String workingLabel() {
        return "The agent is working...";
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
        // The new component enlarges the toolbar's fixed part.
        updateSessionControlsMaxWidth();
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
