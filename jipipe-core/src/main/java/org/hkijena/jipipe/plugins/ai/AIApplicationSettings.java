package org.hkijena.jipipe.plugins.ai;

import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.api.SetJIPipeDocumentation;
import org.hkijena.jipipe.api.parameters.JIPipeParameter;
import org.hkijena.jipipe.api.settings.JIPipeDefaultApplicationSettingsSheetCategory;
import org.hkijena.jipipe.api.settings.JIPipeDefaultApplicationsSettingsSheet;

import javax.swing.*;

/**
 * The persistence holder of the AI feature switches: whether AI functionality
 * is enabled, and which ACP agent a new session defaults to. The sheet has no
 * tree entry of its own (it is absorbed by the AI "Setup" page, which renders
 * the enable-AI toggle); the embedding model override lives in the dedicated
 * "Embedding" sheet ({@link EmbeddingApplicationSettings}).
 */
public class AIApplicationSettings extends JIPipeDefaultApplicationsSettingsSheet {

    public static final String ID = "org.hkijena.jipipe:ai";
    private boolean enableAI = true;
    private String lastAcpAgent = "";
    private boolean agentTermsAccepted = false;
    private boolean showAiDockForActiveSession = true;

    public AIApplicationSettings() {
    }

    public static AIApplicationSettings getInstance() {
        return JIPipe.getSettings().getById(ID, AIApplicationSettings.class);
    }

    @SetJIPipeDocumentation(name = "Enable AI functionality", description = "Use this setting to disable all AI-related features")
    @JIPipeParameter("enable-ai")
    public boolean isEnableAI() {
        return enableAI;
    }

    @JIPipeParameter("enable-ai")
    public void setEnableAI(boolean enableAI) {
        this.enableAI = enableAI;
    }

    @SetJIPipeDocumentation(name = "Last ACP agent", description = "The launch config id of the agent last used for a new "
            + "AI session. New sessions reuse it when possible.")
    @JIPipeParameter("last-acp-agent")
    public String getLastAcpAgent() {
        return lastAcpAgent;
    }

    @JIPipeParameter("last-acp-agent")
    public void setLastAcpAgent(String lastAcpAgent) {
        this.lastAcpAgent = lastAcpAgent;
    }

    @SetJIPipeDocumentation(name = "Agent terms accepted",
            description = "Whether the agent and automation usage terms were accepted (set by the terms dialog)")
    @JIPipeParameter("agent-terms-accepted")
    public boolean isAgentTermsAccepted() {
        return agentTermsAccepted;
    }

    @JIPipeParameter("agent-terms-accepted")
    public void setAgentTermsAccepted(boolean agentTermsAccepted) {
        this.agentTermsAccepted = agentTermsAccepted;
    }

    @SetJIPipeDocumentation(name = "Show AI dock for active session",
            description = "Whether bringing an editor tab to the front reveals its AI dock when a "
            + "session is active project-wide")
    @JIPipeParameter("show-ai-dock-for-active-session")
    public boolean isShowAiDockForActiveSession() {
        return showAiDockForActiveSession;
    }

    @JIPipeParameter("show-ai-dock-for-active-session")
    public void setShowAiDockForActiveSession(boolean showAiDockForActiveSession) {
        this.showAiDockForActiveSession = showAiDockForActiveSession;
    }

    @Override
    public JIPipeDefaultApplicationSettingsSheetCategory getDefaultCategory() {
        return JIPipeDefaultApplicationSettingsSheetCategory.General;
    }

    @Override
    public String getCategory() {
        // The AI category of the settings tree (ACP client panel plan, Task 9):
        // the AI feature settings sit under the AI store page, not in General.
        return org.hkijena.jipipe.plugins.settings.application.JIPipeDesktopAIStoreApplicationSettings.CATEGORY;
    }

    @Override
    public Icon getCategoryIcon() {
        return JIPipe.RESOURCES.getIcon16("actions/ai.png");
    }

    @Override
    public String getId() {
        return ID;
    }

    @Override
    public Icon getIcon() {
        return JIPipe.RESOURCES.getIcon16("actions/ai.png");
    }

    @Override
    public String getName() {
        return "AI";
    }

    @Override
    public String getDescription() {
        return "Settings related to AI helpers";
    }
}
