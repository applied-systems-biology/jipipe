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

package org.hkijena.jipipe.desktop.commons.components.ai.statusbar;

import net.java.balloontip.BalloonTip;
import net.java.balloontip.styles.EdgedBalloonStyle;
import com.fasterxml.jackson.databind.JsonNode;
import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.api.automation.AutomationOperation;
import org.hkijena.jipipe.api.microservice.MicroserviceState;
import org.hkijena.jipipe.api.microservice.MicroserviceStateChangeEvent;
import org.hkijena.jipipe.api.microservice.MicroserviceStateChangeListener;
import org.hkijena.jipipe.api.service.components.JIPipeAIServiceComponent;
import org.hkijena.jipipe.api.settings.SettingsScope;
import org.hkijena.jipipe.desktop.app.JIPipeDesktopProjectWindow;
import org.hkijena.jipipe.desktop.app.JIPipeDesktopProjectWorkbench;
import org.hkijena.jipipe.desktop.app.JIPipeDesktopProjectWorkbenchPanel;
import org.hkijena.jipipe.desktop.app.automation.JIPipeDesktopMCPIntegration;
import org.hkijena.jipipe.desktop.app.automation.MCPStatusEvent;
import org.hkijena.jipipe.desktop.app.automation.MCPStatusEventListener;
import org.hkijena.jipipe.desktop.commons.components.ai.monitor.JIPipeDesktopAIMonitorWindow;
import org.hkijena.jipipe.desktop.commons.dialogs.Button;
import org.hkijena.jipipe.desktop.commons.dialogs.JIPipeDesktopDialogs;
import org.hkijena.jipipe.plugins.automation.settings.MCPApplicationSettings;
import org.hkijena.jipipe.plugins.settings.application.JIPipeDesktopAIStoreApplicationSettings;
import org.hkijena.jipipe.utils.ThemeUtils;
import org.hkijena.jipipe.utils.UIUtils;
import org.hkijena.jipipe.utils.json.JsonUtils;

import javax.swing.*;
import java.awt.*;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.Optional;

/**
 * The unified AI status bar item: a flat AI button with the AI activity graph next to it.
 * Structurally parallel to {@link org.hkijena.jipipe.desktop.commons.components.tools.JIPipeDesktopMemoryManager}.
 * <p>
 * It replaces the former AI status control and MCP status control: the graph shows the
 * AI phase timeline, the latest status line, and the feature badge row
 * (see {@link JIPipeDesktopAIStatusGraph}),
 * and the popup merges the embedding model entries with the AI and MCP settings entries.
 * The MCP layer controls (start/stop, server URL and token, grants, pending asks) and
 * the operation and broker logs live in the AI monitor window.
 * <p>
 * The MCP Ask bubble is a {@link BalloonTip} (EdgedBalloonStyle, orientation
 * LEFT_ABOVE) attached to this item: the same bubble system as the missing author
 * info prompt, the usage statistics ask, and the project ownership prompt. Its
 * trigger is purely event-driven:
 * {@link JIPipeDesktopMCPIntegration#STATUS_EVENTS} fires whenever an ask is queued,
 * answered, timed out, or cleared by an uninstall; the bubble then shows the next queued
 * ask that targets this window (or any window when the target is unresolvable). The
 * queue, the answer paths, and the timeout live in {@link JIPipeDesktopMCPIntegration}.
 * <p>
 * All event handling marshals to the event dispatch thread: status events are emitted
 * from the endpoint's HTTP executor and the MCP lifecycle executor, embedding state
 * events from the embedding service threads.
 */
public class JIPipeDesktopAIManager extends JIPipeDesktopProjectWorkbenchPanel
        implements MicroserviceStateChangeListener, MCPStatusEventListener {

    private final JIPipeDesktopAIStatusGraph aiStatusGraph;
    private final JPopupMenu optionsMenu = new JPopupMenu();

    /**
     * The Ask request currently shown in the bubble (EDT-confined), or null.
     */
    private JIPipeDesktopMCPIntegration.PendingAsk displayedAsk;

    /**
     * The ask balloon (EDT-confined), or null until the first ask is shown. Created
     * once and hidden via {@code setVisible(false)}; the content panel is rebuilt
     * per ask and swapped in via {@link BalloonTip#setContents}.
     */
    private BalloonTip askBubble;

    public JIPipeDesktopAIManager(JIPipeDesktopProjectWorkbench workbenchUI) {
        super(workbenchUI);
        aiStatusGraph = new JIPipeDesktopAIStatusGraph(ThemeUtils.getCurrentStyle().getFontSizeTiny(), false);
        initialize();
        aiStatusGraph.startRepaintTimer();
        // The ACP badge and the ACP entries of the status line (the workbench's
        // shared ACP runtime: never created just to read an empty state).
        aiStatusGraph.setAcpActivitySupplier(() -> getDesktopProjectWorkbench().getAcpActivitySnapshot());

        // Embedding status changes (weak listener; the service outlives this item).
        JIPipe.getInstance().getAiService().getEmbeddingModelService().getStateChangeEventEmitter().subscribeWeak(this);

        // MCP status changes drive the ask bubble and the graph's MCP line.
        JIPipeDesktopMCPIntegration.STATUS_EVENTS.subscribeWeak(this);
    }

    private void initialize() {
        setOpaque(false);
        setLayout(new BorderLayout());
        int width = 200;
        Dimension graphSize = aiStatusGraph.getPreferredSize();
        aiStatusGraph.setPreferredSize(new Dimension(width, graphSize.height));
        aiStatusGraph.setMinimumSize(new Dimension(width, graphSize.height));
        aiStatusGraph.setMaximumSize(new Dimension(width, Short.MAX_VALUE));
        add(createOptionsButton(), BorderLayout.WEST);
        add(aiStatusGraph, BorderLayout.CENTER);

        aiStatusGraph.setBorder(BorderFactory.createMatteBorder(0, 1, 1, 0, ThemeUtils.getCurrentStyle().getBorderColor()));
        aiStatusGraph.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent e) {
                rebuildOptionsMenu();
                optionsMenu.show(e.getComponent(), e.getX(), e.getY());
            }
        });
    }

    public JButton createOptionsButton() {
        JButton button = new JButton(JIPipe.RESOURCES.getIcon16("actions/ai.png"));
        UIUtils.makeButtonFlat25x25(button);
        UIUtils.addReloadablePopupMenuToButton(button, optionsMenu, this::rebuildOptionsMenu);
        return button;
    }

    /**
     * The unified popup: the embedding model entries (ported from the former AI status
     * control) plus the AI and MCP settings entries. The MCP layer controls and logs
     * live in the AI monitor window ("Open AI monitor").
     */
    private void rebuildOptionsMenu() {
        optionsMenu.removeAll();

        JIPipeAIServiceComponent aiService = JIPipe.getInstance().getAiService();
        if (aiService != null) {
            MicroserviceState status = aiService.getEmbeddingModelStatus();
            String detail = aiService.getEmbeddingModelService().getStateDetail();
            boolean isBusy = status == MicroserviceState.Ready && "Busy".equals(detail);

            // Load embedding model (available when stopped or failed)
            if (status == MicroserviceState.Stopped || status == MicroserviceState.Failed) {
                optionsMenu.add(UIUtils.createMenuItem("Load embedding model", "Loads the embedding model",
                        JIPipe.RESOURCES.getIcon16("actions/circle-play.png"), this::startEmbeddingModel));
            }

            // Unload embedding model (available when ready; busy defers unload until task completes)
            if (status == MicroserviceState.Ready) {
                String text = isBusy
                        ? "Unload embedding model (after current task)"
                        : "Unload embedding model";
                String tooltip = isBusy
                        ? "Unloads the embedding model after the current task completes"
                        : "Unloads the current embedding model";
                optionsMenu.add(UIUtils.createMenuItem(text, tooltip,
                        JIPipe.RESOURCES.getIcon16("actions/circle-stop.png"), this::stopEmbeddingModel));
            }

            // Show error details if failed
            if (status == MicroserviceState.Failed) {
                String error = aiService.getEmbeddingModelError();
                if (error != null && !error.isEmpty()) {
                    optionsMenu.add(UIUtils.createMenuItem("Show error details", "Shows the error that occurred",
                            JIPipe.RESOURCES.getIcon16("actions/help.png"), this::showErrorDetails));
                }
            }
        }

        optionsMenu.addSeparator();
        optionsMenu.add(UIUtils.createMenuItem("Open AI monitor", "Opens the AI monitor window",
                JIPipe.RESOURCES.getIcon16("actions/ai.png"), this::openAIMonitor));
        optionsMenu.addSeparator();
        optionsMenu.add(UIUtils.createMenuItem("Configure AI ...", "Opens the settings page for AI",
                JIPipe.RESOURCES.getIcon16("actions/configure.png"), this::openAISettingsSection));
        optionsMenu.add(UIUtils.createMenuItem("Configure MCP ...", "Opens the settings page for the MCP server",
                JIPipe.RESOURCES.getIcon16("actions/configure.png"), this::openMCPSettingsSection));
    }

    private void openAIMonitor() {
        JIPipeDesktopAIMonitorWindow window = new JIPipeDesktopAIMonitorWindow(getDesktopWorkbench());
        window.setLocationRelativeTo(getDesktopWorkbench().getWindow());
        window.setVisible(true);
    }

    private void openAISettingsSection() {
        openAIStoreSettingsSection();
    }

    private void openAIStoreSettingsSection() {
        getDesktopProjectWorkbench().openSettingsSection(SettingsScope.APPLICATION,
                JIPipeDesktopAIStoreApplicationSettings.ID);
    }

    private void openMCPSettingsSection() {
        getDesktopProjectWorkbench().openSettingsSection(SettingsScope.APPLICATION, MCPApplicationSettings.ID);
    }

    private void startEmbeddingModel() {
        JIPipeAIServiceComponent aiService = JIPipe.getInstance().getAiService();
        if (!aiService.hasConfiguredAndReadyEmbeddingModel()) {
            openAIStoreSettingsSection();
            return;
        }
        aiService.tryStartEmbeddingModel();
    }

    private void stopEmbeddingModel() {
        JIPipeAIServiceComponent aiService = JIPipe.getInstance().getAiService();
        aiService.tryStopEmbeddingModel();
    }

    private void showErrorDetails() {
        JIPipeAIServiceComponent aiService = JIPipe.getInstance().getAiService();
        String error = aiService.getEmbeddingModelError();
        org.hkijena.jipipe.desktop.commons.dialogs.JIPipeDesktopDialogs.message(this, "AI Error",
                "AI model error:\n" + (error != null ? error : "Unknown error"));
    }

    @Override
    public void onMicroserviceStateChanged(MicroserviceStateChangeEvent event) {
        // State changes arrive from the service thread; the graph repaints on the EDT.
        // The popup rebuilds on demand when opened.
        SwingUtilities.invokeLater(() -> UIUtils.repaintLater(aiStatusGraph));
    }

    @Override
    public void onMCPStatusChanged(MCPStatusEvent event) {
        // Status events arrive from background threads; every UI update marshals to the EDT.
        SwingUtilities.invokeLater(this::refreshAskBubble);
    }

    // ── Ask bubble (re-hosted from the former MCP status control) ──

    /**
     * Updates the bubble after a status change: hides it when the displayed ask is gone,
     * then shows the next queued ask that targets this window (or any window, when the
     * target is unresolvable). EDT only.
     */
    private void refreshAskBubble() {
        JIPipeDesktopMCPIntegration integration = JIPipeDesktopMCPIntegration.getActive();
        if (displayedAsk != null && (integration == null || displayedAsk.isAnswered()
                || !integration.getPendingAsks().contains(displayedAsk))) {
            hideAskBubble();
        }
        if (displayedAsk == null && integration != null) {
            for (JIPipeDesktopMCPIntegration.PendingAsk ask : integration.getPendingAsks()) {
                if (isTargetOf(ask)) {
                    showAskBubble(ask);
                    break;
                }
            }
        }
    }

    /**
     * Whether this item should display the ask: its project targets this window, or the
     * target is unresolvable (those show in every open window's item).
     */
    private boolean isTargetOf(JIPipeDesktopMCPIntegration.PendingAsk ask) {
        if (ask.getProjectKey() == null) {
            return true;
        }
        JIPipeDesktopProjectWindow target = findWindowByKey(ask.getProjectKey());
        return target == null || target == getDesktopProjectWorkbench().getWindow();
    }

    /**
     * Shows the ask balloon attached to this item. EDT only. One ask at a time; an
     * already shown ask is not re-shown.
     */
    private void showAskBubble(JIPipeDesktopMCPIntegration.PendingAsk ask) {
        if (displayedAsk == ask && askBubble != null && askBubble.isVisible()) {
            return;
        }
        hideAskBubble();
        displayedAsk = ask;

        JPanel content = buildAskBalloonContent(ask);
        if (askBubble == null) {
            askBubble = createAskBalloon(content);
        } else {
            askBubble.setContents(content);
        }
        askBubble.refreshLocation();
        askBubble.setVisible(true);
        getDesktopProjectWorkbench().getProjectWindow().registerBalloon(askBubble);
    }

    /**
     * Creates the ask balloon once, in the house style of the other project window
     * balloons (missing author info prompt, usage statistics ask, project ownership
     * prompt). Hidden until {@code showAskBubble} displays it.
     */
    private BalloonTip createAskBalloon(JPanel content) {
        EdgedBalloonStyle style = new EdgedBalloonStyle(UIManager.getColor("TextField.background"), ThemeUtils.getCurrentStyle().getPrimaryColor());
        BalloonTip balloonTip = new BalloonTip(
                this,
                content,
                style,
                BalloonTip.Orientation.LEFT_ABOVE,
                BalloonTip.AttachLocation.ALIGNED,
                30, 10,
                true
        );
        balloonTip.setVisible(false);

        JButton closeButton = new JButton(JIPipe.RESOURCES.getIcon16("actions/window-close.png"));
        closeButton.setBorder(BorderFactory.createEmptyBorder(4, 4, 4, 4));
        closeButton.setOpaque(false);
        closeButton.addActionListener(e -> hideAskBubble());
        balloonTip.setCloseButton(closeButton, false);
        return balloonTip;
    }

    /**
     * Builds the balloon content for one ask: the title, the operation id and the
     * project display name, and the answer buttons. The buttons only answer; the
     * queue, grants, and timeout live in {@link JIPipeDesktopMCPIntegration}.
     */
    private JPanel buildAskBalloonContent(JIPipeDesktopMCPIntegration.PendingAsk ask) {
        JPanel content = new JPanel(new BorderLayout(8, 8));
        content.setOpaque(false);
        content.add(UIUtils.createJLabel("MCP asks to run", 16), BorderLayout.NORTH);
        content.add(new JLabel("<html><strong>" + escapeHtml(ask.getOperationId()) + "</strong><br/>Project: "
                + escapeHtml(displayProjectName(ask.getProjectKey())) + "</html>"), BorderLayout.CENTER);
        // The quick path (allow/deny without reading the params) plus a Preview button that
        // opens the modal dialog with the full payload and the optional note field.
        JPanel buttons = UIUtils.boxHorizontal(
                UIUtils.createButton("Allow once", JIPipe.RESOURCES.getIcon16("actions/dialog-apply.png"), () -> answerAsk(ask, true, false)),
                UIUtils.createButton("Allow always (this project)", JIPipe.RESOURCES.getIcon16("actions/im-user-online.png"), () -> answerAsk(ask, true, true)),
                UIUtils.createButton("Deny", JIPipe.RESOURCES.getIcon16("actions/cancel.png"), () -> answerAsk(ask, false, false)),
                UIUtils.createButton("Preview", "Shows the operation, its parameters, and lets you add a note",
                        JIPipe.RESOURCES.getIcon16("actions/eye.png"), () -> showAskPreviewDialog(ask))
        );
        buttons.setOpaque(false);
        content.add(buttons, BorderLayout.SOUTH);
        return content;
    }

    /**
     * The modal preview dialog for one ask: the operation id, description, category, and
     * target project, the pretty-printed input parameters, an optional single-line note the
     * agent receives, and the allow-once / allow-always / deny buttons. EDT only.
     * <p>
     * A dismissal (Escape or the window close button) leaves the ask pending (it keeps
     * waiting, and eventually afks out) - only the three decision buttons answer it. The
     * note field's content travels with WHICHEVER decision the user makes (an approved or
     * a denied answer can both carry a note).
     */
    private void showAskPreviewDialog(JIPipeDesktopMCPIntegration.PendingAsk ask) {
        AutomationOperation operation = JIPipe.getAutomation().getOperationRegistry().get(ask.getOperationId());
        JPanel info = new JPanel();
        info.setLayout(new BoxLayout(info, BoxLayout.Y_AXIS));
        info.setOpaque(false);
        info.add(row("Operation:", ask.getOperationId()));
        info.add(row("Description:", operation != null ? operation.getDescription() : ""));
        info.add(row("Category:", operation != null ? operation.getCategory().name() : ""));
        info.add(row("Project:", displayProjectName(ask.getProjectKey())));

        String paramsText;
        String paramsCaption;
        JsonNode params = ask.getParams();
        if (params != null && !params.isNull()) {
            paramsText = prettyJson(params);
            paramsCaption = "Parameters:";
        } else {
            JsonNode schema = operation != null ? operation.getInputSchema() : null;
            if (schema != null && schema.isObject()) {
                paramsText = prettyJson(schema);
                paramsCaption = "Expected parameters (schema):";
            } else {
                paramsText = "(no parameters)";
                paramsCaption = "Parameters:";
            }
        }
        JTextArea paramsArea = new JTextArea(paramsText);
        paramsArea.setEditable(false);
        paramsArea.setLineWrap(false);
        paramsArea.setFont(new Font(Font.MONOSPACED, Font.PLAIN, ThemeUtils.getCurrentStyle().getFontSizeNormal()));
        paramsArea.setBackground(ThemeUtils.getCurrentStyle().getWindowBackground());
        JScrollPane paramsPane = new JScrollPane(paramsArea,
                ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED,
                ScrollPaneConstants.HORIZONTAL_SCROLLBAR_AS_NEEDED);
        paramsPane.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(ThemeUtils.getCurrentStyle().getBorderColor()),
                BorderFactory.createEmptyBorder(4, 4, 4, 4)));
        paramsPane.setOpaque(false);
        paramsPane.getViewport().setOpaque(false);
        paramsPane.setPreferredSize(new Dimension(480, 180));
        paramsPane.setAlignmentX(Component.LEFT_ALIGNMENT);
        paramsCaptionLabel(info, paramsCaption);
        info.add(paramsPane);

        JTextField noteField = new JTextField(32);
        JPanel noteRow = new JPanel(new BorderLayout(8, 0));
        noteRow.setOpaque(false);
        noteRow.add(new JLabel("Note for the agent (optional):"), BorderLayout.WEST);
        noteRow.add(noteField, BorderLayout.CENTER);
        info.add(noteRow);

        Button allowOnce = Button.custom("Allow once", JIPipe.RESOURCES.getIcon16("actions/dialog-apply.png")).asDefault();
        Button allowAlways = Button.custom("Allow always (this project)", JIPipe.RESOURCES.getIcon16("actions/im-user-online.png"));
        Button deny = Button.custom("Deny", JIPipe.RESOURCES.getIcon16("actions/cancel.png"));
        Optional<Button> chosen = JIPipeDesktopDialogs.builder(this, "Preview request")
                .message("MCP asks to run <strong>" + escapeHtml(ask.getOperationId()) + "</strong>")
                .content(info)
                .cancelable(false)
                .size(520, 480)
                .buttons(allowOnce, allowAlways, deny)
                .show();
        if (chosen.isEmpty()) {
            // Dismissed: the ask stays pending (it keeps waiting, and eventually afks out).
            return;
        }
        // A stale decision: the ask was already resolved while the dialog was open (it
        // afked out at the bound, or another window's bubble answered it). The integration
        // would discard the answer with a warn log only, so surface it on the status bar,
        // like the dock's "Undo refused: ..." feedback, instead of swallowing it.
        if (ask.isAnswered()) {
            getDesktopProjectWorkbench().sendStatusBarText(
                    "MCP request for '" + ask.getOperationId()
                            + "' was already resolved; your decision was discarded");
            return;
        }
        String note = noteField.getText();
        if (note.isBlank()) {
            note = null;
        }
        if (chosen.get() == allowOnce) {
            answerAsk(ask, true, false, note);
        } else if (chosen.get() == allowAlways) {
            answerAsk(ask, true, true, note);
        } else {
            answerAsk(ask, false, false, note);
        }
    }

    /**
     * A left-aligned "Label:" value row for the preview dialog's info block.
     */
    private static Component row(String label, String value) {
        JLabel l = new JLabel("<html><strong>" + escapeHtml(label) + "</strong> "
                + escapeHtml(value != null ? value : "") + "</html>");
        l.setAlignmentX(Component.LEFT_ALIGNMENT);
        return l;
    }

    /**
     * Appends a left-aligned caption line (e.g. "Parameters:") to the info block.
     */
    private static void paramsCaptionLabel(JPanel info, String caption) {
        JLabel l = new JLabel("<html><strong>" + escapeHtml(caption) + "</strong></html>");
        l.setAlignmentX(Component.LEFT_ALIGNMENT);
        info.add(l);
    }

    /**
     * Pretty-prints one JSON node for the preview dialog.
     */
    private static String prettyJson(JsonNode node) {
        try {
            return JsonUtils.getObjectMapper().writerWithDefaultPrettyPrinter().writeValueAsString(node);
        } catch (Exception e) {
            return String.valueOf(node);
        }
    }

    /**
     * Escapes a dynamic value (operation id, project name) for safe rendering inside
     * the balloon's HTML label.
     */
    private static String escapeHtml(String text) {
        if (text == null) {
            return "";
        }
        return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    private void hideAskBubble() {
        if (askBubble != null) {
            askBubble.setVisible(false);
        }
        displayedAsk = null;
    }

    private void answerAsk(JIPipeDesktopMCPIntegration.PendingAsk ask, boolean allow, boolean grantAlways) {
        answerAsk(ask, allow, grantAlways, null);
    }

    private void answerAsk(JIPipeDesktopMCPIntegration.PendingAsk ask, boolean allow, boolean grantAlways, String note) {
        hideAskBubble();
        JIPipeDesktopMCPIntegration integration = JIPipeDesktopMCPIntegration.getActive();
        if (integration != null) {
            integration.answerAsk(ask, allow, grantAlways, note);
        }
    }

    /**
     * Tears the item down when the workbench removes it (the AI setting toggled off):
     * unsubscribes the status listeners, stops the graph's repaint timer, and closes
     * the ask bubble. Without this, a bubble shown at removal time survives as a stale
     * orphan: it stays visible attached to a component no longer in the hierarchy, its
     * buttons answer an ask the queue has already resolved, and the user's click
     * silently does nothing while the real ask waits out its bound.
     * EDT only (the removal path runs on the EDT).
     */
    public void dispose() {
        JIPipe.getInstance().getAiService().getEmbeddingModelService().getStateChangeEventEmitter().unsubscribe(this);
        JIPipeDesktopMCPIntegration.STATUS_EVENTS.unsubscribe(this);
        aiStatusGraph.stopRepaintTimer();
        hideAskBubble();
        if (askBubble != null) {
            getDesktopProjectWorkbench().getProjectWindow().unregisterBalloon(askBubble);
            askBubble.closeBalloon();
            askBubble = null;
        }
        displayedAsk = null;
    }

    /**
     * Display name of a project key: the project name when the window is open, otherwise
     * the shortened key. Must run on the EDT (reads the open-window set).
     */
    private String displayProjectName(String projectKey) {
        JIPipeDesktopProjectWindow window = findWindowByKey(projectKey);
        if (window != null && window.getProject() != null && window.getProject().getMetadata() != null
                && window.getProject().getMetadata().getName() != null) {
            return window.getProject().getMetadata().getName();
        }
        if (projectKey != null && projectKey.length() > 8) {
            return "..." + projectKey.substring(projectKey.length() - 8);
        }
        return projectKey != null ? projectKey : "unknown project";
    }

    private JIPipeDesktopProjectWindow findWindowByKey(String projectKey) {
        if (projectKey == null) {
            return null;
        }
        for (JIPipeDesktopProjectWindow window : JIPipeDesktopProjectWindow.getOpenWindows()) {
            if (window.getSessionId().toString().equals(projectKey)) {
                return window;
            }
        }
        return null;
    }
}
