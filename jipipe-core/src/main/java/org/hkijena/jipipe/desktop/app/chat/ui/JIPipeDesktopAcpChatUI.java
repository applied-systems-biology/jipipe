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
import org.hkijena.jipipe.desktop.app.chat.api.JIPipeDesktopAcpChatLogEntry;
import org.hkijena.jipipe.desktop.app.chat.api.JIPipeDesktopAcpEntryType;
import org.hkijena.jipipe.utils.ThemeUtils;
import org.hkijena.jipipe.utils.UIUtils;

import javax.swing.*;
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
    private final JTextArea chatInput = new JTextArea();
    private final JButton sendButton;
    private final JButton stopButton;
    private final JToolBar chatToolBar;
    private final JPanel permissionCardSlot = new JPanel(new BorderLayout());
    /** The left-side session controls (mode and model selectors), before the glue. */
    private final JPanel sessionControlsPanel = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
    private final JComboBox<String> modeSelector = new JComboBox<>();
    private final JComboBox<String> modelSelector = new JComboBox<>();
    private final JLabel usageLabel = new JLabel("");
    /** The session the selectors currently drive, or null. */
    private AcpSessionManager.AcpSession sessionControlsHandle;
    /** Runs a blocking session call off the EDT (set by the owning panel). */
    private Consumer<Runnable> offEDTRunner;

    private Consumer<String> sendCallback;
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
        permissionCardSlot.setOpaque(false);
        permissionCardSlot.setVisible(false);
        logArea.add(permissionCardSlot, BorderLayout.SOUTH);
        add(logArea, BorderLayout.CENTER);

        JPanel chatPanel = new JPanel(new BorderLayout(8, 8));
        chatPanel.setBorder(BorderFactory.createCompoundBorder(
                UIUtils.createEmptyBorder(8), UIUtils.createControlBorder()));
        chatPanel.setBackground(ThemeUtils.getCurrentStyle().getPanelBackground());

        chatInput.setBorder(UIUtils.createEmptyBorder(4));
        chatInput.setLineWrap(true);
        chatInput.setWrapStyleWord(true);
        chatInput.setRows(3);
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
        sessionControlsPanel.setOpaque(false);
        modeSelector.setToolTipText("Session mode");
        modeSelector.setVisible(false);
        modeSelector.addActionListener(e -> {
            if (modeSelector.isPopupVisible() || modeSelector.getSelectedIndex() < 0) {
                applyModeSelection();
            }
        });
        modelSelector.setToolTipText("Model the agent uses");
        modelSelector.setVisible(false);
        modelSelector.addActionListener(e -> {
            if (modelSelector.isPopupVisible() || modelSelector.getSelectedIndex() < 0) {
                applyModelSelection();
            }
        });
        usageLabel.setForeground(UIManager.getColor("Label.disabledForeground"));
        usageLabel.setVisible(false);
        sessionControlsPanel.add(modeSelector);
        sessionControlsPanel.add(modelSelector);
        sessionControlsPanel.add(usageLabel);
        sessionControlsPanel.setVisible(false);
        chatToolBar.add(sessionControlsPanel);
        chatToolBar.add(Box.createHorizontalGlue());
        UIUtils.makeButtonFlat25x25(stopButton);
        chatToolBar.add(stopButton);
        UIUtils.makeButtonFlat25x25(sendButton);
        chatToolBar.add(sendButton);
        chatPanel.add(chatToolBar, BorderLayout.SOUTH);

        add(chatPanel, BorderLayout.SOUTH);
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
        modeSelector.removeAllItems();
        modelSelector.removeAllItems();
        boolean hasControls = false;
        if (handle != null) {
            AcpSchema.SessionModeState modes = handle.getModes();
            if (modes != null && modes.availableModes() != null && !modes.availableModes().isEmpty()) {
                for (AcpSchema.SessionMode mode : modes.availableModes()) {
                    modeSelector.addItem(mode.name() != null ? mode.name() : mode.id());
                }
                String current = modes.currentModeId();
                for (int i = 0; i < modes.availableModes().size(); i++) {
                    if (modes.availableModes().get(i).id().equals(current)) {
                        modeSelector.setSelectedIndex(i);
                        break;
                    }
                }
                modeSelector.setVisible(true);
                hasControls = true;
            } else {
                modeSelector.setVisible(false);
            }
            AcpSchema.SessionConfigOption modelOption = AcpSessionManager.modelOptionOf(handle.getConfigOptions());
            if (modelOption instanceof AcpSchema.SessionConfigSelect select) {
                for (AcpSchema.SessionConfigSelectOption option : select.options().allOptions()) {
                    modelSelector.addItem(option.name() != null ? option.name() : option.value());
                }
                for (int i = 0; i < select.options().allOptions().size(); i++) {
                    if (select.options().allOptions().get(i).value().equals(select.currentValue())) {
                        modelSelector.setSelectedIndex(i);
                        break;
                    }
                }
                modelSelector.setVisible(true);
                hasControls = true;
            } else {
                modelSelector.setVisible(false);
            }
        } else {
            modeSelector.setVisible(false);
            modelSelector.setVisible(false);
        }
        sessionControlsPanel.setVisible(hasControls);
        sessionControlsPanel.revalidate();
        sessionControlsPanel.repaint();
        refreshBusyState();
    }

    /**
     * The mode selector's action: hands the blocking {@code setMode} to the
     * off-EDT runner, then re-syncs the selector from the handle on the EDT.
     */
    private void applyModeSelection() {
        AcpSessionManager.AcpSession handle = sessionControlsHandle;
        if (handle == null || handle.getModes() == null) {
            return;
        }
        int index = modeSelector.getSelectedIndex();
        if (index < 0 || index >= handle.getModes().availableModes().size()) {
            return;
        }
        String modeId = handle.getModes().availableModes().get(index).id();
        if (modeId.equals(handle.getModes().currentModeId())) {
            return;
        }
        runOffEDT(() -> handle.setMode(modeId));
    }

    /**
     * The model selector's action: hands the blocking
     * {@code setConfigOption} to the off-EDT runner, then re-syncs the
     * selector from the handle on the EDT.
     */
    private void applyModelSelection() {
        AcpSessionManager.AcpSession handle = sessionControlsHandle;
        if (handle == null) {
            return;
        }
        AcpSchema.SessionConfigOption option = AcpSessionManager.modelOptionOf(handle.getConfigOptions());
        if (!(option instanceof AcpSchema.SessionConfigSelect select)) {
            return;
        }
        java.util.List<AcpSchema.SessionConfigSelectOption> options = select.options().allOptions();
        int index = modelSelector.getSelectedIndex();
        if (index < 0 || index >= options.size()) {
            return;
        }
        String value = options.get(index).value();
        if (value.equals(select.currentValue())) {
            return;
        }
        runOffEDT(() -> {
            handle.setConfigOption(select.id(), value);
            // Re-sync the selector from the answer's option list.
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
     * Shows the context usage (tokens used vs. window size) in the toolbar;
     * an empty text hides the label.
     *
     * @param text the formatted usage, or null/empty to hide
     */
    public void setUsage(String text) {
        usageLabel.setText(text != null ? text : "");
        usageLabel.setVisible(text != null && !text.isEmpty());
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
        if (textMessage.isEmpty()) {
            return;
        }
        chatInput.setText("");
        if (sendCallback != null) {
            sendCallback.accept(textMessage);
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
    public void setSendCallback(Consumer<String> sendCallback) {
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
        modeSelector.setEnabled(!busy);
        modelSelector.setEnabled(!busy);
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
