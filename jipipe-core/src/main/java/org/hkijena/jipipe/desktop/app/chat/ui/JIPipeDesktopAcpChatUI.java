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
import org.hkijena.jipipe.desktop.app.chat.api.JIPipeDesktopAcpChatLog;
import org.hkijena.jipipe.desktop.app.chat.api.AcpChatContext;
import org.hkijena.jipipe.desktop.app.chat.api.JIPipeDesktopAcpChatLogEntry;
import org.hkijena.jipipe.desktop.app.chat.api.JIPipeDesktopAcpEntryType;
import org.hkijena.jipipe.utils.ThemeUtils;
import org.hkijena.jipipe.utils.UIUtils;

import org.fife.ui.autocomplete.AutoCompletion;
import org.fife.ui.autocomplete.BasicCompletion;
import org.fife.ui.autocomplete.DefaultCompletionProvider;
import org.fife.ui.rsyntaxtextarea.RSyntaxTextArea;
import org.fife.ui.rsyntaxtextarea.SyntaxConstants;
import org.hkijena.jipipe.api.acp.AcpAttachment;
import org.hkijena.jipipe.api.acp.AcpDebugAgentProcess;
import org.hkijena.jipipe.api.acp.AcpPromptSubmission;
import org.hkijena.jipipe.api.acp.AcpPromptComposer;
import org.hkijena.jipipe.desktop.app.ai.assistant.AcpAttachmentTray;
import org.hkijena.jipipe.desktop.JIPipeDesktop;
import org.hkijena.jipipe.plugins.settings.application.JIPipeFileChooserApplicationSettings;
import org.hkijena.jipipe.utils.ui.CircularProgressIcon;
import org.hkijena.jipipe.plugins.parameters.library.markup.HTMLText;

import javax.swing.*;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import java.awt.datatransfer.DataFlavor;
import java.awt.datatransfer.Transferable;
import java.awt.dnd.DnDConstants;
import java.awt.dnd.DropTarget;
import java.awt.dnd.DropTargetAdapter;
import java.awt.dnd.DropTargetDropEvent;
import java.io.File;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;
import java.awt.*;
import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import java.util.function.Consumer;
import java.util.function.Supplier;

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
    private final RSyntaxTextArea chatInput = new RSyntaxTextArea(3, 0);
    private final JButton sendButton;
    private final JButton stopButton;
    private final JToolBar chatToolBar;
    private final JPanel permissionCardSlot = new JPanel(new BorderLayout());
    /** The input row: attach on the left, the mode/model/agent controls and send on the right. */
    private final JPanel sessionControlsPanel = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
    /** The attach (+) action: picks files whose paths ride along with the next prompt. */
    private final JButton attachButton;
    /** The mode control (OpenChamber-style flat button with a popup menu). */
    private final JButton modeButton = new JButton();
    /** The model control (the agent's model picker). */
    private final JButton modelButton = new JButton();
    /** The agent hand-over control (shows the current agent, opens the picker). */
    private final JButton agentButton = new JButton();
    /** The chips of the attached files, above the input. */
    private final JPanel attachmentsPanel = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 2));
    private final JLabel usageLabel = new JLabel("");
    /** The context-usage ring (the fill is the used fraction). */
    private final CircularProgressIcon usageIcon = new CircularProgressIcon(16);
    /** The session the controls currently drive, or null. */
    private AcpSessionManager.AcpSession sessionControlsHandle;
    /** Runs a blocking session call off the EDT (set by the owning panel). */
    private Consumer<Runnable> offEDTRunner;
    /** The agent hand-over action (set by the owning panel; opens the picker). */
    private Runnable handOverCallback;
    /** The pending attachments (one tray per project workbench), or null. */
    private AcpAttachmentTray attachmentTray;
    /** Builds the "chat sees what user sees" context (set by the owning panel). */
    private Supplier<AcpChatContext> contextProvider;
    /** The input's completion provider (commands + "@" attachments). */
    private DefaultCompletionProvider completionProvider;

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

        chatInput.setBorder(UIUtils.createEmptyBorder(4));
        ThemeUtils.applyThemeToCodeEditor(chatInput);
        chatInput.setSyntaxEditingStyle(SyntaxConstants.SYNTAX_STYLE_NONE);
        chatInput.setLineWrap(true);
        chatInput.setWrapStyleWord(true);
        chatInput.setCodeFoldingEnabled(false);
        chatInput.setHighlightCurrentLine(false);
        chatInput.setAnimateBracketMatching(false);
        chatInput.setMarkOccurrences(false);
        chatInput.setBorder(UIUtils.createEmptyBorder(4));
        installInputCompletion();
        JScrollPane chatInputScrollPane = new JScrollPane(chatInput);
        chatInputScrollPane.setHorizontalScrollBarPolicy(JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
        chatInputScrollPane.setPreferredSize(new Dimension(Short.MAX_VALUE, 80));
        chatInputScrollPane.setMaximumSize(new Dimension(Short.MAX_VALUE, 150));
        chatInputScrollPane.setBorder(null);
        chatPanel.add(chatInputScrollPane, BorderLayout.CENTER);

        // Ctrl+Enter to send.
        chatInput.registerKeyboardAction(e -> sendChatInput(),
                KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, InputEvent.CTRL_DOWN_MASK),
                JComponent.WHEN_FOCUSED);

        chatToolBar.setFloatable(false);
        chatToolBar.setBorder(BorderFactory.createMatteBorder(1, 0, 0, 0,
                ThemeUtils.getCurrentStyle().getBorderColor()));
        // The session controls live on the left side of the toolbar: the mode
        // and model selectors plus the context usage label.
        // The attachments row sits between the transcript and the input: a
        // chip per attached file (removed with its x). Hidden when empty.
        attachmentsPanel.setOpaque(false);
        attachmentsPanel.setVisible(false);
        chatPanel.add(attachmentsPanel, BorderLayout.NORTH);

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
     * Installs the "/" command and "@" attachment completion on the input:
     * the fifesoft AutoComplete library (already on the classpath), fed from
     * the debug agent's command registry and the attachment tray. One
     * persistent provider; the tray listener rebuilds its contents.
     */
    private void installInputCompletion() {
        completionProvider = new DefaultCompletionProvider();
        refreshCompletionContents();
        AutoCompletion autoCompletion = new AutoCompletion(completionProvider);
        autoCompletion.setAutoActivationEnabled(true);
        autoCompletion.setAutoActivationDelay(150);
        autoCompletion.setAutoCompleteSingleChoices(false);
        autoCompletion.install(chatInput);
    }

    /** Rebuilds the completion contents (commands + "@" attachments). */
    private void refreshCompletionContents() {
        completionProvider.clear();
        for (var command : AcpDebugAgentProcess.COMMANDS.entrySet()) {
            completionProvider.addCompletion(new BasicCompletion(completionProvider,
                    command.getKey(), command.getValue()));
        }
        if (attachmentTray != null) {
            for (AcpAttachment attachment : attachmentTray.getAttachments()) {
                completionProvider.addCompletion(new BasicCompletion(completionProvider,
                        "@" + attachment.getLabel(), attachment.getKind().getLabel(),
                        attachment.getDetail()));
            }
        }
    }

    /**
     * The attach dropdown: files, directories, or the current selection (the
     * selection attachment is built by the owning editor's context provider).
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
     * last-directory memory) and adds the picked paths to the tray.
     */
    private void chooseAttachPaths(boolean directories, String title,
                                   java.util.function.Function<Path, AcpAttachment> factory) {
        List<Path> paths = directories
                ? JIPipeDesktop.openDirectories(this, getWorkbench(),
                JIPipeFileChooserApplicationSettings.LastDirectoryKey.Data, title,
                new HTMLText("The paths ride along with the next prompt."))
                : JIPipeDesktop.openFiles(this, getWorkbench(),
                JIPipeFileChooserApplicationSettings.LastDirectoryKey.Data, title,
                new HTMLText("The paths ride along with the next prompt."));
        if (paths == null || paths.isEmpty() || attachmentTray == null) {
            return;
        }
        for (Path path : paths) {
            attachmentTray.add(factory.apply(path));
        }
    }

    /** Attaches the current selection (built by the context provider). */
    private void attachCurrentSelection() {
        if (contextProvider == null || attachmentTray == null) {
            return;
        }
        AcpChatContext context = contextProvider.get();
        if (context != null && context.selectionAttachment() != null) {
            attachmentTray.add(context.selectionAttachment());
        }
    }

    /**
     * Accepts dropped files and folders anywhere on the chat (the transcript
     * and the input): each becomes an attachment chip. The user then says
     * what to do with them ("Analyze those files").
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
                    if (attachmentTray != null) {
                        for (File file : files) {
                            Path path = file.toPath();
                            attachmentTray.add(file.isDirectory()
                                    ? AcpAttachment.directory(path)
                                    : AcpAttachment.file(path));
                        }
                    }
                    event.dropComplete(true);
                } catch (Exception e) {
                    event.dropComplete(false);
                }
            }
        };
        setDropTarget(new DropTarget(this, listener));
        chatInput.setDropTarget(new DropTarget(chatInput, listener));
    }

    /**
     * Rebuilds the attachment chips from the tray. A chip is the kind icon,
     * the label (info foreground), and a flat remove button, on the theme's
     * info background - the same semantic pair the other status chips use.
     */
    private void refreshAttachments() {
        attachmentsPanel.removeAll();
        List<AcpAttachment> attachments = attachmentTray != null
                ? attachmentTray.getAttachments()
                : List.of();
        for (AcpAttachment attachment : attachments) {
            JPanel chip = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
            chip.setOpaque(true);
            chip.setBackground(ThemeUtils.getCurrentStyle().getInfoBackground());
            chip.setBorder(BorderFactory.createCompoundBorder(
                    UIUtils.createEmptyBorder(2),
                    UIUtils.createEmptyBorder(4)));
            chip.add(new JLabel(JIPipe.RESOURCES.getIcon16(kindIcon(attachment))));
            JLabel label = new JLabel(attachment.getLabel());
            label.setForeground(ThemeUtils.getCurrentStyle().getInfoColor());
            if (attachment.getDetail() != null) {
                label.setToolTipText(attachment.getDetail());
            }
            chip.add(label);
            JButton remove = UIUtils.createIconOnlyButton("Remove attachment",
                    JIPipe.RESOURCES.getIcon16("actions/dialog-close.png"), () -> {
                        if (attachmentTray != null) {
                            attachmentTray.remove(attachment);
                        }
                    });
            UIUtils.makeButtonFlat25x25(remove);
            chip.add(remove);
            attachmentsPanel.add(chip);
        }
        attachmentsPanel.setVisible(!attachments.isEmpty());
        attachmentsPanel.revalidate();
        attachmentsPanel.repaint();
    }

    /**
     * @param attachment the attachment
     * @return the 16px icon name for its kind
     */
    private static String kindIcon(AcpAttachment attachment) {
        switch (attachment.getKind()) {
            case File:
                return "actions/file.png";
            case Directory:
                return "actions/folder-closed.png";
            case Selection:
                return "actions/arrow-pointer.png";
            case Log:
                return "actions/show_log.png";
            case Error:
                return "emblems/warning.png";
            case Notification:
                return "emblems/warning.png";
            case Text:
            default:
                return "actions/dialog-information.png";
        }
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
        agentButton.setText(name != null && !name.isEmpty() ? name : "");
        agentButton.setVisible(name != null && !name.isEmpty());
        sessionControlsPanel.revalidate();
        sessionControlsPanel.repaint();
    }

    /**
     * Sets the attachment tray (one per project workbench). The chips and
     * the "@" completions re-render on every tray change; sending consumes
     * the tray.
     *
     * @param tray the tray, or null (attachments disabled)
     */
    public void setAttachmentTray(AcpAttachmentTray tray) {
        if (this.attachmentTray != null) {
            this.attachmentTray.removeListener(this::attachmentTrayChanged);
        }
        this.attachmentTray = tray;
        if (this.attachmentTray != null) {
            this.attachmentTray.addListener(this::attachmentTrayChanged);
        }
        attachmentTrayChanged();
    }

    /** Re-renders the chips and the completions after a tray change. */
    private void attachmentTrayChanged() {
        refreshAttachments();
        if (completionProvider != null) {
            refreshCompletionContents();
        }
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
     * Sends the input text: clears the box and invokes the send callback
     * (if one is set). Empty input does nothing.
     */
    private void sendChatInput() {
        String textMessage = chatInput.getText();
        if (textMessage != null) {
            textMessage = textMessage.trim();
        }
        // A slash command travels as-is: the agent parses the command from
        // the prompt's first token, so no context block may precede it - and
        // pending attachments stay in the tray for the next real prompt.
        boolean command = AcpPromptComposer.isCommand(textMessage);
        List<AcpAttachment> attachments = command || attachmentTray == null
                ? List.of()
                : attachmentTray.consumeAll();
        if (textMessage.isEmpty() && attachments.isEmpty()) {
            return;
        }
        List<AcpSchema.ContentBlock> blocks;
        String transcriptText;
        if (command) {
            blocks = AcpPromptComposer.toBlocks(textMessage, List.of(), null);
            transcriptText = textMessage;
        } else {
            // "Chat sees what user sees": where the user is (project,
            // editor, selection) rides along as a text block (there is no
            // standard ACP method that pushes session context).
            String contextBlock = null;
            if (contextProvider != null) {
                AcpChatContext context = contextProvider.get();
                contextBlock = context != null ? context.toContextBlock() : null;
            }
            blocks = AcpPromptComposer.toBlocks(textMessage, attachments, contextBlock);
            transcriptText = AcpPromptComposer.transcriptText(textMessage, attachments);
        }
        chatInput.setText("");
        if (sendCallback != null) {
            sendCallback.accept(new AcpPromptSubmission(blocks, transcriptText));
        }
        refreshBusyState();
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
        setInputEnabled(!busy);
        stopButton.setVisible(busy);
        sendButton.setVisible(!busy);
        // The session selectors mirror the input's enabled state: a switch
        // mid-turn is not meaningful.
        modeButton.setEnabled(!busy);
        modelButton.setEnabled(!busy);
        agentButton.setEnabled(!busy);
        attachButton.setEnabled(!busy);
    }

    /**
     * Enables or disables the input and send button.
     *
     * @param enabled whether the input is editable
     */
    public void setInputEnabled(boolean enabled) {
        chatInput.setEnabled(enabled);
        sendButton.setEnabled(enabled);
        if (enabled) {
            chatInput.requestFocusInWindow();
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
}
