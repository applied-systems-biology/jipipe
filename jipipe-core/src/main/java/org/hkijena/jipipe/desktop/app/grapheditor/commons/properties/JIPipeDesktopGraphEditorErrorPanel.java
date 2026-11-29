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

package org.hkijena.jipipe.desktop.app.grapheditor.commons.properties;

import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.api.validation.JIPipeValidationReport;
import org.hkijena.jipipe.desktop.app.JIPipeDesktopWorkbench;
import org.hkijena.jipipe.desktop.app.JIPipeDesktopWorkbenchPanel;
import org.hkijena.jipipe.api.acp.AcpAttachment;
import org.hkijena.jipipe.api.validation.JIPipeValidationReportEntry;
import org.hkijena.jipipe.desktop.app.JIPipeDesktopProjectWorkbench;
import org.hkijena.jipipe.desktop.app.grapheditor.commons.JIPipeDesktopGraphEditorUI;
import org.hkijena.jipipe.desktop.commons.components.panels.JIPipeDesktopFormPanel;
import org.hkijena.jipipe.desktop.commons.components.validation.JIPipeDesktopUserFriendlyErrorUI;
import org.hkijena.jipipe.utils.UIUtils;

import java.awt.*;

public class JIPipeDesktopGraphEditorErrorPanel extends JIPipeDesktopWorkbenchPanel {

    private final JIPipeDesktopGraphEditorUI graphEditorUI;
    private JIPipeDesktopUserFriendlyErrorUI errorUI;

    public JIPipeDesktopGraphEditorErrorPanel(JIPipeDesktopWorkbench desktopWorkbench, JIPipeDesktopGraphEditorUI graphEditorUI) {
        super(desktopWorkbench);
        this.graphEditorUI = graphEditorUI;
        initialize();
    }

    private void initialize() {
        setLayout(new BorderLayout());

        errorUI = new JIPipeDesktopUserFriendlyErrorUI(getDesktopWorkbench(), null, JIPipeDesktopFormPanel.WITH_SCROLLING);
        errorUI.getToolBar().add(UIUtils.createButton("Clear", JIPipe.RESOURCES.getIcon16("actions/clear-brush.png"), this::clearItems));
        errorUI.getToolBar().add(UIUtils.createButton("Attach to AI chat",
                JIPipe.RESOURCES.getIcon16("actions/mail-attachment.png"), this::attachErrorsToAIChat));
        add(errorUI, BorderLayout.CENTER);
    }

    /**
     * Attaches the displayed errors to the AI chat as an inline entity (an
     * inline payload: the agent cannot look these up itself).
     */
    private void attachErrorsToAIChat() {
        if (!(getDesktopWorkbench() instanceof JIPipeDesktopProjectWorkbench projectWorkbench)) {
            return;
        }
        StringBuilder payload = new StringBuilder();
        for (JIPipeValidationReportEntry entry : errorUI.getReport()) {
            if (!payload.isEmpty()) {
                payload.append("\n\n");
            }
            payload.append("[").append(entry.getLevel()).append("] ")
                    .append(entry.getTitle());
            if (entry.getExplanation() != null && !entry.getExplanation().isBlank()) {
                payload.append(": ").append(entry.getExplanation());
            }
            if (entry.getDetails() != null && !entry.getDetails().isBlank()) {
                payload.append("\n").append(entry.getDetails().strip());
            }
        }
        if (payload.isEmpty()) {
            return;
        }
        projectWorkbench.attachToAIChat(AcpAttachment.of(AcpAttachment.Kind.Error,
                "Errors (" + errorUI.getReport().size() + ")",
                null, payload.toString()));
    }

    public void clearItems() {
        errorUI.clear();
    }

    public JIPipeDesktopGraphEditorUI getGraphEditorUI() {
        return graphEditorUI;
    }

    public void setItems(JIPipeValidationReport report) {
        errorUI.clear();
        errorUI.displayErrors(report);
        errorUI.addVerticalGlue();
    }

    public void setItems(Throwable exception) {
        errorUI.clear();
        errorUI.displayErrors(exception);
        errorUI.addVerticalGlue();
    }
}
