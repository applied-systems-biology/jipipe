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

package org.hkijena.jipipe.plugins.settings;

import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.JIPipeJavaPlugin;
import org.hkijena.jipipe.api.JIPipeProgressInfo;
import org.hkijena.jipipe.api.capabilities.JIPipeCapability;
import org.hkijena.jipipe.api.capabilities.JIPipeCapabilityDomain;
import org.hkijena.jipipe.api.parameters.JIPipeParameterArchetype;
import org.hkijena.jipipe.api.service.JIPipeService;
import org.hkijena.jipipe.api.shortcuts.JIPipeShortcutActions;
import org.hkijena.jipipe.desktop.app.settings.JIPipeDesktopAppearanceSection;
import org.hkijena.jipipe.desktop.app.settings.JIPipeDesktopRawSettingsSection;
import org.hkijena.jipipe.desktop.app.settings.JIPipeDesktopSettingsTab;
import org.hkijena.jipipe.desktop.app.settings.ai.JIPipeDesktopAISettingsStorePage;
import org.hkijena.jipipe.api.environments.JIPipeEnvironmentArchetype;
import org.hkijena.jipipe.plugins.JIPipePrepackagedDefaultJavaPlugin;
import org.hkijena.jipipe.plugins.ai.AIApplicationSettings;
import org.hkijena.jipipe.plugins.ai.EmbeddingApplicationSettings;
import org.hkijena.jipipe.plugins.nodejs.NodeJsEnvironment;
import org.hkijena.jipipe.plugins.nodejs.NodeJsEnvironmentList;
import org.hkijena.jipipe.plugins.nodejs.OptionalNodeJsEnvironment;
import org.hkijena.jipipe.plugins.nodejs.setup.NodeJsEnvironmentFromSystemSetupTool;
import org.hkijena.jipipe.plugins.settings.application.JIPipeDesktopExternalSoftwareApplicationSettings;
import org.hkijena.jipipe.plugins.parameters.library.markup.HTMLText;
import org.hkijena.jipipe.plugins.parameters.library.primitives.list.StringList;
import org.hkijena.jipipe.plugins.settings.application.*;
import org.hkijena.jipipe.plugins.settings.project.JIPipeDataStorageProjectSettings;
import org.hkijena.jipipe.plugins.settings.project.JIPipeDefaultEnvironmentsProjectSettings;
import org.scijava.Context;
import org.scijava.plugin.Plugin;

import java.util.List;

/**
 * Extension that provides all JIPipe included settings sheets
 */
@Plugin(type = JIPipeJavaPlugin.class)
public class StandardSettingsPlugin extends JIPipePrepackagedDefaultJavaPlugin {

    @Override
    public StringList getDependencyCitations() {
        return new StringList();
    }

    @Override
    public String getName() {
        return "Standard settings";
    }

    @Override
    public HTMLText getDescription() {
        return new HTMLText("Provides a collection of settings sheets");
    }

    @Override
    public String getDependencyId() {
        return "org.hkijena.jipipe:settings";
    }

    @Override
    public StringList getDependencyProvides() {
        return new StringList();
    }

    @Override
    public void register(JIPipeService service, Context context, JIPipeProgressInfo progressInfo) {
        registerParameterType("jipipe:settings:downloads:downloader-environment", JIPipeDownloadsApplicationSettings.DownloadEnvironment.class, JIPipeParameterArchetype.Value, "Downloader process", "A downloader process");
        registerEnumParameterType("settings:" + JIPipeFileChooserApplicationSettings.ID + ":file-chooser-type",
                JIPipeFileChooserApplicationSettings.FileChooserType.class,
                "File chooser type",
                "Type of file chooser");
        registerParameterType("jipipe:settings:projects:new-project-template",
                JIPipeProjectDefaultsApplicationSettings.ProjectTemplateEnum.class,
                JIPipeParameterArchetype.Value, null,
                null,
                "New project template",
                "Template for new projects",
                null);


        //General
        registerApplicationSettingsSheet(new JIPipeDownloadsApplicationSettings());
        registerApplicationSettingsSheet(new JIPipeRuntimeApplicationSettings());
        registerApplicationSettingsSheet(new JIPipeProjectDefaultsApplicationSettings());
        registerApplicationSettingsSheet(new JIPipeDesktopExternalSoftwareApplicationSettings());
        registerEnvironment(NodeJsEnvironment.ENVIRONMENT_ID,
                JIPipeEnvironmentArchetype.Base,
                NodeJsEnvironment.class,
                OptionalNodeJsEnvironment.class,
                NodeJsEnvironmentList.class,
                "Node.js",
                "The Node.js runtime (the npx launcher next to it is used for ACP package agents)",
                JIPipe.RESOURCES.getIcon16("apps/utilities-terminal.png"),
                new NodeJsEnvironmentFromSystemSetupTool());
        registerApplicationSettingsSheet(new JIPipeBackupApplicationSettings());
        registerApplicationSettingsSheet(new JIPipeHistoryJournalApplicationSettings());
        registerApplicationSettingsSheet(new JIPipeExtensionApplicationSettings());
        registerApplicationSettingsSheet(new JIPipeNodeTemplateApplicationSettings());
        registerApplicationSettingsSheet(new JIPipeProjectAuthorsApplicationSettings());
        registerApplicationSettingsSheet(new JIPipeDefaultEnvironmentsApplicationSettings());
        registerApplicationSettingsSheet(new JIPipeHardwareAccelerationApplicationSettings());
        registerApplicationSettingsSheet(new JIPipeAutoSaveApplicationSettings());
        registerApplicationSettingsSheet(new JIPipeProjectIOApplicationSettings());
        registerApplicationSettingsSheet(new JIPipeNodeSearchApplicationSettings());
        // The "Reset usage data" button of the Node search sheet (its parameter
        // type carries no configuration; the editor is the action).
        registerParameterEditor(NodeUsageResetParameter.class, NodeUsageResetDesktopParameterEditorUI.class);

        // UI
        registerApplicationSettingsSheet(new JIPipeGeneralUIApplicationSettings());
        registerApplicationSettingsSheet(new JIPipeNotificationUIApplicationSettings());
        registerApplicationSettingsSheet(new JIPipeGraphEditorUIApplicationSettings());
        registerApplicationSettingsSheet(new JIPipeTableViewerUIApplicationSettings());
        registerApplicationSettingsSheet(new JIPipeFileChooserApplicationSettings());

        // Merged Appearance / Accessibility / Keyboard sections (Task 19). Their
        // content is composed of the general UI and file chooser sheets (see
        // AppearanceSectionModel); the sheets below are the registration anchors
        // that make the sections first-class in the tree and the persistence.
        registerApplicationSettingsSheet(new JIPipeDesktopAppearanceApplicationSettings());
        registerApplicationSettingsSheet(new JIPipeDesktopAccessibilityApplicationSettings());
        registerApplicationSettingsSheet(new JIPipeDesktopKeyboardApplicationSettings());
        // The code editor settings (#1124): a plain registered sheet in the
        // Appearance & accessibility category (single knob set, standard form;
        // the merged-page composition is for combining multiple sheets).
        registerApplicationSettingsSheet(new org.hkijena.jipipe.plugins.settings.application.JIPipeDesktopCodeEditorApplicationSettings());
        // The core catalog of keyboard shortcut actions (graph editor tools,
        // editor-level actions, context actions, project menu accelerators)
        JIPipeShortcutActions.registerCore();
        JIPipeDesktopAppearanceSection.registerCompositions();

        // Raw settings editor (Task 20): an anchor sheet plus the
        // merged-section registration that replaces its form with the raw table.
        registerApplicationSettingsSheet(new JIPipeDesktopRawSettingsApplicationSettings());
        JIPipeDesktopRawSettingsSection.registerRawSection();

        // AI (ACP client panel plan, Task 9): the AI store page gets its own
        // category. The store is a seed-exempt placeholder sheet whose form is
        // replaced by the merged store page; the AI feature sheet
        // (org.hkijena.jipipe:ai) and the MCP server sheet
        // (org.hkijena.jipipe:mcp) keep their own sections under the same
        // category (their getCategory() was moved), so every existing MCP
        // setting stays reachable and their deep links keep working. The
        // store page does not own the MCP sheet's knobs, so it is NOT
        // absorbed (absorption would remove its tree entry). The AI feature
        // sheet IS absorbed: its enable-AI knob renders on the Setup page
        // and the embedding override moved to the dedicated Embedding sheet.
        registerApplicationSettingsSheet(new JIPipeDesktopAIStoreApplicationSettings());
        JIPipeDesktopSettingsTab.registerMergedPage(JIPipeDesktopAIStoreApplicationSettings.ID, JIPipeDesktopAISettingsStorePage.PAGE_AI_STORE);
        registerApplicationSettingsSheet(new AIApplicationSettings());
        JIPipeDesktopSettingsTab.registerAbsorbedSheet(AIApplicationSettings.ID);
        registerApplicationSettingsSheet(new EmbeddingApplicationSettings());

        // Data
        registerApplicationSettingsSheet(new JIPipeDefaultResultImporterApplicationSettings());
        registerApplicationSettingsSheet(new JIPipeDefaultCacheDisplayApplicationSettings());
        registerApplicationSettingsSheet(new JIPipeGeneralDataApplicationSettings());
        registerApplicationSettingsSheet(new JIPipeDataExporterApplicationSettings());

        // Project
        registerProjectSettingsSheet(JIPipeDataStorageProjectSettings.class);
        registerProjectSettingsSheet(JIPipeDefaultEnvironmentsProjectSettings.class);

        // Capability registry: the core domains and capability definitions
        registerCapabilityDomains();
    }

    /**
     * Registers the core capability domains and the capability definitions
     * they own. The providers that satisfy these capabilities are registered
     * by the feature plugins (see the capability-system plan, Tasks 5, 7, 8
     * and 12); this method only declares the definitions, so the registry can
     * resolve the requirement graph even before any provider is present.
     * <p>
     * Re-registering the same id with an equal definition is ignored, so this
     * is safe to call more than once.
     */
    private void registerCapabilityDomains() {
        registerCapabilityDomain(new JIPipeCapabilityDomain("ai", "AI", "AI capabilities and helper services", "actions/ai.png"));
        registerCapabilityDomain(new JIPipeCapabilityDomain("acp", "Agents", "External AI agents connected through ACP", "actions/ai.png"));

        // Distinct, existing 32 px icons per capability (the shared
        // actions/ai.png has no 32 px variant and read as a "?" placeholder).
        registerCapability(new JIPipeCapability("ai:embedding", "ai", "Embedding",
                "Embedding model for semantic search", "actions/ai-embedding.png", List.of()));
        registerCapability(new JIPipeCapability("ai:mcp", "ai", "MCP",
                "MCP service exposing JIPipe operations to agents", "actions/ai-mcp.png", List.of("ai:embedding")));
        registerCapability(new JIPipeCapability("ai:acp-client", "ai", "ACP client",
                "JIPipe acting as an ACP client for external agents", "actions/ai-chat.png", List.of("ai:mcp")));
        registerCapability(new JIPipeCapability("acp:agent", "acp", "Agent",
                "An external AI agent connected through ACP", "actions/ai-chat.png", List.of()));
    }

    @Override
    public boolean isCorePlugin() {
        return true;
    }

    @Override
    public void postprocess(JIPipeProgressInfo progressInfo) {
        super.postprocess(progressInfo);
        // One-time migration of the stale persisted file dialog default
        // (#1471): runs after the single settings load of the startup and
        // before any window opens. No-op on fresh installations and after
        // the first run (guarded by the persisted marker).
        JIPipeFileChooserApplicationSettings.getInstance().migrateStaleDefault();
        // Persist the migration result (the marker, plus the rewritten type
        // when it applied) through the regular settings save, so the
        // migration does not depend on the next user-initiated save.
        JIPipe.autoSaveSettings();
    }

}
