package org.hkijena.jipipe.launcher.commands;

import net.imagej.ImageJ;
import org.hkijena.jipipe.JIPipe;
import org.hkijena.jipipe.JIPipeGUICommand;
import org.hkijena.jipipe.api.JIPipeApplicationIdentity;
import org.hkijena.jipipe.api.JIPipeProgressInfo;
import org.hkijena.jipipe.api.automation.endpoint.AutomationInstanceEndpoint;
import org.hkijena.jipipe.api.automation.endpoint.MCPBrokerClient;
import org.hkijena.jipipe.api.automation.endpoint.MCPProjectEntry;
import org.hkijena.jipipe.api.automation.endpoint.ProjectSource;
import org.hkijena.jipipe.api.automation.permissions.AutomationPermissionService;
import org.hkijena.jipipe.api.automation.permissions.AutomationPermissionState;
import org.hkijena.jipipe.desktop.app.automation.JIPipeDesktopMCPIntegration;
import org.hkijena.jipipe.desktop.JIPipeDesktop;
import org.hkijena.jipipe.desktop.app.JIPipeDesktopProjectWindow;
import org.hkijena.jipipe.desktop.commons.components.ai.JIPipeDesktopAgentTermsDialog;
import org.hkijena.jipipe.desktop.commons.events.WindowClosedEvent;
import org.hkijena.jipipe.desktop.commons.events.WindowClosedEventListener;
import org.hkijena.jipipe.desktop.commons.events.WindowOpenedEvent;
import org.hkijena.jipipe.desktop.commons.events.WindowOpenedEventListener;
import org.hkijena.jipipe.plugins.ai.AIApplicationSettings;
import org.hkijena.jipipe.plugins.automation.settings.MCPApplicationSettings;

import javax.swing.*;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

public class GuiCommand {

    /**
     * Single-threaded daemon executor for the whole MCP lifecycle: startup, project
     * pushes, and shutdown run serialized here. The startup alone can block for up to
     * 30 seconds (broker health poll plus HTTP calls with 10-30 second timeouts), so it
     * must never run on the EDT that receives the window events triggering it.
     */
    private static final ExecutorService MCP_EXECUTOR = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "JIPipe-MCP-Lifecycle");
        thread.setDaemon(true);
        return thread;
    });

    /**
     * How long {@link #shutdownMcpThenExit()} waits for the queued shutdown before the
     * application exits anyway (the broker also reaps dead instance PIDs).
     */
    private static final int MCP_SHUTDOWN_AWAIT_SECONDS = 10;

    private static volatile McpCliOptions mcpOptions = McpCliOptions.parse(List.of());
    private static volatile MCPBrokerClient mcpBrokerClient;
    private static volatile Future<?> mcpStartupTask;

    /**
     * Pure parser for the {@code --mcp} CLI arguments (delegates to {@link McpCliOptions}).
     */
    public static McpCliOptions parseMcpArgs(List<String> args) {
        return McpCliOptions.parse(args);
    }

    /**
     * Extracts the {@code --display-mode} launch argument (work item #1372) and applies
     * it to the application identity. The Rust launcher starts the packaged app as
     * {@code JIPipeLauncher --display-mode=...}; this default GUI path runs the GUI
     * command without SciJava argument parsing, so the argument must be picked up here -
     * before anything reads the identity (the window title and the profile directory
     * derive from it). Both the {@code --display-mode=&lt;mode&gt;} and
     * {@code --display-mode &lt;mode&gt;} forms are accepted; consumed arguments are
     * removed from the list. Unknown modes fail with a descriptive exception.
     *
     * @param argsList the mutable argument list (consumed arguments are removed)
     * @return the applied mode, or null if the list contains no display mode
     */
    static JIPipeApplicationIdentity.DisplayMode applyDisplayModeFromArgs(List<String> argsList) {
        JIPipeApplicationIdentity.DisplayMode applied = null;
        for (int i = 0; i < argsList.size(); ) {
            String arg = argsList.get(i);
            if (arg.startsWith("--display-mode=")) {
                applied = applyDisplayMode(arg.substring("--display-mode=".length()));
                argsList.remove(i);
            } else if (arg.equals("--display-mode")) {
                if (i + 1 >= argsList.size()) {
                    throw new IllegalArgumentException("--display-mode requires a value (stable, volvox, explicit)");
                }
                applied = applyDisplayMode(argsList.get(i + 1));
                argsList.remove(i);
                argsList.remove(i);
            } else {
                ++i;
            }
        }
        return applied;
    }

    private static JIPipeApplicationIdentity.DisplayMode applyDisplayMode(String value) {
        JIPipeApplicationIdentity.DisplayMode mode = JIPipeApplicationIdentity.parseMode(value);
        JIPipeApplicationIdentity.apply(mode);
        return mode;
    }


    public static MCPBrokerClient getMcpBrokerClient() {
        return mcpBrokerClient;
    }

    public static void startGui(List<String> argsList) {
        // The display mode must be applied before anything reads the identity
        // (window title, profile directory) - work item #1372.
        applyDisplayModeFromArgs(argsList);
        mcpOptions = McpCliOptions.parse(argsList);
        // The lifecycle hooks route the MCP start/stop requests of the AI monitor and the
        // "Enable MCP" settings toggle through this class's MCP executor (the lifecycle
        // owner). Installed before the GUI starts; never blocks the caller.
        JIPipeDesktopMCPIntegration.setLifecycleHooks(new JIPipeDesktopMCPIntegration.LifecycleHooks() {
            @Override
            public void startMcpAsync() {
                startMcpFromHooks();
            }

            @Override
            public void stopMcpAsync() {
                stopMcpFromHooks();
            }

            @Override
            public void reconnectMcpAsync() {
                reconnectMcpFromHooks();
            }
        });
        List<String> remainingArgs = new ArrayList<>();
        for (int i = 0; i < argsList.size(); i++) {
            // MCP arguments are consumed as a block (single source of truth in McpCliOptions).
            int consumed = McpCliOptions.consumedCount(argsList, i);
            if (consumed > 0) {
                i += consumed - 1;
                continue;
            }
            remainingArgs.add(argsList.get(i));
        }

        if (!remainingArgs.isEmpty()) {
            JIPipeDesktop.tryAddOpenProjectOnLoad(remainingArgs.getLast());
        }

        final ImageJ ij = new ImageJ();
        final WindowWatcher windowWatcher = new WindowWatcher();
        SwingUtilities.invokeLater(() -> ij.command().run(JIPipeGUICommand.class, true));
    }

    /**
     * Starts the MCP automation layer on the first window (when requested via {@code --mcp}
     * or the enable setting): CLI permission overrides, instance
     * endpoint, broker connection, registration. Runs on the MCP background executor (see
     * {@link #startMcpIfNeededAsync()}), never on the EDT. Every failure is logged and
     * never crashes the GUI startup.
     * <p>
     * The whole layer is gated behind the AI feature toggle ({@code enable-ai}): the AI
     * toggle is the absolute "no AI" opt-out, so with the AI feature disabled nothing
     * starts and one info line is logged, regardless of {@code --mcp} or the
     * enable setting (see {@link #isAiFeatureEnabled()}). The same gate blocks a
     * paused-resume in {@link #startMcpFromHooks()} and is applied live by the
     * {@code enable-ai} subscriber of {@link WindowWatcher}.
     * <p>
     * A {@code --mcp <port>} override applies to the broker SPAWN only: {@link MCPBrokerClient}
     * passes the port to the spawned broker process, while a broker that is already reachable
     * through the discovery file is connected to regardless of the requested port (see
     * {@link MCPBrokerClient#ensureConnected}).
     *
     * @param projectSnapshot the open project windows, snapshotted on the EDT by the
     *                        submitter (the window set is EDT-confined)
     */
    private static synchronized void startMcpIfNeeded(List<MCPProjectEntry> projectSnapshot) {
        if (mcpBrokerClient != null) {
            return;
        }
        if (!isMcpStartRequested()) {
            return;
        }
        if (!isAiFeatureEnabled()) {
            System.err.println("MCP stays off: the AI feature is disabled "
                    + "(enable 'AI functionality' in the settings to use MCP)");
            return;
        }
        JIPipeDesktopMCPIntegration.markStarting();
        try {
            // CLI overrides are applied non-persistently to the shared permission service
            // (JIPipeAutomationServiceComponent, reachable from the endpoint, the GUI
            // launcher, and the automation permission UI).
            AutomationPermissionService permissions = JIPipe.getAutomation().getPermissionService();
            if (!mcpOptions.allowIds().isEmpty()) {
                permissions.setCliOverride(AutomationPermissionState.Allow, mcpOptions.allowIds());
            }
            if (!mcpOptions.denyIds().isEmpty()) {
                permissions.setCliOverride(AutomationPermissionState.Deny, mcpOptions.denyIds());
            }
            // Task 13 wiring: the endpoint serves the global operation registry and the
            // desktop integration is the real dispatch (project resolution, EDT
            // marshalling, ask bubble, operation log, screenshot source). The endpoint is
            // tracked by the integration (getEndpoint): resume recreates it, so this
            // startup reference must never be reused for shutdown.
            AutomationInstanceEndpoint startupEndpoint = JIPipeDesktopMCPIntegration.createEndpoint();
            startupEndpoint.start();
            // The CLI --mcp port overrides the settings port for the spawn; without it the
            // settings port (default 8781) is used.
            int brokerPort;
            if (mcpOptions.port() != null) {
                brokerPort = mcpOptions.port();
            } else {
                brokerPort = MCPApplicationSettings.getInstance() != null
                        ? MCPApplicationSettings.getInstance().getPort() : 8781;
            }
            MCPBrokerClient client = new MCPBrokerClient(MCPBrokerClient.defaultSpawner(), brokerPort);
            client.setEndpoint(startupEndpoint);
            client.setProjectSource(() -> projectSnapshot);
            mcpBrokerClient = client;
            JIPipeDesktopMCPIntegration.install(startupEndpoint, client);
            client.ensureConnected(new JIPipeProgressInfo());
            client.register();
            System.err.println("MCP broker connected at " + client.getBaseUrl());
        } catch (Exception e) {
            System.err.println("MCP automation layer failed to start: " + e.getMessage());
            shutdownMcp();
        }
    }

    /**
     * Whether MCP is currently requested: the {@code --mcp} flag of this launch or
     * the enable setting. Fail-closed: an unreadable settings
     * registry counts as not requested (logged).
     */
    private static boolean isMcpStartRequested() {
        try {
            return mcpOptions.requested()
                    || (MCPApplicationSettings.getInstance() != null
                    && MCPApplicationSettings.getInstance().isEnable());
        } catch (Exception e) {
            System.err.println("MCP automation layer unavailable: " + e.getMessage());
            return false;
        }
    }

    /**
     * Whether the AI feature is enabled ({@code AIApplicationSettings#isEnableAI()}). The
     * AI toggle is the absolute "no AI" opt-out and gates the whole MCP layer: while it
     * is off, no MCP layer is started or resumed, because MCP is an AI feature.
     * Fail-closed: an unreadable setting counts as disabled (logged).
     */
    private static boolean isAiFeatureEnabled() {
        try {
            AIApplicationSettings aiSettings = AIApplicationSettings.getInstance();
            return aiSettings != null && aiSettings.isEnableAI();
        } catch (Exception e) {
            System.err.println("AI setting unavailable: " + e.getMessage());
            return false;
        }
    }

    /**
     * Snapshots the open project windows on the EDT (the window set is EDT-confined) and
     * pushes the snapshot to the broker on the MCP executor: the event thread stays cheap
     * and the POST is serialized with the other MCP tasks.
     */
    private static void submitMcpProjectPush() {
        List<MCPProjectEntry> projects = ProjectSource.openWindows().getProjects();
        MCP_EXECUTOR.execute(loggedMcpTask("project update", () -> pushMcpProjects(projects)));
    }

    private static void pushMcpProjects(List<MCPProjectEntry> projects) {
        MCPBrokerClient client = mcpBrokerClient;
        if (client == null) {
            return;
        }
        try {
            client.updateProjects(projects);
        } catch (Exception e) {
            System.err.println("MCP project update failed: " + e.getMessage());
        }
    }

    /**
     * Submits {@link #startMcpIfNeeded(List)} to the MCP executor: the startup (broker
     * health poll up to 30 seconds plus HTTP calls) must never run on the EDT, where it
     * would freeze first-window construction. The single executor serializes startup,
     * project updates, and shutdown to keep them ordered.
     */
    private static void startMcpIfNeededAsync() {
        if (mcpBrokerClient != null) {
            return;
        }
        List<MCPProjectEntry> projectSnapshot = ProjectSource.openWindows().getProjects();
        mcpStartupTask = MCP_EXECUTOR.submit(loggedMcpTask("startup",
                () -> startMcpIfNeeded(projectSnapshot)));
    }

    /**
     * The lifecycle hook start path (called by the AI monitor and the "Enable MCP"
     * settings toggle; never blocks the caller): a stopped layer starts on the MCP
     * executor, a paused layer resumes (fresh endpoint, re-register). A running layer
     * is left alone. Marshals to the EDT when needed: the startup snapshots the open
     * project windows, and the window set is EDT-confined.
     * <p>
     * The AI feature gate applies here too: with the AI feature disabled, a paused
     * layer is not resumed (an AI-off state must not bring MCP back). A resume that is
     * already mid-flight is harmless: the AI-off stop is a pause, ordered behind it on
     * the same lifecycle executor.
     */
    private static void startMcpFromHooks() {
        if (!SwingUtilities.isEventDispatchThread()) {
            SwingUtilities.invokeLater(GuiCommand::startMcpFromHooks);
            return;
        }
        if (mcpBrokerClient != null) {
            JIPipeDesktopMCPIntegration integration = JIPipeDesktopMCPIntegration.getActive();
            if (integration != null && integration.isPaused()) {
                if (!isAiFeatureEnabled()) {
                    System.err.println("MCP stays paused: the AI feature is disabled");
                    return;
                }
                integration.resumeAsync();
            }
            return;
        }
        startMcpIfNeededAsync();
    }

    /**
     * The lifecycle hook stop path (pause semantics: unregister and endpoint stop; the
     * broker stays alive for other instances, so a later start resumes). A stopped or
     * starting layer is left alone (a startup failure cleans up itself). Runs on any
     * thread; the pause runs on the integration's lifecycle executor.
     */
    private static void stopMcpFromHooks() {
        JIPipeDesktopMCPIntegration integration = JIPipeDesktopMCPIntegration.getActive();
        if (integration != null) {
            integration.pauseAsync();
        }
    }

    /**
     * The lifecycle hook reconnect path (called by the AI monitor after a token
     * rotation; never blocks the caller): re-establishes the broker connection without
     * stopping the layer. With no client (layer not started), this delegates to the
     * startup path. A paused layer is resumed instead (its endpoint must not be
     * registered while stopped); the pause unregistration already cleared the client's
     * connection state, so the resume connect re-runs the full discovery path. Otherwise
     * the current windows are snapshotted here (the window set is EDT-confined) and the
     * reconnect runs on the MCP executor, serialized with the other MCP tasks.
     */
    private static void reconnectMcpFromHooks() {
        if (!SwingUtilities.isEventDispatchThread()) {
            SwingUtilities.invokeLater(GuiCommand::reconnectMcpFromHooks);
            return;
        }
        if (mcpBrokerClient == null) {
            startMcpIfNeededAsync();
            return;
        }
        JIPipeDesktopMCPIntegration integration = JIPipeDesktopMCPIntegration.getActive();
        if (integration != null && integration.isPaused()) {
            startMcpFromHooks();
            return;
        }
        List<MCPProjectEntry> projectSnapshot = ProjectSource.openWindows().getProjects();
        MCP_EXECUTOR.execute(loggedMcpTask("reconnect", () -> reconnectMcp(projectSnapshot)));
    }

    /**
     * The reconnect sequence on the MCP executor, mirroring the startup path after
     * connect (register, then push the current window list): the invalidated client
     * re-runs the full discovery, and a 401 from the old-token broker deletes the stale
     * discovery file and spawns a fresh broker with the rotated token. Failures are
     * logged and non-fatal.
     */
    private static void reconnectMcp(List<MCPProjectEntry> projectSnapshot) {
        MCPBrokerClient client = mcpBrokerClient;
        if (client == null) {
            return;
        }
        try {
            client.invalidateConnection();
            client.ensureConnected(new JIPipeProgressInfo());
            client.register();
            System.err.println("MCP broker reconnected at " + client.getBaseUrl());
            client.updateProjects(projectSnapshot);
        } catch (Exception e) {
            System.err.println("MCP reconnect failed: " + e.getMessage());
        } finally {
            // The broker URL may have changed without any other lifecycle transition.
            JIPipeDesktopMCPIntegration.emitStatus();
        }
    }

    /**
     * The "Enable MCP" settings toggle, applied live: on requires the agent terms (a
     * declined ask reverts the setting without starting the layer), then starts the
     * layer (a no-op when it already runs); off pauses it (unregister and endpoint
     * stop; the broker stays alive). Runs on the EDT (the parameter change event
     * source).
     */
    private static void onEnableSettingChanged(boolean enabled) {
        if (enabled) {
            if (!JIPipeDesktopAgentTermsDialog.ensureAccepted(null)) {
                // Declined: revert without starting the layer. The setter write
                // fires no change event, so this cannot recurse into this method.
                MCPApplicationSettings settings = MCPApplicationSettings.getInstance();
                if (settings != null) {
                    settings.setEnable(false);
                    JIPipe.getSettings().saveLater();
                }
                return;
            }
            startMcpFromHooks();
        } else {
            stopMcpFromHooks();
        }
    }

    /**
     * The "Enable AI functionality" settings toggle, applied live: the AI feature is the
     * absolute "no AI" opt-out, so off stops the MCP layer (pause semantics, the same as
     * the enable-off path), and on restarts it only when MCP itself is currently
     * requested ({@link #isMcpStartRequested()}: the {@code --mcp} flag or
     * the enable setting). The explicit requested check is needed because the start
     * hook's paused-resume branch does not consult the enable setting: without it, an
     * AI-on toggle would resume a layer the user explicitly stopped with "Enable MCP"
     * off. Runs on the EDT (the parameter change event source).
     */
    private static void onAiSettingChanged(boolean aiEnabled) {
        if (aiEnabled) {
            if (isMcpStartRequested()) {
                startMcpFromHooks();
            }
        } else {
            stopMcpFromHooks();
        }
    }

    /**
     * Wraps an MCP task so that anything thrown on the executor thread is logged: a
     * failure must never kill the thread silently without a trace.
     */
    private static Runnable loggedMcpTask(String name, Runnable task) {
        return () -> {
            try {
                task.run();
            } catch (Throwable t) {
                String message = t.getMessage() != null ? t.getMessage() : t.getClass().getName();
                System.err.println("MCP background task '" + name + "' crashed: " + message);
            }
        };
    }

    /**
     * Runs {@link #shutdownMcp()} on the MCP executor, ordered after the queued MCP tasks,
     * and exits once it finished (or the bound expired). The bounded wait happens OFF the
     * event dispatch thread: the window-closed event fires on the EDT BEFORE the window is
     * disposed, and a blocking wait there froze the closing window for up to
     * {@link #MCP_SHUTDOWN_AWAIT_SECONDS} seconds (the field repro behind this change: the
     * "MCP shutdown did not complete within 10 seconds" case kept the "Closing project"
     * screen stuck on screen for the full wait). The wait now gates only the exit:
     * {@link JIPipe#exitLater} runs once the shutdown finished, the bound expired, or the
     * task failed - so the unregister POST is still confirmed before the JVM halts, but a
     * slow broker only delays the invisible process teardown, never the visible window
     * close. A still-running startup is cancelled first: its poll loop is interruptible
     * and its failure path cleans up. {@link #shutdownMcp()} is idempotent, so a shutdown
     * racing a cancelled startup is a no-op.
     */
    private static void shutdownMcpThenExit() {
        Future<?> startupTask = mcpStartupTask;
        if (startupTask != null) {
            startupTask.cancel(true);
        }
        Future<?> shutdownTask = MCP_EXECUTOR.submit(loggedMcpTask("shutdown", GuiCommand::shutdownMcp));
        Thread exitWaiter = new Thread(() -> exitAfterShutdown(shutdownTask, MCP_SHUTDOWN_AWAIT_SECONDS,
                () -> SwingUtilities.invokeLater(() -> JIPipe.exitLater(0))), "MCP shutdown exit");
        exitWaiter.setDaemon(true);
        exitWaiter.start();
    }

    /**
     * Waits bounded for the shutdown task, then runs the exit action exactly once: on
     * completion, when the bound expires (a wedged task must never eat the exit - the
     * broker also reaps dead instance PIDs), or when the task failed. Package-private and
     * seam-separated (bound and exit action injectable) so the contract is testable
     * without the application singletons.
     *
     * @param shutdownTask the MCP shutdown task to wait for
     * @param boundSeconds how long to wait for it before exiting anyway
     * @param exitAction   the exit action, run exactly once
     */
    static void exitAfterShutdown(Future<?> shutdownTask, long boundSeconds, Runnable exitAction) {
        try {
            shutdownTask.get(boundSeconds, TimeUnit.SECONDS);
        } catch (TimeoutException e) {
            System.err.println("MCP shutdown did not complete within " + boundSeconds
                    + " seconds; exiting without confirmed unregister");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            System.err.println("MCP shutdown failed: " + (cause != null && cause.getMessage() != null
                    ? cause.getMessage() : String.valueOf(cause)));
        }
        exitAction.run();
    }

    /**
     * The integration's current endpoint (resume recreates it), or null when the MCP layer
     * is not installed. Shutdown must stop this one, not the startup-time endpoint.
     */
    private static AutomationInstanceEndpoint currentMcpEndpoint() {
        JIPipeDesktopMCPIntegration integration = JIPipeDesktopMCPIntegration.getActive();
        return integration != null ? integration.getEndpoint() : null;
    }

    /**
     * Unregisters from the broker and stops the instance endpoint. Never throws. Runs on
     * the MCP executor only (via {@link #shutdownMcpThenExit()} or the startup failure
     * path), so it is always ordered against the other MCP tasks.
     */
    private static synchronized void shutdownMcp() {
        if (mcpBrokerClient != null) {
            try {
                mcpBrokerClient.unregister();
            } catch (Exception e) {
                System.err.println("MCP unregister failed: " + e.getMessage());
            }
            mcpBrokerClient = null;
        }
        AutomationInstanceEndpoint endpoint = currentMcpEndpoint();
        if (endpoint != null) {
            try {
                endpoint.stop();
            } catch (Exception e) {
                System.err.println("MCP endpoint stop failed: " + e.getMessage());
            }
        }
        // Deactivates the desktop integration (screenshot source, pending asks, status).
        JIPipeDesktopMCPIntegration.uninstall();
    }

    public static class WindowWatcher implements WindowOpenedEventListener, WindowClosedEventListener, JIPipeDesktopProjectWindow.ProjectLoadedEventListener {

        /** Whether the "Enable MCP" settings toggle subscription is installed. */
        private boolean mcpToggleSubscribed;

        /** Whether the "Enable AI functionality" settings toggle subscription is installed. */
        private boolean aiToggleSubscribed;

        public WindowWatcher() {
            JIPipeDesktopProjectWindow.WINDOW_OPENED_EVENT_EMITTER.subscribe(this);
            JIPipeDesktopProjectWindow.WINDOW_CLOSED_EVENT_EMITTER.subscribe(this);
            JIPipeDesktopProjectWindow.PROJECT_LOADED_EVENT_EMITTER.subscribe(this);
            // Best effort: at launcher start the JIPipe service does not exist yet
            // (the GUI command creates it later), so the settings reads fail and
            // the subscriptions are deferred to the first window-opened event.
            installSettingsSubscriptions();
        }

        /**
         * Subscribes the live "Enable MCP" and "Enable AI functionality" settings
         * toggles. Idempotent and retry-safe: each subscription is installed at
         * most once, and a failed attempt (the JIPipe service not yet initialized,
         * so the settings reads fail) is retried on the next call. The lifecycle
         * owner subscribes (this watcher outlives the GUI run: the static window
         * emitters hold it). A settings read failure leaves the toggle inert until
         * a retry succeeds; the launch-time requests (--mcp, enable) still apply.
         */
        private void installSettingsSubscriptions() {
            if (!mcpToggleSubscribed) {
                try {
                    MCPApplicationSettings settings = MCPApplicationSettings.getInstance();
                    if (settings != null) {
                        settings.getParameterChangedEventEmitter().subscribeLambda((emitter, event) -> {
                            if ("enable".equals(event.getKey())) {
                                try {
                                    onEnableSettingChanged(MCPApplicationSettings.getInstance().isEnable());
                                } catch (Exception e) {
                                    System.err.println("MCP enable toggle failed: " + e.getMessage());
                                }
                            }
                        });
                        mcpToggleSubscribed = true;
                    }
                } catch (Exception e) {
                    System.err.println("MCP enable toggle unavailable: " + e.getMessage());
                }
            }
            if (!aiToggleSubscribed) {
                try {
                    AIApplicationSettings aiSettings = AIApplicationSettings.getInstance();
                    if (aiSettings != null) {
                        aiSettings.getParameterChangedEventEmitter().subscribeLambda((emitter, event) -> {
                            if ("enable-ai".equals(event.getKey())) {
                                try {
                                    onAiSettingChanged(AIApplicationSettings.getInstance().isEnableAI());
                                } catch (Exception e) {
                                    System.err.println("AI toggle handling failed: " + e.getMessage());
                                }
                            }
                        });
                        aiToggleSubscribed = true;
                    }
                } catch (Exception e) {
                    System.err.println("AI toggle unavailable: " + e.getMessage());
                }
            }
        }

        @Override
        public void onWindowClosed(WindowClosedEvent event) {
            submitMcpProjectPush();
            int windowsOpen = JIPipeDesktopProjectWindow.getOpenWindows().size();
            if (windowsOpen == 0) {
                shutdownMcpThenExit();
            }
        }

        @Override
        public void onWindowOpened(WindowOpenedEvent event) {
            // The JIPipe service is initialized before the first window opens:
            // retry the settings subscriptions that failed at launcher start.
            installSettingsSubscriptions();
            startMcpIfNeededAsync();
            submitMcpProjectPush();
        }

        /**
         * {@link JIPipeDesktopProjectWindow#loadProject(JIPipeProject, boolean, boolean)}
         * regenerates the window session id, so a registration that captured the key at
         * window-open time (before the project file loaded) is stale. Refresh the broker
         * registration with the new key and the loaded project's name/path. Safe when the
         * MCP layer is not started (the push is a no-op) and ordered behind the startup
         * task on the MCP executor, so the refresh cannot be lost to a still-running
         * startup.
         */
        @Override
        public void onProjectLoaded(JIPipeDesktopProjectWindow.ProjectLoadedEvent event) {
            submitMcpProjectPush();
        }
    }
}
