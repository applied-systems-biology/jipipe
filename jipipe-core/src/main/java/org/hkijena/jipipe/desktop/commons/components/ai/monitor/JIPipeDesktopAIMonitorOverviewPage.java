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
import org.hkijena.jipipe.api.settings.SettingsScope;
import org.hkijena.jipipe.desktop.app.JIPipeDesktopProjectWorkbench;
import org.hkijena.jipipe.desktop.commons.components.ai.statusbar.JIPipeDesktopAIStatusGraph;
import org.hkijena.jipipe.desktop.commons.components.panels.JIPipeDesktopFormPanel;
import org.hkijena.jipipe.plugins.settings.application.JIPipeDesktopAIStoreApplicationSettings;
import org.hkijena.jipipe.utils.UIUtils;

import javax.swing.*;
import java.awt.*;

/**
 * Overview page of the AI monitor window (#1492): ONLY the AI activity graph (the same
 * timeline the status bar item renders, larger and with the phase legend) and the link
 * to the AI setup page. The embedding model management lives on the dedicated Embedding
 * page; the AI-related logs live on the unified Logs page.
 * <p>
 * Follows the same form-based layout pattern as {@code JIPipeDesktopCacheMonitorOverviewPage}.
 */
public class JIPipeDesktopAIMonitorOverviewPage extends JIPipeDesktopAIMonitorPage {

    public JIPipeDesktopAIMonitorOverviewPage(JIPipeDesktopAIMonitorWindow window) {
        super(window);
        initialize();
    }

    private void initialize() {
        JIPipeDesktopFormPanel formPanel = new JIPipeDesktopFormPanel(JIPipeDesktopFormPanel.WITH_SCROLLING);
        add(formPanel, BorderLayout.CENTER);

        // Activity graph: the same timeline the status bar item renders, larger and with
        // the phase legend (mirrors the source implementation's overview page).
        JIPipeDesktopAIStatusGraph activityGraph = new JIPipeDesktopAIStatusGraph(12, true);
        activityGraph.setShowLegend(true);
        activityGraph.setPreferredSize(new Dimension(400, 200));
        activityGraph.setBorder(UIUtils.createControlBorder());
        activityGraph.startRepaintTimer();
        // ACP data only exists for a project workbench (the monitor can also
        // host other workbenches): no supplier, no ACP badge and no ACP
        // status entries there.
        if (getDesktopWorkbench() instanceof JIPipeDesktopProjectWorkbench projectWorkbench) {
            activityGraph.setAcpActivitySupplier(projectWorkbench::getAcpActivitySnapshot);
        }
        formPanel.addWideToForm(activityGraph);

        // The link to the AI setup page (the capability cards).
        formPanel.addGroupHeader("AI setup", JIPipe.RESOURCES.getIcon16("actions/configure.png"));
        formPanel.addWideToForm(UIUtils.createButton("Open AI setup",
                JIPipe.RESOURCES.getIcon16("actions/configure.png"), this::openAISetup));
    }

    private void openAISetup() {
        if (getDesktopWorkbench() instanceof JIPipeDesktopProjectWorkbench projectWorkbench) {
            // The AI Setup page (the capability cards). The org.hkijena.jipipe:ai
            // sheet is absorbed: deep links to it fall back to the default
            // selection with only a log warning.
            projectWorkbench.openSettingsSection(SettingsScope.APPLICATION,
                    JIPipeDesktopAIStoreApplicationSettings.ID);
        }
    }

    @Override
    public void refresh() {
        // The graph repaints on its own timer; the setup link is static.
    }
}
