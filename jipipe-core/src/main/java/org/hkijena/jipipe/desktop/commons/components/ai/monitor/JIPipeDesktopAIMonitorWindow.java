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

package org.hkijena.jipipe.desktop.commons.components.ai.monitor;

import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.api.JIPipeWorkbench;
import org.hkijena.jipipe.api.microservice.MicroserviceStateChangeEvent;
import org.hkijena.jipipe.api.microservice.MicroserviceStateChangeListener;
import org.hkijena.jipipe.api.service.components.JIPipeAIServiceComponent;
import org.hkijena.jipipe.desktop.app.JIPipeDesktopWorkbench;
import org.hkijena.jipipe.desktop.app.JIPipeDesktopWorkbenchAccess;
import org.hkijena.jipipe.desktop.commons.components.tabs.JIPipeDesktopTabPane;
import org.hkijena.jipipe.utils.ThemeUtils;
import org.hkijena.jipipe.utils.UIUtils;

import javax.swing.*;
import java.awt.*;
import java.util.ArrayList;
import java.util.List;

/**
 * Monitor window for the AI service, following a page-based design pattern
 * inspired by the cache monitor.
 * <p>
 * Provides five pages (#1492), in order:
 * <ul>
 *     <li><b>Overview</b> - the AI activity graph and the link to the AI setup page</li>
 *     <li><b>MCP</b> - MCP layer status, lifecycle controls, server URL and access token,
 *     the agent attach instructions (the same system as the AI setup page), grants, and
 *     pending asks</li>
 *     <li><b>ACP</b> - the ACP agent connections and the open ACP sessions of every open
 *     project window</li>
 *     <li><b>Embedding</b> - the embedding model status and the start/stop controls</li>
 *     <li><b>Logs</b> - the unified AI log (one interface and one log, #1492): the
 *     embedding operations' records, the MCP dispatches, and the forwarded MCP broker
 *     entries, rendered by the progress tree panel over the AI service's unified
 *     store</li>
 * </ul>
 * <p>
 * Subscribes to {@link org.hkijena.jipipe.api.microservice.MicroserviceStateChangeEventEmitter} on the
 * {@link JIPipeAIServiceComponent.EmbeddingModelService} for event-driven status updates and auto-refreshes on a timer.
 * The MCP and Logs pages subscribe to the MCP status events themselves (and release those subscriptions in
 * {@link JIPipeDesktopAIMonitorPage#dispose()}, which this window's dispose chain calls for every page).
 */
public class JIPipeDesktopAIMonitorWindow extends JFrame implements MicroserviceStateChangeListener, JIPipeDesktopWorkbenchAccess {

    private final JIPipeDesktopWorkbench workbench;
    private final JIPipeDesktopTabPane tabPane = new JIPipeDesktopTabPane(true, JIPipeDesktopTabPane.Style.TopPill);
    private final List<JIPipeDesktopAIMonitorPage> pages = new ArrayList<>();
    private Timer refreshTimer;

    public JIPipeDesktopAIMonitorWindow(JIPipeDesktopWorkbench workbench) {
        this.workbench = workbench;
        this.refreshTimer = new Timer(5000, e -> {
            if (isDisplayable()) {
                refresh();
            } else {
                refreshTimer.stop();
            }
        });
        initialize();
        addPage(new JIPipeDesktopAIMonitorOverviewPage(this), "Overview", JIPipe.RESOURCES.getIcon16("actions/document-preview.png"));
        addPage(new JIPipeDesktopAIMonitorMCPPage(this), "MCP", JIPipe.RESOURCES.getIcon16("actions/ai-mcp.png"));
        addPage(new JIPipeDesktopAIMonitorAcpPage(this), "ACP", JIPipe.RESOURCES.getIcon16("actions/ai-chat.png"));
        addPage(new JIPipeDesktopAIMonitorEmbeddingPage(this), "Embedding", JIPipe.RESOURCES.getIcon16("actions/ai-embedding.png"));
        addPage(new JIPipeDesktopAIMonitorLogsPage(this), "Logs", JIPipe.RESOURCES.getIcon16("actions/history.png"));
        refresh();
        refreshTimer.start();

        // Subscribe to state change events
        JIPipe.getInstance().getAiService().getEmbeddingModelService().getStateChangeEventEmitter().subscribe(this);
    }

    private void initialize() {
        setTitle(UIUtils.getWindowTitle("AI Monitor"));
        setSize(800, 600);
        setDefaultCloseOperation(DISPOSE_ON_CLOSE);
        setIconImage(UIUtils.getJIPipeIcon128());

        JPanel contentPane = new JPanel(new BorderLayout(8, 8));
        contentPane.setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));
        contentPane.setBackground(ThemeUtils.getCurrentStyle().getWindowBackground());

        tabPane.setTabPanelBorder(BorderFactory.createEmptyBorder(12, 4, 12, 4));
        contentPane.add(tabPane, BorderLayout.CENTER);

        setContentPane(contentPane);
    }

    private void addPage(JIPipeDesktopAIMonitorPage page, String name, ImageIcon icon) {
        pages.add(page);
        tabPane.addTab(name, icon, UIUtils.wrapInIslandPanelIfNeeded(page), JIPipeDesktopTabPane.CloseMode.withoutCloseButton);
    }

    /**
     * Refreshes all pages.
     */
    public void refresh() {
        for (JIPipeDesktopAIMonitorPage page : pages) {
            page.refresh();
        }
    }

    @Override
    public void onMicroserviceStateChanged(MicroserviceStateChangeEvent event) {
        if (!isDisplayable()) {
            JIPipe.getInstance().getAiService().getEmbeddingModelService().getStateChangeEventEmitter().unsubscribe(this);
            return;
        }
        SwingUtilities.invokeLater(this::refresh);
    }

    @Override
    public JIPipeDesktopWorkbench getDesktopWorkbench() {
        return workbench;
    }

    @Override
    public JIPipeWorkbench getWorkbench() {
        return workbench;
    }

    @Override
    public void dispose() {
        refreshTimer.stop();
        JIPipe.getInstance().getAiService().getEmbeddingModelService().getStateChangeEventEmitter().unsubscribe(this);
        // The pages release their own subscriptions (store batches, queue events) - without this
        // loop a disposed monitor window keeps them alive (R25/R56)
        for (JIPipeDesktopAIMonitorPage page : pages) {
            page.dispose();
        }
        super.dispose();
    }
}
