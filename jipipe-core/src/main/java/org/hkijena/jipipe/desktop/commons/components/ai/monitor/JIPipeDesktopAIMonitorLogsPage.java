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
import org.hkijena.jipipe.api.automation.endpoint.MCPBrokerClient;
import org.hkijena.jipipe.api.progress.JIPipeProgressLog;
import org.hkijena.jipipe.api.servers.ServerLogEntry;
import org.hkijena.jipipe.desktop.app.automation.JIPipeDesktopMCPIntegration;
import org.hkijena.jipipe.desktop.app.automation.MCPStatusEvent;
import org.hkijena.jipipe.desktop.app.automation.MCPStatusEventListener;
import org.hkijena.jipipe.desktop.commons.components.JIPipeDesktopProgressTreePanel;

import javax.swing.*;
import java.util.List;

/**
 * Logs page of the AI monitor window (#1492): ALL AI-related logs on one interface and
 * one log. Renders the AI service's unified progress log store
 * ({@link JIPipeAIServiceComponent#getAiLog()}) with the standard progress tree panel:
 * the store carries the embedding operations' records (whose handle writes into it), one
 * node per MCP dispatch attempt (written by the desktop integration), and the forwarded
 * MCP broker entries.
 * <p>
 * The broker entries are fetched here (the shared broker's log endpoint via the broker
 * client, background SwingWorker with an in-flight guard - the HTTP call must never run
 * on the event dispatch thread) and appended into the unified store through
 * {@link JIPipeAIServiceComponent#forwardBrokerLogEntries}, which deduplicates by
 * timestamp, so the periodic re-fetch does not append duplicates.
 */
public class JIPipeDesktopAIMonitorLogsPage extends JIPipeDesktopAIMonitorPage implements MCPStatusEventListener {

    private final JIPipeDesktopProgressTreePanel treePanel;
    private final JIPipeProgressLog aiLog;
    private JIPipeProgressLog.ProgressBatchEventEmitter batchSubscriptionTarget;
    private final JIPipeProgressLog.ProgressBatchEventListener batchListener = this::onProgressBatch;

    /**
     * Guards against overlapping broker log fetches.
     */
    private boolean fetchInFlight;

    public JIPipeDesktopAIMonitorLogsPage(JIPipeDesktopAIMonitorWindow window) {
        super(window);
        this.aiLog = JIPipe.getInstance().getAiService().getAiLog();
        this.treePanel = new JIPipeDesktopProgressTreePanel(getDesktopWorkbench());
        // The Show log checkbox is a run-manager convenience; the monitor page always shows the tree
        this.treePanel.setShowLogSelected(true);
        add(treePanel, java.awt.BorderLayout.CENTER);

        bindStore();
        refresh();

        // Status events trigger a broker log fetch (the client may have appeared or gone).
        // Weak subscription; dispose() unsubscribes.
        JIPipeDesktopMCPIntegration.STATUS_EVENTS.subscribeWeak(this);
    }

    /**
     * Forwards one store batch event to the tree panel (the batch listener target).
     */
    private void onProgressBatch(JIPipeProgressLog.ProgressBatchEvent event) {
        treePanel.onProgressBatch(event);
    }

    /**
     * Binds the unified AI log store to the tree panel and subscribes to its batch
     * emitter (the store is application-lifetime and never adopted away, so a direct
     * subscription is stable). The listener subscription happens before the store is set,
     * the safe ordering for any store that could still emit.
     */
    private void bindStore() {
        aiLog.getBatchEventEmitter().subscribe(batchListener);
        batchSubscriptionTarget = aiLog.getBatchEventEmitter();
        treePanel.setProgressStore(aiLog);
    }

    @Override
    public void onMCPStatusChanged(MCPStatusEvent event) {
        // Status events arrive from background threads; marshal to the EDT.
        SwingUtilities.invokeLater(this::refresh);
    }

    @Override
    public void refresh() {
        // The tree panel auto-updates via the store batch subscription.
        fetchBrokerLogsAsync();
    }

    /**
     * Fetches the broker log entries in the background and forwards the unseen ones into
     * the unified store (on the EDT). A fetch failure is silently ignored; the next
     * refresh retries. No client or broker URL: nothing to fetch.
     */
    private void fetchBrokerLogsAsync() {
        JIPipeDesktopMCPIntegration integration = JIPipeDesktopMCPIntegration.getActive();
        MCPBrokerClient client = integration != null ? integration.getClient() : null;
        if (client == null || client.getBaseUrl() == null) {
            return;
        }
        if (fetchInFlight) {
            return;
        }
        fetchInFlight = true;
        SwingWorker<List<ServerLogEntry>, Void> worker = new SwingWorker<>() {
            @Override
            protected List<ServerLogEntry> doInBackground() {
                // The bearer token is read off the EDT (the first read touches the token file).
                return client.fetchBrokerLogs(client.getToken());
            }

            @Override
            protected void done() {
                fetchInFlight = false;
                try {
                    JIPipe.getInstance().getAiService().forwardBrokerLogEntries(get());
                } catch (Exception ignored) {
                    // Keep the previously forwarded entries; the next refresh retries.
                }
            }
        };
        worker.execute();
    }

    /**
     * Releases the store batch subscription and the status event subscription, and stops
     * the tree panel's timer and background reads (called by the monitor window's dispose
     * chain).
     */
    @Override
    public void dispose() {
        if (batchSubscriptionTarget != null) {
            batchSubscriptionTarget.unsubscribe(batchListener);
            batchSubscriptionTarget = null;
        }
        JIPipeDesktopMCPIntegration.STATUS_EVENTS.unsubscribe(this);
        treePanel.dispose();
        super.dispose();
    }
}
