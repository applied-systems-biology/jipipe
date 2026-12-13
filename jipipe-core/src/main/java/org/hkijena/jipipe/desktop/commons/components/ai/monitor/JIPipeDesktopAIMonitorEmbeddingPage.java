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
import org.hkijena.jipipe.api.microservice.MicroserviceState;
import org.hkijena.jipipe.api.service.components.JIPipeAIServiceComponent;
import org.hkijena.jipipe.api.settings.SettingsScope;
import org.hkijena.jipipe.desktop.app.JIPipeDesktopProjectWorkbench;
import org.hkijena.jipipe.desktop.commons.components.panels.JIPipeDesktopFormPanel;
import org.hkijena.jipipe.plugins.ai.EmbeddingApplicationSettings;
import org.hkijena.jipipe.plugins.ai.environments.EmbeddingModelEnvironment;
import org.hkijena.jipipe.plugins.settings.application.JIPipeDesktopAIStoreApplicationSettings;
import org.hkijena.jipipe.utils.UIUtils;

import javax.swing.*;
import java.awt.*;

/**
 * Embedding page of the AI monitor window (#1492): the dedicated page for managing the
 * embedding model, moved here from the former Overview page. Renders the model status,
 * the model type and ID, the last error, and the start/stop controls. The embedding
 * LOG lives on the unified Logs page.
 * <p>
 * Follows the same form-based layout pattern as {@code JIPipeDesktopCacheMonitorOverviewPage}.
 */
public class JIPipeDesktopAIMonitorEmbeddingPage extends JIPipeDesktopAIMonitorPage {

    private final JLabel statusLabel = new JLabel();
    private final JLabel modelTypeLabel = new JLabel();
    private final JLabel modelIdLabel = new JLabel();
    private final JLabel errorLabel = new JLabel();
    private final JButton startButton;
    private final JButton stopButton;

    public JIPipeDesktopAIMonitorEmbeddingPage(JIPipeDesktopAIMonitorWindow window) {
        super(window);
        this.startButton = UIUtils.createButton("Start model",
                JIPipe.RESOURCES.getIcon16("actions/circle-play.png"), this::onStartModel);
        this.stopButton = UIUtils.createButton("Stop model",
                JIPipe.RESOURCES.getIcon16("actions/circle-stop.png"), this::onStopModel);
        initialize();
        refresh();
    }

    /**
     * Renders a model state to a human-readable string.
     *
     * @param status the microservice state
     * @param detail the state detail (e.g., "Idle" or "Busy")
     * @return human-readable status text
     */
    private static String renderStatus(MicroserviceState status, String detail) {
        return switch (status) {
            case Stopped -> "Not loaded";
            case Starting -> "Loading...";
            case Ready -> "Busy".equals(detail) ? "Busy" : "Ready";
            case Stopping -> "Shutting down...";
            case Failed -> "Error";
        };
    }

    private void initialize() {
        JIPipeDesktopFormPanel formPanel = new JIPipeDesktopFormPanel(JIPipeDesktopFormPanel.WITH_SCROLLING);
        add(formPanel, BorderLayout.CENTER);

        formPanel.addGroupHeader("Embedding model", JIPipe.RESOURCES.getIcon16("actions/ai-embedding.png"));
        formPanel.addToForm(statusLabel, new JLabel("Status"));
        formPanel.addToForm(modelTypeLabel, new JLabel("Model type"));
        formPanel.addToForm(modelIdLabel, new JLabel("Model ID"));
        formPanel.addToForm(errorLabel, new JLabel("Last error"));
        formPanel.addToForm(new JLabel("Start the embedding model"), startButton);
        formPanel.addToForm(new JLabel("Stop the embedding model"), stopButton);
    }

    private void onStartModel() {
        JIPipeAIServiceComponent aiService = JIPipe.getInstance().getAiService();
        if (!aiService.hasConfiguredAndReadyEmbeddingModel()) {
            openAISetup();
            return;
        }
        aiService.tryStartEmbeddingModel();
    }

    private void onStopModel() {
        JIPipe.getInstance().getAiService().tryStopEmbeddingModel();
    }

    private void openAISetup() {
        if (getDesktopWorkbench() instanceof JIPipeDesktopProjectWorkbench projectWorkbench) {
            projectWorkbench.openSettingsSection(SettingsScope.APPLICATION,
                    JIPipeDesktopAIStoreApplicationSettings.ID);
        }
    }

    @Override
    public void refresh() {
        JIPipeAIServiceComponent aiService = JIPipe.getInstance().getAiService();
        MicroserviceState status = aiService.getEmbeddingModelStatus();
        String detail = aiService.getEmbeddingModelService().getStateDetail();

        statusLabel.setText(renderStatus(status, detail));

        EmbeddingApplicationSettings settings = EmbeddingApplicationSettings.getInstance();
        EmbeddingModelEnvironment environment = settings.getEmbeddingModelEnvironment();
        modelTypeLabel.setText(environment.getInfo());

        String modelId = aiService.getModelId();
        if (modelId == null) {
            modelId = environment.deriveModelId();
        }
        modelIdLabel.setText(modelId != null ? modelId : "N/A");

        String error = aiService.getEmbeddingModelError();
        errorLabel.setText(error != null ? error : "None");
        if (error != null) {
            errorLabel.setForeground(Color.RED);
        } else {
            errorLabel.setForeground(UIManager.getColor("Label.foreground"));
        }

        startButton.setEnabled(status == MicroserviceState.Stopped || status == MicroserviceState.Failed);
        stopButton.setEnabled(status == MicroserviceState.Ready);
    }
}
