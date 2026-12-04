package org.hkijena.jipipe.plugins.automation;

import org.hkijena.jipipe.JIPipeJavaPlugin;
import org.hkijena.jipipe.api.JIPipeProgressInfo;
import org.hkijena.jipipe.api.automation.operations.*;
import org.hkijena.jipipe.api.automation.permissions.AutomationPermissionState;
import org.hkijena.jipipe.api.capabilities.JIPipeCapabilityProvider;
import org.hkijena.jipipe.api.capabilities.JIPipeCapabilityStatus;
import org.hkijena.jipipe.api.capabilities.JIPipeInstallHint;
import org.hkijena.jipipe.api.capabilities.JIPipeProviderKind;
import org.hkijena.jipipe.api.parameters.JIPipeParameterArchetype;
import org.hkijena.jipipe.desktop.app.automation.JIPipeDesktopMCPPermissionsEditorUI;
import org.hkijena.jipipe.plugins.automation.settings.MCPApplicationSettings;
import org.hkijena.jipipe.plugins.automation.settings.MCPPermissionStates;
import org.hkijena.jipipe.plugins.ai.AIApplicationSettings;
import org.hkijena.jipipe.api.service.JIPipeService;
import org.hkijena.jipipe.plugins.JIPipePrepackagedDefaultJavaPlugin;
import org.hkijena.jipipe.plugins.parameters.library.markup.HTMLText;
import org.hkijena.jipipe.plugins.parameters.library.primitives.list.StringList;
import org.scijava.Context;
import org.scijava.plugin.Plugin;

import java.util.Collections;
import java.util.Set;
import java.util.function.Supplier;

/**
 * Registers the built-in automation operations.
 */
@Plugin(type = JIPipeJavaPlugin.class)
public class AutomationPlugin extends JIPipePrepackagedDefaultJavaPlugin {

    @Override
    public String getName() {
        return "Automation";
    }

    @Override
    public HTMLText getDescription() {
        return new HTMLText("Provides the automation operation API for the automation layer used by external automation and diagnostics tools.");
    }

    @Override
    public StringList getDependencyCitations() {
        return new StringList();
    }

    @Override
    public String getDependencyId() {
        return "org.hkijena.jipipe:instrumentation";
    }

    @Override
    public StringList getDependencyProvides() {
        return new StringList();
    }

    @Override
    public Set<org.hkijena.jipipe.JIPipeDependency> getDependencies() {
        return Collections.emptySet();
    }

    @Override
    public void register(JIPipeService service, Context context, JIPipeProgressInfo progressInfo) {
        registerApplicationSettingsSheet(new MCPApplicationSettings());
        registerParameterType("org.hkijena.jipipe:mcp-permission-states", MCPPermissionStates.class,
                JIPipeParameterArchetype.Value, "MCP permissions",
                "User-chosen permission state per automation operation (operation id to state name)",
                JIPipeDesktopMCPPermissionsEditorUI.class);

        // Project operations
        registerAutomationOperation("list_projects", new ProjectOperations.ListProjects());
        registerAutomationOperation("list_operations", new ProjectOperations.ListOperations());
        registerAutomationOperation("create_project", new ProjectOperations.CreateProject());
        registerAutomationOperation("open_project", new ProjectOperations.OpenProject());
        registerAutomationOperation("get_server_info", new ProjectOperations.GetServerInfo());
        registerAutomationOperation("save_project", new ProjectOperations.SaveProject());
        registerAutomationOperation("get_project_metadata", new ProjectOperations.GetProjectMetadata());

        // Query operations
        registerAutomationOperation("query_compartments", new QueryOperations.QueryCompartments());
        registerAutomationOperation("query_graph", new QueryOperations.QueryGraph());
        registerAutomationOperation("query_notes", new QueryOperations.QueryNotes());
        registerAutomationOperation("query_node", new QueryOperations.QueryNode());
        registerAutomationOperation("get_parameter_diff", new QueryOperations.GetParameterDiff());
        registerAutomationOperation("query_data", new QueryOperations.QueryData());
        registerAutomationOperation("find_nodes", new QueryOperations.FindNodes());

        // Execution operations
        registerAutomationOperation("run_node", new ExecutionOperations.RunNode());
        registerAutomationOperation("run_compartment", new ExecutionOperations.RunCompartment());
        registerAutomationOperation("run_pipeline", new ExecutionOperations.RunPipeline());
        registerAutomationOperation("update_cache", new CacheOperations.UpdateCache());
        // clear_cache carries its own permission default for the same reason as
        // graph.remove_compartment: cached data may represent expensive, long-running
        // computations a user does not want the agent to discard. It forms its own
        // permission set (the Cache category, shared only with update_cache), so
        // denying or asking on cache clearing never affects modification or run grants.
        registerAutomationOperation("clear_cache", new CacheOperations.ClearCache());
        getService().getAutomation().getPermissionService()
                .setDefaultState("clear_cache", AutomationPermissionState.Ask);
        registerAutomationOperation("get_job_status", new ExecutionOperations.GetJobStatus());
        registerAutomationOperation("cancel_job", new ExecutionOperations.CancelJob());
        registerAutomationOperation("arrange_nodes", new ArrangeOperations.ArrangeNodes());

        // Modification operations
        registerAutomationOperation("add_node", new ModificationOperations.AddNode());
        registerAutomationOperation("remove_node", new ModificationOperations.RemoveNode());
        registerAutomationOperation("add_connection", new ModificationOperations.AddConnection());
        registerAutomationOperation("remove_connection", new ModificationOperations.RemoveConnection());
        registerAutomationOperation("move_node", new ModificationOperations.MoveNode());
        registerAutomationOperation("create_note", new ModificationOperations.CreateNote());
        registerAutomationOperation("set_parameter", new ModificationOperations.SetParameter());
        registerAutomationOperation("set_project_metadata", new ModificationOperations.SetProjectMetadata());
        registerAutomationOperation("add_compartment", new ModificationOperations.AddCompartment());
        registerAutomationOperation("rename_compartment", new ModificationOperations.RenameCompartment());
        // graph.remove_compartment carries its own permission default: removing a whole
        // compartment is not covered by grants of other graph edit operations. Ask is
        // already the generic fallback; the pin keeps the default explicit against a
        // future change of the generic rule.
        registerAutomationOperation("graph.remove_compartment", new CompartmentOperations.RemoveCompartment());
        getService().getAutomation().getPermissionService()
                .setDefaultState("graph.remove_compartment", AutomationPermissionState.Ask);
        // graph.disconnect_compartment carries its own permission default for the same
        // reason: severing a compartment connection cascades into other compartments
        // (visibility recompute, forced disconnects, IO interface transfer).
        registerAutomationOperation("graph.disconnect_compartment", new CompartmentOperations.DisconnectCompartment());
        getService().getAutomation().getPermissionService()
                .setDefaultState("graph.disconnect_compartment", AutomationPermissionState.Ask);

        // History operations (the project history journal's undo/redo, the same
        // inverse/forward delta semantics the editor's Ctrl+Z / Ctrl+Shift+Z use, and
        // the read-only list/diff access so an agent can compare its own history before
        // deciding to undo)
        registerAutomationOperation("undo", new HistoryOperations.Undo());
        registerAutomationOperation("redo", new HistoryOperations.Redo());
        registerAutomationOperation("list_history", new HistoryOperations.ListHistory());
        registerAutomationOperation("diff_history", new HistoryOperations.DiffHistory());
        // snapshot is the agent bookmark in the persistent document history (wave D,
        // #1419): read-only (Allow by default, Design decision 11), EDT-bound (it
        // serializes the project). The generic category fallback resolves it to Allow
        // (no setDefaultState pin needed: the read-only rule IS the contract).
        registerAutomationOperation("snapshot", new HistoryOperations.Snapshot());

        // Canvas-space operations (the placement protocol's canvas space)
        registerAutomationOperation("expand_canvas", new CanvasOperations.ExpandCanvas());
        registerAutomationOperation("crop_canvas", new CanvasOperations.CropCanvas());

        // Slot operations
        registerAutomationOperation("add_slot", new SlotOperations.AddSlot());
        registerAutomationOperation("remove_slot", new SlotOperations.RemoveSlot());

        // User path operations
        registerAutomationOperation("list_user_paths", new UserPathOperations.ListUserPaths());
        registerAutomationOperation("set_user_path", new UserPathOperations.SetUserPath());
        registerAutomationOperation("remove_user_path", new UserPathOperations.RemoveUserPath());

        // Pipeline map operations
        registerAutomationOperation("get_pipeline_map", new PipelineMapOperations.GetPipelineMap());
        registerAutomationOperation("get_segment_detail", new PipelineMapOperations.GetSegmentDetail());
        registerAutomationOperation("describe_project", new PipelineMapOperations.DescribeProject());
        registerAutomationOperation("search_nodes", new PipelineMapOperations.SearchNodes());

        // Info operations
        registerAutomationOperation("get_project_info", new InfoOperations.GetProjectInfo());
        registerAutomationOperation("get_project_report", new InfoOperations.GetProjectReport());
        registerAutomationOperation("check_fair", new InfoOperations.CheckFair());
        registerAutomationOperation("list_algorithms", new InfoOperations.ListAlgorithms());
        registerAutomationOperation("get_node_docs", new InfoOperations.GetNodeDocs());

        // Knowledge base operations (the KDB is global canon, not project data)
        registerAutomationOperation("search_knowledge", new KnowledgeOperations.SearchKnowledge());
        registerAutomationOperation("get_knowledge_entry", new KnowledgeOperations.GetKnowledgeEntry());
        registerAutomationOperation("list_knowledge_domains", new KnowledgeOperations.ListKnowledgeDomains());

        // Skill discovery operations (read-back of the skills provisioned into
        // the project work directory)
        registerAutomationOperation("list_skills", new SkillOperations.ListSkills());
        registerAutomationOperation("load_skill", new SkillOperations.LoadSkill());

        // Project initialization operations (the MCP initialization gate:
        // provisioning the agent context into the project directory)
        registerAutomationOperation("list_supported_agents",
                new ProjectInitializationOperations.ListSupportedAgents());
        registerAutomationOperation("initialize_project",
                new ProjectInitializationOperations.InitializeProject());

        // Data operations
        registerAutomationOperation("describe_data", new DataOperations.DescribeData());
        registerAutomationOperation("export_data", new DataOperations.ExportData());
        registerAutomationOperation("get_thumbnail", new DataOperations.GetThumbnail());
        registerAutomationOperation("open_data_viewer", new DataOperations.OpenDataViewer());

        // UI state operations
        registerAutomationOperation("get_ui_state", new UiStateOperations.GetUiState());
        registerAutomationOperation("navigate_to_node", new UiStateOperations.NavigateToNode());
        registerAutomationOperation("fit_to_nodes", new UiStateOperations.FitToNodes());
        registerAutomationOperation("clear_selection", new UiStateOperations.ClearSelection());

        // UI interaction operations (structured actions/docks and synthetic input)
        registerAutomationOperation("fire_action", new UiInteractionOperations.FireAction());
        registerAutomationOperation("list_ui_actions", new UiInteractionOperations.ListUiActions());
        registerAutomationOperation("set_dock_visible", new UiInteractionOperations.SetDockVisible());
        registerAutomationOperation("list_docks", new UiInteractionOperations.ListDocks());
        registerAutomationOperation("ui_probe", new UiInteractionOperations.UiProbe());
        registerAutomationOperation("ui_click", new UiInteractionOperations.UiClick());
        registerAutomationOperation("ui_drag", new UiInteractionOperations.UiDrag());
        registerAutomationOperation("ui_scroll", new UiInteractionOperations.UiScroll());
        registerAutomationOperation("ui_type_text", new UiInteractionOperations.UiTypeText());

        // Data viewer operations
        registerAutomationOperation("get_viewer_state", new ViewerOperations.GetViewerState());
        registerAutomationOperation("goto_viewer_row", new ViewerOperations.GotoViewerRow());
        registerAutomationOperation("close_viewer", new ViewerOperations.CloseViewer());

        // Diagnostics operations
        registerAutomationOperation("get_errors", new DiagnosticsOperations.GetErrors());
        registerAutomationOperation("get_log", new DiagnosticsOperations.GetLog());

        // Screenshot operations
        registerAutomationOperation("screenshot_canvas", new ScreenshotOperations.ScreenshotCanvas());
        registerAutomationOperation("screenshot_minimap", new ScreenshotOperations.ScreenshotMinimap());
        registerAutomationOperation("screenshot_ui", new ScreenshotOperations.ScreenshotUi());
        registerAutomationOperation("screenshot_window", new ScreenshotOperations.ScreenshotWindow());
        registerAutomationOperation("export_graph_image", new ScreenshotOperations.ExportGraphImage());

        // RO-Crate operations
        registerAutomationOperation("create_ro_crate", new ROCrateOperations.CreateROCrate());

        // Capability operations
        registerAutomationOperation("get_capability_status", new CapabilityOperations.GetStatus());
        registerAutomationOperation("list_capabilities", new CapabilityOperations.ListCapabilities());
        registerAutomationOperation("install_capability", new CapabilityOperations.Install());

        // Capability providers: the capability definitions themselves (ai:mcp,
        // ai:acp-client) are registered by StandardSettingsPlugin (Task 4); only
        // the providers that satisfy them are registered here.
        registerCapabilityProvider(JIPipeCapabilityProvider.builder(mcpServiceProbe())
                .kind(JIPipeProviderKind.SERVICE)
                .provides("ai:mcp")
                .installHint(JIPipeInstallHint.none())
                .build());
        // ai:acp-client
        registerCapabilityProvider(JIPipeCapabilityProvider.builder(acpClientServiceProbe())
                .kind(JIPipeProviderKind.SERVICE)
                .provides("ai:acp-client")
                .installHint(JIPipeInstallHint.none())
                .build());
        // acp:agent: at least one launchable agent (catalog-installed or
        // package distribution whose CLI is on the PATH). The probe is
        // cache-only and offline (task 15): it reads the agent catalog's
        // cache file and checks disk/PATH, never the network.
        registerCapabilityProvider(JIPipeCapabilityProvider.builder(AcpAgentCapabilityProvider.probe())
                .kind(JIPipeProviderKind.EXECUTABLE)
                .provides("acp:agent")
                .installHint(JIPipeInstallHint.none())
                .build());
    }

    /**
     * Presence probe for the {@code ai:mcp} capability: the MCP automation layer
     * is considered available when its application setting is enabled.
     */
    private static Supplier<JIPipeCapabilityStatus.State> mcpServiceProbe() {
        return () -> {
            MCPApplicationSettings settings = MCPApplicationSettings.getInstance();
            return settings != null && settings.isEnable()
                    ? JIPipeCapabilityStatus.State.AVAILABLE
                    : JIPipeCapabilityStatus.State.UNAVAILABLE;
        };
    }

    /**
     * Presence probe for the {@code ai:acp-client} capability: the ACP client
     * layer (JIPipe acting as an ACP client) is available when the AI feature
     * is enabled, mirroring the {@code ai:mcp} probe. Whether at least one
     * external agent is actually launchable is the separate {@code acp:agent}
     * capability (its probe is wired in the ACP client plan, Task 15).
     */
    private static Supplier<JIPipeCapabilityStatus.State> acpClientServiceProbe() {
        return () -> {
            AIApplicationSettings settings = AIApplicationSettings.getInstance();
            return settings != null && settings.isEnableAI()
                    ? JIPipeCapabilityStatus.State.AVAILABLE
                    : JIPipeCapabilityStatus.State.UNAVAILABLE;
        };
    }

    @Override
    public boolean isCorePlugin() {
        return true;
    }
}
