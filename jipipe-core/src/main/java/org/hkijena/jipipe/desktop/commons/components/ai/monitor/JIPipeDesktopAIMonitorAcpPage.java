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
import org.hkijena.jipipe.api.acp.AcpAgentRuntime;
import org.hkijena.jipipe.api.acp.AcpConnectionManager;
import org.hkijena.jipipe.api.acp.AcpSessionManager;
import org.hkijena.jipipe.desktop.app.JIPipeDesktopProjectWindow;
import org.hkijena.jipipe.desktop.app.JIPipeDesktopProjectWorkbench;
import org.hkijena.jipipe.desktop.commons.components.panels.JIPipeDesktopFormPanel;
import org.hkijena.jipipe.utils.UIUtils;

import javax.swing.*;
import java.awt.*;

/**
 * ACP page of the AI monitor window (#1492): the live ACP agent connections and the
 * open ACP sessions of every open project window, moved here from the former MCP page
 * into a dedicated page. A simple list per section, refreshed by the monitor window's
 * timer (and by the embedding state changes the window forwards).
 * <p>
 * The snapshots are concurrent-map copies taken on the EDT, so the reads are safe; a
 * window whose AI panel has not been opened yet (no runtime) contributes nothing.
 */
public class JIPipeDesktopAIMonitorAcpPage extends JIPipeDesktopAIMonitorPage {

    private final JPanel connectionsPanel = new JPanel();
    private final JPanel sessionsPanel = new JPanel();

    public JIPipeDesktopAIMonitorAcpPage(JIPipeDesktopAIMonitorWindow window) {
        super(window);
        initialize();
        refresh();
    }

    private void initialize() {
        JIPipeDesktopFormPanel formPanel = new JIPipeDesktopFormPanel(JIPipeDesktopFormPanel.WITH_SCROLLING);
        add(formPanel, BorderLayout.CENTER);

        formPanel.addGroupHeader("Connections", JIPipe.RESOURCES.getIcon16("actions/ai-chat.png"));
        connectionsPanel.setOpaque(false);
        connectionsPanel.setLayout(new GridLayout(0, 1, 0, 4));
        formPanel.addWideToForm(connectionsPanel);

        formPanel.addGroupHeader("Sessions", JIPipe.RESOURCES.getIcon16("actions/ai-chat.png"));
        sessionsPanel.setOpaque(false);
        sessionsPanel.setLayout(new GridLayout(0, 1, 0, 4));
        formPanel.addWideToForm(sessionsPanel);
    }

    @Override
    public void refresh() {
        rebuildConnections();
        rebuildSessions();
    }

    /**
     * Rebuilds the connections list: one row per live agent connection (config id +
     * state), across every open project window.
     */
    private void rebuildConnections() {
        connectionsPanel.removeAll();
        boolean any = false;
        for (JIPipeDesktopProjectWindow window : JIPipeDesktopProjectWindow.getOpenWindows()) {
            JIPipeDesktopProjectWorkbench workbench = window.getProjectWorkbench();
            if (workbench == null) {
                continue;
            }
            AcpAgentRuntime runtime = workbench.peekAcpAgentRuntime();
            if (runtime == null) {
                // The AI panel has not been opened in this window yet: no
                // runtime, no connections to list.
                continue;
            }
            String project = projectName(window);
            for (AcpConnectionManager.LiveConnection connection : runtime.getConnections().liveConnections()) {
                connectionsPanel.add(new JLabel("Connection " + connection.configId() + " ("
                        + connection.state() + ") - " + project));
                any = true;
            }
        }
        if (!any) {
            connectionsPanel.add(emptyNote("No ACP agent connections are running in any open project"));
        }
        connectionsPanel.revalidate();
        connectionsPanel.repaint();
    }

    /**
     * Rebuilds the sessions list: one row per open session (title + id), across every
     * open project window.
     */
    private void rebuildSessions() {
        sessionsPanel.removeAll();
        boolean any = false;
        for (JIPipeDesktopProjectWindow window : JIPipeDesktopProjectWindow.getOpenWindows()) {
            JIPipeDesktopProjectWorkbench workbench = window.getProjectWorkbench();
            if (workbench == null) {
                continue;
            }
            AcpAgentRuntime runtime = workbench.peekAcpAgentRuntime();
            if (runtime == null) {
                continue;
            }
            String project = projectName(window);
            for (AcpSessionManager.OpenSession session : runtime.getSessions().openSessions()) {
                String title = session.title() != null && !session.title().isBlank()
                        ? session.title() : session.recordId();
                sessionsPanel.add(new JLabel("Session " + title + " (" + session.recordId()
                        + ") - " + project));
                any = true;
            }
        }
        if (!any) {
            sessionsPanel.add(emptyNote("No ACP sessions are open in any project"));
        }
        sessionsPanel.revalidate();
        sessionsPanel.repaint();
    }

    private static String projectName(JIPipeDesktopProjectWindow window) {
        return window.getProject() != null && window.getProject().getMetadata() != null
                && window.getProject().getMetadata().getName() != null
                ? window.getProject().getMetadata().getName() : "Untitled";
    }

    private static JLabel emptyNote(String text) {
        JLabel label = new JLabel(text);
        label.setForeground(UIManager.getColor("Label.disabledForeground"));
        return label;
    }
}
