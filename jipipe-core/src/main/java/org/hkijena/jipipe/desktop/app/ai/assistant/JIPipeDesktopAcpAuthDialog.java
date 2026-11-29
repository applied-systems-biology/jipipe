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

import com.agentclientprotocol.sdk.spec.AcpSchema;
import org.hkijena.jipipe.api.acp.AcpConnection;
import org.hkijena.jipipe.api.acp.AcpConnectionManager;
import org.hkijena.jipipe.api.acp.AcpLaunchConfig;
import org.hkijena.jipipe.api.acp.AcpTerminalLoginRunner;
import org.hkijena.jipipe.utils.ThemeUtils;
import org.hkijena.jipipe.utils.UIUtils;

import javax.swing.*;
import java.awt.*;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * The login dialog for an agent that demands authentication before sessions
 * can be opened (the answer to {@code AcpAuthenticationRequiredException}).
 * Modal: the open that failed cannot proceed until the user logs in, cancels,
 * or closes the window.
 * <p>
 * The agent's advertised auth methods are offered as a radio list (name and
 * description). The <em>Login</em> button runs the selected method on a
 * worker thread (the buttons are disabled meanwhile):
 * <ul>
 * <li>An agent-type method runs {@code session/authenticate} on the live
 * connection; success closes the dialog with a positive result, a refusal
 * shows the error and re-enables the buttons.</li>
 * <li>A terminal-type method runs {@link AcpTerminalLoginRunner} (the agent
 * binary again, interactively), streaming its merged output into the
 * read-only pane. Exit 0 reconnects the agent (a fresh connection through
 * {@link AcpConnectionManager#restart(String)}, off the EDT) and closes the
 * dialog with success; anything else keeps the dialog open and shows the exit
 * code.</li>
 * </ul>
 * <p>
 * <b>Interactive logins through a pipe.</b> The terminal login's stdin is a
 * pipe, not a terminal: the input row below the output pane feeds it one
 * line at a time (the Send action writes the line and a newline to the
 * process's stdin), and it is enabled only while a terminal login runs
 * (agent-type methods have no process to feed). Token prompts, URLs, and
 * device-code confirmations work this way. <b>Full-screen interactive TUI
 * logins are not supported</b>: their terminal manipulation does not work
 * through a pipe. For such a login, run the agent's own login command in a
 * terminal, then retry the session.
 * <p>
 * <b>Threading.</b> {@link #showLogin} must be called on the event dispatch
 * thread (it runs the modal loop). No worker thread ever blocks on this
 * dialog: the login work runs on a daemon worker, and every Swing touch hops
 * back to the EDT.
 */
public class JIPipeDesktopAcpAuthDialog extends JDialog {

    private final List<AcpSchema.AuthMethod> methods;
    private final AcpConnection connection;
    private final AcpConnectionManager connections;
    private final AcpLaunchConfig config;

    private final ButtonGroup methodButtons = new ButtonGroup();
    /** The radios, in the same order as {@link #methods} (selection lookup). */
    private final List<JRadioButton> radioButtons = new ArrayList<>();
    private final JPanel methodsPanel = new JPanel();
    private final JTextArea outputArea = new JTextArea();
    /** The running terminal login whose stdin the input row feeds (null when none runs). */
    private final AtomicReference<AcpTerminalLoginRunner.LoginProcess> activeLogin = new AtomicReference<>();
    /** One line for the login process (enabled only while a terminal login runs). */
    private final JTextField loginInput = new JTextField();
    private final JButton sendButton;
    private final JButton loginButton;
    private final JButton cancelButton;

    /** Whether the login completed (the dialog's positive result). */
    private boolean loginSucceeded = false;
    /** Guards the Login button against double clicks while a login runs. */
    private final AtomicBoolean loginInFlight = new AtomicBoolean(false);

    private JIPipeDesktopAcpAuthDialog(Window owner, AcpConnection connection, AcpConnectionManager connections,
                                       AcpLaunchConfig config, List<AcpSchema.AuthMethod> methods) {
        super(owner, "Agent login", ModalityType.APPLICATION_MODAL);
        this.connection = connection;
        this.connections = connections;
        this.config = config;
        this.methods = methods == null ? List.of() : methods;
        // Deferred dispose on close (#1399): DISPOSE_ON_CLOSE would dispose
        // re-entrantly from the dialog's own modal pump and corrupt the parent
        // modal dialog's stacking.
        UIUtils.installDeferredDisposeOnClose(this);

        JPanel contentPane = (JPanel) getContentPane();
        contentPane.setLayout(new BorderLayout(0, 8));
        contentPane.setBorder(BorderFactory.createEmptyBorder(12, 12, 12, 12));

        contentPane.add(new JLabel("<html>The agent <b>" + escapeHtml(agentName())
                + "</b> requires you to log in before sessions can be opened.</html>"), BorderLayout.NORTH);

        methodsPanel.setLayout(new BoxLayout(methodsPanel, BoxLayout.Y_AXIS));
        methodsPanel.setOpaque(false);
        for (AcpSchema.AuthMethod method : methods) {
            methodsPanel.add(createMethodRow(method));
        }

        outputArea.setEditable(false);
        outputArea.setLineWrap(true);
        outputArea.setWrapStyleWord(true);
        outputArea.setFont(new Font(Font.MONOSPACED, Font.PLAIN, ThemeUtils.getCurrentStyle().getFontSizeNormal()));
        JScrollPane outputPane = new JScrollPane(outputArea,
                ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED,
                ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);

        JPanel center = new JPanel(new BorderLayout(0, 8));
        center.setOpaque(false);
        center.add(methodsPanel, BorderLayout.NORTH);
        JLabel outputTitle = new JLabel("Login output");
        outputTitle.setFont(outputTitle.getFont().deriveFont(Font.BOLD));
        // The input row: a terminal login runs with a pipe for stdin, so the
        // lines it asks for (a token, a code) are typed here and sent to the
        // process. Enabled only while a terminal login runs; agent-type
        // methods have no process to feed and leave it disabled.
        JLabel inputTitle = new JLabel("<html>If the login asks for input (a token, a code), type it here: "
                + "Send writes the line to the login process.</html>");
        sendButton = UIUtils.createButton("Send", null, this::sendLoginInput);
        sendButton.setEnabled(false);
        loginInput.setEnabled(false);
        JPanel inputRow = new JPanel(new BorderLayout(8, 0));
        inputRow.setOpaque(false);
        inputRow.add(loginInput, BorderLayout.CENTER);
        inputRow.add(sendButton, BorderLayout.EAST);
        JPanel inputBlock = new JPanel(new BorderLayout(0, 4));
        inputBlock.setOpaque(false);
        inputBlock.add(inputTitle, BorderLayout.NORTH);
        inputBlock.add(inputRow, BorderLayout.CENTER);
        JPanel outputBlock = new JPanel(new BorderLayout(0, 4));
        outputBlock.setOpaque(false);
        outputBlock.add(outputTitle, BorderLayout.NORTH);
        outputBlock.add(outputPane, BorderLayout.CENTER);
        outputBlock.add(inputBlock, BorderLayout.SOUTH);
        center.add(outputBlock, BorderLayout.CENTER);
        contentPane.add(center, BorderLayout.CENTER);

        loginButton = UIUtils.createButton("Login", null, this::startLogin);
        loginButton.setEnabled(false);
        cancelButton = UIUtils.createButton("Cancel", null, this::dispose);
        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        buttons.setOpaque(false);
        buttons.add(cancelButton);
        buttons.add(loginButton);
        contentPane.add(buttons, BorderLayout.SOUTH);

        UIUtils.addEscapeListener(this);
        // A sensible fixed size (the dialog sizing rule): the scroll panes
        // absorb overflow, nothing is sized from measured text.
        Dimension size = new Dimension(520, 420);
        setSize(size);
        if (owner != null) {
            setLocationRelativeTo(owner);
        }
    }

    /**
     * Shows the modal login dialog for one agent connection.
     *
     * @param owner       the owner window, or null
     * @param connection  the live connection the login runs on (agent-type
     *                    methods authenticate on it)
     * @param connections the connection owner (terminal-type methods
     *                    reconnect through it)
     * @param config      the agent's launch config (the terminal login
     *                    re-runs its command)
     * @param methods     the auth methods the agent advertised
     * @return whether a login completed successfully
     */
    public static boolean showLogin(Window owner, AcpConnection connection, AcpConnectionManager connections,
                                    AcpLaunchConfig config, List<AcpSchema.AuthMethod> methods) {
        JIPipeDesktopAcpAuthDialog dialog = new JIPipeDesktopAcpAuthDialog(
                owner, connection, connections, config, methods);
        dialog.setVisible(true);
        dialog.dispose();
        return dialog.loginSucceeded;
    }

    /**
     * One row of the radio list: the method's name as the radio button, its
     * description below it (word wrapped, no border - a description that
     * carries no text renders empty). The 24 px left inset is a pure
     * alignment gap between the radio and its description.
     */
    private JComponent createMethodRow(AcpSchema.AuthMethod method) {
        JRadioButton radio = new JRadioButton(method.name() == null ? method.id() : method.name());
        radio.setOpaque(false);
        radio.addActionListener(e -> loginButton.setEnabled(true));
        methodButtons.add(radio);
        radioButtons.add(radio);

        JPanel row = new JPanel(new BorderLayout());
        row.setOpaque(false);
        if (radioButtons.size() > 1) {
            row.add(Box.createVerticalStrut(8), BorderLayout.NORTH);
        }
        JPanel textBlock = new JPanel(new BorderLayout());
        textBlock.setOpaque(false);
        textBlock.add(radio, BorderLayout.NORTH);
        if (method.description() != null && !method.description().isBlank()) {
            JTextArea description = new JTextArea(method.description());
            description.setEditable(false);
            description.setLineWrap(true);
            description.setWrapStyleWord(true);
            description.setFont(radio.getFont().deriveFont(radio.getFont().getSize2D() - 1f));
            description.setBorder(BorderFactory.createEmptyBorder(0, 24, 0, 0));
            textBlock.add(description, BorderLayout.CENTER);
        }
        row.add(textBlock, BorderLayout.CENTER);
        return row;
    }

    private String agentName() {
        return config.getName() != null && !config.getName().isBlank() ? config.getName() : config.getId();
    }

    private AcpSchema.AuthMethod selectedMethod() {
        for (int i = 0; i < radioButtons.size() && i < methods.size(); i++) {
            if (radioButtons.get(i).isSelected()) {
                return methods.get(i);
            }
        }
        return null;
    }

    /**
     * Starts the selected method's login on a worker thread. The buttons are
     * disabled meanwhile; the EDT updates follow.
     */
    private void startLogin() {
        if (!loginInFlight.compareAndSet(false, true)) {
            return;
        }
        AcpSchema.AuthMethod method = selectedMethod();
        if (method == null) {
            loginInFlight.set(false);
            return;
        }
        setControlsEnabled(false);
        appendLine("Logging in with '" + (method.name() == null ? method.id() : method.name()) + "' ...");
        Thread worker = new Thread(() -> {
            try {
                if (method instanceof AcpSchema.AuthMethodTerminal terminal) {
                    runTerminalLogin(terminal);
                } else if (method instanceof AcpSchema.AuthMethodAgent agent) {
                    runAgentLogin(agent);
                } else {
                    loginFailed("The login method type is not supported: "
                            + method.getClass().getSimpleName());
                }
            } catch (Throwable e) {
                // Any failure keeps the dialog usable: show the reason and
                // re-enable the controls (Errors included, or the buttons
                // would stay disabled).
                loginFailed(e.getMessage() == null ? e.toString() : e.getMessage());
            } finally {
                loginInFlight.set(false);
            }
        }, "ACP agent login");
        worker.setDaemon(true);
        worker.start();
    }

    /**
     * The agent-type leg: {@code session/authenticate} on the live connection.
     */
    private void runAgentLogin(AcpSchema.AuthMethodAgent method) throws Exception {
        if (connection == null || connection.getClient() == null) {
            loginFailed("The agent connection is not alive; start the session again.");
            return;
        }
        connection.getClient().authenticate(new AcpSchema.AuthenticateRequest(method.id()));
        SwingUtilities.invokeLater(this::finishSuccess);
    }

    /**
     * The terminal-type leg: the agent binary runs again, interactively, and
     * exit 0 reconnects the agent before the dialog closes with success.
     * The process's stdin is a pipe: while it runs, the input row feeds it
     * one line per Send (token prompts, URL and device-code confirmations).
     * A full-screen TUI login does not work through a pipe; the timeout
     * diagnostic names the alternative (the agent's own login command in a
     * terminal).
     */
    private void runTerminalLogin(AcpSchema.AuthMethodTerminal method) {
        AcpTerminalLoginRunner.LoginProcess login = AcpTerminalLoginRunner.start(config, method, this::appendLine);
        activeLogin.set(login);
        SwingUtilities.invokeLater(() -> setLoginInputEnabled(true));
        int exitCode = login.waitFor();
        activeLogin.set(null);
        SwingUtilities.invokeLater(() -> setLoginInputEnabled(false));
        if (login.endedAtTimeout()) {
            appendLine("The login process did not finish within " + AcpTerminalLoginRunner.TIMEOUT_SECONDS
                    + " seconds; if it asked for input, type it above, or run the agent's login command "
                    + "in your own terminal.");
        }
        if (exitCode != 0) {
            String exit = "The login process ended with exit code " + exitCode;
            SwingUtilities.invokeLater(() -> loginFailed(exit));
            return;
        }
        // The protocol: reconnect and initialize again after a terminal
        // login. Off the EDT: this thread is the login worker.
        appendLine("Reconnecting to the agent ...");
        try {
            connections.restart(config.getId());
        } catch (Throwable e) {
            String detail = e.getMessage() == null ? e.toString() : e.getMessage();
            SwingUtilities.invokeLater(() -> loginFailed("Reconnecting to the agent failed: " + detail));
            return;
        }
        SwingUtilities.invokeLater(this::finishSuccess);
    }

    /**
     * A failed login: show the reason, keep the dialog open, re-enable the
     * controls so another method (or a retry) can run.
     */
    private void loginFailed(String message) {
        SwingUtilities.invokeLater(() -> {
            appendLine(message);
            setControlsEnabled(true);
        });
    }

    private void finishSuccess() {
        loginSucceeded = true;
        setVisible(false);
    }

    private void setControlsEnabled(boolean enabled) {
        loginButton.setEnabled(enabled && methodButtons.getSelection() != null);
        cancelButton.setEnabled(enabled);
        for (JRadioButton radio : radioButtons) {
            radio.setEnabled(enabled);
        }
    }

    /**
     * Enables or disables the login process's input row (field and Send).
     * Separate from {@link #setControlsEnabled}: the row follows the
     * terminal login's lifetime, not the method buttons'.
     */
    private void setLoginInputEnabled(boolean enabled) {
        loginInput.setEnabled(enabled);
        sendButton.setEnabled(enabled);
    }

    /**
     * The Send action: writes the typed line to the login process's stdin
     * (the process reads line by line). A no-op when no terminal login runs
     * or the line is blank.
     */
    private void sendLoginInput() {
        AcpTerminalLoginRunner.LoginProcess login = activeLogin.get();
        if (login == null) {
            return;
        }
        String line = loginInput.getText();
        if (line == null || line.isBlank()) {
            return;
        }
        login.writeLine(line);
        loginInput.setText("");
    }

    /**
     * Appends one output line. Callable from any thread (the login runner's
     * reader thread included): the append hops to the EDT.
     */
    private void appendLine(String line) {
        SwingUtilities.invokeLater(() -> {
            outputArea.append(line == null ? "" : line + System.lineSeparator());
            outputArea.setCaretPosition(outputArea.getDocument().getLength());
        });
    }

    private static String escapeHtml(String text) {
        return text == null ? "" : text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }
}
